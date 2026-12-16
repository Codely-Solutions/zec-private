"""Host role selection controls; no Android guest, network or wallet setup."""
from contextlib import contextmanager
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from types import SimpleNamespace
from unittest.mock import Mock, patch
import core_testnet_driver as driver
from acceptance_policy import validate_core
from core_testnet_driver import (
    PACKAGE, RUNNER, attest_tor_mode_route, claim_after_readiness, installed_apk_hash, instrumentation_role, run,
    select_apk_roles,
    tor_route_targets, verify_instrumentation_pair, wait_for_preclaim_marker,
)
from test_support import patch_environment


class CoreInstrumentationPairingTest(unittest.TestCase):
    def test_every_funded_transport_collects_required_transition_evidence(self):
        from hosted_core import transport_checks
        preparation = {'candidate.apk': 'prepared'}
        for tor, installed, probe, needed in (
            (True, False, '', True), (False, False, '', True), (True, False, 'restore', False),
            (True, False, 'transport', False), (False, True, '', False),
        ):
            with self.subTest(tor=tor, installed=installed, probe=probe), patch(
                'hosted_core.needs_tor_mode_transition', return_value=True
            ) as gate:
                checks = transport_checks('candidate', 'shipping', preparation, use_tor=tor,
                                          installed_upgrade=installed, upgrade_probe=probe)
                self.assertIs(checks['tor_mode_preparation'], preparation if needed else None)
                self.assertIs(checks['live_tor_probe'], needed and not tor)
                if needed:
                    gate.assert_called_once_with('candidate', baseline='shipping')
                else:
                    gate.assert_not_called()

    def test_unchanged_mode_still_checks_live_direct_transport_when_required(self):
        from hosted_core import transport_checks
        with patch('hosted_core.needs_tor_mode_transition', return_value=False), patch(
            'hosted_core.needs_live_tor_probe', return_value=True
        ) as live:
            checks = transport_checks('candidate', 'shipping', {}, use_tor=False,
                                      installed_upgrade=False, upgrade_probe=None)
            self.assertEqual(dict(live_tor_probe=True, tor_mode_preparation=None), checks)
            live.assert_called_once_with('candidate', baseline='shipping')

    def test_exception_diagnostics_keep_locations_and_types_without_messages(self):
        output = '''
java.lang.IllegalArgumentException: synthetic private details
    at wallet.acceptance.run(CoreWalletAcceptance.kt:478)
kotlinx.coroutines.TimeoutCancellationException: synthetic private details
Faucet claim HTTP 503: synthetic private details
unexpected private details
'''
        self.assertEqual(driver.safe_instrumentation_lines(output), [
            'java.lang.IllegalArgumentException', 'wallet.acceptance.run(CoreWalletAcceptance.kt:478)',
            'kotlinx.coroutines.TimeoutCancellationException', 'Faucet claim HTTP 503',
        ])

    def test_missing_or_failed_readiness_never_calls_faucet(self):
        for marker in (b'{"ready":true,"probe_only":false}', b'{}', b'null', b'incomplete'):
            with self.subTest(marker=marker):
                adb = Mock(return_value=SimpleNamespace(returncode=0, stdout=marker))
                operation = Mock()
                operation.poll.return_value = 1
                faucet = Mock()

                def require_readiness():
                    if not wait_for_preclaim_marker(adb, operation, 1):
                        raise RuntimeError('preclaim_readiness')

                with self.assertRaisesRegex(RuntimeError, 'preclaim_readiness'):
                    claim_after_readiness(require_readiness, faucet)
                faucet.assert_not_called()

    def test_readiness_precedes_the_claim(self):
        steps = []
        claim_after_readiness(lambda: steps.append('app Tor ready'), lambda: steps.append('POST'))
        self.assertEqual(steps, ['app Tor ready', 'POST'])

    def test_tor_route_interruption_exempts_only_bounded_public_addresses(self):
        self.assertEqual({'93.184.216.34', '2001:4860:4860::8888'}, {str(address) for address in
                         tor_route_targets(dict(public_testnet_endpoint=True,
                                                addresses=['93.184.216.34', '2001:4860:4860::8888']))})
        for addresses in ([], ['127.0.0.1'], ['169.254.169.254'], ['::1'],
                          ['93.184.216.34/24'], ['93.184.216.34'] * 17):
            with self.subTest(addresses=addresses), self.assertRaises((RuntimeError, ValueError)):
                tor_route_targets(dict(public_testnet_endpoint=True, addresses=addresses))

    def test_tor_route_check_requires_control_and_removes_the_owned_rules(self):
        ready = dict(public_testnet_endpoint=True, addresses=['93.184.216.34'])
        for expected_tor, sdk_ready, passes in ((True, False, True), (False, True, True), (True, True, False)):
            with self.subTest(tor=expected_tor, sdk=sdk_ready):
                shell = Mock(return_value='1 64 REJECT')
                observation = dict(sdk_request_entered=True, direct_tls=True, sdk_endpoint_ready=sdk_ready)
                with patch.object(driver, 'wait_for_guest_marker', side_effect=[ready, observation]):
                    if passes:
                        proof = attest_tor_mode_route(Mock(), Mock(), shell, 10012, expected_tor)
                        self.assertEqual(proof['sdk_endpoint_ready_during_interruption'], sdk_ready)
                        shell.assert_called_with('run-as', PACKAGE, 'touch', 'files/core-mode-restored')
                    else:
                        with self.assertRaisesRegex(RuntimeError, 'did not distinguish'):
                            attest_tor_mode_route(Mock(), Mock(), shell, 10012, expected_tor)
                        shell.assert_called_with('iptables', '-X', 'CORE_MODE_PROBE')
                for tool in ('iptables', 'ip6tables'):
                    shell.assert_any_call(tool, '-X', 'CORE_MODE_PROBE')

    def test_baseline_and_candidate_roles_are_explicit(self):
        baseline = Path('baseline-ui.apk')
        old_test = Path('baseline-androidTest.apk')
        candidate = Path('candidate.apk')
        new_test = Path('candidate-androidTest.apk')
        self.assertEqual((baseline, old_test, candidate, new_test),
                         select_apk_roles([new_test, baseline, candidate, old_test]))
        for stage in ('networkTargets', 'recipient', 'sender', 'fund'):
            self.assertEqual('baseline', instrumentation_role(stage))
        for stage in ('upgrade', 'transport', 'transportProbe', 'send', 'restart', 'restore'):
            self.assertEqual('candidate', instrumentation_role(stage))

    def test_missing_or_ambiguous_test_and_unknown_stage_fail_closed(self):
        for names in (('baseline-ui.apk', 'candidate.apk', 'current-androidTest.apk'),
                      ('baseline-ui.apk', 'baseline-androidTest.apk', 'one-androidTest.apk', 'two-androidTest.apk')):
            with self.assertRaises((ValueError, KeyError)):
                select_apk_roles([Path(name) for name in names])
        with self.assertRaises(ValueError): instrumentation_role('unreviewedStage')

    def test_installed_version_test_hash_and_runner_are_all_required(self):
        installed_path = '/data/app/~~AbC_123==/' + PACKAGE + '.test-Zyx_456==/base.apk'
        responses = {
            ('dumpsys', 'package', PACKAGE): 'versionCode=3234017',
            ('pm', 'path', PACKAGE + '.test'): 'package:' + installed_path,
            ('sha256sum', installed_path): 'a'*64 + '  ' + installed_path,
            ('pm', 'list', 'instrumentation', PACKAGE): 'instrumentation:' + RUNNER + ' (target=' + PACKAGE + ')',
        }
        def adb(command, *args, **kwargs):
            self.assertEqual('shell', command)
            return SimpleNamespace(stdout=responses[args].encode())
        self.assertTrue(verify_instrumentation_pair(adb, 3234017, 'a'*64)['installed_hash_verified'])
        for key, wrong in ((('dumpsys', 'package', PACKAGE), 'versionCode=3234016'),
                           (('sha256sum', installed_path), 'b'*64 + '  ' + installed_path),
                           (('pm', 'path', PACKAGE + '.test'), 'package:' + installed_path + '\npackage:/data/app/other/split.apk'),
                           (('pm', 'path', PACKAGE + '.test'), 'package:/data/local/tmp/test/base.apk'),
                           (('pm', 'path', PACKAGE + '.test'), 'package:/data/app/../' + PACKAGE + '.test/base.apk'),
                           (('pm', 'path', PACKAGE + '.test'), 'package:/data/app/safe/../base.apk'),
                           (('pm', 'path', PACKAGE + '.test'), 'package:' + installed_path + ';id'),
                           (('pm', 'list', 'instrumentation', PACKAGE), 'instrumentation:wrong (target=other)')):
            original = responses[key]
            try:
                responses[key] = wrong
                with self.assertRaises(RuntimeError): verify_instrumentation_pair(adb, 3234017, 'a'*64)
            finally:
                responses[key] = original

    def test_installed_app_hash_requires_exact_package_path(self):
        path = '/data/app/~~AbC_123==/' + PACKAGE + '-Zyx_456==/base.apk'
        shell = Mock(side_effect=['package:' + path, 'a' * 64 + '  ' + path])
        self.assertEqual(installed_apk_hash(shell, PACKAGE), 'a' * 64)
        shell.assert_called_with('sha256sum', path)
        shell = Mock(return_value='package:' + path.replace(PACKAGE, PACKAGE + '.test'))
        with self.assertRaises(RuntimeError):
            installed_apk_hash(shell, PACKAGE)
        shell.assert_called_once_with('pm', 'path', PACKAGE)

    def test_trace_diagnostics_use_the_role_at_connection_time(self):
        old = ('192.0.2.1', 9001)
        new = ('192.0.2.2', 9001)
        inventories = {'baseline': {old}, 'candidate': {new}}
        def diagnose(*connections):
            return driver.unclassified_connections(connections, set(), set(), inventories)
        self.assertEqual([], diagnose((*old, {'baseline'}), (*new, {'candidate'})))
        self.assertEqual([old], diagnose((*old, {'candidate'})))
        self.assertEqual([new], diagnose((*new, {'baseline', 'candidate'})))

    def test_bootstrap_peers_follow_each_installed_sdk(self):
        manifest = dict(baseline_source_sha='a'*40, build_source_sha='b'*40)
        def policy(version, prefix):
            return dict(sdk_version=version, addresses=[
                dict(address=f'192.0.{prefix}.{i}', port=443) for i in range(1, 55)])
        old, new = policy('6.0.0', 1), policy('8.2.1-20261216.001043-1', 2)
        installed, transition = old, new

        def read(command, spec):
            self.assertEqual(command, 'show')
            source, path = spec.split(':')
            if path == '.private/core-network-policy-nu8.json':
                self.assertEqual(source, manifest['baseline_source_sha'])
                return json.dumps(transition).encode()
            if path == '.private/core-network-policy.json':
                self.assertEqual(source, manifest['baseline_source_sha'])
                return json.dumps(old).encode()
            self.assertEqual(path, 'gradle.properties')
            sdk = installed if source == manifest['baseline_source_sha'] else new
            return ('ZCASH_SDK_VERSION=' + sdk['sdk_version'] + '\n').encode()

        with patch.object(driver, 'git', side_effect=read), patch.object(driver, 'source_revision', side_effect=lambda v: v):
            peers, versions = driver.bootstrap_inventories(new, manifest, set())
            self.assertTrue(peers['baseline'].isdisjoint(peers['candidate']))
            self.assertEqual(versions, {'baseline': old['sdk_version'], 'candidate': new['sdk_version']})
            for target in ['192.0.1.1', '192.0.2.1']:
                with self.assertRaisesRegex(RuntimeError, 'overlaps'):
                    driver.bootstrap_inventories(new, manifest, {target})
            with self.assertRaisesRegex(RuntimeError, 'compiled SDK'):
                driver.bootstrap_inventories(dict(new, sdk_version='8.2.1'), manifest, set())
            installed = new
            peers, versions = driver.bootstrap_inventories(new, manifest, set())
            self.assertEqual(peers['baseline'], peers['candidate'])
            self.assertEqual(versions['baseline'], new['sdk_version'])
            with self.assertRaisesRegex(RuntimeError, 'overlaps'):
                driver.bootstrap_inventories(new, manifest, {'192.0.2.1'})
            transition = old
            with self.assertRaisesRegex(RuntimeError, 'compiled SDK'):
                driver.bootstrap_inventories(new, manifest, set())

    def test_installed_wallet_must_reopen_before_clear_and_separate_restore(self):
        events = []
        driver.verify_installed_wallet(lambda name, seconds: events.append(name), lambda: events.append('clear'))
        self.assertEqual(events, ['reopenProbe', 'clear', 'restoreProbe'])
        self.assertEqual(driver.INSTALLED_UPGRADE_STAGES, {
            'receiptProbe': 'candidate', 'recipient': 'baseline',
            'reopenProbe': 'candidate', 'restoreProbe': 'candidate',
        })

    def test_failed_reopen_cannot_be_hidden_by_clearing_and_restoring(self):
        stage = Mock(side_effect=RuntimeError('reopen failed'))
        clear = Mock()
        with self.assertRaisesRegex(RuntimeError, 'reopen failed'):
            driver.verify_installed_wallet(stage, clear)
        clear.assert_not_called()
        stage.assert_called_once_with('reopenProbe', 240)

    def test_installed_upgrade_rejects_any_other_mode_before_adb(self):
        for flag in ('use_tor', 'transport_only', 'repeat_cold_start', 'upgrade_probe',
                     'preclaim_check', 'preclaim_only', 'live_tor_probe', 'tor_mode_preparation'):
            with self.subTest(flag=flag):
                adb = Mock()
                options = {'use_tor': False, flag: True}
                with self.assertRaisesRegex(ValueError, 'direct unfunded path'):
                    run(adb, None, None, None, installed_upgrade=True, **options)
                adb.assert_not_called()

    def test_candidate_only_rejects_upgrade_and_probe_modes_before_adb(self):
        for flag in ('use_tor', 'transport_only', 'repeat_cold_start', 'upgrade_probe',
                     'preclaim_only', 'live_tor_probe', 'installed_upgrade', 'tor_mode_preparation'):
            with self.subTest(flag=flag):
                adb = Mock()
                options = {'use_tor': False, flag: True}
                with self.assertRaisesRegex(ValueError, 'Candidate-only lifecycle requires direct testnet'):
                    run(adb, None, None, None, candidate_only=True, **options)
                adb.assert_not_called()
        with self.assertRaisesRegex(ValueError, 'cannot be bound to an upgrade baseline'):
            run(Mock(), None, None, {'baseline_version_code': 1}, candidate_only=True, use_tor=False)
        with self.assertRaisesRegex(ValueError, 'Exactly four'):
            run(Mock(), None, [Path('candidate.apk'), Path('candidate-androidTest.apk')], {}, use_tor=False)

    def test_candidate_only_requires_ledger_outside_guard(self):
        with tempfile.TemporaryDirectory() as temp:
            guard = Path(temp)
            root = guard/'guest'
            pair = [Path('candidate.apk'), Path('candidate-androidTest.apk')]
            for ledger in ('', str(guard/'claim.json')):
                with self.subTest(ledger=ledger), patch_environment({
                        'CORE_FAUCET_LEDGER': ledger, 'CODEX_GUARD_OUTPUT': str(guard)}):
                    with self.assertRaisesRegex(ValueError, 'durable faucet ledger outside'):
                        run(Mock(), root, pair, {}, candidate_only=True, use_tor=False)

    def test_candidate_only_checks_readiness_then_funds_and_restores_without_upgrade(self):
        events = []
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)/'guard'
            root.mkdir()
            app, test = root/'candidate.apk', root/'candidate-androidTest.apk'
            app.write_bytes(b'app')
            test.write_bytes(b'test')
            app_hash = hashlib.sha256(app.read_bytes()).hexdigest()
            manifest = dict(candidate_apk_sha256='a'*64, instrumentation_apk_sha256='b'*64,
                            build_source_sha='c'*40, candidate_version_code=3234033,
                            input_fingerprint='d'*64, runtime_input_fingerprint='e'*64,
                            build_input_fingerprint='f'*64)

            def adb_reply(command, *args, **kwargs):
                responses = {('id',): b'uid=0', ('run-as', PACKAGE, 'id', '-u'): b'10001',
                             ('run-as', PACKAGE, 'cat', 'files/core-private.json'): b'{"senderAddress":"isolated"}'}
                if command == 'install' or args[:2] == ('pm', 'clear'):
                    events.append((command, args))
                return SimpleNamespace(stdout=responses.get(args, b''))

            def start_stage(command, **kwargs):
                stage = command[command.index('stage')+1]
                events.append(stage)
                receipt = json.dumps(dict(stage=stage, passed=True, network='zcash-testnet',
                                          tor_enabled=False, transport='direct'))
                output = ('INSTRUMENTATION_STATUS: zec_core_receipt='+receipt+'\nOK (1 test)').encode()
                return SimpleNamespace(returncode=0, communicate=lambda **_: (output, b''))

            @contextmanager
            def ready(_root, *, post_by):
                self.assertEqual(post_by, 700)
                events.append('faucet-readiness')

                def fund(address):
                    self.assertEqual(address, 'isolated')
                    events.append('claim')
                    return dict(txid='a'*64, provider='synthetic', claim_requests=1)

                yield dict(passed=True, claim_requests=0), fund

            adb = Mock(side_effect=adb_reply)
            adb.command_base, adb.environment = [], {}
            with patch_environment({'CORE_FAUCET_LEDGER': str(root.parent/'claim.json'),
                                    'CODEX_GUARD_OUTPUT': str(root)}), \
                    patch.object(driver, 'faucet_ready_session', ready), \
                    patch.object(driver, 'installed_apk_hash', return_value=app_hash), \
                    patch.object(driver, 'verify_instrumentation_pair') as verify, \
                    patch.object(driver.time, 'monotonic', return_value=100), \
                    patch.object(driver.subprocess, 'Popen', side_effect=start_stage), \
                    patch.object(driver.subprocess, 'run'):
                run(adb, root, [test, app], manifest, use_tor=False, candidate_only=True)
            self.assertEqual([entry for entry in events if isinstance(entry, str)],
                             ['receiptProbe', 'faucet-readiness', 'recipient', 'restoreProbe', 'sender',
                              'claim', 'fund', 'send', 'restart', 'restore'])
            self.assertEqual(sum(entry[0] == 'install' for entry in events if isinstance(entry, tuple)), 2)
            self.assertEqual(sum(entry[0] == 'shell' for entry in events if isinstance(entry, tuple)), 3)
            self.assertEqual(verify.call_count, 8)
            for call in verify.call_args_list:
                self.assertEqual(call.args[1:], (3234033, hashlib.sha256(test.read_bytes()).hexdigest()))
            report = json.loads((root/'core-testnet-result.json').read_bytes())
            self.assertTrue(report['passed'])
            self.assertEqual(report['evidence_class'], 'candidate-only-testnet-lifecycle')
            self.assertEqual(report['faucet_claims'], 1)
            self.assertEqual(report['preclaim_readiness']['role'], 'candidate')
            self.assertNotIn('baseline_version_code', report)
            self.assertNotIn('baseline', report['instrumentation_pairing'])
            self.assertNotIn('upgrade', report['stages'])
            with self.assertRaisesRegex(ValueError, 'Real testnet app evidence required'):
                validate_core(report, manifest['input_fingerprint'])


if __name__ == '__main__':
    unittest.main()
