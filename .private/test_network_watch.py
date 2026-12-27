import base64
import subprocess
import unittest
from unittest.mock import patch
from xml.etree.ElementTree import fromstring
from urllib.error import HTTPError

import network_watch as watch


class NetworkWatch(unittest.TestCase):
    def test_chain_failure_is_partial_and_does_not_echo_untrusted_errors(self):
        with patch.object(watch.subprocess, 'run') as run:
            run.return_value = subprocess.CompletedProcess([], 1, b'', b'chain explorer-tip 429\n')
            result = watch.check(watch.chain)
            self.assertEqual(result, dict(unavailable='chain probe', stage='explorer-tip', status_code=429))
            self.assertEqual(watch.coverage(dict(chain=result, triage={})), ('partial', ['chain']))
            run.return_value = subprocess.CompletedProcess([], 1, b'', b'chain light-block 0')
            self.assertIsNone(watch.chain()['status_code'])
            run.return_value = subprocess.CompletedProcess([], 1, b'', b'chain explorer-tip 500\nremote body')
            self.assertEqual(watch.check(watch.chain), dict(unavailable='CalledProcessError', status_code=None))

    def test_activation_requires_both_tips_and_branch(self):
        data = dict(light_tip=3685001, other_tip=3685000, branch='42e13092',
                    hash='a' * 64, other_hash='a' * 64, height=3685000)
        self.assertEqual(watch.chain_status(data), 'awaiting successor')
        data['other_tip'] += 1
        self.assertEqual(watch.chain_status(data), 'confirmed')
        for field, value in [('height', 3684999), ('branch', '77190ad9'), ('other_hash', 'b' * 64)]:
            self.assertNotEqual(watch.chain_status({**data, field: value}), 'confirmed')
        data.update(other_tip=3684999, height=3684999)
        self.assertEqual(watch.chain_status(data), 'pending')

    def test_metadata(self):
        xml = fromstring('<metadata><versioning><versions><version>8.1.0-SNAPSHOT</version>'
                         '<version>8.2.1-SNAPSHOT</version><version>8.10.0-SNAPSHOT</version>'
                         '<version>8.3.0-rc1</version></versions></versioning></metadata>')
        self.assertEqual(watch.lines(xml, '8.2.1-20261216.001043-1'), ['8.10.0', '8.2.1'])
        with patch.object(watch, 'metadata', return_value=xml):
            self.assertIn('8.3.0-rc1', watch.central())

    def test_timestamp_pair(self):
        build = '8.2.1-20261216.001043-1'
        def xml(pom):
            nodes = ''.join(f'<snapshotVersion><extension>{ext}</extension><value>{v}</value>'
                            '</snapshotVersion>' for ext, v in [('aar', build), ('pom', pom)])
            return fromstring(f'<metadata><versioning><snapshotVersions>{nodes}'
                              '</snapshotVersions></versioning></metadata>')
        self.assertEqual(watch.resolve(xml(build), '8.2.1'), build)
        with self.assertRaises(ValueError):
            watch.resolve(xml(build + '1'), '8.2.1')

    def test_probe(self):
        with patch.object(watch, 'read', return_value=True) as probe:
            self.assertEqual(watch.pair(watch.SDK_REPOSITORY, 'module', '8.2.1'), '8.2.1')
            self.assertEqual([x.args[0][-4:] for x in probe.call_args_list], ['.pom', '.aar'])
            for status in (404, 429):
                probe.side_effect = HTTPError('', status, '', {}, None)
                observed = watch.check(watch.pair, watch.SDK_REPOSITORY, 'module', '8.2.1')
                self.assertEqual(observed if status == 404 else observed['status_code'],
                                 'missing' if status == 404 else 429)

    def test_snapshot_requires_slipstream(self):
        key = 'snapshot 9.0.0'
        modules = dict.fromkeys(watch.SDK_ARTIFACTS, '9.0.0-20261218.175159-1')
        modules.pop('zcash-android-sdk-slipstream', None)
        self.assertEqual(watch.evaluate({key: modules}, '6.0.0')[key], 'incomplete coverage')
        modules['zcash-android-sdk-slipstream'] = 'missing'
        self.assertIn('missing', watch.evaluate({key: modules}, '6.0.0')[key])

    def test_candidate_evidence(self):
        pin = '8.2.1-20261216.001043-1'
        key = 'snapshot 8.3.0'
        modules = dict.fromkeys(watch.SDK_ARTIFACTS, '8.3.0-20261208.143434-1')
        self.assertEqual(watch.evaluate({key: modules}, pin)[key], 'older build')
        modules[watch.SDK_ARTIFACTS[0]] = pin
        self.assertIn('inconsistent', watch.evaluate({key: modules}, pin)[key])
        modules.pop(watch.SDK_ARTIFACTS[0])
        self.assertIn('incomplete', watch.evaluate({key: modules}, pin)[key])

    def test_stable_before_app_adoption(self):
        self.assertEqual(watch.newest(['8.2.1', '8.11.1', '8.12.0-rc1', '8.3.0']), '8.11.1')

    def test_coverage(self):
        report = {k: {'unavailable': 'timeout'} for k in (*watch.REPOS, 'chain', 'central', 'snapshots', 'stable')}
        report['triage'] = {}
        self.assertEqual(watch.coverage(report)[0], 'unavailable')
        report['chain'] = {'status': 'pending'}
        self.assertEqual(watch.coverage(report)[0], 'partial')
        self.assertEqual(watch.coverage({'triage': {}}), ('complete', []))

    def test_stable_recovers_the_same_commit_on_raw_service_failure(self):
        tag, sha = '3.24.0-4530', 'f' * 40
        raw = b'ZCASH_SDK_VERSION=9.1.0-SNAPSHOT\n'
        file = dict(type='file', path='gradle.properties', size=len(raw), encoding='base64',
                    content=base64.encodebytes(raw).decode())
        for status, change, ok in [(503, {}, True), (502, {'size': 1}, False),
                                   (504, {'content': '!'}, False), (503, {'path': 'other'}, False),
                                   (503, {'size': watch.LIMIT + 1}, False), (404, {}, False),
                                   (429, {}, False)]:
            responses = [dict(tag_name=tag), dict(sha=sha), {**file, **change}]
            with self.subTest(status=status, change=change), patch.object(
                    watch, 'api', side_effect=responses) as api, patch.object(
                    watch, 'read', side_effect=HTTPError('', status, '', {}, None)):
                result = watch.check(watch.stable_target)
                if ok:
                    self.assertEqual(result, dict(tag=tag, sha=sha, sdk='9.1.0-SNAPSHOT'))
                else:
                    self.assertIn('unavailable', result)
                if status in (404, 429):
                    self.assertEqual(api.call_count, 2)
                else:
                    api.assert_called_with(f'{watch.APP}/contents/gradle.properties?ref={sha}')

    def test_properties(self):
        props = 'ZCASH_SDK_VERSION=8.2.1-SNAPSHOT\n'
        self.assertEqual(watch.sdk(props), '8.2.1-SNAPSHOT')
        with self.assertRaises(ValueError):
            watch.sdk(props * 2)


if __name__ == '__main__':
    unittest.main()
