"""No network, emulator, reservations or real wallet data."""
import copy
import unittest

from core_testnet_driver import PACKAGE
import nu8_transition as nu8


class Nu8TransitionTest(unittest.TestCase):
    def setUp(self):
        self.fixture = dict(source_sha=nu8.SHIPPING, version_code=3234052, release='v3.19.0-private.49',
                            candidate_apk_sha256='1'*64, instrumentation_apk_sha256='2'*64)
        self.inputs = dict(source='a'*40, version=3234056, production={'id': 7}, producer={'id': 8},
                           original_core={'id': 9}, run=71, controller='b'*40)
        source = self.inputs['source']
        controller = self.inputs['controller']
        roles = {'receiptProbe': 'candidate', 'recipient': 'baseline',
                 'reopenProbe': 'candidate', 'restoreProbe': 'candidate'}
        pairing = dict(baseline=dict(source_sha=nu8.SHIPPING, app_version_code=3234052,
                                     original_sha256='2'*64, executed_sha256='6'*64),
                       candidate=dict(source_sha=source, app_version_code=3234056,
                                      original_sha256='4'*64, executed_sha256='8'*64))
        pairing['stages'] = {k: dict(role=v, installed_hash_verified=True, **pairing[v]) for k, v in roles.items()}
        direct = dict(source=source, harness_controller=controller, original_core={'id': 9},
                      baseline_source=nu8.SHIPPING, baseline_apk_sha256='1'*64,
                      baseline_instrumentation_sha256='2'*64, candidate_apk_sha256='3'*64,
                      candidate_instrumentation_sha256='4'*64)
        proof = dict(schema=1, evidence_class='unfunded-installed-upgrade', network='zcash-testnet',
                     build_source_sha=source, candidate_version_code=3234056, production_artifact={'id': 7},
                     producer={'id': 8}, original_core={'id': 9}, hosted_fixture=self.fixture,
                     workflow_run_id=71, workflow_controller_sha=controller, artifact_id=8, artifact_run_id=71,
                     producer_controller_sha=controller, baseline_source_sha=nu8.SHIPPING, baseline_version_code=3234052,
                     baseline_apk_sha256='1'*64, baseline_instrumentation_apk_sha256='2'*64,
                     candidate_apk_sha256='3'*64, instrumentation_apk_sha256='4'*64, passed=True, rehearsal=False,
                     tor_enabled=False, clearnet_fallback=False, personal_wallet_access=False,
                     real_funds_used=False, faucet_claims=0, direct_preparation=direct, instrumentation_pairing=pairing,
                     installed_upgrade=dict(package=PACKAGE, uid_preserved=True, encrypted_wallet_preserved=True,
                                            recovery_fixture_preserved=True, baseline_installed_sha256='5'*64,
                                            candidate_installed_sha256='7'*64),
                     stages={k: dict(stage=k, passed=True, network='zcash-testnet', tor_enabled=False,
                                      transport='direct') for k in roles},
                     apk_preparation={str(i): dict(originalSha256=str(i)*64, testedSha256=str(i+4)*64,
                                                   abi='x86_64', testSignerSha256='f'*64,
                                                   executionEntriesUnchanged=True) for i in range(1, 5)})
        self.core = dict(shipping_upgrade=proof, direct_preparation=direct,
                         funding_setup=dict(provider='valar-testnet', primary_rejection_run=49811941832,
                                            source_blob='586cb5d98b10694dee1942a24f9ab52e591aaaa4',
                                            claim_poll_same_tls=True, claim_requests=1),
                         compatibility_preparation=nu8.funded_binding(direct),
                         hosted_fixture=nu8.COMPATIBILITY, baseline_source_sha=nu8.SOURCE,
                         baseline_apk_sha256=nu8.COMPATIBILITY['candidate_apk_sha256'],
                         baseline_instrumentation_apk_sha256=nu8.COMPATIBILITY['instrumentation_apk_sha256'],
                         candidate_apk_sha256='3'*64, instrumentation_apk_sha256='4'*64)

    def test_normal_funded_release_keeps_valar_proof_without_the_transition_pair(self):
        proof = self.core['funding_setup']
        nu8.verify_funded_provider({'funding_setup': proof}, 3234057)
        nu8.verify_funded_provider({'funding_setup': {'claim_requests': 1}}, 3234052)
        for key, invalid in [('provider', 'other'), ('source_blob', 'f'*40),
                             ('claim_poll_same_tls', False), ('primary_rejection_run', None),
                             ('claim_requests', True), ('claim_requests', 2)]:
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, 'Valar'):
                nu8.verify_funded_provider({'funding_setup': dict(proof, **{key: invalid})}, 3234057)
        with self.assertRaisesRegex(ValueError, 'Valar'):
            nu8.verify_funded_provider({}, 3234057)

    def test_only_after_held_versions_and_only_for_release_49(self):
        self.assertFalse(nu8.required(self.fixture, 3234054))
        self.assertFalse(nu8.required(dict(self.fixture, source_sha='d'*40), 3234057))
        with self.assertRaises(ValueError):
            nu8.required(self.fixture, 3234055)
        self.assertTrue(nu8.required(self.fixture, 3234056))
        with self.assertRaises(ValueError):
            nu8.required(self.fixture, 3234057)

    def test_historical_funded_restore_uses_exact_public_pair(self):
        import json
        from pathlib import Path
        record = Path(__file__).parent / 'release-evidence' / 'v3.19.0-private.49.json'
        core = json.loads(record.read_bytes())['core']
        fixture = dict(self.fixture, candidate_apk_sha256=core['candidate_apk_sha256'],
                       instrumentation_apk_sha256=core['instrumentation_apk_sha256'])
        nu8.validate_history(fixture, core)
        with self.assertRaises(ValueError):
            nu8.validate_history(self.fixture, core)
        core['stages']['restore']['passed'] = False
        with self.assertRaises(ValueError):
            nu8.validate_history(fixture, core)

    def test_two_distinct_baselines_same_candidate(self):
        nu8.verify_transition(self.core, self.fixture, **self.inputs)
        for key in ('baseline_source_sha', 'candidate_apk_sha256', 'instrumentation_apk_sha256',
                    'baseline_apk_sha256', 'baseline_instrumentation_apk_sha256', 'direct_preparation',
                    'compatibility_preparation', 'hosted_fixture'):
            with self.subTest(key=key), self.assertRaises(ValueError):
                nu8.verify_transition(dict(self.core, **{key: None}), self.fixture, **self.inputs)

    def test_requires_the_approved_replacement_payout(self):
        for key, value in [('provider', 'primary'), ('primary_rejection_run', 1), ('source_blob', 'other'),
                           ('claim_poll_same_tls', False), ('claim_requests', 2), ('claim_requests', True)]:
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, 'Valar'):
                changed = dict(self.core['funding_setup'], **{key: value})
                nu8.verify_transition(dict(self.core, funding_setup=changed), self.fixture, **self.inputs)

    def test_no_substitute_for_the_original_installed_upgrade(self):
        for path, value in [
            (('faucet_claims',), 1), (('installed_upgrade', 'uid_preserved'), False),
            (('stages', 'reopenProbe'), {}), (('stages', 'restoreProbe'), {}),
            (('producer', 'id'), 11), (('workflow_run_id',), 74),
            (('baseline_source_sha',), nu8.SOURCE),
            (('baseline_instrumentation_apk_sha256',), nu8.COMPATIBILITY['instrumentation_apk_sha256']),
        ]:
            core = copy.deepcopy(self.core)
            target = core['shipping_upgrade']
            for key in path[:-1]:
                target = target[key]
            target[path[-1]] = value
            with self.subTest(path=path), self.assertRaises(ValueError):
                nu8.verify_transition(core, self.fixture, **self.inputs)

    def test_host_runs_public_upgrade_before_funded_compatibility_and_keeps_the_producer(self):
        import json
        from contextlib import chdir, ExitStack
        from pathlib import Path
        from tempfile import TemporaryDirectory
        from unittest.mock import Mock, patch
        import hosted_core as host
        from test_support import patch_environment

        proof = self.core['shipping_upgrade']
        direct = proof['direct_preparation']
        manifest = dict(build_source_sha=self.inputs['source'], candidate_version_code=3234056)
        env = dict(GITHUB_RUN_ATTEMPT='1', GITHUB_SHA=self.inputs['controller'], GITHUB_RUN_ID='71',
                   ZEC_CORE_VERSION='3234056', ZEC_CORE_USE_TOR='false', ZEC_CORE_SOURCE=self.inputs['source'],
                   ZEC_CORE_REHEARSAL='false', ZEC_CORE_RESERVATION='reservation')
        with TemporaryDirectory() as folder, chdir(folder), patch_environment(env, clear=True), ExitStack() as stack:
            root, fixture, candidate = Path('work'), Path('.private'), Path('candidate')
            for path in (root, fixture, candidate):
                path.mkdir()
            for path in (fixture / 'fixture-binding.json', fixture / 'hosted-fixture.json'):
                path.write_text(json.dumps(self.fixture))
            for name, value in [('producer', {'id': 8}), ('production', {'id': 7}), ('direct-preparation', direct)]:
                (candidate / (name + '.json')).write_text(json.dumps(value))
            files = [candidate / 'ui.apk', candidate / 'ui-androidTest.apk']
            pair = [candidate / 'compat.apk', candidate / 'compat-androidTest.apk']
            hashes = ['1'*64, '2'*64, '3'*64, '4'*64, nu8.COMPATIBILITY['candidate_apk_sha256'],
                      nu8.COMPATIBILITY['instrumentation_apk_sha256']]
            for path, digest in zip([fixture / 'baseline-ui.apk', fixture / 'baseline-androidTest.apk',
                                     *files, *pair], hashes, strict=True):
                path.write_text(digest)
            (candidate / 'baseline-instrumentation.bin').write_text('2'*64)
            for name in ('input_fingerprint', 'direct_core_build_fingerprint', 'validate_core_sources',
                         'needs_live_tor_probe', 'needs_tor_mode_transition', 'prepare'):
                stack.enter_context(patch.object(host, name, return_value=True))
            stack.enter_context(patch.object(host, 'candidate_pair', return_value=files))
            stack.enter_context(patch.object(host, 'sha', side_effect=lambda path: path.read_text()))
            stack.enter_context(patch.object(nu8, 'compatibility_pair', return_value=pair))
            stack.enter_context(patch('strip_emulator_apk.prepare', return_value=proof['apk_preparation']))
            guest = Mock()
            guest.adb.return_value.stdout = b'Success'
            seen = []

            def upgrade(adb, work, apks, inputs, **options):
                self.assertEqual(dict(installed_upgrade=True, use_tor=False, shipping_upgrade=True), options)
                self.assertEqual(nu8.SHIPPING, inputs['baseline_source_sha'])
                self.assertEqual(hashes[:4], [p.read_text() for p in host.select_apk_roles(apks)])
                seen.append('public')
                (work / 'core-testnet-result.json').write_text(json.dumps(proof))

            def funded(adb, work, apks, inputs, **options):
                self.assertEqual(['public'], seen)
                self.assertEqual(2, guest.adb.call_count)
                self.assertTrue(options['preclaim_check'])
                self.assertTrue(options['tor_mode_preparation'])
                self.assertEqual(nu8.SOURCE, inputs['baseline_source_sha'])
                self.assertEqual(hashes[4:] + hashes[2:4], [p.read_text() for p in host.select_apk_roles(apks)])
                seen.append('compatibility')
                (work / 'core-testnet-result.json').write_text(json.dumps(dict(
                    manifest, **self.core)))

            stack.enter_context(patch('core_testnet_driver.run', side_effect=upgrade))
            stack.enter_context(patch.object(host, 'lifecycle', side_effect=funded))
            result = root / 'result.json'
            host.run(guest, root, fixture, candidate, result)
            record = json.loads(result.read_bytes())
            self.assertEqual(['public', 'compatibility'], seen)
            self.assertEqual(direct, record['direct_preparation'])
            self.assertEqual(nu8.funded_binding(direct), record['compatibility_preparation'])

    def test_cleanup_sees_the_producer_and_expiring_pin_is_not_admitted(self):
        from actions_artifact_cleanup import referenced
        from datetime import datetime, timezone
        now = datetime(2026, 12, 16, 10, tzinfo=timezone.utc)
        nu8.require_lifetime(dict(expires_at='2026-12-16T13:00:01Z'), now)
        with self.assertRaises(ValueError):
            nu8.require_lifetime(dict(expires_at='2026-12-16T13:00:00Z'), now)
        self.assertTrue(referenced(nu8.PIN, dict(nu8.ARTIFACT, run_id=nu8.RUN, head_sha=nu8.SOURCE)))

    def test_lifecycle_and_full_job_each_bound_the_last_claim(self):
        from core_testnet_driver import funding_deadline
        self.assertEqual(700, funding_deadline(100, False, 0))
        self.assertEqual(550, funding_deadline(100, True, 0))
        self.assertEqual(1460, funding_deadline(1100, False, 0))
        self.assertLess(funding_deadline(1600, True, 0), 1600)
        with self.assertRaises(ValueError):
            funding_deadline(1100, False, 1200)
