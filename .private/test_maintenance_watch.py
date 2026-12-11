import ast
import datetime as dt
import fnmatch
import os
import sys
import json
import re
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from test_support import patch_environment, public_baseline_metadata

from maintenance_watch import (ProposalChanged, WRAPPER_PROPERTIES, classify_paths, main, pending_recovery, proposal_inventory,
                               trusted_proposal, verified_wrapper, wrapper_patch)


def workflow_text(workflow):
    return (Path(__file__).resolve().parents[1]/'.github/workflows'/workflow).read_text(encoding='utf-8')


def workflow_blocks(workflow):
    header, jobs = workflow_text(workflow).split('\njobs:\n', maxsplit=1)
    return header+'\n', dict(re.findall(r'^  ([a-z_-]+):\n(.*?)(?=^  [a-z_-]+:|\Z)', jobs, re.M | re.S))


def workflow_job(workflow, name):
    """Read the maintained block-style job; refuse missing or duplicate fields."""
    block = workflow_blocks(workflow)[1][name]
    fields = {}
    for key in ('if', 'needs'):
        values = re.findall(r'^    '+key+r': (.+)$', block, re.M)
        if len(values) != 1:
            raise ValueError('Expected one inline job '+key)
        fields[key] = values[0]
    fields['needs'] = [item.strip() for item in fields['needs'].strip('[]').split(',')]
    fields['block'] = block
    return fields


def github_equal(left, right):
    if isinstance(left, str) and isinstance(right, str):
        return left.casefold() == right.casefold()
    return left == right


class GithubStringComparisons(ast.NodeTransformer):
    def visit_Compare(self, node):
        if len(node.ops) != 1 or not isinstance(node.ops[0], (ast.Eq, ast.NotEq)):
            raise ValueError('Unsupported comparison in workflow fixture')
        match = ast.Call(func=ast.Name(id='equal', ctx=ast.Load()),
                         args=[self.visit(node.left), self.visit(node.comparators[0])], keywords=[])
        return ast.UnaryOp(op=ast.Not(), operand=match) if isinstance(node.ops[0], ast.NotEq) else match


def evaluate_expression(expression, values):
    expression = expression.removeprefix('${{').removesuffix('}}').strip()
    expression = expression.replace('always()', 'True').replace('cancelled()', repr(values.get('workflow_cancelled', False)))
    expression = expression.replace('needs.*.result', repr(values.get('needs.*.result', [])))
    expression = re.sub(r'\b(?:github|inputs|needs|steps|vars)(?:\.[a-z_A-Z0-9]+)+\b',
                        lambda match: repr(values.get(match[0], 'skipped')), expression)
    expression = expression.replace('&&', ' and ').replace('||', ' or ')
    expression = re.sub(r'!(?!=)', ' not ', expression)
    syntax = GithubStringComparisons().visit(ast.parse(expression.strip(), mode='eval'))
    return eval(compile(ast.fix_missing_locations(syntax), '<workflow expression>', 'eval'),
                {'__builtins__': {}, 'equal': github_equal,
                 'contains': lambda items, value: value.casefold() in items.casefold() if isinstance(items, str)
                 else any(github_equal(item, value) for item in items), 'format': str.format}, {})


def job_activates(job, results, **overrides):
    # Evaluate the checked-in expression, including branch/input guards. A missing
    # result is skipped, matching a failed prerequisite's downstream jobs.
    values = {'github.ref': 'refs/heads/main', 'github.run_attempt': 1,
              'inputs.preflight_only': False, 'inputs.hosted': True,
              'inputs.preclaim_run': '', 'inputs.recover_run': '7',
              'inputs.validation_only': False, 'inputs.reconciliation_run': '',
              'inputs.reconciliation_attempt': '', 'inputs.reconciliation_artifact': '',
              'inputs.resume_draft': False, 'inputs.build_emulator': False,
              'vars.PRODUCTION_SIGNING_READY': 'true',
              'needs.admit_hosted.outputs.same_controller_retry': 'true',
              'needs.admit_hosted.outputs.quote_receipt_id': '',
              'needs.admit_hosted.outputs.core_receipt_id': '74',
              'needs.preflight.outputs.signing_changed': 'false'}
    values.update({f'needs.{name}.result': result for name, result in results.items()})
    values['needs.*.result'] = [results.get(name, 'skipped') for name in job['needs']]
    values['needs.admit.outputs.main'] = (
        'true' if overrides.get('github.ref', values['github.ref']) == 'refs/heads/main'
        and results.get('admit', 'success') == 'success' else ''
    )
    values.update(overrides)
    return bool(evaluate_expression(job['if'], values))


def concurrency_settings(block, indent=0):
    match = re.search(r'^ {'+str(indent)+r'}concurrency:\n((?:^ {'+str(indent + 2)+r'}[^ ].*\n)+)', block, re.M)
    return dict(line.strip().split(': ', 1) for line in match[1].splitlines()) if match else {}


class MaintenanceWatchTest(unittest.TestCase):
    def test_hosted_fixture_records_a_verified_recovery_with_no_store_job(self):
        record = workflow_job('preserve-hosted-fixture-main.yml', 'record')
        self.assertEqual(record['needs'], ['verify'])
        for store in ('success', 'skipped'):
            with self.subTest(store=store):
                self.assertTrue(job_activates(record, {'store': store, 'verify': 'success'}))
                self.assertFalse(job_activates(record, {'store': store, 'verify': 'success'}, workflow_cancelled=True))
        for verify in ('skipped', 'failure', 'cancelled'):
            with self.subTest(verify=verify):
                self.assertFalse(job_activates(record, {'store': 'skipped', 'verify': verify}))

    def test_each_release_prerequisite_failure_and_independent_cancellation_notifies(self):
        failed = workflow_job('build-release.yml', 'failed')
        self.assertIn('reserve_quote_retry', failed['needs'])
        for state in ('failure', 'cancelled'):
            for name in set(failed['needs']) - {'admit', 'reconcile_input'}:
                with self.subTest(job=name, result=state):
                    results = {name: state}
                    self.assertTrue(job_activates(failed, results))
                    self.assertFalse(job_activates(failed, results, workflow_cancelled=True))
                    self.assertFalse(job_activates(failed, results, **{'github.ref': 'refs/heads/review/test'}))
                    self.assertFalse(job_activates(failed, results, **{'inputs.preflight_only': True}))
        for state in ('success', 'skipped'):
            self.assertFalse(job_activates(failed, dict.fromkeys(failed['needs'], state)))
        block = failed['block']
        self.assertIn('QUOTE_RESERVATION: ${{ needs.reserve_quote_retry.result }}', block)
        self.assertIn('The protected one-use retry reservation failed', block)

    def test_cancellation_after_publication_keeps_recovery_evidence_and_blocks_success_notice(self):
        workflow = 'build-release.yml'
        failed = workflow_job(workflow, 'failed')
        for stage in ('verify_publication', 'record_integration'):
            results = {'publish': 'success', stage: 'cancelled'}
            self.assertTrue(job_activates(failed, results))
            self.assertFalse(job_activates(workflow_job(workflow, 'notify'), results))
        self.assertIn('"$PUBLIC_VERIFICATION" == cancelled', failed['block'])
        self.assertIn('"$INTEGRATION" == cancelled', failed['block'])
        self.assertIn('needs.publish.outputs.attestation_id || needs.reconcile.outputs.attestation_id', failed['block'])

    def test_diagnostic_runs_cannot_displace_pending_production_runs(self):
        release = concurrency_settings(workflow_blocks('build-release.yml')[0])
        self.assertEqual(release['queue'], 'max')
        self.assertNotEqual(release.get('cancel-in-progress'), 'true')
        defaults = {'inputs.validation_only': False, 'inputs.preflight_only': False,
                    'github.ref': 'refs/heads/main', 'github.ref_protected': True}
        production = evaluate_expression(release['group'], defaults)
        self.assertEqual(production, evaluate_expression(release['group'], dict(defaults, **{
            'inputs.reconciliation_run': '123'})))
        for change in ({'inputs.validation_only': True}, {'inputs.preflight_only': True},
                       {'github.ref': 'refs/heads/review/test'},
                       {'github.ref': 'refs/heads/Main', 'github.ref_protected': False}):
            self.assertNotEqual(production, evaluate_expression(release['group'], dict(defaults, **change)))
        for workflow in ('upgrade-acceptance.yml', 'verify-signing-environment.yml'):
            diagnostic = concurrency_settings(workflow_blocks(workflow)[0])
            self.assertNotEqual(production, diagnostic.get('group'))

    def test_full_upgrade_simulation_fails_before_preparation_while_signing_is_paused(self):
        workflow = 'upgrade-acceptance.yml'
        _, jobs = workflow_blocks(workflow)
        blocked = re.search(r'^        if: (.+)$', jobs['admit'], re.M)[1]
        for main, ready, should_block in (('true', 'false', True), ('true', '', True),
                                          ('true', 'true', False), ('', 'false', False)):
            with self.subTest(main=main, ready=ready):
                self.assertEqual(should_block, evaluate_expression(blocked, {
                    'steps.ref.outputs.main': main, 'vars.PRODUCTION_SIGNING_READY': ready,
                }))
        self.assertIn('          exit 1\n', jobs['admit'])
        self.assertIn('    needs: admit\n', jobs['prepare'])
        self.assertTrue(job_activates(workflow_job(workflow, 'failed'), {'admit': 'failure'}))
        self.assertFalse(job_activates(workflow_job(workflow, 'failed'), {
            'admit': 'success', 'prepare': 'success', 'unsigned': 'success', 'sign': 'skipped',
        }))

    def test_discovery_dispatch_keeps_only_admitted_runs_in_the_serial_queue(self):
        header, jobs = workflow_blocks('sync-upstream.yml')
        self.assertFalse(concurrency_settings(header))
        discovery = workflow_job('sync-upstream.yml', 'discover')
        settings = concurrency_settings(discovery['block'], indent=4)
        self.assertEqual(settings.get('queue'), 'max')
        self.assertEqual(settings['cancel-in-progress'], 'false')
        self.assertIn('  schedule:\n', header)
        self.assertIn('    branches: [main]', header)
        self.assertIn('  workflow_dispatch:\n', header)
        self.assertEqual(settings['group'], 'zec-private-sync')
        self.assertIn('uses: ./.github/workflows/sync-upstream-main.yml', jobs['discover'])
        self.assertIn('build', workflow_blocks('sync-upstream-main.yml')[1])

    def test_fixture_dispatch_keeps_accepted_recovery_pending_behind_regular_runs(self):
        header, _ = workflow_blocks('preserve-hosted-fixture.yml')
        self.assertFalse(concurrency_settings(header))
        call = workflow_job('preserve-hosted-fixture.yml', 'run_main')
        self.assertIn('admit', call['needs'])
        settings = concurrency_settings(call['block'], indent=4)
        self.assertEqual(settings['group'], 'preserve-hosted-fixture')
        self.assertEqual(settings.get('queue'), 'max')
        self.assertEqual(settings['cancel-in-progress'], 'false')

    def test_exact_ref_output_controls_privileged_callers_and_queues(self):
        consumers = (
            ('sync-upstream.yml', ('discover',)),
            ('build-release.yml', ('admit_hosted', 'signing_smoke', 'publish', 'failed')),
            ('custom-release.yml', ('build',)),
            ('upgrade-acceptance.yml', ('sign',)),
            ('verify-signing-environment.yml', ('verify-key',)),
        )
        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp, 'ref-output')
            for workflow, jobs in consumers:
                gate = re.search(r'(?m)^        run: \|\n((?:^ {10}[^\n]*\n|^\n)*)',
                                 workflow_blocks(workflow)[1]['admit'])[1]
                gate = '\n'.join(line[10:] for line in gate.splitlines())
                for ref in ('refs/heads/main', 'refs/heads/Main', 'REFS/HEADS/MAIN', 'refs/tags/main'):
                    with self.subTest(workflow=workflow, ref=ref):
                        output.write_text('')
                        subprocess.run([sys.executable, '-B', '-c', gate], check=True, timeout=15,
                                       env=dict(os.environ, GITHUB_REF=ref, GITHUB_OUTPUT=str(output)))
                        allowed = ref == 'refs/heads/main'
                        self.assertEqual(output.read_text(), 'main=true\n' if allowed else '')
                        values = {
                            'github.ref': ref, 'github.repository': 'Codely-Solutions/zec-private',
                            'inputs.operation': 'publish', 'needs.admit.outputs.main': 'true' if allowed else '',
                            'needs.preflight.outputs.signing_changed': 'true',
                            'needs.admit_hosted.outputs.quote_receipt_id': '71',
                            'needs.admit_hosted.outputs.core_receipt_id': '72',
                        }
                        for job in jobs:
                            with self.subTest(job=job):
                                statuses = dict(admit='success', admit_hosted='success', preflight='success',
                                                signing_smoke='success', emulator='failure')
                                self.assertEqual(job_activates(workflow_job(workflow, job), statuses, **values), allowed)

    def test_graph_and_fixture_dispatches_leave_the_main_pending_slot_available(self):
        main, repo = 'refs/heads/main', 'Codely-Solutions/zec-private'
        self.assertTrue(evaluate_expression("github.ref == 'refs/heads/main'", {'github.ref': 'refs/heads/Main'}))
        for workflow, entry in (('dependency-graph.yml', 'resolve'), ('preserve-hosted-fixture.yml', 'select')):
            with self.subTest(workflow=workflow), tempfile.TemporaryDirectory() as temp:
                header, jobs = workflow_blocks(workflow)
                self.assertFalse(concurrency_settings(header))
                self.assertIn('permissions: {}', header)
                self.assertNotIn('permissions:', jobs['admit'])
                self.assertNotIn('uses:', jobs['admit'])
                self.assertIn('shell: python', jobs['admit'])
                gate = re.search(r'(?ms)^        run: \|\n(.*)', jobs['admit'])[1]
                gate = '\n'.join(line[10:] for line in gate.splitlines())
                protected = workflow_job(workflow, 'run_main')
                self.assertEqual(protected['needs'], ['admit'])
                settings = concurrency_settings(protected['block'], indent=4)
                group = settings['group']
                pending = {}
                variants = [main, 'refs/heads/review/test', 'refs/heads/Main', 'REFS/HEADS/MAIN', 'refs/tags/main', main]
                for ref, label in zip(variants, ['pending-main', 'branch', 'variant', 'caps', 'tag', 'later-main']):
                    output = Path(temp, 'output')
                    output.write_text('')
                    subprocess.run([sys.executable, '-B', '-c', gate], check=True, timeout=15,
                                   env=dict(os.environ, GITHUB_REF=ref, GITHUB_REPOSITORY=repo,
                                            GITHUB_OUTPUT=str(output)))
                    expected = ref == main
                    self.assertEqual(output.read_text(), 'main=true\n' if expected else '')
                    allowed = evaluate_expression(protected['if'], {
                        'needs.admit.outputs.main': 'true' if expected else '',
                    })
                    self.assertEqual(allowed, expected)
                    if allowed:
                        pending[group] = label
                    if label not in ('pending-main', 'later-main'):
                        self.assertEqual(pending[group], 'pending-main')
                self.assertEqual(pending[group], 'later-main')
                self.assertEqual(settings['cancel-in-progress'], 'false')
                self.assertIn('  workflow_dispatch:', header)
                self.assertIn('    branches: [main]', header)
                called = re.search(r'^    uses: \./\.github/workflows/(.+)$', jobs['run_main'], re.M)[1]
                called_header, called_jobs = workflow_blocks(called)
                self.assertIn('  workflow_call:', called_header)
                self.assertIn(entry, called_jobs)
                self.assertIn('    needs: '+entry, called_jobs['submit' if entry == 'resolve' else 'store'])
                if entry == 'select':
                    self.assertIn('  schedule:', header)
                    output.write_text('')
                    subprocess.run([sys.executable, '-B', '-c', gate], check=True, timeout=15,
                                   env=dict(os.environ, GITHUB_REF=main, GITHUB_REPOSITORY='another/zec-private',
                                            GITHUB_OUTPUT=str(output)))
                    self.assertEqual(output.read_text(), '')

    def test_graph_push_filters_and_classifier_cover_retained_lockfiles(self):
        repository = Path(__file__).resolve().parents[1]
        paths = subprocess.check_output(['git', 'ls-files', '*.lockfile'], cwd=repository, text=True).splitlines()
        self.assertIn('buildscript-gradle.lockfile', paths)
        self.assertIn('buildSrc/buildscript-gradle.lockfile', paths)
        header, _ = workflow_blocks('dependency-graph.yml')
        patterns = re.findall(r"^      - '?([^'\n]+)'?$", header, re.M)
        for path in paths:
            with self.subTest(path=path):
                self.assertTrue(any(fnmatch.fnmatchcase(path, pattern) or
                                    pattern.startswith('**/') and fnmatch.fnmatchcase(path, pattern[3:])
                                    for pattern in patterns))
                self.assertIn('needs provenance', classify_paths([{'filename': path, 'status': 'modified'}], 1))
        historic = subprocess.check_output(['git', 'diff-tree', '--no-commit-id', '--name-only', '-r', '68abf115f'],
                                           cwd=repository, text=True).splitlines()
        self.assertEqual([path for path in historic if path in paths], ['buildscript-gradle.lockfile'])

    def test_all_protected_signing_jobs_share_one_non_replacing_queue(self):
        jobs = {}
        for workflow in ('build-release.yml', 'upgrade-acceptance.yml', 'verify-signing-environment.yml'):
            header, blocks = workflow_blocks(workflow)
            self.assertNotEqual(concurrency_settings(header).get('group'), 'zec-private-release')
            for name, block in blocks.items():
                if 'environment: production-signing' in block:
                    jobs[(workflow, name)] = concurrency_settings(block, indent=4)
        self.assertEqual(set(jobs), {('build-release.yml', 'signing_smoke'), ('build-release.yml', 'publish'),
                                    ('build-release.yml', 'resume_draft'), ('upgrade-acceptance.yml', 'sign'),
                                    ('verify-signing-environment.yml', 'verify-key')})
        self.assertTrue(all(settings == {'group': 'zec-private-release', 'queue': 'max'}
                            for settings in jobs.values()))

    def test_issue_writers_share_one_non_replacing_queue(self):
        for workflow, name in (('build-release.yml', 'failed'), ('build-release.yml', 'notify'),
                               ('build-release.yml', 'validation_recovered'), ('sync-upstream-main.yml', 'blocked'),
                               ('sync-upstream-main.yml', 'discovery_recovered')):
            block = workflow_job(workflow, name)['block']
            self.assertEqual(concurrency_settings(block, indent=4), {'group': 'zec-private-blocker', 'queue': 'max'})
            self.assertIn('BLOCKER_OPERATION:', block)
            self.assertIn('BLOCKER_CANDIDATE:', block)

    def test_failed_retry_reservation_notifies_without_opening_quote_or_publication_gates(self):
        results = dict(admit_hosted='success', preflight='success', signing_smoke='skipped',
                       quote_bridge='success', reserve_quote_retry='failure')
        self.assertTrue(job_activates(workflow_job('build-release.yml', 'failed'), results))
        self.assertFalse(job_activates(workflow_job('build-release.yml', 'hosted_quotes'), results))
        self.assertFalse(job_activates(workflow_job('build-release.yml', 'publish'), results))
        results['reserve_quote_retry'] = 'success'
        self.assertTrue(job_activates(workflow_job('build-release.yml', 'hosted_quotes'), results))
        self.assertFalse(job_activates(workflow_job('build-release.yml', 'publish'), results))
        results['hosted_quotes'] = 'success'
        self.assertTrue(job_activates(workflow_job('build-release.yml', 'publish'), results))

    def test_watcher_and_preparation_failures_notify_independently(self):
        blocked = workflow_job('sync-upstream-main.yml', 'blocked')
        self.assertEqual(['maintenance', 'prepare'], blocked['needs'])
        for results in ({'maintenance': 'failure', 'prepare': 'skipped'},
                        {'maintenance': 'success', 'prepare': 'failure'},
                        {'maintenance': 'cancelled', 'prepare': 'skipped'},
                        {'maintenance': 'success', 'prepare': 'cancelled'}):
            with self.subTest(results=results):
                self.assertTrue(job_activates(blocked, results))
                self.assertFalse(job_activates(blocked, results,
                                              **{'github.ref': 'refs/heads/review/test'}))
                self.assertFalse(job_activates(blocked, results, workflow_cancelled=True))
        for state in ('success', 'skipped'):
            self.assertFalse(job_activates(blocked, dict(maintenance=state, prepare='skipped')))
        self.assertIn('MAINTENANCE: ${{ needs.maintenance.result }}', blocked['block'])
        self.assertIn('The watcher failed before candidate preparation', blocked['block'])

    def test_read_only_watcher_has_no_shared_cancellation_group(self):
        text = (Path(__file__).resolve().parents[1]/'.github/workflows/maintenance-watch.yml').read_text()
        self.assertNotRegex(text, r'(?m)^\s*concurrency:')
        self.assertIn("github.event.pull_request.user.login == 'dependabot[bot]'", text)
        self.assertIn('contents: read', text)
        self.assertNotIn('contents: write', text)

    def test_verified_recovery_notification_follows_integration_only(self):
        notification = workflow_job('build-release.yml', 'notify')
        for state in ('failure', 'cancelled', 'skipped'):
            self.assertFalse(job_activates(notification, dict(record_integration=state)))
        self.assertTrue(job_activates(notification, dict(record_integration='success')))
        self.assertFalse(job_activates(notification, dict(record_integration='success'), workflow_cancelled=True))
        self.assertIn("RECOVERY_VERIFIED: 'true'", notification['block'])

    def test_reconciliation_notification_uses_resolved_selector_after_either_dispatch_form(self):
        workflow = 'build-release.yml'
        notification = workflow_job(workflow, 'notify')['block']
        failure = workflow_job(workflow, 'failed')['block']
        reconcile = workflow_blocks(workflow)[1]['reconcile']
        self.assertIn('attestation_attempt: ${{ steps.resolve.outputs.attestation_attempt }}', reconcile)

        def selector(block, **values):
            expression = re.search(r'^\s+BLOCKER_CANDIDATE: (.+)$', block, re.M)[1]
            return evaluate_expression(expression, values)

        for attempt, artifact in (('', ''), ('1', '73')):
            with self.subTest(attempt=attempt, artifact=artifact):
                inputs = {'inputs.reconciliation_run': '7', 'inputs.reconciliation_attempt': attempt,
                          'inputs.reconciliation_artifact': artifact, 'needs.reconcile.outputs.attestation_attempt': '',
                          'needs.reconcile.outputs.attestation_id': '', 'needs.reconcile_input.result': 'success'}
                verified = dict(inputs, **{'needs.reconcile.outputs.attestation_attempt': '1',
                                           'needs.reconcile.outputs.attestation_id': '73'})
                self.assertEqual(selector(failure, **inputs), f'publisher:7:{attempt}:{artifact}')
                self.assertEqual(selector(failure, **verified), 'publisher:7:1:73')
                self.assertEqual(selector(notification, **verified), 'publisher:7:1:73')

    def test_reconciliation_selector_outcome_controls_publisher_blockers(self):
        with patch_environment(GITHUB_REPOSITORY='Codely-Solutions/zec-private'):
            from reconcile_release import main as reconcile
        from test_notify import NotifyTest

        workflow = 'build-release.yml'
        admission = workflow_job(workflow, 'reconcile_input')
        failed = workflow_job(workflow, 'failed')
        recovered = workflow_job(workflow, 'notify')

        def field(job, key, values):
            return evaluate_expression(re.search(r'^          '+key+r': (.+)$', job['block'], re.M)[1], values)

        self.assertIn("CHECK_RECONCILIATION_SELECTOR: 'true'", admission['block'])
        self.assertIn('python3 -B .private/reconcile_release.py', admission['block'])
        self.assertIn("if: steps.selector.outputs.invalid == 'true'\n        run: exit 1", admission['block'])
        for run, attempt, artifact, draft, conflict, valid in (
            ('7', '1', '', False, False, False), ('7', '', '73', False, False, False),
            ('7', '01', '73', False, False, False), ('7', '1', 'invalid', False, False, False),
            ('bad', '', '', False, False, False), ('', '1', '', False, False, False),
            ('7', '', '', True, False, False), ('7', '1', '73', False, True, False),
            ('7', '', '', False, False, True), ('7', '1', '73', False, False, True),
            ('7', '1', '73', True, False, True),
        ):
            with self.subTest(run=run, attempt=attempt, artifact=artifact, draft=draft):
                inputs = {'inputs.reconciliation_run': run, 'inputs.reconciliation_attempt': attempt,
                          'inputs.reconciliation_artifact': artifact, 'inputs.resume_draft': draft,
                          'needs.reconcile.outputs.attestation_attempt': '',
                          'needs.reconcile.outputs.attestation_id': '',
                          'needs.publish.outputs.attestation_id': '', 'inputs.source_sha': '',
                          'inputs.candidate_run': ''}
                self.assertTrue(job_activates(admission, {}, **inputs))
                with tempfile.TemporaryDirectory() as temporary:
                    output = Path(temporary)/'output'
                    with patch_environment(dict(CHECK_RECONCILIATION_SELECTOR='true', RECONCILIATION_RUN=run,
                                                RECONCILIATION_ATTEMPT=attempt, RECONCILIATION_ARTIFACT=artifact,
                                                RESUME_DRAFT=str(draft).lower(), GITHUB_OUTPUT=str(output),
                                                CONFLICTING_INPUTS=str(conflict).lower())), \
                            patch('reconcile_release.gh', side_effect=AssertionError('Unexpected remote I/O')), \
                            patch('builtins.print'):
                        reconcile()
                    invalid = output.read_text().strip() if output.exists() else ''
                self.assertEqual(invalid, '' if valid else 'invalid=true')
                inputs['needs.reconcile_input.outputs.invalid'] = invalid.removeprefix('invalid=')
                inputs['needs.reconcile_input.result'] = 'success' if valid else 'failure'
                notify_failure = job_activates(failed, dict(reconcile='failure' if valid else 'skipped',
                                               reconcile_input=inputs['needs.reconcile_input.result']), **inputs)
                self.assertEqual(notify_failure, valid)
                fixture = NotifyTest()
                fixture.setUp()
                fixture.run_notice('Unrelated blocker', BLOCKER_CANDIDATE='unrelated', NTFY_URL='')
                if notify_failure:
                    fixture.run_notice('Reconciliation stopped', BLOCKER_OPERATION='reconciliation',
                                       MAKE_ISSUE=field(failed, 'MAKE_ISSUE', inputs),
                                       BLOCKER_CANDIDATE=field(failed, 'BLOCKER_CANDIDATE', inputs),
                                       BLOCKER_ATTESTATION=field(failed, 'BLOCKER_ATTESTATION', inputs), NTFY_URL='')
                self.assertEqual(len(fixture.blockers()), 2 if valid else 1)

                verified = dict(inputs, **{'inputs.reconciliation_run': '7',
                                           'needs.reconcile.outputs.attestation_attempt': '1',
                                           'needs.reconcile.outputs.attestation_id': '73'})
                fixture.run_notice('Exact publisher verified', GITHUB_RUN_ID='21', MAKE_ISSUE='',
                                   RECOVERY_VERIFIED='true', BLOCKER_OPERATION='reconciliation', NTFY_URL='',
                                   BLOCKER_CANDIDATE=field(recovered, 'BLOCKER_CANDIDATE', verified),
                                   BLOCKER_ATTESTATION=field(recovered, 'BLOCKER_ATTESTATION', verified))
                self.assertEqual(set(fixture.blockers()), {('release', 'unrelated', '')})

    def test_operational_reconciliation_admission_failure_sends_a_notice_without_publisher_scope(self):
        from test_notify import NotifyTest

        failed = workflow_job('build-release.yml', 'failed')
        self.assertIn('reconciliation admission result is $RECONCILIATION_ADMISSION', failed['block'])
        for result in ('failure', 'cancelled'):
            for run in ('7', 'unvalidated'):
                with self.subTest(result=result, run=run):
                    inputs = {'inputs.reconciliation_run': run, 'inputs.reconciliation_attempt': '1',
                              'inputs.reconciliation_artifact': '73', 'inputs.resume_draft': False,
                              'inputs.source_sha': '', 'inputs.candidate_run': '', 'github.sha': 'controller',
                              'needs.reconcile_input.result': result, 'needs.reconcile_input.outputs.invalid': ''}
                    jobs = dict(reconcile_input=result)
                    self.assertTrue(job_activates(failed, jobs, **inputs))
                    self.assertFalse(job_activates(failed, jobs, workflow_cancelled=True, **inputs))
                    self.assertFalse(job_activates(failed, jobs, **inputs, **{'github.ref': 'refs/heads/Main'}))

                    def field(key):
                        return evaluate_expression(re.search(r'^          '+key+r': (.+)$', failed['block'], re.M)[1],
                                                   inputs)

                    self.assertEqual(field('BLOCKER_CANDIDATE'), 'controller')
                    fixture = NotifyTest()
                    fixture.setUp()
                    fixture.run_notice('Reconciliation admission stopped', MAKE_ISSUE=field('MAKE_ISSUE'),
                                       BLOCKER_OPERATION='reconciliation', BLOCKER_CANDIDATE=field('BLOCKER_CANDIDATE'))
                    self.assertEqual(fixture.commands, [])
                    self.assertEqual(fixture.blockers(), {})
                    self.assertEqual(len(fixture.messages), 1)
                    self.assertIn('Reconciliation admission stopped', fixture.messages[0])

    def test_admitted_draft_recovery_checks_readiness_before_entering_signing(self):
        workflow = 'build-release.yml'
        gate = workflow_job(workflow, 'draft_readiness')
        signing = workflow_job(workflow, 'resume_draft')
        failed = workflow_job(workflow, 'failed')
        values = {'inputs.resume_draft': True, 'inputs.reconciliation_run': '7',
                  'inputs.reconciliation_attempt': '1', 'inputs.reconciliation_artifact': '53',
                  'inputs.candidate_run': '', 'github.event_name': 'workflow_dispatch'}
        self.assertTrue(job_activates(gate, dict(reconcile_input='success'), **values))
        self.assertFalse(job_activates(gate, dict(reconcile_input='failure'), **values))
        self.assertNotIn('environment:', gate['block'])
        self.assertNotIn('secrets.', gate['block'])
        self.assertIn('actions: read', gate['block'])
        self.assertIn('contents: read', gate['block'])
        self.assertNotIn(': write', gate['block'])
        self.assertIn("CHECK_DRAFT_LIFETIME: 'true'", gate['block'])
        self.assertIn('"$SIGNING_READY" != true', gate['block'])
        self.assertFalse(job_activates(signing, dict(reconcile_input='success', draft_readiness='failure'), **values))
        self.assertTrue(job_activates(failed, dict(reconcile_input='success', draft_readiness='failure'), **values))
        self.assertTrue(job_activates(signing, dict(reconcile_input='success', draft_readiness='success'), **values))
        self.assertIn('Open the readiness job to check signing availability', failed['block'])
        self.assertIn("the original publisher's evidence", failed['block'])

    def test_explicit_publication_admits_to_credential_free_readiness_before_preflight(self):
        workflow = 'build-release.yml'
        admit = workflow_blocks(workflow)[1]['admit']
        readiness = re.search(r'Require signing readiness for publication requests\n        if: (.+)', admit)[1]
        self.assertNotIn('secrets.', admit)
        self.assertNotIn('environment:', admit)
        inputs = {'steps.ref.outputs.main': 'true', 'inputs.validation_only': False, 'inputs.preflight_only': False,
                  'inputs.reconciliation_run': '', 'inputs.reconciliation_attempt': '',
                  'inputs.reconciliation_artifact': '', 'inputs.resume_draft': False,
                  'vars.PRODUCTION_SIGNING_READY': ''}
        # Bind the step output explicitly; the job-expression helper only substitutes job contexts.
        readiness = readiness.replace('steps.ref.outputs.main', repr(inputs['steps.ref.outputs.main']))
        self.assertTrue(evaluate_expression(readiness, inputs))
        for name, value in (('validation_only', True), ('preflight_only', True), ('reconciliation_run', '7')):
            self.assertFalse(evaluate_expression(readiness, dict(inputs, **{f'inputs.{name}': value})))
        self.assertFalse(evaluate_expression(readiness, dict(inputs, **{'vars.PRODUCTION_SIGNING_READY': 'true'})))
        preflight = workflow_job(workflow, 'preflight')
        self.assertFalse(job_activates(preflight, dict(admit='failure'), **{'inputs.hosted': False}))
        self.assertTrue(job_activates(preflight, dict(admit='success'), **{'inputs.hosted': False}))
        custom = workflow_job('custom-release.yml', 'build')
        custom_admission = workflow_blocks('custom-release.yml')[1]['admit']
        self.assertIn('Validate the custom operation and selectors', custom_admission)
        self.assertIn('run: python3 -B .private/custom_release.py', custom_admission)
        self.assertIn('      custom_caller: true\n', custom['block'])
        self.assertIn('admit', custom['needs'])
        for operation in ('publish', 'recover', 'preflight'):
            self.assertTrue(job_activates(custom, dict(admit='success'), **{
                'inputs.operation': operation, 'vars.PRODUCTION_SIGNING_READY': '',
                'github.repository': 'Codely-Solutions/zec-private',
            }))

    def test_validation_builds_stay_independent_of_paused_signing(self):
        workflow = 'build-release.yml'
        preflight = workflow_job(workflow, 'preflight')
        wiring = re.search(r'Select signing smoke from trusted wiring\n        if: (.+)', preflight['block'])[1]
        smoke = workflow_job(workflow, 'signing_smoke')
        jobs = dict(admit='success', preflight='success', admit_hosted='skipped')
        values = {'inputs.validation_only': True, 'inputs.hosted': False, 'inputs.recover_run': '',
                  'inputs.candidate_run': '', 'inputs.build_emulator': True,
                  'needs.admit.outputs.main': 'true', 'needs.preflight.outputs.signing_changed': 'true'}
        for readiness in ('', 'false', 'true'):
            with self.subTest(readiness=readiness):
                current = dict(values, **{'vars.PRODUCTION_SIGNING_READY': readiness})
                self.assertEqual(evaluate_expression(wiring, current), readiness == 'true')
                self.assertEqual(job_activates(smoke, jobs, **current), readiness == 'true')
                self.assertIn('!cancelled()', smoke['if'])
                self.assertFalse(job_activates(smoke, dict(jobs, preflight='failure'), **current))
                self.assertFalse(job_activates(smoke, dict(jobs, admit='failure'), **current))
                self.assertFalse(job_activates(smoke, jobs, workflow_cancelled=True, **current))
                if readiness != 'true':
                    unsigned = dict(current, **{'needs.preflight.outputs.signing_changed': ''})
                    available = dict(jobs, signing_smoke='skipped')
                    for job in ('unsigned', 'emulator'):
                        self.assertTrue(job_activates(workflow_job(workflow, job), available, **unsigned))
                    self.assertFalse(job_activates(workflow_job(workflow, 'publish'), available, **unsigned))
        for preflight_only in (False, True):
            current = dict(values, **{'inputs.validation_only': False, 'inputs.preflight_only': preflight_only,
                                      'vars.PRODUCTION_SIGNING_READY': 'true' if not preflight_only else ''})
            self.assertTrue(evaluate_expression(wiring, current))
            self.assertTrue(job_activates(smoke, jobs, **current))
            foreign = dict(current, **{'github.ref': 'refs/heads/review/test', 'needs.admit.outputs.main': ''})
            self.assertFalse(evaluate_expression(wiring, foreign))
            self.assertFalse(job_activates(smoke, jobs, **foreign))

    def test_promotion_conflicts_fail_before_build_or_signing_without_notifying(self):
        workflow = 'build-release.yml'
        admit = workflow_blocks(workflow)[1]['admit']
        conflict = re.search(r'Identify conflicting promotion options\n        if: (.+)', admit)[1]
        reject = re.search(r'Reject conflicting promotion options\n        if: (.+)', admit)[1]
        values = {'steps.ref.outputs.main': 'true', 'inputs.candidate_run': '7',
                  'inputs.validation_only': False, 'inputs.build_emulator': False}
        self.assertFalse(evaluate_expression(conflict, values))
        for option in ('validation_only', 'build_emulator'):
            with self.subTest(option=option):
                self.assertTrue(evaluate_expression(conflict, dict(values, **{f'inputs.{option}': True})))
                self.assertFalse(evaluate_expression(conflict, dict(values, **{f'inputs.{option}': True,
                                                                              'inputs.candidate_run': ''})))
        self.assertTrue(evaluate_expression(reject, {'steps.selector.outputs.invalid': 'true'}))
        self.assertIn('          exit 1\n', admit.split('Reject conflicting promotion options', 1)[1])
        failed = dict(admit='failure')
        for job in ('preflight', 'promotion', 'publish', 'signing_smoke'):
            self.assertFalse(job_activates(workflow_job(workflow, job), failed))
        self.assertFalse(job_activates(workflow_job(workflow, 'failed'), failed, **{
            'needs.admit.outputs.main': 'true', 'needs.admit.outputs.invalid': 'true'}))

    def test_integration_uses_the_attempt_that_produced_the_attestation(self):
        workflow = 'build-release.yml'
        publisher = workflow_job(workflow, 'publish')['block']
        integration = workflow_job(workflow, 'record_integration')['block']
        self.assertIn('attestation_attempt: ${{ steps.publication.outputs.attestation_attempt }}', publisher)
        expression = re.search(r'^          ATTESTATION_ATTEMPT: (.+)$', integration, re.M)[1]
        values = {'github.run_attempt': 3, 'needs.publish.outputs.attestation_attempt': '1',
                  'needs.reconcile.outputs.attestation_attempt': ''}
        self.assertEqual(evaluate_expression(expression, values), '1')
        self.assertEqual(evaluate_expression(expression, dict(values, **{
            'needs.publish.outputs.attestation_attempt': '', 'needs.reconcile.outputs.attestation_attempt': '2',
        })), '2')

    def test_discovery_recovery_requires_watcher_and_preparation_success(self):
        recovery = workflow_job('sync-upstream-main.yml', 'discovery_recovered')
        passed = dict(maintenance='success', prepare='success')
        self.assertTrue(job_activates(recovery, passed))
        self.assertFalse(job_activates(recovery, passed, workflow_cancelled=True))
        self.assertFalse(job_activates(recovery, passed, **{'github.ref': 'refs/heads/review/test'}))
        for job in recovery['needs']:
            for result in ('failure', 'cancelled', 'skipped'):
                self.assertFalse(job_activates(recovery, dict(passed, **{job: result})))
        self.assertIn("RECOVERY_VERIFIED: 'true'", recovery['block'])
        self.assertIn('BLOCKER_OPERATION: discovery', recovery['block'])
        self.assertIn('BLOCKER_CANDIDATE: ${{ github.sha }}', recovery['block'])
        self.assertNotIn('NTFY_URL', recovery['block'])

    def test_validation_recovery_requires_the_unsigned_and_requested_emulator_jobs(self):
        recovery = workflow_job('build-release.yml', 'validation_recovered')
        validation = {'inputs.validation_only': True}
        both = dict(unsigned='success', emulator='success')
        unsigned = dict(unsigned='success', emulator='skipped')
        self.assertTrue(job_activates(recovery, both, **validation, **{'inputs.build_emulator': True}))
        self.assertTrue(job_activates(recovery, unsigned, **validation))
        self.assertFalse(job_activates(recovery, unsigned, **validation, **{'inputs.build_emulator': True}))
        self.assertFalse(job_activates(recovery, both, **validation, **{'inputs.preflight_only': True}))
        self.assertFalse(job_activates(recovery, both, **validation, **{'github.ref': 'refs/heads/review/test'}))
        self.assertFalse(job_activates(recovery, both, **validation, workflow_cancelled=True))
        self.assertFalse(job_activates(recovery, both))
        for result in ('failure', 'cancelled'):
            self.assertFalse(job_activates(recovery, dict(both, emulator=result), **validation))
            self.assertFalse(job_activates(recovery, dict(both, unsigned=result), **validation))
        self.assertIn("RECOVERY_VERIFIED: 'true'", recovery['block'])
        self.assertIn('BLOCKER_OPERATION: validation', recovery['block'])
        self.assertIn('BLOCKER_VALIDATION_EMULATOR: ${{ inputs.build_emulator }}', recovery['block'])
        self.assertNotIn('NTFY_URL', recovery['block'])

    def test_delayed_timer_is_quiet_without_blocking_live_discovery(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            environment = {'GITHUB_OUTPUT': str(root/'output'), 'GITHUB_STEP_SUMMARY': str(root/'summary')}
            repository = {'has_pull_requests': True, 'pull_request_creation_policy': 'collaborators_only'}
            with patch_environment(environment), patch('maintenance_watch.pending_recovery', return_value=None), \
                    patch('maintenance_watch.api', side_effect=[repository, {'state': 'active'},
                          {'workflow_runs': []}, []]) as api, patch('builtins.print') as emit, \
                    patch('maintenance_watch.window', return_value=None):
                main()
                self.assertEqual(api.call_count, 4)
                self.assertIn('schedule is delayed', emit.call_args.args[0])
                self.assertNotIn('::warning::', emit.call_args.args[0])
                self.assertEqual('monthly_cutoff=none\n', (root/'output').read_text())

    def test_monthly_cutoff_reaches_preparation_and_both_fresh_release_checks(self):
        workflows = Path(__file__).resolve().parents[1] / '.github/workflows'
        watcher = (workflows / 'maintenance-watch.yml').read_text()
        discover = (workflows / 'sync-upstream-main.yml').read_text()
        build = (workflows / 'build-release.yml').read_text()
        self.assertIn('monthly_cutoff: ${{ steps.classify.outputs.monthly_cutoff }}', watcher)
        self.assertIn('value: ${{ jobs.watch.outputs.monthly_cutoff }}', watcher)
        self.assertIn('WATCHED_MONTHLY_CUTOFF: ${{ needs.maintenance.outputs.monthly_cutoff }}', discover)
        self.assertIn('monthly_cutoff: ${{ needs.maintenance.outputs.monthly_cutoff }}', discover)
        self.assertEqual(build.count('SELECTED_MONTHLY_CUTOFF: ${{ inputs.monthly_cutoff }}'), 2)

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

    def test_monthly_watch_selects_the_highest_eligible_wrapper_from_a_later_page(self):
        prefix = 'repos/Codely-Solutions/zec-private'
        created = '2026-11-25T07:00:00+00:00'
        cutoff = dt.datetime.fromisoformat('2026-12-01T09:00:00+00:00')
        base = 'a' * 40
        heads = {1: 'b' * 40, 101: 'c' * 40}
        drafts = [{'number': n, 'state': 'open', 'draft': True} for n in range(2, 101)]
        repository = {'id': 7, 'has_pull_requests': True, 'pull_request_creation_policy': 'collaborators_only'}
        proposals = {number: dict(
            number=number, state='open', draft=False, changed_files=1, created_at=created,
            user={'login': 'dependabot[bot]', 'type': 'Bot'},
            head={'repo': {'id': 7}, 'ref': f'dependabot/gradle/wrapper-{number}', 'sha': head},
            base={'repo': {'id': 7}, 'ref': 'main', 'sha': base},
        ) for number, head in heads.items()}
        paths = {
            prefix: repository,
            f'{prefix}/actions/workflows/sync-upstream.yml': {'state': 'active'},
            f'{prefix}/actions/workflows/sync-upstream.yml/runs?event=schedule&per_page=1': {'workflow_runs': []},
            f'{prefix}/commits/main': {'sha': base},
        }
        query = f'{prefix}/pulls?state=open&sort=created&direction=asc&per_page=100&page='
        # The later proposal changed target, draft status and head after its listing row was observed.
        # Its current detail is the starting point for eligibility and exact head verification.
        listed = dict(proposals[101], draft=True, base={'ref': 'review/internal'}, head={'sha': 'd' * 40})
        paths.update({query + '1': [proposals[1]] + drafts, query + '2': [listed]})
        for number, head in heads.items():
            paths[f'{prefix}/pulls/{number}'] = proposals[number]
            paths[f'{prefix}/pulls/{number}/files?per_page=100'] = [
                {'filename': WRAPPER_PROPERTIES, 'status': 'modified'}
            ]
            paths[f'{prefix}/commits/{head}'] = {'commit': {'committer': {'date': created}}}

        with tempfile.TemporaryDirectory() as directory:
            target = Path(directory) / 'output'
            summary = Path(directory) / 'summary'
            with patch.dict(os.environ, {'GITHUB_SHA': base, 'GITHUB_OUTPUT': str(target),
                                         'GITHUB_STEP_SUMMARY': str(summary)}), \
                 patch('maintenance_watch.api', side_effect=paths.__getitem__), \
                 patch('maintenance_watch.pending_recovery', return_value=None), \
                 patch('maintenance_watch.window', return_value=cutoff), \
                 patch('maintenance_watch.verified_wrapper', side_effect=[('9.9.2', ''), ('9.9.3', '')]):
                main()
            self.assertEqual(f'monthly_cutoff={cutoff.isoformat()}\nproposal=101\nproposal_head={heads[101]}\n',
                             target.read_text())

    def test_proposal_listing_refuses_duplicates_and_an_unconfirmed_end(self):
        pages = [[{'number': n} for n in range(start, start + 100)] for start in range(1, 1001, 100)]
        with patch('maintenance_watch.api', side_effect=[pages[0], [{'number': 1}]]):
            with self.assertRaisesRegex(RuntimeError, 'inventory changed'):
                proposal_inventory('repos/fork/wallet')
        with patch('maintenance_watch.api', side_effect=pages) as api:
            with self.assertRaisesRegex(RuntimeError, 'bounded discovery window'):
                proposal_inventory('repos/fork/wallet')
            self.assertEqual(10, api.call_count)

    def test_proposal_listing_rejects_a_shifted_page_and_retries_with_the_complete_open_set(self):
        rows = [
            {'number': number, 'state': 'open', 'base': {'ref': 'main'}}
            for number in range(1, 102)
        ]

        def response(path):
            self.assertIn('state=open', path)
            self.assertNotIn('base=', path)
            page = int(path.rsplit('page=', 1)[1])
            eligible_rows = [row for row in rows if row['state'] == 'open']
            result = eligible_rows[(page - 1) * 100:page * 100]
            if page == 1:
                rows[0] = dict(rows[0], state='closed')
                rows[1] = dict(rows[1], base={'ref': 'review/internal'})
            return result

        with patch('maintenance_watch.api', side_effect=response) as api:
            with self.assertRaisesRegex(RuntimeError, 'inventory changed'):
                proposal_inventory('repos/fork/wallet')
            self.assertEqual(list(range(2, 102)), [p['number'] for p in proposal_inventory('repos/fork/wallet')])
            self.assertEqual(8, api.call_count)

    def test_proposal_listing_uses_one_request_for_a_short_open_page(self):
        rows = [{'number': 701}, {'number': 801}]
        with patch('maintenance_watch.api', return_value=rows) as api:
            self.assertEqual(rows, list(proposal_inventory('repos/fork/wallet')))
            api.assert_called_once_with(
                'repos/fork/wallet/pulls?state=open&sort=created&direction=asc&per_page=100&page=1'
            )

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
            (root/WRAPPER_PROPERTIES).write_text(old_properties, encoding='ascii', newline='\n')
            (root/'gradle.properties').write_bytes(b'ZCASH_VERSION_CODE=3234021\nZCASH_VERSION_NAME=3.19.0\n')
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
            open_detail = dict(
                state='open', draft=False, changed_files=1,
                user={'login': 'dependabot[bot]', 'type': 'Bot'},
                head={'repo': {'id': 7}, 'ref': 'dependabot/gradle/wrapper', 'sha': head},
                base={'repo': {'id': 7}, 'ref': 'main', 'sha': base},
            )
            detail = open_detail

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

            with patch_environment(environment), patch.object(prepare, 'ROOT', root), \
                    patch.object(prepare, 'git', side_effect=remote_git), \
                    patch.object(prepare.Metadata, 'api', side_effect=lambda path, **_: (
                        {'id': 7} if not path else [[{'tag_name': 'v3.19.0-private.21'}]])), \
                    patch.object(prepare, 'verified_wrapper', return_value=('9.9.2', new_properties)), \
                    patch('maintenance_watch.api', side_effect=lambda path: (
                        detail if '/pulls/' in path else {'sha': base})), \
                    patch.object(prepare, 'refresh_source', side_effect=refresh), patch('builtins.print') as output:
                original_run = subprocess.run

                def run(command, *args, **kwargs):
                    if command[:3] == ['gh', 'auth', 'setup-git']:
                        return subprocess.CompletedProcess(command, 0)
                    return original_run(command, *args, **kwargs)

                with patch.object(subprocess, 'run', side_effect=run):
                    detail = dict(open_detail, draft=True)
                    with self.assertRaisesRegex(ProposalChanged, 'changed during verification'):
                        prepare.prepare('2', head, base)
                    self.assertEqual({}, remote)
                    output.assert_not_called()
                    git('reset', '-q', '--hard', base)
                    detail = open_detail
                    prepare.prepare('2', head, base)
                    first = json.loads(output.call_args.args[0])
                    git('reset', '-q', '--hard', base)
                    prepare.prepare('2', head, base)
                    self.assertEqual(first, json.loads(output.call_args.args[0]))
                    git('reset', '-q', '--hard', base)
                    output.reset_mock()
                    detail = dict(open_detail, base=dict(open_detail['base'], ref='review/internal'))
                    with self.assertRaisesRegex(ProposalChanged, 'changed during verification'):
                        prepare.prepare('2', head, base)
                    output.assert_not_called()
                    self.assertEqual(1, len(remote))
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
        publisher = dict(id=40, name='release-attestation-2', expired=False, workflow_run={'id': 4})
        with tempfile.TemporaryDirectory() as temp:
            pages = [{'artifacts': [ordinary] * 100} for _ in range(10)]
            pages.append({'artifacts': [expired, publisher]})
            with patch('maintenance_watch.api', side_effect=[latest, pages]) as api:
                resolved = []
                def resolve(run, attempt, artifact, *, target):
                    resolved.append((run, attempt, artifact))
                    self.assertEqual(latest, target)
                    return {'release_tag': tag}
                self.assertEqual(dict(reconciliation_run='4', reconciliation_attempt='2', reconciliation_artifact='40'),
                                 pending_recovery('repos/fork/wallet', Path(temp), resolve))
                self.assertEqual([('4', '2', '40')], resolved)
                self.assertEqual(api.call_args.args[1:], ('--paginate', '--slurp'))
            with patch('maintenance_watch.api', side_effect=[latest, pages[:-1]]):
                with self.assertRaisesRegex(ValueError, 'one live matching publication attestation'):
                    pending_recovery('repos/fork/wallet', Path(temp), resolve)

    def test_original_publisher_survives_more_than_eight_newer_attestations(self):
        tag = 'v3.19.0-private.27'
        artifacts = [dict(id=run * 10, name='release-attestation-1', expired=False, workflow_run={'id': run})
                     for run in range(20, 10, -1)]
        with tempfile.TemporaryDirectory() as temp:
            with patch('maintenance_watch.api', side_effect=[{'tag_name': tag}, [{'artifacts': artifacts}]]):
                def resolve(run, attempt, artifact, *, target):
                    if run == '12':
                        raise ValueError('Untrusted publisher')
                    return {'release_tag': tag if run == '11' else 'v3.19.0-private.26'}
                self.assertEqual(dict(reconciliation_run='11', reconciliation_attempt='1', reconciliation_artifact='110'),
                                 pending_recovery('repos/fork/wallet', Path(temp), resolve))

    def test_recovery_quote_failure_selects_the_blocker_notification(self):
        failed = workflow_job('build-release.yml', 'failed')
        for job in ('hosted_quotes', 'recovery_quotes'):
            self.assertTrue(job_activates(failed, {job: 'failure'}))

    def test_automatic_recovery_requires_the_latest_exact_attestation(self):
        tag = 'v3.19.0-private.21'
        digest = 'a'*64
        latest = dict(tag_name=tag, published_at='2026-11-11T12:00:00Z',
                      assets=[dict(name='zec-private-latest.apk', digest='sha256:'+digest)])
        artifact = dict(id=42, name='release-attestation-1', expired=False, workflow_run={'id': 4})
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            with patch('maintenance_watch.api', side_effect=[latest, [{'artifacts': [artifact]}]]):
                self.assertEqual(dict(reconciliation_run='4', reconciliation_attempt='1', reconciliation_artifact='42'),
                                 pending_recovery('repos/fork/wallet', directory,
                                                  lambda *_args, **_kwargs: {'release_tag': tag}))
            with patch('maintenance_watch.api', side_effect=[latest, [{'artifacts': [artifact]}]]):
                with self.assertRaisesRegex(ValueError, 'one live matching publication attestation'):
                    pending_recovery('repos/fork/wallet', directory,
                                     lambda *_args, **_kwargs: {'release_tag': 'v3.19.0-private.20'})
            fixture = dict(release=tag, source_sha='b' * 40, version_code=21)
            public = public_baseline_metadata(fixture, digest)
            latest, ref = public['/releases/latest'], public['/git/matching-refs/tags/' + tag]
            record = dict(release_tag=tag, versionCode=21, source_sha=fixture['source_sha'], apk_sha256=digest)
            (directory/(tag+'.json')).write_text(json.dumps(record))
            with patch('maintenance_watch.api', side_effect=[latest, ref, [[]]]) as api:
                self.assertIsNone(pending_recovery('repos/fork/wallet', directory))
                self.assertIn('issues?state=open', api.call_args.args[0])

    def test_watch_reports_recorded_release_drift_before_checking_any_blocker(self):
        tag = 'v3.19.0-private.30'
        fixture = dict(release=tag, source_sha='b' * 40, version_code=30)
        digest = 'a' * 64
        release = dict(release_tag=tag, source_sha=fixture['source_sha'], apk_sha256=digest, versionCode=30)
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            (directory / (tag + '.json')).write_text(json.dumps(release))
            for drift in ('checksum', 'tag', 'version'):
                with self.subTest(drift=drift):
                    public = public_baseline_metadata(fixture, digest)
                    latest, ref = public['/releases/latest'], public['/git/matching-refs/tags/' + tag]
                    if drift == 'checksum':
                        latest['assets'][1]['digest'] = 'sha256:' + 'f' * 64
                    elif drift == 'tag':
                        ref[0]['object']['sha'] = 'f' * 40
                    else:
                        latest['body'] += ' '
                    with patch('maintenance_watch.api', side_effect=[latest, ref]) as api:
                        with self.assertRaisesRegex(ValueError, 'release (assets|tag|version) differs?'):
                            pending_recovery('repos/fork/wallet', directory)
                        self.assertFalse(any('/issues?' in call.args[0] for call in api.call_args_list))

    def test_recorded_publication_is_reconciled_only_for_an_open_matching_blocker_and_exact_attestation(self):
        import notify

        tag = 'v3.19.0-private.31'
        digest = 'a' * 64
        fixture = dict(release=tag, source_sha='b' * 40, version_code=31)
        public = public_baseline_metadata(fixture, digest)
        latest, ref = public['/releases/latest'], public['/git/matching-refs/tags/' + tag]
        proof = dict(release_tag=tag, versionCode=31, apk_sha256=digest,
                     source_sha=fixture['source_sha'], controller_sha='c' * 40,
                     publisher={'run': '4', 'attempt': '2'}, production_job_id=12)
        target = dict(release_tag=tag, attestation_attempt=2, attestation_id=42)
        archived = [{'artifacts': [dict(id=41, name='release-attestation-1', expired=False, workflow_run={'id': 4}),
                                   dict(id=42, name='release-attestation-2', expired=False, workflow_run={'id': 4})]}]
        from test_notify import NotifyTest
        notices = NotifyTest()
        notices.setUp()
        notices.run_notice('Integration failed', BLOCKER_CANDIDATE=proof['source_sha'], BLOCKER_ATTESTATION='42')
        notices.run_notice('Admission failed', BLOCKER_CANDIDATE=proof['source_sha'], GITHUB_RUN_ID='21')
        issue = dict(notices.issue)
        unrelated = dict(issue, body=notify.with_current('', None,
                                                         dict(operation='discovery', candidate='main'),
                                                         'Discovery failed', '', 'run'))
        with tempfile.TemporaryDirectory() as temp, patch_environment({'GITHUB_REPOSITORY': 'example/zec-private'}):
            directory = Path(temp)
            (directory / (tag + '.json')).write_bytes((json.dumps(proof, indent=2) + '\n').encode())
            with patch('maintenance_watch.api', side_effect=[latest, ref, [[unrelated]]]), \
                    patch('reconcile_release.lookup') as lookup:
                self.assertIsNone(pending_recovery('repos/fork/wallet', directory))
                lookup.assert_not_called()
            with patch('maintenance_watch.api', side_effect=[latest, ref, [[issue]], archived]), \
                    patch('reconcile_release.lookup', return_value=(target, proof, latest)) as lookup:
                self.assertEqual(pending_recovery('repos/fork/wallet', directory),
                                 dict(reconciliation_run='4', reconciliation_attempt='2', reconciliation_artifact='42'))
                lookup.assert_called_once_with('4', '2', '42', target=latest)
            from reconcile_release import IncompleteProofSearch
            with patch('maintenance_watch.api', side_effect=[latest, ref, [[issue]], archived]), \
                    patch('reconcile_release.lookup', side_effect=IncompleteProofSearch('Proof read timed out')):
                with self.assertRaisesRegex(IncompleteProofSearch, 'timed out'):
                    pending_recovery('repos/fork/wallet', directory)
            notices.run_notice('Original publisher verified', MAKE_ISSUE='', RECOVERY_VERIFIED='true',
                               NTFY_URL='', BLOCKER_OPERATION='reconciliation', BLOCKER_CANDIDATE='publisher:4:2:42',
                               BLOCKER_ATTESTATION='42', GITHUB_RUN_ID='22')
            with patch('maintenance_watch.api', side_effect=[latest, ref, [[notices.issue]], archived]), \
                    patch('reconcile_release.lookup') as lookup:
                self.assertIsNone(pending_recovery('repos/fork/wallet', directory))
                lookup.assert_not_called()
            with patch('maintenance_watch.api', side_effect=[latest, ref, [[issue]], archived]), \
                    patch('reconcile_release.lookup', return_value=(target, dict(proof, production_job_id=99), latest)):
                self.assertIsNone(pending_recovery('repos/fork/wallet', directory))


if __name__ == '__main__':
    unittest.main()
