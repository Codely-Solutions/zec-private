"""Release display metadata checks; no signing, build or publication."""
import importlib.util
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_support import isolate_git, patch_environment
from unittest.mock import MagicMock, patch
from urllib.error import HTTPError

spec=importlib.util.spec_from_file_location('private_publish',Path(__file__).with_name('publish.py'))
publish=importlib.util.module_from_spec(spec)
with patch_environment({'GITHUB_REPOSITORY':'example/zec-private'}):
    spec.loader.exec_module(publish)
    import integrate_release
    import verify_public_release as public
    from integrate_release import state_commit


class PublishMetadataTest(unittest.TestCase):
    def test_public_metadata_matches_android_and_publisher(self):
        tag = 'v1.2.0-private.64'
        sha = hashlib.sha256(b'apk').hexdigest()
        sums = f'{sha}  {public.APK}\n'.encode()
        line = 'Android versionCode: 3234073'
        proof = dict(release_tag=tag, versionCode=3234073)
        evidence = dict(release_tag=tag, source_sha='b'*40, controller_sha='a'*40, apk_sha256=sha)
        release = dict(draft=False, prerelease=False, id=1, assets=[dict(name=public.APK), dict(name=public.CHECKSUM)])
        env = dict(VERIFY_RELEASE_TAG=tag, ATTESTATION_DIGEST='c'*64, RUNNER_TEMP='.',
                   ATTESTATION_CONTROLLER='a'*40, ANDROID_HOME='.')

        def verify(body, checksum):
            with (patch_environment(env),
                  patch.object(public, 'latest', return_value=(dict(release, body=body), 'test')),
                  patch.object(public, 'published_asset', side_effect=[b'apk', checksum]),
                  patch.object(public, 'read_attestation', return_value=evidence),
                  patch.object(public, 'gh', return_value={'object': {'type': 'commit'}}),
                  patch.object(public, 'release_tag_matches', return_value=True),
                  patch.object(public, 'unsigned_proof', return_value=(b'apk', proof, 1)),
                  patch.object(public, 'payload', return_value={}),
                  patch.object(public.tempfile, 'TemporaryDirectory', side_effect=RuntimeError('Reached APK checks'))):
                public.main()

        for ending in ('\r', '\n', '\r\n'):
            with self.subTest(ending=ending), self.assertRaisesRegex(RuntimeError, 'Reached APK checks'):
                verify('Notes'+ending+line+ending, sums)
        for body in (line+'\u2028More', line+'\n'+line, line+' '):
            with self.subTest(body=body), self.assertRaisesRegex(ValueError, 'metadata'):
                verify(body, sums)
        for bad in (sums.rstrip(), sums[:-1]+b'\r\n', b' '+sums):
            with self.subTest(checksum=bad), self.assertRaisesRegex(ValueError, 'checksum'):
                verify(line, bad)

    @patch_environment({'SIMULATION': 'true'})
    @patch.object(publish, 'Metadata')
    def test_upgrade_simulation_has_no_public_archive(self, factory):
        publish.check_unsigned_archive('23', dict(workflow_run_id='23'), 'a' * 40)
        factory.assert_not_called()

    @patch_environment({'SIMULATION': 'false'})
    @patch.object(publish, 'Metadata')
    def test_unsigned_archive_before_nonhosted_signing(self, factory):
        from release_metadata import MAX_PRODUCTION_ARCHIVE

        metadata = factory.return_value
        source = 'a' * 40
        value = dict(id=8, name='validated-unsigned-apk', expired=False, size_in_bytes=MAX_PRODUCTION_ARCHIVE,
                     workflow_run=dict(id=23, head_sha=source), digest='sha256:' + 'b' * 64)
        metadata.pages.return_value = [value]
        metadata.api.return_value = value
        args = '23', dict(workflow_run_id=23), source
        publish.check_unsigned_archive(*args)
        metadata.pages.assert_called_once_with('/actions/runs/23/artifacts', 'artifacts')
        metadata.api.assert_called_once_with('/actions/artifacts/8')
        value['size_in_bytes'] += 1
        with self.assertRaisesRegex(ValueError, 'exact trusted run'):
            publish.check_unsigned_archive(*args)
        metadata.pages.return_value = [value, value]
        with self.assertRaisesRegex(RuntimeError, 'one unsigned archive'):
            publish.check_unsigned_archive(*args)
        with self.assertRaisesRegex(RuntimeError, 'producer run'):
            publish.check_unsigned_archive('24', args[1], source)

    def test_publication_recovery_requires_original_ancestry_and_control_only_changes(self):
        candidate, original, controller = ('a' * 40, 'b' * 40, 'c' * 40)
        root = Path.cwd()
        with patch.object(integrate_release, 'verify_promotion_revision', return_value=True) as verify:
            self.assertEqual(integrate_release.integration_base(candidate, original, original, root), original)
            with patch.object(integrate_release.subprocess, 'check_output', side_effect=(
                    b'', b'', b'.private/reconcile_release.py\0.github/workflows/build-release.yml\0')):
                self.assertEqual(integrate_release.integration_base(candidate, controller, original, root), controller)
            with patch.object(integrate_release.subprocess, 'check_output', side_effect=(
                    b'', b'', b'gradle.properties\0')):
                with self.assertRaisesRegex(RuntimeError, 'outside publication recovery controls'):
                    integrate_release.integration_base(candidate, controller, original, root)
            verify.assert_called_with(candidate, original, root)

    def test_attestation_requires_exact_bytes(self):
        with tempfile.TemporaryDirectory() as scratch:
            path = Path(scratch) / 'release-attestation.json'
            data = b'{"release_tag":"v3.19.0-private.21"}'
            digest = hashlib.sha256(data).hexdigest()
            path.write_bytes(data)
            self.assertEqual(publish.read_attestation(path, digest), json.loads(data))
            path.write_bytes(data + b'\n')
            with self.assertRaisesRegex(RuntimeError, 'digest or size mismatch'):
                publish.read_attestation(path, digest)

    def test_git_fixture_ignores_caller_checkout_and_restores_it(self):
        isolate_git(self)
        with tempfile.TemporaryDirectory() as temp:
            caller = Path(temp) / 'caller'
            fixture = Path(temp) / 'fixture'
            subprocess.check_call(['git', 'init', '-q', str(caller)])
            config = caller / '.git' / 'config'
            original = config.read_bytes()
            paths = dict(GIT_CONFIG=str(config), GIT_DIR=str(caller / '.git'), GIT_WORK_TREE=str(caller),
                         GIT_INDEX_FILE=str(caller / '.git' / 'index'))
            with patch_environment(paths):
                scope = unittest.TestCase()
                try:
                    isolate_git(scope)
                    subprocess.check_call(['git', 'init', '-q', str(fixture)])
                    subprocess.check_call(['git', 'config', 'user.name', 'Fixture'], cwd=fixture)
                    self.assertEqual(config.read_bytes(), original)
                    (fixture / 'sample').write_text('fixture only')
                    subprocess.check_call(['git', 'add', 'sample'], cwd=fixture)
                    self.assertTrue((fixture / '.git' / 'index').is_file())
                    self.assertFalse((caller / '.git' / 'index').exists())
                finally:
                    scope.doCleanups()
                actual = subprocess.check_output(['git', 'rev-parse', '--show-toplevel'], cwd=fixture, text=True)
                self.assertEqual(Path(actual.strip()).resolve(), caller.resolve())
                self.assertEqual({key: os.environ[key] for key in paths}, paths)

    def test_state_commit_changes_only_release_metadata_without_checking_out_candidate(self):
        isolate_git(self)
        with tempfile.TemporaryDirectory() as scratch:
            root = Path(scratch) / 'repo'
            root.mkdir()

            def git(*args):
                return subprocess.check_output(['git', *args], cwd=root, text=True).strip()

            git('init', '-q')
            git('config', 'user.name', 'Test')
            git('config', 'user.email', 'test@example.invalid')
            git('commit', '--allow-empty', '-qm', 'controller')
            controller = git('rev-parse', 'HEAD')
            (root / 'candidate.txt').write_text('test payload')
            (root / '.private').mkdir()
            marker = '.private/custom-candidate.json'
            (root / marker).write_text('{}')
            git('add', 'candidate.txt', marker)
            git('commit', '-qm', 'candidate')
            candidate = git('rev-parse', 'HEAD')
            git('checkout', '-q', '--detach', controller)
            tag = 'v3.19.0-private.21'
            path = f'.private/release-evidence/{tag}.json'
            proof = dict(release_tag=tag, upstream={'tag': '3.19.0-3235'}, maintenance={'kind': 'custom'})
            commit = state_commit(candidate, proof, Path(scratch), root)
            self.assertEqual(git('rev-parse', 'HEAD'), controller)
            self.assertEqual(git('status', '--porcelain'), '')
            self.assertEqual(git('rev-parse', commit + '^'), candidate)
            self.assertEqual(git('diff', '--name-only', candidate, commit).splitlines(),
                             [marker, path, '.private/upstream.json'])
            self.assertEqual(json.loads(git('show', f'{commit}:{path}')), proof)
            with self.assertRaisesRegex(RuntimeError, 'existing release evidence'):
                state_commit(commit, proof, Path(scratch), root)

    def test_distribution_checks_size_and_rechecks_both_assets(self):
        self.assertEqual(publish.MAX_SIGNED_APK, 96 * 1024**2)
        with tempfile.TemporaryDirectory() as temp, patch.object(publish, 'MAX_SIGNED_APK', 3):
            root = Path(temp)
            apk = root / 'zec-private-latest.apk'
            checksum = root / 'SHA256SUMS'
            digest = hashlib.sha256(b'apk').hexdigest()
            apk.write_bytes(b'apk')
            checksum.write_bytes(f'{digest}  {apk.name}\n'.encode())
            publish.verify_distribution(root, digest)
            for data, reason in [(b'', 'size'), (b'apk!', 'size'), (b'bad', 'APK differs')]:
                apk.write_bytes(data)
                with self.assertRaisesRegex(RuntimeError, reason):
                    publish.verify_distribution(root, digest)
            apk.write_bytes(b'apk')
            checksum.write_bytes(f'{digest}  {apk.name}\r\n'.encode())
            with self.assertRaisesRegex(RuntimeError, 'checksum'):
                publish.verify_distribution(root, digest)
            checksum.write_bytes(b'bad')
            with self.assertRaisesRegex(RuntimeError, 'checksum'):
                publish.verify_distribution(root, digest)

    def test_semantic_transition_explicitly_selects_latest_release(self):
        tag = 'v1.0.0-private.55'
        proof = dict(controller_sha='a'*40, source_sha='b'*40, release_tag=tag, apk_sha256='c'*64)
        with patch_environment({'ATTESTATION_DIGEST': 'd'*64}), \
                patch.object(publish, 'read_attestation', return_value=proof), \
                patch.object(publish, 'require_current_controller') as current, patch.object(publish, 'run') as run:
            with patch.object(publish, 'verify_distribution') as verify:
                publish.publish_release()
                verify.assert_called_once_with(publish.ROOT / 'dist', proof['apk_sha256'])
        current.assert_called_once_with(proof['controller_sha'])
        run.assert_called_once()
        args = run.call_args.args
        self.assertEqual(args[:4], ('gh', 'release', 'create', tag))
        self.assertEqual(args[args.index('--target')+1], proof['source_sha'])
        self.assertEqual(args[args.index('--title')+1], 'ZEC Private 1.0.0')
        self.assertIn('--latest', args)

    def test_product_version_transition_and_maintenance(self):
        from release_metadata import next_product, verify_product
        old = b'ZCASH_VERSION_NAME=3.19.0\nZCASH_VERSION_CODE=3234060\n'
        first = old.replace(b'3.19.0', b'1.0.0')
        patch = first.replace(b'1.0.0', b'1.0.1')
        minor = first.replace(b'1.0.0', b'1.1.0')
        self.assertEqual(next_product(old, 54), first)
        self.assertEqual(next_product(old, 55, first), patch)
        verify_product(old, first, 54, custom=True)
        verify_product(first, minor, 55, custom=True)
        for prior, source, number, custom in (
                (old, minor, 54, True), (first, first, 55, True), (first, minor, 55, False),
                (first, patch + patch, 55, True), (first, patch.replace(b'1.0.1', b'1.0.01'), 55, True)):
            with self.assertRaises(ValueError):
                verify_product(prior, source, number, custom=custom)

    def test_artifact_release_identity_is_bound_to_the_source(self):
        source = 'a' * 40
        metadata = '.private/candidate.json'
        upstream = {'tag': '3.19.1-3235', 'sha': 'b' * 40, 'versionCode': 3235021}
        proof = {'upstream': upstream, 'release_tag': 'v3.19.1-private.21',
                 'versionCode': 3235021, 'versionName': '3.19.1'}
        objects = {
            ('git', 'show', f'{source}:gradle.properties'):
                'ZCASH_VERSION_CODE=3235021\nZCASH_VERSION_NAME=3.19.1',
            ('git', 'show', f'{source}:.private/release-revision.json'): '{"private_revision": 21}',
            ('git', 'ls-tree', '--name-only', source, '--', metadata): metadata,
            ('git', 'show', f'{source}:{metadata}'): json.dumps(upstream),
        }
        with patch.object(publish, 'run', side_effect=lambda *args: objects[args]):
            publish.verify_release_identity(proof, source)
            with patch.dict(objects, {
                ('git', 'show', f'{source}:gradle.properties'): 'ZCASH_VERSION_CODE=3235021\nZCASH_VERSION_NAME=1.0.0',
                ('git', 'show', f'{source}:.private/release-revision.json'): '{"private_revision": 55}',
            }):
                product = dict(proof, versionName='1.0.0', release_tag='v1.0.0-private.55')
                publish.verify_release_identity(product, source)
                with self.assertRaises(RuntimeError):
                    publish.verify_release_identity(proof, source)
            for field, value in (('versionCode', 3235022), ('versionName', '3.20.0'),
                                 ('release_tag', 'v3.19.1-private.22'),
                                 ('upstream', dict(upstream, sha='c' * 40))):
                with self.subTest(field=field), self.assertRaisesRegex(
                        RuntimeError, 'differs from immutable source'):
                    publish.verify_release_identity(dict(proof, **{field: value}), source)

    def test_signing_requires_current_main_controller(self):
        controller = 'a' * 40
        for ref, local, remote, allowed in (
            ('refs/heads/main', controller, controller, True),
            ('refs/heads/candidate', controller, controller, False),
            ('refs/tags/main', controller, controller, False),
            ('refs/heads/main', 'b' * 40, controller, False),
            ('refs/heads/main', controller, 'b' * 40, False),
        ):
            with self.subTest(ref=ref, local=local, remote=remote), \
                    patch_environment({'GITHUB_REF': ref}), \
                    patch.object(publish, 'run', side_effect=(local, remote)):
                if allowed:
                    publish.require_current_controller(controller)
                else:
                    with self.assertRaises(RuntimeError):
                        publish.require_current_controller(controller)

    def test_title_preserves_history_and_shows_product_version(self):
        self.assertEqual('ZEC Private 1.0.0',publish.release_title('v1.0.0-private.55'))
        self.assertEqual('ZEC Private — Release 18',publish.release_title('v2.3.4-private.18'))
        self.assertEqual('ZEC Private 9.10.11',publish.release_title('v9.10.11-private.120'))

    @patch_environment({'GITHUB_REPOSITORY': 'Codely-Solutions/zec-private'})
    def test_recover_original_publisher_after_verification_only_rerun(self):
        import io
        import zipfile
        import reconcile_release as recovery

        run = dict(id=7, path='.github/workflows/build-release.yml', event='workflow_dispatch',
                   head_branch='main', head_repository={'full_name': os.environ['GITHUB_REPOSITORY']},
                   head_sha='a'*40, status='completed', run_attempt=2)
        job = dict(name='publish', run_id=7, head_sha=run['head_sha'], run_attempt=1,
                   status='completed', conclusion='success')
        tag = 'v1.2.0-private.64'
        proof = json.dumps(dict(controller_sha=run['head_sha'], release_tag=tag, apk_sha256='b'*64)).encode()
        buf = io.BytesIO()
        with zipfile.ZipFile(buf, 'w') as archive:
            archive.writestr('release-attestation.json', proof)
        data = buf.getvalue()
        artifact = dict(id=31, name='release-attestation-1', expired=False, workflow_run=run,
                        size_in_bytes=len(data), digest='sha256:' + recovery.digest(data))
        live = dict(tag_name=tag, draft=False, prerelease=False,
                    assets=[dict(name='zec-private-latest.apk', digest='sha256:' + 'b'*64), dict(name='SHA256SUMS')])
        artifacts = [artifact]
        responses = {'actions/runs/7': run,
                     'actions/runs/7/artifacts?per_page=100': [dict(artifacts=artifacts)],
                     'actions/runs/7/attempts/1/jobs?per_page=100': dict(jobs=[job]),
                     'actions/runs/7/attempts/2/jobs?per_page=100': dict(jobs=[]),
                     'releases/tags/' + tag: live}
        with patch.object(recovery, 'gh', side_effect=lambda path, *args: responses[path]), \
                patch.object(subprocess, 'check_output', return_value=data) as download:
            self.assertEqual(recovery.resolve('7')['attestation_id'], 31)
            for extra in (dict(artifact, id=32), dict(artifact, id=33, name='release-attestation-3'),
                          dict(artifact, id=34, name='release-attestation-2', expired=True)):
                artifacts.append(extra)
                with self.assertRaises(ValueError):
                    recovery.resolve('7')
                artifacts.pop()
            job['run_attempt'] = 2
            with self.assertRaises(ValueError):
                recovery.resolve('7')
            job['run_attempt'] = 1
            live['draft'] = True
            with self.assertRaisesRegex(ValueError, 'Complete matching'):
                recovery.resolve('7')

            # A verification-only third attempt must recover the second publisher,
            # even when the first publisher still has a valid archive.
            live['draft'] = False
            run['run_attempt'] = 3
            newer = dict(artifact, id=32, name='release-attestation-2')
            second = dict(job, run_attempt=2)
            responses['actions/runs/7/attempts/2/jobs?per_page=100']['jobs'] = [second]
            for listing in ([newer, artifact], [artifact, newer]):
                artifacts[:] = listing
                self.assertEqual(recovery.resolve('7')['attestation_id'], 32)
                self.assertTrue(download.call_args.args[0][-1].endswith('/artifacts/32/zip'))
            with patch.dict(newer, digest='sha256:' + '0'*64), self.assertRaisesRegex(ValueError, 'digest'):
                recovery.resolve('7')
            with patch.dict(second, run_attempt=1), self.assertRaisesRegex(ValueError, 'original publication'):
                recovery.resolve('7')

    def test_recovery_only_accepts_the_matching_main_publisher(self):
        from reconcile_release import publisher_job

        repo = 'Codely-Solutions/zec-private'
        run = dict(id=7, path='.github/workflows/sync-upstream.yml', event='schedule',
                   head_branch='main', head_repository={'full_name': repo}, status='completed',
                   head_sha='a'*40)
        job = dict(name='build / publish', run_id=7, head_sha=run['head_sha'],
                   status='completed', conclusion='failure')
        self.assertEqual(publisher_job(run, [job], 7, repo), job)
        self.assertEqual(publisher_job(dict(run, event='push'), [job], 7, repo), job)
        custom = dict(run, path='.github/workflows/custom-release.yml', event='workflow_dispatch')
        self.assertEqual(publisher_job(custom, [job], 7, repo), job)
        with self.assertRaisesRegex(ValueError, 'trusted main'):
            publisher_job(dict(custom, event='schedule'), [job], 7, repo)
        for change in ({'event': 'pull_request'}, {'head_branch': 'candidate'},
                       {'head_repository': {'full_name': 'fork/zec-private'}}, {'id': 8}):
            with self.subTest(change=change), self.assertRaisesRegex(ValueError, 'trusted main'):
                publisher_job(dict(run, **change), [job], 7, repo)
        for change in ({'name': 'publish'}, {'conclusion': 'skipped'}, {'head_sha': 'b'*40}):
            with self.subTest(change=change), self.assertRaisesRegex(ValueError, 'publisher job'):
                publisher_job(run, [dict(job, **change)], 7, repo)

    def test_public_verification_rejects_routine_receipt_from_a_security_review_push(self):
        import verify_public_release as verify

        sha = 'a' * 40
        run = dict(path='.github/workflows/sync-upstream.yml', event='push', head_branch='main', head_sha=sha)
        evidence = dict(artifact_run_id=7, source_sha=sha, controller_sha=sha, maintenance={'kind': 'routine'})
        with patch.object(verify, 'gh', return_value=run) as gh:
            with self.assertRaisesRegex(ValueError, 'main-branch release producer'):
                verify.unsigned_proof(evidence)
            gh.assert_called_once_with('actions/runs/7')

    def test_public_discovery_uses_a_matching_public_redirect_on_rate_limit(self):
        import verify_public_release as verify

        tag = 'v3.19.0-private.27'
        record = {'tag_name': tag}
        response = MagicMock()
        response.__enter__.return_value.geturl.return_value = verify.PUBLIC + '/releases/tag/' + tag
        limited = HTTPError('https://api.github.com', 403, 'rate limited', {'X-RateLimit-Remaining': '0'}, None)
        with patch.object(verify, 'public_read', side_effect=limited), \
                patch.object(verify, 'urlopen', return_value=response), patch.object(verify, 'gh', return_value=record):
            self.assertEqual(verify.latest(tag), (record, 'public-latest-redirect-and-read-only-api'))
            response.__enter__.return_value.geturl.return_value = verify.PUBLIC + '/releases/tag/older'
            with self.assertRaisesRegex(ValueError, 'Public latest release redirect differs'):
                verify.latest(tag)

    def test_public_discovery_propagates_other_forbidden_responses(self):
        import verify_public_release as verify

        forbidden = HTTPError('https://api.github.com', 403, 'forbidden', {'X-RateLimit-Remaining': '12'}, None)
        with patch.object(verify, 'public_read', side_effect=forbidden), patch.object(verify, 'gh') as gh:
            with self.assertRaises(HTTPError):
                verify.latest('v3.19.0-private.27')
            gh.assert_not_called()

    def test_title_rejects_invalid_tags(self):
        for tag in (None,18,'v2.3.4','v2.3.4-private.18-extra','v2.3.4-private.18\n',
                    'v2.3.4-private.-1','v2.3.4-private.１８','v2.3.4-private.18; command'):
            with self.subTest(tag=tag),self.assertRaisesRegex(RuntimeError,'Invalid private release tag'):
                publish.release_title(tag)

    def test_notes_keep_technical_links_and_version_code(self):
        proof={'release_tag':'v2.3.4-private.18','versionCode':123456,'upstream':{'tag':'v2.3.4'}}
        with patch.object(Path,'read_text',return_value=json.dumps({proof['release_tag']:['Correct quote validation.']})):
            notes=publish.release_notes(proof)
        self.assertTrue(notes.startswith('ZEC Private — Release 18\n\n## What’s new\n\n- Correct quote validation.\n'))
        self.assertIn('Android versionCode: 123456',notes)
        self.assertIn('/blob/v2.3.4-private.18/docs/WALLET-GUIDE.md',notes)
        self.assertIn('/.private/release-evidence/v2.3.4-private.18.json',notes)
        self.assertIn('zec-private-latest.apk',notes)

    def test_notes_preserve_change_limits(self):
        proof={'release_tag':'v2.3.4-private.18','versionCode':123456,'upstream':{'tag':'v2.3.4'}}
        for changes in (['First line\nSecond line'],[''],[1],{}):
            with self.subTest(changes=changes):
                with patch.object(Path,'read_text',return_value=json.dumps({proof['release_tag']:changes})):
                    with self.assertRaisesRegex(ValueError, 'Release changes must contain'):
                        publish.release_notes(proof)


if __name__=='__main__': unittest.main()
