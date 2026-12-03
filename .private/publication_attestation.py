"""Recognize attestation artifact names and match their lifetime to the unsigned archive."""
from datetime import datetime, timedelta, timezone
import io
import json
import re
import zipfile

from custom_release import WORKFLOW as CUSTOM_WORKFLOW
from release_metadata import (ARCHIVE_LIMITS, UPSTREAM_DISCOVERY_WORKFLOW, artifact_producer_job,
                              hosted_release_job_names, job_timestamp, require)


ATTESTATION_ARTIFACT = re.compile(
    r'release-attestation-([1-9][0-9]*)(?:-([1-9][0-9]*)-(v[0-9]+\.[0-9]+\.[0-9]+-private\.[1-9][0-9]*))?')


PUBLISHERS = {
    '.github/workflows/build-release.yml': {'workflow_dispatch'},
    UPSTREAM_DISCOVERY_WORKFLOW: {'workflow_dispatch', 'schedule', 'push'},
    CUSTOM_WORKFLOW: {'workflow_dispatch'},
}

PUBLISHER_CONCLUSIONS = ('success', 'failure', 'cancelled')
ARTIFACT_CLEANUP_PATHS = frozenset({
    '.private/actions_artifact_cleanup.py', '.private/test_actions_artifact_cleanup.py',
})


def publisher_job(run, jobs, run_id, repository, *, attempt=None):
    definition = PUBLISHERS.get(run.get('path'))
    require(definition is not None and run['id'] == run_id
            and run['event'] in definition and run['head_branch'] == 'main'
            and run['head_repository']['full_name'] == repository
            and run['status'] == 'completed'
            and (attempt is None or run['run_attempt'] == attempt)
            and re.fullmatch(r'[0-9a-f]{40}', run['head_sha']),
            'Expected a completed trusted main publication')
    names = ({'publish'} if run['path'] == '.github/workflows/build-release.yml'
             else hosted_release_job_names(run['path'], 'publish'))
    publishers = [job for job in jobs if job['name'] in names]
    require(len(publishers) == 1 and publishers[0]['status'] == 'completed'
            and publishers[0]['run_id'] == run_id and publishers[0]['head_sha'] == run['head_sha']
            and (attempt is None or publishers[0].get('run_attempt') == attempt)
            and publishers[0]['conclusion'] in PUBLISHER_CONCLUSIONS,
            'Expected the exact original publisher job')
    return publishers[0]


def verify_attestation_upload(job, artifact):
    def recorded_step(pattern, conclusions):
        matches = [step for step in job.get('steps', []) if re.fullmatch(pattern, step['name'])]
        require(len(matches) == 1 and matches[0]['status'] == 'completed'
                and matches[0]['conclusion'] in conclusions, 'Expected successful publisher signing and attestation upload')
        return matches[0]

    signing = recorded_step('Sign and verify the validated APK', ('success',))
    # GitHub can persist the archive before the upload action receives its acknowledgment.
    upload = recorded_step(r'Run actions/upload-artifact@\S+', PUBLISHER_CONCLUSIONS)
    require(job_timestamp(job['started_at']) <= job_timestamp(signing.get('started_at'))
            <= job_timestamp(signing.get('completed_at')) <= job_timestamp(upload.get('started_at'))
            <= job_timestamp(artifact.get('created_at')) <= job_timestamp(upload.get('completed_at'))
            <= job_timestamp(job['completed_at']) and signing['number'] < upload['number'],
            'Attestation was not created during the original publisher upload step')


def verify_attestation_publisher(proof, run, attempt):
    if 'publisher' in proof:
        require(proof['publisher'] == {'run': str(run), 'attempt': str(attempt)},
                'Publication attestation belongs to a different publisher run or attempt')


def publisher_attempt(run_id, artifact, artifacts, repository, get_attempt, get_jobs):
    name = ATTESTATION_ARTIFACT.fullmatch(artifact['name'])
    require(name is not None, 'Invalid publisher attestation name')
    attempt = int(name[1])
    require(sum(row['name'] == artifact['name'] and row['expired'] is False for row in artifacts) == 1,
            'Ambiguous attestation for the original publisher attempt')
    run = get_attempt(attempt)
    job = publisher_job(run, get_jobs(attempt), int(run_id), repository, attempt=attempt)
    producer = artifact_producer_job(run, [job], artifact, get_attempt,
                                     role='attestation', conclusions=PUBLISHER_CONCLUSIONS)
    verify_attestation_upload(producer, artifact)
    return attempt, run


def validate_attestation_identity(attestation, run, attempt, artifact_name):
    verify_attestation_publisher(attestation, run['id'], attempt)
    if run['path'] == CUSTOM_WORKFLOW:
        maintenance = attestation.get('maintenance', {}).get('kind')
        require(maintenance == 'custom' or
                (maintenance in ('routine', 'security') and attestation.get('quote_recovery')),
                'Expected a custom release or an authorized maintenance recovery attestation')
    require(attestation['controller_sha'] == run['head_sha'], 'Attestation controller differs from the signing run')
    if run['event'] == 'push':
        require(attestation.get('maintenance', {}).get('kind') == 'security',
                'Security review push can only attest a security release')
    require(re.fullmatch(r'[a-f0-9]{40}', attestation['source_sha']), 'Attestation requires an exact source SHA')
    tag = attestation['release_tag']
    require(re.fullmatch(r'v[0-9]+\.[0-9]+\.[0-9]+-private\.[0-9]+', tag), 'Invalid private release tag')
    version = attestation.get('versionCode')
    require(type(version) is int and 0 < version <= 2_100_000_000, 'Invalid attested Android version code')
    name = ATTESTATION_ARTIFACT.fullmatch(artifact_name)
    require(name is not None and (name[2] is None or (int(name[2]) == version and name[3] == tag)),
            'Attestation content differs from its indexed release identity')


def decode_attestation(raw):
    with zipfile.ZipFile(io.BytesIO(raw)) as archive:
        entries = archive.infolist()
        require(len(entries) == 1 and entries[0].filename == 'release-attestation.json'
                and entries[0].file_size <= ARCHIVE_LIMITS['release-attestation'][1],
                'Unexpected publication attestation contents')
        data = archive.read(entries[0])
    proof = json.loads(data)
    require(isinstance(proof, dict), 'Publication attestation must contain a JSON object')
    return data, proof


def archive_expiry(archive):
    value = archive.get('expires_at')
    utc = r'[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]+)?Z'
    require(isinstance(value, str) and re.fullmatch(utc, value), 'GitHub did not report the archive expiry time')
    return datetime.fromisoformat(value)


def attestation_retention_days(expiry, *, now=None):
    # The publisher job has 15 minutes to finish signing and uploading the attestation.
    available = expiry - (now or datetime.now(timezone.utc)) - timedelta(minutes=15)
    require(available.days >= 1, "The original unsigned archive cannot cover GitHub's minimum attestation retention")
    return min(3, available.days)
