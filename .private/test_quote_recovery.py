import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from test_support import patch_environment
from unittest.mock import Mock, patch
import zipfile

import hosted_release
import phase1_ui_scenario
from hosted_core import network_startup_diagnostics
from hosted_quote_probe import BRIDGE_ARTIFACT, retained_bridge, stage_bridge, stage_quote_apk
from quote_recovery import (
    VALAR_STATUS_INCIDENT, VALAR_STATUS_TRACE,
    ARTIFACTS, DAILY_CAP_REFUSAL, FAUCET_WORK_INCIDENT, FAUCET_WORK_TRACE, OPERATOR_ID,
    REPOSITORY, RERUN_PRODUCERS, STATUS_DECODE_INCIDENT,
    STATUS_DECODE_TRACE, WORKFLOW, proved_no_post, require_transient_quote_failure, resolve, resolve_quotes,
    same_controller_retry, unused_reservation, verify_delta,
)
from size_workflow_ui_scenario import (
    DismissOnlyReview, inspect_and_dismiss,
    settled_quote_review, inspect_market_reference, market_reference_state, quote_footer, quote_footer_needs_scroll, set_quote_tor_mode,
    tor_http_failure,
)
from tor_resident_ui_driver import quote_stage_records


SOURCE, OLD, MAIN = 'a' * 40, 'b' * 40, 'c' * 40


class QuoteRecoveryTests(unittest.TestCase):
    def test_upgrade_opens_the_installed_menu_before_using_the_candidate_menu(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            stop = Mock()
            stop.is_set.return_value = False
            menu = []
            upgraded = False
            labels = ['Create New Wallet', 'Restore Existing Wallet', 'Seed Recovery Phrase', 'More',
                      'Review', 'Opt in', 'Add New Contact', 'Manual entry', 'Select…', 'Bitcoin',
                      'Save', 'Phase1Fixture', 'SETTINGS', 'Swap', 'From', 'Open address book',
                      'Get a quote', 'Review Quote', 'Confirm']

            def respond(delay):
                nonlocal upgraded
                if delay != .15:
                    raise AssertionError('Wait for unavailable label')
                command = json.loads((root / 'ui-command.json').read_text())
                if command['action'] == 'upgrade_candidate':
                    upgraded = True
                if command['action'] == 'click_text' and command['text'].startswith('More'):
                    menu.append((upgraded, command['text']))
                visible = labels.copy()
                if upgraded:
                    visible += ['Address Book', 'Redeem Gift Card', 'Advanced Settings', 'About', "What's New"]
                elif menu:
                    visible += ['More...'] if len(menu) == 1 else ['Address Book']
                nodes = [dict(text=text, bounds='0 200 400 300') for text in visible]
                (root / 'ui-state.json').write_text(json.dumps(dict(sequence=command['sequence'], nodes=nodes)))
                return False

            stop.wait.side_effect = respond
            phase1_ui_scenario.run(root, stop)
            self.assertEqual(menu, [(False, 'More'), (False, 'More...'), (True, 'More')])
            self.assertTrue((root / 'phase1-scenario-result.json').exists())


    def test_failed_public_faucet_readiness_requires_one_positive_zero_claim_report(self):
        failure = b'Hosted lifecycle failed at faucet_readiness, claim state no-POST'
        prefix = b'Hosted faucet readiness '
        report = prefix + b'{"stage":"faucet_status","exception_class":"RuntimeError","http_status":200,"claim_requests":0}'
        receipt = b'CORE_STAGE receiptProbe passed'
        rpc = b'CORE_STAGE rpcProbe passed'
        before = b'2026-12-12T18:27:42.9644471Z '
        completed_log = b'\r\n'.join(before + line for line in (receipt, rpc, failure, report))
        self.assertTrue(proved_no_post(completed_log))
        shipping = b'\r\n'.join(before + b'SHIPPING_UPGRADE_STAGE ' + stage + b' passed'
                                for stage in (b'receiptProbe', b'recipient', b'reopenProbe', b'restoreProbe'))
        self.assertTrue(proved_no_post(shipping + b'\r\n' + completed_log))
        self.assertFalse(proved_no_post(shipping + b'\r\n' + before + failure + b'\r\n' + before + report))
        self.assertTrue(proved_no_post(b'\n'.join((receipt, failure, report))))
        for changes in (
            (failure,), (report, failure), (failure, report, report), (failure, prefix + b'{'),
            (failure, report.replace(b'faucet_status', b'local_setup')),
            (failure, report.replace(b'claim_requests":0', b'claim_requests":1')),
            (failure, report.replace(b'claim_requests":0', b'claim_requests":false')),
            (failure, report.replace(b'claim_requests":0', b'claim_requests":1,"claim_requests":0')),
            (failure, report.replace(b',"claim_requests":0', b'')),
            (failure.replace(b'no-POST', b'uncertain'), report),
            (b'CORE_STAGE recipient passed', failure, report),
            (failure, report, b'CORE_STAGE fund passed'),
            (failure, report, b'Hosted lifecycle failed at fund, claim state uncertain'),
        ):
            with self.subTest(changes=changes):
                self.assertFalse(proved_no_post(b'\n'.join((receipt, rpc, *changes))))
        for stages in ((failure, report), (rpc, receipt, failure, report),
                       (receipt, receipt, failure, report), (receipt, failure, rpc, report)):
            with self.subTest(stages=stages):
                self.assertFalse(proved_no_post(b'\n'.join(stages)))

    def test_deadline_before_ledger_requires_ordered_funded_wallet_stages(self):
        shipping = b'SHIPPING_UPGRADE_STAGE recipient passed\n'
        recipient = b'CORE_STAGE recipient passed\n'
        sender = b'CORE_STAGE sender passed\n'
        for stage in (b'funding_time_budget', b'preclaim_readiness'):
            failure = b'Hosted lifecycle failed at ' + stage + b', claim state no-POST'
            self.assertTrue(proved_no_post(shipping + recipient + sender + failure))
            self.assertTrue(proved_no_post(recipient + b'CORE_STAGE restoreProbe passed\n' + sender + failure))
            for log in (shipping + sender + failure, sender + recipient + failure, recipient + sender + sender + failure,
                        recipient + recipient + sender + failure, recipient + failure + b'\n' + sender,
                        recipient + sender + failure.replace(b'no-POST', b'request-starting'),
                        recipient + sender + b'CORE_STAGE fund passed\n' + failure):
                self.assertFalse(proved_no_post(log))
        cap = b'Hosted lifecycle failed at funding_setup, claim state no-POST\n' + DAILY_CAP_REFUSAL
        self.assertTrue(proved_no_post(shipping + recipient + sender + cap))

    def test_failed_status_decode_is_bound_to_the_exact_preclaim_incident(self):
        def log(lines):
            return b'\r\n'.join(b'2026-12-01T10:18:55.2814102Z ' + line for line in lines)

        incident = STATUS_DECODE_INCIDENT
        self.assertTrue(proved_no_post(log(STATUS_DECODE_TRACE), incident=incident))
        self.assertFalse(proved_no_post(log(STATUS_DECODE_TRACE)))
        for index, value in enumerate(('other-source', '9', '9', 1, 'other-controller')):
            with self.subTest(index=index):
                self.assertFalse(proved_no_post(log(STATUS_DECODE_TRACE),
                                                incident=incident[:index] + (value,) + incident[index + 1:]))
        for trace in (STATUS_DECODE_TRACE[:-1], tuple(reversed(STATUS_DECODE_TRACE)),
                      STATUS_DECODE_TRACE + (STATUS_DECODE_TRACE[-1],),
                      STATUS_DECODE_TRACE + (b'CORE_STAGE fund passed',),
                      STATUS_DECODE_TRACE + (b'Hosted lifecycle failed at fund, claim state uncertain',),
                      tuple(line.replace(b'in status_readiness', b'in challenge') for line in STATUS_DECODE_TRACE),
                      tuple(line.replace(b'in status_readiness', b'in post_claim') for line in STATUS_DECODE_TRACE)):
            with self.subTest(trace=trace):
                self.assertFalse(proved_no_post(log(trace), incident=incident))

    def test_valar_status_requires_exact_log_and_preclaim_trace(self):
        trace = VALAR_STATUS_TRACE
        incident = VALAR_STATUS_INCIDENT
        log = b'\n'.join(trace)
        self.assertFalse(proved_no_post(log, incident=incident))
        with patch('quote_recovery.VALAR_STATUS_LOG_SHA256', hashlib.sha256(log).hexdigest()):
            self.assertTrue(proved_no_post(log, incident=incident))
            self.assertFalse(proved_no_post(log + b'\nextra', incident=incident))
            self.assertFalse(proved_no_post(log))
            for index, value in enumerate(('wrong-source', '9', '9', 1, 'wrong-controller')):
                self.assertFalse(proved_no_post(log, incident=incident[:index] + (value,) + incident[index + 1:]))
        for altered in (trace[:-1], trace[::-1], trace + (trace[-1],), trace + (b'CORE_STAGE fund passed',),
                        trace + (b'Hosted lifecycle failed at fund, claim state uncertain',),
                        tuple(line.replace(b'in status_readiness', b'in post_claim') for line in trace)):
            data = b'\n'.join(altered)
            with patch('quote_recovery.VALAR_STATUS_LOG_SHA256', hashlib.sha256(data).hexdigest()):
                self.assertFalse(proved_no_post(data, incident=incident))

    def test_faucet_work_failure_requires_the_exact_unused_claim_incident(self):
        def log(trace):
            return b'\r\n'.join(b'2026-12-11T16:00:22.9641821Z ' + line for line in trace)

        incident = FAUCET_WORK_INCIDENT
        trace = FAUCET_WORK_TRACE
        self.assertTrue(proved_no_post(log(trace), incident=incident))
        self.assertFalse(proved_no_post(log(trace)))
        for index, value in enumerate(('other-source', '9', '9', 1, 'other-controller')):
            with self.subTest(index=index):
                self.assertFalse(proved_no_post(log(trace),
                                                incident=incident[:index] + (value,) + incident[index + 1:]))
        for altered in (trace[:-1], tuple(reversed(trace)), trace + (trace[-1],),
                        trace + (b'CORE_STAGE fund passed',),
                        trace + (b'Hosted lifecycle failed at fund, claim state uncertain',),
                        tuple(line.replace(b'claim state no-POST', b'claim state request-starting') for line in trace),
                        tuple(line.replace(b'in solve_work', b'in post_claim') for line in trace)):
            with self.subTest(altered=altered):
                self.assertFalse(proved_no_post(log(altered), incident=incident))

    def test_quote_route_uses_saved_tor_settings_and_leaves_opposite_unsaved(self):
        for initial, requested in ((None, False), (None, True), (False, False), (False, True), (True, False), (True, True)):
            with self.subTest(initial=initial, requested=requested):
                saved, selection = initial, initial
                opened, writes, restarts = [], [], []
                restart = bool(initial) != requested

                def action(kind, *, text=None):
                    nonlocal selection
                    if kind == 'restart_for_tor':
                        restarts.append(saved)
                        return {}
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
                    elif text == 'More':
                        self.assertEqual(restarts, [requested])
                        self.assertEqual(next_text, 'Address Book')
                    elif text == 'Save changes':
                        self.assertIsNone(next_text)
                        self.assertNotEqual(selection, saved)
                        saved = selection
                        writes.append(saved)
                    else:
                        self.fail(f'Unexpected ordinary click: {text}')

                back = Mock()
                label = 'Reopen to apply Tor setting' if restart else 'Advanced Settings'
                wait = Mock(return_value={'nodes': [{'text': label}]})
                self.assertIs(set_quote_tor_mode(requested, action, click, wait, back), requested)
                self.assertEqual(restarts, [requested] if restart else [])
                self.assertEqual(opened, [initial, requested] if initial != requested else [initial])
                self.assertEqual(writes, [requested] if initial != requested else [])
                self.assertIs(saved, requested)
                self.assertIs(selection, requested)
                self.assertEqual([call.args[0] for call in back.call_args_list], ['Advanced Settings', 'Address Book'])

    def test_tor_restart_only_before_quotes_in_the_isolated_scenario(self):
        from tor_resident_ui_driver import require_tor_restart
        fixture = dict(phase1Scenario=True, sizeWorkflowScenario=True)
        prompt = dict(nodes=[dict(text='Reopen to apply Tor setting')])
        require_tor_restart(fixture, prompt, 0)
        for case in ((fixture, prompt, 1), (fixture, {}, 0), ({}, prompt, 0),
                     (fixture, dict(prompt, error='unavailable'), 0)):
            with self.assertRaises(ValueError):
                require_tor_restart(*case)

    def test_already_selected_tor_radio_still_requires_both_route_transitions(self):
        for requested in (True, False):
            desired, opposite = ('Enable', 'Disable') if requested else ('Disable', 'Enable')
            for saves in ((False, True, False), (False, False), (False, True, True)):
                states = iter(saves)
                selected = []

                def action(kind, *, text=None):
                    if kind == 'inspect_tor_save':
                        return {'torSaveEnabled': next(states)}
                    if kind == 'select_tor_setting':
                        selected.append(text)  # Selected radio is a no-op.

                if len(saves) == 3 and not saves[-1]:
                    self.assertIs(set_quote_tor_mode(requested, action, Mock(), Mock(), Mock()), requested)
                    self.assertEqual(selected, [desired, opposite, desired])
                else:
                    with self.assertRaisesRegex(RuntimeError, 'Tor settings did not'):
                        set_quote_tor_mode(requested, action, Mock(), Mock(), Mock())

    def test_quote_route_requires_actual_option_state_changes(self):
        for state in ({}, {'torSaveEnabled': False}, {'torSaveEnabled': 'false'},
                      {'nodes': [dict(text='Save changes', enabled=True)]}):
            with self.subTest(state=state):
                with self.assertRaisesRegex(RuntimeError, r'Tor settings did not'):
                    set_quote_tor_mode(False, Mock(return_value=state), Mock(), Mock(), Mock())

    def test_rerun_before_wallet_requires_exact_unspent_build_and_quote_history(self):
        run = dict(id=7, path=WORKFLOW, event='workflow_dispatch', head_branch='main',
                   head_sha=OLD, head_repository={'full_name': REPOSITORY}, actor={'id': OPERATOR_ID},
                   status='completed', conclusion='failure', run_attempt=2)
        start, created, end = ('2026-11-27T19:00:00Z', '2026-11-27T19:00:01Z', '2026-11-27T19:00:02Z')
        upload = dict(name='Run actions/upload-artifact@fixture', conclusion='success',
                      started_at=start, completed_at=end, number=3)

        def job(name, attempt, result='success', steps=()):
            return dict(id=100 + attempt, name='build / ' + name, run_id=7, head_sha=OLD,
                        run_attempt=attempt, status='completed', conclusion=result, runner_id=190,
                        started_at=start, completed_at=end, steps=list(steps))

        def fixture():
            first = [job('admit_hosted', 1), job('publish', 1, 'skipped')]
            second = [job('admit_hosted', 2), job('hosted_core / reserve', 2, 'skipped'),
                      job('hosted_core / wallet', 2, 'skipped'), job('publish', 2, 'failure', [
                          dict(name='Sign and verify the validated APK', conclusion='failure'),
                          dict(name='Publish the signed APK and checksum', conclusion='skipped'),
                      ])]
            first.extend(job(label.removeprefix('build / '), 1, steps=[upload])
                         for key, (_, label) in RERUN_PRODUCERS.items() if key != 'core_id')
            second.extend(job(label.removeprefix('build / '), 2, steps=[upload])
                          for _, label in RERUN_PRODUCERS.values())
            artifacts = [dict(id=i, name=name, expired=False, created_at=created,
                              size_in_bytes=10, digest='sha256:' + 'a' * 64,
                              workflow_run={'id': 7, 'head_sha': OLD})
                         for i, (name, _) in enumerate(RERUN_PRODUCERS.values(), 10)]
            return first, second, artifacts

        cases = {
            'clear': None, 'linked': None, 'claim': 'protected funding reservation',
            'repeated-link': 'protected funding reservation', 'quote-override': 'original passing quote',
            'wallet': 'entered the wallet', 'no-skipped-job': 'entered the wallet',
            'previous-signer': 'signing and publication stopped',
            'duplicate-job': 'one successful trusted admission',
            'mixed-attempt': 'incomplete or unrelated jobs',
            'wrong-upload': 'one successful producer upload',
            'expired': 'exact trusted run and role',
            'attestation': 'already has wallet or publication evidence',
            'quote': 'does not match the original release APKs',
            'repeated-dispatch': 'fresh dispatch',
            'funded-success': None, 'funded-failure': None, 'funded-signing': None, 'funded-prepared': None,
            'success-after-build-failure': None,
            'success-unsigned-retry': None,
            'success-unsigned-stale-upload': 'one successful producer upload',
            'success-gate-bridge': None, 'success-gate-preflight': None,
            'success-gate-no-quote': None, 'success-gate-skipped-children': None,
            'success-gate-never-passed': 'did not recover a failed original build gate with skipped APK producers',
            'success-gate-producer-executed': 'did not recover a failed original build gate with skipped APK producers',
            'success-gate-core-entered': 'Original attempt entered hosted core',
            'success-gate-missing-core': 'did not prove wallet and reservation were skipped',
            'success-gate-one-skipped-child': 'did not prove wallet and reservation were skipped',
            'success-gate-claim': 'protected funding reservation',
            'success-gate-repeated-bridge': None,
            'success-gate-middle-reserve': 'entered the wallet or reservation job',
            'success-gate-middle-wallet': 'entered the wallet or reservation job',
            'success-without-build-failure': 'did not recover a failed original APK producer',
            'success-without-quote': None, 'funded-failed-quote': None, 'expired-quote': None,
            'ambiguous-quote': 'Ambiguous retained quote receipt',
            'wrong-quote-upload': 'one successful producer upload',
            'success-with-reservation': 'protected funding reservation',
            'funded-downgrade': 'retain the original funded evidence and fixture',
            'funded-other-fixture': 'retain the original funded evidence and fixture',
            'funded-linked': 'cannot use a pre-claim recovery reservation',
            'funded-signing-reservation': 'protected funding reservation',
            'funded-prepared-wrong-upload': 'one successful producer upload',
        }
        for scenario, error in cases.items():
            first, second, artifacts = fixture()
            claims = []
            funded = scenario.startswith('funded-')
            signing = scenario.startswith('funded-signing')
            run['conclusion'] = 'failure' if scenario == 'funded-failure' or not (
                funded or scenario.startswith('success-')) else 'success'
            if run['conclusion'] == 'success':
                second[3] = job('publish', 2, 'skipped')
            if scenario.startswith('success-gate-'):
                preflight = 'preflight'
                bridge = 'quote_bridge / bridge'
                failed_gate = preflight if scenario == 'success-gate-preflight' else bridge
                first = first[:2] + [
                    job(preflight, 1, 'failure' if failed_gate == preflight else 'success'),
                    job(bridge, 1, 'failure' if failed_gate == bridge else 'success'),
                    job('unsigned', 1, 'success' if scenario == 'success-gate-producer-executed' else 'skipped'),
                    job('testnet_apk', 1, 'skipped'), job('emulator', 1, 'skipped'),
                    job('hosted_core', 1, 'failure' if scenario == 'success-gate-core-entered' else 'skipped'),
                ]
                if scenario in ('success-gate-missing-core', 'success-gate-one-skipped-child',
                                'success-gate-skipped-children'):
                    first.pop()
                    if scenario != 'success-gate-missing-core':
                        first.append(job('hosted_core / reserve', 1, 'skipped'))
                    if scenario == 'success-gate-skipped-children':
                        first.append(job('hosted_core / wallet', 1, 'skipped'))
                second = [second[0], job('hosted_core', 2, 'skipped'), *second[3:]]
                second.extend([job(preflight, 2), job(bridge, 2, 'skipped' if scenario == 'success-gate-never-passed'
                                                     else 'success')])
            elif scenario.startswith('success-unsigned-'):
                # Only production ran again. GitHub retains the original sibling upload times.
                first = first[:2] + [
                    job('unsigned', 1, 'failure'), job('hosted_core', 1, 'skipped'),
                    job('emulator', 1, steps=[upload]), job('testnet_apk / testnet', 1, steps=[upload]),
                    job('hosted_quotes', 1, 'skipped'),
                ]
                retry = dict(upload, started_at='2026-11-27T19:05:00Z', completed_at='2026-11-27T19:05:02Z')
                for row in second:
                    if row['name'] in ('build / unsigned', 'build / hosted_quotes / quote-cycles'):
                        row.update(started_at=retry['started_at'], completed_at=retry['completed_at'], steps=[retry])
                artifacts[-1]['created_at'] = '2026-11-27T19:05:01Z'
                if scenario == 'success-unsigned-retry':
                    artifacts[0]['created_at'] = artifacts[-1]['created_at']
            elif scenario.startswith('success-') and scenario != 'success-without-build-failure':
                first.append(job('testnet_apk / testnet', 1, 'failure'))
            if scenario in ('success-without-quote', 'success-gate-no-quote'):
                artifacts.pop()
            if scenario == 'expired-quote':
                artifacts[-1]['expired'] = True
            if scenario == 'funded-failed-quote':
                name = RERUN_PRODUCERS['quote_receipt_id'][1]
                for row in first + second:
                    if row['name'] == name:
                        row['conclusion'] = 'failure'
            if scenario == 'ambiguous-quote':
                artifacts.append(dict(artifacts[-1], id=15))
            if scenario == 'wrong-quote-upload':
                artifacts[-1]['created_at'] = '2026-11-27T19:00:04Z'
            if scenario in ('success-with-reservation', 'success-gate-claim'):
                claims = [dict(ref='refs/heads/testnet-claims/release-42')]
            if scenario in ('claim', 'repeated-link', 'funded-signing-reservation'):
                claims = [dict(ref='refs/heads/testnet-claims/release-42-preclaim-recovery')]
            elif scenario == 'linked':
                claims = [dict(ref='refs/heads/testnet-claims/release-42')]
            elif scenario == 'wallet':
                first.append(job('hosted_core / wallet', 1, 'failure'))
            elif scenario == 'no-skipped-job':
                second.pop(1)
            elif scenario == 'previous-signer':
                first[1]['conclusion'] = 'success'
            elif scenario == 'duplicate-job':
                second.append(second[0])
            elif scenario == 'mixed-attempt':
                first[0]['run_attempt'] = 2
            elif scenario == 'wrong-upload':
                artifacts[0]['created_at'] = '2026-11-27T19:00:04Z'
            elif scenario == 'expired':
                artifacts[0]['expired'] = True
            elif scenario == 'attestation':
                artifacts.append(dict(name='release-attestation-1'))
            elif scenario.startswith('funded-prepared'):
                artifacts.append(dict(artifacts[0], id=14, name='core-direct-candidate'))
                if scenario == 'funded-prepared':
                    second.append(job('hosted_core / prepare-direct', 2, steps=[upload]))
            metadata = Mock()
            responses = {'/actions/runs/7': run, '/git/matching-refs/heads/testnet-claims/release-42': claims}
            responses.update({f'/actions/artifacts/{row["id"]}': row for row in artifacts if 'id' in row})
            metadata.api.side_effect = responses.__getitem__
            pages = {
                '/actions/runs/7/attempts/1/jobs': first, '/actions/runs/7/attempts/2/jobs': second,
                '/actions/runs/7/artifacts': artifacts,
            }
            if scenario in ('success-gate-repeated-bridge', 'success-gate-middle-reserve',
                            'success-gate-middle-wallet'):
                # A bridge can hit a rate limit again. A clean last attempt cannot erase earlier funding work.
                responses['/actions/runs/7'] = dict(run, run_attempt=3)
                middle = [dict(row, run_attempt=2) for row in first if row['name'] != 'build / hosted_core']
                for role in ('reserve', 'wallet'):
                    entered = scenario == 'success-gate-middle-' + role
                    middle.append(job('hosted_core / ' + role, 2, 'failure' if entered else 'skipped'))
                pages['/actions/runs/7/attempts/2/jobs'] = middle
                pages['/actions/runs/7/attempts/3/jobs'] = [dict(row, run_attempt=3) for row in second]
            metadata.pages.side_effect = pages.get
            proof = [{key: row[key] for key in ('id', 'digest', 'size_in_bytes')} for row in artifacts[:4]]
            quote = dict(build_source_sha=SOURCE, candidate_version_code=42, workflow_run_id=7, artifact_run_id=7,
                         quote_controller_sha=OLD, producer=proof[2], production_artifact=proof[0])
            if scenario == 'quote':
                quote['artifact_run_id'] = 17
            preclaim = '8' if scenario in ('linked', 'repeated-link', 'funded-linked') else ''
            quote_run = '9' if scenario == 'quote-override' else ''
            evidence = dict(origin={'release': 'v3.19.0-private.33'}, fixture={'version_code': 41}) if funded else None
            current = evidence
            if scenario == 'funded-downgrade':
                current = None
            elif scenario == 'funded-other-fixture':
                current = dict(evidence, fixture={'version_code': 40})
            with self.subTest(scenario=scenario), \
                    patch_environment(GITHUB_RUN_ATTEMPT='2' if signing or scenario == 'repeated-dispatch' else '1'), \
                    patch('quote_recovery.require_dispatch'), patch('quote_recovery.verify_delta') as check, \
                    patch('funded_reuse.select', side_effect=[evidence, current]), \
                    patch('release_inputs.version_code', return_value=42), \
                    patch('acceptance_policy.input_fingerprint', return_value='fixture-fingerprint'), \
                    patch('acceptance_policy.validate_quotes') as validate, \
                    patch('quote_recovery.unused_reservation', return_value='d' * 40) as reservation, \
                    patch('quote_recovery.read_quote_archive', return_value=quote):
                if error:
                    with self.assertRaisesRegex(ValueError, error):
                        resolve(Path('.'), SOURCE, MAIN, '7', metadata, quote_run,
                                preclaim_run=preclaim, signing=signing)
                else:
                    result = resolve(Path('.'), SOURCE, MAIN, '7', metadata, preclaim_run=preclaim, signing=signing)
                    expected = dict(original_controller=OLD, quote_controller=OLD,
                                    quote_run=7, production_id='10', core_id='11', quote_id='12', quote_receipt_id='13')
                    refresh_quote = scenario in ('success-without-quote', 'success-gate-no-quote',
                                                 'funded-failed-quote', 'expired-quote')
                    if refresh_quote:
                        for key in ('quote_controller', 'quote_run', 'quote_receipt_id'):
                            expected.pop(key)
                        if not funded:
                            expected['quote_before_claim'] = 'true'
                    expected['reuse_funded' if funded else 'run_missing_core'] = 'true'
                    if scenario == 'funded-prepared':
                        expected['prepared_id'] = '14'
                    if preclaim:
                        expected['previous_reservation'] = 'd' * 40
                        reservation.assert_called_once_with(Path('.'), SOURCE, MAIN, '7', OLD, '8', metadata)
                    self.assertEqual(result, expected)
                    check.assert_called_once_with(Path('.'), SOURCE, OLD, MAIN, **({'funded': True} if funded else {}))
                    if signing or refresh_quote:
                        validate.assert_not_called()
                    else:
                        validate.assert_called_once_with(quote, 'fixture-fingerprint', use_tor=False)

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

    def test_quote_details_wait_for_expansion_without_toggling_again(self):
        review = {'nodes': [{'text': label} for label in ('Review Quote', 'Quote details', 'Confirm')]}
        result = {'nodes': [{'text': 'Market comparison'}, {'text': 'In line with market'}]}
        for expanded in (False, True):
            states = ([{'nodes': [{'text': 'Minimum deposit'}]}, result] if expanded else
                      [dict(review, quoteExpanded=False), dict(review, quoteExpanded=True), result])
            action = Mock(side_effect=states)
            self.assertEqual(inspect_market_reference(dict(review, quoteExpanded=expanded), action,
                                                      clock=lambda: 0), 'compared')
            self.assertEqual([call.args[0] for call in action.call_args_list],
                             ['scroll', 'scroll'] if expanded else ['click_text', 'snapshot', 'scroll'])

    def test_blank_transition_does_not_consume_market_scroll_budget(self):
        def screen(*labels):
            return {'nodes': [{'text': label} for label in labels]}

        states = [screen('')] * 4 + [screen('Minimum deposit'), screen('Market comparison', 'In line with market')]
        action = Mock(side_effect=states)
        self.assertEqual(inspect_market_reference(
            screen('Review Quote', 'Quote details', 'Confirm'), action, clock=lambda: 0,
        ), 'compared')
        self.assertEqual([call.args[0] for call in action.call_args_list],
                         ['click_text', 'snapshot', 'snapshot', 'snapshot', 'snapshot', 'scroll'])

    def test_quote_expansion_uses_fresh_review_and_never_accepts_a_return_to_form(self):
        start = {'nodes': [{'text': 'Review Quote'}, {'text': 'Quote details'}]}
        settled = {'nodes': [{'text': 'Quote details'}, {'text': 'Confirm'}]}
        action = Mock(side_effect=[start, settled])
        self.assertIs(settled_quote_review(start, action, clock=iter((0, 1, 7, 8)).__next__), settled)
        self.assertEqual([call.args for call in action.call_args_list], [('snapshot',), ('snapshot',)])
        form = {'nodes': [{'text': 'Get a quote'}, {'text': 'private label'}]}
        self.assertIs(settled_quote_review(form, action, clock=lambda: 0), form)
        with self.assertRaisesRegex(RuntimeError, 'returned_to_form=True') as failure:
            inspect_market_reference(form, action, clock=iter((0, 23)).__next__)
        self.assertNotIn('private label', str(failure.exception))

    def test_quote_header_alone_after_expansion_does_not_trigger_scroll(self):
        review = {'nodes': [{'text': label} for label in ('Review Quote', 'Quote details', 'Confirm')]}
        partial = {'nodes': [{'text': 'Review Quote'}, {'text': 'Confirm'}]}
        result = {'nodes': [{'text': 'Market comparison'}, {'text': 'In line with market'}]}
        action = Mock(side_effect=[partial, dict(review, quoteExpanded=True), result])
        self.assertEqual(inspect_market_reference(review, action, clock=lambda: 0), 'compared')
        self.assertEqual([call.args[0] for call in action.call_args_list], ['click_text', 'snapshot', 'scroll'])

    def test_fixed_header_with_expanded_row_allows_quote_scroll(self):
        review = {'nodes': [{'text': label} for label in ('Review Quote', 'Quote details', 'Confirm')]}
        result = {'nodes': [{'text': 'Market comparison'}, {'text': 'In line with market'}]}
        for label in ('Minimum deposit', 'Market comparison'):
            partial = {'nodes': [{'text': 'Review Quote'}, {'text': label}]}
            action = Mock(side_effect=[partial, result])
            self.assertEqual(inspect_market_reference(review, action, clock=lambda: 0), 'compared')
            self.assertEqual([call.args[0] for call in action.call_args_list], ['click_text', 'scroll'])

    def test_single_unrelated_label_cannot_spend_quote_scroll_budget(self):
        review = {'nodes': [{'text': label} for label in ('Review Quote', 'Quote details', 'Confirm')]}
        partial = {'nodes': [{'text': 'transient container'}]}
        result = {'nodes': [{'text': 'Market comparison'}, {'text': 'In line with market'}]}
        action = Mock(side_effect=[partial] * 4 + [dict(review, quoteExpanded=True), result])
        self.assertEqual(inspect_market_reference(review, action, clock=lambda: 0), 'compared')
        self.assertEqual([call.args[0] for call in action.call_args_list],
                         ['click_text', 'snapshot', 'snapshot', 'snapshot', 'snapshot', 'scroll'])
        action = Mock(return_value=partial)
        with self.assertRaisesRegex(RuntimeError, 'scrolls=0, .*last_nodes=1'):
            inspect_market_reference(review, action, clock=iter((0, 0, 0, 1, 2, 24)).__next__)

    def test_dismiss_only_expansion_requires_exact_shape_and_still_fails_inspection(self):
        review = dict(quoteExpanded=False, nodes=[{'text': s} for s in ('Review Quote', 'Quote details', 'Confirm')])
        for text in ('Close sheet', 'unrelated'):
            action = Mock(return_value={'nodes': [{'text': text, 'clickable': True, 'enabled': True}]})
            with self.assertRaises(RuntimeError) as caught:
                inspect_market_reference(review, action, clock=iter((0, 0, 0, 1, 2, 24)).__next__)
            self.assertEqual(isinstance(caught.exception, DismissOnlyReview), text == 'Close sheet')

    def test_discard_verifies_return_and_never_counts_as_a_comparison(self):
        state, action, wait, references = {}, Mock(), Mock(), []
        with patch('size_workflow_ui_scenario.inspect_market_reference',
                   side_effect=[DismissOnlyReview(), DismissOnlyReview(), 'compared']):
            inspect_and_dismiss(state, action, wait, references, allow_discard=True)
            self.assertEqual(references, [])
            wait.assert_called_once_with('Get a quote', timeout=15)
            self.assertEqual([c.args for c in action.call_args_list], [('back',), ('assert_quote_dismissed',)])
            with self.assertRaises(DismissOnlyReview):
                inspect_and_dismiss(state, action, wait, references, allow_discard=False)
            inspect_and_dismiss(state, action, wait, references, allow_discard=False)
            self.assertEqual(references, ['compared'])

    def test_persistent_empty_review_fails_without_scrolling(self):
        action = Mock(return_value={'nodes': [{'text': ''}]})
        with self.assertRaisesRegex(RuntimeError, 'scrolls=0, .*last_nodes=1'):
            inspect_market_reference(
                {'nodes': [{'text': label} for label in ('Review Quote', 'Quote details', 'Confirm')]},
                action, clock=iter((0, 0, 0, 1, 2, 24)).__next__,
            )
        self.assertEqual([call.args for call in action.call_args_list], [('click_text',), ('snapshot',)])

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

    def test_same_controller_admission_reuses_exact_original_artifact_ids(self):
        original = dict(id=7, path=WORKFLOW, event='workflow_dispatch', head_branch='main',
                        head_sha=MAIN, head_repository={'full_name': REPOSITORY}, actor={'id': OPERATOR_ID},
                        status='completed', conclusion='failure', run_attempt=1)
        states = {'build / admit_hosted': 'success', 'build / unsigned': 'success', 'build / emulator': 'success',
                  'build / testnet_apk / testnet': 'success', 'build / hosted_core / wallet': 'success',
                  'build / hosted_quotes / quote-cycles': 'failure', 'build / publish': 'skipped'}
        metadata = Mock()
        metadata.api.return_value = original
        metadata.pages.side_effect = [
            [dict(id=i, name=name, conclusion=state, run_id=7, head_sha=MAIN)
             for i, (name, state) in enumerate(states.items())],
            [dict(id=i, name=name) for i, name in enumerate(ARTIFACTS.values(), 1)],
        ]
        with patch_environment({'GITHUB_RUN_ATTEMPT': '1'}), \
                patch('quote_recovery.require_dispatch'), patch('quote_recovery.verify_custom_child'), \
                patch('quote_recovery.require_transient_quote_failure') as failure, \
                patch.object(hosted_release, 'artifact', side_effect=lambda _, i, *args: {'id': i}) as artifact:
            result = resolve(Path('.'), SOURCE, MAIN, '7', metadata)
            self.assertEqual(result, dict(original_controller=MAIN, same_controller_retry='true',
                                          production_id='1', core_id='2', quote_id='3', core_receipt_id='4'))
            self.assertEqual({(call.args[3], call.args[4]) for call in artifact.call_args_list}, {('7', MAIN)})
            self.assertEqual(failure.call_args.args[1]['name'], 'build / hosted_quotes / quote-cycles')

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
        metadata = Mock(gh='gh', repo='repos/' + REPOSITORY)
        run = dict(id=8, path=WORKFLOW, event='workflow_dispatch', head_branch='main', head_sha=prior,
                   head_repository={'full_name': REPOSITORY}, actor={'id': OPERATOR_ID},
                   status='completed', conclusion='failure', run_attempt=1)
        jobs = [dict(id=i, name=name, conclusion=result, run_id=8, head_sha=prior)
                for i, (name, result) in enumerate((('build / admit_hosted', 'success'),
                    ('build / hosted_core / reserve', 'success'), ('build / hosted_core / wallet', 'failure'),
                    ('build / publish', 'skipped')), 1)]
        metadata.pages.return_value = jobs
        safe = b'Hosted lifecycle failed at networkTargets, claim state no-POST'
        preclaim = b'CORE_STAGE recipient passed\nCORE_STAGE sender passed\nHosted lifecycle failed at preclaim_readiness, claim state no-POST'
        cap = (b'CORE_STAGE recipient passed\nCORE_STAGE sender passed\n'
               b'Hosted lifecycle failed at funding_setup, claim state no-POST\n' + DAILY_CAP_REFUSAL)
        timestamped = b'\r\n'.join(b'2026-11-30T09:33:01.2034512Z ' + line for line in cap.splitlines())
        for log, error in ((safe, None), (preclaim, None), (timestamped, None), (b'no-POST', 'did not prove'),
                           (preclaim.replace(b'no-POST', b'uncertain'), 'did not prove'),
                           (preclaim + b'\nCORE_STAGE fund passed', 'did not prove'),
                           (safe + b'\nCORE_STAGE sender passed', 'did not prove'),
                           (cap.replace(DAILY_CAP_REFUSAL, b'RuntimeError: unrelated refusal'), 'did not prove'),
                           (cap.replace(b'CORE_STAGE recipient passed\n', b''), 'did not prove'),
                           (cap.replace(b'no-POST', b'request-starting'), 'did not prove'),
                           (cap + b'\nCORE_STAGE fund passed', 'did not prove'),
                           (cap + b'\nHosted lifecycle failed at fund, claim state broadcast', 'did not prove'),
                           (cap + b'\n' + DAILY_CAP_REFUSAL, 'did not prove'),
                           (b'\n'.join(reversed(cap.splitlines())), 'did not prove')):
            metadata.api.side_effect = [run, {'object': {'sha': reservation}}]
            with self.subTest(error=error), patch('quote_recovery.git', return_value=prior.encode()), \
                    patch('quote_recovery.verify_delta'), patch('release_inputs.version_code', return_value=42), \
                    patch('hosted_claim.verify') as verify, patch('subprocess.check_output', return_value=log):
                if error:
                    with self.assertRaisesRegex(ValueError, error):
                        unused_reservation(Path('.'), SOURCE, MAIN, '7', OLD, '8', metadata)
                    verify.assert_not_called()
                else:
                    self.assertEqual(unused_reservation(Path('.'), SOURCE, MAIN, '7', OLD, '8', metadata), reservation)
                    self.assertEqual(verify.call_args.args[0]['run'], 8)
        metadata.api.side_effect = [run, {'object': {'sha': reservation}}]
        with patch('quote_recovery.git', return_value=prior.encode()), \
                patch('release_inputs.version_code', return_value=42), patch('hosted_claim.verify'), \
                patch('quote_recovery.subprocess.check_output', return_value=preclaim):
            self.assertEqual(unused_reservation(Path('.'), SOURCE, MAIN, '8', prior, '8', metadata), reservation)

    def test_original_linked_wallet_keeps_exact_passing_quote(self):
        run = dict(id=7, path=WORKFLOW, event='workflow_dispatch', head_branch='main', head_sha=OLD,
                   head_repository={'full_name': REPOSITORY}, actor={'id': OPERATOR_ID},
                   status='completed', conclusion='failure', run_attempt=1)
        start, end = '2026-11-30T09:27:15Z', '2026-11-30T09:27:18Z'
        states = {'build / admit_hosted': 'success', 'build / hosted_core / wallet': 'failure',
                  'build / hosted_core / reserve': 'success', 'build / publish': 'skipped'}
        states.update({job: 'success' for _, job in RERUN_PRODUCERS.values()})
        proof = [dict(id=i, digest='sha256:' + '5' * 64, size_in_bytes=100) for i in range(1, 5)]
        receipt = dict(build_source_sha=SOURCE, candidate_version_code=42, workflow_run_id=7, artifact_run_id=7,
                       quote_controller_sha=OLD, producer=proof[2], production_artifact=proof[0])
        claim_ref = 'refs/heads/testnet-claims/release-42'
        for scenario, error in (
            ('passes', None), ('signing', None), ('duplicate-link', 'protected funding reservation'),
            ('override', 'original passing quote'), ('controller', 'Quote execution inputs changed'),
            ('producer', 'one original producer'), ('replacement', 'one successful producer upload'),
            ('source', 'quote does not match'), ('apk', 'quote does not match'),
            ('version', 'quote does not match'), ('run', 'quote does not match'),
        ):
            jobs = [dict(name=name, conclusion=result, run_id=7, head_sha=OLD, status='completed',
                         run_attempt=1, runner_id=i, started_at=start, completed_at=end,
                         steps=[dict(name='Run actions/upload-artifact@fixture', conclusion='success',
                                     started_at=start, completed_at=end, number=1)])
                    for i, (name, result) in enumerate(states.items(), 1)]
            artifacts = [dict(row, name=name, expired=False, created_at='2026-11-30T09:27:16Z',
                              workflow_run={'id': 7, 'head_sha': OLD})
                         for row, (name, _) in zip(proof, RERUN_PRODUCERS.values(), strict=True)]
            refs = [dict(ref=claim_ref)]
            archive = dict(receipt)
            signing = scenario == 'signing'
            if scenario in ('signing', 'duplicate-link'):
                refs.append(dict(ref=claim_ref + '-preclaim-recovery'))
            elif scenario == 'producer':
                jobs.append(jobs[-1])
            elif scenario == 'replacement':
                artifacts[-1]['created_at'] = '2026-11-30T09:27:19Z'
            elif scenario == 'source':
                archive['build_source_sha'] = OLD
            elif scenario == 'version':
                archive['candidate_version_code'] = 43
            elif scenario == 'run':
                archive['workflow_run_id'] = 8
            elif scenario == 'apk':
                archive['producer'] = proof[0]
            metadata = Mock()
            responses = {'/actions/runs/7': run, '/git/matching-refs/' + claim_ref.removeprefix('refs/'): refs}
            responses.update({f'/actions/artifacts/{row["id"]}': row for row in artifacts})
            metadata.api.side_effect = responses.__getitem__
            metadata.pages.side_effect = [jobs, artifacts]
            paths = b'.private/core_testnet_driver.py\0' if scenario == 'controller' else b'.private/quote_recovery.py\0'
            with self.subTest(scenario=scenario), patch('quote_recovery.require_dispatch'), \
                    patch('quote_recovery.verify_delta'), patch('quote_recovery.git', return_value=paths), \
                    patch('quote_recovery.unused_reservation', return_value='d' * 40), \
                    patch('quote_recovery.read_quote_archive', return_value=archive), \
                    patch('acceptance_policy.input_fingerprint', return_value='fixture-fingerprint'), \
                    patch('acceptance_policy.validate_quotes') as validate, \
                    patch('release_inputs.version_code', return_value=42):
                if error:
                    with self.assertRaisesRegex(ValueError, error):
                        resolve(Path('.'), SOURCE, MAIN, '7', metadata, '8' if scenario == 'override' else '',
                                preclaim_run='7', signing=signing)
                else:
                    self.assertEqual(resolve(Path('.'), SOURCE, MAIN, '7', metadata, preclaim_run='7', signing=signing),
                                     dict(original_controller=OLD, run_missing_core='true',
                                          previous_reservation='d' * 40, production_id='1', core_id='2', quote_id='3',
                                          quote_receipt_id='4', quote_controller=OLD, quote_run=7))
                    validate.assert_called_once_with(archive, 'fixture-fingerprint', use_tor=False)

    def test_skipped_wallet_reuses_original_builds_and_passing_quotes(self):
        run = dict(id=7, path=WORKFLOW, event='workflow_dispatch', head_branch='main', head_sha=OLD,
                   head_repository={'full_name': REPOSITORY}, actor={'id': OPERATOR_ID},
                   status='completed', conclusion='success', run_attempt=1)
        states = {'build / admit_hosted': 'success', 'build / unsigned': 'success', 'build / emulator': 'success',
                  'build / testnet_apk / testnet': 'success', 'build / hosted_core': 'skipped',
                  'build / hosted_quotes / quote-cycles': 'success', 'build / publish': 'skipped'}
        names = ('validated-unsigned-apk', 'core-testnet-candidate', 'isolated-ui-repro-apk', 'hosted-quote-receipt')
        artifacts = [dict(id=i, name=name) for i, name in enumerate(names, 1)]
        for outcomes, error in ((states, None),
                                (dict(states, **{'build / hosted_core / reserve': 'success'}), 'previous wallet'),
                                (dict(states, **{'build / publish': 'success'}), 'publish')):
            metadata = Mock()
            metadata.api.side_effect = [run, []]
            metadata.pages.side_effect = [
                [dict(name=name, conclusion=result, run_id=7, head_sha=OLD) for name, result in outcomes.items()],
                artifacts]
            with self.subTest(error=error), patch('quote_recovery.require_dispatch'), \
                    patch('quote_recovery.verify_delta'), \
                    patch('release_inputs.version_code', return_value=42), \
                    patch.object(hosted_release, 'artifact', side_effect=lambda _, i, *args: {'id': i}):
                if error:
                    with self.assertRaisesRegex(ValueError, error):
                        resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                else:
                    result = resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                    self.assertEqual(result['run_missing_core'], 'true')
                    self.assertEqual(result['quote_receipt_id'], '4')
                    self.assertEqual(result['quote_run'], 7)
                    self.assertNotIn('core_receipt_id', result)

    def test_funded_recovery_binds_original_jobs_artifacts_and_reservation(self):
        original = dict(id=7, path=WORKFLOW, event='workflow_dispatch', head_branch='main',
                        head_sha=OLD, head_repository={'full_name': REPOSITORY}, actor={'id': OPERATOR_ID},
                        status='completed', conclusion='failure', run_attempt=1)
        states = {'build / admit_hosted': 'success', 'build / unsigned': 'success', 'build / emulator': 'success',
                  'build / testnet_apk / testnet': 'success', 'build / hosted_core / reserve': 'success',
                  'build / hosted_core / wallet': 'failure', 'build / hosted_core / prepare-direct': 'success',
                  'build / hosted_quotes / quote-cycles': 'success', 'build / publish': 'skipped'}
        names = ('validated-unsigned-apk', 'core-testnet-candidate', 'isolated-ui-repro-apk',
                 'hosted-quote-receipt', 'core-direct-candidate')
        artifacts = [dict(id=i, name=name, expired=False) for i, name in enumerate(names, 1)]
        claim = dict(ref='refs/heads/testnet-claims/release-42', object={'sha': 'd' * 40})

        def run_case(run, outcomes, available, reservations, *, signing=False):
            metadata = Mock()
            metadata.api.side_effect = [run, reservations]
            metadata.pages.side_effect = [
                [dict(name=name, conclusion=result, run_id=7, head_sha=OLD) for name, result in outcomes.items()],
                available,
            ]
            return resolve(Path('.'), SOURCE, MAIN, '7', metadata, signing=signing)

        with patch('quote_recovery.require_dispatch'), patch('quote_recovery.verify_delta') as delta, \
                patch('funded_reuse.select', return_value={'core': {}, 'origin': {}, 'fixture': {}}) as select, \
                patch('release_inputs.version_code', return_value=42), patch('hosted_claim.verify') as verify, \
                patch.object(hosted_release, 'artifact', side_effect=lambda _, i, *args: {'id': i}) as artifact:
            expected = dict(original_controller=OLD, reuse_funded='true', production_id='1',
                            core_id='2', quote_id='3', quote_receipt_id='4', quote_controller=OLD, quote_run=7,
                            prepared_id='5')
            self.assertEqual(run_case(original, states, artifacts, [claim]), expected)
            self.assertEqual(run_case(original, states, artifacts, [claim], signing=True), expected)
            delta.assert_called_with(Path('.'), SOURCE, OLD, MAIN, funded=True)
            self.assertEqual(select.call_count, 2)
            self.assertEqual(verify.call_args.args[0], dict(source=SOURCE, controller=OLD, version=42, run=7,
                                                            rehearsal=False))
            self.assertEqual({call.args[3:] for call in artifact.call_args_list}, {('7', OLD)})

            cancelled = dict(original, conclusion='cancelled')
            idle = {name: result for name, result in states.items()
                    if not name.startswith('build / hosted_core') and name != 'build / publish'}
            recovered = run_case(cancelled, idle, artifacts[:-1], [])
            self.assertEqual(recovered, {key: value for key, value in expected.items() if key != 'prepared_id'})
            failed_quote = dict(states, **{'build / hosted_quotes / quote-cycles': 'failure'})
            recovered = run_case(original, failed_quote, artifacts[:3] + artifacts[4:], [claim])
            quote_receipt_keys = {'quote_receipt_id', 'quote_controller', 'quote_run'}
            self.assertEqual(recovered, {key: value for key, value in expected.items() if key not in quote_receipt_keys})

            for run, outcomes, available, reservations, error in (
                (dict(original, status='in_progress'), states, artifacts, [claim], 'trusted custom run'),
                (cancelled, dict(idle, **{'build / hosted_core / wallet': None}), artifacts, [], 'wallet'),
                (cancelled, dict(idle, **{'build / publish': 'success'}), artifacts, [], 'publish'),
                (cancelled, dict(idle, **{'build / hosted_quotes / quote-cycles': 'failure'}), artifacts, [], 'quote-cycles'),
                (original, states, artifacts, [], 'original protected funding reservation'),
                (original, states, artifacts, [claim, dict(claim, ref=claim['ref'] + '-preclaim-recovery')],
                 'linked funding reservation'),
                (original, states, artifacts + [dict(name='hosted-core-receipt')], [claim], 'previous wallet receipt'),
            ):
                with self.subTest(error=error), self.assertRaisesRegex(ValueError, error):
                    run_case(run, outcomes, available, reservations)

            select.return_value = None
            with self.assertRaisesRegex(ValueError, 'qualified funded reuse'):
                run_case(cancelled, idle, artifacts, [])

    def test_funded_recovery_delta_rejects_quote_runner_changes(self):
        for path, allowed in ((b'.private/funded_reuse.py\0', True),
                              (b'.private/tor_resident_ui_driver.py\0', False)):
            with self.subTest(path=path), patch('quote_recovery.verify_custom_child'), \
                    patch('quote_recovery.git', side_effect=[OLD.encode(), path]):
                if allowed:
                    verify_delta(Path('.'), SOURCE, OLD, MAIN, funded=True)
                else:
                    with self.assertRaisesRegex(ValueError, 'outside funded recovery paths'):
                        verify_delta(Path('.'), SOURCE, OLD, MAIN, funded=True)

    def test_passing_quotes_reuse_requires_unchanged_runner_and_no_prior_attestation(self):
        quote_head = 'd' * 40
        run = dict(id=8, path=WORKFLOW, event='workflow_dispatch', head_branch='main', head_sha=quote_head,
                   head_repository={'full_name': REPOSITORY}, actor={'id': OPERATOR_ID},
                   status='completed', conclusion='failure', run_attempt=1)
        jobs = [dict(name=name, conclusion=state, head_sha=quote_head, run_id=8) for name, state in (
            ('review', 'success'), ('build / admit_hosted', 'success'),
            ('build / hosted_quotes / quote-cycles', 'success'), ('build / publish', 'failure'))]
        receipt = {'id': 22, 'name': 'hosted-quote-receipt'}
        for delta, artifacts, error in (
            (b'.private/publish.py\0', [receipt], None),
            (b'.private/tor_resident_ui_driver.py\0', [receipt], 'execution inputs changed'),
            (b'.private/publish.py\0', [receipt, {'name': 'release-attestation-1'}], 'no publication attestation'),
        ):
            metadata = Mock()
            metadata.api.return_value = run
            metadata.pages.side_effect = [jobs, artifacts]
            with self.subTest(delta=delta, error=error), patch('quote_recovery.verify_delta'), \
                    patch('quote_recovery.git', side_effect=[quote_head.encode(), delta]), \
                    patch.object(hosted_release, 'artifact', return_value=receipt):
                if error:
                    with self.assertRaisesRegex(ValueError, error):
                        resolve_quotes(Path('.'), SOURCE, MAIN, OLD, '8', metadata)
                else:
                    self.assertEqual(resolve_quotes(Path('.'), SOURCE, MAIN, OLD, '8', metadata),
                                     {'quote_receipt_id': '22', 'quote_controller': quote_head, 'quote_run': 8})

    def test_signer_reaches_recovery_admission_before_reading_any_key(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / '.private').mkdir()
            (root / '.private/release-policy.json').write_text('{"publication_enabled": true}')
            (root / 'artifact').mkdir()
            (root / 'artifact/proof.json').write_text('{}')
            env = dict(GITHUB_REPOSITORY=REPOSITORY, SOURCE_SHA=SOURCE, CONTROLLER_SHA=MAIN,
                       RECOVER_RUN='7', HOSTED_ACCEPTANCE='true')
            with patch_environment(env):
                import publish

                with patch.object(publish, 'ROOT', root), patch.object(publish, 'require_current_controller'), \
                        patch('quote_recovery.resolve', side_effect=ValueError('Recovery admission reached')):
                    with self.assertRaisesRegex(ValueError, 'Recovery admission reached'):
                        publish.main()

    def test_recovery_rejects_quote_receipt_from_a_different_controller(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / '.private').mkdir()
            (root / '.private/hosted-fixture.json').write_text(json.dumps(dict(source_sha='d' * 40)))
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

    def test_recovery_rejects_product_and_wallet_harness_changes(self):
        for changed in (b'gradle.properties\0', b'.private/core_testnet_driver.py\0'):
            with patch('quote_recovery.verify_custom_child'), \
                    patch('acceptance_policy.needs_live_tor_probe', return_value=True), \
                    patch('quote_recovery.git', side_effect=[OLD.encode(), changed]):
                with self.assertRaisesRegex(ValueError, 'outside quote recovery paths'):
                    verify_delta(Path('.'), SOURCE, OLD, MAIN)

    def test_direct_recovery_accepts_controller_only_instrumentation_preparation(self):
        with patch('quote_recovery.verify_custom_child'), \
                patch('acceptance_policy.needs_live_tor_probe', return_value=False), \
                patch('quote_recovery.git', side_effect=[OLD.encode(), b'.private/prepare_direct_core.py\0']):
            verify_delta(Path('.'), SOURCE, OLD, MAIN)

    def test_recovery_requires_authorized_exact_run_and_completed_original_wallet(self):
        original = dict(id=7, path=WORKFLOW, event='workflow_dispatch', head_branch='main',
                        head_sha=OLD, head_repository={'full_name': REPOSITORY}, actor={'id': OPERATOR_ID},
                        status='completed', conclusion='failure', run_attempt=2)
        current = dict(original, id=8, head_sha=MAIN)
        states = {'build / admit_hosted': 'success', 'build / unsigned': 'success', 'build / emulator': 'success',
                  'build / testnet_apk / testnet': 'success', 'build / hosted_core / wallet': 'success',
                  'build / hosted_quotes / quote-cycles': 'failure', 'build / publish': 'skipped'}
        artifacts = [dict(id=i, name=name) for i, name in enumerate(ARTIFACTS.values(), 1)]
        with tempfile.TemporaryDirectory() as temp:
            event = Path(temp) / 'event.json'
            env = dict(GITHUB_REPOSITORY=REPOSITORY, GITHUB_REF='refs/heads/main',
                       GITHUB_EVENT_NAME='workflow_dispatch', GITHUB_RUN_ID='8', GITHUB_EVENT_PATH=str(event))
            cases = [('7', states, None), ('9', states, 'does not authorize'),
                     ('7', dict(states, **{'build / hosted_core / wallet': 'failure'}), 'wallet'),
                     ('7', dict(states, **{'build / publish': 'failure'}), 'publish')]
            for authorized, outcomes, error in cases:
                with self.subTest(authorized=authorized, error=error), patch_environment(env), \
                        patch('quote_recovery.verify_delta'), \
                        patch.object(hosted_release, 'artifact', side_effect=lambda _, i, *args: {'id': i}):
                    event.write_text(json.dumps({'inputs': {'source_sha': SOURCE, 'operation': 'recover',
                                                           'recover_run': authorized}}))
                    metadata = Mock()
                    metadata.api.side_effect = [current, {'object': {'sha': MAIN}}, original]
                    jobs = [dict(name=name, conclusion=state, run_id=7, head_sha=OLD)
                            for name, state in outcomes.items()]
                    metadata.pages.side_effect = [jobs, artifacts]
                    if error:
                        with self.assertRaisesRegex(ValueError, error):
                            resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                    else:
                        result = resolve(Path('.'), SOURCE, MAIN, '7', metadata)
                        self.assertEqual(result['original_controller'], OLD)
                        self.assertEqual(result['core_receipt_id'], '4')


if __name__ == '__main__':
    unittest.main()
