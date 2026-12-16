"""Calendar and reviewed security eligibility for hosted maintenance releases."""
import base64
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
from urllib.error import HTTPError
from urllib.request import Request, urlopen

from release_metadata import require

FIRST_WINDOW = datetime(2026, 12, 1, 9, tzinfo=timezone.utc)
REVIEW = '.private/security-maintenance.json'
PATCH = '.private/security-maintenance.patch'
MARKER = '.private/maintenance-candidate.json'
WALLET_TAG = re.compile(r'v\d+\.\d+\.\d+-private\.[1-9]\d*')
# Keep this in sync with the forked candidate's SDK runtime, including direct Slipstream.
SDK_ARTIFACTS = ('zcash-android-sdk', 'zcash-android-backend', 'zcash-android-sdk-incubator',
                 'lightwallet-client', 'zcash-android-sdk-slipstream')
SDK_REPOSITORY = 'https://repo.maven.apache.org/maven2/com/zodl/android'


def window(now=None):
    now = (now or datetime.now(timezone.utc)).astimezone(timezone.utc)
    start = now.replace(day=1, hour=9, minute=0, second=0, microsecond=0)
    if now < start:
        start = start.replace(year=start.year - (start.month == 1), month=(start.month - 2) % 12 + 1)
    return start if start >= FIRST_WINDOW else None


def published_wallets(metadata):
    return [release for page in metadata.api('/releases?per_page=100', paginated=True) for release in page
            if not release['draft'] and not release['prerelease'] and WALLET_TAG.fullmatch(release['tag_name'])]


def routine_window(root, metadata, now=None):
    cutoff = window(now)
    if cutoff is None:
        return None
    for release in published_wallets(metadata):
        if datetime.fromisoformat(release['published_at']) < cutoff:
            continue
        evidence = root / '.private/release-evidence' / (release['tag_name'] + '.json')
        if evidence.is_file():
            record = json.loads(evidence.read_bytes())
            apks = [asset for asset in release['assets'] if asset['name'] == 'zec-private-latest.apk']
            if (record.get('maintenance', {}).get('kind') in ('security', 'custom') and len(apks) == 1
                    and apks[0].get('digest') == 'sha256:' + record['apk_sha256']):
                continue
        return None
    return cutoff


def sdk_ready_commit(tag, upstream_api):
    from sync import OFFICIAL

    repository = f'repos/{OFFICIAL}'
    commit = upstream_api(f'{repository}/commits/{tag}')['sha']
    require(re.fullmatch(r'[a-f0-9]{40}', commit), 'Expected an exact upstream commit')
    properties = upstream_api(f'{repository}/contents/gradle.properties?ref={commit}')
    require(properties.get('encoding') == 'base64', 'Expected upstream Gradle properties as base64')
    text = base64.b64decode(''.join(properties['content'].splitlines()), validate=True).decode('utf-8')
    versions = re.findall(r'^ZCASH_SDK_VERSION[ \t]*=[ \t]*([^\r\n]*)', text, re.MULTILINE)
    require(len(versions) == 1, 'Expected one upstream SDK version')
    version = re.fullmatch(r'([0-9]+\.[0-9]+\.[0-9]+)(?:-SNAPSHOT)?', versions[0].strip())
    require(version is not None, 'Upstream SDK version requires review')
    stable = version[1]
    retried = False
    for artifact in SDK_ARTIFACTS:
        for extension in ('pom', 'aar'):
            name = f'{artifact}-{stable}.{extension}'
            url = f'{SDK_REPOSITORY}/{artifact}/{stable}/{name}'
            while True:
                try:
                    with urlopen(Request(url, method='HEAD'), timeout=10) as response:
                        require(response.status == 200 and response.geturl() == url,
                                'Unexpected Maven Central SDK artifact response')
                    break
                except HTTPError as error:
                    with error:
                        if error.url != url:
                            raise
                        if error.code == 404:
                            print(f'Upstream {tag} remains queued. Maven Central has not published {name}.')
                            return None
                        if error.code != 429 or retried:
                            raise
                        delay = (error.headers or {}).get('Retry-After', '30').strip()
                        if not re.fullmatch(r'[0-9]{1,2}', delay) or int(delay) > 60:
                            raise
                    # Bound the total delay across the complete set of modules.
                    retried = True
                    time.sleep(max(1, int(delay)))
    return commit


def security_review(root, metadata, advisory_api):
    review = json.loads((root / REVIEW).read_bytes())
    if review is None:
        return None
    tag = review['affected_release']
    require(WALLET_TAG.fullmatch(tag), 'Security review requires an exact affected wallet release')
    latest = metadata.api('/releases/latest')
    if latest['tag_name'] != tag:
        return None
    require(re.fullmatch(r'GHSA(?:-[a-z0-9]{4}){3}', review['advisory'])
            and re.fullmatch(r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', review['advisory_repository'])
            and review['scope'] in ('wallet', 'release-pipeline')
            and all(isinstance(review[key], str) and review[key].strip() for key in ('exposure', 'fix')),
            'Security review requires upstream provenance, exposure and supported fix evidence')
    evidence = json.loads((root / '.private/release-evidence' / (tag + '.json')).read_bytes())
    require(evidence['source_sha'] == review['affected_source'], 'Security review names a different shipped source')
    apks = [asset for asset in latest['assets'] if asset['name'] == 'zec-private-latest.apk']
    require(len(apks) == 1 and apks[0].get('digest') == 'sha256:' + evidence['apk_sha256'],
            'Security review requires the exact verified public APK')
    advisory = advisory_api(f"repos/{review['advisory_repository']}/security-advisories/{review['advisory']}")
    require(advisory['ghsa_id'] == review['advisory'] and advisory['state'] == 'published'
            and not advisory['withdrawn_at'] and advisory['updated_at'] == review['advisory_updated_at'],
            'Security review requires the exact current published upstream advisory')
    require(hashlib.sha256((root / PATCH).read_bytes()).hexdigest() == review['patch_sha256'],
            'Reviewed security patch digest mismatch')
    return review


def git(root, *args, env=None, data=None):
    return subprocess.check_output(['git', *args], cwd=root, env=env, input=data, timeout=45)


def security_patch_scope(paths):
    require(paths and all(not path.startswith(('.github/', '.private/')) and path not in ('.github', '.private', 'LICENSE')
                          for path in paths), 'Security patch may change product or build inputs only')


def verify_security_child(source, controller, root):
    from acceptance_policy import verify_canonical_patch

    def read(revision, path):
        return git(root, 'show', f'{revision}:{path}')

    review = json.loads(read(controller, REVIEW))
    require(isinstance(review, dict), 'Security candidate needs a protected review')
    expected = dict(kind='security', advisory=review['advisory'], affected_release=review['affected_release'],
                    patch_sha256=review['patch_sha256'])
    require(json.loads(read(source, MARKER)) == expected, 'Security candidate differs from the protected review')
    require(git(root, 'rev-list', '--parents', '-n', '1', source).decode().split() == [source, controller],
            'Expected a single exact security candidate parent')
    patch = read(controller, PATCH)
    require(hashlib.sha256(patch).hexdigest() == review['patch_sha256'], 'Reviewed security patch digest mismatch')
    require(re.fullmatch(r'[a-f0-9]{40}', review['affected_source']), 'Exact affected source required')
    require(not git(root, 'diff', '--name-only', review['affected_source'], controller, '--', '.',
                    ':(exclude).github', ':(exclude).private', ':(exclude)docs', ':(exclude)README.md'),
            'Main contains unrelated product changes since the reviewed release')
    with tempfile.TemporaryDirectory(dir=os.environ.get('RUNNER_TEMP')) as scratch:
        env = dict(os.environ, GIT_INDEX_FILE=str(Path(scratch) / 'index'))
        git(root, 'read-tree', controller, env=env)
        git(root, 'apply', '--cached', '-', env=env, data=patch)
        tree = git(root, 'write-tree', env=env).decode().strip()
        paths = git(root, 'diff', '--no-renames', '--name-only', '-z', controller, tree).decode().split('\0')
        security_patch_scope([path for path in paths if path])
        derived = (MARKER, '.private/candidate.json', '.private/source-state.json',
                   '.private/fork.patch', '.private/release-revision.json', 'gradle.properties')
        require(not git(root, 'diff', '--name-only', tree, source, '--', '.',
                        *(':(exclude)' + path for path in derived)), 'Security candidate adds unreviewed changes')
        require(not git(root, 'ls-tree', '--name-only', source, '--', '.private/candidate.json'),
                'Security candidate must not include an upstream update')
        version = rb'^ZCASH_VERSION_CODE=\d+$'
        old, new = (read(revision, 'gradle.properties') for revision in (tree, source))
        require(len(re.findall(version, old, re.M)) == len(re.findall(version, new, re.M)) == 1
                and re.sub(version, b'', old, flags=re.M) == re.sub(version, b'', new, flags=re.M),
                'Security candidate changes Gradle settings outside the reviewed patch')
    state = json.loads(read(controller, '.private/upstream.json'))
    prior = json.loads(read(controller, '.private/release-revision.json'))['private_revision']
    revised = json.loads(read(source, '.private/release-revision.json'))
    require(set(revised) == {'private_revision'} and type(revised['private_revision']) is int
            and prior < revised['private_revision'] <= 999
            and state['versionCode'] < int(re.search(rb'^ZCASH_VERSION_CODE=(\d+)$', new, re.M)[1]) <= 2_100_000_000,
            'Security candidate must advance the release version')
    verify_canonical_patch(source, controller, state['sha'], root)
    return expected


def changed_marker(root, source, controller, path):
    if (git(root, 'diff', '--name-only', controller, source, '--', path)
            and git(root, 'ls-tree', '--name-only', source, '--', path)):
        return json.loads(git(root, 'show', f'{source}:{path}'))
    return {}


def admit_cadence(root, source, controller, metadata, advisory_api, *, preflight_only=False, reuse_admission=False):
    from custom_release import MARKER as CUSTOM_MARKER, require_dispatch

    if changed_marker(root, source, controller, CUSTOM_MARKER):
        require_dispatch(source, controller, metadata, publish=not preflight_only, preflight_only=preflight_only)
        return
    require(not preflight_only, 'Hosted preflight requires a prepared custom candidate')
    maintenance = changed_marker(root, source, controller, MARKER)
    if maintenance.get('kind') == 'security':
        review = security_review(root, metadata, advisory_api)
        require(review is not None and review['advisory'] == maintenance['advisory'],
                'Security review is no longer eligible for the shipped release')
        return
    require(os.environ.get('GITHUB_EVENT_NAME') != 'push', 'Security review push cannot admit routine maintenance')
    cutoff = routine_window(root, metadata)
    require(cutoff is not None, 'Monthly routine release window is not due')
    if not reuse_admission:
        require(os.environ.get('SELECTED_MONTHLY_CUTOFF') == cutoff.isoformat(),
                'Monthly cutoff changed after candidate selection. Use fresh discovery for the current window.')
    upstream = changed_marker(root, source, controller, '.private/candidate.json')
    require(upstream or maintenance.get('kind') == 'gradle-wrapper-patch',
            'Expected a prepared routine maintenance candidate')
    if upstream:
        require(datetime.fromisoformat(upstream['published_at']) <= cutoff,
                'Upstream release arrived after the monthly cutoff')
    head = upstream.get('wrapper_head') or maintenance.get('proposal_head')
    if head:
        require(re.fullmatch(r'[a-f0-9]{40}', head), 'Exact wrapper proposal head required')
        date = metadata.api('/commits/' + head)['commit']['committer']['date']
        require(datetime.fromisoformat(date) <= cutoff, 'Wrapper update arrived after the monthly cutoff')


def main():
    from maintenance_watch import WrapperUpdate, api, verified_wrapper
    from prepare_maintenance import prepare, prepare_security
    from release_metadata import Metadata
    import sync

    root = sync.ROOT
    metadata = Metadata()
    controller = os.environ['GITHUB_SHA']
    current = json.loads((root / '.private/upstream.json').read_bytes())['tag']
    latest = sync.discover()
    if latest and sync.version(latest['tag_name']) > sync.version(current):
        print(f"Discovered stable upstream {latest['tag_name']}.")
    review = security_review(root, metadata, api)
    if review:
        source = prepare_security(review, controller, metadata)
        sync.output(source_sha=source)
        return
    if os.environ.get('GITHUB_EVENT_NAME') == 'push':
        return
    cutoff = routine_window(root, metadata)
    if cutoff is None:
        print('Routine changes remain queued in the upstream release history and open proposals.')
        return
    watched_cutoff = os.environ.get('WATCHED_MONTHLY_CUTOFF')
    require(watched_cutoff, 'Expected the UTC cutoff from the maintenance watcher')
    if watched_cutoff != cutoff.isoformat():
        print('The monthly cutoff advanced during discovery. The next watch will select the complete routine batch.')
        return
    if latest and datetime.fromisoformat(latest['published_at']) > cutoff:
        latest = sync.discover(cutoff)
    proposal, head = os.environ['PROPOSAL'], os.environ['PROPOSAL_HEAD']
    upstream_commit = None
    if latest and sync.version(latest['tag_name']) > sync.version(current):
        upstream_commit = sdk_ready_commit(latest['tag_name'], sync.gh)
    if upstream_commit:
        wrapper = None
        if proposal:
            number = int(proposal)
            repo_id = metadata.api('')['id']
            release, properties = verified_wrapper(metadata.repo, number, controller, head, repo_id)
            wrapper = WrapperUpdate(release, properties, head, number, repo_id)
        sync.main(latest, wrapper, expected_commit=upstream_commit)
    elif proposal:
        sync.output(source_sha=prepare(proposal, head, controller))


if __name__ == '__main__':
    main()
