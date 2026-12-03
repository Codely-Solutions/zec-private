"""Identity, reference, run-state and dry-run cleanup safeguards."""
import base64
import hashlib
import io
import json
import subprocess
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch
import actions_artifact_cleanup as cleanup

CANDIDATE = dict(id=10, name='validated-unsigned-apk', size_in_bytes=123,
                 digest='sha256:' + 'a' * 64, run_id=20, head_sha='b' * 40, reason='accepted replacement')


class CleanupTests(unittest.TestCase):
    def setUp(self):
        self.live = {key: CANDIDATE[key] for key in ('id', 'name', 'size_in_bytes', 'digest')}
        self.live['workflow_run'] = dict(id=20, head_sha='b' * 40)
        self.run = dict(id=20, head_sha='b' * 40, status='completed')

    def test_exact_identity_and_completed_run_required(self):
        cleanup.validate_candidate(CANDIDATE, self.live, self.run)
        for field in ('id', 'name', 'size_in_bytes', 'digest'):
            with self.subTest(field=field), self.assertRaises(ValueError):
                cleanup.validate_candidate(CANDIDATE, dict(self.live, **{field: 'changed'}), self.run)
        with self.assertRaisesRegex(ValueError, 'active'):
            cleanup.validate_candidate(CANDIDATE, self.live, dict(self.run, status='in_progress'))

    def test_nested_current_references_protect_every_identity(self):
        for value in (10, '20', 'b' * 40, 'sha256:' + 'a' * 64):
            self.assertTrue(cleanup.referenced({'nested': [{'input': value}]}, CANDIDATE))
        self.assertFalse(cleanup.referenced({'id': 999}, CANDIDATE))

    def test_collects_tracked_nested_evidence_without_explicit_paths(self):
        with tempfile.TemporaryDirectory() as scratch:
            root = Path(scratch)
            subtree = root / '.private' / 'release-evidence'
            subtree.mkdir(parents=True)
            evidence = subtree / 'release.json'
            evidence.write_bytes(b'{"archive":{"artifact_id":10}}')
            subprocess.run(['git', 'init', '-q', str(root)], check=True, timeout=30)
            subprocess.run(['git', 'add', '.private'], cwd=root, check=True, timeout=30)
            found = cleanup.reference_snapshot(root, [])
            self.assertTrue(cleanup.referenced(found['.private/release-evidence/release.json'][1], CANDIDATE))
            evidence.unlink()
            with self.assertRaisesRegex(ValueError, 'missing'):
                cleanup.reference_snapshot(root, [])

    def test_live_inventory_includes_references_absent_from_checkout(self):
        head, tree, blob = 'a' * 40, 'b' * 40, 'c' * 40
        data = b'{"original_artifact":10}'
        name = '.private/release-evidence/remote-only.json'
        prefix = 'repos/owner/repo'
        routes = {
            prefix: {'default_branch': 'main'},
            f'{prefix}/commits/main': {'sha': head, 'commit': {'tree': {'sha': tree}}},
            f'{prefix}/git/trees/{tree}?recursive=1': {
                'sha': tree, 'truncated': False, 'tree': [
                    dict(path=name, mode='100644', type='blob', sha=blob, size=len(data)),
                ],
            },
            f'{prefix}/git/blobs/{blob}': {
                'sha': blob, 'encoding': 'base64', 'content': base64.b64encode(data).decode('ascii'),
            },
        }
        revision, found = cleanup.live_references(routes.__getitem__, 'owner/repo', ['.private/local-only.json'])
        self.assertEqual(revision, head)
        self.assertTrue(cleanup.referenced(found[name], CANDIDATE))
        routes[f'{prefix}/git/trees/{tree}?recursive=1']['truncated'] = True
        with self.assertRaisesRegex(ValueError, 'Incomplete'):
            cleanup.live_references(routes.__getitem__, 'owner/repo', [])

    def test_default_dry_run_never_deletes(self):
        calls = []
        def api(path, method='GET'):
            calls.append((path, method))
            return self.live if '/artifacts/' in path else self.run
        manifest = dict(repository='owner/repo', references=['.private/current.json'], candidates=[CANDIDATE])
        with patch.object(cleanup.subprocess, 'check_output', return_value='https://github.com/owner/repo.git'), \
             patch.object(cleanup, 'reference_snapshot', return_value={'current': ('hash', {})}), \
             patch.object(cleanup, 'live_references', return_value=('head', {'current': {}})), \
             patch.object(cleanup, 'require_idle'), \
             patch.object(cleanup, 'live_publication_references', return_value={}):
            receipt = cleanup.cleanup(manifest, Path('.'), api=api)
        self.assertEqual(receipt['items'][0]['result'], 'would-delete')
        self.assertEqual(receipt['deleted_bytes'], 0)
        self.assertFalse(any(method == 'DELETE' for _, method in calls))

    def test_active_consumer_blocks_cleanup(self):
        with self.assertRaisesRegex(ValueError, 'active'):
            cleanup.require_idle(lambda _: {'workflow_runs': [dict(status='queued')]}, 'owner/repo')

    def test_reference_race_preserves_candidate_before_delete(self):
        calls = []
        def api(path, method='GET'):
            calls.append(method)
            return self.live if '/artifacts/' in path else self.run
        manifest = dict(repository='owner/repo', references=['.private/current.json'], candidates=[CANDIDATE])
        with patch.object(cleanup.subprocess, 'check_output', return_value='https://github.com/owner/repo.git'), \
             patch.object(cleanup, 'reference_snapshot', return_value={'current': ('hash', {})}), \
             patch.object(cleanup, 'live_references', side_effect=[('old', {}), ('new', {})]), \
             patch.object(cleanup, 'require_idle'), \
             patch.object(cleanup, 'live_publication_references', return_value={}):
            receipt = cleanup.cleanup(manifest, Path('.'), execute=True, api=api)
        self.assertEqual(receipt['items'][0]['result'], 'preserved')
        self.assertIn('changed', receipt['items'][0]['reason'])
        self.assertNotIn('DELETE', calls)

    def test_live_publisher_proof_preserves_an_original_from_a_different_run(self):
        content = io.BytesIO()
        with zipfile.ZipFile(content, 'w') as archive:
            archive.writestr('release-attestation.json', json.dumps({
                'production_artifact': {key: CANDIDATE[key] for key in ('id', 'digest', 'size_in_bytes')},
                'publisher': {'run': '30', 'attempt': '1'}, 'controller_sha': 'c' * 40,
                'source_sha': 'd' * 40, 'release_tag': 'v3.19.0-private.39', 'versionCode': 3234042,
            }))
        raw = content.getvalue()
        prefix = 'repos/owner/repo'
        def at(minute):
            return f'2026-12-03T10:{minute:02}:00Z'

        publisher = dict(id=30, head_sha='c' * 40, head_branch='main', status='completed',
                         head_repository={'full_name': 'owner/repo'}, event='workflow_dispatch',
                         path='.github/workflows/build-release.yml', run_attempt=1, run_started_at=at(0))
        proof = dict(id=31, name='release-attestation-1-3234042-v3.19.0-private.39',
                     size_in_bytes=len(raw), expired=False, created_at=at(5),
                     digest='sha256:' + hashlib.sha256(raw).hexdigest(),
                     workflow_run=dict(id=30, head_sha=publisher['head_sha']))
        job = dict(id=32, name='publish', run_id=30, head_sha=publisher['head_sha'], run_attempt=1,
                   status='completed', conclusion='cancelled', started_at=at(1), completed_at=at(7), steps=[
                       dict(name='Sign and verify the validated APK', number=1, status='completed',
                            conclusion='success', started_at=at(2), completed_at=at(3)),
                       dict(name='Run actions/upload-artifact@fixture', number=2, status='completed',
                            conclusion='cancelled', started_at=at(4), completed_at=at(6)),
                   ])
        manifest = dict(repository='owner/repo', references=['.private/current.json'], candidates=[CANDIDATE])
        endpoints = {
            f'{prefix}/actions/artifacts/10': self.live,
            f'{prefix}/actions/runs/20': self.run,
            f'{prefix}/actions/runs/30': publisher,
            f'{prefix}/actions/runs/30/attempts/1': publisher,
            f'{prefix}/actions/runs/30/attempts/1/jobs?per_page=100&page=1': {'jobs': [job], 'total_count': 1},
            f'{prefix}/actions/artifacts?per_page=100&page=1': {'artifacts': [proof], 'total_count': 1},
        }
        writes = []
        def api(path, method='GET'):
            if method == 'DELETE':
                writes.append(path)
                return None
            return endpoints[path]

        with (
            patch.object(cleanup.subprocess, 'check_output', return_value='https://github.com/owner/repo.git'),
            patch.object(cleanup, 'reference_snapshot', return_value={'current': ('hash', {})}),
            patch.object(cleanup, 'live_references', return_value=('head', {})),
            patch.object(cleanup, 'require_idle'),
            patch.object(cleanup, 'gh_archive', return_value=raw),
        ):
            planned = cleanup.cleanup(manifest, Path('.'), execute=True, api=api)
            self.assertEqual(planned['items'][0]['result'], 'preserved')
            self.assertIn('publication attestation', planned['items'][0]['reason'])
            self.assertEqual(writes, [])

            job['steps'][1]['completed_at'] = at(4)
            unproven = cleanup.cleanup(manifest, Path('.'), execute=True, api=api)
            self.assertEqual(unproven['items'][0]['result'], 'preserved')
            self.assertIn('upload step', unproven['items'][0]['reason'])
            job['steps'][1]['completed_at'] = at(6)

            proof['digest'] = 'sha256:' + 'c' * 64
            unreadable = cleanup.cleanup(manifest, Path('.'), execute=True, api=api)
            self.assertEqual(unreadable['items'][0]['result'], 'preserved')
            self.assertIn('digest', unreadable['items'][0]['reason'])
            self.assertEqual(writes, [])

    def test_attestation_match_uses_the_exact_artifact_role(self):
        binding = {key: CANDIDATE[key] for key in ('id', 'digest', 'size_in_bytes')}
        proof = {'production_artifact': dict(binding, id=99), 'production_quotes': {'producer': binding},
                 'notes': CANDIDATE['id']}
        self.assertFalse(cleanup.publication_references_artifact(proof, CANDIDATE))
        self.assertTrue(cleanup.publication_references_artifact(
            proof, dict(CANDIDATE, name='isolated-ui-repro-apk')))
        proof['production_artifact'] = dict(binding, digest='different')
        with self.assertRaisesRegex(ValueError, 'different digest or size'):
            cleanup.publication_references_artifact(proof, CANDIDATE)

    def test_legacy_local_approval_protects_only_its_recorded_role_and_archive(self):
        quote = dict(CANDIDATE, name='isolated-ui-repro-apk')
        core = dict(CANDIDATE, name='core-testnet-candidate')
        quote_receipt = dict(artifact_id=10, workflow_run_id=20, archive_sha256='a' * 64)
        core_receipt = dict(artifact_id=10, workflow_run_id=20)
        self.assertTrue(cleanup.publication_references_artifact({'production_quotes': quote_receipt}, quote))
        self.assertFalse(cleanup.publication_references_artifact({'production_quotes': quote_receipt}, core))
        self.assertTrue(cleanup.publication_references_artifact({'core': core_receipt}, core))
        self.assertFalse(cleanup.publication_references_artifact({'core': core_receipt}, quote))
        with self.assertRaisesRegex(ValueError, 'different run'):
            cleanup.publication_references_artifact({'core': core_receipt}, dict(core, run_id=21))
        with self.assertRaisesRegex(ValueError, 'different digest'):
            cleanup.publication_references_artifact(
                {'production_quotes': quote_receipt}, dict(quote, digest='sha256:' + 'b' * 64))

    def test_funded_reuse_protects_current_upgrade_original_core(self):
        binding = {key: CANDIDATE[key] for key in ('id', 'digest', 'size_in_bytes')}
        candidate = dict(CANDIDATE, name='core-testnet-candidate')
        attestation = {'core': {'producer': dict(binding, id=99)},
                       'installed_upgrade': {'original_core': binding}}
        self.assertTrue(cleanup.publication_references_artifact(attestation, candidate))
        self.assertTrue(cleanup.publication_references_artifact({'core': {'original_core': binding}}, candidate))

    def test_attestation_arriving_between_checks_blocks_delete(self):
        calls = []
        def api(path, method='GET'):
            calls.append(method)
            return self.live if '/artifacts/' in path else self.run
        manifest = dict(repository='owner/repo', references=['.private/current.json'], candidates=[CANDIDATE])
        new_attestation = {31: ('digest', {'production_artifact': {'id': 10}})}
        with (
            patch.object(cleanup.subprocess, 'check_output', return_value='https://github.com/owner/repo.git'),
            patch.object(cleanup, 'reference_snapshot', return_value={'current': ('hash', {})}),
            patch.object(cleanup, 'live_references', return_value=('head', {})),
            patch.object(cleanup, 'require_idle'),
            patch.object(cleanup, 'live_publication_references', side_effect=[{}, new_attestation]),
        ):
            receipt = cleanup.cleanup(manifest, Path('.'), execute=True, api=api)
        self.assertEqual(receipt['items'][0]['result'], 'preserved')
        self.assertIn('attestations changed', receipt['items'][0]['reason'])
        self.assertNotIn('DELETE', calls)

    def test_exact_delete_receipt_records_only_confirmed_size(self):
        calls = []
        def api(path, method='GET'):
            calls.append((path, method))
            return self.live if '/artifacts/' in path else self.run
        manifest = dict(repository='owner/repo', references=['.private/current.json'], candidates=[CANDIDATE])
        with patch.object(cleanup.subprocess, 'check_output', return_value='https://github.com/owner/repo.git'), \
             patch.object(cleanup, 'reference_snapshot', return_value={'current': ('hash', {})}), \
             patch.object(cleanup, 'live_references', return_value=('head', {})), \
             patch.object(cleanup, 'require_idle'), \
             patch.object(cleanup, 'live_publication_references', return_value={}):
            receipt = cleanup.cleanup(manifest, Path('.'), execute=True, api=api)
        self.assertEqual(receipt['deleted_bytes'], 123)
        self.assertEqual([path for path, method in calls if method == 'DELETE'],
                         ['repos/owner/repo/actions/artifacts/10'])


if __name__ == '__main__':
    unittest.main()
