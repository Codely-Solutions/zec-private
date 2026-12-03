"""Recognize attestation artifact names and match their lifetime to the unsigned archive."""
from datetime import datetime, timedelta, timezone
import io
import json
import re
import zipfile

from custom_release import WORKFLOW as CUSTOM_WORKFLOW
from release_metadata import ARCHIVE_LIMITS, UPSTREAM_DISCOVERY_WORKFLOW, require


ATTESTATION_ARTIFACT = re.compile(
    r'release-attestation-([1-9][0-9]*)(?:-([1-9][0-9]*)-(v[0-9]+\.[0-9]+\.[0-9]+-private\.[1-9][0-9]*))?')


PUBLISHERS = {
    '.github/workflows/build-release.yml': {'workflow_dispatch'},
    UPSTREAM_DISCOVERY_WORKFLOW: {'workflow_dispatch', 'schedule', 'push'},
    CUSTOM_WORKFLOW: {'workflow_dispatch'},
}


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
