"""Host role selection controls; no Android guest, network or wallet setup."""
import hashlib
import json
from pathlib import Path
import unittest
from types import SimpleNamespace
from unittest.mock import Mock, patch
import core_testnet_driver as driver
from core_testnet_driver import (
    PACKAGE, RUNNER, attest_tor_mode_route, tor_route_targets, claim_after_readiness, installed_apk_hash, instrumentation_role, run, select_apk_roles,
    verify_instrumentation_pair, wait_for_preclaim_marker,
)


class CoreInstrumentationPairingTest(unittest.TestCase):
    def test_trace_diagnostics_use_the_role_at_connection_time(self):
        old = ('192.0.2.1', 9001)
        new = ('192.0.2.2', 9001)
        inventories = {'baseline': {old}, 'candidate': {new}}
        def diagnose(*connections):
            return driver.unclassified_connections(connections, set(), set(), inventories)
        self.assertEqual([], diagnose((*old, {'baseline'}), (*new, {'candidate'})))
        self.assertEqual([old], diagnose((*old, {'candidate'})))
        self.assertEqual([new], diagnose((*new, {'baseline', 'candidate'})))

    def test_sdk9_upgrade_preserves_the_shipping_inventory_and_rejects_unknown_versions(self):
        manifest = dict(baseline_source_sha='a'*40, build_source_sha='b'*40)
        versions = ['8.2.1-20261216.001043-1', '9.1.0-20261222.212006-1']
        def read(command, spec):
            index = int(spec.startswith(manifest['build_source_sha']))
            return ('ZCASH_SDK_VERSION=' + versions[index]).encode()
        with patch.object(driver, 'git', side_effect=read), patch.object(driver, 'source_revision', side_effect=lambda v: v):
            peers, selected, hashes = driver.bootstrap_inventories(manifest, set())
            self.assertEqual(selected, dict(baseline=versions[0], candidate=versions[1]))
            self.assertEqual(peers['baseline'], peers['candidate'])  # Same pinned tor-dircommon.
            versions[:] = [versions[1], '9.2.0-20261229.174900-1']
            peers, selected, hashes = driver.bootstrap_inventories(manifest, set())
            self.assertEqual(selected, dict(baseline=versions[0], candidate=versions[1]))
            self.assertEqual(peers['baseline'], peers['candidate'])
            for role, name in [('baseline', 'core-network-policy-sdk9.json'), ('candidate', 'core-network-policy-sdk92.json')]:
                self.assertEqual(hashes[role], hashlib.sha256(Path(__file__).with_name(name).read_bytes()).hexdigest())
            for invalid in ('9.2.0-SNAPSHOT', versions[1] + '\nZCASH_SDK_VERSION=' + versions[1]):
                versions[1] = invalid
                with self.assertRaisesRegex(RuntimeError, 'compiled SDK'):
                    driver.bootstrap_inventories(manifest, set())

    def test_bootstrap_peers_follow_each_installed_sdk(self):
        manifest = dict(baseline_source_sha='a'*40, build_source_sha='b'*40)
        def policy(version, prefix):
            return dict(sdk_version=version, addresses=[
                dict(address=f'192.0.{prefix}.{i}', port=443) for i in range(1, 55)])
        old, new = policy('6.0.0', 1), policy('8.2.1-20261216.001043-1', 2)

        def read(command, spec):
            self.assertEqual(command, 'show')
            source, path = spec.split(':')
            self.assertEqual(path, 'gradle.properties')
            sdk = old if source == manifest['baseline_source_sha'] else new
            return ('ZCASH_SDK_VERSION=' + sdk['sdk_version'] + '\n').encode()

        files = {'core-network-policy.json': old, 'core-network-policy-nu8.json': new}
        with (patch.object(driver, 'git', side_effect=read),
              patch.object(driver, 'source_revision', side_effect=lambda v: v),
              patch.object(Path, 'read_bytes', lambda path: json.dumps(files[path.name]).encode())):
            peers, versions, _ = driver.bootstrap_inventories(manifest, set())
            self.assertTrue(peers['baseline'].isdisjoint(peers['candidate']))
            self.assertEqual(versions, {'baseline': old['sdk_version'], 'candidate': new['sdk_version']})
            for target in ['192.0.1.1', '192.0.2.1']:
                with self.assertRaisesRegex(RuntimeError, 'overlaps'):
                    driver.bootstrap_inventories(manifest, {target})
            files['core-network-policy-nu8.json'] = dict(new, sdk_version='8.2.1')
            with self.assertRaisesRegex(RuntimeError, 'compiled SDK'):
                driver.bootstrap_inventories(manifest, set())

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
                     'preclaim_check', 'preclaim_only', 'live_tor_probe'):
            with self.subTest(flag=flag):
                adb = Mock()
                options = {'use_tor': False, flag: True}
                with self.assertRaisesRegex(ValueError, 'direct unfunded path'):
                    run(adb, None, None, None, installed_upgrade=True, **options)
                adb.assert_not_called()


if __name__ == '__main__':
    unittest.main()
