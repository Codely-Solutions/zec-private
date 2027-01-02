"""Bounded read-only verification of release producer and fixture identities."""
import json,os,re,subprocess,time
GH=r"C:\Program Files\GitHub CLI\gh.exe" if os.name == 'nt' else 'gh'
def require(condition, message):
    if not condition:
        raise ValueError(message)


MAX_PRODUCTION_ARCHIVE = 64 * 1024**2
MAX_SIGNED_APK = 96 * 1024**2
LAST_LEGACY_REVISION = 54
PRODUCT_NAME = rb'^ZCASH_VERSION_NAME=([^\r\n]*)(?=\r?$)'


def version_lines(body):
    # Kotlin lineSequence accepts CR, LF and CRLF only.
    return [line for line in re.split(r'\r\n?|\n', body or '') if line.startswith('Android versionCode:')]


def matches_updater_code(body, code):
    return version_lines(body) == [f'Android versionCode: {code}']


def public_checksum(digest):
    return f'{digest}  zec-private-latest.apk\n'.encode('ascii')


def product_version(properties):
    names = re.findall(PRODUCT_NAME, properties, re.M)
    require(len(names) == 1 and re.fullmatch(rb'(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}', names[0]),
            'Expected one semantic product version')
    return tuple(map(int, names[0].split(b'.')))


def next_product(properties, prior, base=None):
    """Use the controller version even when importing a newer upstream wallet."""
    major, minor, patch = product_version(properties if base is None else base)
    name = '1.0.0' if prior <= LAST_LEGACY_REVISION else f'{major}.{minor}.{patch + 1}'
    product_version(properties)
    return re.sub(PRODUCT_NAME, b'ZCASH_VERSION_NAME=' + name.encode(), properties, flags=re.M)


def verify_product(previous, candidate, prior, *, custom=False):
    actual = product_version(candidate)
    expected = product_version(next_product(previous, prior))
    require(actual == expected or (custom and prior > LAST_LEGACY_REVISION and actual > expected),
            'Invalid product version progression')


def wallet_release_versions(pages):
    versions = []
    for release in (item for page in pages for item in page):
        match = re.fullmatch(r'v[0-9]+\.[0-9]+\.[0-9]+-private\.([1-9][0-9]*)', release['tag_name'])
        if not match:
            continue
        codes = [m[1] for line in version_lines(release.get('body'))
                 if (m := re.fullmatch(r'Android versionCode: 0*([1-9][0-9]*)[ \t]*', line))]
        require(len(codes) <= 1, 'Ambiguous published Android versionCode')
        versions.append((int(match[1]), int(codes[0]) if codes else 0))
    return versions


def next_release_version(versions, current_revision, current_code, upstream_build):
    revision = max([current_revision] + [item[0] for item in versions]) + 1
    code = max(max([current_code] + [item[1] for item in versions]) + 1, upstream_build * 1000 + revision)
    require(1 <= revision <= 999 and 1 <= code <= 2_100_000_000, 'Release version outside reviewed bounds')
    return revision, code


def reserved_release_versions(metadata):
    refs = metadata.api('/git/matching-refs/heads/testnet-claims/release-')
    pattern = r'refs/heads/testnet-claims/release-([1-9][0-9]*)(?:-preclaim-recovery)?'
    return sorted({(0, int(match[1])) for row in refs if (match := re.fullmatch(pattern, row['ref']))})


class Metadata:
    def __init__(self, repo="Codely-Solutions/zec-private", gh=GH, seconds=180):
        require(re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", repo), "Invalid repository")
        require(0 < seconds <= 180, "Metadata deadline must be bounded")
        self.repo, self.gh = "repos/" + repo, gh
        self.deadline = time.monotonic() + seconds

    def api(self, path, paginated=False):
        remaining = self.deadline - time.monotonic()
        require(remaining > 0, 'GitHub metadata preparation deadline expired')
        command = [self.gh, 'api', self.repo + path]
        if paginated:
            command += ['--paginate', '--slurp']
        return json.loads(subprocess.check_output(command, text=True, timeout=min(45, remaining)))

    def pages(self, path, key):
        path += ('&' if '?' in path else '?') + 'per_page=100'
        return [item for page in self.api(path, True) for item in page[key]]

    def producer(self, run_id, source_sha, workflow, job_name, artifact_name, allow_pending=False):
        require(type(run_id) is int and run_id > 0 and re.fullmatch(r'[0-9a-f]{40}', source_sha),
                'Exact producer run and source SHA required')
        run = self.api('/actions/runs/' + str(run_id))
        require(run['id'] == run_id and run['path'] == '.github/workflows/' + workflow
            and run['head_branch'] == 'main' and run['event'] == 'workflow_dispatch'
            and run['head_sha'] == source_sha, 'Exact workflow/main/dispatch/source identity required')
        complete = run['status'] == 'completed' and run['conclusion'] == 'success'
        pending = allow_pending and run['status'] != 'completed' and run['conclusion'] is None
        require(complete or pending, 'Producer run must pass; only visual may precede production completion')
        jobs = self.pages('/actions/runs/' + str(run_id) + '/jobs?filter=latest', 'jobs')
        matching = [job for job in jobs if job['name'] == job_name]
        require(len(matching) == 1 and matching[0]['status'] == 'completed'
            and matching[0]['conclusion'] == 'success'
            and matching[0]['run_id'] == run_id
            and matching[0]['head_sha'] == source_sha, 'Exact artifact producer job must have succeeded')
        # A rerun can leave a successful sibling job on its original attempt.
        attempt = matching[0].get('run_attempt')
        require(type(attempt) is int and type(run.get('run_attempt')) is int and 0 < attempt <= run['run_attempt'],
                'Invalid producer job attempt')
        artifacts = self.pages('/actions/runs/' + str(run_id) + '/artifacts', 'artifacts')
        matching_artifacts = [item for item in artifacts if item['name'] == artifact_name]
        require(len(matching_artifacts) == 1, 'Artifact name must be unambiguous')
        artifact = matching_artifacts[0]
        require(not artifact['expired'] and artifact['size_in_bytes'] > 0
            and re.fullmatch(r'sha256:[0-9a-f]{64}', artifact.get('digest') or '')
            and artifact['workflow_run']['id'] == run_id
            and artifact['workflow_run']['head_sha'] == source_sha, 'Artifact digest/run/source binding missing')
        proof = dict(workflow=workflow, event=run['event'], head_branch=run['head_branch'],
            head_sha=source_sha, run_id=run_id, run_attempt=run['run_attempt'], status=run['status'],
            conclusion=run['conclusion'], producer_job_id=matching[0]['id'], producer_job_name=job_name,
            producer_job_attempt=attempt, producer_job_conclusion='success', artifact_name=artifact_name)
        return run, {key: artifact[key] for key in ('id', 'digest', 'size_in_bytes')}, proof

    def verify_asset(self, binding):
        require(isinstance(binding, dict) and type(binding.get('release_asset_id')) is int
            and binding['release_asset_id'] > 0 and type(binding.get('size_in_bytes')) is int
            and binding['size_in_bytes'] > 0 and re.fullmatch(r'sha256:[0-9a-f]{64}', binding.get('digest', '')),
            'Verified maintenance asset binding required')
        live = self.api('/releases/assets/' + str(binding['release_asset_id']))
        require(live['id'] == binding['release_asset_id'] and live['size'] == binding['size_in_bytes']
            and live.get('digest') == binding['digest'] and live['state'] == 'uploaded',
            'Live maintenance asset differs from verified byte binding')
