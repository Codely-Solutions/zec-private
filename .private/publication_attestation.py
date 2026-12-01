"""Recognize attestation artifact names and match their lifetime to the unsigned archive."""
from datetime import datetime, timedelta, timezone
import re

from release_metadata import require


ATTESTATION_ARTIFACT = re.compile(
    r'release-attestation-([1-9][0-9]*)(?:-([1-9][0-9]*)-(v[0-9]+\.[0-9]+\.[0-9]+-private\.[1-9][0-9]*))?')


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
