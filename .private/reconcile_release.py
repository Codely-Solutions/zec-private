"""Resolve the exact original publisher and its retained release bytes."""
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile

from custom_release import OPERATOR_ID, REPOSITORY, WORKFLOW as CUSTOM_WORKFLOW
from publish import APK, NOTES, exact_assets, expose_release, release_for_tag, require_original_through_attestation, verify_tag
from publication_attestation import (ATTESTATION_ARTIFACT, PUBLISHERS, decode_attestation, publisher_attempt,
                                     publisher_job, validate_attestation_identity)
from release_metadata import ARCHIVE_LIMITS, Metadata
from verify_public_release import API, digest, gh, require, unsigned_proof


class IncompleteProofSearch(RuntimeError):
    """An operational failure prevented an observed publisher proof from being classified."""


def proof_api(path, *options):
    try:
        return gh(path, *options)
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        raise IncompleteProofSearch('Could not read GitHub proof data; retry or use the exact publisher selector') from error


def archive_bytes(artifact, run, role):
    compressed, _ = ARCHIVE_LIMITS[role]
    require(artifact['expired'] is False and artifact['workflow_run']['id'] == run['id']
            and artifact['workflow_run']['head_sha'] == run['head_sha']
            and 0 < artifact['size_in_bytes'] <= compressed, 'Publisher artifact producer or size mismatch')
    raw = subprocess.check_output(['gh', 'api', f'{API}/actions/artifacts/{artifact["id"]}/zip'], timeout=90)
    if len(raw) != artifact['size_in_bytes'] or 'sha256:' + digest(raw) != artifact['digest']:
        raise IncompleteProofSearch('Publisher archive differs from GitHub size or digest; retry the read')
    return raw


def validate_selector(run_id, attempt, artifact_id, *, allow_draft=False):
    require(re.fullmatch(r'[1-9][0-9]*', run_id), 'Invalid signing run ID')
    require(not attempt or re.fullmatch(r'[1-9][0-9]*', attempt), 'Invalid publisher attempt')
    require(not artifact_id or re.fullmatch(r'[1-9][0-9]*', artifact_id), 'Invalid attestation artifact ID')
    require(bool(attempt) == bool(artifact_id), 'Specify both the publisher attempt and the attestation artifact ID')
    require(not allow_draft or bool(attempt), 'Draft recovery requires an exact attempt and artifact ID')


def lookup(run_id, attempt, artifact_id, *, allow_draft=False, target=None):
    validate_selector(run_id, attempt, artifact_id, allow_draft=allow_draft)
    pages = proof_api(f'actions/runs/{run_id}/artifacts?per_page=100', '--paginate', '--slurp')
    artifacts = [item for page in pages for item in page['artifacts']]
    attestations = [item for item in artifacts if item['expired'] is False
                    and ATTESTATION_ARTIFACT.fullmatch(item['name'])]
    if artifact_id:
        attestations = [row for row in attestations if row['id'] == int(artifact_id)
                        and ATTESTATION_ARTIFACT.fullmatch(row['name'])[1] == attempt]
        require(len(attestations) == 1, 'Expected the exact live publisher attestation')
    matches = []
    for item in attestations:
        try:
            matches.append(verify_attempt(run_id, item, artifacts, allow_draft=allow_draft, target=target))
        except ValueError:
            if artifact_id:
                raise
        except (OSError, subprocess.SubprocessError) as error:
            raise IncompleteProofSearch('Could not read publisher proof bytes; retry or use the exact publisher selector') from error
    require(len(matches) == 1, 'Expected one live publisher attestation matching the release')
    return matches[0]


def read_publisher_attestation(run_id, artifact, artifacts):
    path = f'actions/runs/{run_id}/attempts'

    def attempt_data(number):
        return proof_api(f'{path}/{number}')

    def attempt_jobs(number):
        pages = proof_api(f'{path}/{number}/jobs?per_page=100', '--paginate', '--slurp')
        return [job for page in pages for job in page['jobs']]

    attempt, run = publisher_attempt(run_id, artifact, artifacts, os.environ['GITHUB_REPOSITORY'],
                                     attempt_data, attempt_jobs)
    data, attestation = decode_attestation(archive_bytes(artifact, run, 'release-attestation'))
    validate_attestation_identity(attestation, run, attempt, artifact['name'])
    return attempt, data, attestation


def verify_attempt(run_id, artifact, artifacts, *, allow_draft, target):
    attempt, data, attestation = read_publisher_attestation(run_id, artifact, artifacts)
    tag = attestation['release_tag']
    require(target is None or target['tag_name'] == tag, 'Attestation names a different public release')
    if target is not None:
        release = target
    elif allow_draft:
        release = release_for_tag(tag)
    else:
        release = release_for_tag(tag, releases=proof_api('releases?per_page=100', '--paginate', '--slurp'))
    pending = release is None or release['draft'] is True
    require(not pending or allow_draft, 'Public reconciliation requires the complete live release')
    if release is not None:
        exact_assets(release, attestation, complete=not pending)
    if not pending:
        from published_history import release_tag_matches

        from publish import tag_object
        obj = tag_object(tag, proof_api)
        require(obj is not None and release_tag_matches(tag, attestation['source_sha'], attestation['apk_sha256'],
                                                        release['id'], obj, proof_api), 'Public tag differs from the attestation')
    output = dict(release_tag=tag, attestation_id=artifact['id'], attestation_digest=digest(data),
                  attestation_attempt=attempt, controller_sha=attestation['controller_sha'])
    return output, attestation, release


def require_unattested_release(metadata, tag, version, current_run):
    """Find prior trusted signers, including recovery runs that added no receipts."""
    for artifact in metadata.pages('/actions/artifacts', 'artifacts'):
        name = ATTESTATION_ARTIFACT.fullmatch(artifact['name'])
        if artifact['expired'] or name is None:
            continue
        if name[2] is not None and int(name[2]) != version and name[3] != tag:
            continue
        origin = artifact['workflow_run']
        run_id = origin['id']
        if (str(run_id) == current_run or origin.get('head_branch') != 'main'
                or origin.get('head_repository_id') != origin.get('repository_id')):
            continue
        run = metadata.api(f'/actions/runs/{run_id}')
        if (run.get('event') not in PUBLISHERS.get(run.get('path'), set())
                or run['head_repository']['full_name'] != REPOSITORY or run['head_branch'] != 'main'):
            continue
        siblings = metadata.pages(f'/actions/runs/{run_id}/artifacts', 'artifacts')
        attempt, _, proof = read_publisher_attestation(str(run_id), artifact, siblings)
        require(proof['release_tag'] != tag and proof['versionCode'] != version,
                f'Prior release signing found. Reconcile publisher {run_id}, attempt {attempt}, '
                f'attestation {artifact["id"]}.')


def resolve(run_id, attempt='', artifact_id='', *, target=None):
    return lookup(run_id, attempt, artifact_id, target=target)[0]


def require_draft_lifetime(output, proof, draft):
    if proof.get('retain_original_through_attestation') and not (draft and draft['draft'] is False):
        require_original_through_attestation(proof, output['attestation_id'], Metadata(repo=REPOSITORY))


def resume_draft(run_id, attempt, artifact_id):
    require(os.environ['GITHUB_REPOSITORY'] == REPOSITORY and os.environ['GITHUB_REF'] == 'refs/heads/main'
            and os.environ['GITHUB_EVENT_NAME'] == 'workflow_dispatch',
            'Draft recovery requires an authorized protected main dispatch')
    event = json.loads(Path(os.environ['GITHUB_EVENT_PATH']).read_bytes())
    require(event['sender']['id'] == OPERATOR_ID and event['inputs']['resume_draft'] == 'true'
            and event['inputs']['reconciliation_run'] == run_id
            and event['inputs']['reconciliation_attempt'] == attempt
            and event['inputs']['reconciliation_artifact'] == artifact_id,
            'Dispatch does not authorize this exact draft recovery')
    output, proof, draft = lookup(run_id, attempt, artifact_id, allow_draft=True)
    if draft and draft['draft'] is False:
        return output
    require_draft_lifetime(output, proof, draft)
    notes = proof.get('release_notes')
    if draft is None:
        require(isinstance(notes, str) and proof.get('notes_sha256') == digest(notes.strip().encode('utf-8')),
                'Original attested release notes are unavailable')

    from integrate_release import integration_base
    from publish import require_current_controller, require_publication_baseline

    controller = os.environ['GITHUB_SHA']
    require_current_controller(controller)
    root = Path(__file__).resolve().parents[1]
    require_publication_baseline(proof, root)
    subprocess.run(['git', 'fetch', '--no-tags', 'origin', proof['source_sha']], cwd=root, check=True, timeout=45)
    integration_base(proof['source_sha'], controller, proof['controller_sha'], root,
                     recovery=proof.get('quote_recovery'), funded=bool(proof.get('funded_reuse')))
    verify_tag(proof['release_tag'], proof['source_sha'])
    # The original attestation proves signing. Recheck the original unsigned
    # archive and both payloads before publishing its retained signed bytes.
    from verify_public_release import payload as apk_payload

    unsigned, frozen, _, _ = unsigned_proof(proof)
    require(frozen['release_tag'] == proof['release_tag'], 'Attestation names a different unsigned release')
    with tempfile.TemporaryDirectory(dir=os.environ['RUNNER_TEMP']) as scratch:
        dist = Path(scratch)
        assets = exact_assets(draft, proof, complete=False) if draft else {}
        if APK in assets:
            asset_id = assets[APK]['id']
            signed = subprocess.check_output(
                ['gh', 'api', f'{API}/releases/assets/{asset_id}', '-H', 'Accept: application/octet-stream'],
                timeout=90)
        else:
            from publish import sign_current_apk
            from signing_wiring import environment_wiring

            environment_wiring(Metadata())
            require_current_controller(controller)
            subprocess.run(['bash', '.private/verify_signing_key.sh'], cwd=root, check=True, timeout=60)

            # Regenerate only the signing envelope, then require the checksum
            # of the initial publisher's exact signed bytes.
            original = dist / 'original-unsigned.apk'
            original.write_bytes(unsigned)
            sign_current_apk(original, dist / APK, Path(os.environ['ANDROID_HOME']) / 'build-tools/36.0.0',
                             controller)
            signed = (dist / APK).read_bytes()
        if draft is None:
            (dist / NOTES).write_text(notes, encoding='utf-8')
        require(digest(signed) == proof['apk_sha256'] and apk_payload(unsigned) == apk_payload(signed),
                'Retained signed APK differs from the original candidate or attestation')
        expose_release(proof, dist, controller=controller, existing=draft, attestation_id=output['attestation_id'])
    return output


def main():
    args = (os.environ['RECONCILIATION_RUN'], os.environ.get('RECONCILIATION_ATTEMPT', ''),
            os.environ.get('RECONCILIATION_ARTIFACT', ''))
    draft = os.environ.get('RESUME_DRAFT') == 'true'
    if os.environ.get('CHECK_RECONCILIATION_SELECTOR') == 'true':
        try:
            require(os.environ.get('CONFLICTING_INPUTS') != 'true',
                    'Reconciliation cannot be combined with build or validation requests')
            validate_selector(*args, allow_draft=draft)
        except ValueError as error:
            with Path(os.environ['GITHUB_OUTPUT']).open('a', encoding='utf-8', newline='\n') as output:
                output.write('invalid=true\n')
            print(f'::error::{error}')
        return
    validate_selector(*args, allow_draft=draft)
    if os.environ.get('CHECK_DRAFT_LIFETIME') == 'true':
        require(draft, 'Draft lifetime requires an exact draft recovery')
        require_draft_lifetime(*lookup(*args, allow_draft=True))
        return
    proof = resume_draft(*args) if draft else resolve(*args)
    with Path(os.environ['GITHUB_OUTPUT']).open('a', encoding='utf-8', newline='\n') as output:
        output.writelines(f'{key}={value}\n' for key, value in proof.items())


if __name__ == '__main__':
    main()
