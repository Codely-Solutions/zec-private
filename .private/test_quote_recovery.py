from contextlib import redirect_stdout
from datetime import datetime, timedelta, timezone
import hashlib
import io
import json
from pathlib import Path
import sys
import tempfile
from textwrap import dedent
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch
import zipfile
from test_support import patch_environment, public_baseline_metadata

from acceptance_policy import POLICY_VERSION
import hosted_claim
import hosted_release
from hosted_core import funding_claim_state, network_startup_diagnostics
from hosted_quote_probe import BRIDGE_ARTIFACT, retained_bridge, stage_bridge, stage_quote_apk
from quote_recovery import (
    ARTIFACTS, OPERATOR_ID, PreclaimReservation, REPOSITORY, WORKFLOW,
    diagnostic_stage_for_linked_wallet, direct_preparation_matches, require_recovery_reservation_archive,
    require_transient_quote_failure,
    require_wallet_archive_lifetime, require_wallet_recovery_inputs, resolve, resolve_quotes,
    same_controller_retry, unused_reservation,
    verify_delta, verify_receipt_delta, wallet_log_preclaim_stage,
)
from size_workflow_ui_scenario import (inspect_market_reference, market_reference_state, quote_footer,
                                       quote_footer_needs_scroll, set_quote_tor_mode, tor_http_failure)
from tor_resident_ui_driver import quote_stage_records


BUILD_JOBS = {'admit_hosted': 'success', 'unsigned': 'success', 'emulator': 'success',
              'testnet_apk / testnet': 'success'}
BUILD_ARTIFACTS = tuple(ARTIFACTS.values())[:3]
QUOTE = 'hosted_quotes / quote-cycles'
WALLET = 'hosted_core / wallet'
PREPARE = 'hosted_core / prepare-direct'
RESERVE = 'hosted_core / reserve'
LINKED_QUOTE = 'recovery_quotes / quote-cycles'
SOURCE, OLD, MAIN = 'a' * 40, 'b' * 40, 'c' * 40
VERIFY_RECOVERED_RECEIPTS = hosted_release.verify_recovered_receipts


def authorized_dispatch(created_at="2026-11-22T08:30:00Z"):
    return patch('quote_recovery.require_dispatch', return_value={'created_at': created_at})


class QuoteRecoveryTests(unittest.TestCase):
    def setUp(self):
        # These fixtures exercise run/job decisions. Archive and receipt validation uses separate fixtures.
        self.verify_receipts = self.enterContext(patch.object(hosted_release, 'verify_recovered_receipts'))
        self.enterContext(patch('quote_recovery.verify_receipt_delta'))
        self.enterContext(patch('quote_recovery.direct_preparation_matches', return_value=True))

    def test_only_a_durable_zero_request_cutoff_can_prove_no_post_after_ledger_creation(self):
        with tempfile.TemporaryDirectory() as scratch:
            root = Path(scratch)
            ledger = root / 'funding-claim-ledger.json'
            with patch_environment({'CORE_FAUCET_LEDGER': str(ledger)}):
                self.assertEqual(funding_claim_state(root), 'no-POST')
                for status, count, result in (
                        ('closed-before-post', 0, 'no-POST'),
                        ('closed-before-post', False, 'unknown'),
                        ('closed-before-post', 1, 'unknown'),
                        ('request-starting', 1, 'request-starting'),
                        ('outcome-uncertain', 1, 'outcome-uncertain')):
                    with self.subTest(status=status, count=count):
                        ledger.write_text(json.dumps(dict(provider='argon-testnet', status=status, claim_requests=count)))
                        self.assertEqual(funding_claim_state(root), result)
                ledger.write_text('{"status":"closed-before-post"')
                self.assertEqual(funding_claim_state(root), 'unknown')

    def test_quote_route_uses_saved_tor_settings_and_leaves_opposite_unsaved(self):
        for initial, requested in ((False, False), (False, True), (True, False), (True, True)):
            with self.subTest(initial=initial, requested=requested):
                saved, selection = initial, initial
                opened, writes = [], []

                def action(kind, *, text=None):
                    nonlocal selection
                    if kind == 'inspect_tor_save':
                        self.assertIsNone(text)
                        return {'torSaveEnabled': selection != saved}
                    if kind == 'select_tor_setting':
                        self.assertIn(text, ('Enable', 'Disable'))
                        selection = text == 'Enable'
                    else:
                        self.assertEqual((kind, text), ('click_text', 'Tor Protection'))
                        selection = saved
                        opened.append(saved)

                def click(text, next_text=None):
                    nonlocal saved, selection
                    if text == 'Advanced Settings':
                        self.assertEqual(next_text, 'Choose a Server')
                    elif text == 'Save changes':
                        self.assertEqual(next_text, 'Advanced Settings')
                        self.assertNotEqual(selection, saved)
                        saved = selection
                        writes.append(saved)
                    else:
                        self.fail(f'Unexpected ordinary click: {text}')

                back = Mock()
                self.assertIs(set_quote_tor_mode(requested, action, click, Mock(), back), requested)
                self.assertEqual(opened, [initial, requested] if initial != requested else [initial])
                self.assertEqual(writes, [requested] if initial != requested else [])
                self.assertIs(saved, requested)
                self.assertIs(selection, requested)
                self.assertEqual([call.args[0] for call in back.call_args_list], ['Advanced Settings', 'Address Book'])

    def test_quote_route_requires_actual_option_state_changes(self):
        for state in ({}, {'torSaveEnabled': False}, {'torSaveEnabled': 'false'},
                      {'nodes': [dict(text='Save changes', enabled=True)]}):
            with self.subTest(state=state):
                with self.assertRaisesRegex(RuntimeError, r'Tor settings did not'):
                    set_quote_tor_mode(False, Mock(return_value=state), Mock(), Mock(), Mock())

    def test_market_row_is_checked_after_slow_expansion_and_title_leaves_snapshot(self):
        def screen(*controls):
            return {'nodes': [{'text': text} for text in controls]}

        for result, expected in (('2.15% less value', 'compared'), ('Price check unavailable', 'unavailable')):
            with self.subTest(result=result):
                now = 0
                commands = []

                def action(kind, *, text=None):
                    nonlocal now
                    commands.append((kind, text))
                    if kind == 'click_text':
                        now += 23
                        return screen('Quote details', 'Confirm')
                    self.assertEqual(kind, 'scroll')
                    now += 1
                    return screen('Market comparison', result, 'Confirm')

                self.assertEqual(inspect_market_reference(screen('Review Quote', 'Quote details', 'Confirm'),
                                                          action, clock=lambda: now), expected)
                self.assertEqual(commands, [('click_text', 'Quote details'), ('scroll', None)])

    def test_market_row_must_be_observed_on_the_quote_review(self):
        start = {'nodes': [{'text': 'Review Quote'}, {'text': 'Quote details'}, {'text': 'Confirm'}]}
        action = Mock(return_value={'nodes': [{'text': 'Get a quote'}, {'text': 'irrelevant data'}]})
        with self.assertRaisesRegex(RuntimeError, r'\blast_controls=\[\]') as failure:
            inspect_market_reference(start, action, clock=iter((0, 0, 0, 1, 2, 24)).__next__)
        self.assertNotIn('irrelevant data', str(failure.exception))
        self.assertEqual([call.args for call in action.call_args_list], [('click_text',), ('snapshot',)])

    def test_market_comparison_can_scroll_past_hidden_quote_controls(self):
        def screen(*labels):
            return {'nodes': [{'text': label} for label in labels]}

        action = Mock(side_effect=[
            screen('Minimum deposit'),
            screen('Market comparison', '1.25% more value'),
        ])
        self.assertEqual(inspect_market_reference(
            screen('Review Quote', 'Quote details', 'Confirm'), action, clock=lambda: 0,
        ), 'compared')
        self.assertEqual([call.args for call in action.call_args_list], [('click_text',), ('scroll',)])

    def test_market_comparison_on_the_form_does_not_count(self):
        action = Mock(return_value={'nodes': [{'text': text} for text in (
            'Get a quote', 'Market comparison', 'In line with market',
        )]})
        with self.assertRaisesRegex(RuntimeError, 'returned_to_form=True'):
            inspect_market_reference(
                {'nodes': [{'text': label} for label in ('Review Quote', 'Quote details', 'Confirm')]},
                action, clock=iter((0, 0, 0, 1, 2, 24)).__next__,
            )
        self.assertEqual([call.args for call in action.call_args_list], [('click_text',), ('snapshot',)])

    def test_market_result_requires_visible_reference_or_warning(self):
        self.assertIsNone(market_reference_state({'quote details', 'market reference'}))
        self.assertIsNone(market_reference_state({'checking market price…', 'confirm'}))
        self.assertEqual(market_reference_state({'kraken', 'market reference'}), 'compared')
        self.assertEqual(market_reference_state({'17.0% below market reference'}), 'warning')
        self.assertEqual(market_reference_state({'price check unavailable'}), 'unavailable')

    def test_compact_market_row_requires_a_comparison_result(self):
        for result in ('2.50% less value', '1.25% more value', 'in line with market'):
            with self.subTest(result=result):
                self.assertEqual(market_reference_state({'market comparison', result}), 'compared')
        self.assertIsNone(market_reference_state({'market comparison', '(-3.47%)'}))
        self.assertIsNone(market_reference_state({'2.50% less value'}))
        self.assertEqual(market_reference_state({'market comparison', 'price check unavailable'}), 'unavailable')

    def test_loading_balance_does_not_hide_the_quote_footer_from_the_scenario(self):
        labels = {'from', 'to', 'loading'}
        self.assertTrue(quote_footer_needs_scroll(labels, quote_footer([
            {'id': 'balance', 'text': 'Loading'},
        ])))
        footer = {'id': 'SWAP_REVIEW_BUTTON', 'text': 'Loading'}
        self.assertFalse(quote_footer_needs_scroll(labels, quote_footer([footer])))

    def test_startup_diagnostics_report_locations_and_codes_without_messages(self):
        result = network_startup_diagnostics({
            'pre_wallet_instrumentation': 'java.lang.RuntimeException: transport error: deadline has elapsed\n'
                                          '  at cash.z.ecc.android.sdk.Test.get(Test.kt:40)\n'
                                          'CORE_TARGETS private target list',
            'native_errors': [{'probe_stage': 'latest_height', 'sdk_code': 3200, 'body': 'private payload'}],
        })
        self.assertEqual(result, dict(exception_classes=['java.lang.RuntimeException'],
                                      frames=['cash.z.ecc.android.sdk.Test.get(Test.kt:40)'],
                                      resolved_targets=True, causes=['timeout'],
                                      native=[dict(probe_stage='latest_height', sdk_code=3200)]))

    def test_published_quote_probe_uses_hosted_build_run_after_recovery(self):
        buffer = io.BytesIO()
        binary = b'fake quote APK'
        with zipfile.ZipFile(buffer, 'w') as archive:
            archive.writestr('app.apk', binary)
            archive.writestr('source-sha.txt', SOURCE)
        data = buffer.getvalue()
        producer = dict(id=54, size_in_bytes=len(data), digest='sha256:' + hashlib.sha256(data).hexdigest())
        quote = dict(passed=True, funds_transferred=False, personal_wallet_access=False, build_source_sha=SOURCE,
                     workflow_run_id=9, artifact_run_id=7, producer=producer,
                     original_apk_sha256=hashlib.sha256(binary).hexdigest())
        evidence = dict(source_sha=SOURCE, production_quotes=quote, artifact_run_id='7', versionCode=42)
        core = dict(producer_controller_sha=OLD)
        with tempfile.TemporaryDirectory() as folder, \
                patch('hosted_quote_probe.recorded_pair', return_value=(evidence, core)), \
                patch('hosted_quote_probe.Metadata'), \
                patch('hosted_release.artifact', return_value=producer) as lookup, \
                patch('hosted_quote_probe.subprocess.run', side_effect=lambda *_, stdout, **__: stdout.write(data)):
            root = Path(folder)
            stage_quote_apk(root, 'v3.19.0-private.26')
            self.assertEqual(lookup.call_args.args[1:], (54, 'isolated-ui-repro-apk', 7, OLD))
            self.assertEqual((root / 'quotes.apk').read_bytes(), binary)
            quote['artifact_run_id'] = 9
            with self.assertRaisesRegex(ValueError, 'different build'):
                stage_quote_apk(root, 'v3.19.0-private.26')

    def test_bridge_handoff_binds_run_role_controller_and_bytes(self):
        payload = b'synthetic bridge bytes'
        for marker, record, error in (
            (MAIN, {}, None),
            (OLD, {}, 'exact controller output'),
            (MAIN, {'workflow_run': {'id': 8, 'head_sha': MAIN}}, 'exact trusted run and role'),
            (MAIN, {'workflow_run': {'id': 7, 'head_sha': OLD}}, 'exact trusted run and role'),
            (MAIN, {'digest': 'sha256:' + '0' * 64}, 'archive bytes differ'),
        ):
            with self.subTest(error=error), tempfile.TemporaryDirectory() as folder:
                buffer = io.BytesIO()
                with zipfile.ZipFile(buffer, 'w') as archive:
                    archive.writestr('ui-bridge.apk', payload)
                    archive.writestr('source-sha.txt', marker)
                data = buffer.getvalue()
                metadata = Mock(gh='gh', repo='repos/' + REPOSITORY)
                metadata.api.return_value = dict(
                    dict(id=54, name=BRIDGE_ARTIFACT, expired=False, size_in_bytes=len(data),
                         digest='sha256:' + hashlib.sha256(data).hexdigest(),
                         workflow_run={'id': 7, 'head_sha': MAIN}), **record)
                root = Path(folder)/'bridge'
                with patch_environment(GITHUB_SHA=MAIN), patch('hosted_release.Metadata', return_value=metadata), \
                        patch('hosted_release.subprocess.run', side_effect=lambda *_, stdout, **__: stdout.write(data)):
                    if error:
                        with self.assertRaisesRegex(ValueError, error):
                            stage_bridge(root, '54', '7')
                    else:
                        stage_bridge(root, '54', '7')
                        self.assertEqual((root/'ui-bridge.apk').read_bytes(), payload)
                        receipt = json.loads((root/'bridge-receipt.json').read_text())
                        self.assertEqual(receipt['apk_sha256'], hashlib.sha256(payload).hexdigest())
                        self.assertEqual((receipt['producer']['id'], receipt['run_id'], receipt['controller']),
                                         (54, 7, MAIN))

    def test_retained_bridge_requires_a_single_live_artifact(self):
        metadata = Mock()
        live = dict(name=BRIDGE_ARTIFACT, id=54, expired=False)
        metadata.pages.return_value = [dict(live, expired=True)]
        self.assertIsNone(retained_bridge('7', MAIN, metadata))
        metadata.pages.return_value.append(live)
        with patch('hosted_release.artifact', return_value={'id': 54}) as lookup:
            self.assertEqual(retained_bridge('7', MAIN, metadata), 54)
            lookup.assert_called_once_with(metadata, 54, BRIDGE_ARTIFACT, '7', MAIN)
        metadata.pages.return_value.append(live)
        with self.assertRaisesRegex(ValueError, 'Ambiguous retained bridge'):
            retained_bridge('7', MAIN, metadata)

    def test_transient_failure_requires_one_exact_trusted_marker(self):
        metadata = Mock(gh='gh', repo='repos/' + REPOSITORY)
        marker = b'2026-11-15T12:00:00.000Z HOSTED_QUOTE_FAILURE transient tor_http\n'
        for log in (b'PHASE1_SCENARIO_FAILED: HOSTED_QUOTE_FAILURE transient tor_http\n',
                    marker + marker, marker.replace(b'tor_http', b'unknown')):
            with patch('quote_recovery.subprocess.check_output', return_value=log):
                with self.assertRaisesRegex(ValueError, 'did not prove'):
                    require_transient_quote_failure(metadata, {'id': 9})
        with patch('quote_recovery.subprocess.check_output', return_value=marker):
            require_transient_quote_failure(metadata, {'id': 9})

    def test_same_controller_reservation_is_atomic_and_signer_checks_the_run(self):
        metadata = Mock()
        commit = 'e' * 40
        ref = 'refs/heads/testnet-claims/quote-recovery-7'
        commits = {}
        refs = {}

        def api(path):
            if path == '/git/ref/heads/main':
                return {'object': {'sha': MAIN}}
            if path == '/git/commits/' + MAIN:
                return {'tree': {'sha': 'f' * 40}}
            if path.startswith('/rules/branches/'):
                return [{'type': 'update'}, {'type': 'deletion'}]
            if path == '/git/commits/' + commit:
                return commits[commit]
            return {'object': {'sha': refs[ref]}}

        def post(_metadata, path, data):
            if path == '/git/commits':
                if not commits:
                    commits[commit] = data
                return {'sha': commit}
            if data['ref'] in refs:
                raise RuntimeError('Reference already exists')
            refs[data['ref']] = data['sha']
            return {'ref': data['ref'], 'object': {'sha': data['sha']}}

        metadata.api.side_effect = api
        with patch('hosted_claim.post_ref', side_effect=post), \
                patch_environment({'GITHUB_RUN_ID': '8', 'GITHUB_RUN_ATTEMPT': '1'}):
            same_controller_retry(SOURCE, MAIN, '7', metadata)
            same_controller_retry(SOURCE, MAIN, '7', metadata, signing=True)
            with patch_environment({'GITHUB_RUN_ID': '9'}):
                with self.assertRaisesRegex(RuntimeError, 'already exists'):
                    same_controller_retry(SOURCE, MAIN, '7', metadata)
                with self.assertRaisesRegex(ValueError, 'different inputs'):
                    same_controller_retry(SOURCE, MAIN, '7', metadata, signing=True)
            with patch_environment({'GITHUB_RUN_ATTEMPT': '2'}):
                with self.assertRaisesRegex(ValueError, 'initial dispatch'):
                    same_controller_retry(SOURCE, MAIN, '7', metadata)


    def test_superseded_public_baseline_stops_recovery_before_original_artifact_lookup(self):
        metadata = Mock()
        metadata.api.return_value = {'tag_name': 'v3.19.0-private.999'}
        with authorized_dispatch():
            for signing in (False, True):
                with self.subTest(signing=signing):
                    with self.assertRaisesRegex(ValueError, 'verified hosted baseline'):
                        resolve(Path('.'), SOURCE, MAIN, '7', metadata, signing=signing)
        self.assertEqual(metadata.api.call_count, 2)
        self.assertTrue(all(item.args == ('/releases/latest',) for item in metadata.api.call_args_list))

    def test_same_controller_admission_reuses_exact_original_artifact_ids(self):
        states = dict(BUILD_JOBS, publish='skipped', **{WALLET: 'success', QUOTE: 'failure'})
        metadata = self.recovery_metadata(self.recovery_run(7, MAIN, states, ARTIFACTS.values()))
        with patch_environment({'GITHUB_RUN_ATTEMPT': '1'}), \
                authorized_dispatch(), patch('quote_recovery.verify_build_candidate'), \
                patch('quote_recovery.require_transient_quote_failure') as failure:
            result = resolve(Path('.'), SOURCE, MAIN, '7', metadata)
            self.assertEqual(result, dict(original_controller=MAIN, same_controller_retry='true',
                                          core_controller=MAIN, core_run=7,
                                          production_id='71', core_id='72', quote_id='73', core_receipt_id='74'))
            self.assertEqual(failure.call_args.args[1]['name'], 'build / ' + QUOTE)

    def test_quote_retry_uses_only_the_current_request_without_an_http_response(self):
        def record(time, stage, error, status):
            return (f'1794751000.{time}  1457  2181 I SwapQuoteStage: stage={stage} '
                    f'elapsedMs=12302 exception={error} status={status}\n')

        stale = record('111', 'HTTP_REQUEST', 'RuntimeException', 'none')
        transport_error = record('222', 'HTTP_REQUEST', 'RuntimeException', 'none')
        rejection = record('333', 'HTTP_REQUEST', 'ClientRequestException', '400')
        bad_data = record('444', 'RESPONSE_DECODE', 'RuntimeException', 'none')
        adb = Mock()

        def collect(log):
            adb.return_value.stdout = log.encode()
            return quote_stage_records(adb)

        before = set(collect(stale))
        self.assertTrue(tor_http_failure(before, collect(stale + transport_error)))
        self.assertFalse(tor_http_failure(before, collect(stale + bad_data)))
        self.assertFalse(tor_http_failure(before, collect(stale + transport_error + rejection)))
        self.assertEqual(list(collect(stale + 'unrelated log\n').values()),
                         ['stage=HTTP_REQUEST elapsedMs=12302 exception=RuntimeException status=none'])

    def test_linked_reservation_requires_positive_pre_wallet_failure_evidence(self):
        prior = 'd' * 40
        reservation = 'e' * 40
        run = self.recovery_run(8, prior, dict(admit_hosted='success', publish='skipped',
                                              **{RESERVE: 'success', WALLET: 'failure'}), ())
        metadata = self.recovery_metadata(run, reservation=reservation)
        safe = b'Hosted lifecycle failed at networkTargets, claim state no-POST'
        preclaim = b'CORE_STAGE sender passed\nHosted lifecycle failed at preclaim_readiness, claim state no-POST'
        budget = b'CORE_STAGE sender passed\nHosted lifecycle failed at funding_time_budget, claim state no-POST'
        status = (b'CORE_STAGE recipient passed\nCORE_STAGE sender passed\n'
                  b'Hosted lifecycle failed at faucet_status_body, claim state no-POST')
        wallet_unhealthy = status.replace(b'faucet_status_body', b'faucet_wallet_unhealthy')
        initial_status = (b'CORE_STAGE receiptProbe passed\n'
                          b'Hosted lifecycle failed at faucet_readiness_body, claim state no-POST')
        public_readiness = (b'CORE_STAGE receiptProbe passed\nCORE_STAGE rpcProbe passed\n'
                            b'Hosted lifecycle failed at faucet_readiness, claim state no-POST\n'
                            b'Hosted faucet readiness {"stage":"faucet_status","http_status":200,"claim_requests":0}')
        cap = (b'CORE_STAGE recipient passed\nCORE_STAGE sender passed\n'
               b'Hosted lifecycle failed at funding_setup, claim state no-POST\n'
               b'RuntimeError: Faucet challenge refused: '
               b'{"error": "Daily payout cap reached. Try again tomorrow."}; no claim')
        cap_timestamps = b'\r\n'.join(b'2026-11-30T09:33:01.2034512Z ' + line for line in cap.splitlines())
        saving = b'Hosted lifecycle failed at torModeSave, claim state no-POST'
        reopening = b'CORE_STAGE torModeSave passed\nHosted lifecycle failed at torModeResume, claim state no-POST'
        receipt_probe = b'Hosted lifecycle failed at receiptProbe, claim state no-POST'
        rpc_probe = b'2026-01-01T12:00:00Z Hosted lifecycle failed at rpcProbe, claim state no-POST'
        for log, error in ((safe, None), (preclaim, None), (budget, None), (cap_timestamps, None),
                           (saving, None), (reopening, None),
                           (receipt_probe, None), (rpc_probe, None),
                           (status, None), (b'\n'.join(reversed(status.splitlines())), 'did not prove'),
                           (status.replace(b'faucet_status_body', b'faucet_status_decode'), None),
                           (wallet_unhealthy, None),
                           (wallet_unhealthy.replace(b'no-POST', b'uncertain'), 'did not prove'),
                           (wallet_unhealthy + b'\nCORE_STAGE fund passed', 'did not prove'),
                           (wallet_unhealthy.replace(b'CORE_STAGE sender passed\n', b''), 'did not prove'),
                           (initial_status, None),
                           (public_readiness, None),
                           (public_readiness.rsplit(b'\n', 1)[0], 'did not prove'),
                           (public_readiness.replace(b'claim_requests":0', b'claim_requests":false'), 'did not prove'),
                           (public_readiness.replace(b'claim_requests":0', b'claim_requests":1,"claim_requests":0'),
                            'did not prove'),
                           (public_readiness + b'\nCORE_STAGE sender passed', 'did not prove'),
                           (b'\n'.join(reversed(public_readiness.splitlines())), 'did not prove'),
                           (initial_status + b'\nCORE_STAGE recipient passed', 'did not prove'),
                           (initial_status.replace(b'no-POST', b'uncertain'), 'did not prove'),
                           (b'\n'.join(reversed(initial_status.splitlines())), 'did not prove'),
                           (status.replace(b'no-POST', b'uncertain'), 'did not prove'),
                           (status.split(b'\n', 1)[1], 'did not prove'),
                           (status + b'\nCORE_STAGE fund passed', 'did not prove'),
                           (rpc_probe.replace(b'no-POST', b'uncertain'), 'did not prove'),
                           (rpc_probe + b'\nCORE_STAGE recipient passed', 'did not prove'),
                           (receipt_probe + b'\n' + rpc_probe, 'did not prove'),
                           (b'no-POST', 'did not prove'),
                           (saving.replace(b'no-POST', b'uncertain'), 'did not prove'),
                           (saving + b'\nCORE_STAGE sender passed', 'did not prove'),
                           (reopening + b'\nCORE_STAGE fund passed', 'did not prove'),
                           (saving + b'\n' + reopening, 'did not prove'),
                           (budget.replace(b'funding_time_budget', b'funding_setup'), 'did not prove'),
                           (cap.replace(b'Daily payout cap reached.', b'Invalid address.'), 'did not prove'),
                           (cap.replace(b'CORE_STAGE recipient passed\n', b''), 'did not prove'),
                           (cap.replace(b'no-POST', b'request-starting'), 'did not prove'),
                           (cap + b'\nCORE_STAGE fund passed', 'did not prove'),
                           (cap + b'\nHosted lifecycle failed at fund, claim state broadcast', 'did not prove'),
                           (cap + b'\n' + cap.splitlines()[-1], 'did not prove'),
                           (b'\n'.join(reversed(cap.splitlines())), 'did not prove'),
                           (budget.replace(b'no-POST', b'request-starting'), 'did not prove'),
                           (budget + b'\nHosted lifecycle failed at funding_setup, claim state pending', 'did not prove'),
                           (preclaim.replace(b'no-POST', b'uncertain'), 'did not prove'),
                           (preclaim + b'\nCORE_STAGE fund passed', 'did not prove'),
                           (safe + b'\nCORE_STAGE sender passed', 'did not prove')):
            with self.subTest(error=error), patch('quote_recovery.git', return_value=prior.encode()), \
                    patch('quote_recovery.verify_delta'), patch('release_inputs.version_code', return_value=42), \
                    patch('hosted_claim.verify') as verify, patch('subprocess.check_output', return_value=log):
                if error:
                    with self.assertRaisesRegex(ValueError, error):
                        unused_reservation(Path('.'), SOURCE, MAIN, '7', OLD, '8', metadata)
                    verify.assert_not_called()
                else:
                    self.assertEqual(unused_reservation(Path('.'), SOURCE, MAIN, '7', OLD, '8', metadata).commit,
                                     reservation)
                    self.assertEqual(verify.call_args.args[0]['run'], 8)
        with patch('quote_recovery.git', return_value=prior.encode()), \
                patch('release_inputs.version_code', return_value=42), patch('hosted_claim.verify'), \
                patch('quote_recovery.subprocess.check_output', return_value=preclaim):
            self.assertEqual(unused_reservation(Path('.'), SOURCE, MAIN, '8', prior, '8', metadata),
                             PreclaimReservation(reservation, 'preclaim_readiness'))
        next(job for job in run[1] if job['name'] == 'build / ' + WALLET)['conclusion'] = 'success'
        with patch('quote_recovery.git', return_value=prior.encode()), \
                patch('quote_recovery.verify_delta'), patch('quote_recovery.subprocess.check_output') as log:
            with self.assertRaisesRegex(ValueError, 'required boundary: build / hosted_core / wallet'):
                unused_reservation(Path('.'), SOURCE, MAIN, '7', OLD, '8', metadata)
            log.assert_not_called()


    def test_skipped_wallet_reuses_original_builds_and_passing_quotes(self):
        states = dict(BUILD_JOBS, publish='skipped', hosted_core='skipped', **{QUOTE: 'success'})
        names = (*BUILD_ARTIFACTS, 'hosted-quote-receipt')
        for outcomes, error in (
            (states, None),
            (dict(states, **{RESERVE: 'success'}), 'previous wallet'),
            (dict(states, publish='success'), 'publish'),
        ):
            run = self.recovery_run(7, OLD, outcomes, names, conclusion='success')
            metadata = self.recovery_metadata(run, refs=[])
            with self.subTest(error=error), authorized_dispatch(), \
                patch('quote_recovery.verify_delta'), patch('release_inputs.version_code', return_value=42):
                if error:
                    with self.assertRaisesRegex(ValueError, error):
                        resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                else:
                    result = resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                    self.assertEqual(result['run_missing_core'], 'true')
                    self.assertEqual(result['quote_receipt_id'], '74')
                    self.assertEqual(result['quote_run'], 7)
                    self.assertNotIn('core_receipt_id', result)

    def test_linked_reservation_proves_artifact_intake_stopped_before_the_wallet_driver(self):
        prior, reservation = 'd' * 40, 'e' * 40
        intake = dict(name='Fetch bound testnet pair', number=12, status='completed', conclusion='failure')
        baseline = dict(intake, name='Retrieve exact private upgrade pair', number=11)
        tor_runtime = dict(intake, name='Verify and run the staged Tor binary without a download', number=9)
        driver = dict(name='Run isolated testnet acceptance', number=14, status='completed', conclusion='skipped')
        skipped_intake = dict(intake, conclusion='skipped')
        preparation = dict(intake, name='Prepare reviewed wallet acceptance inputs', number=14)
        prepared_driver = dict(driver, number=15)
        setup_steps = (
            'Run actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1',
            'Run actions/setup-java@77dd5b2ce225ea11469928ac317850245a74ae78',
            'Run actions/setup-node@949feb2413d6458794dcd2491c4babbbce0c15c1',
            'Run actions/download-artifact@9000827ccba6bdab643e8b6fd33ac0654aef8333',
            'Run oras-project/setup-oras@5e2f2482b30b0cb3e14e67f89a80c88c659a7c63',
        )
        for steps, eligible in (
            ([intake, driver], True),
            ([baseline, skipped_intake, driver], True),
            ([tor_runtime, dict(baseline, conclusion='skipped'), skipped_intake, driver], True),
            ([dict(intake, conclusion='success'), preparation, prepared_driver], True),
            ([preparation, dict(prepared_driver, conclusion='failure')], False),
            *(([dict(intake, name=name, number=number), skipped_intake, driver], True)
              for number, name in zip((2, 4, 5, 6, 8), setup_steps)),
            ([dict(intake, name=setup_steps[3], number=6), dict(driver, conclusion='success')], False),
            ([dict(intake, name='Verify one-use reservation', number=3), skipped_intake, driver], True),
            ([dict(intake, name='Unrecognized prior action'), driver], False),
            ([baseline, intake, driver], False),
            ([intake], False),
            ([intake, intake, driver], False),
            ([intake, dict(driver, conclusion='failure')], False),
            ([intake, dict(driver, number=11)], False),
            ([dict(intake, status='in_progress'), driver], False),
            ([dict(intake, conclusion='success'), driver], False),
        ):
            run = self.recovery_run(8, prior, dict(admit_hosted='success', publish='skipped',
                                                  **{RESERVE: 'success', WALLET: 'failure'}), ())
            next(job for job in run[1] if job['name'].endswith(WALLET))['steps'] = steps
            metadata = self.recovery_metadata(run, reservation=reservation)
            with self.subTest(steps=steps), patch('quote_recovery.git', return_value=prior.encode()), \
                    patch('quote_recovery.verify_delta'), patch('release_inputs.version_code', return_value=42), \
                    patch('hosted_claim.verify') as verify, patch('subprocess.check_output', return_value=b'') as logs:
                if eligible:
                    self.assertEqual(unused_reservation(Path('.'), SOURCE, MAIN, '7', OLD, '8', metadata),
                                     PreclaimReservation(reservation, 'artifact_intake'))
                    verify.assert_called_once()
                    logs.assert_not_called()
                else:
                    with self.assertRaisesRegex(ValueError, 'did not prove'):
                        unused_reservation(Path('.'), SOURCE, MAIN, '7', OLD, '8', metadata)
                    verify.assert_not_called()

    def test_cancelled_wallet_needs_positive_no_driver_evidence(self):
        prior, reservation = 'd' * 40, 'e' * 40
        early = dict(name='Verify one-use reservation', number=3, status='completed', conclusion='cancelled')
        driver = dict(name='Run isolated testnet acceptance', number=14, status='completed', conclusion='skipped')
        for steps, eligible in (
            ([early, driver], True),
            ([dict(early, conclusion='failure'), driver], True),
            ([early], False),
            ([early, dict(driver, conclusion='cancelled')], False),
            ([dict(early, status='in_progress'), driver], False),
        ):
            run = self.recovery_run(8, prior, dict(admit_hosted='success', publish='skipped',
                                                  **{RESERVE: 'success', WALLET: 'cancelled'}), (),
                                    conclusion='cancelled')
            next(job for job in run[1] if job['name'].endswith(WALLET))['steps'] = steps
            metadata = self.recovery_metadata(run, reservation=reservation)
            with self.subTest(steps=steps), patch('quote_recovery.git', return_value=prior.encode()), \
                patch('quote_recovery.verify_delta'), patch('release_inputs.version_code', return_value=42), \
                patch('hosted_claim.verify') as verify, patch('subprocess.check_output') as logs:
                if eligible:
                    self.assertEqual(unused_reservation(Path('.'), SOURCE, MAIN, '7', OLD, '8', metadata),
                                     PreclaimReservation(reservation, 'artifact_intake'))
                    verify.assert_called_once()
                else:
                    with self.assertRaisesRegex(ValueError, 'did not prove'):
                        unused_reservation(Path('.'), SOURCE, MAIN, '7', OLD, '8', metadata)
                    verify.assert_not_called()
                logs.assert_not_called()

    def test_tor_provisioning_failure_preserves_original_build_and_quote(self):
        states = dict(BUILD_JOBS, publish='skipped', **{
            QUOTE: 'success', PREPARE: 'success', RESERVE: 'skipped', WALLET: 'skipped',
            'hosted_core / provision-tor': 'failure',
        })
        run = self.recovery_run(7, OLD, states, (*BUILD_ARTIFACTS, 'hosted-quote-receipt'), conclusion='failure')
        metadata = self.recovery_metadata(run, refs=[])
        with authorized_dispatch(), patch('quote_recovery.verify_delta'), \
                patch('release_inputs.version_code', return_value=42), patch('funded_reuse.select', return_value=None):
            result = resolve(Path('.'), SOURCE, MAIN, '7', metadata)
        self.assertEqual(result['run_missing_core'], 'true')
        self.assertEqual(result['quote_receipt_id'], '74')

    def test_cancelled_primary_with_completed_skipped_wallet_can_be_linked_once(self):
        prior, reservation = 'd' * 40, 'e' * 40
        states = dict(admit_hosted='success', publish='skipped', **{RESERVE: 'success', WALLET: 'skipped'})
        for steps in ([], [dict(name='Run isolated testnet acceptance', status='completed', conclusion='success')]):
            run = self.recovery_run(8, prior, states, (), conclusion='cancelled')
            next(job for job in run[1] if job['name'].endswith(WALLET))['steps'] = steps
            metadata = self.recovery_metadata(run, reservation=reservation)
            with self.subTest(steps=steps), patch('quote_recovery.git', return_value=prior.encode()), \
                patch('quote_recovery.verify_delta'), patch('release_inputs.version_code', return_value=42), \
                patch('hosted_claim.verify') as verify, patch('subprocess.check_output') as logs:
                if steps:
                    with self.assertRaisesRegex(ValueError, 'Skipped wallet metadata'):
                        unused_reservation(Path('.'), SOURCE, MAIN, '7', OLD, '8', metadata)
                    verify.assert_not_called()
                else:
                    self.assertEqual(unused_reservation(Path('.'), SOURCE, MAIN, '7', OLD, '8', metadata),
                                     PreclaimReservation(reservation, 'wallet_not_admitted'))
                    verify.assert_called_once()
                logs.assert_not_called()

    def test_unacknowledged_reservation_recovers_only_with_exact_ref_and_unentered_wallet(self):
        reservation = 'f' * 40
        for reserve_status, wallet_status, steps, later_states, ref_error, expected in (
            ('failure', 'skipped', [], None, None, None),
            ('cancelled', 'skipped', [], {'unsigned': 'failure'}, None, None),
            ('failure', 'failure', [], None, None, 'required boundary: build / hosted_core / wallet'),
            ('failure', 'skipped', [{'name': 'Wallet started'}], None, None, 'metadata describes executed steps'),
            ('failure', 'skipped', [], {WALLET: 'failure'}, None, 'later attempt executed the prior wallet'),
            ('failure', 'skipped', [], {RESERVE: 'failure'}, None, 'later attempt executed a new funding reservation'),
            ('failure', 'skipped', [], None, ValueError('Exact protected reservation mismatch'), 'reservation mismatch'),
        ):
            states = dict(admit_hosted='success', publish='skipped', **{RESERVE: reserve_status, WALLET: wallet_status})
            original = self.recovery_run(7, OLD, states, (), conclusion=reserve_status)
            next(job for job in original[1] if job['name'].endswith(WALLET))['steps'] = steps
            runs = [original]
            if later_states is not None:
                runs.append(self.rerun(original, later_states))
            metadata = self.recovery_metadata(*runs, reservation=reservation)
            with (
                self.subTest(reserve=reserve_status, wallet=wallet_status, later=later_states, expected=expected),
                patch('quote_recovery.git', return_value=OLD.encode()),
                patch('release_inputs.version_code', return_value=42),
                patch('hosted_claim.verify', side_effect=ref_error) as verify,
                patch('quote_recovery.subprocess.check_output') as logs,
            ):
                if expected:
                    with self.assertRaisesRegex(ValueError, expected):
                        unused_reservation(Path('.'), SOURCE, MAIN, '7', OLD, '7', metadata)
                    self.assertEqual(verify.call_count, int(ref_error is not None))
                else:
                    self.assertEqual(unused_reservation(Path('.'), SOURCE, MAIN, '7', OLD, '7', metadata),
                                     PreclaimReservation(reservation, 'wallet_not_admitted'))
                    verify.assert_called_once()
                    self.assertEqual(verify.call_args.args[:2],
                                     (dict(source=SOURCE, controller=OLD, version=42, run=7, rehearsal=False),
                                      reservation))
                logs.assert_not_called()

    def test_unacknowledged_reservation_admission_keeps_the_existing_one_use_boundary(self):
        primary = 'refs/heads/testnet-claims/release-42'
        reservation = 'f' * 40
        expected = dict(source=SOURCE, controller=OLD, version=42, run=7, rehearsal=False)
        states = dict(BUILD_JOBS, publish='skipped', **{RESERVE: 'failure', WALLET: 'skipped', QUOTE: 'success'})
        original = self.recovery_run(7, OLD, states, (*BUILD_ARTIFACTS, 'hosted-quote-receipt'))
        next(job for job in original[1] if job['name'].endswith(WALLET))['steps'] = []

        for binding, linked, rule_types, error in (
            (expected, False, ('update', 'deletion'), None),
            (dict(expected, run=8), False, ('update', 'deletion'), 'belongs to different inputs'),
            (expected, False, ('update',), 'missing its update and deletion protections'),
            (expected, True, ('update', 'deletion'), 'already has a protected funding reservation'),
        ):
            refs = [{'ref': primary}]
            if linked:
                refs.append({'ref': primary + '-preclaim-recovery'})
            metadata = self.recovery_metadata(original, refs=refs, reservation=reservation)
            api = metadata.api.side_effect

            def values(path):
                if path == '/git/commits/' + reservation:
                    return {'message': json.dumps(binding)}
                if path.startswith('/rules/branches/'):
                    return [{'type': rule} for rule in rule_types]
                return api(path)

            metadata.api.side_effect = values
            with (
                self.subTest(linked=linked, binding=binding, rule_types=rule_types),
                authorized_dispatch(),
                patch('quote_recovery.git', return_value=OLD.encode()),
                patch('quote_recovery.verify_delta', return_value=None),
                patch('release_inputs.version_code', return_value=42),
                patch('hosted_claim.claim_revision', return_value=reservation),
            ):
                if error:
                    with self.assertRaisesRegex(ValueError, error):
                        resolve(Path('.'), SOURCE, MAIN, '7', metadata, preclaim_run='7')
                else:
                    result = resolve(Path('.'), SOURCE, MAIN, '7', metadata, preclaim_run='7')
                    self.assertEqual(result['previous_reservation'], reservation)
                    self.assertEqual(result['run_missing_core'], 'true')
                    self.assertEqual(result['quote_receipt_id'], '74')

    def test_guest_failure_reports_positive_no_entry_only_before_wallet_lifecycle(self):
        launcher = Path(__file__).with_name('hosted_emulator_smoke.sh').read_text(encoding='utf-8')
        body = launcher.split("<<'PY'\n", 1)[1].split('\nPY\n', 1)[0]
        guest_script = compile(body, 'hosted_emulator_smoke:guest', 'exec')
        metadata = SimpleNamespace(gh='gh', repo='isolated-fixture')
        for failure, stage in (('boot', 'emulator_boot'), ('prep', 'wallet_input_preparation'), ('entry', None)):
            guest = Mock()
            guest.adb.side_effect = (SimpleNamespace(stdout=b'x86_64'), SimpleNamespace(stdout=b'35'))

            class Session:
                def __init__(self, *_args, **_kw):
                    pass

                def __enter__(self):
                    if failure == 'boot':
                        raise OSError('synthetic emulator boot failure')
                    return guest

                def __exit__(self, *_args):
                    return False

            def fail_core(*_args, on_lifecycle_entry):
                if failure == 'entry':
                    on_lifecycle_entry()
                raise OSError('synthetic core failure')

            stub = dict(emulator_session=SimpleNamespace(EmulatorSession=Session, SDK=object()),
                        hosted_core=SimpleNamespace(run=fail_core))
            output = io.StringIO()
            with self.subTest(failure=failure), patch_environment({
                'CODEX_GUARD_OUTPUT': 'unused-isolated-test', 'ZEC_HOSTED_TRANSPORT_PROBE': 'false',
                'ZEC_HOSTED_PRECLAIM_PROBE': 'false', 'ZEC_HOSTED_CORE_DIR': 'core', 'ZEC_HOSTED_QUOTE_DIR': '',
                'ZEC_HOSTED_FIXTURE_DIR': 'fixture', 'ZEC_CORE_RESULT': 'unused-result.json',
            }), patch.dict(sys.modules, stub), redirect_stdout(output), self.assertRaises(OSError):
                exec(guest_script, {})
            log = output.getvalue().encode()
            with patch('quote_recovery.subprocess.check_output', return_value=log):
                if stage is None:
                    self.assertEqual(log, b'Hosted wallet lifecycle entered\n')
                    with self.assertRaisesRegex(ValueError, 'did not prove'):
                        wallet_log_preclaim_stage(metadata, 42)
                else:
                    self.assertEqual(wallet_log_preclaim_stage(metadata, 42), stage)
            if stage:
                for extra in (log, b'Hosted wallet lifecycle entered\n', b'CORE_STAGE sender passed\n'):
                    with patch('quote_recovery.subprocess.check_output', return_value=log + extra):
                        with self.assertRaisesRegex(ValueError, 'did not prove'):
                            wallet_log_preclaim_stage(metadata, 42)

    def test_recovery_stops_before_funding_when_original_archive_lifetime_is_too_short(self):
        states = dict(BUILD_JOBS, publish='skipped', hosted_core='skipped', **{QUOTE: 'success'})
        run = self.recovery_run(7, OLD, states, (*BUILD_ARTIFACTS, 'hosted-quote-receipt'))
        run[2][0]['expires_at'] = (datetime.now(timezone.utc) + timedelta(hours=12)).isoformat().replace('+00:00', 'Z')
        metadata = self.recovery_metadata(run, refs=[])
        with authorized_dispatch(), patch('quote_recovery.verify_delta'), \
                self.assertRaisesRegex(ValueError, 'minimum attestation retention'):
            resolve(Path('.'), SOURCE, MAIN, '7', metadata)
        self.verify_receipts.assert_not_called()
        self.assertFalse(any('/git/matching-refs/heads/testnet-claims/' in call.args[0]
                             for call in metadata.api.call_args_list))

    def test_reservation_rechecks_expiry_with_time_for_the_wallet_job(self):
        states = dict(BUILD_JOBS, publish='skipped', hosted_core='skipped', **{QUOTE: 'success'})
        run = self.recovery_run(7, OLD, states, BUILD_ARTIFACTS)
        metadata = self.recovery_metadata(run)
        archive_id = str(run[2][0]['id'])
        require_recovery_reservation_archive('7', archive_id, OLD, metadata, core_id='72', emulator_id='73')
        with self.assertRaisesRegex(ValueError, 'original build controller'):
            require_recovery_reservation_archive('7', archive_id, MAIN, metadata, core_id='72', emulator_id='73')
        original_id = archive_id
        run[2][0]['id'] += 1_000
        with self.assertRaisesRegex(ValueError, 'differs from the admitted production ID'):
            require_recovery_reservation_archive('7', original_id, OLD, self.recovery_metadata(run), core_id='72', emulator_id='73')
        run[2][0]['id'] -= 1_000
        run[2][0]['expires_at'] = (datetime.now(timezone.utc) + timedelta(hours=24, minutes=45)).isoformat().replace(
            '+00:00', 'Z')
        with self.assertRaisesRegex(ValueError, 'minimum attestation retention'):
            require_recovery_reservation_archive('7', archive_id, OLD, self.recovery_metadata(run), core_id='72', emulator_id='73')


    def test_recovery_wallet_rechecks_the_remaining_lifetime_after_queueing(self):
        now = datetime.now(timezone.utc)
        expiry = now + timedelta(hours=24, minutes=59, seconds=30)
        archive = dict(expires_at=expiry.isoformat().replace('+00:00', 'Z'))
        with patch('quote_recovery.datetime') as clock:
            clock.now.return_value = now
            require_wallet_archive_lifetime(archive)
            clock.now.return_value = now + timedelta(minutes=5)
            with self.assertRaisesRegex(ValueError, 'minimum attestation retention'):
                require_wallet_archive_lifetime(archive)

    def test_linked_claim_ref_is_not_created_when_required_evidence_expires_too_soon(self):
        states = dict(BUILD_JOBS, publish='skipped', hosted_core='skipped', **{QUOTE: 'success'})
        previous = 'd' * 40
        now = datetime.now(timezone.utc)
        names = (*BUILD_ARTIFACTS, 'hosted-quote-receipt')
        for position, artifact_name in enumerate(names[1:], 1):
            run = self.recovery_run(7, OLD, states, names)
            run[2][position]['expires_at'] = (now + timedelta(minutes=58)).isoformat().replace('+00:00', 'Z')
            metadata = self.recovery_metadata(run)
            with self.subTest(artifact=artifact_name), patch_environment(
                GITHUB_REF='refs/heads/main', GITHUB_RUN_ATTEMPT='1', GITHUB_SHA=MAIN,
                GITHUB_REPOSITORY=REPOSITORY, GITHUB_RUN_ID='11', REHEARSAL='false', REHEARSAL_NUMBER='1',
                SOURCE_SHA=SOURCE, ORIGINAL_BUILD_CONTROLLER=OLD, ORIGINAL_ARTIFACT_RUN='7',
                ORIGINAL_PRODUCTION_ID='71', ORIGINAL_TESTNET_ID='72', ORIGINAL_EMULATOR_ID='73',
                ORIGINAL_QUOTE_RECEIPT=f'74:7:{OLD}', PREVIOUS_RESERVATION=previous, PRECLAIM_RUN='8',
            ), patch('quote_recovery.unused_reservation', return_value=PreclaimReservation(previous, '')), \
                    patch('quote_recovery.verify_delta'), patch('hosted_claim.Metadata', return_value=metadata), \
                    patch('release_inputs.version_code', return_value=900_000_000), \
                    patch('hosted_claim.reserve') as reserve:
                with self.assertRaisesRegex(ValueError, artifact_name):
                    hosted_claim.main()
                reserve.assert_not_called()

    def test_queued_wallet_rechecks_test_archives_and_the_selected_quote_receipt(self):
        now = datetime.now(timezone.utc)
        states = dict(BUILD_JOBS, publish='skipped', hosted_core='skipped', **{QUOTE: 'success'})
        for position, name in enumerate(('core-testnet-candidate', 'isolated-ui-repro-apk', 'hosted-quote-receipt'), 1):
            run = self.recovery_run(7, OLD, states, (*BUILD_ARTIFACTS, 'hosted-quote-receipt'))
            run[2][position]['expires_at'] = (now + timedelta(minutes=60)).isoformat().replace('+00:00', 'Z')
            metadata = self.recovery_metadata(run)
            with self.subTest(artifact=name), patch('quote_recovery.datetime') as clock:
                clock.now.return_value = now
                required = dict(core_id='72', emulator_id='73', quote_receipt=f'74:7:{OLD}')
                require_wallet_recovery_inputs(metadata, '7', OLD, **required)
                clock.now.return_value = now + timedelta(minutes=2)
                with self.assertRaisesRegex(ValueError, name):
                    require_wallet_recovery_inputs(metadata, '7', OLD, **required)
                if position == 3:
                    require_wallet_recovery_inputs(metadata, '7', OLD, core_id='72', emulator_id='73')

    def test_recovery_quote_lifetime_uses_the_same_dispatch_time_at_admission_and_signing(self):
        started = datetime.now(timezone.utc).replace(microsecond=0)

        def expiry(minutes):
            return (started + timedelta(minutes=minutes)).strftime('%Y-%m-%dT%H:%M:%SZ')

        states = dict(BUILD_JOBS, publish='skipped', hosted_core='skipped', **{QUOTE: 'success'})
        original = self.recovery_run(7, OLD, states, (*BUILD_ARTIFACTS, 'hosted-quote-receipt'))
        explicit = self.recovery_run(8, MAIN, dict(admit_hosted='success', publish='failure', **{QUOTE: 'success'}),
                                     ('hosted-quote-receipt',))
        with authorized_dispatch(started.isoformat()), patch('quote_recovery.verify_delta'), \
                patch('release_inputs.version_code', return_value=42), patch('quote_recovery.datetime') as clock:
            clock.now.return_value = started
            original[2][-1]['expires_at'] = expiry(60)
            admitted = resolve(Path('.'), SOURCE, MAIN, '7', self.recovery_metadata(original, refs=[]))
            self.assertEqual(admitted['quote_receipt_id'], '74')
            clock.now.return_value = started + timedelta(minutes=2)
            signer = resolve(Path('.'), SOURCE, MAIN, '7', self.recovery_metadata(original, refs=[]), signing=True)
            self.assertEqual(signer, admitted)

            original[2][-1]['expires_at'] = expiry(59)
            fresh = resolve(Path('.'), SOURCE, MAIN, '7', self.recovery_metadata(original, refs=[]))
            self.assertEqual(fresh['quote_before_claim'], 'true')
            self.assertNotIn('quote_receipt_id', fresh)
            metadata = self.recovery_metadata(original, explicit, refs=[])
            selected = resolve(Path('.'), SOURCE, MAIN, '7', metadata, quote_run='8')
            self.assertEqual(selected['quote_receipt_id'], '81')
            self.assertNotIn('quote_before_claim', selected)

            explicit[2][0]['expires_at'] = expiry(59)
            with self.assertRaisesRegex(ValueError, 'Selected quote recovery receipt expires'):
                resolve(Path('.'), SOURCE, MAIN, '7', self.recovery_metadata(original, explicit, refs=[]), quote_run='8')

    def test_signing_recovery_can_select_the_quote_that_preceded_a_recovered_wallet(self):
        begun = datetime.now(timezone.utc).replace(microsecond=0)
        states = dict(BUILD_JOBS, publish='skipped', hosted_core='skipped', **{QUOTE: 'success'})
        original = self.recovery_run(7, OLD, states, (*BUILD_ARTIFACTS, 'hosted-quote-receipt'))
        original[2][-1]['expires_at'] = (begun + timedelta(minutes=58)).strftime('%Y-%m-%dT%H:%M:%SZ')
        wallet_states = dict(admit_hosted='success', publish='failure', **{
            WALLET: 'success', RESERVE: 'success', PREPARE: 'success', 'recovery_quotes / quote-cycles': 'success',
        })
        replacement = self.recovery_run(8, MAIN, wallet_states, (
            'hosted-core-receipt', 'core-direct-candidate', 'hosted-quote-receipt',
        ))
        replacement[0]['created_at'] = begun.isoformat()
        with patch('quote_recovery.verify_delta'), patch('release_inputs.version_code', return_value=42):
            with authorized_dispatch(begun.isoformat()):
                wallet = resolve(Path('.'), SOURCE, MAIN, '7', self.recovery_metadata(original, refs=[]))
                self.assertEqual(wallet['quote_before_claim'], 'true')

            with authorized_dispatch((begun + timedelta(minutes=30)).isoformat()):
                recovered = resolve(Path('.'), SOURCE, MAIN, '7',
                                    self.recovery_metadata(original, replacement, refs=[]),
                                    quote_run='8', core_run='8', signing=True)
                self.assertEqual((recovered['core_receipt_id'], recovered['quote_receipt_id']), ('81', '83'))
                self.assertEqual((recovered['core_run'], recovered['quote_run']), (8, 8))
                self.assertNotIn('run_missing_core', recovered)
                self.assertNotIn('quote_before_claim', recovered)

    def test_queued_zero_claim_upgrade_checks_original_archives_before_staging(self):
        workflow = Path('.github/workflows/hosted-core.yml').read_text(encoding='utf-8')
        step = workflow.split('      - name: Fetch exact original app and direct test harness\n', 1)[1]
        step = step.split('\n      - name:', 1)[0]
        script = dedent(step.split("          PYTHONPATH=.private python3 -B - <<'PY'\n", 1)[1]
                        .removesuffix('          PY\n').removesuffix('          PY'))
        now = datetime.now(timezone.utc)
        original = self.recovery_run(7, OLD, dict(BUILD_JOBS, publish='skipped', **{QUOTE: 'success'}),
                                     (*BUILD_ARTIFACTS, 'hosted-quote-receipt'))
        original[2][-1]['expires_at'] = (now + timedelta(minutes=60)).strftime('%Y-%m-%dT%H:%M:%SZ')
        inputs = dict(UPGRADE_RECOVERY_RUN='7', ORIGINAL_RUN='7', ORIGINAL_CONTROLLER=OLD, ORIGINAL_CORE_ID='72',
                      UPGRADE_EMULATOR_ID='73', UPGRADE_QUOTE_RECEIPT=f'74:7:{OLD}', ZEC_CORE_SOURCE=SOURCE,
                      CORE_ID='75', PRODUCTION_ID='71', HARNESS_RUN='7', HARNESS_CONTROLLER=OLD)
        with patch_environment(inputs), patch('release_metadata.Metadata', return_value=self.recovery_metadata(original)), \
                patch('hosted_core.stage_upgrade') as stage, patch('quote_recovery.datetime') as clock:
            clock.now.return_value = now + timedelta(minutes=2)
            with self.assertRaisesRegex(ValueError, 'hosted-quote-receipt expires before recovery wallet'):
                exec(compile(script, '<upgrade intake>', 'exec'), {})
            stage.assert_not_called()
            clock.now.return_value = now
            original[2][0]['expires_at'] = (now + timedelta(hours=24, minutes=58)).strftime('%Y-%m-%dT%H:%M:%SZ')
            with self.assertRaisesRegex(ValueError, 'minimum attestation retention'):
                exec(compile(script, '<upgrade intake>', 'exec'), {})
            stage.assert_not_called()
            original[2][0]['expires_at'] = (now + timedelta(days=2)).strftime('%Y-%m-%dT%H:%M:%SZ')
            exec(compile(script, '<upgrade intake>', 'exec'), {})
            stage.assert_called_once()

    def test_funded_recovery_binds_original_jobs_artifacts_and_reservation(self):
        states = dict(BUILD_JOBS, publish='skipped',
                      **{RESERVE: 'success', WALLET: 'failure', PREPARE: 'success', QUOTE: 'success'})
        names = (*BUILD_ARTIFACTS, 'hosted-quote-receipt', 'core-direct-candidate')
        claim = dict(ref='refs/heads/testnet-claims/release-42', object={'sha': 'd' * 40})

        def run_case(outcomes, available, reservations, *, signing=False, quote_run='', **changes):
            run, jobs, artifacts = self.recovery_run(7, OLD, outcomes, available)
            metadata = self.recovery_metadata((dict(run, **changes), jobs, artifacts), refs=reservations)
            return resolve(Path('.'), SOURCE, MAIN, '7', metadata, quote_run, signing=signing)

        with authorized_dispatch(), patch('quote_recovery.verify_delta') as delta, \
                patch('funded_reuse.select', return_value={'core': {}, 'origin': {}, 'fixture': {}}) as select, \
                patch('release_inputs.version_code', return_value=42), patch('hosted_claim.verify') as verify:
            expected = dict(original_controller=OLD, reuse_funded='true', production_id='71',
                            core_id='72', quote_id='73', quote_receipt_id='74', quote_controller=OLD, quote_run=7,
                            prepared_id='75')
            self.assertEqual(run_case(states, names, [claim]), expected)
            self.assertEqual(run_case(states, names, [claim], signing=True), expected)
            delta.assert_called_with(Path('.'), SOURCE, OLD, MAIN, funded=True, preclaim_stage=None)
            self.assertEqual(select.call_count, 2)
            self.assertEqual(verify.call_args.args[0], dict(source=SOURCE, controller=OLD, version=42, run=7,
                                                            rehearsal=False))

            idle = dict(BUILD_JOBS, **{QUOTE: 'success'})
            recovered = run_case(idle, names[:-1], [], conclusion='cancelled')
            self.assertEqual(recovered, {key: value for key, value in expected.items() if key != 'prepared_id'})
            orphaned_quote = run_case(dict(idle, **{QUOTE: 'failure'}), names, [], conclusion='cancelled')
            self.assertEqual(orphaned_quote, {
                key: recovered[key] for key in ('original_controller', 'reuse_funded',
                                                'production_id', 'core_id', 'quote_id')
            })
            failed_quote = dict(states, **{QUOTE: 'failure'})
            without_quote = (*BUILD_ARTIFACTS, 'core-direct-candidate')
            recovered = run_case(failed_quote, without_quote, [claim])
            quote_receipt_keys = {'quote_receipt_id', 'quote_controller', 'quote_run'}
            self.assertEqual(recovered, {
                key: '74' if key == 'prepared_id' else value
                for key, value in expected.items() if key not in quote_receipt_keys
            })
            selected_quote = dict(quote_receipt_id='81', quote_run=8, quote_controller='e' * 40)
            with patch('quote_recovery.resolve_quotes', return_value=selected_quote) as reuse_quotes:
                failed_upgrade = dict(failed_quote, **{RESERVE: 'skipped'})
                result = run_case(failed_upgrade, without_quote, [], quote_run='8')
                self.assertEqual(result, dict(expected, **selected_quote) | {'prepared_id': '74'})
                self.assertTrue(reuse_quotes.call_args.kwargs['funded'])

            for outcomes, available, reservations, changes, error in (
                (states, names, [claim], {'status': 'in_progress'}, 'trusted custom run'),
                (dict(idle, **{WALLET: None}), names, [], {'conclusion': 'cancelled'}, 'wallet'),
                (dict(idle, publish='success'), names, [], {'conclusion': 'cancelled'}, 'publish'),
                (states, names, [], {}, 'original protected funding reservation'),
                (states, names, [claim, dict(claim, ref=claim['ref'] + '-preclaim-recovery')], {},
                 'linked funding reservation'),
                (states, (*names, 'hosted-core-receipt'), [claim], {}, 'previous wallet receipt'),
            ):
                with self.subTest(error=error), self.assertRaisesRegex(ValueError, error):
                    run_case(outcomes, available, reservations, **changes)

            select.return_value = None
            with self.assertRaisesRegex(ValueError, 'qualified funded reuse'):
                run_case(idle, names, [], conclusion='cancelled')

    def test_interrupted_unfunded_upload_keeps_exact_builds_and_accepts_a_replacement(self):
        original_jobs = dict(BUILD_JOBS, publish='skipped', **{
            WALLET: 'failure', RESERVE: 'skipped', PREPARE: 'success', QUOTE: 'success',
        })
        original = self.recovery_run(7, OLD, original_jobs, (
            *BUILD_ARTIFACTS, 'hosted-quote-receipt', 'core-direct-candidate', 'hosted-upgrade-receipt',
        ))
        replacement_jobs = dict(admit_hosted='success', publish='failure', **{
            WALLET: 'success', RESERVE: 'skipped', PREPARE: 'success',
        })
        replacement = self.recovery_run(8, MAIN, replacement_jobs, (
            'hosted-upgrade-receipt', 'core-direct-candidate',
        ))
        with (
            authorized_dispatch(),
            patch('quote_recovery.verify_delta', return_value=None),
            patch('quote_recovery.verify_receipt_delta'),
            patch('release_inputs.version_code', return_value=42),
            patch('funded_reuse.select', return_value={'core': {}, 'origin': {}, 'fixture': {}}) as select,
        ):
            metadata = self.recovery_metadata(original, replacement, refs=[])
            pending = resolve(Path('.'), SOURCE, MAIN, '7', metadata)
            self.assertEqual(pending, dict(original_controller=OLD, production_id='71', core_id='72', quote_id='73',
                                           quote_receipt_id='74', quote_run=7, quote_controller=OLD,
                                           prepared_id='75', reuse_funded='true'))
            result = resolve(Path('.'), SOURCE, MAIN, '7', metadata, core_run='8', signing=True)
            self.assertEqual(result, dict(pending, core_receipt_id='81', core_run=8, core_controller=MAIN,
                                          prepared_id='82', prepared_run=8, prepared_controller=MAIN))
            self.assertNotIn('/actions/artifacts/76', [call.args[0] for call in metadata.api.call_args_list])

            for ending in ('', '-preclaim-recovery'):
                reservation = {'ref': 'refs/heads/testnet-claims/release-42' + ending}
                blocked = self.recovery_metadata(original, replacement, refs=[reservation])
                for core_run in ('', '8'):
                    with (
                        self.subTest(ending=ending, core_run=core_run),
                        self.assertRaisesRegex(ValueError, 'protected funding reservation'),
                    ):
                        resolve(Path('.'), SOURCE, MAIN, '7', blocked, core_run=core_run)

            select.side_effect = lambda _source, controller, *_args, **_kwargs: {'fixture': controller}
            with self.assertRaisesRegex(ValueError, 'original funded evidence and upgrade fixture'):
                resolve(Path('.'), SOURCE, MAIN, '7', metadata)
            select.side_effect = None

            wrong = self.recovery_run(8, MAIN, dict(replacement_jobs, **{RESERVE: 'success'}), (
                'hosted-core-receipt', 'core-direct-candidate',
            ))
            with self.assertRaisesRegex(ValueError, 'zero-claim wallet run'):
                resolve(Path('.'), SOURCE, MAIN, '7', self.recovery_metadata(original, wrong, refs=[]), core_run='8')

    def test_funded_launcher_change_requires_fresh_stage_evidence(self):
        delta = b'.private/hosted_emulator_smoke.sh\0'
        with patch('quote_recovery.verify_build_candidate'), \
                patch('quote_recovery.git', side_effect=[OLD.encode(), delta]):
            self.assertIsNone(verify_delta(Path('.'), SOURCE, OLD, MAIN, funded=True))

        for stage in ('Quote', 'Wallet'):
            with self.subTest(stage=stage), patch('quote_recovery.git', side_effect=[OLD.encode(), delta]):
                with self.assertRaisesRegex(ValueError, stage + ' execution inputs changed'):
                    verify_receipt_delta(Path('.'), OLD, MAIN, stage)

    def test_funded_recovery_delta_rejects_quote_runner_changes(self):
        for path, allowed in ((b'.private/funded_reuse.py\0', True),
                              (b'.private/tor_resident_ui_driver.py\0', False)):
            with self.subTest(path=path), patch('quote_recovery.verify_build_candidate'), \
                    patch('quote_recovery.git', side_effect=[OLD.encode(), path, b'', b'']):
                if allowed:
                    verify_delta(Path('.'), SOURCE, OLD, MAIN, funded=True)
                else:
                    with self.assertRaisesRegex(ValueError, 'outside funded recovery paths'):
                        verify_delta(Path('.'), SOURCE, OLD, MAIN, funded=True)

    def test_reviewed_quote_runner_does_not_invalidate_wallet_evidence(self):
        from quote_recovery import QUOTE_BRIDGE_SOURCE, REVIEWED_QUOTE_RUNNER_TRANSITIONS

        root = Path('.')
        changed = '\0'.join(REVIEWED_QUOTE_RUNNER_TRANSITIONS).encode() + b'\0'
        for alteration in (None, 'unexpected blob', 'executable', 'deleted'):
            def git_response(_root, command, *args):
                if command == 'merge-base':
                    return OLD.encode()
                if command == 'diff':
                    return changed
                revision, _separator, path = args
                blob = REVIEWED_QUOTE_RUNNER_TRANSITIONS[path][0][revision == MAIN]
                mode = '100644'
                if revision == MAIN and path == QUOTE_BRIDGE_SOURCE:
                    if alteration == 'deleted':
                        return b''
                    if alteration == 'executable':
                        mode = '100755'
                    if alteration == 'unexpected blob':
                        blob = 'd' * 40
                return f'{mode} blob {blob}\t{path}\n'.encode()

            with self.subTest(alteration=alteration), patch('quote_recovery.verify_build_candidate'), \
                    patch('quote_recovery.git', side_effect=git_response):
                if alteration is None:
                    verify_delta(root, SOURCE, OLD, MAIN, funded=True)
                    verify_receipt_delta(root, OLD, MAIN, 'Wallet')
                else:
                    with self.assertRaisesRegex(ValueError, 'outside funded recovery paths'):
                        verify_delta(root, SOURCE, OLD, MAIN, funded=True)
                    with self.assertRaisesRegex(ValueError, 'Wallet execution inputs changed'):
                        verify_receipt_delta(root, OLD, MAIN, 'Wallet')
                with self.assertRaisesRegex(ValueError, 'Quote execution inputs changed'):
                    verify_receipt_delta(root, OLD, MAIN, 'Quote')

    def test_funded_recovery_admits_the_prior_deployed_quote_runner_blobs(self):
        paths = {
            '.private/size_workflow_ui_scenario.py': (
                'a9d8117abbd61dcb6fbd09c1f448e6f6945fbceb', '6eadd31a57fcc90b7ed141afbe2ac165f6ce36ff',
            ),
            '.private/tor_resident_ui_driver.py': (
                '46da6cd91f9ccb320d4ef976df81eaaa5b8375e2', '0bbcd78ab97712a4cb546098cceaa57f649fdc01',
            ),
        }
        delta = '\0'.join(paths).encode() + b'\0'

        def git_response(_root, command, *args):
            if command == 'merge-base':
                return OLD.encode()
            if command == 'diff':
                return delta
            revision, _separator, path = args
            blob = paths[path][revision == MAIN]
            return f'100644 blob {blob}\t{path}\n'.encode()

        with patch('quote_recovery.verify_build_candidate'), patch('quote_recovery.git', side_effect=git_response):
            verify_delta(Path('.'), SOURCE, OLD, MAIN, funded=True)
            verify_receipt_delta(Path('.'), OLD, MAIN, 'Wallet')
            with self.assertRaisesRegex(ValueError, 'Quote execution inputs changed'):
                verify_receipt_delta(Path('.'), OLD, MAIN, 'Quote')

    def test_funded_recovery_admits_only_the_exact_release_40_scroll_repair(self):
        path = '.private/size_workflow_ui_scenario.py'
        before = '6eadd31a57fcc90b7ed141afbe2ac165f6ce36ff'
        after = 'fb176476bf2fbf2600e83b1c9ead10af25870266'
        other = 'a9d8117abbd61dcb6fbd09c1f448e6f6945fbceb'
        delta = (path + '\0').encode()

        for source_blob, target_blob, target_mode, admitted in (
            (before, after, '100644', True),
            (other, after, '100644', False),
            (before, after, '100755', False),
        ):
            with self.subTest(source=source_blob, target_mode=target_mode), \
                    patch('quote_recovery.verify_build_candidate'), patch('quote_recovery.git', side_effect=[
                        OLD.encode(), delta, f'100644 blob {source_blob}\t{path}\n'.encode(),
                        f'{target_mode} blob {target_blob}\t{path}\n'.encode(),
                    ]):
                if admitted:
                    verify_delta(Path('.'), SOURCE, OLD, MAIN, funded=True)
                else:
                    with self.assertRaisesRegex(ValueError, 'outside funded recovery paths'):
                        verify_delta(Path('.'), SOURCE, OLD, MAIN, funded=True)
        with patch('quote_recovery.git', side_effect=[OLD.encode(), delta]):
            with self.assertRaisesRegex(ValueError, 'Quote execution inputs changed'):
                verify_receipt_delta(Path('.'), OLD, MAIN, 'Quote')


    def test_passing_quotes_reuse_requires_unchanged_runner_and_no_prior_attestation(self):
        quote_head = 'd' * 40
        run, jobs, receipts = self.recovery_run(8, quote_head, dict(admit_hosted='success', publish='failure',
                                             **{QUOTE: 'success'}), ('hosted-quote-receipt',))
        for delta, artifacts, error in (
            (b'.private/publish.py\0', receipts, None),
            (b'.private/tor_resident_ui_driver.py\0', receipts, 'execution inputs changed'),
            (b'.private/publish.py\0', [*receipts, {'name': 'release-attestation-1'}], 'no publication attestation'),
        ):
            metadata = self.recovery_metadata((run, jobs, artifacts))
            with self.subTest(delta=delta, error=error), patch('quote_recovery.verify_delta'), \
                patch('quote_recovery.verify_receipt_delta', wraps=verify_receipt_delta), \
                patch('quote_recovery.git', side_effect=[quote_head.encode(), delta]):
                if error:
                    with self.assertRaisesRegex(ValueError, error):
                        resolve_quotes(Path('.'), SOURCE, MAIN, OLD, '8', metadata)
                else:
                    self.assertEqual(resolve_quotes(Path('.'), SOURCE, MAIN, OLD, '8', metadata),
                                     {'quote_receipt_id': '81', 'quote_controller': quote_head, 'quote_run': 8})

    def test_completed_wallet_or_upgrade_recovery_keeps_independent_apk_and_quote_producers(self):
        repair = 'd' * 40
        original_jobs = {
            'admit_hosted': 'success', 'unsigned': 'success', 'emulator': 'success',
            'testnet_apk / testnet': 'success', 'hosted_core / prepare-direct': 'success',
            'hosted_core / reserve': 'success', 'hosted_core / wallet': 'failure',
            'hosted_quotes / quote-cycles': 'success', 'publish': 'skipped',
        }
        original_names = (*tuple(ARTIFACTS.values())[:3], 'hosted-quote-receipt', 'core-direct-candidate')
        original = self.recovery_run(7, OLD, original_jobs, original_names)
        for funded, keep_prepared in ((False, False), (True, False), (True, True)):
            recovery_jobs = {
                'admit_hosted': 'success', 'unsigned': 'skipped', 'emulator': 'skipped',
                'hosted_core / prepare-direct': 'skipped' if keep_prepared else 'success',
                'hosted_core / reserve': 'skipped' if funded else 'success',
                'hosted_core / wallet': 'success', 'publish': 'failure',
            }
            receipt = 'hosted-upgrade-receipt' if funded else 'hosted-core-receipt'
            names = (receipt,) if keep_prepared else (receipt, 'core-direct-candidate')
            later = self.recovery_run(8, repair, recovery_jobs, names)
            with self.subTest(funded=funded, keep_prepared=keep_prepared), \
                    authorized_dispatch() as dispatch, patch('quote_recovery.verify_delta'), \
                    patch('quote_recovery.verify_receipt_delta'), patch('quote_recovery.unused_reservation') as reserve, \
                    patch('funded_reuse.select') as select:
                meta = self.recovery_metadata(original, later)
                result = resolve(Path('.'), SOURCE, MAIN, '7', meta, core_run='8')
                self.assertEqual(result['production_id'], '71')
                self.assertEqual(result['core_id'], '72')
                self.assertEqual(result['quote_run'], 7)
                self.assertEqual(result['quote_receipt_id'], '74')
                self.assertEqual(result['core_run'], 8)
                self.assertEqual(result['core_controller'], repair)
                self.assertEqual(result['core_receipt_id'], '81')
                self.assertEqual(result['prepared_id'], '75' if keep_prepared else '82')
                self.assertEqual(result['prepared_run'], 7 if keep_prepared else 8)
                self.assertEqual(result.get('reuse_funded'), 'true' if funded else None)
                self.assertNotIn('run_missing_core', result)
                self.assertNotIn('same_controller_retry', result)
                reserve.assert_not_called()
                select.assert_not_called()
                self.assertEqual(dispatch.call_args.kwargs['core_run'], '8')
                for change, error in (
                    ('wrong attempt', 'Recovery job run, attempt'),
                    ('wrong wallet job', 'Recovery job run, attempt'),
                    ('expired wallet receipt', 'exact trusted run and role'),
                    ('wrong prepared artifact', 'exact trusted run and role'),
                    ('late preparation archive', 'successful core-direct-candidate'),
                    ('publication attestation', 'no publication attestation'),
                ):
                    changed_run, changed_jobs, changed_artifacts = self.recovery_run(8, repair, recovery_jobs, names)
                    if change == 'wrong attempt':
                        next(job for job in changed_jobs if job['name'].endswith('/ wallet'))['run_attempt'] = 2
                    elif change == 'wrong wallet job':
                        next(job for job in changed_jobs if job['name'].endswith('/ wallet'))['run_id'] = 7
                    elif change == 'expired wallet receipt':
                        changed_artifacts[0]['expired'] = True
                    elif change in ('wrong prepared artifact', 'late preparation archive'):
                        if keep_prepared:
                            continue
                        if change == 'wrong prepared artifact':
                            changed_artifacts[1]['workflow_run']['head_sha'] = OLD
                        else:
                            changed_artifacts[1]['created_at'] = '2026-11-22T08:10:00Z'
                    else:
                        changed_artifacts.append({'name': 'release-attestation-1'})
                    with self.subTest(change=change), self.assertRaisesRegex(ValueError, error):
                        resolve(Path('.'), SOURCE, MAIN, '7',
                                self.recovery_metadata(original, (changed_run, changed_jobs, changed_artifacts)),
                                core_run='8')
                with self.assertRaisesRegex(ValueError, 'failed pre-claim run'):
                    resolve(Path('.'), SOURCE, MAIN, '7', meta, core_run='8', preclaim_run='7')
                with self.assertRaisesRegex(ValueError, 'live artifact for recovery: validated-unsigned-apk'):
                    resolve(Path('.'), SOURCE, MAIN, '8', self.recovery_metadata(later))

    def test_reserved_same_controller_quote_receipt_survives_signer_failure(self):
        original_jobs = {
            'admit_hosted': 'success', 'unsigned': 'success', 'emulator': 'success',
            'testnet_apk / testnet': 'success', 'hosted_core / wallet': 'success',
            'hosted_quotes / quote-cycles': 'failure', 'publish': 'skipped',
        }
        original = self.recovery_run(7, OLD, original_jobs, tuple(ARTIFACTS.values()))
        retry = self.recovery_run(8, OLD, {
            'admit_hosted': 'success', 'reserve_quote_retry': 'success',
            'hosted_quotes / quote-cycles': 'success', 'publish': 'failure',
        }, ('hosted-quote-receipt',))
        for signer, attempt, selector in ((OLD, '1', '8'), (MAIN, '1', '8'), (OLD, '2', '')):
            with self.subTest(signer=signer, attempt=attempt), \
                    patch_environment({'GITHUB_RUN_ATTEMPT': attempt, 'GITHUB_RUN_ID': '8' if not selector else '9'}), \
                    authorized_dispatch(), patch('quote_recovery.verify_build_candidate'), \
                    patch('quote_recovery.verify_delta'), patch('quote_recovery.verify_receipt_delta') as delta, \
                    patch('quote_recovery.require_transient_quote_failure') as transient, \
                    patch('quote_recovery.verify_quote_reservation') as reservation:
                meta = self.recovery_metadata(original, retry)
                outputs = resolve(Path('.'), SOURCE, signer, '7', meta, selector, signing=attempt != '1')
                self.assertEqual(outputs['quote_run'], 8)
                self.assertEqual(outputs['quote_receipt_id'], '81')
                self.assertNotIn('same_controller_retry', outputs)
                self.assertNotIn('run_missing_core', outputs)
                transient.assert_called_once()
                reservation.assert_called_once_with(SOURCE, OLD, '7', '8', meta)
                self.assertEqual(delta.call_count, 2)
                delta.assert_any_call(Path('.'), OLD, signer, 'Wallet')
                delta.assert_any_call(Path('.'), OLD, signer, 'Quote')
                if not selector:
                    self.assertIn('/actions/runs/8/attempts/1/jobs', [call.args[0] for call in meta.pages.call_args_list])
                reservation.side_effect = ValueError('Protected reservation belongs to different inputs')
                with self.assertRaisesRegex(ValueError, 'different inputs'):
                    resolve(Path('.'), SOURCE, signer, '7', meta, selector, signing=attempt != '1')
                reservation.side_effect = None
                transient.side_effect = ValueError('Original quote job did not prove a transient failure')
                with self.assertRaisesRegex(ValueError, 'transient failure'):
                    resolve(Path('.'), SOURCE, signer, '7', meta, selector, signing=attempt != '1')

    def test_cancelled_original_reuses_passing_acceptance_without_funded_eligibility(self):
        states = {
            'admit_hosted': 'success', 'unsigned': 'success', 'emulator': 'success',
            'testnet_apk / testnet': 'success', 'hosted_core / wallet': 'success',
            'hosted_core / reserve': 'success', 'hosted_core / prepare-direct': 'success',
            'hosted_quotes / quote-cycles': 'success', 'publish': 'cancelled',
        }
        names = (*ARTIFACTS.values(), 'hosted-quote-receipt', 'core-direct-candidate')
        for outcome, artifact_names, error in (
            (states, names, None),
            ({key: value for key, value in states.items() if key != 'publish'}, names, None),
            (dict(states, publish=None), names, 'build / publish'),
            (dict(states, **{QUOTE: 'cancelled'}), (*names[:4], names[-1]), None),
            ({key: value for key, value in states.items() if key != QUOTE}, (*names[:4], names[-1]), None),
            (states, (*names[:4], names[-1]), None),
            (states, (*names, 'release-attestation-1'), 'retained publication attestation'),
        ):
            original = self.recovery_run(7, OLD, outcome, artifact_names, conclusion='cancelled')
            with self.subTest(error=error), authorized_dispatch(), \
                    patch('quote_recovery.verify_delta'), patch('funded_reuse.select', return_value=None) as select:
                meta = self.recovery_metadata(original)
                if error:
                    with self.assertRaisesRegex(ValueError, error):
                        resolve(Path('.'), SOURCE, MAIN, '7', meta)
                else:
                    outputs = resolve(Path('.'), SOURCE, MAIN, '7', meta)
                    self.assertEqual(outputs['core_receipt_id'], '74')
                    expected_quote = outcome.get(QUOTE) == 'success' and 'hosted-quote-receipt' in artifact_names
                    self.assertEqual(outputs.get('quote_receipt_id'), '75' if expected_quote else None)
                    self.assertNotIn('run_missing_core', outputs)
                    self.assertNotIn('reuse_funded', outputs)
                select.assert_not_called()

    def test_cancelled_quote_upload_keeps_passing_wallet_and_accepts_fresh_quotes(self):
        states = dict(BUILD_JOBS, publish='skipped',
                      **{WALLET: 'success', RESERVE: 'success', PREPARE: 'success', QUOTE: 'cancelled'})
        names = (*ARTIFACTS.values(), 'hosted-quote-receipt', 'core-direct-candidate')
        fresh = self.recovery_run(
            8, MAIN, dict(admit_hosted='success', publish='skipped', **{LINKED_QUOTE: 'success'}),
            ('hosted-quote-receipt',),
        )
        for outcome in ('cancelled', 'failure'):
            with self.subTest(outcome=outcome), authorized_dispatch(), \
                    patch('quote_recovery.verify_delta'), patch('funded_reuse.select') as select:
                original = self.recovery_run(7, OLD, dict(states, **{QUOTE: outcome}), names, conclusion=outcome)
                metadata = self.recovery_metadata(original, fresh)
                result = resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                self.assertEqual(result, dict(original_controller=OLD, production_id='71', core_id='72',
                                              quote_id='73', core_receipt_id='74', core_controller=OLD,
                                              core_run=7, prepared_id='76'))
                result = resolve(Path('.'), SOURCE, MAIN, '7', metadata, quote_run='8', signing=True)
                self.assertEqual((result['quote_receipt_id'], result['quote_run']), ('81', 8))
                self.assertEqual((result['core_receipt_id'], result['core_run']), ('74', 7))
                self.assertNotIn('run_missing_core', result)
                self.assertNotIn('/actions/artifacts/75', [call.args[0] for call in metadata.api.call_args_list])
                self.assertFalse(any('/testnet-claims/' in call.args[0] for call in metadata.api.call_args_list))
                select.assert_not_called()

    def test_successful_quote_rerun_keeps_its_bound_receipt(self):
        states = dict(BUILD_JOBS, publish='skipped',
                      **{WALLET: 'success', RESERVE: 'success', PREPARE: 'success', QUOTE: 'cancelled'})
        names = (*ARTIFACTS.values(), 'hosted-quote-receipt', 'core-direct-candidate')
        original = self.recovery_run(7, OLD, states, names, conclusion='cancelled')
        later = self.rerun(original, dict(admit_hosted='success', publish='skipped', **{QUOTE: 'success'}))
        with authorized_dispatch(), patch('quote_recovery.verify_delta'):
            with self.assertRaisesRegex(ValueError, 'successful hosted-quote-receipt'):
                resolve(Path('.'), SOURCE, MAIN, '7', self.recovery_metadata(original, later))
            original[2][4]['created_at'] = '2026-11-22T08:10:00Z'
            result = resolve(Path('.'), SOURCE, MAIN, '7', self.recovery_metadata(original, later))
        self.assertEqual((result['quote_receipt_id'], result['quote_run']), ('75', 7))
        self.assertEqual((result['core_receipt_id'], result['core_run']), ('74', 7))
        self.assertNotIn('run_missing_core', result)

    def test_failed_quote_archive_cannot_block_a_proven_prewallet_recovery(self):
        fresh = self.recovery_run(
            8, MAIN, dict(admit_hosted='success', publish='skipped', **{LINKED_QUOTE: 'success'}),
            ('hosted-quote-receipt',),
        )
        claim = dict(ref='refs/heads/testnet-claims/release-42')
        tor = 'hosted_core / provision-tor'
        cases = ((PREPARE, 'failure'), (tor, 'cancelled'))
        for stage, conclusion in cases:
            states = dict(BUILD_JOBS, publish='skipped', **{
                PREPARE: 'skipped', tor: 'skipped', RESERVE: 'skipped', WALLET: 'skipped', QUOTE: conclusion,
            })
            states[stage] = conclusion
            original = self.recovery_run(
                7, OLD, states, (*BUILD_ARTIFACTS, 'hosted-quote-receipt'), conclusion=conclusion,
            )
            with self.subTest(stage=stage), authorized_dispatch(), \
                    patch('quote_recovery.verify_delta'), patch('funded_reuse.select', return_value=None), \
                    patch('release_inputs.version_code', return_value=42):
                metadata = self.recovery_metadata(original, fresh, refs=[])
                result = resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                self.assertEqual(result, dict(original_controller=OLD, production_id='71', core_id='72',
                                              quote_id='73', run_missing_core='true'))
                result = resolve(Path('.'), SOURCE, MAIN, '7', metadata, quote_run='8')
                self.assertEqual((result['quote_receipt_id'], result['quote_run']), ('81', 8))
                self.assertEqual(result['run_missing_core'], 'true')
                self.assertNotIn('/actions/artifacts/74', [call.args[0] for call in metadata.api.call_args_list])
                with self.assertRaisesRegex(ValueError, 'protected funding reservation'):
                    resolve(Path('.'), SOURCE, MAIN, '7', self.recovery_metadata(original, refs=[claim]))

    def test_unavailable_original_quotes_keep_wallet_and_allow_fresh_receipt(self):
        states = dict(BUILD_JOBS, publish='skipped',
                      **{WALLET: 'success', RESERVE: 'success', PREPARE: 'success', QUOTE: 'success'})
        fresh = self.recovery_run(
            8, MAIN, dict(admit_hosted='success', publish='skipped', **{LINKED_QUOTE: 'success'}),
            ('hosted-quote-receipt',),
        )
        expected = dict(original_controller=OLD, production_id='71', core_id='72', quote_id='73',
                        core_receipt_id='74', core_controller=OLD, core_run=7, prepared_id='75')
        for expired in (False, True):
            original = self.recovery_run(7, OLD, states, (*ARTIFACTS.values(), 'core-direct-candidate'))
            if expired:
                original[2].append(dict(fresh[2][0], id=76, expired=True,
                                        workflow_run=dict(id=7, head_sha=OLD)))
            with (
                self.subTest(expired=expired),
                authorized_dispatch(),
                patch('quote_recovery.verify_delta'),
            ):
                metadata = self.recovery_metadata(original, fresh)
                self.assertEqual(resolve(Path('.'), SOURCE, MAIN, '7', metadata), expected)
                retained = resolve(Path('.'), SOURCE, MAIN, '7', metadata, quote_run='8', signing=True)
                self.assertEqual(retained, dict(expected, quote_receipt_id='81', quote_run=8, quote_controller=MAIN))
                self.assertNotIn('/actions/artifacts/76', [call.args[0] for call in metadata.api.call_args_list])
                self.assertFalse(any('/testnet-claims/' in call.args[0] for call in metadata.api.call_args_list))

    def test_successful_original_quote_still_requires_its_exact_live_archive(self):
        states = dict(BUILD_JOBS, publish='skipped',
                      **{WALLET: 'success', RESERVE: 'success', PREPARE: 'success', QUOTE: 'success'})
        names = (*ARTIFACTS.values(), 'hosted-quote-receipt', 'core-direct-candidate')
        original = self.recovery_run(7, OLD, states, names)
        original[2][4]['digest'] = 'missing'
        with authorized_dispatch(), patch('quote_recovery.verify_delta'):
            with self.assertRaisesRegex(ValueError, 'exact trusted run and role'):
                resolve(Path('.'), SOURCE, MAIN, '7', self.recovery_metadata(original))

    def test_verified_no_post_recovery_ignores_a_failed_quote_archive(self):
        original = self.recovery_run(7, OLD, dict(BUILD_JOBS, publish='skipped', **{
            QUOTE: 'failure', WALLET: 'failure', PREPARE: 'success', RESERVE: 'success',
        }), (*BUILD_ARTIFACTS, 'hosted-quote-receipt'))
        reservation = 'f' * 40
        metadata = self.recovery_metadata(original, reservation=reservation, refs=[])
        with authorized_dispatch(), patch('quote_recovery.verify_delta'), \
                patch('release_inputs.version_code', return_value=42), patch('hosted_claim.verify'), \
                patch('quote_recovery.git', return_value=OLD.encode()), \
                patch('quote_recovery.subprocess.check_output',
                      return_value=b'Hosted lifecycle failed at networkTargets, claim state no-POST'):
            result = resolve(Path('.'), SOURCE, MAIN, '7', metadata, preclaim_run='7')
        self.assertEqual(result['previous_reservation'], reservation)
        self.assertEqual(result['run_missing_core'], 'true')
        self.assertNotIn('quote_receipt_id', result)
        self.assertNotIn('/actions/artifacts/74', [call.args[0] for call in metadata.api.call_args_list])

    def test_linked_quote_survives_preparation_failure_and_later_wallet_signer_failure(self):
        quote_controller, wallet_controller = 'd' * 40, 'e' * 40
        reservation = 'f' * 40
        original = self.recovery_run(7, OLD, dict(BUILD_JOBS, publish='skipped', **{
            QUOTE: 'failure', WALLET: 'failure', PREPARE: 'success', RESERVE: 'success',
        }), (*BUILD_ARTIFACTS, 'hosted-quote-receipt'))
        failed_rerun = self.rerun(original, dict(unsigned='failure', publish='skipped', **{WALLET: 'skipped'}))
        reserve = next(job for job in original[1] if job['name'] == 'build / ' + RESERVE)
        failed_rerun[1].append(dict(reserve, id=reserve['id'] + 40, run_attempt=2))
        quote = self.recovery_run(8, quote_controller, dict(admit_hosted='success', publish='skipped', **{
            LINKED_QUOTE: 'success', PREPARE: 'failure', WALLET: 'skipped', RESERVE: 'skipped',
        }), ('hosted-quote-receipt',))
        wallet = self.recovery_run(9, wallet_controller, dict(admit_hosted='success', publish='failure', **{
            WALLET: 'success', PREPARE: 'success', RESERVE: 'success',
        }), ('hosted-core-receipt', 'core-direct-candidate'))
        metadata = self.recovery_metadata(original, failed_rerun, quote, wallet, reservation=reservation, refs=[])
        preparation_fix = b'.private/prepare_direct_core.py\0'
        with authorized_dispatch(), patch('quote_recovery.verify_delta'), \
                patch('release_inputs.version_code', return_value=42), \
                patch('hosted_claim.verify') as verify, \
                patch('quote_recovery.subprocess.check_output',
                      return_value=b'Hosted lifecycle failed at networkTargets, claim state no-POST') as no_post:
            with patch('quote_recovery.git', side_effect=[OLD.encode(), quote_controller.encode(), preparation_fix]):
                result = resolve(Path('.'), SOURCE, wallet_controller, '7', metadata, quote_run='8', preclaim_run='7')
            self.assertEqual(result['quote_receipt_id'], '81')
            self.assertEqual(result['previous_reservation'], reservation)
            self.assertEqual(result['run_missing_core'], 'true')
            verify.assert_called_once_with(
                dict(source=SOURCE, controller=OLD, version=42, run=7, rehearsal=False), reservation, metadata)
            original_wallet = next(job for job in original[1] if job['name'] == 'build / ' + WALLET)
            self.assertTrue(no_post.call_args.args[0][-1].endswith(f'/actions/jobs/{original_wallet["id"]}/logs'))
            verify.reset_mock()
            no_post.reset_mock()
            with patch('quote_recovery.git', side_effect=[wallet_controller.encode(), b'.private/publish.py\0',
                                                           quote_controller.encode(), preparation_fix]):
                result = resolve(Path('.'), SOURCE, MAIN, '7', metadata, quote_run='8', core_run='9')
            self.assertEqual((result['quote_receipt_id'], result['core_receipt_id']), ('81', '91'))
            self.assertEqual((result['quote_controller'], result['core_controller']),
                             (quote_controller, wallet_controller))
            self.assertNotIn('run_missing_core', result)
            verify.assert_not_called()
            no_post.assert_not_called()

    def test_passing_wallet_survives_failed_sibling_quote_with_claim_preserved(self):
        wallet_controller = 'd' * 40
        original = self.recovery_run(7, OLD, dict(BUILD_JOBS, publish='skipped', **{
            QUOTE: 'failure', WALLET: 'skipped', PREPARE: 'failure', RESERVE: 'skipped',
        }), BUILD_ARTIFACTS)
        wallet = self.recovery_run(8, wallet_controller, dict(admit_hosted='success', publish='skipped', **{
            QUOTE: 'failure', WALLET: 'success', PREPARE: 'success', RESERVE: 'success',
        }), ('hosted-core-receipt', 'core-direct-candidate'))
        reservation = {'ref': 'refs/heads/testnet-claims/release-42'}
        metadata = self.recovery_metadata(original, wallet, refs=[reservation])
        with authorized_dispatch(), patch('quote_recovery.verify_delta'), \
                patch('funded_reuse.select', return_value=None), patch('release_inputs.version_code', return_value=42), \
                patch('quote_recovery.git', side_effect=[wallet_controller.encode(), b'.private/hosted_quote_probe.py\0']):
            result = resolve(Path('.'), SOURCE, MAIN, '7', metadata, core_run='8')
            self.assertEqual(result['core_receipt_id'], '81')
            self.assertNotIn('quote_receipt_id', result)
            self.assertNotIn('run_missing_core', result)
            with self.assertRaisesRegex(ValueError, 'already has a protected funding reservation'):
                resolve(Path('.'), SOURCE, MAIN, '7', metadata)

    def test_preclaim_proof_requires_no_later_funding_execution_or_publication(self):
        original = self.recovery_run(7, OLD, dict(BUILD_JOBS, publish='skipped',
                                                 **{WALLET: 'failure', RESERVE: 'success'}), BUILD_ARTIFACTS)
        reservation = 'f' * 40
        reserve = next(job for job in original[1] if job['name'] == 'build / ' + RESERVE)
        copied = dict(reserve, id=reserve['id'] + 40, run_attempt=2)
        for states, extras, archives, error in (
            ({'unsigned': 'failure'}, [], [], None),
            ({'unsigned': 'failure', RESERVE: 'skipped'}, [], [], None),
            ({WALLET: 'success'}, [copied], [], 'later attempt executed the prior wallet'),
            ({WALLET: 'failure'}, [], [], 'later attempt executed the prior wallet'),
            ({RESERVE: 'success'}, [], [], 'later attempt executed a new funding reservation'),
            ({RESERVE: 'failure'}, [], [], 'later attempt executed a new funding reservation'),
            ({}, [dict(copied, runner_id=999)], [], 'later attempt executed a new funding reservation'),
            ({}, [dict(copied, id=reserve['id'])], [], 'later attempt executed a new funding reservation'),
            ({'publish': 'success'}, [], [], 'required boundary: build / publish'),
            ({}, [], [{'name': 'release-attestation-2'}], 'no publication attestation'),
            ({}, [], [{'name': 'hosted-core-receipt'}], 'without a wallet receipt'),
        ):
            later, jobs, artifacts = self.rerun(original, states)
            metadata = self.recovery_metadata(original, (later, jobs + extras, artifacts + archives),
                                              reservation=reservation)
            with self.subTest(error=error), patch('quote_recovery.git', return_value=OLD.encode()), \
                    patch('release_inputs.version_code', return_value=42), patch('hosted_claim.verify') as verify, \
                    patch('quote_recovery.subprocess.check_output',
                          return_value=b'Hosted lifecycle failed at networkTargets, claim state no-POST') as no_post:
                if error:
                    with self.assertRaisesRegex(ValueError, error):
                        unused_reservation(Path('.'), SOURCE, MAIN, '7', OLD, '7', metadata)
                    no_post.assert_not_called()
                    verify.assert_not_called()
                else:
                    self.assertEqual(unused_reservation(Path('.'), SOURCE, MAIN, '7', OLD, '7', metadata),
                                     PreclaimReservation(reservation, 'networkTargets'))
                    no_post.assert_called_once()
                    verify.assert_called_once()

    def test_passing_quote_survives_failed_sibling_installed_upgrade(self):
        quote_controller = 'd' * 40
        original = self.recovery_run(7, OLD, dict(BUILD_JOBS, publish='skipped', **{
            QUOTE: 'failure', WALLET: 'failure', PREPARE: 'success', RESERVE: 'skipped',
        }), (*BUILD_ARTIFACTS, 'core-direct-candidate'))
        quote = self.recovery_run(8, quote_controller, dict(admit_hosted='success', publish='skipped', **{
            QUOTE: 'success', WALLET: 'failure', PREPARE: 'skipped', RESERVE: 'skipped',
        }), ('hosted-quote-receipt',))
        metadata = self.recovery_metadata(original, quote, refs=[])
        with authorized_dispatch(), patch('quote_recovery.verify_delta'), \
                patch('funded_reuse.select', return_value={'core': {}}), \
                patch('release_inputs.version_code', return_value=42), \
                patch('quote_recovery.git', side_effect=[quote_controller.encode(), b'.private/publish.py\0']):
            result = resolve(Path('.'), SOURCE, MAIN, '7', metadata, quote_run='8')
            self.assertEqual(result['quote_receipt_id'], '81')
            self.assertEqual(result['reuse_funded'], 'true')
            self.assertEqual(result['prepared_id'], '74')
            self.assertNotIn('core_receipt_id', result)
            self.assertNotIn('run_missing_core', result)

    def test_failed_later_original_attempt_keeps_original_build_and_receipts(self):
        original = self.recovery_run(7, OLD, dict(BUILD_JOBS, publish='failure', **{
            WALLET: 'success', PREPARE: 'success', RESERVE: 'success', QUOTE: 'success',
        }), (*ARTIFACTS.values(), 'hosted-quote-receipt', 'core-direct-candidate'))
        case = self.rerun(original, dict(BUILD_JOBS, unsigned='failure', publish='skipped'))
        metadata = self.recovery_metadata(original, case)
        with authorized_dispatch(), patch('quote_recovery.verify_build_candidate'), \
                patch('quote_recovery.verify_delta'), patch('funded_reuse.select') as funded:
            for controller in (OLD, MAIN):
                result = resolve(Path('.'), SOURCE, controller, '7', metadata)
                self.assertEqual((result['production_id'], result['core_receipt_id'], result['quote_receipt_id']),
                                 ('71', '74', '75'))
                self.assertNotIn('run_missing_core', result)
            funded.assert_not_called()
            self.assertIn('/actions/runs/7/attempts/1/jobs', [call.args[0] for call in metadata.pages.call_args_list])
            published = self.rerun(original, {'publish': 'success'})
            with self.assertRaisesRegex(ValueError, 'build / publish'):
                resolve(Path('.'), SOURCE, MAIN, '7', self.recovery_metadata(original, published))
            attested = (*case[:2], [*case[2], {'name': 'release-attestation-2'}])
            with self.assertRaisesRegex(ValueError, 'retained publication attestation'):
                resolve(Path('.'), SOURCE, MAIN, '7', self.recovery_metadata(original, attested))

    def test_later_original_build_attempt_needs_matching_quote_evidence_before_funding(self):
        original = self.recovery_run(7, OLD, dict(BUILD_JOBS, unsigned='failure', publish='skipped',
                                                  hosted_core='skipped'), ())
        later = self.rerun(original, dict(BUILD_JOBS, publish='skipped', hosted_core='skipped',
                                         **{RESERVE: 'skipped', WALLET: 'skipped'}))
        _, _, artifacts = self.recovery_run(7, OLD, {}, BUILD_ARTIFACTS)
        for artifact in artifacts:
            artifact['created_at'] = '2026-11-22T08:10:00Z'
        metadata = self.recovery_metadata(original, (*later[:2], artifacts), refs=[])
        for job in (*original[1], *later[1]):
            if job['conclusion'] == 'skipped':
                job['steps'] = []
        self.prove_rerun_uploads(later)
        with patch_environment(GITHUB_RUN_ATTEMPT='1'), patch('funded_reuse.select', return_value=None), \
                authorized_dispatch(), patch('quote_recovery.verify_delta'), \
                patch('release_inputs.version_code', return_value=42):
            result = resolve(Path('.'), SOURCE, MAIN, '7', metadata)
        self.assertEqual(result, dict(original_controller=OLD, production_id='71', core_id='72', quote_id='73',
                                      run_missing_core='true', quote_before_claim='true'))
        self.verify_receipts.assert_called_once()

    def test_later_unsigned_build_reuses_only_the_original_qualified_funded_evidence(self):
        evidence = dict(core={'workflow_run_id': 6}, origin={'release': 'v3.19.0-private.33'},
                        fixture={'version_code': 41})
        for case, error in (
            ('successful rerun', None), ('stopped publisher', None), ('signer retry', None),
            ('missing current funded evidence', 'retain the original funded evidence'),
            ('different fixture', 'retain the original funded evidence'),
            ('primary reservation', 'already has a protected funding reservation'),
            ('linked reservation', 'already has a protected funding reservation'),
            ('wallet steps ran', 'already entered wallet acceptance'),
            ('started reservation', 'required boundary: build / hosted_core / reserve'),
            ('publisher not verified', 'does not prove signing and publication stopped'),
            ('wallet receipt', 'already has wallet acceptance evidence'),
            ('missing quotes', None),
            ('override', 'without overrides'), ('admission rerun', 'requires a fresh dispatch'),
        ):
            original = self.recovery_run(7, OLD, dict(BUILD_JOBS, unsigned='failure', publish='skipped',
                                                          hosted_core='skipped'), ())
            later = self.rerun(original, dict(BUILD_JOBS, publish='skipped', **{
                WALLET: 'skipped', RESERVE: 'skipped', PREPARE: 'success', QUOTE: 'success',
            }))
            if case != 'stopped publisher':
                later[0]['conclusion'] = 'success'
            for job in (*original[1], *later[1]):
                if job['conclusion'] == 'skipped':
                    job['steps'] = []
            self.prove_rerun_uploads(later)
            publisher = next(job for job in later[1] if job['name'] == 'build / publish')
            if case in ('stopped publisher', 'publisher not verified'):
                publisher['conclusion'] = 'failure'
            if case == 'stopped publisher':
                publisher['steps'] = [
                    {'name': 'Sign and verify the validated APK', 'conclusion': 'failure'},
                    {'name': 'Publish the signed APK and checksum', 'conclusion': 'skipped'},
                ]
            if case == 'wallet steps ran':
                next(job for job in later[1] if job['name'] == 'build / ' + WALLET)['steps'] = [{'name': 'Fixture'}]
            if case == 'started reservation':
                next(job for job in later[1] if job['name'] == 'build / ' + RESERVE)['conclusion'] = 'failure'
            names = (*BUILD_ARTIFACTS, 'core-direct-candidate')
            if case != 'missing quotes':
                names += ('hosted-quote-receipt',)
            if case == 'wallet receipt':
                names += ('hosted-upgrade-receipt',)
            _, _, artifacts = self.recovery_run(7, OLD, {}, names)
            for artifact in artifacts:
                artifact['created_at'] = '2026-11-22T08:10:00Z'
            base = 'refs/heads/testnet-claims/release-42'
            refs = {
                'primary reservation': [{'ref': base}],
                'linked reservation': [{'ref': base + '-preclaim-recovery'}],
            }.get(case, [])
            selected = {
                'missing current funded evidence': None,
                'different fixture': dict(evidence, fixture={'version_code': 40}),
            }.get(case, evidence)
            metadata = self.recovery_metadata(original, (*later[:2], artifacts), refs=refs)
            signing = case == 'signer retry'
            attempt = '2' if signing or case == 'admission rerun' else '1'
            self.verify_receipts.reset_mock()
            with self.subTest(case=case), patch_environment(GITHUB_RUN_ATTEMPT=attempt), \
                    authorized_dispatch(), patch('quote_recovery.verify_delta') as delta, \
                    patch('funded_reuse.select', side_effect=[evidence, selected]), \
                    patch('release_inputs.version_code', return_value=42):
                if error:
                    with self.assertRaisesRegex(ValueError, error):
                        resolve(Path('.'), SOURCE, MAIN, '7', metadata, '8' if case == 'override' else '',
                                signing=signing)
                    self.verify_receipts.assert_not_called()
                else:
                    result = resolve(Path('.'), SOURCE, MAIN, '7', metadata, signing=signing)
                    expected = dict(original_controller=OLD, production_id='71', core_id='72', quote_id='73',
                                    reuse_funded='true')
                    if case != 'missing quotes':
                        expected.update(quote_receipt_id='75', quote_controller=OLD, quote_run=7)
                    self.assertEqual(result, expected)
                    delta.assert_called_once_with(Path('.'), SOURCE, OLD, MAIN, funded=True, preclaim_stage=None)
                    self.verify_receipts.assert_called_once()

    def test_unspent_targeted_apk_rerun_preserves_one_fresh_wallet_acceptance(self):
        initial_jobs = dict(BUILD_JOBS, hosted_core='skipped', publish='skipped', **{QUOTE: 'success'})
        initial_jobs['testnet_apk / testnet'] = 'failure'
        original = self.recovery_run(7, OLD, initial_jobs, (*BUILD_ARTIFACTS, 'hosted-quote-receipt'))
        for job in original[1]:
            if job['conclusion'] == 'skipped':
                job['steps'] = []
        original[2][1]['created_at'] = '2026-11-22T08:10:00Z'
        self.prove_rerun_uploads(original)
        latest_jobs = {'admit_hosted': 'success', 'testnet_apk / testnet': 'success', 'publish': 'skipped',
                       RESERVE: 'skipped', WALLET: 'skipped'}
        evidence = dict(origin={'release': 'v3.19.0-private.33'}, fixture={'version_code': 41})
        cases = (
            ('unreserved', (), '', '1', None),
            ('successful latest', (), '', '1', None),
            ('no original build failure', (), '', '1', 'did not recover a failed original APK producer'),
            ('prior no-POST', (), '8', '1', None),
            ('prior wallet entry', ((WALLET, 'failure'),), '', '1', 'build / ' + WALLET),
            ('prior reservation', ((RESERVE, 'success'),), '', '1', 'build / ' + RESERVE),
            ('missing latest skip record', (), '', '1', 'build / ' + WALLET),
            ('unproven upload', (), '', '1', 'one successful upload'),
            ('outside upload interval', (), '', '1', 'one successful upload'),
            ('matching funded reuse', (), '', '1', None),
            ('different funded fixture', (), '', '1', 'retain the original funded evidence'),
            ('entered publisher', (('publish', 'failure'),), '', '1', 'signing and publication stopped'),
            ('repeated recovery dispatch', (), '', '2', 'fresh dispatch'),
            ('claim ref exists', (), '', '1', 'protected funding reservation'),
            ('linked ref exists', (), '8', '1', 'protected funding reservation'),
            ('lost passing quotes', (), '', '1', None),
        )
        for case, updates, preclaim_run, attempt, error in cases:
            refs = []
            if case == 'claim ref exists':
                refs.append(dict(ref='refs/heads/testnet-claims/release-42'))
            if case in ('prior no-POST', 'linked ref exists'):
                refs.append(dict(ref='refs/heads/testnet-claims/release-42'))
            if case == 'linked ref exists':
                refs.append(dict(ref='refs/heads/testnet-claims/release-42-preclaim-recovery'))
            states = dict(latest_jobs, **dict(updates))
            if case == 'missing latest skip record':
                del states[WALLET]
            later = self.rerun(original, states)
            if case in ('successful latest', 'no original build failure'):
                later[0]['conclusion'] = 'success'
            self.prove_rerun_uploads(later)
            testnet = next(job for job in later[1] if job['name'].endswith('testnet_apk / testnet'))
            if case == 'unproven upload':
                testnet['steps'] = []
            if case == 'outside upload interval':
                testnet['steps'][0]['completed_at'] = '2026-11-22T08:05:00Z'
            for job in later[1]:
                if job['conclusion'] == 'skipped':
                    job['steps'] = []
            artifacts = original[2] if case != 'lost passing quotes' else original[2][:3]
            first = original
            if case == 'no original build failure':
                first = original[0], [
                    {**job, 'conclusion': 'skipped', 'steps': []}
                    if job['name'].endswith('testnet_apk / testnet') else job for job in original[1]
                ], original[2]
            if case == 'lost passing quotes':
                first = original[0], [job for job in original[1] if not job['name'].endswith(QUOTE)], artifacts
            metadata = self.recovery_metadata(first, (*later[:2], artifacts), refs=refs)
            funded = evidence if case in ('matching funded reuse', 'different funded fixture') else None
            latest_funded = None if case == 'different funded fixture' else funded
            with self.subTest(case=case), patch_environment({'GITHUB_RUN_ATTEMPT': attempt}), \
                    authorized_dispatch(), patch('quote_recovery.verify_delta'), \
                    patch('release_inputs.version_code', return_value=42), \
                    patch('funded_reuse.select', side_effect=[funded, latest_funded]), \
                    patch('quote_recovery.unused_reservation',
                          return_value=PreclaimReservation('d' * 40, 'preclaim-readiness')) as prior:
                if error:
                    with self.assertRaisesRegex(ValueError, error):
                        resolve(Path('.'), SOURCE, MAIN, '7', metadata, preclaim_run=preclaim_run)
                    if case in ('missing latest skip record', 'unproven upload', 'outside upload interval'):
                        with self.assertRaisesRegex(ValueError, error):
                            require_recovery_reservation_archive('7', '71', OLD, metadata, core_id='72', emulator_id='73')
                    continue
                result = resolve(Path('.'), SOURCE, MAIN, '7', metadata, preclaim_run=preclaim_run)
                if funded is not None:
                    self.assertEqual(result['reuse_funded'], 'true')
                    self.assertNotIn('run_missing_core', result)
                else:
                    self.assertEqual(result['run_missing_core'], 'true')
                if case == 'lost passing quotes':
                    self.assertEqual(result['quote_before_claim'], 'true')
                    self.assertNotIn('quote_receipt_id', result)
                else:
                    self.assertEqual(result['quote_receipt_id'], '74')
                    self.assertNotIn('quote_before_claim', result)
                self.assertEqual(result['core_id'], '72')
                require_recovery_reservation_archive('7', result['production_id'], OLD, metadata,
                                                     core_id='72', emulator_id='73')
                for other_core, other_emulator in (('91', '73'), ('72', '92')):
                    with self.assertRaisesRegex(ValueError, 'admitted testnet or emulator APK'):
                        require_recovery_reservation_archive('7', result['production_id'], OLD, metadata,
                                                             core_id=other_core, emulator_id=other_emulator)
                if preclaim_run:
                    self.assertEqual(result['previous_reservation'], 'd' * 40)
                    prior.assert_called_once()
                else:
                    prior.assert_not_called()

    def test_shared_gate_rerun_requires_positive_skip_and_exact_producer_evidence(self):
        cases = (
            ('bridge', None),
            ('preflight', None),
            ('failed latest with all builds', None),
            ('explicitly skipped children', None),
            ('missing initial wallet proof', 'did not prove wallet and reservation were skipped'),
            ('earlier reservation ran', 'build / ' + RESERVE),
            ('missing latest wallet proof', 'build / ' + RESERVE),
            ('failed latest gate', 'with skipped APK producers'),
            ('initial APK job ran', 'with skipped APK producers'),
            ('signer entered', 'requires skipped publication'),
        )
        for case, error in cases:
            gate = 'preflight' if case == 'preflight' else 'quote_bridge / bridge'
            initial = {'admit_hosted': 'success', 'preflight': 'success', 'quote_bridge / bridge': 'success',
                       'unsigned': 'skipped', 'emulator': 'skipped', 'testnet_apk': 'skipped',
                       'hosted_core': 'skipped', 'publish': 'skipped'}
            initial[gate] = 'failure'
            if case in ('explicitly skipped children', 'missing initial wallet proof', 'earlier reservation ran'):
                del initial['hosted_core']
                initial[RESERVE] = 'success' if case == 'earlier reservation ran' else 'skipped'
                if case != 'missing initial wallet proof':
                    initial[WALLET] = 'skipped'
            if case == 'initial APK job ran':
                initial['unsigned'] = 'success'
            first = self.recovery_run(7, OLD, initial, BUILD_ARTIFACTS)
            for row in first[2]:
                row['created_at'] = '2026-11-22T08:10:00Z'
            latest = dict(BUILD_JOBS, preflight='success', hosted_core='skipped', publish='skipped')
            latest['quote_bridge / bridge'] = 'failure' if case == 'failed latest gate' else 'success'
            if case == 'missing latest wallet proof':
                del latest['hosted_core']
            if case == 'signer entered':
                latest['publish'] = 'failure'
            later = self.rerun(first, latest)
            later[0]['conclusion'] = 'failure' if case == 'failed latest with all builds' else 'success'
            self.prove_rerun_uploads(later)
            for row in first[1] + later[1]:
                if row['conclusion'] == 'skipped':
                    row['steps'] = []
            if case == 'signer entered':
                next(row for row in later[1] if row['name'] == 'build / publish')['steps'] = [
                    dict(name='Sign and verify the validated APK', conclusion='failure'),
                    dict(name='Publish the signed APK and checksum', conclusion='skipped'),
                ]
            metadata = self.recovery_metadata(first, later, refs=[])
            with self.subTest(case=case), patch_environment({'GITHUB_RUN_ATTEMPT': '1'}), \
                    authorized_dispatch(), patch('quote_recovery.verify_delta'), \
                    patch('release_inputs.version_code', return_value=42), \
                    patch('funded_reuse.select', return_value=None):
                if error:
                    with self.assertRaisesRegex(ValueError, error):
                        resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                    with self.assertRaisesRegex(ValueError, error):
                        require_recovery_reservation_archive('7', '71', OLD, metadata, core_id='72', emulator_id='73')
                else:
                    outputs = resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                    self.assertEqual({key: outputs[key] for key in ('production_id', 'core_id', 'quote_id')},
                                     dict(production_id='71', core_id='72', quote_id='73'))
                    self.assertEqual(outputs['run_missing_core'], 'true')
                    self.assertEqual(outputs['quote_before_claim'], 'true')
                    require_recovery_reservation_archive('7', '71', OLD, metadata, core_id='72', emulator_id='73')

    def test_cancelled_unsigned_before_upload_can_recover_one_fresh_wallet_acceptance(self):
        for case, diagnostic in (
            ('ready', None),
            ('signing', None),
            ('funded ready', None),
            ('funded latest publisher failed', 'build / publish'),
            ('without quote', None),
            ('publisher absent', None),
            ('wallet group absent', None),
            ('both absent', None),
            ('publisher entered', 'signing and publication stopped'),
            ('publisher steps absent', 'signing and publication stopped'),
            ('unsigned upload unknown', 'signing and publication stopped'),
            ('wrong recovered producer', 'replacement for an original APK build'),
            ('unproven rerun upload', 'one successful upload'),
            ('wallet entered', 'wallet'),
            ('reserved', 'protected funding reservation'),
        ):
            initial = dict(BUILD_JOBS, unsigned='cancelled', hosted_core='skipped', publish='cancelled')
            if case == 'wallet entered':
                initial[WALLET] = 'cancelled'
            if case in ('publisher absent', 'both absent'):
                del initial['publish']
            if case in ('wallet group absent', 'both absent'):
                del initial['hosted_core']
            first = self.recovery_run(7, OLD, initial, (), conclusion='cancelled')
            for job in first[1]:
                if job['conclusion'] == 'skipped':
                    job['steps'] = []
            self.prove_rerun_uploads(first)
            publisher = next((job for job in first[1] if job['name'] == 'build / publish'), None)
            if publisher is not None:
                publisher['steps'] = [{'name': 'Set up job'}] if case == 'publisher entered' else []
            if case == 'publisher steps absent':
                del publisher['steps']
            unsigned = next(job for job in first[1] if job['name'] == 'build / unsigned')
            unsigned['steps'] = [] if case == 'unsigned upload unknown' else [
                dict(name='Run actions/upload-artifact@fixture', conclusion='skipped')
            ]
            quote = {QUOTE: 'success'} if case != 'without quote' else {}
            producer_role = 'emulator' if case == 'wrong recovered producer' else 'unsigned'
            second = self.rerun(first, {'admit_hosted': 'success', producer_role: 'success',
                                       'publish': 'skipped', RESERVE: 'skipped', WALLET: 'skipped', **quote})
            second[0]['conclusion'] = 'success' if quote else 'failure'
            self.prove_rerun_uploads(second)
            for job in second[1]:
                if job['conclusion'] == 'skipped' or (case == 'unproven rerun upload' and
                                                      job['name'] == 'build / unsigned'):
                    job['steps'] = []
            names = (*BUILD_ARTIFACTS, 'hosted-quote-receipt') if quote else BUILD_ARTIFACTS
            _, _, artifacts = self.recovery_run(7, OLD, {}, names)
            for artifact in artifacts:
                if artifact['name'] in (ARTIFACTS['production_id'], 'hosted-quote-receipt'):
                    artifact['created_at'] = '2026-11-22T08:10:00Z'
            if case == 'wrong recovered producer':
                unsigned['conclusion'] = 'success'
                self.prove_rerun_uploads(first)
                publisher['conclusion'] = 'skipped'
                artifacts[0]['created_at'] = '2026-11-22T07:10:00Z'
                artifacts[2]['created_at'] = '2026-11-22T08:10:00Z'
            if case == 'funded latest publisher failed':
                late = next(job for job in second[1] if job['name'] == 'build / publish')
                late.update(conclusion='failure', steps=[
                    dict(name='Sign and verify the validated APK', conclusion='skipped'),
                    dict(name='Publish the signed APK and checksum', conclusion='skipped'),
                ])
            refs = [{'ref': 'refs/heads/testnet-claims/release-42'}] if case == 'reserved' else []
            metadata = self.recovery_metadata(first, (*second[:2], artifacts), refs=refs)
            funded = {'core': {}} if case.startswith('funded ') else None
            with self.subTest(case=case), patch_environment(GITHUB_RUN_ATTEMPT='1'), \
                    authorized_dispatch(), patch('quote_recovery.verify_delta'), \
                    patch('release_inputs.version_code', return_value=42), \
                    patch('funded_reuse.select', return_value=funded):
                if diagnostic:
                    with self.assertRaisesRegex(ValueError, diagnostic):
                        resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                    continue
                result = resolve(Path('.'), SOURCE, MAIN, '7', metadata, signing=case == 'signing')
                self.assertEqual(result['reuse_funded' if funded else 'run_missing_core'], 'true')
                self.assertEqual(result['production_id'], '71')
                if quote:
                    self.assertEqual(result['quote_receipt_id'], '74')
                else:
                    self.assertEqual(result['quote_before_claim'], 'true')
                require_recovery_reservation_archive('7', '71', OLD, metadata, core_id='72', emulator_id='73')

    def test_cancelled_initial_build_uses_only_original_funded_evidence_with_proven_uploads(self):
        funded = {'core': {}}
        cases = (
            ('unchanged funded evidence', {'hosted_core': 'skipped'}, funded, None),
            ('no first wallet group', {}, funded, None),
            ('no original unsigned upload proof', {}, funded, 'replacement for an original APK build'),
            ('new funded evidence after an absent group', {}, {'core': {'run': 9}},
             'retain the original funded evidence'),
            ('missing successful upload', {}, funded, 'one successful upload'),
            ('original wallet entered', {WALLET: 'cancelled'}, funded, 'wallet'),
            ('original wallet failed', {WALLET: 'failure'}, funded, 'wallet'),
        )
        for label, initial_states, current, error in cases:
            original = self.recovery_run(7, OLD, dict(BUILD_JOBS, unsigned='cancelled', **initial_states),
                                        (), conclusion='cancelled')
            for job in original[1]:
                if job['conclusion'] == 'skipped':
                    job['steps'] = []
            if label != 'no original unsigned upload proof':
                unsigned = next(job for job in original[1] if job['name'] == 'build / unsigned')
                unsigned['steps'] = [dict(name='Run actions/upload-artifact@fixture', conclusion='skipped')]
            later = self.rerun(original, dict(BUILD_JOBS, publish='skipped', **{
                QUOTE: 'success', RESERVE: 'skipped', WALLET: 'skipped',
            }))
            later[0]['conclusion'] = 'success'
            self.prove_rerun_uploads(later)
            for job in later[1]:
                if job['conclusion'] == 'skipped':
                    job['steps'] = []
            if label == 'missing successful upload':
                next(job for job in later[1] if job['name'].endswith('unsigned'))['steps'] = []
            _, _, artifacts = self.recovery_run(7, OLD, {}, (*BUILD_ARTIFACTS, 'hosted-quote-receipt'))
            for artifact in artifacts:
                artifact['created_at'] = '2026-11-22T08:10:00Z'
            metadata = self.recovery_metadata(original, (*later[:2], artifacts), refs=[])
            with self.subTest(label=label), patch_environment(GITHUB_RUN_ATTEMPT='1'), \
                    authorized_dispatch(), patch('quote_recovery.verify_delta'), \
                    patch('release_inputs.version_code', return_value=42), \
                    patch('funded_reuse.select', side_effect=[funded, current]) as select:
                if error:
                    with self.assertRaisesRegex(ValueError, error):
                        resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                else:
                    result = resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                    self.assertEqual(result['reuse_funded'], 'true')
                    self.assertNotIn('run_missing_core', result)
                    self.assertEqual(result['quote_receipt_id'], '74')
                    self.assertEqual([call.args[1] for call in select.call_args_list], [OLD, MAIN])

    def test_quote_archive_must_be_uploaded_by_exact_eligible_execution(self):
        quote_controller = 'd' * 40
        build = self.recovery_run(7, OLD, BUILD_JOBS, BUILD_ARTIFACTS)
        first = self.recovery_run(8, quote_controller, dict(admit_hosted='success', publish='failure',
                                  **{QUOTE: 'success'}), ('hosted-quote-receipt',))
        artifact = first[2][0]

        def identity(row):
            return {key: row[key] for key in ('id', 'digest', 'size_in_bytes')}

        receipt = dict(schema=POLICY_VERSION, evidence_class='real-app-production-quotes', passed=True,
                       build_source_sha=SOURCE, candidate_version_code=42, input_fingerprint='fixture-inputs',
                       executed_apk_sha256='b' * 64, quote_requests=3, quote_reviews=3, dismissals=3,
                       tor_enabled=False, funds_transferred=False, personal_wallet_access=False,
                       recipient_network_mismatch_blocked=True, corrected_without_leaving_form=True,
                       independent_comparisons=1, production_artifact=identity(build[2][0]),
                       producer=identity(build[2][2]), workflow_run_id=8, artifact_run_id=7,
                       quote_controller_sha=quote_controller)
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, 'w') as bundle:
            bundle.writestr('hosted-quotes.json', json.dumps(receipt))
        archive = buffer.getvalue()
        artifact.update(size_in_bytes=len(archive), digest='sha256:' + hashlib.sha256(archive).hexdigest())
        second = self.rerun(first, dict(admit_hosted='success', publish='failure'))
        quote_job = next(job for job in first[1] if job['name'].endswith('/ quote-cycles'))
        copied = dict(quote_job, id=quote_job['id'] + 40, run_attempt=2)
        cases = (
            ('original plus copied success', '07:10', copied, None, None),
            ('later upload with copied success', '08:10', copied, None, 'successful hosted-quote-receipt'),
            ('copied success mismatch', '07:10', dict(copied, runner_id=999), None, 'Copied hosted-quote-receipt'),
            ('missing job timestamps', '07:10', copied, {'completed_at': None}, 'Missing GitHub'),
            ('missing upload timestamp', None, copied, None, 'Missing GitHub'),
            ('another successful producer in upload window', '07:10', copied, {}, 'successful hosted-quote-receipt'),
            ('later successful execution', '08:10',
             dict(copied, started_at='2026-11-22T08:01:00Z', completed_at='2026-11-22T08:20:00Z'), None, None),
        )
        with patch('quote_recovery.verify_delta'), patch('quote_recovery.verify_receipt_delta'), \
                patch.object(hosted_release, 'version_code', return_value=42), \
                patch.object(hosted_release, 'input_fingerprint', return_value='fixture-inputs'), \
                patch.object(hosted_release.subprocess, 'check_output', return_value=archive) as download:
            for label, uploaded, later_job, first_changes, error in cases:
                with self.subTest(label=label):
                    asset = dict(artifact, created_at=f'2026-11-22T{uploaded}:00Z' if uploaded else None)
                    jobs = [dict(job, **first_changes) if job is quote_job and first_changes else job
                            for job in first[1]]
                    if first_changes == {}:
                        jobs.append(dict(quote_job, id=quote_job['id'] + 20, name='build / ' + LINKED_QUOTE))
                    metadata = self.recovery_metadata(build, (first[0], jobs, [asset]),
                                                      (second[0], [*second[1], later_job], [asset]))
                    download.reset_mock()
                    if error:
                        with self.assertRaisesRegex(ValueError, error):
                            resolve_quotes(Path('.'), SOURCE, MAIN, OLD, '8', metadata, original_run='7')
                        download.assert_not_called()
                    else:
                        selected = resolve_quotes(Path('.'), SOURCE, MAIN, OLD, '8', metadata, original_run='7')
                        outputs = dict(original_controller=OLD, production_id='71', quote_id='73', **selected)
                        VERIFY_RECOVERED_RECEIPTS(Path('.'), SOURCE, MAIN, '7', outputs, metadata,
                                                 original_prepared=None, original_reserve=None)
                        self.assertEqual(outputs['quote_receipt_id'], '81')
                        self.assertIn('quote_receipt_sha256', outputs)
                        download.assert_called_once()

    @staticmethod
    def prove_rerun_uploads(run):
        roles = ('unsigned', 'emulator', 'testnet_apk / testnet', QUOTE, PREPARE)
        for job in run[1]:
            if job['conclusion'] == 'success' and job['name'].removeprefix('build / ') in roles:
                job['steps'] = [dict(name='Run actions/upload-artifact@fixture', conclusion='success',
                                     started_at=job['started_at'], completed_at=job['completed_at'])]

    @staticmethod
    def rerun(first, states):
        run = dict(first[0], run_attempt=2, run_started_at='2026-11-22T08:00:00Z')
        jobs = [
            dict(job, run_attempt=2, id=job['id'] + 50, started_at='2026-11-22T08:01:00Z',
                 completed_at='2026-11-22T08:20:00Z')
            for job in QuoteRecoveryTests.recovery_run(run['id'], run['head_sha'], states, ())[1]
        ]
        return run, jobs, first[2]

    @staticmethod
    def recovery_run(run_id, controller, states, names, *, conclusion='failure'):
        run = dict(id=run_id, path=WORKFLOW, event='workflow_dispatch', head_branch='main',
                   head_repository={'full_name': REPOSITORY}, actor={'id': OPERATOR_ID},
                   head_sha=controller, status='completed', conclusion=conclusion, run_attempt=1,
                   run_started_at='2026-11-22T07:00:00Z')
        jobs = [
            dict(id=run_id * 100 + index, name='build / ' + name.removeprefix('build / '),
                 conclusion=result, status='completed', run_id=run_id, head_sha=controller, run_attempt=1,
                 started_at='2026-11-22T07:01:00Z', completed_at='2026-11-22T07:20:00Z',
                 runner_id=index, steps=[{'name': 'Fixture execution'}])
            for index, (name, result) in enumerate(states.items(), 1)
        ]
        expiry = (datetime.now(timezone.utc) + timedelta(days=2)).isoformat().replace('+00:00', 'Z')
        artifacts = [dict(id=run_id * 10 + index, name=name, expired=False, size_in_bytes=100, expires_at=expiry,
                          digest='sha256:' + '0' * 64, workflow_run=dict(id=run_id, head_sha=controller),
                          created_at='2026-11-22T07:10:00Z')
                     for index, name in enumerate(names, 1)]
        return run, jobs, artifacts

    @staticmethod
    def recovery_metadata(*runs, refs=None, reservation=None):
        meta = Mock(gh='gh-offline-fixture', repo='repos/fixture')
        here = Path(__file__).parent
        fixture = json.loads((here / 'hosted-fixture.json').read_text())
        record = json.loads((here / 'release-evidence' / (fixture['release'] + '.json')).read_text())
        endpoints = public_baseline_metadata(fixture, record['apk_sha256'])
        pages = {}
        for run, jobs, artifacts in runs:
            path = f'/actions/runs/{run["id"]}'
            endpoints.update({path: run, path + f'/attempts/{run["run_attempt"]}': run})
            endpoints.update({f'/actions/artifacts/{row["id"]}': row for row in artifacts if 'id' in row})
            pages.update({path + f'/attempts/{run["run_attempt"]}/jobs': jobs, path + '/artifacts': artifacts})
        def api(path):
            if refs is not None and path.startswith('/git/matching-refs/heads/testnet-claims/'):
                return refs
            if reservation is not None and path.startswith('/git/ref/heads/testnet-claims/'):
                return {'object': {'sha': reservation}}
            return endpoints[path]

        meta.api.side_effect = api
        meta.pages.side_effect = lambda path, key: pages[path]
        return meta

    def test_signer_reaches_recovery_admission_before_reading_any_key(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / '.private').mkdir()
            (root / '.private/release-policy.json').write_text('{"publication_enabled": true}')
            (root / 'artifact').mkdir()
            (root / 'artifact/proof.json').write_text('{}')
            env = dict(GITHUB_REPOSITORY=REPOSITORY, SOURCE_SHA=SOURCE, CONTROLLER_SHA=MAIN,
                       RECOVER_RUN='7', HOSTED_ACCEPTANCE='true', GITHUB_RUN_ID='8', GITHUB_RUN_ATTEMPT='1')
            with patch_environment(env):
                import publish

                with patch.object(publish, 'ROOT', root), patch.object(publish, 'require_current_controller'), \
                        patch('quote_recovery.resolve', side_effect=ValueError('Recovery admission reached')):
                    with self.assertRaisesRegex(ValueError, 'Recovery admission reached'):
                        publish.main()
                with patch_environment(dict(env, GITHUB_RUN_ATTEMPT='2')), patch.object(publish, 'ROOT', root), \
                        patch.object(publish, 'require_current_controller'), patch.object(publish, 'Metadata') as metadata, \
                        patch('quote_recovery.resolve') as resolve_recovery, patch.object(publish, 'sign_apk') as sign:
                    metadata.return_value.pages.return_value = [{'name': 'release-attestation-1'}]
                    with self.assertRaisesRegex(ValueError, 'Reconcile its original attempt'):
                        publish.main()
                    metadata.return_value.pages.assert_called_once_with('/actions/runs/8/artifacts', 'artifacts')
                    resolve_recovery.assert_not_called()
                    sign.assert_not_called()

    def test_recovery_rejects_quote_receipt_from_a_different_controller(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / '.private').mkdir()
            (root / '.private/hosted-fixture.json').write_text('{}')
            original_apk = {'id': 5}
            shared = dict(build_source_sha=SOURCE, candidate_version_code=42, production_artifact=original_apk)
            (root / 'hosted-core.json').write_text(json.dumps(dict(shared, workflow_run_id=7)))
            (root / 'hosted-quotes.json').write_text(json.dumps(dict(
                shared, workflow_run_id=8, artifact_run_id=7, quote_controller_sha=OLD)))
            with patch_environment({'GITHUB_RUN_ID': '8'}), patch.object(hosted_release, 'ROOT', root), \
                    patch.object(hosted_release, 'version_code', return_value=42), \
                    patch.object(hosted_release, 'artifact', return_value=original_apk):
                with self.assertRaisesRegex(ValueError, 'different execution inputs'):
                    hosted_release.read_receipts(root, proof={'workflow_run_id': '7', 'versionCode': 42},
                                                 source=SOURCE, controller=MAIN, production_id='5', core_id='6',
                                                 quote_id='9', recovery={'run': 7, 'original_controller': OLD})

    def test_original_passing_receipts_require_current_wallet_and_quote_execution_inputs(self):
        states = dict(BUILD_JOBS, publish='failure', **{WALLET: 'success', QUOTE: 'success'})
        original = self.recovery_run(7, OLD, states, (*ARTIFACTS.values(), 'hosted-quote-receipt'))
        for path, error, quote_reusable in (
                (b'.private/publish.py\0', None, True),
                (b'.private/tor_resident_ui_driver.py\0', None, False),
                (b'.private/hosted_core.py\0', 'Wallet execution inputs changed', True),
        ):
            with self.subTest(path=path), authorized_dispatch(), \
                    patch('quote_recovery.verify_delta', return_value=None), \
                    patch('quote_recovery.verify_receipt_delta', wraps=verify_receipt_delta), \
                    patch('quote_recovery.git', side_effect=lambda _root, verb, *_: OLD.encode()
                          if verb == 'merge-base' else path):
                metadata = self.recovery_metadata(original)
                if error:
                    with self.assertRaisesRegex(ValueError, error):
                        resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                else:
                    result = resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                    self.assertIn('core_receipt_id', result)
                    self.assertEqual(result.get('quote_receipt_id'), '75' if quote_reusable else None)

    def test_recovery_rejects_product_and_wallet_harness_changes(self):
        for changed in (b'gradle.properties\0', b'.private/core_testnet_driver.py\0'):
            with patch('quote_recovery.verify_build_candidate'), \
                    patch('acceptance_policy.needs_live_tor_probe', return_value=True), \
                    patch('quote_recovery.git', side_effect=[OLD.encode(), changed]):
                with self.assertRaisesRegex(ValueError, 'outside quote recovery paths'):
                    verify_delta(Path('.'), SOURCE, OLD, MAIN)

    def test_tor_diagnostic_repair_requires_the_specific_verified_no_post_boundary(self):
        paths = b'.private/core_testnet_driver.py\0'
        for changed, stage, allowed in (
                (paths, 'rpcProbe', True),
                (paths, 'torModeResume', True),
                (paths, 'networkTargets', False),
                (paths, None, False),
                (paths + b'gradle.properties\0', 'rpcProbe', False),
                (paths + b'.private/acceptance_policy.py\0', 'torModeResume', False),
        ):
            with self.subTest(changed=changed, stage=stage), patch('quote_recovery.verify_build_candidate'), \
                    patch('acceptance_policy.needs_live_tor_probe', return_value=True), \
                    patch('quote_recovery.git', side_effect=[OLD.encode(), changed]):
                if allowed:
                    self.assertEqual(verify_delta(Path('.'), SOURCE, OLD, MAIN, preclaim_stage=stage), stage)
                else:
                    with self.assertRaisesRegex(ValueError, 'outside quote recovery paths'):
                        verify_delta(Path('.'), SOURCE, OLD, MAIN, preclaim_stage=stage)

    def test_recovered_wallet_diagnostic_checks_both_the_protected_link_and_its_prior_proof(self):
        primary, linked = 'd' * 40, 'e' * 40
        metadata = Mock()
        metadata.api.side_effect = [
            {'object': {'sha': primary}}, {'object': {'sha': linked}}, {'message': '{"run": 7}'},
        ]
        with patch('release_inputs.version_code', return_value=42), patch('hosted_claim.verify') as verify, \
                patch('quote_recovery.unused_reservation',
                      return_value=PreclaimReservation(primary, 'torModeSave')) as proof:
            stage = diagnostic_stage_for_linked_wallet(Path('.'), SOURCE, OLD, MAIN, '7', '8', metadata)
        self.assertEqual(stage, 'torModeSave')
        self.assertEqual(verify.call_args.args[0]['previous'], primary)
        self.assertEqual(verify.call_args.args[0]['run'], 8)
        self.assertEqual(verify.call_args.args[1], linked)
        proof.assert_called_once_with(Path('.'), SOURCE, MAIN, '7', OLD, '7', metadata)

    def test_wallet_runner_edits_preserve_quotes_but_require_a_fresh_wallet_receipt(self):
        changed = b'.private/core_testnet_driver.py\0'
        with patch('quote_recovery.git', side_effect=[OLD.encode(), b'.private/hosted_core.py\0']):
            verify_receipt_delta(Path('.'), OLD, MAIN, 'Quote')
        with patch('quote_recovery.git', side_effect=[OLD.encode(), changed]):
            verify_receipt_delta(Path('.'), OLD, MAIN, 'Quote')
        with patch('quote_recovery.git', side_effect=[OLD.encode(), changed]), \
                self.assertRaisesRegex(ValueError, 'Wallet execution inputs changed'):
            verify_receipt_delta(Path('.'), OLD, MAIN, 'Wallet')

    def test_shared_workflow_reuse_allows_publisher_repairs_and_checks_acceptance_wiring(self):
        root = Path(__file__).resolve().parent.parent
        workflow = (root / '.github/workflows/build-release.yml').read_bytes().replace(b'\r\n', b'\n')
        publisher_only = workflow.replace(b'  publish:\n', b'  publish:\n    # Publisher repair\n', 1)
        quote_change = workflow.replace(b'  hosted_quotes:\n', b'  hosted_quotes:\n    # Quote wiring changed\n', 1)
        wallet_change = workflow.replace(b'  hosted_core:\n', b'  hosted_core:\n    # Wallet wiring changed\n', 1)
        earlier_publisher = workflow.split(b'\n  draft_readiness:\n', 1)[0] + b'\n  resume_draft:\n' + \
            workflow.split(b'\n  resume_draft:\n', 1)[1]
        unexpected = publisher_only + b'\n  "unclassified_job":\n    runs-on: ubuntu-24.04\n'
        self.assertTrue(all(updated != workflow for updated in (publisher_only, quote_change, wallet_change)))
        for stage in ('Wallet', 'Quote'):
            for updated, error in ((publisher_only, None),
                                   (earlier_publisher, None),
                                   (quote_change, 'execution inputs changed' if stage == 'Quote' else None),
                                   (wallet_change, 'execution inputs changed' if stage == 'Wallet' else None),
                                   (unexpected, 'acceptance boundary')):
                with self.subTest(stage=stage, error=error), patch('quote_recovery.git', side_effect=[
                    OLD.encode(), b'.github/workflows/build-release.yml\0', workflow, updated
                ]):
                    if error:
                        with self.assertRaisesRegex(ValueError, error):
                            verify_receipt_delta(root, OLD, MAIN, stage)
                    else:
                        verify_receipt_delta(root, OLD, MAIN, stage)

    def test_fresh_cutoff_wiring_preserves_original_wallet_and_quote_recovery(self):
        root = Path(__file__).resolve().parents[1]
        cadence = (root / '.private/maintenance_cadence.py').read_bytes().replace(b'\r\n', b'\n')
        workflow = (root / '.github/workflows/build-release.yml').read_bytes().replace(b'\r\n', b'\n')
        old_cadence = cadence.replace(b', reuse_admission=False', b'')
        start = old_cadence.index(b'    if not reuse_admission:\n')
        end = old_cadence.index(b"    upstream = changed_marker", start)
        old_cadence = old_cadence[:start] + old_cadence[end:]
        old_cadence = old_cadence.replace(b",\n                 'lightwallet-client', 'zcash-android-sdk-slipstream'",
                                          b", 'lightwallet-client'")
        self.assertNotIn(b'zcash-android-sdk-slipstream', old_cadence)
        start = workflow.index(b'      monthly_cutoff:\n')
        end = workflow.index(b'      reconciliation_run:\n', start)
        cutoff_input = workflow[start:end]
        cutoff_env = b'          SELECTED_MONTHLY_CUTOFF: ${{ inputs.monthly_cutoff }}\n'
        old_workflow = (workflow[:start] + workflow[end:]).replace(cutoff_env, b'')
        misplaced = workflow.replace(cutoff_env, b'').replace(
            b'      - id: admission\n', cutoff_env + b'      - id: admission\n', 1)
        dispatch_cutoff = workflow.replace(cutoff_input, b'').replace(
            b'  workflow_dispatch:\n    inputs:\n', b'  workflow_dispatch:\n    inputs:\n' + cutoff_input, 1)
        changed = b'.private/maintenance_cadence.py\0.private/test_maintenance_cadence.py\0'
        changed += b'.github/workflows/build-release.yml\0'

        for stage, linked in (('Quote', False), ('Wallet', False), ('Wallet', True)):
            with self.subTest(stage=stage, linked=linked), patch('quote_recovery.git', side_effect=[
                    OLD.encode(), changed, old_cadence, cadence, old_workflow, workflow]):
                verify_receipt_delta(root, OLD, MAIN, stage, linked_wallet=linked)
            renamed = workflow.replace(b'SELECTED_MONTHLY_CUTOFF:', b'CHANGED_ACCEPTANCE_INPUT:', 1)
            for different in (renamed, misplaced, dispatch_cutoff):
                with patch('quote_recovery.git', side_effect=[
                        OLD.encode(), changed, old_cadence, cadence, old_workflow, different]), \
                        self.assertRaisesRegex(ValueError, 'shared release workflow'):
                    verify_receipt_delta(root, OLD, MAIN, stage, linked_wallet=linked)

        for funded in (False, True):
            with self.subTest(funded=funded), patch('quote_recovery.verify_build_candidate'), \
                    patch('quote_recovery.git', side_effect=[OLD.encode(), changed, old_cadence, cadence]):
                verify_delta(root, SOURCE, OLD, MAIN, funded=funded)
            different = cadence.replace(b'cutoff is not None', b'cutoff is None', 1)
            with patch('quote_recovery.verify_build_candidate'), \
                    patch('quote_recovery.git', side_effect=[OLD.encode(), changed, old_cadence, different]), \
                    self.assertRaisesRegex(ValueError, 'maintenance admission used by recovery'):
                verify_delta(root, SOURCE, OLD, MAIN, funded=funded)
            old_with_lookup = old_cadence.replace(b'    upstream = changed_marker',
                                                  b'    sdk_ready_commit(upstream_tag, metadata.api)\n'
                                                  b'    upstream = changed_marker', 1)
            new_with_lookup = cadence.replace(b'    upstream = changed_marker',
                                               b'    sdk_ready_commit(upstream_tag, metadata.api)\n'
                                               b'    upstream = changed_marker', 1)
            with patch('quote_recovery.verify_build_candidate'), \
                    patch('quote_recovery.git', side_effect=[OLD.encode(), changed, old_with_lookup, new_with_lookup]), \
                    self.assertRaisesRegex(ValueError, 'maintenance admission used by recovery'):
                verify_delta(root, SOURCE, OLD, MAIN, funded=funded)
            different = cadence.replace(b'    upstream = changed_marker', b'    verify(SDK_ARTIFACTS)\n'
                                        b'    upstream = changed_marker', 1)
            with patch('quote_recovery.verify_build_candidate'), \
                    patch('quote_recovery.git', side_effect=[OLD.encode(), changed, old_cadence, different]), \
                    self.assertRaisesRegex(ValueError, 'maintenance admission used by recovery'):
                verify_delta(root, SOURCE, OLD, MAIN, funded=funded)

    def test_funded_recovery_allows_only_reservation_cli_changes(self):
        root = Path(__file__).resolve().parent.parent
        original = b'def shared():\n    return 1\n\n\ndef main():\n    reserve()\n'
        current = original.replace(b'    reserve()\n', b'    check_archive()\n    reserve()\n')
        changed_shared = current.replace(b'    return 1', b'    return 2')
        delta = b'.private/hosted_claim.py\0.github/workflows/hosted-core.yml\0'
        for script in (current, changed_shared):
            with self.subTest(script=script), patch('quote_recovery.verify_build_candidate'), patch(
                'quote_recovery.git', side_effect=[OLD.encode(), delta, original, script]
            ):
                if script == current:
                    verify_delta(root, SOURCE, OLD, MAIN, funded=True)
                else:
                    with self.assertRaisesRegex(ValueError, 'changed shared funded recovery claim code'):
                        verify_delta(root, SOURCE, OLD, MAIN, funded=True)

    def test_archive_reservation_binding_preserves_original_wallet_receipt(self):
        root = Path(__file__).resolve().parent.parent
        workflow = (root / '.github/workflows/hosted-core.yml').read_bytes().replace(b'\r\n', b'\n')
        entry = b'          ORIGINAL_PRODUCTION_ID: ${{ inputs.production_id }}\n'
        self.assertEqual(workflow.count(entry), 1)
        original = workflow.replace(entry, b'')
        for line in (
            b'          ORIGINAL_TESTNET_ID: ${{ inputs.artifact_id }}\n',
            b'          ORIGINAL_EMULATOR_ID: ${{ inputs.original_quote_id }}\n',
            b"      original_quote_id:\n        type: string\n        default: ''\n",
            b"      original_quote_receipt:\n        type: string\n        default: ''\n",
            b'          ORIGINAL_QUOTE_RECEIPT: ${{ inputs.original_quote_receipt }}\n',
            b'          RECOVERY_TESTNET_ID: ${{ inputs.artifact_id }}\n',
            b'          RECOVERY_EMULATOR_ID: ${{ inputs.original_quote_id }}\n',
            b'          RECOVERY_QUOTE_RECEIPT: ${{ inputs.original_quote_receipt }}\n',
            b'          from quote_recovery import require_wallet_recovery_inputs\n',
            (b"              require_wallet_recovery_inputs(Metadata(), run, controller, core_id=os.environ['RECOVERY_TESTNET_ID'],\n"
             b"                                             emulator_id=os.environ['RECOVERY_EMULATOR_ID'],\n"
             b"                                             quote_receipt=os.environ['RECOVERY_QUOTE_RECEIPT'])\n"),
            b'          UPGRADE_RECOVERY_RUN: ${{ inputs.original_run }}\n',
            b'          UPGRADE_EMULATOR_ID: ${{ inputs.original_quote_id }}\n',
            b'          UPGRADE_QUOTE_RECEIPT: ${{ inputs.original_quote_receipt }}\n',
            (b'          from quote_recovery import require_wallet_recovery_inputs as check_upgrade_inputs\n'
             b'          from release_metadata import Metadata\n'),
            (b"          if os.environ['UPGRADE_RECOVERY_RUN']:\n"
             b"              check_upgrade_inputs(Metadata(), os.environ['ORIGINAL_RUN'], os.environ['ORIGINAL_CONTROLLER'],\n"
             b"                                   core_id=os.environ['ORIGINAL_CORE_ID'], emulator_id=os.environ['UPGRADE_EMULATOR_ID'],\n"
             b"                                   quote_receipt=os.environ['UPGRADE_QUOTE_RECEIPT'],\n"
             b"                                   production_id=os.environ['PRODUCTION_ID'])\n"),
        ):
            self.assertEqual(original.count(line), 1)
            original = original.replace(line, b'')
        original = original.replace((b'          from hosted_release import artifact_record, stage\n'
                       b'          from quote_recovery import require_wallet_archive_lifetime\n'), b'          from hosted_release import artifact, stage\n')
        original = original.replace((b"          archive = artifact_record(Metadata(), os.environ['PRODUCTION_ID'], 'validated-unsigned-apk',\n"
                       b'                                    run, controller)\n'
                       b"          if os.environ['ORIGINAL_CONTROLLER']:\n"
                       b'              require_wallet_archive_lifetime(archive)\n'
                       b"          product = {key: archive[key] for key in ('id', 'digest', 'size_in_bytes')}\n"), (b"          product = artifact(Metadata(), os.environ['PRODUCTION_ID'], 'validated-unsigned-apk',\n"
                       b'                             run, controller)\n'))
        for linked in (False, True):
            with patch('quote_recovery.git', side_effect=[
                OLD.encode(), b'.github/workflows/hosted-core.yml\0', original, workflow,
            ]):
                verify_receipt_delta(root, OLD, MAIN, 'Wallet', linked_wallet=linked)
            for changed in (
                workflow.replace(entry, entry.replace(b'inputs.production_id', b'inputs.artifact_id')),
                workflow.replace(b"quote_receipt=os.environ['UPGRADE_QUOTE_RECEIPT']",
                                 b"quote_receipt=os.environ['PRODUCTION_ID']"),
                workflow.replace(b"production_id=os.environ['PRODUCTION_ID'])",
                                 b"production_id=os.environ['CORE_ID'])"),
            ):
                with patch('quote_recovery.git', side_effect=[
                    OLD.encode(), b'.github/workflows/hosted-core.yml\0', original, changed,
                ]), self.assertRaisesRegex(ValueError, 'Wallet execution inputs changed'):
                    verify_receipt_delta(root, OLD, MAIN, 'Wallet', linked_wallet=linked)

    def test_lifted_wallet_preparation_preserves_the_exact_existing_receipt(self):
        root = Path(__file__).resolve().parent.parent
        workflow = (root / '.github/workflows/hosted-core.yml').read_bytes().replace(b'\r\n', b'\n')
        step = b'      - name: Prepare reviewed wallet acceptance inputs\n        run: |\n'
        prep = workflow.index(step)
        driver = workflow.index(b'      - name: Run isolated testnet acceptance\n', prep)
        body = workflow.index(b'          ZEC_HOSTED_CORE_DIR=', driver)
        original = workflow[:prep] + workflow[driver:body] + workflow[prep + len(step):driver] + workflow[body:]
        delta = b'.github/workflows/hosted-core.yml\0'
        with patch('quote_recovery.git', side_effect=[OLD.encode(), delta, original, workflow]):
            verify_receipt_delta(root, OLD, MAIN, 'Wallet')
        changed = workflow.replace(b'timeout 180 "$ANDROID_HOME/cmdline-tools/', b'timeout 179 "$ANDROID_HOME/cmdline-tools/')
        self.assertNotEqual(workflow, changed)
        with patch('quote_recovery.git', side_effect=[OLD.encode(), delta, original, changed]), \
                self.assertRaisesRegex(ValueError, 'Wallet execution inputs changed'):
            verify_receipt_delta(root, OLD, MAIN, 'Wallet')

    def test_receipt_controller_output_and_wallet_lifetime_input_preserve_acceptance_identity(self):
        root = Path(__file__).resolve().parent.parent
        workflow = (root / '.github/workflows/build-release.yml').read_bytes().replace(b'\r\n', b'\n')
        output = b'      quote_receipt_controller: ${{ steps.admission.outputs.quote_controller }}\n'
        start = workflow.index(b'      original_quote_receipt: >-\n')
        end = workflow.index(b'      previous_reservation:', start)
        original = (workflow[:start] + workflow[end:]).replace(output, b'')
        changed = workflow.replace(output, output.replace(b'outputs.quote_controller', b'outputs.original_controller'))
        for stage in ('Wallet', 'Quote'):
            for current in (workflow, changed):
                with self.subTest(stage=stage, compatible=current == workflow), patch(
                    'quote_recovery.git', side_effect=[
                        OLD.encode(), b'.github/workflows/build-release.yml\0', original, current,
                    ],
                ):
                    if current == workflow:
                        verify_receipt_delta(root, OLD, MAIN, stage, linked_wallet=True)
                    else:
                        with self.assertRaisesRegex(ValueError, stage + ' execution inputs changed'):
                            verify_receipt_delta(root, OLD, MAIN, stage, linked_wallet=True)

        fresh = b"needs.recovery_quotes.outputs.receipt_id, github.run_id, github.sha)"
        self.assertEqual(workflow.count(fresh), 1)
        wrong_run = workflow.replace(fresh, fresh.replace(b'github.run_id', b'inputs.recover_run'))
        with patch('quote_recovery.git', side_effect=[
            OLD.encode(), b'.github/workflows/build-release.yml\0', original, wrong_run,
        ]), self.assertRaisesRegex(ValueError, 'Wallet execution inputs changed'):
            verify_receipt_delta(root, OLD, MAIN, 'Wallet', linked_wallet=True)

    def test_added_reservation_only_caller_input_preserves_a_passing_wallet_receipt(self):
        root = Path(__file__).resolve().parent.parent
        current = (root / '.github/workflows/build-release.yml').read_bytes().replace(b'\r\n', b'\n')
        extra = b'      original_quote_id: ${{ needs.admit_hosted.outputs.quote_id }}\n'
        self.assertEqual(current.count(extra), 1)
        original = current.replace(extra, b'')
        for replacement, error in ((current, None),
                                   (current.replace(extra, extra.replace(b'.quote_id', b'.core_id')),
                                    'Wallet execution inputs changed')):
            with patch('quote_recovery.git', side_effect=[
                OLD.encode(), b'.github/workflows/build-release.yml\0', original, replacement,
            ]):
                if error:
                    with self.assertRaisesRegex(ValueError, error):
                        verify_receipt_delta(root, OLD, MAIN, 'Wallet', linked_wallet=True)
                else:
                    verify_receipt_delta(root, OLD, MAIN, 'Wallet', linked_wallet=True)

    def test_original_unsigned_retention_alone_preserves_exact_acceptance_inputs(self):
        root = Path(__file__).resolve().parent.parent
        workflow = (root / '.github/workflows/build-release.yml').read_bytes().replace(b'\r\n', b'\n')
        current = (b'name: validated-unsigned-apk\n          path: artifact/\n'
                   b'          if-no-files-found: error\n          retention-days: 7')
        self.assertEqual(workflow.count(current), 1)
        original = workflow.replace(current, current[:-1] + b'3')
        changed_path = workflow.replace(current, current.replace(b'path: artifact/', b'path: alternate/'))
        other_archive = workflow.replace(b'          retention-days: 3', b'          retention-days: 7', 1)
        for stage, linked in (('Quote', False), ('Wallet', False), ('Wallet', True)):
            for updated, compatible in ((workflow, True), (changed_path, False), (other_archive, False)):
                with self.subTest(stage=stage, linked=linked, compatible=compatible), patch(
                    'quote_recovery.git', side_effect=[
                        OLD.encode(), b'.github/workflows/build-release.yml\0', original, updated,
                    ]
                ):
                    if compatible:
                        verify_receipt_delta(root, OLD, MAIN, stage, linked_wallet=linked)
                    else:
                        with self.assertRaisesRegex(ValueError, 'execution inputs changed'):
                            verify_receipt_delta(root, OLD, MAIN, stage, linked_wallet=linked)

    def test_shared_acceptance_helpers_require_current_receipts(self):
        for stage, filenames in (
            ('Wallet', (b'hosted_release.py', b'release_metadata.py')),
            ('Quote', (b'hosted_release.py', b'release_metadata.py')),
        ):
            for filename in filenames:
                with self.subTest(stage=stage, filename=filename), patch(
                    'quote_recovery.git', side_effect=[OLD.encode(), b'.private/' + filename + b'\0']
                ), self.assertRaisesRegex(ValueError, stage + ' execution inputs changed'):
                    verify_receipt_delta(Path('.'), OLD, MAIN, stage)

    def test_reservation_cli_changes_keep_original_receipts_with_unchanged_shared_claim_code(self):
        marker = b'def main():\n    '
        original = b'def retain():\n    return 1\n\n\n' + marker + b'reserve()\n'
        separate = original.replace(b'    reserve()\n', b'    check_expiry()\n    reserve()\n')
        changed = separate.replace(b'    return 1', b'    return 2')
        unsafe_signature = separate.replace(b'def main():', b'def main(arg=change_route()):')
        for stage in ('Quote', 'Wallet'):
            for script, error in ((separate, None),
                                  (changed, 'execution inputs changed'),
                                  (unsafe_signature, 'command signature')):
                with self.subTest(stage=stage, error=error), patch('quote_recovery.git', side_effect=[
                    OLD.encode(), b'.private/hosted_claim.py\0', original, script,
                ]):
                    if error:
                        with self.assertRaisesRegex(ValueError, error):
                            verify_receipt_delta(Path('.'), OLD, MAIN, stage)
                    else:
                        verify_receipt_delta(Path('.'), OLD, MAIN, stage)

    def test_linked_wallet_reuse_preserves_its_quote_before_claim_dependency(self):
        root = Path(__file__).resolve().parent.parent
        workflow = (root / '.github/workflows/build-release.yml').read_bytes().replace(b'\r\n', b'\n')
        changed = workflow.replace(b'\n  recovery_quotes:\n', b'\n  recovery_quotes:\n    # Readiness repair\n', 1)
        self.assertTrue(changed != workflow)
        for linked in (False, True):
            with self.subTest(linked=linked), patch('quote_recovery.git', side_effect=[
                OLD.encode(), b'.github/workflows/build-release.yml\0', workflow, changed
            ]):
                if linked:
                    with self.assertRaisesRegex(ValueError, 'Wallet execution inputs changed'):
                        verify_receipt_delta(root, OLD, MAIN, 'Wallet', linked_wallet=True)
                else:
                    verify_receipt_delta(root, OLD, MAIN, 'Wallet')

    def test_changed_quote_runner_admits_original_apks_with_fresh_unfunded_quotes(self):
        states = dict(BUILD_JOBS, publish='failure', **{QUOTE: 'success', WALLET: 'success'})
        names = (*BUILD_ARTIFACTS, 'hosted-core-receipt', 'hosted-quote-receipt')
        original = self.recovery_run(7, OLD, states, names)
        path = b'.private/hosted_quote_probe.py\0'
        for signing in (False, True):
            with self.subTest(signing=signing), authorized_dispatch(), \
                    patch('quote_recovery.verify_build_candidate'), \
                    patch('quote_recovery.verify_receipt_delta', wraps=verify_receipt_delta), \
                    patch('quote_recovery.git', side_effect=lambda _root, verb, *_: OLD.encode()
                          if verb == 'merge-base' else path):
                result = resolve(Path('.'), SOURCE, MAIN, '7', self.recovery_metadata(original), signing=signing)
                self.assertEqual(result['production_id'], '71')
                self.assertEqual(result['quote_id'], '73')
                self.assertEqual(result['core_receipt_id'], '74')
                self.assertNotIn('quote_receipt_id', result)
                self.assertNotIn('run_missing_core', result)
                self.assertNotIn('same_controller_retry', result)

    def test_original_passing_quote_survives_wallet_repair_in_admission_and_signing(self):
        cases = (
            ('failure', 'skipped', False,
             b'.private/core-wallet/src/co/electriccoin/zcash/app/CoreWalletAcceptance.kt\0', 'run_missing_core'),
            ('success', 'failure', True, b'.private/core_testnet_driver.py\0', 'reuse_funded'),
        )
        for prepared, wallet, funded, path, expected in cases:
            states = dict(BUILD_JOBS, publish='skipped', **{
                QUOTE: 'success', WALLET: wallet, RESERVE: 'skipped', PREPARE: prepared,
            })
            names = [*BUILD_ARTIFACTS, 'hosted-quote-receipt']
            if prepared == 'success':
                names.append('core-direct-candidate')
            original = self.recovery_run(7, OLD, states, names)
            for signing in (False, True):
                with self.subTest(preparation=prepared, signing=signing), \
                        authorized_dispatch(), patch('quote_recovery.verify_build_candidate'), \
                        patch('quote_recovery.verify_receipt_delta', wraps=verify_receipt_delta), \
                        patch('release_inputs.version_code', return_value=42), \
                        patch('funded_reuse.select', return_value={'core': {}} if funded else None), \
                        patch('acceptance_policy.needs_live_tor_probe', return_value=False), \
                        patch('quote_recovery.git', side_effect=lambda _root, verb, *_: OLD.encode()
                              if verb == 'merge-base' else path):
                    metadata = self.recovery_metadata(original, refs=[])
                    result = resolve(Path('.'), SOURCE, MAIN, '7', metadata, signing=signing)
                    self.assertEqual(result['quote_receipt_id'], '74')
                    self.assertEqual(result[expected], 'true')
                    self.assertNotIn('previous_reservation', result)

    def test_direct_recovery_accepts_controller_only_instrumentation_preparation(self):
        with patch('quote_recovery.verify_build_candidate'), \
                patch('acceptance_policy.needs_live_tor_probe', return_value=False), \
                patch('quote_recovery.git', side_effect=[OLD.encode(), b'.private/prepare_direct_core.py\0']):
            verify_delta(Path('.'), SOURCE, OLD, MAIN)


    def test_recovery_uses_the_last_verified_stage(self):
        producers = dict(BUILD_JOBS, **{QUOTE: 'success'})
        cases = (
            ('signer', 'success', 'success', 'success', 'failure', 'hosted-core-receipt', '', False, {}),
            ('no POST', 'failure', 'success', 'success', 'skipped', None, '7', False,
             {'run_missing_core': 'true', 'previous_reservation': 'e' * 40}),
            ('prepare', 'skipped', 'skipped', 'failure', 'skipped', None, '', False,
             {'run_missing_core': 'true'}),
            ('unfunded retry', 'failure', 'skipped', 'success', 'skipped', None, '', True,
             {'reuse_funded': 'true', 'prepared_id': '75'}),
            ('unfunded receipt', 'success', 'skipped', 'success', 'failure', 'hosted-upgrade-receipt', '', True,
             {'reuse_funded': 'true', 'prepared_id': '75', 'core_receipt_id': '76'}),
        )
        for name, wallet, reserve, prepare, publish, receipt, preclaim, funded, expected in cases:
            with self.subTest(stage=name):
                states = dict(producers, publish=publish, **{WALLET: wallet, RESERVE: reserve, PREPARE: prepare})
                names = [*BUILD_ARTIFACTS, 'hosted-quote-receipt', 'core-direct-candidate', receipt]
                original = self.recovery_run(7, OLD, states, filter(None, names))
                metadata = self.recovery_metadata(original, refs=[])
                with authorized_dispatch(), patch('quote_recovery.verify_delta'), \
                        patch('quote_recovery.unused_reservation',
                              return_value=PreclaimReservation('e' * 40, 'networkTargets')), \
                        patch('release_inputs.version_code', return_value=42), \
                        patch('funded_reuse.select', return_value={'core': {}} if funded else None):
                    result = resolve(Path('.'), SOURCE, MAIN, '7', metadata, preclaim_run=preclaim)
                self.assertEqual(result['quote_receipt_id'], '74')
                self.assertEqual(result['quote_run'], 7)
                for key, value in expected.items():
                    self.assertEqual(result[key], value)
                if receipt is None:
                    self.assertNotIn('core_receipt_id', result)

    def test_changed_launcher_refreshes_only_the_unfunded_upgrade(self):
        primary = 'refs/heads/testnet-claims/release-42'
        for receipt, reserve, refs, current_fixture, error in (
            ('hosted-upgrade-receipt', 'skipped', [], 'fixture', None),
            ('hosted-upgrade-receipt', 'skipped', [], 'changed', 'retain the original funded evidence'),
            ('hosted-upgrade-receipt', 'skipped', [{'ref': primary}], 'fixture', 'protected funding reservation'),
            ('hosted-core-receipt', 'success', [], 'fixture', 'Wallet execution inputs changed'),
        ):
            with self.subTest(receipt=receipt, refs=refs, fixture=current_fixture):
                states = dict(BUILD_JOBS, publish='skipped', **{
                    WALLET: 'success', RESERVE: reserve, PREPARE: 'success', QUOTE: 'success',
                })
                original = self.recovery_run(7, OLD, states, [
                    *BUILD_ARTIFACTS, 'hosted-quote-receipt', 'core-direct-candidate', receipt,
                ])
                metadata = self.recovery_metadata(original, refs=refs)
                with authorized_dispatch(), patch('quote_recovery.verify_build_candidate'), \
                        patch('quote_recovery.verify_receipt_delta', wraps=verify_receipt_delta), \
                        patch('release_inputs.version_code', return_value=42), \
                        patch('acceptance_policy.needs_live_tor_probe', return_value=False), \
                        patch_environment(GITHUB_RUN_ATTEMPT='1'), \
                        patch('funded_reuse.select', side_effect=[
                            {'fixture': 'fixture'}, {'fixture': current_fixture},
                        ]), \
                        patch('quote_recovery.git', side_effect=lambda _root, verb, *_:
                              OLD.encode() if verb == 'merge-base' else b'.private/hosted_emulator_smoke.sh\0'):
                    if error:
                        with self.assertRaisesRegex(ValueError, error):
                            resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                    else:
                        result = resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                        self.assertEqual(result['reuse_funded'], 'true')
                        self.assertEqual(result['prepared_id'], '75')
                        self.assertEqual({key: result[key] for key in ('production_id', 'core_id', 'quote_id')},
                                         {'production_id': '71', 'core_id': '72', 'quote_id': '73'})
                        for key in ('core_receipt_id', 'quote_receipt_id', 'run_missing_core', 'previous_reservation'):
                            self.assertNotIn(key, result)

    def test_preparation_repair_refreshes_the_unfunded_harness_and_rejects_a_stale_linked_one(self):
        states = dict(BUILD_JOBS, publish='skipped', **{
            WALLET: 'success', RESERVE: 'skipped', PREPARE: 'success', QUOTE: 'success',
        })
        original = self.recovery_run(7, OLD, states, [
            *BUILD_ARTIFACTS, 'hosted-quote-receipt', 'core-direct-candidate', 'hosted-upgrade-receipt',
        ])
        jobs = dict(admit_hosted='success', publish='failure', **{
            WALLET: 'success', RESERVE: 'skipped', PREPARE: 'skipped', QUOTE: 'success',
        })
        stale = self.recovery_run(8, MAIN, jobs, ['hosted-upgrade-receipt', 'hosted-quote-receipt'])
        delta = b'.private/prepare_direct_core.py\0'
        with authorized_dispatch(), patch('quote_recovery.verify_build_candidate'), \
                patch('quote_recovery.verify_receipt_delta', wraps=verify_receipt_delta), \
                patch('quote_recovery.direct_preparation_matches', wraps=direct_preparation_matches), \
                patch('release_inputs.version_code', return_value=42), \
                patch('acceptance_policy.needs_live_tor_probe', return_value=False), \
                patch_environment(GITHUB_RUN_ATTEMPT='1'), \
                patch('funded_reuse.select', return_value={'fixture': 'pair'}), \
                patch('quote_recovery.git', side_effect=lambda _root, verb, *_:
                      OLD.encode() if verb == 'merge-base' else delta):
            metadata = self.recovery_metadata(original, refs=[])
            result = resolve(Path('.'), SOURCE, MAIN, '7', metadata)
            self.assertEqual(result['reuse_funded'], 'true')
            self.assertEqual({key: result[key] for key in ('production_id', 'core_id', 'quote_id')},
                             {'production_id': '71', 'core_id': '72', 'quote_id': '73'})
            for key in ('prepared_id', 'core_receipt_id', 'run_missing_core', 'previous_reservation'):
                self.assertNotIn(key, result)

            metadata = self.recovery_metadata(original, stale, refs=[])
            with self.assertRaisesRegex(ValueError, 'direct preparation from different inputs'):
                resolve(Path('.'), SOURCE, MAIN, '7', metadata, core_run='8', signing=True)

    def test_direct_preparation_delta_compares_only_the_preparation_job(self):
        workflow = (Path(__file__).parents[1] / '.github/workflows/hosted-core.yml').read_bytes()
        workflow = workflow.replace(b'\r\n', b'\n')
        workflow = workflow.replace(b'    timeout-minutes: 38', b'  # Direct job timeout\n    timeout-minutes: 38', 1)
        launcher_only = workflow.replace(b'timeout-minutes: 44', b'timeout-minutes: 45', 1)
        preparation = workflow.replace(b'timeout-minutes: 38', b'timeout-minutes: 39', 1)
        shared_defaults = workflow.replace(b'permissions: {}', b'permissions: read-all', 1)
        for changed, match in ((launcher_only, True), (preparation, False), (shared_defaults, False)):
            self.assertNotEqual(workflow, changed)
            with self.subTest(match=match), patch('quote_recovery.git', side_effect=[
                    b'.github/workflows/hosted-core.yml\0', workflow, changed]):
                self.assertEqual(direct_preparation_matches(Path('.'), OLD, MAIN), match)

    def test_preparation_reads_shared_workflow_scope_in_either_position(self):
        workflow = (Path(__file__).parents[1] / '.github/workflows/hosted-core.yml').read_bytes()
        workflow = workflow.replace(b'\r\n', b'\n')
        post_jobs = workflow + b'\nenv:\n  PREPARATION_SETTING: new\n'
        sibling = b'\n  "provision-tor" :\n'
        quoted = workflow.replace(b'\n  provision-tor:\n', sibling, 1)
        launcher = quoted.replace(sibling + b'    if: ', sibling + b'    if: always() && ', 1)
        self.assertNotEqual(quoted, launcher)
        for original, current, matches in ((workflow, post_jobs, False), (quoted, launcher, True)):
            with self.subTest(matches=matches), patch('quote_recovery.git', side_effect=[
                    b'.github/workflows/hosted-core.yml\0', original, current]):
                self.assertEqual(direct_preparation_matches(Path('.'), OLD, MAIN), matches)

    def test_direct_preparation_fingerprint_covers_fixture_verification_helper(self):
        with patch('quote_recovery.git', return_value=b'.private/preserve_upgrade_fixture.py\0'):
            self.assertFalse(direct_preparation_matches(Path('.'), OLD, MAIN))

    def test_direct_preparation_does_not_assume_sibling_jobs_are_independent(self):
        head = b'name: Hosted core\njobs:\n'
        producer = (
            b'  baseline:\n    runs-on: ubuntu-24.04\n'
            b'    env: &baseline_env\n      FIXTURE_MODE: stable\n'
            b'    steps:\n      - run: test "$FIXTURE_MODE" = stable\n'
        )
        prepare = b'  prepare-direct:\n    runs-on: ubuntu-24.04\n'
        for reference in (b'    env: *baseline_env\n', b'    needs: baseline\n'):
            original = head + producer + prepare + reference + b'    steps:\n      - run: echo Preparing\n'
            changed = original.replace(b'FIXTURE_MODE: stable', b'FIXTURE_MODE: revised')
            with self.subTest(reference=reference), patch('quote_recovery.git', side_effect=[
                    b'.github/workflows/hosted-core.yml\0', original, changed]):
                self.assertFalse(direct_preparation_matches(Path('.'), OLD, MAIN))

    def test_signer_can_keep_replacement_upgrade_after_launcher_repair(self):
        original_jobs = dict(BUILD_JOBS, publish='skipped', **{
            WALLET: 'success', RESERVE: 'skipped', PREPARE: 'success', QUOTE: 'success',
        })
        original = self.recovery_run(7, OLD, original_jobs, [
            *BUILD_ARTIFACTS, 'hosted-quote-receipt', 'core-direct-candidate', 'hosted-upgrade-receipt',
        ])
        for reserve, receipt in (('skipped', 'hosted-upgrade-receipt'), ('success', 'hosted-core-receipt')):
            with self.subTest(reserve=reserve):
                jobs = dict(admit_hosted='success', publish='failure', **{
                    WALLET: 'success', RESERVE: reserve, PREPARE: 'success', QUOTE: 'success',
                })
                replacement = self.recovery_run(8, MAIN, jobs, [
                    receipt, 'core-direct-candidate', 'hosted-quote-receipt',
                ])
                metadata = self.recovery_metadata(original, replacement, refs=[])
                with authorized_dispatch(), patch('quote_recovery.verify_build_candidate'), \
                        patch('quote_recovery.verify_receipt_delta', wraps=verify_receipt_delta), \
                        patch('release_inputs.version_code', return_value=42), \
                        patch('acceptance_policy.needs_live_tor_probe', return_value=False), \
                        patch('funded_reuse.select', return_value={'fixture': 'pair'}), \
                        patch('quote_recovery.git', side_effect=lambda _root, verb, *_:
                              OLD.encode() if verb == 'merge-base' else b'.private/hosted_emulator_smoke.sh\0'):
                    if reserve == 'success':
                        with self.assertRaisesRegex(ValueError, 'zero-claim wallet run'):
                            resolve(Path('.'), SOURCE, MAIN, '7', metadata, core_run='8', signing=True)
                    else:
                        result = resolve(Path('.'), SOURCE, MAIN, '7', metadata, '8', core_run='8', signing=True)
                        self.assertEqual(result['reuse_funded'], 'true')
                        self.assertEqual(result['core_receipt_id'], '81')
                        self.assertEqual(result['prepared_id'], '82')
                        self.assertEqual(result['prepared_run'], 8)
                        self.assertEqual(result['prepared_controller'], MAIN)
                        self.assertEqual(result['quote_receipt_id'], '83')
                        self.assertEqual(result['production_id'], '71')


    def test_typed_status_proof_needs_the_same_faucet_helper_and_unused_linked_slot(self):
        states = dict(BUILD_JOBS, publish='skipped', **{
            WALLET: 'failure', RESERVE: 'success', PREPARE: 'success', QUOTE: 'success',
        })
        producer = self.recovery_run(7, OLD, states, [*BUILD_ARTIFACTS, 'hosted-quote-receipt'])
        reservation = 'f' * 40
        primary = 'refs/heads/testnet-claims/release-42'
        cases = (
            (b'CORE_STAGE receiptProbe passed\n', b'faucet_readiness_body'),
            (b'CORE_STAGE recipient passed\nCORE_STAGE sender passed\n', b'faucet_status_body'),
            (b'CORE_STAGE recipient passed\nCORE_STAGE sender passed\n', b'faucet_wallet_unhealthy'),
        )
        for progress, stage in cases:
            proof = progress + b'Hosted lifecycle failed at ' + stage + b', claim state no-POST'
            for path, linked, error in (
                (b'.private/publish.py\0', False, None),
                (b'.private/core_faucet.py\0', False, 'Controller changed outside quote recovery paths'),
                (b'.private/publish.py\0', True, 'already has a protected funding reservation'),
            ):
                refs = [dict(ref=primary)]
                if linked:
                    refs.append(dict(ref=primary + '-preclaim-recovery'))
                metadata = self.recovery_metadata(producer, refs=refs, reservation=reservation)
                with self.subTest(stage=stage, path=path, linked=linked), \
                        authorized_dispatch(), patch('quote_recovery.verify_build_candidate'), \
                        patch('quote_recovery.git', side_effect=lambda _root, verb, *_:
                              OLD.encode() if verb == 'merge-base' else path), \
                        patch('quote_recovery.quote_inputs_match', return_value=True), \
                        patch('release_inputs.version_code', return_value=42), patch('hosted_claim.verify') as verify, \
                        patch('quote_recovery.subprocess.check_output', return_value=proof):
                    if error:
                        with self.assertRaisesRegex(ValueError, error):
                            resolve(Path('.'), SOURCE, MAIN, '7', metadata, preclaim_run='7')
                    else:
                        outputs = resolve(Path('.'), SOURCE, MAIN, '7', metadata, preclaim_run='7')
                        self.assertEqual(outputs['previous_reservation'], reservation)
                        self.assertEqual(outputs['run_missing_core'], 'true')
                        self.assertEqual(outputs['quote_receipt_id'], '74')
                    verify.assert_called_once_with(
                        dict(source=SOURCE, controller=OLD, version=42, run=7, rehearsal=False), reservation, metadata)

    def test_linked_preclaim_requires_a_fresh_reservation_before_preparation(self):
        states = dict(BUILD_JOBS, publish='skipped', **{
            WALLET: 'failure', RESERVE: 'success', PREPARE: 'success', QUOTE: 'success',
        })
        producer = self.recovery_run(7, OLD, states, [*BUILD_ARTIFACTS, 'hosted-quote-receipt'])
        primary = 'refs/heads/testnet-claims/release-42'
        linked = primary + '-preclaim-recovery'
        for refs, signing, blocked in (
            ([primary], False, False),
            ([primary, linked], False, True),
            ([primary, linked], True, False),
        ):
            with self.subTest(refs=refs, signing=signing), \
                    authorized_dispatch(), patch('quote_recovery.verify_delta'), \
                    patch('quote_recovery.unused_reservation',
                          return_value=PreclaimReservation('e' * 40, 'networkTargets')), \
                    patch('release_inputs.version_code', return_value=42):
                metadata = self.recovery_metadata(producer, refs=[{'ref': ref} for ref in refs])
                if blocked:
                    with self.assertRaisesRegex(ValueError, 'already has a protected funding reservation'):
                        resolve(Path('.'), SOURCE, MAIN, '7', metadata, preclaim_run='7')
                else:
                    result = resolve(Path('.'), SOURCE, MAIN, '7', metadata, preclaim_run='7', signing=signing)
                    self.assertEqual(result['previous_reservation'], 'e' * 40)
                    self.assertEqual(result['run_missing_core'], 'true')

    def test_unpublished_maintenance_requires_proven_producer_and_current_cadence(self):
        states = dict(BUILD_JOBS, publish='failure', **{WALLET: 'success', QUOTE: 'success'})
        for event, marker, prior_attestation, admitted, error in (
            ('schedule', {}, False, False, None),
            ('schedule', {}, False, True, None),
            ('push', {}, False, True, 'cannot recover routine'),
            ('pull_request', {}, False, True, 'trusted custom run or maintenance run'),
            ('push', {'kind': 'security'}, False, True, None),
            ('schedule', {}, True, True, 'retained publication attestation'),
        ):
            with self.subTest(event=event, marker=marker, admitted=admitted, error=error):
                names = [*ARTIFACTS.values(), 'hosted-quote-receipt']
                if prior_attestation:
                    names.append('release-attestation-1')
                run, jobs, artifacts = self.recovery_run(7, OLD, states, names)
                run.update(path='.github/workflows/sync-upstream.yml', event=event)
                if admitted:
                    jobs = [dict(job, name='discover / ' + job['name']) for job in jobs]
                metadata = self.recovery_metadata((run, jobs, artifacts))
                with authorized_dispatch() as dispatch, patch('quote_recovery.verify_delta'), \
                        patch('quote_recovery.changed_marker', side_effect=({}, marker)), \
                        patch('maintenance_cadence.admit_cadence') as cadence:
                    if error:
                        with self.assertRaisesRegex(ValueError, error):
                            resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                    else:
                        result = resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                        self.assertEqual(result['core_receipt_id'], '74')
                        self.assertEqual(result['quote_receipt_id'], '75')
                        cadence.assert_called_once()
                        self.assertTrue(cadence.call_args.kwargs['reuse_admission'])
                    dispatch.assert_called_once()


    def test_recovery_requires_authorized_exact_run_and_completed_original_wallet(self):
        states = dict(BUILD_JOBS, publish='skipped', **{WALLET: 'success', QUOTE: 'failure'})
        with tempfile.TemporaryDirectory() as temp:
            event = Path(temp) / 'event.json'
            env = dict(GITHUB_REPOSITORY=REPOSITORY, GITHUB_REF='refs/heads/main',
                       GITHUB_EVENT_NAME='workflow_dispatch', GITHUB_RUN_ID='8', GITHUB_EVENT_PATH=str(event))
            cases = [('7', states, None), ('9', states, 'does not authorize'),
                     ('7', dict(states, **{WALLET: 'failure'}), 'wallet'),
                     ('7', dict(states, publish='success'), 'publish')]
            for authorized, outcomes, error in cases:
                with self.subTest(authorized=authorized, error=error), patch_environment(env), \
                        patch('quote_recovery.verify_delta'), patch('funded_reuse.select', return_value=None):
                    event.write_text(json.dumps({'inputs': {'source_sha': SOURCE, 'operation': 'recover',
                                                           'recover_run': authorized}}))
                    original = self.recovery_run(7, OLD, outcomes, ARTIFACTS.values())
                    current = self.recovery_run(8, MAIN, {}, ())
                    metadata = self.recovery_metadata(original, current)
                    api = metadata.api.side_effect
                    metadata.api.side_effect = lambda path: {'object': {'sha': MAIN}} if path.startswith('/git/ref/') else api(path)
                    if error:
                        with self.assertRaisesRegex(ValueError, error):
                            resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                    else:
                        result = resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                        self.assertEqual(result['original_controller'], OLD)
                        self.assertEqual(result['core_receipt_id'], '74')


if __name__ == '__main__':
    unittest.main()
