"""Read-only maintenance discovery. A shadow finding grants no promotion authority."""
import base64
import datetime as dt
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import subprocess
from urllib.error import HTTPError, URLError
from urllib.request import urlopen

from maintenance_cadence import window
from release_metadata import matches_updater_code, public_checksum


REPOSITORY = 'Codely-Solutions/zec-private'
CONTROL_ROOTS = {'.github', '.private'}
DEPENDENCY_FILES = {'gradle.properties', 'gradle/verification-metadata.xml',
                    'gradle/wrapper/gradle-wrapper.properties', 'gradle/wrapper/gradle-wrapper.jar'}
WRAPPER_PROPERTIES = 'gradle/wrapper/gradle-wrapper.properties'
WRAPPER_VERSION = r'([1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)'
RELEASE_EVIDENCE = Path(__file__).resolve().parent / 'release-evidence'


def trusted_proposal(pr, repository_id):
    return (pr['state'] == 'open' and not pr['draft']
            and pr['user']['login'] == 'dependabot[bot]' and pr['user']['type'] == 'Bot'
            and pr['base']['ref'] == 'main' and pr['base']['repo']['id'] == repository_id
            and pr['head']['repo'] is not None and pr['head']['repo']['id'] == repository_id
            and pr['head']['ref'].startswith('dependabot/')
            and re.fullmatch(r'[0-9a-f]{40}', pr['head']['sha']) is not None)


def classify_paths(files, count):
    if not 0 < count <= 100 or len(files) != count:
        return 'incomplete diff'
    paths = [path for file in files for path in (file['filename'], file.get('previous_filename')) if path]
    if any(PurePosixPath(path).parts[0] in CONTROL_ROOTS for path in paths):
        return 'controller change requires review'
    if any(file['status'] != 'modified' for file in files):
        return 'file creation, removal or rename requires review'
    if any(path not in DEPENDENCY_FILES and PurePosixPath(path).name != 'gradle.lockfile' for path in paths):
        return 'change outside dependency declarations requires review'
    return 'dependency proposal needs provenance and acceptance'


def wrapper_patch(base, proposed, published_checksum):
    """Admit only the exact stable patch coordinates of an unchanged wrapper."""
    url = r'distributionUrl=https\\://services\.gradle\.org/distributions/gradle-' + WRAPPER_VERSION + r'-bin\.zip'
    checksum = r'distributionSha256Sum=([0-9a-f]{64})'

    def coordinates(text):
        lines = text.splitlines()
        versions = [match for line in lines if (match := re.fullmatch(url, line))]
        sums = [match[1] for line in lines if (match := re.fullmatch(checksum, line))]
        if len(versions) != 1 or len(sums) != 1:
            raise ValueError('Expected one stable Gradle version and one SHA-256')
        relevant = {'distributionUrl', 'distributionSha256Sum'}
        if any(line.lstrip().startswith(tuple(relevant)) and not (re.fullmatch(url, line) or re.fullmatch(checksum, line))
               for line in lines):
            raise ValueError('Ambiguous wrapper properties')
        template = [line.split('=', 1)[0] + '=' if line.split('=', 1)[0] in relevant else line for line in lines]
        return tuple(map(int, versions[0].groups())), sums[0], template

    old, _, original = coordinates(base)
    new, proposed_checksum, changed = coordinates(proposed)
    if new[:2] != old[:2] or new <= old or changed != original:
        raise ValueError('Only a stable patch with unchanged wrapper settings is eligible')
    version = '.'.join(map(str, new))
    if published_checksum(version) != proposed_checksum:
        raise ValueError('Proposed checksum differs from the official Gradle distribution')
    return version


def official_checksum(version):
    url = f'https://services.gradle.org/distributions/gradle-{version}-bin.zip.sha256'
    # A transient service failure can otherwise defer an eligible patch until the next monthly window.
    for attempt in range(2):
        try:
            with urlopen(url, timeout=15) as response:
                raw = response.read(129)
        except (TimeoutError, URLError) as error:
            transient = (isinstance(error, HTTPError) and error.code in {500, 502, 503, 504}
                         and 'Retry-After' not in (error.headers or {}))
            if attempt or not (transient or isinstance(getattr(error, 'reason', error), TimeoutError)):
                raise
            continue
        value = raw.strip()
        if len(raw) > 128 or not re.fullmatch(rb'[0-9a-f]{64}', value):
            raise ValueError('Gradle did not return a SHA-256')
        return value.decode('ascii')


def wrapper_source(prefix, sha):
    if not re.fullmatch(r'[0-9a-f]{40}', sha):
        raise ValueError('Exact wrapper source revision required')
    metadata = api(f'{prefix}/contents/{WRAPPER_PROPERTIES}?ref={sha}')
    if metadata['type'] != 'file' or metadata['encoding'] != 'base64' or not 0 < metadata['size'] <= 8192:
        raise ValueError('Bounded tracked wrapper properties required')
    data = base64.b64decode(''.join(metadata['content'].split()), validate=True)
    if len(data) != metadata['size']:
        raise ValueError('Wrapper metadata size mismatch')
    return data.decode('ascii')


def api(path):
    return json.loads(subprocess.check_output(['gh', 'api', path], text=True, timeout=30))


def verified_wrapper(prefix, number, base, head, repository_id):
    detail = api(f'{prefix}/pulls/{number}')
    if (not trusted_proposal(detail, repository_id) or detail['head']['sha'] != head
            or detail['base']['sha'] != base or detail['changed_files'] != 1):
        raise ValueError('Exact current Dependabot wrapper-only proposal required')
    files = api(f'{prefix}/pulls/{number}/files?per_page=2')
    if (len(files) != 1 or files[0]['filename'] != WRAPPER_PROPERTIES
            or files[0]['status'] != 'modified' or files[0].get('previous_filename')):
        raise ValueError('Wrapper-only proposal required')
    proposed = wrapper_source(prefix, head)
    version = wrapper_patch(wrapper_source(prefix, base), proposed, official_checksum)
    final = api(f'{prefix}/pulls/{number}')
    if (not trusted_proposal(final, repository_id) or final['head']['sha'] != head
            or final['base']['sha'] != base or api(f'{prefix}/commits/main')['sha'] != base):
        raise ValueError('Proposal or main changed during verification')
    return version, proposed


def verify_recorded_release(latest, record):
    """Check Android discovery metadata without downloading APKs or touching the release."""
    evidence = json.loads(record.read_bytes())
    tag = record.stem
    # Old receipts predate versionCode. Never infer update order from marketing versions.
    code = evidence.get('versionCode')
    if (type(code) is not int or not 0 < code <= 2_100_000_000 or evidence.get('release_tag') != tag or
            any(json.loads(path.read_bytes()).get('versionCode', 0) >= code
                for path in record.parent.glob('v*-private.*.json') if path != record)):
        raise ValueError('Latest release does not match the newest integrated Android version')
    if (latest.get('draft') is not False or latest.get('prerelease') is not False or
            not matches_updater_code(latest.get('body'), code)):
        raise ValueError('Latest release is not discoverable by the Android updater')
    apk = 'zec-private-latest.apk'
    digest = evidence['apk_sha256']
    checksum = public_checksum(digest)
    expected = {apk: digest, 'SHA256SUMS': hashlib.sha256(checksum).hexdigest()}
    assets = {item['name']: item for item in latest['assets']}
    if len(latest['assets']) != 2 or assets.keys() != expected.keys():
        raise ValueError('Expected exactly the wallet APK and SHA256SUMS')
    for name, sha in expected.items():
        asset = assets[name]
        url = f'https://github.com/{REPOSITORY}/releases/download/{tag}/{name}'
        size = asset.get('size')
        if (asset.get('digest') != 'sha256:' + sha or asset.get('browser_download_url') != url or
                type(size) is not int or not 0 < size <= 150 * 1024 * 1024 or
                (name == 'SHA256SUMS' and size != len(checksum))):
            raise ValueError('Public release asset differs from trusted publication: ' + name)


def pending_recovery(prefix, evidence_dir=RELEASE_EVIDENCE, resolve=None):
    latest = api(f'{prefix}/releases/latest')
    tag = latest['tag_name']
    if not re.fullmatch(r'v[0-9]+\.[0-9]+\.[0-9]+-private\.[1-9][0-9]*', tag):
        raise ValueError('Unexpected latest wallet release identity')
    record = evidence_dir / (tag + '.json')
    if record.is_file():
        verify_recorded_release(latest, record)
        return None
    if resolve is None:
        from reconcile_release import resolve
    # Search retained attestations instead of a moving window of workflow runs.
    # The resolver still verifies the exact trusted publisher, archive and assets.
    seen = set()
    for page in range(1, 11):
        artifacts = api(f'{prefix}/actions/artifacts?per_page=100&page={page}')["artifacts"]
        for artifact in artifacts:
            if artifact['expired'] or not re.fullmatch(r'release-attestation-[1-9][0-9]*', artifact['name']):
                continue
            run_id = artifact['workflow_run']['id']
            if run_id in seen:
                continue
            seen.add(run_id)
            try:
                proof = resolve(str(run_id))
            except (ValueError, subprocess.CalledProcessError, subprocess.TimeoutExpired):
                continue
            if proof['release_tag'] == tag:
                return run_id
        if len(artifacts) < 100:
            break
    else:
        raise ValueError('Publication proof search reached 1000 artifacts; recover the exact publisher run manually')
    raise ValueError('Latest wallet release is unrecorded and no live matching publication proof was found')


def open_proposals(prefix):
    proposals = proposal_pages(prefix)
    # Closing a PR on an earlier page can move an unseen update behind the cursor.
    if len(proposals) >= 100 and list(proposals) != list(proposal_pages(prefix)):
        raise RuntimeError('Maintenance proposal list changed during discovery')
    return proposals.values()


def proposal_pages(prefix):
    proposals = {}
    for page in range(1, 11):
        batch = api(f'{prefix}/pulls?state=open&base=main&sort=created&direction=asc&per_page=100&page={page}')
        if not isinstance(batch, list) or len(batch) > 100:
            raise RuntimeError('Invalid maintenance proposal list')
        for pr in batch:
            number = pr['number']
            if type(number) is not int or number <= 0 or number in proposals:
                raise RuntimeError('Invalid or repeated maintenance proposal')
            proposals[number] = pr
        if len(batch) < 100:
            return proposals
    raise RuntimeError('Maintenance proposal listing exceeded the discovery limit')


def schedule_age(prefix, current_id, now):
    # A scheduled caller can already be the newest result in its own history.
    runs = api(f'{prefix}/actions/workflows/sync-upstream.yml/runs?event=schedule&per_page=2')['workflow_runs']
    previous = next((run for run in runs if str(run['id']) != current_id), None)
    if previous is None:
        return None
    return (now - dt.datetime.fromisoformat(previous['created_at'])).total_seconds() / 3600


def main():
    prefix = f'repos/{REPOSITORY}'
    repository = api(prefix)
    upstream = api(f'{prefix}/actions/workflows/sync-upstream.yml')
    now = dt.datetime.now(dt.timezone.utc)
    age = schedule_age(prefix, os.environ.get('GITHUB_RUN_ID'), now)
    status = ('missing' if age is None else f'{age:.1f}h ago')
    messages = ['## Maintenance watch', '', f'Upstream discovery is {upstream["state"]}. Latest other scheduled run {status}.']
    ready = repository['has_pull_requests'] and repository['pull_request_creation_policy'] == 'collaborators_only'
    if not ready:
        raise RuntimeError('Expected collaborator-only maintenance proposals')
    recovery = pending_recovery(prefix)
    if recovery:
        with Path(os.environ['GITHUB_OUTPUT']).open('a', encoding='utf-8') as stream:
            stream.write(f'reconciliation_run={recovery}\n')
        with Path(os.environ['GITHUB_STEP_SUMMARY']).open('a', encoding='utf-8') as stream:
            stream.write(f'Existing public release is awaiting reconciliation from run {recovery}.\n')
        return
    proposals = open_proposals(prefix)
    eligible = []
    for pr in proposals:
        if not trusted_proposal(pr, repository['id']):
            continue
        number = pr['number']
        detail = api(f'{prefix}/pulls/{number}')
        if not trusted_proposal(detail, repository['id']) or detail['head']['sha'] != pr['head']['sha']:
            messages.append(f'- #{number} changed during discovery')
            continue
        files = api(f'{prefix}/pulls/{number}/files?per_page=100') if detail['changed_files'] <= 100 else []
        current = api(f'{prefix}/pulls/{number}')
        if not trusted_proposal(current, repository['id']) or current['head']['sha'] != detail['head']['sha']:
            messages.append(f'- #{number} changed during discovery')
            continue
        head = detail['head']['sha']
        finding = classify_paths(files, detail['changed_files'])
        if detail['changed_files'] == len(files) == 1 and files[0]['filename'] == WRAPPER_PROPERTIES \
                and files[0]['status'] == 'modified' and not files[0].get('previous_filename'):
            base = api(f'{prefix}/commits/main')['sha']
            if base != detail['base']['sha']:
                finding = 'proposal must rebase against current main'
            else:
                try:
                    version, _ = verified_wrapper(prefix, number, base, head, repository['id'])
                except ValueError as error:
                    finding = str(error)
                except OSError:
                    finding = 'official Gradle checksum unavailable, check this proposal before the monthly window closes'
                    print(f'::warning::Skipped Gradle proposal #{number}. Official checksum unavailable.')
                else:
                    if base == os.environ['GITHUB_SHA']:
                        cutoff = window(now)
                        date = api(f'{prefix}/commits/{head}')['commit']['committer']['date']
                        if (cutoff is not None and dt.datetime.fromisoformat(date) <= cutoff
                                and dt.datetime.fromisoformat(detail['created_at']) <= cutoff):
                            eligible.append((tuple(map(int, version.split('.'))), number, head))
                        finding = f'Gradle {version} wrapper coordinates verified; retained for monthly selection'
                    else:
                        finding = 'controller main advanced; wait for the next watch run'
        messages.append(f'- #{number} `{head}`: {finding}')
    messages.append('\nVerified proposals may prepare an isolated branch. Integration and release require acceptance.')
    with Path(os.environ['GITHUB_STEP_SUMMARY']).open('a', encoding='utf-8') as stream:
        stream.write('\n'.join(messages) + '\n')
    if upstream['state'] != 'active':
        raise RuntimeError('Upstream discovery is disabled')
    if age is None or age > 8:
        print('Upstream discovery schedule is delayed. This run still checks current eligibility.', flush=True)
    if eligible:
        with Path(os.environ['GITHUB_OUTPUT']).open('a', encoding='utf-8') as stream:
            _, number, head = max(eligible)
            stream.write(f'proposal={number}\nproposal_head={head}\n')


if __name__ == '__main__':
    main()
