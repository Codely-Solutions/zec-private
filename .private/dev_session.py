"""Related development checks in one disposable guarded checkout.

Run: python -B .private/dev_session.py manifest.json --evidence DIRECTORY
Manifest: {source, operations: [{source: full_commit, config: {tasks, init_scripts,
properties}, seconds}], seconds, idle_seconds, reserve_bytes}. Optional inbox is
a directory containing sequential 0001.json operation messages and finish.json.
Only committed public source is admitted. This helper does not sign or launch guests.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

GUARDS = Path(r'C:\Users\User\.codex\workflow-guards')
JDK = Path(r'C:\Users\User\.codex\cache\jdks\temurin-25.0.5+8')
SDK = Path(r'C:\Android\Sdk')
PREVIEW_TASK = ':app:assembleZcashmainnetFossDebug'
PREVIEW_SCRIPT = '.private/style-comparison/include.gradle'
PREVIEW_OUTPUT = Path('builds/app/outputs/apk/zcashmainnetFoss/debug')
PREVIEW_MAX_BYTES = 300 * 1024**2
VERIFICATION_METADATA_MAX_BYTES = 4*1024**2


def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(',', ':')).encode()).hexdigest()


def write_once(path, value):
    with path.open('x', encoding='utf-8') as stream:
        json.dump(value, stream, indent=2)
        stream.write('\n')


def git(source, *args):
    return subprocess.check_output(['git', '-c', 'core.autocrlf=false', '-C', str(source), *args],
                                   timeout=60, stderr=subprocess.STDOUT).decode().strip()


def pin(source, commit):
    if not isinstance(commit, str) or not re.fullmatch('[0-9a-f]{40}', commit):
        raise ValueError('Operation requires a full commit hash')
    if git(source, 'rev-parse', commit + '^{commit}') != commit:
        raise ValueError('Source commit mismatch')
    if re.search(r'(?m)^120000 ', git(source, 'ls-tree', '-r', commit)):
        raise ValueError('Guarded checkout cannot contain symbolic links')
    return commit


JVM_SUITES = {
    ':wallet-foundation-lib:test', ':receive-ui-lib:testAndroidHostTest', ':preference-api-lib:jvmTest',
    ':configuration-api-lib:jvmTest', ':crash-lib:jvmTest', ':spackle-lib:jvmTest',
}


def is_jvm_test_task(task):
    return (isinstance(task, str) and bool(re.fullmatch(r':[\w:-]+', task)) and
            (task.endswith('UnitTest') or task in JVM_SUITES))


def test_reports(root, tasks):
    for task in dict.fromkeys(tasks):
        if is_jvm_test_task(task):
            parts = task.lstrip(':').split(':')
            module = Path(*parts[:-1]) if len(parts) > 1 else Path('root')
            results = root/'builds'/module/'test-results'/parts[-1]
            for report in sorted(results.glob('TEST-*.xml')):
                yield task, report


def diagnostic_xml(root, report):
    if not report.resolve().is_relative_to((root/'builds').resolve()) or not report.is_file():
        return b''
    with report.open('rb') as stream:
        data = stream.read(1048577)
    return data if len(data) <= 1048576 and b'<!DOCTYPE' not in data and b'\0' not in data else b''


def nested_errors(trace):
    """Keep exception types and source locations without nested messages or arguments."""
    hints = []
    for raw in (trace or '').splitlines():
        line = raw.strip()
        match = re.match(r'(?:Suppressed|Caused by): ([\w.$]+)(?:$|:)', line)
        if match:
            if len(hints) == 4:
                break
            hints.append(dict(type=match[1][:160]))
        elif hints and 'source' not in hints[-1]:
            frame = re.fullmatch(r'at co\.electriccoin\.zcash\.[\w.$-]+\(([\w.-]+\.(?:kt|java):[0-9]+)\)', line)
            if frame:
                hints[-1]['source'] = frame[1][:160]
    return hints


def failure_diagnostics(root, tasks, previous, outcomes):
    """Local hints only. Never attribute cached XML to a failed invocation."""
    failures = []
    for task, report in test_reports(root, tasks):
        if f'> Task {task} FAILED' not in outcomes:
            continue
        try:
            data = diagnostic_xml(root, report)
            if not data or previous.get(report) == hashlib.sha256(data).digest():
                continue
            for case in ET.fromstring(data).iter('testcase'):
                for error in case:
                    if error.tag in ('failure', 'error'):
                        failures.append(dict(task=task, suite=report.stem[:256], test=case.get('name', '')[:256],
                                             message=error.get('message', '')[:1024], nested=nested_errors(error.text)))
                        if len(failures) == 8:
                            return failures
        except (OSError, ET.ParseError, ValueError, LookupError, RuntimeError):
            continue
    return failures


def gradle(root, config, jdk):
    if set(config) - {'tasks', 'init_scripts', 'properties', 'tests', 'write_verification_metadata', 'export_preview'}:
        raise ValueError('Unsupported Gradle configuration')
    if 'write_verification_metadata' in config and config['write_verification_metadata'] != ['sha256']:
        raise ValueError('Dependency verification generation accepts only [sha256]')
    tasks = config.get('tasks', [])
    if not tasks or any(not re.fullmatch(r':[\w:-]+', task) or not (
            'Debug' in task or is_jvm_test_task(task) or task == ':detektAll'
    ) for task in tasks):
        raise ValueError('Explicit debug, unit-test or Detekt analysis tasks required')
    scripts = config.get('init_scripts', [])
    if 'export_preview' in config:
        if (config['export_preview'] is not True or tasks[-1] != PREVIEW_TASK or
                PREVIEW_SCRIPT not in scripts or 'write_verification_metadata' in config):
            raise ValueError('Preview export requires the style host and a final mainnet FOSS debug build')
        if any((root/PREVIEW_OUTPUT).glob('*.apk')):
            raise ValueError('Preview output must be fresh')
    for script in scripts:
        path = Path(script)
        if path.is_absolute() or '..' in path.parts or not (root/'src'/path).is_file():
            raise ValueError('Init scripts must be committed checkout files')
        git(root/'src', 'ls-files', '--error-unmatch', script)
    properties = config.get('properties', {})
    if any(not re.fullmatch(r'[\w.]+', key) or not isinstance(value, str) for key, value in properties.items()):
        raise ValueError('Invalid Gradle properties')
    tests = config.get('tests', [])
    unit_tasks = {task for task in tasks if is_jvm_test_task(task)}
    # Keep test JVMs from competing with each other or with preview dex merging.
    serialize_tests = bool(unit_tasks) and (len(unit_tasks) > 1 or not tests or PREVIEW_TASK in tasks)
    workers = ['--max-workers=1', '--no-parallel'] if serialize_tests else ['--max-workers=2']
    heap = '-Xms96m -Xmx2560m -XX:ActiveProcessorCount=3' if serialize_tests else '-Xmx3g'
    args = [str(jdk/'bin/java.exe'), '-classpath', str(root/'src/gradle/wrapper/gradle-wrapper.jar'),
            'org.gradle.wrapper.GradleWrapperMain', '--project-cache-dir', str(root/'project-cache'),
            '-I', str(root/'outputs.gradle'), '--no-daemon', '--no-watch-fs', *workers,
            '--stacktrace', f'-Dorg.gradle.jvmargs={heap} -XX:MaxMetaspaceSize=1g -XX:+ExitOnOutOfMemoryError -XX:-HeapDumpOnOutOfMemoryError',
            '-Pkotlin.compiler.execution.strategy=in-process']
    for script in scripts:
        args += ['-I', script]
    if 'write_verification_metadata' in config:
        args += ['--write-verification-metadata', 'sha256']
    for test in tests:
        if not isinstance(test, str) or not re.fullmatch(r'[\w.$*]+', test):
            raise ValueError('Invalid test filter')
    if tests and not unit_tasks:
        raise ValueError('Test filters require an explicit JVM test task')
    args += ['-P'+key+'='+value for key, value in sorted(properties.items())]
    for task in tasks:
        args.append(task)
        if task in unit_tasks:
            for test in tests:
                args += ['--tests', test]
    return args


def read_verification_metadata(metadata):
    if metadata.stat().st_size > VERIFICATION_METADATA_MAX_BYTES:
        raise ValueError('Verification metadata exceeds 4 MiB')
    with metadata.open('rb') as stream:
        data = stream.read(VERIFICATION_METADATA_MAX_BYTES + 1)
    if len(data) > VERIFICATION_METADATA_MAX_BYTES:
        raise ValueError('Verification metadata exceeds 4 MiB')
    return data


def export_verification_metadata(src, evidence, name, original):
    metadata = src/'gradle/verification-metadata.xml'
    try:
        if not metadata.is_file():
            return None
        data = read_verification_metadata(metadata)
        target = evidence/name/'verification-metadata.xml'
        target.parent.mkdir(parents=True, exist_ok=True)
        with target.open('xb') as stream:
            stream.write(data)
        return dict(file=str(target.relative_to(evidence)), sha256=hashlib.sha256(data).hexdigest(),
                    original_sha256=hashlib.sha256(original).hexdigest() if original is not None else None)
    finally:
        if original is None:
            metadata.unlink(missing_ok=True)
        else:
            metadata.parent.mkdir(parents=True, exist_ok=True)
            metadata.write_bytes(original)


def export_preview(root, evidence, name):
    """Retain only one fresh, bounded debug host for the isolated UI driver."""
    directory = root/PREVIEW_OUTPUT
    if directory.resolve() != root.resolve()/PREVIEW_OUTPUT:
        raise ValueError('Unexpected preview directory')
    files = list(directory.glob('*.apk'))
    if len(files) != 1:
        raise ValueError('Expected one preview APK')
    apk = files[0]
    if not apk.is_file() or apk.is_symlink() or apk.stat().st_nlink != 1:
        raise ValueError('Expected a regular preview APK')
    size = apk.stat().st_size
    if not 0 < size <= PREVIEW_MAX_BYTES:
        raise ValueError('Invalid preview APK size')
    target = evidence/(name+'.apk')
    with apk.open('rb') as source, target.open('xb') as dest:
        try:
            remaining = size
            while remaining:
                chunk = source.read(min(remaining, 1024**2))
                if not chunk:
                    raise ValueError('Incomplete preview APK')
                dest.write(chunk)
                remaining -= len(chunk)
            if source.read(1):
                raise ValueError('Preview APK grew during copy')
        except BaseException:
            dest.close()
            target.unlink()
            raise
    with target.open('rb') as saved:
        return hashlib.file_digest(saved, 'sha256').hexdigest()


def execute(manifest, root, evidence, runner, clock=time.monotonic, sleep=time.sleep):
    source = Path(manifest['source']).resolve()
    start = clock()
    deadline = start + float(manifest.get('seconds', 1700))
    idle_seconds = float(manifest.get('idle_seconds', 300))
    if deadline <= start or idle_seconds <= 0:
        raise ValueError('Positive session and idle bounds required')
    src = root/'src'
    # Git for Windows probes link support inside .git during clone. The guard can observe
    # that transient link. Disable the probe only here and reject linked inputs in pin().
    subprocess.run(['git', '-c', 'core.autocrlf=false', '-c', 'core.symlinks=false',
                    'clone', '--shared', '--quiet', '--no-checkout', str(source), str(src)],
                   check=True, timeout=60)
    (root/'outputs.gradle').write_text("allprojects { p -> p.layout.buildDirectory.set(new File(System.getenv('CODEX_GUARD_OUTPUT'), 'builds/' + (p.path == ':' ? 'root' : p.path.substring(1).replace(':','/')))) }\n")
    env = dict(os.environ, JAVA_HOME=str(manifest.get('jdk', JDK)), ANDROID_HOME=str(manifest.get('sdk', SDK)),
               ANDROID_SDK_ROOT=str(manifest.get('sdk', SDK)), GRADLE_USER_HOME=str(manifest.get('gradle_home', Path.home()/'.gradle')),
               ANDROID_USER_HOME=str(root/'android-home'), CODEX_GUARD_OUTPUT=str(root))
    if os.name == 'nt':
        # Windows JDK selectors prefer transient AF_UNIX files, which are reparse
        # points. Keep the guard's rejection intact and use the JDK's TCP fallback
        # by selecting an owned, deliberately absent socket directory.
        socket_directory = root/'unavailable-unix-sockets'
        if socket_directory.exists():
            raise ValueError('Unix socket fallback directory must remain absent')
        env['JDK_JAVA_OPTIONS'] = (env.get('JDK_JAVA_OPTIONS', '') +
                                   ' "-Djdk.net.unixdomain.tmpdir=' + str(socket_directory) + '"').strip()
    operations = iter(manifest.get('operations', []))
    index = 0
    previous = None
    idle_start = clock()
    while True:
        if clock() >= deadline:
            raise TimeoutError('Session deadline exceeded')
        operation = next(operations, None)
        if operation is None:
            inbox = manifest.get('inbox')
            if not inbox:
                return
            inbox = Path(inbox)
            message = inbox/f'{index+1:04d}.json'
            if message.exists():
                operation = json.loads(message.read_text(encoding='utf-8-sig'))
            elif (inbox/'finish.json').exists():
                return
            elif clock()-idle_start >= idle_seconds:
                raise TimeoutError('Session idle deadline exceeded')
            else:
                sleep(min(.2, idle_seconds, max(.001, deadline-clock())))
                continue
        index += 1
        name = f'{index:04d}'
        receipt = dict(operation=index, source=operation.get('source'), config=operation.get('config'),
                       checkout=str(src), build_root=str(root/'builds'), project_cache=str(root/'project-cache'),
                       accepted=False)
        timing = None
        report_tasks = ()
        previous_reports = None
        began = clock()
        try:
            commit = pin(source, operation['source'])
            # Fetch admits later local commits while preserving the isolated build state.
            git(src, 'fetch', '--quiet', str(source), commit)
            git(src, 'checkout', '--detach', '--quiet', commit)
            if git(src, 'status', '--porcelain', '--untracked-files=no'):
                raise ValueError('Checkout contains tracked modifications')
            config = operation['config']
            tool = Path(env['JAVA_HOME'])/'bin/java.exe'
            receipt['java_sha256'] = hashlib.sha256(tool.read_bytes()).hexdigest() if tool.exists() else None
            receipt['binding'] = digest(dict(source=commit, config=config, environment={key:env[key] for key in
                                             ('JAVA_HOME', 'ANDROID_HOME', 'ANDROID_SDK_ROOT', 'GRADLE_USER_HOME')},
                                             child_options=env.get('JDK_JAVA_OPTIONS'), java_sha256=receipt['java_sha256'],
                                             helper=hashlib.sha256(Path(__file__).read_bytes()).hexdigest()))
            receipt['configuration_changed'] = previous is not None and previous != digest(config)
            previous = digest(config)
            command = gradle(root, config, Path(env['JAVA_HOME']))
            seconds = min(float(operation.get('seconds', 1100)), deadline-clock())
            if seconds <= 0:
                raise TimeoutError('Session deadline exceeded')
            write_once(evidence/(name+'.started.json'), receipt)
            def check_log():
                log = root/(name+'.log')
                if log.exists() and log.stat().st_size > 1048576:
                    raise ValueError('Operation log budget exceeded')
            writing_verification = 'write_verification_metadata' in config
            metadata = src/'gradle/verification-metadata.xml'
            original_metadata = read_verification_metadata(metadata) if writing_verification and metadata.is_file() else None
            # The guarded checkout is reused. Timing output is append-only within one operation.
            destination = src/'artifact/task-timing.jsonl'
            destination.unlink(missing_ok=True)
            timing = destination
            try:
                previous_reports = {p: hashlib.sha256(diagnostic_xml(root, p)).digest()
                                    for _, p in test_reports(root, config['tasks'])}
            except (OSError, RuntimeError):
                pass  # Missing diagnostic provenance must not affect the build.
            try:
                result = runner(command, src, seconds, root, name, environment=env, monitor=check_log,
                                memory_bytes=6*1024**3, process_limit=32)
                receipt['process'] = result
            finally:
                if writing_verification:
                    receipt['verification_metadata'] = export_verification_metadata(src, evidence, name, original_metadata)
            if result.get('exitCode') != 0 or any(result.get(k) for k in ('error', 'timedOut', 'ownedSurvivors', 'cleanupErrors')):
                raise RuntimeError('Operation failed; session stops')
            if writing_verification and receipt['verification_metadata'] is None:
                raise ValueError('Gradle did not generate verification metadata')
            if config.get('export_preview'):
                receipt['preview_sha256'] = export_preview(root, evidence, name)
            report_tasks = config['tasks']
            receipt['accepted'] = True
        except BaseException as error:
            receipt['error'] = f'{type(error).__name__}: {error}'
            raise
        finally:
            receipt['seconds'] = round(clock()-began, 3)
            log = root/(name+'.log')
            if log.exists():
                data = log.read_bytes()
                receipt['log_sha256'] = hashlib.sha256(data).hexdigest()
                (evidence/(name+'.log')).write_bytes(data[-1048576:])
                receipt['task_outcomes'] = [line for line in data.decode(errors='replace').splitlines() if line.startswith('> Task ')][-1000:]
            # Keep other modules/variants' retained reports out of this operation's evidence.
            # Requested reports may be cached/up-to-date; task_outcomes records that distinction.
            receipt['reports'] = []
            for task, report in test_reports(root, report_tasks):
                relative = report.relative_to(root/'builds')
                target = evidence/name/'reports'/relative
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(report, target)
                receipt['reports'].append(dict(task=task, file=str(target.relative_to(evidence)),
                    sha256=hashlib.sha256(target.read_bytes()).hexdigest()))
            process = receipt.get('process', {})
            if (previous_reports is not None and process.get('exitCode') and
                    not any(process.get(k) for k in ('error', 'timedOut', 'ownedSurvivors', 'cleanupErrors'))):
                receipt['test_failures'] = failure_diagnostics(
                    root, config['tasks'], previous_reports, receipt.get('task_outcomes', []))
            if timing is not None and timing.is_file():
                shutil.copyfile(timing, evidence/(name+'-'+timing.name))
            write_once(evidence/(name+'.json'), receipt)
            (evidence/(name+'.started.json')).unlink(missing_ok=True)
        idle_start = clock()


def wait_for_admission(action, clock=time.monotonic, sleep=time.sleep, *, wait_for_slot=False):
    """Retry only a busy guard lock before this operation takes ownership."""
    deadline = clock() + (900 if wait_for_slot else 90)
    admitted = False

    def mark_admitted(*_):
        nonlocal admitted
        admitted = True

    while True:
        try:
            return action(mark_admitted)
        except ValueError as exc:
            if admitted or str(exc) != 'Another guarded job or cleanup holds admission':
                raise
            remaining = deadline - clock()
            if remaining <= 0:
                raise
            sleep(min(3, remaining))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('manifest', type=Path)
    parser.add_argument('--evidence', type=Path, required=True)
    parser.add_argument('--guards', type=Path, default=GUARDS)
    parser.add_argument('--state', type=Path)
    parser.add_argument('--policy', type=Path, default=Path(__file__).with_name('development-policy.json'))
    parser.add_argument('--wait-for-slot', action='store_true', help='Allow up to 15 minutes for guard admission')
    parser.add_argument('--worker', action='store_true', help=argparse.SUPPRESS)
    args = parser.parse_args()
    manifest = json.loads(args.manifest.read_text(encoding='utf-8-sig'))
    sys.path.insert(0, str(args.guards))
    import windows_job
    if args.worker:
        execute(manifest, Path(os.environ['CODEX_GUARD_OUTPUT']), args.evidence, windows_job.run)
        return 0
    import guard
    args.evidence.mkdir(parents=True, exist_ok=False)
    write_once(args.evidence/'inputs.json', manifest)
    spec = dict(owner='zec-private-development', purpose='Related debug checks with bounded incremental state',
                cleanup='Remove isolated checkout and builds; retain immutable operation evidence',
                argv=[sys.executable, '-B', str(Path(__file__).resolve()), str((args.evidence/'inputs.json').resolve()),
                      '--evidence', str(args.evidence.resolve()), '--guards', str(args.guards.resolve()), '--worker'],
                cwd=str(Path(manifest['source']).resolve()), seconds=int(manifest.get('seconds', 1700))+30,
                reserveBytes=int(manifest.get('reserve_bytes', 12*1024**3)), sources=[str(Path(__file__).resolve()), str(args.manifest.resolve()), str((args.evidence/'inputs.json').resolve())])
    state = guard.state_root(args.state or args.guards/'state')
    def retain_interrupted(root):
        # A supervisor/command timeout may prevent the worker from writing its final receipt.
        recovery = args.evidence/'interrupted'
        for log in root.glob('*.log'):
            if log.stat().st_size == 0 or (args.evidence/(log.stem+'.json')).exists():
                continue
            recovery.mkdir(exist_ok=True)
            with (recovery/log.name).open('xb') as output:
                output.write(log.read_bytes()[-1048576:])
        return {'retained': 'Per-operation source/config bindings, reports and bounded interrupted logs'}
    result = wait_for_admission(
        lambda admitted: guard.run(spec, state, args.policy, prepare=admitted, finalize=retain_interrupted),
        wait_for_slot=args.wait_for_slot,
    )
    write_once(args.evidence/'session.json', result)
    shared = state/('receipt-'+result['job']+'.json')
    archived = args.evidence/'guard-receipt.json'
    shutil.copyfile(shared, archived)
    if result['accepted']:
        write_once(args.evidence/'guard-verified.json', guard.verify(shared))
    if result['cleanupComplete'] and not result['ownedSurvivors']:
        def retire_receipt(admitted):
            with guard.lock(state):
                admitted()
                if shared.read_bytes() != archived.read_bytes():
                    raise ValueError('Archived guard receipt mismatch')
                shared.unlink()
        wait_for_admission(retire_receipt, wait_for_slot=args.wait_for_slot)
    return 0 if result['accepted'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
