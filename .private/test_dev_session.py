import json
import hashlib
from pathlib import Path
from test_support import isolate_git
import subprocess
import tempfile
import unittest
from unittest import mock
import dev_session as session


class AdmissionTest(unittest.TestCase):
    busy = 'Another guarded job or cleanup holds admission'

    def test_contention_before_admission_runs_work_once(self):
        attempts = []
        def run(admitted):
            attempts.append(1)
            if len(attempts) == 1:
                raise ValueError(self.busy)
            admitted(Path('job'))
            return 'done'
        delays = []
        self.assertEqual(session.wait_for_admission(run, lambda: 0, delays.append), 'done')
        self.assertEqual(delays, [3])
        self.assertEqual(len(attempts), 2)

    def test_contention_is_bounded_and_drift_is_immediate(self):
        delays = []
        busy = mock.Mock(side_effect=ValueError(self.busy))
        with self.assertRaisesRegex(ValueError, 'holds admission'):
            session.wait_for_admission(busy, lambda: sum(delays), delays.append)
        self.assertEqual(sum(delays), 90)
        delays.clear()
        with self.assertRaisesRegex(ValueError, 'holds admission'):
            session.wait_for_admission(busy, lambda: sum(delays), delays.append, wait_for_slot=True)
        self.assertEqual(sum(delays), 900)
        drift = mock.Mock(side_effect=ValueError('configuration drift'))
        with self.assertRaisesRegex(ValueError, 'configuration drift'):
            session.wait_for_admission(drift, sleep=self.fail)
        drift.assert_called_once()

    def test_busy_error_after_admission_cannot_replay_work(self):
        def run(admitted):
            admitted()
            raise ValueError(self.busy)
        with self.assertRaisesRegex(ValueError, 'holds admission'):
            session.wait_for_admission(run, sleep=self.fail, wait_for_slot=True)


class SessionTest(unittest.TestCase):
    @unittest.skipUnless(session.os.name == 'nt', 'Windows selector sockets')
    def test_java_socket_fallback_preserves_existing_child_options_and_keeps_directory_absent(self):
        from test_support import patch_environment
        options = []
        def runner(command, cwd, seconds, root, name, **kwargs):
            value = kwargs['environment']['JDK_JAVA_OPTIONS']
            self.assertTrue(value.startswith('-Dexisting.option=kept '))
            self.assertIn('"-Djdk.net.unixdomain.tmpdir='+str(root/'unavailable-unix-sockets')+'"', value)
            self.assertFalse((root/'unavailable-unix-sockets').exists())
            options.append(value)
            return dict(exitCode=0)
        with patch_environment({'JDK_JAVA_OPTIONS': '-Dexisting.option=kept'}):
            self.run_session([self.operation(self.first)], runner)
            self.assertEqual(session.os.environ['JDK_JAVA_OPTIONS'], '-Dexisting.option=kept')
        self.assertEqual(len(options), 1)

    def test_filters_bind_to_each_unit_task_before_other_task_options(self):
        tasks = [':ui-lib:testReleaseUnitTest', ':app:assembleDebug', ':wallet-foundation-lib:test', ':detektAll']
        command = session.gradle(self.root, dict(tasks=tasks, tests=['Fixture*']), session.JDK)
        for task in (tasks[0], tasks[2]):
            index = command.index(task)
            self.assertEqual(command[index + 1:index + 3], ['--tests', 'Fixture*'])
        self.assertEqual(command[-1], ':detektAll')
        self.assertEqual(command.count('--tests'), 2)
        self.assertIn('--max-workers=1', command)
        self.assertIn('--no-parallel', command)
        self.assertTrue(any('-Xmx2560m' in arg for arg in command))

    def test_only_known_multiplatform_test_tasks_accept_filters_and_retain_evidence(self):
        tasks = [
            ':receive-ui-lib:testAndroidHostTest', ':preference-api-lib:jvmTest',
            ':configuration-api-lib:jvmTest', ':crash-lib:jvmTest', ':spackle-lib:jvmTest',
        ]
        command = session.gradle(self.root, dict(tasks=tasks, tests=['Fixture*']), session.JDK)
        for task in tasks:
            index = command.index(task)
            self.assertEqual(command[index + 1:index + 3], ['--tests', 'Fixture*'])
            _, module, name = task.split(':')
            report = self.root/'builds'/module/'test-results'/name/'TEST-fixture.xml'
            report.parent.mkdir(parents=True)
            report.write_text('<testsuite/>')
        self.assertEqual([task for task, _ in session.test_reports(self.root, tasks)], tasks)
        for other in (':app:jvmTest', ':app:testAndroidHostTest', ':receive-ui-lib:assembleRelease'):
            with self.assertRaises(ValueError):
                session.gradle(self.root, dict(tasks=[other]), session.JDK)

    def test_filters_require_a_unit_test_task(self):
        with self.assertRaisesRegex(ValueError, 'explicit JVM test task'):
            session.gradle(self.root, dict(tasks=[':detektAll'], tests=['Fixture*']), session.JDK)

    def test_reports_belong_to_requested_test_tasks(self):
        operation = self.operation(self.first)
        operation['config']['tasks'] = [':ui-lib:testReleaseUnitTest']
        def runner(command, cwd, seconds, root, name, **kwargs):
            for module, task, suite in (
                    ('ui-lib', 'testReleaseUnitTest', 'current'),
                    ('ui-lib', 'testDebugUnitTest', 'other-variant'),
                    ('feature-viewing-key', 'testReleaseUnitTest', 'other-module')):
                report = root/'builds'/module/'test-results'/task/('TEST-'+suite+'.xml')
                report.parent.mkdir(parents=True, exist_ok=True)
                report.write_text('<testsuite name="'+suite+'"/>')
            return dict(exitCode=0)
        self.run_session([operation], runner)
        receipt = json.loads((self.evidence/'0001.json').read_text())
        self.assertEqual([Path(item['file']).name for item in receipt['reports']], ['TEST-current.xml'])

    def test_static_analysis_does_not_admit_production_assembly(self):
        command = session.gradle(self.root, dict(tasks=[':detektAll']), Path('verified-jdk'))
        self.assertIn(':detektAll', command)
        with self.assertRaises(ValueError):
            session.gradle(self.root, dict(tasks=[':app:assembleZcashmainnetFossRelease']), Path('verified-jdk'))

    def test_verification_generation_accepts_only_sha256(self):
        config = dict(tasks=[':app:assembleDebug'], write_verification_metadata=['sha256'])
        command = session.gradle(self.root, config, session.JDK)
        index = command.index('--write-verification-metadata')
        self.assertEqual(command[index + 1], 'sha256')
        self.assertLess(index, command.index(':app:assembleDebug'))
        for value in ([], ['pgp'], ['sha256', 'pgp'], 'sha256', True):
            with self.subTest(value=value), self.assertRaises(ValueError):
                session.gradle(self.root, dict(config, write_verification_metadata=value), session.JDK)

    def test_verification_export_preserves_bytes_and_restores_original_or_absence(self):
        metadata = self.root/'src/gradle/verification-metadata.xml'
        metadata.parent.mkdir(parents=True)
        generated = b'generated\r\nmetadata\n'
        for name, original in [('original', b'original\r\nbytes'), ('new', None)]:
            metadata.write_bytes(generated)
            result = session.export_verification_metadata(self.root/'src', self.evidence, name, original)
            self.assertEqual((self.evidence/result['file']).read_bytes(), generated)
            self.assertEqual(result['sha256'], hashlib.sha256(generated).hexdigest())
            if original is None:
                self.assertFalse(metadata.exists())
            else:
                self.assertEqual(metadata.read_bytes(), original)

    def test_verification_export_failure_still_restores_original(self):
        metadata = self.root/'src/gradle/verification-metadata.xml'
        metadata.parent.mkdir(parents=True)
        metadata.write_bytes(b'generated')
        target = self.evidence/'collision/verification-metadata.xml'
        target.parent.mkdir()
        target.write_bytes(b'immutable evidence')
        with self.assertRaises(FileExistsError):
            session.export_verification_metadata(self.root/'src', self.evidence, 'collision', b'original')
        self.assertEqual(metadata.read_bytes(), b'original')
        self.assertEqual(target.read_bytes(), b'immutable evidence')

    def test_verification_size_is_checked_before_open_and_restored_on_rejection(self):
        metadata = self.root/'src/gradle/verification-metadata.xml'
        metadata.parent.mkdir(parents=True)
        with metadata.open('wb') as stream:
            stream.truncate(session.VERIFICATION_METADATA_MAX_BYTES + 1)
        with mock.patch.object(Path, 'open', side_effect=AssertionError('Must reject before reading')):
            with self.assertRaisesRegex(ValueError, 'exceeds 4 MiB'):
                session.read_verification_metadata(metadata)
        with self.assertRaisesRegex(ValueError, 'exceeds 4 MiB'):
            session.export_verification_metadata(self.root/'src', self.evidence, 'oversized', b'original')
        self.assertEqual(metadata.read_bytes(), b'original')
        self.assertFalse((self.evidence/'oversized/verification-metadata.xml').exists())

    def test_verification_generation_keeps_reused_checkout_clean(self):
        metadata = self.source/'gradle/verification-metadata.xml'
        metadata.parent.mkdir()
        metadata.write_bytes(b'original')
        self.git('add', '.')
        self.git('commit', '-qm', 'verification original')
        commit = self.git('rev-parse', 'HEAD')
        operation = self.operation(commit)
        operation['config']['write_verification_metadata'] = ['sha256']
        def runner(command, cwd, *args, **kwargs):
            self.assertIn('--write-verification-metadata', command)
            self.assertEqual((cwd/'gradle/verification-metadata.xml').read_bytes(), b'original')
            (cwd/'gradle/verification-metadata.xml').write_bytes(b'generated\n')
            return dict(exitCode=0)
        self.run_session([operation, operation], runner)
        for name in ['0001', '0002']:
            receipt = json.loads((self.evidence/(name + '.json')).read_text())
            self.assertTrue(receipt['accepted'])
            self.assertEqual((self.evidence/receipt['verification_metadata']['file']).read_bytes(), b'generated\n')
        self.assertEqual((self.root/'src/gradle/verification-metadata.xml').read_bytes(), b'original')

    def test_missing_generated_metadata_fails_closed(self):
        operation = self.operation(self.first)
        operation['config']['write_verification_metadata'] = ['sha256']
        with self.assertRaisesRegex(ValueError, 'did not generate'):
            self.run_session([operation], lambda *args, **kwargs: dict(exitCode=0))
        receipt = json.loads((self.evidence/'0001.json').read_text())
        self.assertFalse(receipt['accepted'])
        self.assertIsNone(receipt['verification_metadata'])

    def setUp(self):
        isolate_git(self)
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.base = Path(self.temp.name)
        self.source = self.base/'source'
        self.source.mkdir()
        self.root = self.base/'root'
        self.root.mkdir()
        self.evidence = self.base/'evidence'
        self.evidence.mkdir()
        self.git('init', '-q')
        self.git('config', 'user.email', 'test@example.invalid')
        self.git('config', 'user.name', 'Test')
        (self.source/'value').write_text('one')
        self.git('add', '.')
        self.git('commit', '-qm', 'one')
        self.first = self.git('rev-parse', 'HEAD')
        (self.source/'value').write_text('two')
        self.git('commit', '-qam', 'two')
        self.second = self.git('rev-parse', 'HEAD')

    def git(self, *args):
        return subprocess.check_output(['git', '-C', str(self.source), *args], stderr=subprocess.STDOUT).decode().strip()

    def operation(self, commit, **properties):
        return dict(source=commit, config=dict(tasks=[':ui-lib:compileZcashmainnetFossDebugKotlin'], properties=properties))

    def run_session(self, operations, runner, **kw):
        return session.execute(dict(source=str(self.source), operations=operations, **kw), self.root, self.evidence, runner)

    def preview_operation(self):
        script = self.source/session.PREVIEW_SCRIPT
        script.parent.mkdir(parents=True)
        script.write_text('// synthetic host')
        self.git('add', '.')
        self.git('commit', '-qm', 'host')
        return dict(source=self.git('rev-parse', 'HEAD'), config=dict(
            tasks=[':ui-lib:testZcashmainnetFossReleaseUnitTest', session.PREVIEW_TASK],
            init_scripts=[session.PREVIEW_SCRIPT], tests=['*AmountTest'], export_preview=True))

    def test_failed_preview_export_discards_test_reports(self):
        def runner(command, cwd, seconds, root, name, **kwargs):
            report = root/'builds/ui-lib/test-results/testZcashmainnetFossReleaseUnitTest/TEST-amount.xml'
            report.parent.mkdir(parents=True)
            report.write_text('<testsuite/>')
            folder = root/session.PREVIEW_OUTPUT
            folder.mkdir(parents=True)
            for apk in ('host.apk', 'unexpected.apk'):
                (folder/apk).write_bytes(b'preview')
            return dict(exitCode=0, ownedSurvivors=[])
        with self.assertRaisesRegex(ValueError, 'one preview'):
            self.run_session([self.preview_operation()], runner)
        receipt = json.loads((self.evidence/'0001.json').read_text())
        self.assertFalse(receipt['accepted'])
        self.assertEqual(receipt['reports'], [])
        self.assertFalse(list(self.evidence.rglob('*.xml')))

    def test_export_preview_only_after_success_and_preserve_identity(self):
        operation = self.preview_operation()
        def runner(command, cwd, seconds, root, name, **kwargs):
            self.assertEqual(command[-1], session.PREVIEW_TASK)
            self.assertIn('--max-workers=1', command)
            self.assertIn('--no-parallel', command)
            self.assertEqual(command[-3:-1], ['--tests', '*AmountTest'])
            folder = root/session.PREVIEW_OUTPUT
            folder.mkdir(parents=True)
            (folder/'host.apk').write_bytes(b'preview')
            return dict(exitCode=0, ownedSurvivors=[])
        self.run_session([operation], runner)
        receipt = json.loads((self.evidence/'0001.json').read_text())
        self.assertTrue(receipt['accepted'])
        self.assertEqual(receipt['preview_sha256'], hashlib.sha256(b'preview').hexdigest())
        self.assertEqual((self.evidence/'0001.apk').read_bytes(), b'preview')
        with self.assertRaisesRegex(ValueError, 'fresh'):
            session.gradle(self.root, operation['config'], session.JDK)

    def test_preview_rejects_unrelated_tasks_and_verification_writes(self):
        for config in (
            dict(tasks=[session.PREVIEW_TASK]),
            dict(tasks=[':ui-lib:testReleaseUnitTest'], init_scripts=[session.PREVIEW_SCRIPT]),
            dict(tasks=[session.PREVIEW_TASK], init_scripts=[session.PREVIEW_SCRIPT],
                 write_verification_metadata=['sha256']),
        ):
            with self.assertRaisesRegex(ValueError, 'Preview export'):
                session.gradle(self.root, dict(config, export_preview=True), session.JDK)

    def test_preview_rejects_ambiguous_oversize_and_existing_output(self):
        folder = self.root/session.PREVIEW_OUTPUT
        folder.mkdir(parents=True)
        host = folder/'host.apk'
        host.write_bytes(b'preview')
        other = folder/'other.apk'
        other.write_bytes(b'other')
        with self.assertRaisesRegex(ValueError, 'one preview'):
            session.export_preview(self.root, self.evidence, '0001')
        other.unlink()
        with mock.patch.object(session, 'PREVIEW_MAX_BYTES', 6), self.assertRaisesRegex(ValueError, 'size'):
            session.export_preview(self.root, self.evidence, '0001')
        output = self.evidence/'0001.apk'
        output.write_bytes(b'preserve')
        with self.assertRaises(FileExistsError):
            session.export_preview(self.root, self.evidence, '0001')
        self.assertEqual(output.read_bytes(), b'preserve')

    def test_windows_clone_disables_probe_without_changing_the_source(self):
        self.git('config', 'core.symlinks', 'true')
        def runner(command, cwd, seconds, root, name, **kwargs):
            if session.os.name == 'nt':
                self.assertEqual(session.git(cwd, 'config', '--local', '--get', 'core.symlinks'), 'false')
            return dict(exitCode=0)
        self.run_session([self.operation(self.first)], runner)
        self.assertEqual(self.git('config', '--get', 'core.symlinks'), 'true')

    def test_rejects_symlink_tree_before_materializing_it(self):
        blob = self.git('rev-parse', 'HEAD:value')
        self.git('update-index', '--add', '--cacheinfo', '120000', blob, 'link')
        self.git('commit', '-qm', 'synthetic link')
        runner = mock.Mock()
        with self.assertRaisesRegex(ValueError, 'symbolic links'):
            self.run_session([self.operation(self.git('rev-parse', 'HEAD'))], runner)
        runner.assert_not_called()
        self.assertFalse((self.root/'src'/'link').is_symlink())

    def test_warm_changed_source_and_configuration(self):
        seen = []
        def runner(command, cwd, seconds, root, name, **kwargs):
            cache = root/'project-cache'
            seen.append((cwd, (cwd/'value').read_text(), cache.exists(), command))
            cache.mkdir(exist_ok=True)
            return dict(exitCode=0, ownedSurvivors=[])
        self.run_session([self.operation(self.first), self.operation(self.first), self.operation(self.second),
                          self.operation(self.second, example='changed')], runner)
        self.assertEqual([s[1] for s in seen], ['one', 'one', 'two', 'two'])
        self.assertEqual([s[2] for s in seen], [False, True, True, True])
        receipts = [json.loads(p.read_text()) for p in sorted(self.evidence.glob('*.json'))]
        self.assertEqual(receipts[0]['binding'], receipts[1]['binding'])
        self.assertNotEqual(receipts[1]['binding'], receipts[2]['binding'])
        self.assertTrue(receipts[3]['configuration_changed'])

    def test_failure_and_interruption_stop(self):
        for error in (RuntimeError('fail'), KeyboardInterrupt()):
            with self.subTest(error=type(error).__name__):
                # Each case owns a separate checkout/evidence root.
                if (self.root/'src').exists():
                    self.root = self.base/'second-root'; self.root.mkdir()
                    self.evidence = self.base/'second-evidence'; self.evidence.mkdir()
                def runner(*args, **kwargs):
                    raise error
                with self.assertRaises(type(error)):
                    self.run_session([self.operation(self.first), self.operation(self.second)], runner)
                self.assertEqual(len(list(self.evidence.glob('*.json'))), 1)
                self.assertFalse(json.loads((self.evidence/'0001.json').read_text())['accepted'])

    def test_idle_deadline(self):
        now = [0.0]
        def sleep(seconds): now[0] += seconds
        with self.assertRaisesRegex(TimeoutError, 'idle'):
            session.execute(dict(source=str(self.source), inbox=str(self.base/'inbox'), idle_seconds=.3),
                            self.root, self.evidence, None, clock=lambda: now[0], sleep=sleep)

    def test_failed_compile_and_untimed_operation_do_not_inherit_evidence(self):
        operation = self.operation(self.first)
        operation['config']['tasks'] = [':ui-lib:testReleaseUnitTest']
        def runner(command, cwd, seconds, root, name, **kwargs):
            if name == '0001':
                report = root/'builds/ui-lib/test-results/testReleaseUnitTest/TEST-first.xml'
                report.parent.mkdir(parents=True)
                report.write_text('<testsuite/>')
                timing = cwd/'artifact/task-timing.jsonl'
                timing.parent.mkdir()
                timing.write_text('{}')
            if name == '0003':
                (cwd/'artifact/task-timing.jsonl').write_text('{"failed":true}')
            return dict(exitCode=int(name == '0003'))
        with self.assertRaisesRegex(RuntimeError, 'Operation failed'):
            self.run_session([operation] * 3, runner)
        self.assertTrue((self.evidence/'0001-task-timing.jsonl').exists())
        self.assertFalse((self.evidence/'0002-task-timing.jsonl').exists())
        self.assertEqual((self.evidence/'0003-task-timing.jsonl').read_text(), '{"failed":true}')
        self.assertTrue(json.loads((self.evidence/'0002.json').read_text())['reports'])
        self.assertEqual(json.loads((self.evidence/'0003.json').read_text())['reports'], [])

    def test_failed_tests_keep_only_fresh_bounded_diagnostics(self):
        operation = self.operation(self.first)
        task = ':ui-lib:testReleaseUnitTest'
        operation['config']['tasks'] = [task, ':other:testReleaseUnitTest']
        def runner(command, cwd, seconds, root, name, **kwargs):
            results = root/'builds/ui-lib/test-results/testReleaseUnitTest'
            results.mkdir(parents=True, exist_ok=True)
            def report(path, message):
                path.write_text('<testsuite><testcase name="screen"><failure message="' + message +
                                '">trace\n Suppressed: example.Failure: private message\n'
                                ' at co.electriccoin.zcash.ui.Fixture.test(Fixture.kt:42)\n'
                                ' at co.electriccoin.zcash.ui.Caller.test(Caller.kt:73)\n'
                                ' Caused by: example.Inner: private message</failure></testcase><system-out>ignored</system-out></testsuite>')
            if name == '0001':
                report(results/'TEST-stale.xml', 'old')
                return dict(exitCode=0)
            (results/'TEST-stale.xml').touch()
            (results/'TEST-huge.xml').write_text('<testsuite>' + ' '*1048576 + '</testsuite>')
            report(results/'TEST-new.xml', 'clipped ' + 'x'*5000)
            (results/'TEST-broken.xml').write_text('<testsuite>')
            (results/'TEST-empty.xml').write_text('<testsuite/>')
            other = root/'builds/other/test-results/testReleaseUnitTest'
            other.mkdir(parents=True)
            report(other/'TEST-unrelated.xml', 'unrelated')
            (root/(name+'.log')).write_text('> Task '+task+' FAILED\n')
            return dict(exitCode=1)
        with self.assertRaisesRegex(RuntimeError, 'Operation failed'):
            self.run_session([operation, operation], runner)
        receipt = json.loads((self.evidence/'0002.json').read_text())
        self.assertFalse(receipt['accepted'])
        self.assertEqual(receipt['reports'], [])
        diagnostic, = receipt['test_failures']
        self.assertEqual(diagnostic['task'], task)
        self.assertEqual(diagnostic['test'], 'screen')
        self.assertTrue(diagnostic['message'].startswith('clipped '))
        self.assertLessEqual(len(diagnostic['message']), 1024)
        self.assertNotIn('ignored', json.dumps(diagnostic))
        self.assertNotIn('private message', json.dumps(diagnostic))
        self.assertEqual(diagnostic['nested'], [dict(type='example.Failure', source='Fixture.kt:42'),
                                                dict(type='example.Inner')])

    def test_initial_pin_failure_records_original_error(self):
        with self.assertRaisesRegex(ValueError, 'full commit hash'):
            self.run_session([self.operation('HEAD')], self.fail)
        receipt = json.loads((self.evidence/'0001.json').read_text())
        self.assertIn('full commit hash', receipt['error'])
        self.assertEqual(receipt['reports'], [])

    def test_rejected_pin_does_not_inherit_reports(self):
        first = self.operation(self.first)
        first['config']['tasks'] = [':ui-lib:testReleaseUnitTest']
        def runner(command, cwd, seconds, root, name, **kwargs):
            report = root/'builds/ui-lib/test-results/testReleaseUnitTest/TEST-first.xml'
            report.parent.mkdir(parents=True)
            report.write_text('<testsuite/>')
            return dict(exitCode=0)
        with self.assertRaisesRegex(ValueError, 'full commit hash'):
            self.run_session([first, self.operation('HEAD')], runner)
        self.assertTrue(json.loads((self.evidence/'0001.json').read_text())['reports'])
        self.assertEqual(json.loads((self.evidence/'0002.json').read_text())['reports'], [])

    def test_reject_unpinned_source_and_release(self):
        with self.assertRaises(ValueError): session.pin(self.source, 'HEAD')
        with self.assertRaises(ValueError):
            session.gradle(self.root, {'tasks':[':app:assembleRelease']}, session.JDK)

    def test_failed_exit_stops_and_preserves_receipt(self):
        calls = []
        def runner(*args, **kwargs):
            calls.append(1)
            return dict(exitCode=7, ownedSurvivors=[])
        with self.assertRaises(RuntimeError):
            self.run_session([self.operation(self.first), self.operation(self.second)], runner)
        self.assertEqual(calls, [1])
        self.assertEqual(json.loads((self.evidence/'0001.json').read_text())['process']['exitCode'], 7)

    def test_safe_unit_tasks(self):
        for task in (':wallet-foundation-lib:test', ':ui-lib:testZcashmainnetFossReleaseUnitTest'):
            self.assertIn(task, session.gradle(self.root, {'tasks':[task]}, session.JDK))

    def test_full_suite_limits_workers_and_preserves_single_module_focused_runs(self):
        config = {'tasks': [':detektAll', ':ui-lib:testZcashmainnetFossReleaseUnitTest']}
        full = session.gradle(self.root, config, session.JDK)
        self.assertIn('--max-workers=1', full)
        self.assertIn('--no-parallel', full)
        self.assertTrue(any('-Xmx2560m' in arg for arg in full))
        focused = session.gradle(self.root, dict(config, tests=['*HomeVMTest']), session.JDK)
        self.assertIn('--max-workers=2', focused)
        self.assertNotIn('--no-parallel', focused)
        self.assertEqual(focused[-2:], ['--tests', '*HomeVMTest'])
        preview = session.gradle(self.root, {'tasks': [session.PREVIEW_TASK]}, session.JDK)
        self.assertIn('--max-workers=2', preview)

    def test_invalid_configuration(self):
        for config in ({'tasks':[':app:assembleDebug'], 'unknown':1},
                       {'tasks':[':app:assembleDebug'], 'init_scripts':['../escape']},
                       {'tasks':[':app:testDebug'], 'tests':['bad filter']}):
            with self.subTest(config=config), self.assertRaises(ValueError):
                session.gradle(self.root, config, session.JDK)

    def test_tracked_mutation_stops_next_operation(self):
        def runner(command, cwd, *args, **kwargs):
            (cwd/'value').write_text('mutation')
            return dict(exitCode=0)
        with self.assertRaises((ValueError, subprocess.CalledProcessError)):
            self.run_session([self.operation(self.first), self.operation(self.first)], runner)
        self.assertFalse(json.loads((self.evidence/'0002.json').read_text())['accepted'])


if __name__ == '__main__': unittest.main()
