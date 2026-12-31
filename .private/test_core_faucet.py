"""Funding setup cannot bypass SOCKS when the proxy is absent or refuses negotiation."""
import unittest
from test_support import patch_environment
import hashlib
import io
from itertools import count
import tempfile
import subprocess
import json
import os
from pathlib import Path
from unittest.mock import MagicMock, Mock, patch
from core_faucet import TorHTTPS,FAUCET,verify_unavailable_proxy,bundle_archive
import core_faucet
from contextlib import contextmanager


class ReleaseStatusTest(unittest.TestCase):
    def test_repeat_public_reads_only(self):
        result = ({}, core_faucet.claim_valar)
        with patch.object(core_faucet, 'select_faucet', side_effect=[ConnectionResetError(), result]) as select:
            self.assertIs(core_faucet.check_release_status(12345, None), result)
            self.assertEqual(select.call_count, 2)
            for call in select.call_args_list:
                self.assertEqual(call.args, (12345,))
                self.assertEqual(call.kwargs, {'allow_fallback': True})

    def test_fail_closed_and_bound_retries(self):
        for error, attempts in [(TimeoutError(), 2), (ValueError(), 1), (RuntimeError(), 1),
                                (core_faucet.ssl.SSLCertVerificationError(), 1)]:
            with patch.object(core_faucet, 'select_faucet', side_effect=error) as select:
                with self.assertRaises(type(error)):
                    core_faucet.check_release_status(12345, None)
                self.assertEqual(select.call_count, attempts)

    def test_claim_boundary_preserves_funding_budget_stage(self):
        with tempfile.TemporaryDirectory() as root, patch.object(
                core_faucet, 'hosted_fallback_allowed', return_value=True), patch.object(
                core_faucet.time, 'monotonic', side_effect=[1, 1, 1, 3]), patch.object(
                core_faucet, 'select_faucet', side_effect=TimeoutError()) as select, patch.object(
                core_faucet, 'request') as request:
            with self.assertRaises(core_faucet.FundingWindowExpired):
                core_faucet.claim_hosted('utest1' + 'a' * 50, root, 12345, True, False, 2)
            self.assertEqual(select.call_count, 1)
            request.assert_not_called()
            self.assertEqual(list(Path(root).iterdir()), [])

    def test_deadline_checked_before_second_status(self):
        with patch.object(core_faucet.time, 'monotonic', side_effect=[1, 3]), patch.object(
                core_faucet, 'select_faucet', side_effect=TimeoutError()) as select:
            with self.assertRaises(core_faucet.FundingWindowExpired):
                core_faucet.check_release_status(12345, 2)
            self.assertEqual(select.call_count, 1)


class PublicDiscoveryTest(unittest.TestCase):
    def test_primary_failure_does_not_log_response(self):
        import traceback
        from http.client import BadStatusLine
        from faucet_status import primary_status
        with patch.object(core_faucet, 'request', side_effect=BadStatusLine('private-response')):
            try:
                primary_status(9050)
            except RuntimeError:
                self.assertNotIn('private-response', traceback.format_exc())
            else:
                self.fail('Invalid status should fail the probe')

    def test_only_status(self):
        from faucet_status import Discovery
        for host, path in Discovery.routes:
            if host != core_faucet.FAUZEC_HOST:
                with self.assertRaises(ValueError):
                    TorHTTPS(host, 9050)
            client = Discovery(host, 9050)
            for method, route, body in [('POST', path, None), ('GET', path, b'x'),
                                        ('GET', '/api/v1/claim', None)]:
                with self.assertRaises(ValueError):
                    client.request(method, route, body)

    def test_failures_are_independent_and_sanitized(self):
        from faucet_status import observations
        values = [RuntimeError('secret'), (200, b'{"network":"testnet","memo":"secret"}'),
                  (502, b'secret'), (200, b'{"node":{"canBuildTx":true}}')]
        with patch.object(core_faucet, 'request', side_effect=values) as calls:
            result = list(observations(9050))
        self.assertEqual('unavailable', result[0]['capacity'])
        self.assertTrue(result[1]['testnet'])
        self.assertEqual(502, result[2]['http'])
        self.assertTrue(result[3]['can_build'])
        self.assertNotIn('secret', str(result))
        self.assertEqual(['GET'] * 4, [call.args[1] for call in calls.call_args_list])


class ReadinessTest(unittest.TestCase):
    ready=dict(network='testnet',healthy=True,auth='pow',spendableTaz=1,dripTaz=.1)

    def test_status_only_and_safe_result(self):
        with patch('core_faucet.request',return_value=(200,json.dumps({**self.ready,'secret':'private'}).encode())) as request:
            result=core_faucet.status_readiness(object())
        self.assertEqual(request.call_args.args[1:],('GET','/api/status'))
        self.assertEqual(result['claim_requests'],0)
        self.assertNotIn('private',json.dumps(result))

    def test_malformed_unavailable_and_wrong_network_fail_before_claim(self):
        values=[[],{**self.ready,'network':'mainnet'},{**self.ready,'healthy':False},
                {**self.ready,'spendableTaz':'1'},{**self.ready,'spendableTaz':float('nan')},
                {**self.ready,'spendableTaz':.1},{**self.ready,'dripTaz':True}]
        for value in values:
            with self.subTest(value=value),patch('core_faucet.request',return_value=(200,json.dumps(value).encode())),patch('core_faucet.claim') as claim:
                with self.assertRaises((ValueError,RuntimeError)):core_faucet.status_readiness(object())
                claim.assert_not_called()

    def test_shared_tor_lifetime_and_no_claim_for_readiness(self):
        events=[]
        @contextmanager
        def tor(root):
            events.append('start')
            try:yield 12345,True,dict(setup_seconds=1)
            finally:events.append('stop')
        with tempfile.TemporaryDirectory() as root,patch('core_faucet.owned_tor',tor),patch('core_faucet.TorHTTPS'),patch('core_faucet.status_readiness',return_value=dict(passed=True,claim_requests=0)),patch('core_faucet.claim',return_value={}) as claim:
            core_faucet.readiness(root)
            claim.assert_not_called()
            self.assertEqual(events,['start','stop'])
            events.clear()
            with core_faucet.ready_session(root) as (_,fund):
                self.assertEqual(events,['start'])
                fund('utest1'+'a'*50)
                self.assertEqual(events,['start'])
            self.assertEqual(events,['start','stop'])
            claim.assert_called_once()

    def test_readiness_failure_scrubs_exception_and_suppresses_claim(self):
        with tempfile.TemporaryDirectory() as root,patch('core_faucet.owned_tor',side_effect=ConnectionError('private seed address')),patch('core_faucet.claim') as claim:
            with self.assertRaisesRegex(RuntimeError,'ConnectionError') as error:core_faucet.readiness(root)
            record=(Path(root)/'faucet-readiness.json').read_text()
            self.assertNotIn('private',record+str(error.exception))
            self.assertEqual(json.loads(record)['exception_class'],'ConnectionError')
            claim.assert_not_called()

    def test_existing_ledger_stops_before_tor(self):
        with tempfile.TemporaryDirectory() as root,patch_environment({},clear=True),patch('core_faucet.owned_tor') as tor:
            ledger=Path(root)/'funding-claim-ledger.json'
            ledger.write_text('prior uncertain claim')
            with self.assertRaises(RuntimeError):core_faucet.readiness(root)
            tor.assert_not_called()
            self.assertEqual(ledger.read_text(),'prior uncertain claim')

    def test_staged_tor_requires_current_bundle_and_binary_version(self):
        bash = Path(os.environ.get('ProgramFiles', 'C:/Program Files')) / 'Git/bin/bash.exe' if os.name == 'nt' else 'bash'
        if os.name == 'nt' and not bash.is_file():
            self.skipTest('Git Bash required for the hosted installer')
        script = Path(__file__).resolve().with_name('run_tor_ci.sh')
        digest = next(line.split('=')[1] for line in script.read_text().splitlines() if line.startswith('digest='))
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / 'tor').mkdir()
            def install(source, version):
                binary = root / 'tor/tor'
                binary.write_bytes(f'#!/bin/bash\necho "Tor version {version} (git-test)."\n'.encode())
                origin = root / 'upstream-sha256.txt'
                origin.write_bytes(source.encode())
                (root / 'SHA256SUMS').write_bytes(''.join(
                    f'{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.relative_to(root).as_posix()}\n'
                    for p in (binary, origin)
                ).encode())
                return subprocess.run([bash, script.as_posix(), '--install-bundle', '.'], cwd=root,
                                      timeout=10, capture_output=True).returncode
            self.assertEqual(0, install(digest, '0.4.9.18'))
            self.assertNotEqual(0, install('0' * 64, '0.4.9.18'))
            self.assertNotEqual(0, install(digest, '0.4.9.180'))

    def test_wrong_runtime_stops_before_bootstrap(self):
        with tempfile.TemporaryDirectory() as temp, \
                patch('core_faucet.tor_binary', return_value=(Path(temp) / 'tor', {})), \
                patch('core_faucet.verify_unavailable_proxy', return_value=True), \
                patch('core_faucet.subprocess.check_output', return_value='Tor version 0.4.9.180 (git-test).'), \
                patch('core_faucet.subprocess.Popen') as launch:
            with self.assertRaisesRegex(ValueError, 'Unexpected stable Tor'):
                with core_faucet.owned_tor(Path(temp)):
                    self.fail('Unexpected proxy')
            launch.assert_not_called()

    def test_stuck_bootstrap_restarts_before_exposing_a_proxy(self):
        starts = []
        listener = MagicMock()
        listener.__enter__.return_value.getsockname.side_effect = [('127.0.0.1', 12345), ('127.0.0.1', 12346)]

        def start(command, *, stdout, **_):
            if starts:
                starts[0].terminate.assert_called_once()
                stdout.write(b'Bootstrapped 100%: Done\n')
                stdout.flush()
            process = Mock()
            process.poll.return_value = None
            process.terminate.side_effect = lambda: setattr(process.poll, 'return_value', 0)
            starts.append(process)
            return process

        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            binary = root / 'tor-test'
            binary.write_bytes(b'isolated test binary')
            with patch('core_faucet.tor_binary', return_value=(binary, {})), \
                    patch('core_faucet.verify_unavailable_proxy', return_value=True), \
                    patch('core_faucet.subprocess.check_output', return_value='Tor version 0.4.9.18 (git-test).\n'), \
                    patch('core_faucet.subprocess.Popen', side_effect=start), \
                    patch('core_faucet.socket.socket', return_value=listener), \
                    patch('core_faucet.time.monotonic', side_effect=count(0, 45)), patch('core_faucet.time.sleep'):
                with core_faucet.owned_tor(root) as (port, _, evidence):
                    self.assertEqual(port, 12346)
                    self.assertEqual(evidence['tor_start_attempts'], 2)
                    starts[1].terminate.assert_not_called()
                starts[1].terminate.assert_called_once()

    def test_ready_funding_rejects_non_testnet_before_claim(self):
        @contextmanager
        def tor(root):yield 12345,True,{}
        with tempfile.TemporaryDirectory() as root,patch('core_faucet.owned_tor',tor),patch('core_faucet.TorHTTPS'),patch('core_faucet.status_readiness',return_value=dict(passed=True,claim_requests=0)),patch('core_faucet.claim') as claim:
            with core_faucet.ready_session(root) as (_,fund):
                for address in ('u1'+'a'*50,'utest1short','utest1'+'A'*50,None):
                    with self.subTest(address=address),self.assertRaises(ValueError):fund(address)
            claim.assert_not_called()


class HostedValarTest(unittest.TestCase):
    hosted = dict(GITHUB_ACTIONS='true', GITHUB_REPOSITORY='Codely-Solutions/zec-private',
                  GITHUB_REF='refs/heads/main', ZEC_CORE_REHEARSAL='false', ZEC_CORE_VERSION='3234057',
                  ZEC_CORE_RESERVATION='f'*40, ZEC_CORE_SOURCE='e'*40, GITHUB_SHA='d'*40, GITHUB_RUN_ID='101')
    primary = dict(ReadinessTest.ready, healthy=False)
    alternate = dict(network='testnet', ready=True, walletSynced=True, payout='0.125', capRemaining='0.125')
    claim_id = 'b' * 32
    txid = 'c' * 64

    def test_diagnostic_upload_requires_reserved_release(self):
        workflow = Path(__file__).resolve().parents[1] / '.github/workflows/hosted-core.yml'
        upload = workflow.read_text().split(' - name: Preserve the sole Valar attempt on failure')[1].split(' - name:')[0]
        self.assertIn("(failure() || cancelled()) && env.ZEC_CORE_REHEARSAL == 'false' && env.ZEC_CORE_RESERVATION != ''", upload)
        self.assertIn('name: hosted-valar-claim-diagnostic', upload)
        self.assertIn('runner.temp }}/hosted-valar-claim.json', upload)

    def test_fallback_requires_the_exact_hosted_release_context(self):
        with patch_environment(self.hosted, clear=True):
            self.assertTrue(core_faucet.hosted_fallback_allowed())
            for version in ('3234056', '3234058', '2100000000'):
                with patch_environment(ZEC_CORE_VERSION=version):
                    self.assertTrue(core_faucet.hosted_fallback_allowed())
            for version in ('3234054', '3234055', '', '03234057', '2100000001', 'future'):
                with patch_environment(ZEC_CORE_VERSION=version):
                    self.assertFalse(core_faucet.hosted_fallback_allowed())
            for key, value in self.hosted.items():
                with self.subTest(key=key), patch_environment({key: value + '-other'}):
                    self.assertFalse(core_faucet.hosted_fallback_allowed())

    def test_invalid_primary_status_cannot_select_an_alternate(self):
        for status, primary, enabled in ((200, self.primary, False), (503, self.primary, True),
                                         (200, dict(self.primary, network='mainnet'), True)):
            with self.subTest(status=status, primary=primary, enabled=enabled), patch_environment(self.hosted, clear=True):
                self.assertTrue(core_faucet.hosted_fallback_allowed())
                with patch('core_faucet.TorHTTPS') as transport, patch(
                    'core_faucet.request', return_value=(status, json.dumps(primary).encode())
                ):
                    with self.assertRaises(RuntimeError):
                        core_faucet.select_faucet(12345, enabled)
                    transport.assert_called_once_with(FAUCET, 12345)

    def test_fauzec_alternative(self):
        import nu8_transition
        address = 'utest1' + 'a' * 50
        config = dict(network='testnet', launch_phase='open', supported_address_kinds=['unified'],
                      captcha_mode='turnstile', drip_zat=100000000)
        wallet = dict(network='testnet', cause='ready', balance=dict(spendable_zat=100000000),
                      view=dict(lag_blocks=0, parked=False, scanned_height=4726001, chain_tip_height=4726001))
        post = dict(network='testnet', request_id='test-1', state='pending')
        paid = dict(post, address=address, address_kind='unified', amount_zat=100000000,
                    privacy_policy='full_privacy', txid=self.txid, confirmed_height=4726002)
        paid['state'] = 'confirmed'
        for case in ('success', 'unknown', 'capacity', 'bearer', 'lag', 'refused', 'other', 'old', 'amount'):
            with self.subTest(case=case), tempfile.TemporaryDirectory() as root, patch_environment(
                dict(self.hosted, ZEC_CORE_VERSION='3234065', ZEC_CORE_FUNDING_FAILURE=str(Path(root)/'diag')),
                clear=True
            ):
                cap = {'unknown': None, 'capacity': '1'}.get(case, '0')
                replies = [self.primary, dict(self.alternate, capRemaining=cap),
                           config if case != 'bearer' else dict(config, captcha_mode='bearer'),
                           wallet if case != 'lag' else dict(wallet, view=dict(wallet['view'], lag_blocks=3)),
                           post if case != 'refused' else dict(post, outcome='refused'),
                           dict(paid, **{'other': dict(address='wrong'), 'old': dict(confirmed_height=1),
                                'amount': dict(amount_zat=1)}.get(case, {}))]
                responses = [(202 if i == 4 else 200, json.dumps(r).encode()) for i, r in enumerate(replies)]
                with patch('core_faucet.TorHTTPS'), patch('core_faucet.request', side_effect=responses) as calls, patch(
                    'core_faucet.verify_unavailable_proxy', return_value=True
                ):
                    def send():
                        return core_faucet.claim_fauzec(address, root, 9050, True)
                    if case == 'success':
                        proof = send()
                        self.assertNotIn('test-1', json.dumps(proof))
                        fund = dict(funding_txid=self.txid, app_transaction_state='Confirmed', balance_zatoshi=100000000)
                        report = dict(funding_setup=proof, stages=dict(fund=fund))
                        nu8_transition.verify_funded_provider(report, 3234065)
                        for balance in (50000000, 100000000.0, None):
                            with self.assertRaises(ValueError):
                                nu8_transition.verify_funded_provider(
                                    dict(report, stages=dict(fund=dict(fund, balance_zatoshi=balance))), 3234065)
                        for key, value in [('claim_id', 'test-1'), ('amount_zat', 1), ('confirmed_height', 1), ('claim_requests', 2),
                                           ('claim_poll_same_tls', False), ('txid', 'a' * 64)]:
                            with self.assertRaises((ValueError, RuntimeError)):
                                nu8_transition.verify_funded_provider(
                                    dict(report, funding_setup=dict(proof, **{key: value})), 3234065)
                    else:
                        with self.assertRaises(RuntimeError):
                            send()
                    submits = [c for c in calls.call_args_list if c.args[1] == 'POST']
                    self.assertEqual(len(submits), int(case in ('success', 'refused', 'other', 'old', 'amount')))
                    if submits:
                        for item in Path(root).iterdir():
                            self.assertNotIn(address, item.read_text())
                            self.assertNotIn('test-1', item.read_text())
                        with self.assertRaisesRegex(RuntimeError, 'already attempted'):
                            send()

    def test_positive_primary_status_does_not_override_the_reviewed_replacement(self):
        self.check_claim((202, dict(id=self.claim_id)), pending=False, primary=ReadinessTest.ready)

    def test_no_alternate_outside_replacement_and_no_claim_when_valar_is_unavailable(self):
        primary = (200, json.dumps(ReadinessTest.ready).encode())
        unavailable = (200, json.dumps(dict(self.alternate, walletSynced=False)).encode())
        with patch('core_faucet.TorHTTPS'), patch('core_faucet.request', side_effect=[
            primary, primary, primary, unavailable
        ]) as request, patch_environment(self.hosted, clear=True):
            self.assertIs(core_faucet.select_faucet(12345, False)[1], core_faucet.claim)
            with patch_environment(ZEC_CORE_VERSION='3234055'):
                self.assertIs(core_faucet.select_faucet(12345, True)[1], core_faucet.claim)
            with self.assertRaisesRegex(RuntimeError, 'Valar testnet wallet'):
                core_faucet.select_faucet(12345, True)
            self.assertEqual([call.args[1] for call in request.call_args_list], ['GET'] * 4)

    def test_valar_uses_one_post_and_binds_the_funding_transaction(self):
        self.check_claim((202, dict(id=self.claim_id)), pending=False)

    def test_ambiguous_post_records_uncertainty_without_retry(self):
        self.check_claim(ConnectionError('closed'), pending=True)

    def test_capacity_must_cover_one_full_payout_before_post(self):
        for cap in (None, '0', '0.12499999', '1e3', 1, True, 'NaN', '-1', '0.125000001'):
            with self.subTest(cap=cap), patch('core_faucet.request', return_value=(
                200, json.dumps(dict(self.alternate, capRemaining=cap)).encode()
            )) as request:
                with self.assertRaisesRegex(RuntimeError, 'capacity'):
                    core_faucet.valar_readiness(None)
                request.assert_called_once_with(None, 'GET', '/api/status')

    def test_ready_session_reports_only_bounded_capacity_reason(self):
        for cap, code in [('0', 'VALAR_GLOBAL_CAP'), ('private data', 'VALAR_CAP_UNKNOWN')]:
            with tempfile.TemporaryDirectory() as root, patch_environment(self.hosted, clear=True), patch(
                'core_faucet.owned_tor'
            ) as tor, patch('core_faucet.TorHTTPS'), patch('core_faucet.request', side_effect=[
                (200, json.dumps(self.primary).encode()),
                (200, json.dumps(dict(self.alternate, capRemaining=cap)).encode())
            ]) as request:
                tor.return_value.__enter__.return_value = (12345, True, {})
                with self.assertRaisesRegex(RuntimeError, 'Faucet readiness failed'):
                    with core_faucet.ready_session(root):
                        self.fail('Capacity failure reached the wallet')
                report = json.loads((Path(root) / 'faucet-readiness.json').read_text())
                self.assertEqual((report['server_code'], report['claim_requests']), (code, 0))
                self.assertNotIn('private data', json.dumps(report))
                self.assertEqual([call.args[1] for call in request.call_args_list], ['GET', 'GET'])

    def test_rate_limit_diagnostic_never_authorizes_another_claim(self):
        for reason in ('global_cap', 'ip_limit', 'address_cooldown', 'queue_full', 'too_many_attempts'):
            body = dict(error=reason, retryAfterSeconds=91, message='private details')
            retained = self.check_claim((429, body), pending=True)
            self.assertEqual(retained['limit_reason'], reason)
            self.assertEqual(retained['retry_after_seconds'], 91)
            self.assertNotIn('private details', json.dumps(retained))
        for value in (True, -1, 0, 86401, '99', 1.5):
            retained = self.check_claim((429, dict(error='private', retryAfterSeconds=value)), pending=True)
            self.assertNotIn('limit_reason', retained)
            self.assertNotIn('retry_after_seconds', retained)

    def check_claim(self, post, *, pending, primary=None):
        # Windows TLS initialization needs SystemRoot even when all network I/O is mocked.
        platform = {'SystemRoot': os.environ['SystemRoot']} if os.name == 'nt' else {}
        with tempfile.TemporaryDirectory() as root, patch_environment({**platform, **self.hosted}, clear=True):
            ledger = Path(root) / 'funding-claim-ledger.json'
            sidecar = Path(root) / 'valar-claim.json'
            env = dict(ZEC_CORE_FUNDING_FAILURE=str(sidecar), ZEC_CORE_SOURCE='e' * 40,
                       ZEC_CORE_RESERVATION='f' * 40, GITHUB_RUN_ID='101', GITHUB_SHA='d' * 40)
            calls = []
            replies = iter([(200, primary or self.primary), (200, self.alternate), post,
                            (200, dict(id=self.claim_id, status='sent', txid=self.txid, amount='0.125'))])

            def request(client, method, path, body=None):
                calls.append((method, path))
                if method == 'POST':
                    self.assertEqual(json.loads(ledger.read_text())['status'], 'request-starting')
                    self.assertEqual(json.loads(sidecar.read_text())['status'], 'request-starting')
                response = next(replies)
                if isinstance(response, Exception):
                    raise response
                return response[0], json.dumps(response[1]).encode()

            def connect(client):
                client.sock = Mock(spec=['close'])

            # Keep the real HTTPS client and its lifetime contract. Substitute only network I/O.
            with patch.object(TorHTTPS, 'connect', connect), patch(
                'core_faucet.request', side_effect=request
            ), patch('core_faucet.verify_unavailable_proxy', return_value=True), patch_environment(env):
                address = 'utest1' + 'a' * 50
                if pending:
                    with self.assertRaises(ConnectionError if isinstance(post, Exception) else RuntimeError):
                        core_faucet.claim_valar(address, root, 12345, True)
                else:
                    receipt = core_faucet.claim_valar(address, root, 12345, True)
                    self.assertEqual(receipt['txid'], self.txid)
                    self.assertEqual(receipt['provider'], 'valar-testnet')
                    self.assertEqual(receipt['primary_rejection_run'], 49811941832)
                    self.assertNotIn('primary_wallet_unhealthy', receipt)
                    self.assertEqual(receipt['claim_requests'], 1)
                    self.assertTrue(receipt['persistent_tor_connection'])
                expected = 'outcome-uncertain' if pending else 'broadcast'
                self.assertEqual(json.loads(ledger.read_text())['status'], expected)
                retained = json.loads(sidecar.read_text())
                self.assertEqual(retained['status'], expected)
                self.assertEqual(retained['version_code'], '3234057')
                self.assertEqual(retained['reservation'], 'f' * 40)
                self.assertNotIn('address', retained)
                self.assertNotIn('address_sha256', retained)
                if not pending:
                    self.assertEqual(retained['claim_id'], self.claim_id)
                    self.assertEqual(retained['txid'], self.txid)
                self.assertEqual(sum(method == 'POST' for method, _ in calls), 1)
                with self.assertRaisesRegex(RuntimeError, 'already attempted'):
                    core_faucet.claim_valar(address, root, 12345, True)
                self.assertEqual(sum(method == 'POST' for method, _ in calls), 1)
                return retained


class ClaimTest(unittest.TestCase):
    address='utest1'+'a'*50

    def replies(self):
        return [(200,dict(network='testnet',healthy=True,auth='pow',spendableTaz=1,dripTaz=.1)),
                (200,dict(ok=True,params=core_faucet.PARAMS,difficulty=1,seed='a'*32,sig='b'*64,exp=1000)),
                (202,dict(ok=True,pending=True,id='c'*16)),
                (200,dict(ok=True,txid='d'*64,amountZat=10000000))]

    def run_claim(self,root,replies):
        self.calls=[]
        def request(client,method,path,body=None):
            self.calls.append((method,path,body))
            if method=='POST':
                self.assertEqual(json.loads((Path(root)/'funding-claim-ledger.json').read_text())['status'],'request-starting')
            value=replies.pop(0)
            if isinstance(value,Exception):raise value
            return value[0],json.dumps(value[1]).encode()
        with patch_environment({},clear=True),patch('core_faucet.TorHTTPS') as client,patch('core_faucet.request',side_effect=request),patch('core_faucet.solve_work',return_value=dict(nonce='0',seconds=.1,workers=2)),patch('core_faucet.time.time',return_value=100):
            client.return_value.sock=object()
            return core_faucet.claim(self.address,root,12345,True)

    def test_post_reservation_timeout_cannot_supply_preclaim_evidence(self):
        with self.assertRaises(core_faucet.FundingWindowExpired):
            core_faucet.require_funding_window(0)
        with self.assertRaises(TimeoutError) as raised:
            core_faucet.require_funding_window(0, reserved=True)
        self.assertNotIsInstance(raised.exception, core_faucet.FundingWindowExpired)

    def test_expired_work_and_elapsed_job_never_post(self):
        with tempfile.TemporaryDirectory() as root, patch_environment({}, clear=True):
            for provider in (core_faucet.claim, core_faucet.claim_valar):
                with patch('core_faucet.TorHTTPS') as client, self.assertRaises(TimeoutError):
                    provider(self.address, root, 12345, True, post_by=0)
                client.assert_not_called()
            clock = [100]
            replies = self.replies()
            def solve(challenge):
                clock[0] = challenge['exp']
                return dict(nonce='0')
            with patch('core_faucet.time.time', side_effect=lambda: clock[0]), patch(
                'core_faucet.TorHTTPS'
            ), patch('core_faucet.solve_work', side_effect=solve), patch(
                'core_faucet.request', side_effect=[(code, json.dumps(data).encode()) for code, data in replies]
            ) as request:
                with self.assertRaisesRegex(TimeoutError, 'expired'):
                    core_faucet.claim(self.address, root, 12345, True)
                self.assertEqual([call.args[1] for call in request.call_args_list], ['GET', 'GET'])
                self.assertFalse((Path(root) / 'funding-claim-ledger.json').exists())

    def test_single_claim_and_broadcast_ledger(self):
        with tempfile.TemporaryDirectory() as root:
            result=self.run_claim(root,self.replies())
            self.assertEqual(result['txid'],'d'*64)
            self.assertEqual([method for method,_,_ in self.calls],['GET','GET','POST','GET'])
            ledger=Path(root)/'funding-claim-ledger.json'
            self.assertEqual(json.loads(ledger.read_text())['status'],'broadcast')
            with patch('core_faucet.TorHTTPS') as client,self.assertRaisesRegex(RuntimeError,'already attempted'):
                core_faucet.claim(self.address,root,12345,True)
            client.assert_not_called()

    def test_post_transport_failure_preserves_uncertainty_without_retry(self):
        with tempfile.TemporaryDirectory() as root:
            replies=self.replies()[:2]+[ConnectionError('closed')]
            with self.assertRaises(ConnectionError):self.run_claim(root,replies)
            state=json.loads((Path(root)/'funding-claim-ledger.json').read_text())
            self.assertEqual(state['status'],'outcome-uncertain')
            self.assertEqual(sum(method=='POST' for method,_,_ in self.calls),1)

    def test_explicit_ledger_blocks_claim_without_transport(self):
        with tempfile.TemporaryDirectory() as root:
            ledger=Path(root)/'retained-ledger.json';ledger.write_text('uncertain prior attempt')
            with patch_environment({'CORE_FAUCET_LEDGER':str(ledger)}),patch('core_faucet.TorHTTPS') as client:
                with self.assertRaisesRegex(RuntimeError,'already attempted'):
                    core_faucet.claim(self.address,root,12345,True)
            client.assert_not_called()
            self.assertEqual(ledger.read_text(),'uncertain prior attempt')

    def test_exclusive_ledger_race_preserves_other_attempt(self):
        with tempfile.TemporaryDirectory() as root:
            ledger=Path(root)/'funding-claim-ledger.json'
            original=Path.open
            def raced(path,mode='r',*args,**kwargs):
                if path==ledger and mode=='x':
                    with original(path,'w') as stream:stream.write('other attempt')
                return original(path,mode,*args,**kwargs)
            with patch.object(Path,'open',raced),self.assertRaises(FileExistsError):
                self.run_claim(root,self.replies())
            self.assertEqual(ledger.read_text(),'other attempt')
            self.assertFalse(any(method=='POST' for method,_,_ in self.calls))

    def test_server_error_scrubs_address_and_hex(self):
        value=core_faucet.sanitized_error(dict(code='REFUSED',message=self.address+' '+('f'*64)+' '+('x'*500),body='private'))
        self.assertLessEqual(len(value),400)
        self.assertIn('REFUSED',value)
        self.assertNotIn(self.address,value)
        self.assertNotIn('f'*64,value)
        self.assertNotIn('private',value)

    @unittest.skipUnless(os.environ.get('CORE_FAUCET_TEST_POW')=='1', 'Explicit local Node/PoW check; native acceptance executes real work')
    def test_bounded_local_pow(self):
        proof=core_faucet.solve_work(dict(seed='0'*32,difficulty=0))
        self.assertEqual(proof['workers'],2)
        self.assertRegex(proof['nonce'],r'^\d{1,15}$')

class TransportTest(unittest.TestCase):
    def test_real_unavailable_proxy(self):
        self.assertTrue(verify_unavailable_proxy())

    def test_proxy_failure_never_connects_to_destination(self):
        with patch('core_faucet.socket.create_connection',side_effect=ConnectionRefusedError) as connect:
            client=TorHTTPS(FAUCET,12345)
            with self.assertRaises(ConnectionRefusedError):client.request('GET','/api/pow/challenge')
            client.close()
            connect.assert_called_once_with(('127.0.0.1',12345),timeout=30)

    def test_proxy_rejection_closes_socket_without_fallback(self):
        class Rejected:
            closed=False
            def sendall(self,data):pass
            def recv(self,size):return b'\x05\xff'
            def close(self):self.closed=True
        sock=Rejected()
        with patch('core_faucet.socket.create_connection',return_value=sock) as connect:
            client=TorHTTPS(FAUCET,12345)
            with self.assertRaisesRegex(ConnectionError,'direct fallback forbidden'):client.connect()
            client.close()
            connect.assert_called_once_with(('127.0.0.1',12345),timeout=30)
        self.assertTrue(sock.closed)

    def test_unrelated_setup_hosts_and_ports_rejected(self):
        for host,port in [('check.torproject.org',12345),('example.invalid',12345),(FAUCET,0),(FAUCET,65536)]:
            with self.subTest(host=host,port=port),self.assertRaises(ValueError):TorHTTPS(host,port)


class BundleTest(unittest.TestCase):
    def test_verified_cache_avoids_download_and_preserves_file(self):
        with tempfile.TemporaryDirectory() as directory:
            cache=Path(directory)/'cache';cache.write_bytes(b'public bundle')
            with patch('core_faucet.BUNDLE_SHA256',hashlib.sha256(cache.read_bytes()).hexdigest()),patch('core_faucet.urllib.request.urlopen') as download:
                archive,total=bundle_archive(directory,cache)
            self.assertEqual(archive,cache);self.assertEqual(total,0)
            self.assertEqual(cache.read_bytes(),b'public bundle');download.assert_not_called()

    def test_invalid_cache_is_preserved_without_fallback(self):
        with tempfile.TemporaryDirectory() as directory:
            cache=Path(directory)/'cache';cache.write_bytes(b'corrupt')
            with patch('core_faucet.urllib.request.urlopen') as download:
                with self.assertRaisesRegex(ValueError,'digest mismatch'):bundle_archive(directory,cache)
            self.assertEqual(cache.read_bytes(),b'corrupt');download.assert_not_called()

    def test_default_download_validates_and_counts_bytes(self):
        with tempfile.TemporaryDirectory() as directory:
            data=b'public bundle'
            with patch('core_faucet.BUNDLE_SHA256',hashlib.sha256(data).hexdigest()),patch('core_faucet.urllib.request.urlopen',return_value=io.BytesIO(data)) as download:
                archive,total=bundle_archive(directory)
            self.assertEqual(archive.read_bytes(),data);self.assertEqual(total,len(data));download.assert_called_once()

    def test_failed_download_removes_partial_archive(self):
        with tempfile.TemporaryDirectory() as directory:
            with patch('core_faucet.urllib.request.urlopen',return_value=io.BytesIO(b'corrupt')):
                with self.assertRaisesRegex(ValueError,'digest mismatch'):bundle_archive(directory)
            self.assertFalse((Path(directory)/'faucet-tor.tar.gz').exists())

    def test_total_deadline_removes_partial_archive(self):
        with tempfile.TemporaryDirectory() as directory:
            with patch('core_faucet.urllib.request.urlopen',return_value=io.BytesIO(b'bytes')),patch('core_faucet.time.monotonic',side_effect=[0,0,181]):
                with self.assertRaisesRegex(TimeoutError,'time budget'):bundle_archive(directory)
            self.assertFalse((Path(directory)/'faucet-tor.tar.gz').exists())

    def test_missing_cache_never_downloads(self):
        with tempfile.TemporaryDirectory() as directory,patch('core_faucet.urllib.request.urlopen') as download:
            with self.assertRaisesRegex(ValueError,'regular file'):bundle_archive(directory,Path(directory)/'missing')
            download.assert_not_called()

if __name__=='__main__':unittest.main()
