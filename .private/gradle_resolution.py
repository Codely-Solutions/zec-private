"""Retry known checksum-pinned Kotlin configuration failures within the same job."""
import hashlib
import os
from http.client import HTTPException
from pathlib import Path
import re
import subprocess
import sys
import time
from urllib.request import urlopen
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
CENTRAL = 'https://repo.maven.apache.org/maven2/'
MISSING = re.compile(r'^\s*(?:> )?Could not find ([\w.-]+):([\w.-]+):([^\s:]+)\.$', re.M)
HTTP_REQUEST_FAILURE = re.compile(r"^[ \t>]*Could not (?:GET|HEAD) .*", re.M)
HTTP_FAILURE_STATUS = re.compile(
    r"^[ \t>]*Could not (?:GET|HEAD) '([^'\r\n]+)'\.[ \t]*\r?\n"
    r"[ \t>]*Received status code (\d{3}) from server:[^\r\n]*$", re.M)
KOTLIN_METADATA_URL = re.compile(
    re.escape(CENTRAL) + r'org/jetbrains/kotlin/([\w.-]+)/(\d+\.\d+\.\d+)/\1-\2\.(?:pom|module)')
UI_BRIDGE_KOTLIN_PLUGIN_POM = CENTRAL + (
    'org/jetbrains/kotlin/kotlin-gradle-plugin/2.2.10/kotlin-gradle-plugin-2.2.10.pom'
)
RATE_LIMIT_BACKOFF_SECONDS = 30
MAX_RATE_LIMIT_RETRIES = 3
CONFIGURATION_429_LINE = re.compile(
    r"A problem occurred configuring (?:root )?project '[^']+'\."
    r"|Could not resolve all artifacts for configuration ':?classpath'\."
    r"|Could not resolve org\.jetbrains\.kotlin:[\w.-]+:\d+\.\d+\.\d+\."
    r"|Required by:"
    r"|buildscript of (?:root )?project '[^']+'(?: > [\w.:-]+)*"
    r"|Repository [\w.-]+ is disabled due to earlier error below:"
    r"|Could not (?:get resource|GET|HEAD) '[^']+'\."
    r"|Received status code 429 from server: .+"
    r"|There (?:is|are) \d+ more failures? with identical causes?\."
)
DEPENDENCY_WRAPPER = re.compile(r"Could not resolve [\w.-]+:[\w.-]+:[\w.+-]+\.")
DISABLED_REPOSITORY = re.compile(r"Repository [\w.-]+ is disabled due to earlier error below:")


def is_disabled_repository_wrapper(lines, index):
    line = lines[index]
    outer_depth = len(line) - len(line.lstrip(' \t'))
    start = index + 1
    while start < len(lines) and lines[start].lstrip().startswith(('Required by:', 'buildscript of ')):
        start += 1
    if start >= len(lines):
        return False
    repository = lines[start]
    if (len(repository) - len(repository.lstrip(' \t')) <= outer_depth
            or not DISABLED_REPOSITORY.fullmatch(repository.strip(' \t>'))):
        return False
    # A sibling failure cannot supply this wrapper's rate limit.
    repository_depth = len(repository) - len(repository.lstrip(' \t'))
    cause = []
    for line in lines[start + 1:]:
        if not line.strip() or len(line) - len(line.lstrip(' \t')) <= repository_depth:
            break
        cause.append(line)
    return bool(HTTP_FAILURE_STATUS.search('\n'.join(cause)))


def run_logged(command):
    process = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    captured = bytearray()
    overflow = False
    try:
        while chunk := process.stdout.read(8192):
            sys.stdout.buffer.write(chunk)
            sys.stdout.buffer.flush()
            if len(captured) + len(chunk) <= 512 * 1024:
                captured.extend(chunk)
            else:
                overflow = True
        return process.wait(), '' if overflow else captured.decode('utf-8', errors='replace')
    finally:
        if process.poll() is None:
            process.terminate()
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=10)
        process.stdout.close()


def pinned_metadata(metadata):
    result = {}
    for component in ET.parse(metadata).findall('.//{*}component'):
        coordinate = tuple(component.get(key) for key in ('group', 'name', 'version'))
        if coordinate[0] != 'org.jetbrains.kotlin':
            continue
        for extension in ('pom', 'module'):
            for artifact in component.findall('{*}artifact'):
                if artifact.get('name') == f'{coordinate[1]}-{coordinate[2]}.{extension}':
                    hashes = {value.get('value') for value in artifact.findall('{*}sha256')}
                    if hashes and all(re.fullmatch('[a-f0-9]{64}', value or '') for value in hashes):
                        result[coordinate] = (extension, hashes)
            if coordinate in result:
                break
    return result


def recoverable(log, metadata):
    log = re.sub(r'\x1b\[[0-?]*[ -/]*[@-~]', '', log)
    if (not re.search(r"Could not resolve all artifacts for configuration ':?classpath'\.", log)
            or 'A problem occurred configuring ' not in log):
        return {}
    if re.search(r'(?im)^> Task .* FAILED|Execution failed for task|Dependency verification failed|'
                 r'checksum|signature verification|lock state|lockfile|compilation error|'
                 r'Could not GET|Could not HEAD|timed out|Connection refused|SSL.*Exception', log):
        return {}
    missing = set(MISSING.findall(log))
    if not 1 <= len(missing) <= 8:
        return {}
    pins = pinned_metadata(metadata)
    if any(group != 'org.jetbrains.kotlin' or not re.fullmatch(r'\d+\.\d+\.\d+', version)
           or coordinate not in pins for coordinate in missing for group, _, version in [coordinate]):
        return {}
    return {coordinate: pins[coordinate] for coordinate in sorted(missing)}


def is_ui_bridge_command(command):
    if not command:
        return False
    executable, *arguments = command
    if executable == './gradlew' and arguments == [
        '-p', '.private/ui-bridge', '--no-daemon', '--no-watch-fs', 'assembleDebug',
    ]:
        return True
    return (
        executable in {str(ROOT / 'gradlew'), str(ROOT / 'gradlew.bat')}
        and arguments[:-1] == ['-p', str(ROOT / '.private/ui-bridge'), '--no-daemon', '--no-watch-fs',
                               '--dependency-verification', 'strict']
        and arguments[-1:] in (['assembleDebug'], ['help'])
    )


def rate_limited_before_tasks(log, metadata, *, command=None):
    log = re.sub(r'\x1b\[[0-?]*[ -/]*[@-~]', '', log).replace('\r\n', '\n')
    heading = '* What went wrong:\n'
    if log.count(heading) != 1:
        return None
    failure, separator, _ = log.split(heading, 1)[1].partition('\n* Try:\n')
    # Gradle's --profile advisory can be interleaved with the failure paragraph.
    profile_advisory = 'A fine-grained performance profile is available: use the --scan option.'
    failure = '\n'.join(line for line in failure.splitlines() if line != profile_advisory)
    summaries = re.findall(r'^[^ \t>\n].*$', failure, re.M)
    if (not separator or len(summaries) != 1
            or not summaries[0].startswith('A problem occurred configuring ')
            or not re.search(r"^> Could not resolve all artifacts for configuration ':?classpath'\.$", failure, re.M)
            or MISSING.search(log)
            or re.search(r'(?im)^> Task |Execution failed for task|Dependency verification failed|'
                         r'checksum|signature verification|lock state|lockfile|compilation error|'
                         r'timed out|Connection refused|SSL.*Exception', log)):
        return None
    failures = HTTP_FAILURE_STATUS.findall(failure)
    if not 1 <= len(failures) <= 8 or len(failures) != len(HTTP_REQUEST_FAILURE.findall(log)):
        return None
    lines = failure.splitlines()
    for index, raw_line in enumerate(lines):
        line = raw_line.strip(' \t>')
        if not line or CONFIGURATION_429_LINE.fullmatch(line):
            continue
        if not DEPENDENCY_WRAPPER.fullmatch(line) or not is_disabled_repository_wrapper(lines, index):
            return None
    resource_urls = set(re.findall(r"Could not get resource '([^']+)'\.", failure))
    if not resource_urls.issubset(url for url, _ in failures):
        return None
    pins = pinned_metadata(metadata)
    limited = set()
    for url, status in failures:
        match = KOTLIN_METADATA_URL.fullmatch(url)
        if status != '429' or match is None:
            return None
        coordinate = ('org.jetbrains.kotlin', *match.groups())
        # The retained bridge caller predates the canonical pin for this coordinate.
        # Admit only the observed POM 429 and let the unchanged Gradle command resolve it.
        if coordinate not in pins and not (
            url == UI_BRIDGE_KOTLIN_PLUGIN_POM
            and summaries[0] == "A problem occurred configuring root project 'UiBridge'."
            and is_ui_bridge_command(command)
        ):
            return None
        limited.add(coordinate)
    if len(limited) == 1:
        return limited.pop()
    return None


def verify_metadata(coordinate, pin, timeout):
    group, name, version = coordinate
    base = CENTRAL + f'{group.replace(".", "/")}/{name}/{version}/{name}-{version}'
    extension, hashes = pin
    try:
        deadline = time.monotonic() + timeout
        for suffix in dict.fromkeys(('pom', extension)):
            url = base + '.' + suffix
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                return False
            with urlopen(url, timeout=remaining) as response:
                data = response.read(512 * 1024 + 1)
                if response.status != 200 or response.geturl() != url or len(data) > 512 * 1024:
                    return False
                if suffix == extension and hashlib.sha256(data).hexdigest() not in hashes:
                    return False
        return True
    except (OSError, ValueError, HTTPException):
        return False


def run_with_recovery(command, *, metadata=ROOT / 'gradle/verification-metadata.xml',
                      runner=run_logged, verify=verify_metadata, sleep=time.sleep, rate_limit_only=False):
    code, log = runner(command)
    if code == 0 or any(value in command for value in ('--refresh-dependencies', '--offline',
                                                     '--write-locks', '--write-verification-metadata')):
        return code
    retried = set()
    for _ in range(MAX_RATE_LIMIT_RETRIES):
        try:
            coordinate = rate_limited_before_tasks(log, metadata, command=command)
        except (OSError, ET.ParseError):
            return code
        if coordinate is None:
            break
        if coordinate in retried:
            return code
        retried.add(coordinate)
        print(f"Maven Central returned HTTP 429 for Kotlin metadata at {':'.join(coordinate)} before tasks. "
              f"Retrying the same Gradle command after {RATE_LIMIT_BACKOFF_SECONDS}s "
              f"({len(retried)}/{MAX_RATE_LIMIT_RETRIES}).", flush=True)
        sleep(RATE_LIMIT_BACKOFF_SECONDS)
        code, log = runner(command)
        if code == 0:
            return code
    if retried or rate_limit_only:
        return code
    try:
        missing = recoverable(log, metadata)
    except (OSError, ET.ParseError):
        return code
    deadline = time.monotonic() + 30
    for coordinate, hashes in missing.items():
        remaining = deadline - time.monotonic()
        if remaining <= 0 or not verify(coordinate, hashes, min(10, remaining)):
            return code
    if not missing:
        return code
    print('Kotlin POMs available and pinned metadata verified; refreshing this Gradle command once.', flush=True)
    return runner([command[0], '--refresh-dependencies', *command[1:]])[0]


def run_command(command, *, rate_limit_only, attempts_file):
    attempts = 0

    def counted_runner(arguments):
        nonlocal attempts
        attempts += 1
        return run_logged(arguments)

    code = run_with_recovery(command, rate_limit_only=rate_limit_only, runner=counted_runner)
    if attempts_file:
        Path(attempts_file).write_text(str(attempts) + '\n', encoding='utf-8')
    return code


if __name__ == '__main__':
    command = sys.argv[1:]
    rate_limit_only = command[:1] == ['--rate-limit-only']
    if rate_limit_only:
        command = command[1:]
    if command[:1] == ['--']:
        command = command[1:]
    if not command or Path(command[0]).name not in {'gradlew', 'gradlew.bat', 'gradle', 'gradle.bat'}:
        raise SystemExit('Pass the existing Gradle command after --')
    raise SystemExit(run_command(
        command, rate_limit_only=rate_limit_only, attempts_file=os.environ.get('ZEC_GRADLE_ATTEMPTS_FILE'),
    ))
