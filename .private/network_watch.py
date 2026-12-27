"""Read-only maintenance evidence. Never load or execute upstream code."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import base64
import json
import os
from pathlib import Path
import re
import subprocess
from urllib.error import HTTPError
from urllib.request import Request, urlopen
from xml.etree import ElementTree

from maintenance_cadence import SDK_ARTIFACTS, SDK_REPOSITORY

APP = 'zodl-inc/zodl-android'
REPOS = (APP, APP + '-wallet-sdk', 'zcash/librustzcash', 'zodl-inc/pczt-ledger',
         'Zondax/ledger-zcash', 'ZcashFoundation/zebra', 'zcash/zips')
SNAP = 'https://central.sonatype.com/repository/maven-snapshots/com/zodl/android'
TOPICS = re.compile(r'\b(?:nu8|v7|zip[- ]?0?(?:219|280)|bonsai|pq|ledger|pczt)\b|post.quantum', re.I)
VERSION = r'\d+\.\d+\.\d+'
LIMIT = 2_000_000


def chain_status(data):
    if not re.fullmatch('[0-9a-f]{64}', data['hash']) or data['hash'] != data['other_hash']:
        return 'block disagreement'
    tip = min(data['light_tip'], data['other_tip'])
    if tip < 1 or data['height'] != min(tip, 3685000):
        return 'invalid height'
    if tip < 3685000:
        return 'pending'
    if data['branch'].lower() != '42e13092':
        return 'branch disagreement'
    return 'confirmed' if tip > 3685000 else 'awaiting successor'


def read(url, head=False):
    with urlopen(Request(url, method='HEAD' if head else 'GET'), timeout=10) as r:
        if r.status != 200 or r.geturl() != url:
            raise ValueError('unexpected response')
        if head:
            return True
        raw = r.read(LIMIT + 1)
        if len(raw) > LIMIT:
            raise ValueError('oversized response')
        return raw


def api(path):
    return json.loads(subprocess.check_output(['gh', 'api', 'repos/' + path],
                                              timeout=20, stderr=subprocess.DEVNULL))


def source(repo):
    commits = api(repo + '/commits?per_page=50')
    releases = api(repo + '/releases?per_page=20')
    tags = api(repo + '/tags?per_page=10')
    return dict(head=commits[0]['sha'], recent_tags={t['name']: t['commit']['sha'] for t in tags},
                releases=[dict(tag=r['tag_name'], preview=r['prerelease'], date=r['published_at'])
                          for r in releases if not r['draft']],
                relevant={c['sha']: c['commit']['message'].splitlines()[0][:160]
                          for c in commits if TOPICS.search(c['commit']['message'])})


def metadata(base, module, suffix=''):
    return ElementTree.fromstring(read(f'{base}/{module}/{suffix}maven-metadata.xml'))


def resolve(xml, line):
    entries = xml.findall('./versioning/snapshotVersions/snapshotVersion')
    versions = {x.findtext('extension'): x.findtext('value') for x in entries
                if not x.findtext('classifier')}
    value = versions.get('aar', '')
    if value != versions.get('pom') or not re.fullmatch(re.escape(line) + r'-\d{8}\.\d{6}-\d+', value):
        raise ValueError('unpaired snapshot')
    return value


def pair(base, module, version):
    preview = base == SNAP
    folder = version + ('-SNAPSHOT' if preview else '')
    build = resolve(metadata(base, module, folder + '/'), version) if preview else version
    url = f'{base}/{module}/{folder}/{module}-{build}'
    try:
        for ext in ('.pom', '.aar'):
            read(url + ext, head=True)
    except HTTPError as exc:
        if exc.code == 404:
            return 'missing'
        raise
    return build


def lines(xml, pinned):
    values = [x.text or '' for x in xml.findall('./versioning/versions/version')]
    floor = tuple(map(int, pinned.split('.')[:2]))
    found = {v.removesuffix('-SNAPSHOT') for v in values if re.fullmatch(VERSION + '-SNAPSHOT', v)
             and tuple(map(int, v.split('.')[:2])) >= floor}
    if not found:
        raise ValueError('no current snapshots')
    return sorted(found, key=lambda v: tuple(map(int, v.split('.'))), reverse=True)[:8]


def sdk(properties):
    version, = re.findall(r'^ZCASH_SDK_VERSION\s*=\s*(' + VERSION + r'(?:-[\w.-]+)?)\s*$',
                      properties, re.M)
    return version


def stable_target():
    tag = api(APP + '/releases/latest')['tag_name']
    if not re.fullmatch(VERSION + r'-\d+', tag):
        raise ValueError('unexpected tag')
    sha = api(APP + '/commits/' + tag)['sha']
    if not re.fullmatch('[0-9a-f]{40}', sha):
        raise ValueError('unexpected revision')
    try:
        raw = read(f'https://raw.githubusercontent.com/{APP}/{sha}/gradle.properties')
    except HTTPError as error:
        if error.code not in (502, 503, 504):
            raise
        # Raw delivery can be unavailable while the exact commit is readable via Contents.
        file = api(f'{APP}/contents/gradle.properties?ref={sha}')
        if (file.get('type') != 'file' or file.get('path') != 'gradle.properties'
                or file.get('encoding') != 'base64' or not 0 < file['size'] <= LIMIT):
            raise ValueError('unexpected Gradle properties metadata')
        raw = base64.b64decode(''.join(file['content'].splitlines()), validate=True)
        if len(raw) != file['size']:
            raise ValueError('incomplete Gradle properties')
    requirement = sdk(raw.decode())
    return dict(tag=tag, sha=sha, sdk=requirement)


def chain():
    script = Path(__file__).with_name('nu8_chain.ps1')
    result = subprocess.run(['pwsh', '-NoProfile', '-File', str(script)],
                            capture_output=True, timeout=85)
    if result.returncode:
        failure = re.fullmatch(rb'chain (light-info|light-tip|explorer-tip|light-block|explorer-block) (0|[1-5][0-9]{2})',
                               result.stderr.strip())
        if failure:
            return dict(unavailable='chain probe', stage=failure[1].decode(), status_code=int(failure[2]) or None)
        result.check_returncode()
    data = json.loads(result.stdout)
    return dict(status=chain_status(data), **data)


def check(fn, *args):
    try:
        return fn(*args)
    except Exception as exc:
        return {'unavailable': type(exc).__name__, 'status_code': getattr(exc, 'code', None)}


def central():
    xml = metadata(SDK_REPOSITORY, SDK_ARTIFACTS[0])
    versions = [x.text or '' for x in xml.findall('./versioning/versions/version')]
    if not versions:
        raise ValueError('empty registry')
    return [v for v in versions if re.fullmatch(VERSION + r'(?:-[\w.-]+)?', v)]


def snapshots(pin):
    return lines(metadata(SNAP, SDK_ARTIFACTS[0]), pin)


def newest(versions):
    stable = [v for v in versions if re.fullmatch(VERSION, v)]
    return max(stable, key=lambda v: tuple(map(int, v.split('.'))), default=None)


def coverage(report):
    gaps = [key for key, value in report.items() if isinstance(value, dict) and 'unavailable' in value]
    gaps.extend(key for key, result in report['triage'].items() if result == 'incomplete coverage')
    if all(key in gaps for key in (*REPOS, 'chain', 'central', 'snapshots', 'stable')):
        return 'unavailable', gaps
    return ('partial' if gaps else 'complete'), gaps


def evaluate(report, pin):
    result = {}
    for name, probes in report.items():
        if not name.startswith(('stable ', 'snapshot ', 'preview ')):
            continue
        values = [probes.get(module) for module in SDK_ARTIFACTS]
        if any(not isinstance(x, str) for x in values):
            result[name] = 'incomplete coverage'
        elif 'missing' in values or len(set(values)) != 1:
            result[name] = 'missing or inconsistent modules'
        elif values[0] == pin:
            result[name] = 'already pinned'
        elif all(re.fullmatch(VERSION, v) for v in (values[0], pin.split('-')[0])) and (
                tuple(map(int, values[0].split('.'))) < tuple(map(int, pin.split('-')[0].split('.')))):
            result[name] = 'older stable'
        elif name.startswith('snapshot ') and re.fullmatch(VERSION + r'-\d{8}\.\d{6}-\d+', pin):
            result[name] = ('review newer build' if values[0].split('-')[1] >= pin.split('-')[1]
                            else 'older build')
        else:
            result[name] = 'review publication'
    return result


def main():
    pin = sdk(Path('gradle.properties').read_text(encoding='utf8'))
    jobs = {repo: (source, repo) for repo in REPOS}
    jobs.update(chain=(chain,), stable=(stable_target,), central=(central,), snapshots=(snapshots, pin),
                shipping=(api, 'Codely-Solutions/zec-private/releases/latest'))
    with ThreadPoolExecutor(max_workers=5) as pool:
        tasks = {key: pool.submit(check, *args) for key, args in jobs.items()}
        report = {key: task.result() for key, task in tasks.items()}
        if 'tag_name' in report['shipping']:
            report['shipping'] = report['shipping']['tag_name']
        targets = []
        if 'sdk' in report['stable']:
            targets.append((SDK_REPOSITORY, report['stable']['sdk'].split('-')[0]))
        if isinstance(report['central'], list):
            latest = newest(report['central'])
            if latest and (SDK_REPOSITORY, latest) not in targets:
                targets.append((SDK_REPOSITORY, latest))
            previews = [v for v in report['central'] if '-' in v and not v.endswith('-SNAPSHOT')]
            targets.extend((SDK_REPOSITORY, v) for v in previews[-2:])
        if isinstance(report['snapshots'], list):
            targets.extend((SNAP, v) for v in report['snapshots'])
        probes = {(base, v, m): pool.submit(check, pair, base, m, v)
                  for base, v in targets for m in SDK_ARTIFACTS}
        for base, version in targets:
            kind = 'snapshot' if base == SNAP else ('preview' if '-' in version else 'stable')
            report[f'{kind} {version}'] = {
                m: probes[base, version, m].result()
                for m in SDK_ARTIFACTS}
    report['triage'] = evaluate(report, pin)
    report['coverage'], report['gaps'] = coverage(report)
    report.update(at=datetime.now(timezone.utc).isoformat(), pinned=pin, revision=os.getenv('GITHUB_SHA'))
    data = json.dumps(report, indent=2)
    Path('network-evidence.json').write_text(data + '\n', encoding='utf8')
    if os.getenv('GITHUB_STEP_SUMMARY'):
        with open(os.environ['GITHUB_STEP_SUMMARY'], 'a', encoding='utf8') as out:
            out.write(f"## Network and SDK evidence ({report['coverage']})\n"
                      f"Chain: {report['chain'].get('status', 'unavailable')}. "
                      'Availability and source signals only. '
                      'Inspect unavailable checks before drawing conclusions.\n\n')
            out.write(''.join('    ' + line + '\n' for line in data.split('\n')))

    if report['coverage'] == 'unavailable':
        raise SystemExit('All network and SDK probes unavailable')


if __name__ == '__main__':
    main()
