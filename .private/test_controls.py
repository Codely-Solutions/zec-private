import contextlib, hashlib, importlib.util, json, os, tempfile, unittest
from pathlib import Path
import shutil
import re
from urllib.parse import parse_qs, unquote, urlsplit

spec=importlib.util.spec_from_file_location('forkcheck',Path(__file__).with_name('check.py'))
checks=importlib.util.module_from_spec(spec);spec.loader.exec_module(checks)

@contextlib.contextmanager
def fixture_directory():
    # The native guard scans its output while the child runs. Leave task-owned
    # fixture deletion to its final cleanup, avoiding a scan/delete race.
    guarded=os.environ.get('CODEX_GUARD_OUTPUT')
    if guarded:
        yield tempfile.mkdtemp(prefix='controls-',dir=guarded)
    else:
        with tempfile.TemporaryDirectory() as temp:
            yield temp

class ControlsTest(unittest.TestCase):
    def test_unfunded_quote_failure_keeps_provider_content_out_of_logs(self):
        from unittest.mock import patch
        import live_near

        with patch.dict(os.environ, PRIVATE_TOR_SOCKS='127.0.0.1:9050'), \
                patch.object(live_near.subprocess, 'run') as run, patch.object(live_near.time, 'sleep'):
            run.return_value.returncode = 0
            for status, payload in (
                (400, b'{"message":"short id 42"}'), (422, b'{"error":"short id 42"}'),
                (503, b'<title>short id 42</title>'), (429, b'short id 42\nsecond line'),
                (403, b'["short id 42"]'), (302, b'{"http_error":"short id 42"}'),
            ):
                with self.subTest(status=status):
                    run.reset_mock()
                    run.return_value.stdout = payload + b'\n' + str(status).encode()
                    with self.assertRaises(RuntimeError) as rejected:
                        live_near.quote('EXACT_INPUT', False, dry=False)
                    self.assertEqual(str(rejected.exception), f'Unauthenticated EXACT_INPUT quote failed: HTTP {status}')
                    self.assertEqual(run.call_count, 3 if status in (429, 503) else 1)
            run.return_value.stdout = b'not json\n200'
            with self.assertRaisesRegex(RuntimeError, '^Invalid NEAR response$'):
                live_near.quote('EXACT_INPUT', False)

    def test_unfunded_contract_rejects_unsupported_funding_terms(self):
        from unittest.mock import patch
        import live_near

        def simulate(echo_changes, quote_changes):
            def reply(path, request):
                self.assertEqual('/v0/quote', path)
                details = dict(depositAddress='synthetic', amountIn=request['amount'], amountInFormatted='1.00000000',
                               amountInUsd='50', amountOutUsd='49.5', minAmountIn=request['amount'],
                               amountOut='100001', amountOutFormatted='0.00100001', minAmountOut='99000',
                               deadline=request['deadline'])
                return 200, {'timestamp': '2026-01-01T00:00:00Z',
                             'quoteRequest': request | echo_changes, 'quote': details | quote_changes}
            with patch.object(live_near, 'request', reply):
                live_near.quote('EXACT_INPUT', False, dry=False)

        simulate({}, {})
        simulate({'depositMode': 'SIMPLE'}, {})
        simulate({'depositType': None, 'refundType': None, 'recipientType': None}, {'depositMemo': None})
        for echo, details in [
            ({'slippageTolerance': 101}, {}), ({'originAsset': 'other'}, {}), ({'destinationAsset': 'other'}, {}),
            ({'amount': '100_000_000'}, {}), ({'amount': 100000000}, {}),
            ({}, {'amountIn': '100_000_000'}), ({}, {'amountIn': 100000000}),
            ({}, {'amountInFormatted': '1.0_0'}), ({}, {'amountInFormatted': 1}),
            ({}, {'minAmountOut': '98999'}), ({}, {'minAmountOut': '100002'}),
            ({'amount': '2'}, {}), ({}, {'amountIn': '2'}), ({}, {'amountInFormatted': '1.00000001'}),
            ({}, {'amountIn': 'private-tag'}), ({}, {'deadline': '2000-01-01T00:00:00Z'}),
            ({'deadline': '2000-01-01T00:00:00Z'}, {}), ({}, {'deadline': 'private-tag'}),
            ({}, {'amountInUsd': 'synthetic'}), ({}, {'amountOutUsd': 49.5}), ({}, {'minAmountIn': None}),
            ({'depositMode': 'MEMO'}, {}), ({}, {'depositMemo': 'private-tag'}),
            ({'appFees': [{'recipient': 'synthetic', 'fee': 5}]}, {}), ({'dry': True}, {}),
            ({'depositType': 'INTENTS'}, {}), ({'refundType': 'OTHER'}, {}), ({'recipientType': 'INTENTS'}, {}),
        ]:
            with self.subTest(fields=list(echo) + list(details)), self.assertRaises(RuntimeError) as rejection:
                simulate(echo, details)
            self.assertNotIn('private-tag', str(rejection.exception))

    def test_new_outgoing_quotes_need_six_minutes_on_every_deadline(self):
        import datetime
        import live_near
        now = datetime.datetime(2026, 12, 31, 23, 59, tzinfo=datetime.timezone.utc)

        def check(mode, index, seconds):
            rows = [dict(deadline=(now + datetime.timedelta(hours=2)).isoformat()) for _ in range(3)]
            rows[0].update(swapType=mode, depositType='ORIGIN_CHAIN', refundType='ORIGIN_CHAIN',
                           recipientType='DESTINATION_CHAIN')
            rows[index]['deadline'] = (now + datetime.timedelta(seconds=seconds)).isoformat()
            live_near.require_funding_terms(*rows, now=now)

        for index in range(3):
            for mode in ('EXACT_INPUT', 'EXACT_OUTPUT'):
                for seconds in (300, 360):
                    with self.subTest(mode=mode, index=index, seconds=seconds), self.assertRaises(RuntimeError):
                        check(mode, index, seconds)
                check(mode, index, 361)
            check('FLEX_INPUT', index, 1)
            with self.assertRaises(RuntimeError):
                check('FLEX_INPUT', index, 0)

    def test_quote_status_belongs_to_same_deposit_and_exact_output_checks_the_received_side(self):
        import live_near
        past = '2025-01-01T00:00:00Z'
        echo = dict(deadline=past, swapType='EXACT_OUTPUT', amount='100000', originAsset='zec', destinationAsset='btc',
                    recipient='receiver', refundTo='sender', slippageTolerance=100, dry=False, appFees=[])
        details = dict(deadline=past, amountInUsd='1', amountOutUsd='0.99', minAmountOut='100000',
                       amountOut='100000', amountOutFormatted='0.001', depositAddress='synthetic',
                       amountIn='100001', amountInFormatted='0.00100001', minAmountIn='99000')
        original = dict(timestamp=past, quoteRequest=echo, quote=details)
        def check(timestamp=past, updated=past, request=echo, **changes):
            status = dict(timestamp=timestamp, quoteRequest=request, quote=details | changes)
            live_near.require_pending_status(original, dict(status='PENDING_DEPOSIT', updatedAt=updated, quoteResponse=status))
        check()
        check(timestamp='2025-01-01T00:00:00.123456789-18:00')
        for zone in ('+00:60', '+18:01', '-19:00'):
            with self.subTest(zone=zone), self.assertRaises(RuntimeError):
                check(timestamp='2025-01-01T00:00:00'+zone)
        flex = echo | dict(swapType='FLEX_INPUT', amount='100001')
        flexible = details | dict(minAmountOut='99000', minAmountIn='100001')
        live_near.require_quote_terms(flex, flex, flexible)
        with self.assertRaises(RuntimeError):
            live_near.require_quote_terms(flex, flex, flexible | dict(minAmountIn='100002'))
        for change in (dict(depositAddress='other'), dict(amountOut='100001'), dict(amountOutFormatted='0.01'),
                       dict(minAmountIn='98999'), dict(minAmountIn='100002'), dict(minAmountOut=None),
                       dict(amountInUsd=None), dict(amountOutUsd='invalid'), dict(timestamp=None), dict(updated=0),
                       dict(deadline='2025-01-01'), dict(request=echo | dict(deadline=None))):
            with self.subTest(field=list(change)), self.assertRaises(RuntimeError):
                check(**change)

    def test_active_repository_references_follow_transfer(self):
        legacy='Sammy'+'-Lastre/zec-private'
        root=checks.ROOT
        paths=[root/'README.md',root/'.private/release-notes.json']
        for directory in ('.github', *(p.relative_to(root) for p in root.glob('*/src'))):
            paths.extend(p for p in (root/directory).rglob('*')
                         if p.is_file() and p.suffix in ('.kt','.md','.yml','.yaml'))
        paths.extend((root/'docs'/name) for name in ('obtainium.json','WALLET-GUIDE.md'))
        paths.extend((root/'.private').glob('*.py'))
        for path in paths:
            with self.subTest(path=path.relative_to(root).as_posix()):
                self.assertNotIn(legacy,path.read_text())

    def test_wallet_guide_links_have_destination_headings(self):
        guide = (checks.ROOT / 'docs/WALLET-GUIDE.md').read_text(encoding='utf-8')
        anchors = {title.lower().replace(' ', '-') for title in re.findall(r'^#+ (.+)$', guide, re.M)}
        links = set()
        for path in checks.ROOT.glob('*/src/main/**/*.kt'):
            for link in re.findall(r'WALLET-GUIDE[.]md#([a-z0-9-]+)', path.read_text(encoding='utf-8')):
                self.assertIn(link, anchors, str(path))
                links.add(link)
        self.assertTrue({'crosspay', 'ironwood-migration', 'incoming-swaps', 'automatic-updates'} <= links)

    def test_obtainium_import_is_valid_and_selects_only_production_apk(self):
        config=json.loads((checks.ROOT/'docs/obtainium.json').read_text())
        settings=json.loads(config['additionalSettings'])
        self.assertEqual('com.personal.zecprivate.foss',config['id'])
        self.assertEqual('https://github.com/Codely-Solutions/zec-private',config['url'])
        for key in ('includePrereleases','includeDrafts','fallbackToOlderReleases','trackOnly'):
            self.assertIs(settings[key],False)
        pattern=re.compile(settings['apkFilterRegEx'])
        self.assertIsNotNone(pattern.fullmatch('zec-private-latest.apk'))
        for name in ('TESTNET_UPGRADE_FIXTURE.zip','app-x86_64.apk','latest.apk',
                     'zec-private-latestXapk','zec-private-latest.apk.bak'):
            self.assertIsNone(pattern.fullmatch(name))
        for document in ('README.md','docs/WALLET-GUIDE.md'):
            with self.subTest(document=document):
                guide=(checks.ROOT/document).read_text()
                link=re.search(r'\[Add ZEC Private to Obtainium\]\((https://[^)]+)\)',guide).group(1)
                uri=parse_qs(urlsplit(link).query)['r'][0]
                prefix='obtainium://app/'
                self.assertTrue(uri.startswith(prefix))
                self.assertEqual(config,json.loads(unquote(uri[len(prefix):])))

    def test_fork_and_upstream_grants_ship_together(self):
        data=(checks.ROOT/'LICENSE').read_bytes().replace(b'\r\n',b'\n')
        self.assertLessEqual(len(data),8192)
        self.assertEqual(hashlib.sha256(data).hexdigest(),
                         '3527e925cc4c53171a8f6b071c75ba9c551c86ddecc3962f438d5ba7c659b4c0')
        upstream=data.split(b'Upstream Zodl Android notice\n\n',1)[1]
        self.assertEqual(hashlib.sha256(upstream).hexdigest(),
                         '6424401cbd59db0b23d10c29ffbc56d0061460178d3661cfb2ac55d6c9434fd3')
        self.assertEqual(data,(checks.ROOT/'app/src/main/assets/UPSTREAM-LICENSE.txt').read_bytes().replace(
            b'\r\n',b'\n'))

    def test_current_source(self):
        self.assertEqual([],checks.check())

    def test_fee_and_auth_regressions_block(self):
        # Copy only static-check inputs; never touch real release state or keys.
        with fixture_directory() as temp:
            root=Path(temp)
            for relative in ['ui-lib/src/main','app/src','gradle.properties','LICENSE',
                             'settings.gradle.kts','app/build.gradle.kts','ui-lib/build.gradle.kts',
                             '.private/excluded-features.json', '.private/branding-policy.json']:
                source=checks.ROOT/relative
                target=root/relative
                target.parent.mkdir(parents=True,exist_ok=True)
                if source.is_dir(): shutil.copytree(source,target)
                else: shutil.copy2(source,target)
            p=root/checks.COMMON/'datasource/NearSwapDataSource.kt'
            original=p.read_text()
            p.write_text(original.replace('appFees = emptyList()','appFees = listOf(AppFee("regression", 67))'))
            self.assertTrue(checks.check(root))
            p.write_text(original)
            p=root/checks.COMMON/'provider/NearApiProvider.kt'
            p.write_text(p.read_text()+'\n// Authorization: Bearer regression\n')
            self.assertTrue(checks.check(root))
            p.write_text(p.read_text().replace('// Authorization: Bearer regression',''))
            from test_quote_rendering_regression import malformed_fee
            p=root/checks.FEE_RESOURCE
            original=p.read_bytes()
            broken=malformed_fee(original)
            self.assertIn(b'0.25% platform fee',broken)
            decoy=b'<!--0.25%% included in quote-->'
            p.write_bytes(broken+decoy)
            self.assertIn('Platform fee must be included and Android-format safe',checks.check(root))
            for invalid in (broken+decoy,original+decoy,original.replace(b'private_provider_costs_included',b'other')):
                with self.assertRaises(RuntimeError):
                    malformed_fee(invalid)

    def test_excluded_integrations_cannot_return(self):
        from check_exclusions import check
        with fixture_directory() as temp:
            root=Path(temp)
            for relative in ['app/build.gradle.kts','ui-lib/build.gradle.kts','settings.gradle.kts',
                             '.private/excluded-features.json', '.private/branding-policy.json']:
                target=root/relative
                target.parent.mkdir(parents=True,exist_ok=True)
                shutil.copy2(checks.ROOT/relative,target)
            self.assertEqual([],check(root))
            settings=root/'settings.gradle.kts'
            original=settings.read_text()
            settings.write_text(original+'\ninclude("feature-voting")\n')
            self.assertTrue(check(root))
            settings.write_text(original)
            source=root/'app/src/main/Reintroduced.kt'
            source.parent.mkdir(parents=True)
            source.write_text('import com.flexa.core.Flexa\n')
            self.assertTrue(check(root))

if __name__=='__main__': unittest.main()
