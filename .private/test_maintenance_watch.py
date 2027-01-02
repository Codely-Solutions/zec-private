import datetime as dt
import hashlib
import json
import os
import runpy
from pathlib import Path
from test_support import isolate_git
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from maintenance_watch import (WRAPPER_PROPERTIES, classify_paths, main, open_proposals, pending_recovery, schedule_age, trusted_proposal,
                               verified_wrapper, wrapper_patch)


class MaintenanceWatchTest(unittest.TestCase):
    def test_only_repeated_events_for_one_proposal_can_cancel_its_watch(self):
        workflows = Path(__file__).resolve().parents[1] / '.github/workflows'
        watch = (workflows / 'maintenance-watch.yml').read_text()
        sync = (workflows / 'sync-upstream.yml').read_text()
        self.assertIn('uses: ./.github/workflows/maintenance-watch.yml', sync)
        self.assertIn('group: zec-private-sync\n  cancel-in-progress: false', sync)
        self.assertIn("cron: '37 */3 * * *'", sync)
        group = 'maintenance-watch-${{ github.event_name }}-${{ github.event.workflow_run.pull_requests[0].number || github.run_id }}'
        self.assertIn('concurrency:\n  group: ' + group + '\n  cancel-in-progress: true', watch)

    def test_main_reports_either_failed_job_even_when_preparation_was_skipped(self):
        sync = (Path(__file__).resolve().parents[1] / '.github/workflows/sync-upstream.yml').read_text()
        blocked = sync.split('\n  blocked:\n')[1]
        self.assertIn('needs: [maintenance, prepare]', blocked)
        self.assertIn("always() && !cancelled() && github.ref == 'refs/heads/main' && "
                      "(needs.maintenance.result == 'failure' || needs.prepare.result == 'failure')", blocked)
        self.assertIn("needs.maintenance.result == 'failure' && 'maintenance' || 'prepare'", blocked)
        self.assertIn('python3 -B .private/notify.py', blocked)

    def test_only_repeated_stage_alerts_with_the_same_bot_issue_are_quiet(self):
        env = dict(GITHUB_REPOSITORY='owner/example', GITHUB_RUN_ID='92', MAKE_ISSUE='true',
                   NTFY_URL='https://example.invalid/topic')
        script = str(Path(__file__).with_name('notify.py'))
        bot = {'type': 'Bot', 'login': 'github-actions[bot]'}
        issue = dict(number=3, title='ZEC Private maintenance check failed', user=bot)
        for stage, match, quiet in [
                ('maintenance', issue, True), ('prepare', issue, False),
                ('maintenance', dict(issue, title=issue['title']+' again'), False),
                ('maintenance', dict(issue, pull_request={}), False),
                ('maintenance', dict(issue, user=dict(login='other', type='User')), False),
                ('', dict(issue, title='ZEC Private update blocked: review required'), False)]:
            with (self.subTest(stage=stage, match=match),
                  patch.object(os, 'environ', dict(env, DISCOVERY_JOB=stage)),
                  patch('sys.argv', [script, 'Verification failed.']),
                  patch('subprocess.check_output', return_value=json.dumps([[], [match]])) as gh,
                  patch('urllib.request.urlopen') as push, patch('builtins.print')):
                push.return_value.__enter__.return_value.status = 200
                if quiet:
                    with self.assertRaises(SystemExit) as stopped:
                        runpy.run_path(script)
                    self.assertEqual(stopped.exception.code, 0)
                    push.assert_not_called()
                    gh.assert_called_once()
                    continue
                runpy.run_path(script)
                push.assert_called_once()
                self.assertIn(b'/actions/runs/92', push.call_args.args[0].data)
                if stage:
                    self.assertEqual(gh.call_count, 2)
                    command = gh.call_args.args[0]
                    self.assertIn(stage + ' job', command[-1])
                    self.assertNotIn('APK is unchanged', command[-1])
                else:
                    gh.assert_called_once()

    def test_retry_push_after_failed_delivery_then_stay_quiet(self):
        env = dict(GITHUB_REPOSITORY='owner/example', GITHUB_RUN_ID='92', MAKE_ISSUE='true',
                   NTFY_URL='https://example.invalid/topic', DISCOVERY_JOB='maintenance')
        script = str(Path(__file__).with_name('notify.py'))
        issues = []

        def github(cmd, **kwargs):
            if cmd[1:3] == ['issue', 'create']:
                issues.append(dict(number=3, title=cmd[cmd.index('--title')+1],
                                   user={'login': 'github-actions[bot]', 'type': 'Bot'}))
                return b''
            if 'PATCH' in cmd:
                self.assertIn('repos/owner/example/issues/3', cmd)
                issues[0]['title'] = next(part[6:] for part in cmd if part.startswith('title='))
                return b''
            self.assertIn('api', cmd)
            return json.dumps([issues])

        with (patch.object(os, 'environ', env), patch('subprocess.check_output', side_effect=github),
              patch('urllib.request.urlopen') as push, patch('builtins.print')):
            push.return_value.__enter__.return_value.status = 503
            with self.assertRaisesRegex(SystemExit, 'notification failed'):
                runpy.run_path(script)
            self.assertEqual(len(issues), 1)
            push.return_value.__enter__.return_value.status = 200
            for run in ('93', '94'):
                os.environ['GITHUB_RUN_ID'] = run
                try:
                    runpy.run_path(script)
                except SystemExit as stop:
                    self.assertEqual(stop.code, 0)
            self.assertEqual(push.call_count, 2)
            self.assertIn(b'/actions/runs/93', push.call_args.args[0].data)
            self.assertEqual(len(issues), 1)
            self.assertEqual(issues[0]['title'], 'ZEC Private maintenance check failed')

    def test_failed_issue_creation_keeps_the_private_push_path_out_of_the_traceback(self):
        import traceback
        env = dict(GITHUB_REPOSITORY='owner/example', GITHUB_RUN_ID='92', MAKE_ISSUE='true',
                   NTFY_URL='https://example.invalid/private-topic', DISCOVERY_JOB='prepare')
        script = str(Path(__file__).with_name('notify.py'))
        with (patch.object(os, 'environ', env),
              patch('subprocess.check_output', side_effect=['[[]]', subprocess.TimeoutExpired('gh', 45)]),
              patch('urllib.request.urlopen', side_effect=OSError('failed: /private-topic'))):
            try:
                runpy.run_path(script)
            except subprocess.TimeoutExpired:
                if 'private-topic' in traceback.format_exc():
                    self.fail('Notification path leaked into the issue error')
            else:
                self.fail('Issue creation failure must be reported')

    def test_proposal_watch_uses_the_default_branch_without_pr_code_or_artifacts(self):
        workflows = Path(__file__).resolve().parents[1] / '.github/workflows'
        watch = (workflows / 'maintenance-watch.yml').read_text()
        trigger = (workflows / 'toolchain-review.yml').read_text().splitlines()[0].removeprefix('name: ')
        self.assertNotIn('pull_request_target', watch)
        self.assertIn(f'workflow_run:\n    workflows: ["{trigger}"]\n    types: [requested]', watch)
        self.assertIn('branches: ["dependabot/**"]', watch)
        self.assertIn("github.ref == 'refs/heads/main'", watch)
        self.assertIn("github.event.workflow_run.event == 'pull_request'", watch)
        self.assertIn("github.event.workflow_run.actor.login == 'dependabot[bot]'", watch)
        self.assertIn("github.event.workflow_run.head_repository.full_name == github.repository", watch)
        self.assertIn('ref: ${{ github.sha }}', watch)
        for forbidden in (': write', 'head_sha', 'download-artifact', 'secrets.', 'persist-credentials: true'):
            self.assertNotIn(forbidden, watch)

    def test_age_excludes_only_the_current_run(self):
        now = dt.datetime.fromisoformat('2026-12-17T12:00:00+00:00')
        current = {'id': 11, 'created_at': '2026-12-17T11:45:00Z'}
        prior = {'id': 10, 'created_at': '2026-12-17T02:00:00Z'}
        with patch('maintenance_watch.api', return_value={'workflow_runs': [current, prior]}) as api:
            self.assertEqual(schedule_age('repos/test', '11', now), 10)
            api.assert_called_once_with('repos/test/actions/workflows/sync-upstream.yml/runs?event=schedule&per_page=2')
            self.assertEqual(schedule_age('repos/test', '12', now), 0.25)
            self.assertEqual(schedule_age('repos/test', '10', now), 0.25)
            api.return_value = {'workflow_runs': [current]}
            self.assertIsNone(schedule_age('repos/test', '11', now))

    def test_delayed_timer_is_quiet_without_blocking_live_discovery(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            environment = {'GITHUB_OUTPUT': str(root/'output'), 'GITHUB_STEP_SUMMARY': str(root/'summary')}
            repository = {'has_pull_requests': True, 'pull_request_creation_policy': 'collaborators_only'}
            with patch.object(os, 'environ', {**os.environ, **environment}), patch('maintenance_watch.pending_recovery', return_value=None), \
                    patch('maintenance_watch.api', side_effect=[repository, {'state': 'active'},
                          {'workflow_runs': []}, []]) as api, patch('builtins.print') as emit:
                main()
                self.assertEqual(api.call_count, 4)
                self.assertIn('schedule is delayed', emit.call_args.args[0])
                self.assertNotIn('::warning::', emit.call_args.args[0])
                self.assertFalse((root/'output').exists())

    def test_checksum_retries_one_transient_failure_and_never_accepts_a_prefix(self):
        from io import BytesIO
        from urllib.error import HTTPError, URLError
        from maintenance_watch import official_checksum
        digest = b'a' * 64
        with patch('maintenance_watch.urlopen', side_effect=[URLError(TimeoutError()), BytesIO(digest + b'\n')]):
            self.assertEqual(official_checksum('9.9.2'), digest.decode())
        with patch('maintenance_watch.urlopen', side_effect=TimeoutError()) as fetch:
            with self.assertRaises(TimeoutError):
                official_checksum('9.9.2')
            self.assertEqual(2, fetch.call_count)
        def unavailable(code, headers=None):
            return HTTPError('https://services.gradle.org', code, 'unavailable', headers or {}, None)

        for code in (500, 502, 503, 504):
            with patch('maintenance_watch.urlopen', side_effect=[unavailable(code), BytesIO(digest)]) as fetch:
                self.assertEqual(official_checksum('9.9.2'), digest.decode())
                self.assertEqual(fetch.call_count, 2)
        with patch('maintenance_watch.urlopen', side_effect=unavailable(503)) as fetch:
            with self.assertRaises(HTTPError):
                official_checksum('9.9.2')
            self.assertEqual(fetch.call_count, 2)
        for response, failure in [(URLError('refused'), URLError),
                                  (unavailable(404), HTTPError),
                                  (unavailable(429), HTTPError),
                                  (unavailable(503, {'Retry-After': '90'}), HTTPError),
                                  (BytesIO(digest + b' ' * 64 + b'other'), ValueError)]:
            with patch('maintenance_watch.urlopen', side_effect=[response]) as fetch:
                with self.assertRaises(failure):
                    official_checksum('9.9.2')
                self.assertEqual(1, fetch.call_count)

    def test_wrapper_patch_requires_exact_official_coordinates_and_settings(self):
        base = ('distributionUrl=https\\://services.gradle.org/distributions/gradle-9.9.1-bin.zip\n'
                'distributionSha256Sum=' + 'a'*64 + '\nnetworkTimeout=10000\n')
        proposed = base.replace('9.9.1', '9.9.2').replace('a'*64, 'b'*64)
        versions = []

        def checksum(version):
            versions.append(version)
            return 'b'*64

        self.assertEqual(wrapper_patch(base, proposed, checksum), '9.9.2')
        self.assertEqual(versions, ['9.9.2'])
        for untrusted in (proposed.replace('services.gradle.org', 'example.invalid'),
                          proposed.replace('9.9.2', '9.10.1'),
                          proposed.replace('10000', '20000'),
                          proposed + ' distributionUrl=http://example.invalid\n',
                          proposed.replace('b'*64, 'c'*64)):
            with self.subTest(untrusted=untrusted), self.assertRaises(ValueError):
                wrapper_patch(base, untrusted, checksum)

    def test_controller_file_cannot_enter_the_dependency_queue(self):
        files = [{'filename': 'gradle.properties', 'status': 'modified'}]
        self.assertIn('needs provenance', classify_paths(files, 1))
        self.assertEqual('incomplete diff', classify_paths(files, 2))
        files[0].update(status='renamed', previous_filename='.private/publish.py')
        self.assertIn('controller change', classify_paths(files, 1))
        files[0].update(filename='.github/workflows/build-release.yml', previous_filename='gradle.properties')
        self.assertIn('controller change', classify_paths(files, 1))

    def test_repository_and_bot_identity_are_required(self):
        pr = {'state': 'open', 'draft': False, 'user': {'login': 'dependabot[bot]', 'type': 'Bot'},
              'head': {'repo': {'id': 7}, 'ref': 'dependabot/gradle/update', 'sha': 'a' * 40},
              'base': {'repo': {'id': 7}, 'ref': 'main'}}
        self.assertTrue(trusted_proposal(pr, 7))
        self.assertFalse(trusted_proposal(dict(pr, user={'login': 'dependabot[bot]', 'type': 'User'}), 7))
        self.assertFalse(trusted_proposal(dict(pr, head=dict(pr['head'], repo={'id': 8})), 7))

    def test_incomplete_list_cannot_select_from_a_partial_page_set(self):
        full = [{'number': n} for n in range(1, 101)]
        for pages in ([full, full], [{}], [full + [{'number': 101}]],
                      [[{'number': page * 100 + n} for n in range(1, 101)] for page in range(10)]):
            with patch('maintenance_watch.api', side_effect=pages), self.assertRaises(RuntimeError):
                open_proposals('repos/test')

    def test_closing_an_earlier_proposal_cannot_hide_the_first_update_on_the_next_page(self):
        first = [{'number': n} for n in range(1, 101)]
        shifted = first[1:] + [{'number': 101}]
        with patch('maintenance_watch.api', side_effect=[first, [], shifted, []]):
            with self.assertRaisesRegex(RuntimeError, 'list changed'):
                open_proposals('repos/test')

    def test_delayed_schedule_still_selects_verified_wrapper_inside_window(self):
        base, head = 'a'*40, 'b'*40
        pr = {'state': 'open', 'draft': False, 'changed_files': 1,
              'user': {'login': 'dependabot[bot]', 'type': 'Bot'},
              'head': {'repo': {'id': 7}, 'ref': 'dependabot/gradle/update', 'sha': head},
              'base': {'repo': {'id': 7}, 'ref': 'main', 'sha': base}}
        files = [{'filename': WRAPPER_PROPERTIES, 'status': 'modified'}]
        date = '2026-11-01T00:00:00Z'
        pr.update(number=42, created_at=date)
        repo = {'id': 7, 'has_pull_requests': True, 'pull_request_creation_policy': 'collaborators_only'}
        drafts = [dict(pr, draft=True, number=i) for i in range(100, 200)]
        responses = [repo, {'state': 'active'}, {'workflow_runs': []}, drafts, [pr], drafts, [pr], pr, files, pr,
                     {'sha': base}, {'commit': {'committer': {'date': date}}}]
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            env = {'GITHUB_SHA': base, 'GITHUB_OUTPUT': str(root/'out'), 'GITHUB_STEP_SUMMARY': str(root/'summary')}
            with (patch.object(os, 'environ', {**os.environ, **env}), patch('maintenance_watch.pending_recovery', return_value=None),
                  patch('maintenance_watch.api', side_effect=responses) as api,
                  patch('maintenance_watch.verified_wrapper', return_value=('9.9.2', None)),
                  patch('maintenance_watch.window', return_value=dt.datetime.fromisoformat(date)) as window):
                main()
                self.assertTrue(api.call_args_list[3].args[0].endswith('&per_page=100&page=1'))
                self.assertTrue(api.call_args_list[4].args[0].endswith('&per_page=100&page=2'))
                self.assertEqual(window.call_args.args[0].tzinfo, dt.timezone.utc)
                self.assertEqual((root/'out').read_text().splitlines(), ['proposal=42', f'proposal_head={head}'])

            (root/'out').unlink()
            with (patch.object(os, 'environ', {**os.environ, **env}),
                  patch('maintenance_watch.pending_recovery', return_value=None),
                  patch('maintenance_watch.api', side_effect=responses),
                  patch('maintenance_watch.verified_wrapper', side_effect=TimeoutError()),
                  patch('builtins.print') as output):
                main()
                self.assertFalse((root/'out').exists())
                self.assertTrue(any('::warning::Skipped Gradle proposal #42' in str(call)
                                    for call in output.call_args_list))

    def test_verified_wrapper_rechecks_the_proposal_after_resolving_the_checksum(self):
        base, head = 'a'*40, 'b'*40
        pr = {'state': 'open', 'draft': False, 'changed_files': 1,
              'user': {'login': 'dependabot[bot]', 'type': 'Bot'},
              'head': {'repo': {'id': 7}, 'ref': 'dependabot/gradle/update', 'sha': head},
              'base': {'repo': {'id': 7}, 'ref': 'main', 'sha': base}}
        files = [{'filename': WRAPPER_PROPERTIES, 'status': 'modified'}]
        with patch('maintenance_watch.wrapper_source', return_value='exact properties'), \
                patch('maintenance_watch.wrapper_patch', return_value='9.9.2'):
            with patch('maintenance_watch.api', side_effect=[pr, files, pr, {'sha': base}]):
                self.assertEqual(verified_wrapper('repos/fork/wallet', 1, base, head, 7),
                                 ('9.9.2', 'exact properties'))
            with patch('maintenance_watch.api', side_effect=[pr, files, dict(pr, state='closed')]):
                with self.assertRaisesRegex(ValueError, 'changed during verification'):
                    verified_wrapper('repos/fork/wallet', 1, base, head, 7)
            with patch('maintenance_watch.api', side_effect=[pr, [{'filename': '.private/publish.py',
                                                                  'status': 'modified'}]]):
                with self.assertRaisesRegex(ValueError, 'Wrapper-only'):
                    verified_wrapper('repos/fork/wallet', 1, base, head, 7)

    def test_prepare_builds_a_reusable_branch_from_trusted_coordinates(self):
        isolate_git(self)
        import prepare_maintenance as prepare

        with tempfile.TemporaryDirectory() as temp:
            scratch = Path(temp)
            root = scratch/'controller'
            root.mkdir()

            def git(*args):
                return subprocess.check_output(['git', *args], cwd=root, text=True, timeout=20).strip()

            git('init', '-q')
            (root/'.private').mkdir()
            (root/WRAPPER_PROPERTIES).parent.mkdir(parents=True)
            old_properties = ('distributionUrl=https\\://services.gradle.org/distributions/gradle-9.9.1-bin.zip\n'
                              'distributionSha256Sum=' + 'a'*64 + '\n')
            new_properties = old_properties.replace('9.9.1', '9.9.2').replace('a'*64, 'b'*64)
            (root/WRAPPER_PROPERTIES).write_text(old_properties)
            (root/'gradle.properties').write_text('ZCASH_VERSION_CODE=3234021\nZCASH_VERSION_NAME=3.19.0\n')
            git('add', '.')
            git('-c', 'user.name=Test', '-c', 'user.email=test@example.invalid', 'commit', '-qm', 'upstream')
            upstream = git('rev-parse', 'HEAD')
            (root/'.private/release-revision.json').write_text('{"private_revision":21}')
            (root/'.private/upstream.json').write_text(json.dumps(dict(tag='3.19.0-3234', versionCode=3234021, sha=upstream)))
            (root/'.private/excluded-features.json').write_text('{"forbidden_projects":[]}')
            (root/'.private/fork.patch').touch()
            (root/'.private/source-state.json').touch()
            git('add', '.')
            git('-c', 'user.name=Test', '-c', 'user.email=test@example.invalid', 'commit', '-qm', 'controller')
            base, head = git('rev-parse', 'HEAD'), 'b'*40
            environment = dict(GITHUB_ACTIONS='true', GITHUB_REF='refs/heads/main',
                               GITHUB_REPOSITORY=prepare.REPOSITORY)
            remote = {}

            def remote_git(*args):
                if args[:2] == ('ls-remote', 'origin'):
                    return remote.get(args[2], '')
                if args[:2] == ('fetch', '--no-tags'):
                    return ''
                if args[:2] == ('push', 'origin'):
                    sha, ref = args[2].split(':')
                    self.assertNotIn(ref, remote)
                    remote[ref] = sha
                    return ''
                return git(*args)

            def refresh():
                from refresh_source import generate_patch, patch_paths
                (root/'.private/fork.patch').write_bytes(generate_patch(root, upstream, patch_paths([])))

            with patch.object(os, 'environ', {**os.environ, **environment}), patch.object(prepare, 'ROOT', root), \
                    patch.object(prepare, 'git', side_effect=remote_git), \
                    patch.object(prepare.Metadata, 'api', side_effect=lambda path, **_: (
                        {'id': 7} if not path else [[{'tag_name': 'v3.19.0-private.21'}]])), \
                    patch.object(prepare, 'verified_wrapper', return_value=('9.9.2', new_properties)), \
                    patch.object(prepare, 'api', side_effect=lambda path: (
                        {'state': 'open', 'head': {'sha': head}} if '/pulls/' in path else {'sha': base})), \
                    patch.object(prepare, 'refresh_source', side_effect=refresh), patch('builtins.print') as output:
                original_run = subprocess.run

                def run(command, *args, **kwargs):
                    if command[:3] == ['gh', 'auth', 'setup-git']:
                        return subprocess.CompletedProcess(command, 0)
                    return original_run(command, *args, **kwargs)

                with patch.object(subprocess, 'run', side_effect=run):
                    prepare.prepare('2', head, base)
                    first = json.loads(output.call_args.args[0])
                    git('reset', '-q', '--hard', base)
                    prepare.prepare('2', head, base)
                    self.assertEqual(first, json.loads(output.call_args.args[0]))
            sha = first['source_sha']
            self.assertEqual(base, git('rev-parse', sha+'^'))
            self.assertEqual(new_properties.strip(), git('show', f'{sha}:{WRAPPER_PROPERTIES}'))
            self.assertEqual(3234022, first['version_code'])
            from acceptance_policy import verify_promotion_revision
            with patch('maintenance_watch.official_checksum', return_value='b'*64):
                self.assertFalse(verify_promotion_revision(sha, base, root=root))
            (root/'candidate-code.kt').touch()
            git('add', 'candidate-code.kt')
            modified = git('-c', 'user.name=Test', '-c', 'user.email=test@example.invalid',
                           'commit-tree', git('write-tree'), '-p', base, '-m', 'candidate with extra source')
            with self.assertRaisesRegex(ValueError, 'outside the exact wrapper update'):
                verify_promotion_revision(modified, base, root=root)

    def test_recovery_pages_past_newer_runs_and_ignores_expired_attestations(self):
        tag = 'v3.19.0-private.27'
        latest = dict(tag_name=tag)
        ordinary = dict(name='unrelated-build', expired=False, workflow_run={'id': 5})
        expired = dict(name='release-attestation-1', expired=True, workflow_run={'id': 6})
        publisher = dict(name='release-attestation-2', expired=False, workflow_run={'id': 4})
        with tempfile.TemporaryDirectory() as temp:
            with patch('maintenance_watch.api', side_effect=[latest, {'artifacts': [ordinary]*99+[expired]},
                                                            {'artifacts': [publisher]}]) as api:
                resolved = []
                def resolve(run):
                    resolved.append(run)
                    return {'release_tag': tag}
                self.assertEqual(4, pending_recovery('repos/fork/wallet', Path(temp), resolve))
                self.assertEqual(['4'], resolved)
                self.assertIn('page=2', api.call_args.args[0])
            with patch('maintenance_watch.api', side_effect=[latest]+[{'artifacts': [ordinary]*100}]*10):
                with self.assertRaisesRegex(ValueError, '1000 artifacts'):
                    pending_recovery('repos/fork/wallet', Path(temp), resolve)

    def test_original_publisher_survives_more_than_eight_newer_attestations(self):
        tag = 'v3.19.0-private.27'
        artifacts = [dict(name='release-attestation-1', expired=False, workflow_run={'id': run})
                     for run in range(20, 10, -1)]
        with tempfile.TemporaryDirectory() as temp:
            with patch('maintenance_watch.api', side_effect=[{'tag_name': tag}, {'artifacts': artifacts}]):
                def resolve(run):
                    if run == '12':
                        raise ValueError('Untrusted publisher')
                    return {'release_tag': tag if run == '11' else 'v3.19.0-private.26'}
                self.assertEqual(11, pending_recovery('repos/fork/wallet', Path(temp), resolve))

    def test_recovery_quote_failure_selects_the_blocker_notification(self):
        workflow = (Path(__file__).resolve().parents[1]/'.github/workflows/build-release.yml').read_text()
        failed = workflow.split('\n  failed:\n', 1)[1]
        condition = failed.split('\n    needs:', 1)[0]
        import re
        checks = re.findall(r"needs\.([a-z_]+)\.result == 'failure'", condition)
        self.assertIn('hosted_quotes', checks)
        self.assertIn('recovery_quotes', checks)

    def test_automatic_recovery_requires_the_latest_exact_attestation(self):
        tag = 'v3.19.0-private.21'
        digest = 'a'*64
        latest = dict(tag_name=tag, published_at='2026-11-11T12:00:00Z',
                      assets=[dict(name='zec-private-latest.apk', digest='sha256:'+digest)])
        artifact = dict(name='release-attestation-1', expired=False, workflow_run={'id': 4})
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            with patch('maintenance_watch.api', side_effect=[latest, {'artifacts': [artifact]}]):
                self.assertEqual(4, pending_recovery('repos/fork/wallet', directory,
                                                      lambda _: {'release_tag': tag}))
            with patch('maintenance_watch.api', side_effect=[latest, {'artifacts': [artifact]}]):
                with self.assertRaisesRegex(ValueError, 'no live matching publication proof'):
                    pending_recovery('repos/fork/wallet', directory,
                                     lambda _: {'release_tag': 'v3.19.0-private.20'})

    def test_recorded_release_requires_current_updater_metadata_and_both_assets(self):
        tag = 'v1.2.0-private.64'
        apk = 'zec-private-latest.apk'
        digest = 'a'*64
        checksum = (digest + '  ' + apk + '\n').encode()
        base = 'https://github.com/Codely-Solutions/zec-private/releases/download/' + tag + '/'
        binary = dict(name=apk, digest='sha256:'+digest, size=80000000, browser_download_url=base+apk)
        sums = dict(name='SHA256SUMS', digest='sha256:'+hashlib.sha256(checksum).hexdigest(),
                    size=len(checksum), browser_download_url=base+'SHA256SUMS')
        line = 'Android versionCode: 3234073'
        latest = dict(tag_name=tag, draft=False, prerelease=False, body='Notes\r\n'+line+'\r\n', assets=[binary, sums])
        with tempfile.TemporaryDirectory() as temp, patch('maintenance_watch.api') as api:
            directory = Path(temp)
            (directory/(tag+'.json')).write_text(json.dumps(dict(release_tag=tag, versionCode=3234073, apk_sha256=digest)))
            older = directory/'v3.19.0-private.10.json'
            older.write_text(json.dumps(dict(apk_sha256=digest)))
            api.return_value = latest
            self.assertIsNone(pending_recovery('repos/fork/wallet', directory))
            api.assert_called_once_with('repos/fork/wallet/releases/latest')
            for change in (dict(body=''), dict(body=line+'\n'+line), dict(body=line+' '), dict(body=line+'0'),
                           dict(body=line+'\u2028Additional notes'), dict(body=line+'\x85More'),
                           dict(prerelease=True), dict(draft=True), dict(assets=[binary]), dict(assets=[binary, sums, sums]),
                           dict(assets=[binary, dict(sums, digest='sha256:'+digest)]),
                           dict(assets=[dict(binary, size=0), sums]), dict(assets=[dict(binary, digest=None), sums]),
                           dict(assets=[dict(binary, browser_download_url=base+'old.apk'), sums])):
                with self.subTest(change=change), self.assertRaises(ValueError):
                    api.return_value = dict(latest, **change)
                    pending_recovery('repos/fork/wallet', directory)
            api.return_value = dict(latest, tag_name=older.stem)
            with self.assertRaisesRegex(ValueError, 'newest integrated'):
                pending_recovery('repos/fork/wallet', directory)
            (directory/'v1.2.1-private.65.json').write_text(json.dumps(dict(versionCode=3234074)))
            api.return_value = latest
            with self.assertRaisesRegex(ValueError, 'newest integrated'):
                pending_recovery('repos/fork/wallet', directory)


if __name__ == '__main__':
    unittest.main()
