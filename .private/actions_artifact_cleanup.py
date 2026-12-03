"""Delete only reviewed superseded transient artifacts; dry-run by default.

Manifest schema: {"repository":"owner/repo", "references":[".private/core-acceptance.json"],
"candidates":[{"id":1,"name":"validated-unsigned-apk","size_in_bytes":1,
"digest":"sha256:...","run_id":2,"head_sha":"...","reason":"replacement accepted"}]}.
Reference paths are tracked repository files. Direct .private JSON files and the
release-evidence tree are inventoried in the checkout and deployed source. Live
publication attestations protect the original release artifacts during recovery.
Run with a trusted checkout and a token restricted to this repository.
"""
import argparse
import base64
import hashlib
import json
import re
import subprocess
from pathlib import Path, PurePosixPath
from urllib.parse import quote
from zipfile import BadZipFile

from publication_attestation import (ATTESTATION_ARTIFACT, PUBLISHERS, decode_attestation, publisher_attempt,
                                     validate_attestation_identity)
from release_metadata import ARCHIVE_LIMITS, require

NAMES = {'validated-unsigned-apk', 'isolated-ui-repro-apk', 'core-testnet-candidate', 'core-testnet-baseline', 'dependency-metadata-proposal'}


def gh(path, method='GET'):
    command = ['gh', 'api', '--method', method, path]
    output = subprocess.check_output(command, text=True, timeout=30)
    return json.loads(output) if output.strip() else None


def reference_paths(tracked):
    return {name for name in tracked
            if name.endswith('.json') and (PurePosixPath(name).parent == PurePosixPath('.private')
                                          or name.startswith('.private/release-evidence/'))}


def reference_snapshot(root, paths):
    tracked = set(subprocess.check_output(['git', 'ls-files', '-z'], cwd=root, text=True, timeout=30).split('\0'))
    names = set(paths) | reference_paths(tracked)
    names |= {p.relative_to(root).as_posix() for p in (root / '.private').glob('*.json')}
    snapshot = {}
    for name in sorted(names):
        path = root / name
        if name not in tracked or path.is_symlink() or not path.is_file() or not path.resolve().is_relative_to(root.resolve()):
            raise ValueError(f'Untracked, missing or unsafe current reference: {name}')
        data = path.read_bytes()
        snapshot[name] = (hashlib.sha256(data).hexdigest(), json.loads(data))
    if not snapshot:
        raise ValueError('No current reference manifests; preserve all artifacts')
    return snapshot


def live_references(api, repository, paths):
    """Read the complete manifest inventory from one immutable default-branch tree."""
    repo = api(f'repos/{repository}')
    branch = repo['default_branch']
    commit = api(f'repos/{repository}/commits/{quote(branch, safe="")}')
    head = commit['sha']
    tree = commit['commit']['tree']['sha']
    if any(not re.fullmatch(r'[a-f0-9]{40}', revision) for revision in (head, tree)):
        raise ValueError('Expected immutable default-branch source and tree identities')
    listing = api(f'repos/{repository}/git/trees/{tree}?recursive=1')
    if listing.get('truncated') is not False or listing.get('sha') != tree:
        raise ValueError('Incomplete live reference inventory; preserve artifacts')
    entries = {entry['path']: entry for entry in listing['tree']}
    if len(entries) != len(listing['tree']):
        raise ValueError('Duplicate entries in live reference inventory')
    names = set(paths) | reference_paths(entries)
    values = {}
    for path in sorted(names):
        entry = entries.get(path)
        if entry is None:
            # A local manifest can be newer than the deployed branch. Its local bytes were checked separately.
            continue
        if entry['type'] != 'blob' or entry['mode'] not in ('100644', '100755'):
            raise ValueError('Expected a regular tracked live reference')
        content = api(f'repos/{repository}/git/blobs/{entry["sha"]}')
        if content.get('encoding') != 'base64' or content.get('sha') != entry['sha']:
            raise ValueError('Unsupported live reference encoding or identity')
        data = base64.b64decode(''.join(content['content'].split()), validate=True)
        if len(data) != entry['size']:
            raise ValueError('Incomplete live reference bytes')
        values[path] = json.loads(data)
    if not values:
        raise ValueError('No live reference manifests; preserve artifacts')
    return head, values


def require_idle(api, repository):
    # A completed producer can still supply an active promotion/acceptance run.
    for page in range(1, 101):
        runs = api(f'repos/{repository}/actions/runs?per_page=100&page={page}')['workflow_runs']
        if any(run.get('status') != 'completed' for run in runs):
            raise ValueError('Repository has active/unknown runs; retry after completion')
        if len(runs) < 100:
            return
    raise ValueError('Run inventory exceeded bounded page limit; preserve artifacts')


def gh_archive(path):
    return subprocess.check_output(['gh', 'api', path], timeout=30)


def complete_inventory(api, path, key):
    inventory = {}
    total = None
    for page in range(1, 101):
        listing = api(f'{path}?per_page=100&page={page}')
        rows = listing[key]
        if total is None:
            total = listing['total_count']
        require(type(total) is int and total == listing['total_count'], 'Publication evidence inventory changed')
        for row in rows:
            row_id = row['id']
            require(type(row_id) is int and row_id > 0 and row_id not in inventory,
                    'Ambiguous publication evidence inventory')
            inventory[row_id] = row
        if len(inventory) == total:
            return inventory
        require(len(rows) == 100 and len(inventory) < total, 'Incomplete publication evidence inventory')
    raise ValueError('Publication evidence inventory exceeded bounded page limit')


def live_publication_references(api, repository):
    prefix = f'repos/{repository}/actions'
    inventory = complete_inventory(api, f'{prefix}/artifacts', 'artifacts')
    references = {}
    publisher_runs = {}
    maximum_bytes, _ = ARCHIVE_LIMITS['release-attestation']
    for artifact_id, row in inventory.items():
        indexed = ATTESTATION_ARTIFACT.fullmatch(row['name'])
        if indexed is None or row['expired'] is True:
            continue
        require(row['expired'] is False, 'Publication attestation lacks a verified retention status')
        producer = row['workflow_run']
        run_id = producer['id']
        require(type(run_id) is int and run_id > 0, 'Publication attestation has an invalid run')
        if run_id not in publisher_runs:
            publisher_runs[run_id] = api(f'{prefix}/runs/{run_id}')
        run = publisher_runs[run_id]
        if (run['event'] not in PUBLISHERS.get(run['path'], set()) or run['head_branch'] != 'main'
                or run['head_repository']['full_name'] != repository):
            continue
        attempt_path = f'{prefix}/runs/{run_id}/attempts'
        siblings = [item for item in inventory.values() if (item.get('workflow_run') or {}).get('id') == run_id]
        attempt, original = publisher_attempt(
            run_id, row, siblings, repository,
            lambda number: api(f'{attempt_path}/{number}'),
            lambda number: list(complete_inventory(api, f'{attempt_path}/{number}/jobs', 'jobs').values()),
        )
        require(original['head_sha'] == producer['head_sha'] and 0 < row['size_in_bytes'] <= maximum_bytes,
                'Publication attestation producer or size changed')
        raw = gh_archive(f'{prefix}/artifacts/{artifact_id}/zip')
        require(len(raw) == row['size_in_bytes'] and 'sha256:' + hashlib.sha256(raw).hexdigest() == row['digest'],
                'Publication attestation digest or size changed')
        _, proof = decode_attestation(raw)
        validate_attestation_identity(proof, original, attempt, row['name'])
        references[artifact_id] = (row['digest'], proof)
    return references


def exact_artifact_reference(binding, candidate):
    if not binding or binding.get('id') != candidate['id']:
        return False
    require(all(binding[key] == candidate[key] for key in ('digest', 'size_in_bytes')),
            'Publication attestation references this artifact with a different digest or size')
    return True


def acceptance_artifact_reference(receipt, candidate, *, include_digest):
    if receipt.get('artifact_id') != candidate['id']:
        return False
    require(str(receipt['workflow_run_id']) == str(candidate['run_id']),
            'Publication attestation references this artifact with a different run')
    if include_digest:
        require(candidate['digest'] == 'sha256:' + receipt['archive_sha256'],
                'Publication attestation references this artifact with a different digest')
    return True


def publication_references_artifact(proof, candidate):
    name = candidate['name']
    if name == 'validated-unsigned-apk':
        binding = proof.get('production_artifact')
        if binding is None:
            return str(proof['artifact_run_id']) == str(candidate['run_id'])
        return exact_artifact_reference(binding, candidate)

    if name == 'isolated-ui-repro-apk':
        quotes = proof.get('production_quotes') or {}
        producer = quotes.get('producer')
        if producer:
            return exact_artifact_reference(producer, candidate)
        return acceptance_artifact_reference(quotes, candidate, include_digest=True)

    core = proof.get('core') or {}
    if name == 'core-testnet-candidate':
        upgrade = proof.get('installed_upgrade') or {}
        preparation = core.get('direct_preparation') or {}
        originals = (upgrade.get('original_core'), core.get('original_core'), preparation.get('original_core'))
        if any(exact_artifact_reference(binding, candidate) for binding in (*originals, core.get('producer'))):
            return True
        return not core.get('producer') and acceptance_artifact_reference(core, candidate, include_digest=False)

    baseline = core.get('hosted_fixture') or {}
    return baseline.get('digest') == candidate['digest']


def referenced(value, candidate, key=''):
    if isinstance(value, dict):
        return any(referenced(v, candidate, k) for k, v in value.items())
    if isinstance(value, list):
        return any(referenced(v, candidate, key) for v in value)
    # Conservatively preserve source/run matches even when a manifest omits artifact ID.
    identities = {str(candidate['id']), str(candidate['run_id']), candidate['digest'], candidate['head_sha']}
    return str(value) in identities


def validate_candidate(candidate, live, run):
    if not candidate.get('reason', '').strip() or candidate['name'] not in NAMES:
        raise ValueError('Candidate lacks reviewed supersession reason or known transient binary name')
    if not re.fullmatch(r'sha256:[a-f0-9]{64}', candidate['digest']):
        raise ValueError('Artifact digest is missing or invalid')
    if not re.fullmatch(r'[a-f0-9]{40}', candidate['head_sha']):
        raise ValueError('Source SHA is missing or invalid')
    for field in ('id', 'name', 'size_in_bytes', 'digest'):
        if live.get(field) != candidate[field]:
            raise ValueError(f'Artifact identity changed: {field}')
    binding = live.get('workflow_run') or {}
    if binding.get('id') != candidate['run_id'] or binding.get('head_sha') != candidate['head_sha']:
        raise ValueError('Artifact run/source binding changed')
    if run.get('id') != candidate['run_id'] or run.get('head_sha') != candidate['head_sha']:
        raise ValueError('Run identity changed')
    if run.get('status') != 'completed':
        raise ValueError('Artifact run is active or unknown')


def cleanup(manifest, root, execute=False, api=gh):
    repository = manifest['repository']
    if not re.fullmatch(r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', repository):
        raise ValueError('Invalid repository identity')
    remote = subprocess.check_output(['git', 'remote', 'get-url', 'origin'], cwd=root, text=True, timeout=30).strip()
    if remote not in (f'https://github.com/{repository}.git', f'https://github.com/{repository}', f'git@github.com:{repository}.git'):
        raise ValueError('Manifest repository does not match checkout origin')
    references = reference_snapshot(root, manifest['references'])
    receipt = {'repository': repository, 'dry_run': not execute, 'items': [], 'deleted_bytes': 0,
               'scope': 'Exact listed Actions artifacts; caches, releases, workflow history and billing unchanged'}
    candidates = manifest['candidates']
    if len({c['id'] for c in candidates}) != len(candidates):
        raise ValueError('Duplicate artifact identity')
    for candidate in candidates:
        item = {'id': candidate['id'], 'result': 'preserved'}
        receipt['items'].append(item)
        try:
            path = f'repos/{repository}/actions/artifacts/{int(candidate["id"])}'
            live = api(path)
            run_path = f'repos/{repository}/actions/runs/{int(candidate["run_id"])}'
            validate_candidate(candidate, live, api(run_path))
            current = reference_snapshot(root, manifest['references'])
            if current != references:
                raise ValueError('Current reference manifests changed during cleanup')
            if any(referenced(value, candidate) for _, value in current.values()):
                raise ValueError('Artifact, run, digest or source is currently referenced')
            remote_refs = live_references(api, repository, current)
            if any(referenced(value, candidate) for value in remote_refs[1].values()):
                raise ValueError('Artifact is referenced by current default-branch manifests')
            require_idle(api, repository)
            attestations = (live_publication_references(api, repository)
                            if candidate['name'] != 'dependency-metadata-proposal' else None)
            if attestations is not None and any(publication_references_artifact(proof, candidate)
                                                for _, proof in attestations.values()):
                raise ValueError('Artifact is referenced by a live publication attestation')
            if execute:
                # Repeat live identity/state checks immediately before the exact DELETE.
                validate_candidate(candidate, api(path), api(run_path))
                if reference_snapshot(root, manifest['references']) != current:
                    raise ValueError('Current references changed before deletion')
                if live_references(api, repository, current) != remote_refs:
                    raise ValueError('Live current references changed before deletion')
                if attestations is not None and live_publication_references(api, repository) != attestations:
                    raise ValueError('Live publication attestations changed before deletion')
                require_idle(api, repository)
                api(path, 'DELETE')
                item['result'] = 'deleted'
                receipt['deleted_bytes'] += candidate['size_in_bytes']
            else:
                item['result'] = 'would-delete'
        except (ValueError, KeyError, TypeError, OSError, BadZipFile, subprocess.SubprocessError) as error:
            item['reason'] = str(error)
    return receipt


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--manifest', type=Path, required=True)
    parser.add_argument('--execute', action='store_true')
    args = parser.parse_args()
    result = cleanup(json.loads(args.manifest.read_text()), Path(__file__).resolve().parents[1], args.execute)
    print(json.dumps(result, indent=2))
    if any(item['result'] == 'preserved' for item in result['items']):
        raise SystemExit(1)
