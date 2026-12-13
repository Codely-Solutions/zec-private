"""Resume an unpublished hosted release on its original build."""
import ast
from datetime import datetime, timedelta, timezone
import json
import os
import re
import subprocess

from typing import NamedTuple

from custom_release import OPERATOR_ID, REPOSITORY, WORKFLOW, require_dispatch, verify_custom_child
from maintenance_cadence import MARKER as MAINTENANCE_MARKER, changed_marker, git
from publication_attestation import ARTIFACT_CLEANUP_PATHS
from release_metadata import (UPSTREAM_DISCOVERY_WORKFLOW, artifact_producer_job, copied_job_matches,
                              hosted_release_job_names, job_timestamp, require)

RECOVERY_PATHS = {
    '.github/workflows/build-release.yml', '.github/workflows/custom-release.yml',
    '.github/workflows/quote-bridge.yml',
    '.github/workflows/hosted-acceptance-probe.yml', '.github/workflows/sync-upstream.yml',
    '.github/workflows/sync-upstream-main.yml', '.private/quote_recovery.py',
    '.private/hosted_release.py', '.private/hosted_quote_probe.py', '.private/custom_release.py',
    '.private/publish.py', '.private/integrate_release.py', '.private/verify_public_release.py',
    '.private/tor_resident_ui_driver.py', '.private/size_workflow_ui_scenario.py',
    '.private/ui-bridge/src/main/java/zec/uibridge/Bridge.java',
    '.private/test_packaging.py', '.private/test_quote_recovery.py', '.private/RELEASE-WORKFLOW.md',
    '.private/hosted_emulator_smoke.sh',
    '.github/workflows/hosted-core.yml', '.private/hosted_claim.py', '.private/hosted_core.py', '.private/hosted_fixture.py',
}
# The protected controller may prepare fresh direct-mode test instrumentation
# while retaining the exact previously built product APKs.
DIRECT_RECOVERY_PATHS = {
    '.private/acceptance_policy.py', '.private/core_testnet_driver.py',
    '.private/core-wallet/src/co/electriccoin/zcash/app/CoreWalletAcceptance.kt',
    '.private/prepare_direct_core.py', '.private/test_acceptance_policy.py',
    '.private/test_hosted_release.py', '.private/core-coverage.md',
}
DIRECT_PREPARATION_INPUTS = {
    '.private/acceptance_policy.py', '.private/core-wallet/src/co/electriccoin/zcash/app/CoreWalletAcceptance.kt',
    '.private/prepare_direct_core.py', '.private/pull_hosted_fixture.sh', '.private/hosted-fixture.json',
    '.private/hosted_core.py', '.private/hosted_fixture.py', '.private/hosted_release.py',
    '.private/preserve_upgrade_fixture.py', '.private/published_history.py', '.private/release_metadata.py',
}
PRECLAIM_DIAGNOSTIC_PATHS = {
    '.private/core_testnet_driver.py',
    '.private/core-wallet/src/co/electriccoin/zcash/app/CoreWalletAcceptance.kt',
    '.private/core-coverage.md',
}
PRECLAIM_DIAGNOSTIC_STAGES = {'receiptProbe', 'rpcProbe', 'torModeSave', 'torModeResume'}


class PreclaimReservation(NamedTuple):
    commit: str
    stage: str


FUNDED_RECOVERY_PATHS = {
    '.github/workflows/build-release.yml', '.github/workflows/hosted-core.yml',
    '.private/funded_reuse.py', '.private/test_funded_reuse.py', '.private/acceptance_policy.py',
    '.private/hosted_release.py', '.private/hosted_core.py', '.private/core_testnet_driver.py',
    '.private/publish.py', '.private/integrate_release.py', '.private/test_hosted_release.py', '.private/hosted_fixture.py',
    '.private/prepare_direct_core.py', '.private/preserve_upgrade_fixture.py',
    '.private/test_hosted_fixture.py', '.private/test_core_instrumentation_pairing.py',
    '.private/quote_recovery.py', '.private/test_quote_recovery.py', '.private/test_packaging.py',
    '.private/RELEASE-WORKFLOW.md', '.private/core-coverage.md',
    '.private/hosted_emulator_smoke.sh',
}

MAINTENANCE_WORKFLOW = UPSTREAM_DISCOVERY_WORKFLOW
PUBLICATION_PATHS = {
    '.github/workflows/build-release.yml', '.github/workflows/custom-release.yml', MAINTENANCE_WORKFLOW,
    '.github/workflows/sync-upstream-main.yml',
    '.github/workflows/maintenance-watch.yml', '.github/workflows/verify-public-release.yml',
    '.private/custom_release.py', '.private/quote_recovery.py', '.private/hosted_release.py', '.private/publish.py',
    '.private/release_metadata.py', '.private/signing_wiring.py', '.private/reconcile_release.py', '.private/verify_public_release.py',
    '.private/publication_attestation.py',
    '.private/integrate_release.py', '.private/maintenance_watch.py', '.private/test_maintenance_watch.py',
    '.private/test_publish.py', '.private/test_packaging.py', '.private/test_quote_recovery.py',
    '.private/test_custom_release.py', '.private/test_hosted_release.py', '.private/test_maintenance_cadence.py',
    '.private/RELEASE-WORKFLOW.md', '.private/MAINTENANCE.md', '.private/notify.py', '.private/test_notify.py',
} | ARTIFACT_CLEANUP_PATHS
SHARED_ACCEPTANCE_PATHS = {'.private/hosted_release.py', '.private/release_metadata.py'}
CLAIM_SCRIPT = '.private/hosted_claim.py'
HOSTED_CORE_WORKFLOW = '.github/workflows/hosted-core.yml'
RELEASE_WORKFLOW = '.github/workflows/build-release.yml'
CADENCE_CHECK = '.private/maintenance_cadence.py'
PUBLICATION_JOBS = {
    b'publish', b'draft_readiness', b'resume_draft', b'reconcile',
    b'verify_publication', b'record_integration', b'notify', b'validation_recovered', b'failed',
}


class ReceiptInputsChanged(ValueError):
    """The original receipt belongs to different acceptance inputs."""

ARTIFACTS = {
    'production_id': 'validated-unsigned-apk', 'core_id': 'core-testnet-candidate',
    'quote_id': 'isolated-ui-repro-apk', 'core_receipt_id': 'hosted-core-receipt',
}
ARTIFACT_JOBS = {
    'validated-unsigned-apk': 'unsigned',
    'core-testnet-candidate': 'testnet_apk / testnet',
    'isolated-ui-repro-apk': 'emulator',
    'hosted-core-receipt': 'hosted_core / wallet',
    'hosted-upgrade-receipt': 'hosted_core / wallet',
    'core-direct-candidate': 'hosted_core / prepare-direct',
}
QUOTE_JOBS = ('hosted_quotes / quote-cycles', 'recovery_quotes / quote-cycles')
WALLET_RECEIPTS = ('hosted-core-receipt', 'hosted-upgrade-receipt')
QUOTE_BRIDGE_SOURCE = '.private/ui-bridge/src/main/java/zec/uibridge/Bridge.java'
# These reviewed quote-runner repairs leave Wallet execution inputs intact.
# The Quote receipt still requires matching inputs.
REVIEWED_QUOTE_RUNNER_TRANSITIONS = {
    '.private/hosted_quote_probe.py': (
        ('43a64158d0eb28bfe63d1387c40ec74fb8b6c6ec', '4b12d9e2d55310205dca8fed434d0b11b79308e2'),
    ),
    '.private/size_workflow_ui_scenario.py': (
        ('b675f05af390f164b333646603dc0cd3bcc1ff03', '6eadd31a57fcc90b7ed141afbe2ac165f6ce36ff'),
        ('a9d8117abbd61dcb6fbd09c1f448e6f6945fbceb', '6eadd31a57fcc90b7ed141afbe2ac165f6ce36ff'),
        ('6eadd31a57fcc90b7ed141afbe2ac165f6ce36ff', 'fb176476bf2fbf2600e83b1c9ead10af25870266'),
    ),
    '.private/tor_resident_ui_driver.py': (
        ('12cfdd131305294bd6152c1793b00955e1e43cc1', '0bbcd78ab97712a4cb546098cceaa57f649fdc01'),
        ('46da6cd91f9ccb320d4ef976df81eaaa5b8375e2', '0bbcd78ab97712a4cb546098cceaa57f649fdc01'),
    ),
    QUOTE_BRIDGE_SOURCE: (
        ('09432586947af7f3cd842b816aee0cfeff18160f', '322fa0e7fdcf4e74a458a58ae03c4dc3b94e4d95'),
    ),
}
TRANSIENT_FAILURE = 'HOSTED_QUOTE_FAILURE transient'
WALLET_JOB_MINUTES = 44
PUBLISH_JOB_MINUTES = 15


def require_transient_quote_failure(metadata, job):
    log = subprocess.check_output([metadata.gh, 'api', '--allow-escape-sequences',
                                   metadata.repo + f'/actions/jobs/{int(job["id"])}/logs'], timeout=30)
    marker = rb'(?:[0-9TZ:.-]+ )?' + re.escape(TRANSIENT_FAILURE.encode()) + rb' (?:tor_http|market_timeout)'
    require(len(log) <= 1024**2 and sum(bool(re.fullmatch(marker, line)) for line in log.splitlines()) == 1,
            'Original quote job did not prove a transient failure')


def verify_quote_reservation(source, controller, original_run, run, metadata):
    from hosted_claim import verify_ref

    ref = 'refs/heads/testnet-claims/quote-recovery-' + original_run
    value = dict(kind='quote-recovery', source=source, controller=controller,
                 original_run=int(original_run), run=int(run))
    commit = metadata.api('/git/ref/' + ref.removeprefix('refs/'))['object']['sha']
    verify_ref(ref, value, commit, metadata)


def same_controller_retry(source, controller, original_run, metadata, *, signing=False):
    from hosted_claim import post_ref, reserve_ref, verify_ref_rules

    require(re.fullmatch(r'[1-9][0-9]*', original_run) and os.environ['GITHUB_RUN_ATTEMPT'] == '1',
            'Same-controller quote retry requires the initial dispatch and exact original run')
    run = int(os.environ['GITHUB_RUN_ID'])
    require(run > 0 and run != int(original_run), 'Expected a separate quote recovery run')
    ref = 'refs/heads/testnet-claims/quote-recovery-' + original_run
    value = dict(kind='quote-recovery', source=source, controller=controller,
                 original_run=int(original_run), run=run)
    if signing:
        verify_quote_reservation(source, controller, original_run, run, metadata)
    else:
        verify_ref_rules(ref, metadata)
        reserve_ref(ref, value, metadata, lambda path, data: post_ref(metadata, path, data))


def trusted_producer(run, run_id, *, maintenance=False, completed=True):
    custom = run['path'] == WORKFLOW and run['event'] == 'workflow_dispatch' and run['actor']['id'] == OPERATOR_ID
    automatic = (maintenance and run['path'] == MAINTENANCE_WORKFLOW
                 and run['event'] in ('schedule', 'workflow_dispatch', 'push'))
    return ((custom or automatic) and run['id'] == int(run_id) and run['head_branch'] == 'main'
            and run['head_repository']['full_name'] == REPOSITORY and (not completed or run['status'] == 'completed')
            and re.fullmatch(r'[a-f0-9]{40}', run['head_sha']))


def verify_build_candidate(root, source, original):
    from acceptance_policy import verify_promotion_revision
    from custom_release import MARKER as CUSTOM_MARKER

    require(source != original, 'Recovery requires the original hosted candidate child')
    if changed_marker(root, source, original, CUSTOM_MARKER):
        verify_custom_child(source, original, root)
        return
    require(git(root, 'rev-parse', source + '^1').decode().strip() == original
            and (changed_marker(root, source, original, MAINTENANCE_MARKER)
                 or changed_marker(root, source, original, '.private/candidate.json')),
            'Expected the exact original maintenance candidate')
    verify_promotion_revision(source, original, root)


def verify_maintenance_recovery(root, source, original, run, metadata):
    from custom_release import MARKER as CUSTOM_MARKER
    from maintenance_cadence import admit_cadence
    from maintenance_watch import api

    require(not changed_marker(root, source, original, CUSTOM_MARKER),
            'Maintenance producers cannot recover a custom candidate')
    maintenance = changed_marker(root, source, original, MAINTENANCE_MARKER)
    require(run['event'] != 'push' or maintenance.get('kind') == 'security',
            'Security review push cannot recover routine maintenance')
    admit_cadence(root, source, original, metadata, api, reuse_admission=True)


def recovery_paths(root, original, controller):
    delta = git(root, 'diff', '--no-renames', '--name-only', '-z', original, controller)
    return set(filter(None, delta.decode().split('\0')))


def cadence_recovery_source(root, revision):
    source = ast.parse(git(root, 'show', f'{revision}:{CADENCE_CHECK}'))
    # Staging selects new candidates. Recoveries import only the admission and verification code.
    source.body = [node for node in source.body
                   if not (isinstance(node, ast.FunctionDef) and node.name == 'main' and not node.decorator_list)]
    drop_staging_sdk_list(source)
    admissions = [node for node in source.body
                  if isinstance(node, ast.FunctionDef) and node.name == 'admit_cadence' and not node.decorator_list]
    if len(admissions) != 1:
        raise ReceiptInputsChanged('Cannot establish the original maintenance admission')
    admission = admissions[0]
    for index, arg in enumerate(admission.args.kwonlyargs):
        if arg.arg == 'reuse_admission':
            exact_check = ast.parse(
                "if not reuse_admission:\n"
                "    require(os.environ.get('SELECTED_MONTHLY_CUTOFF') == cutoff.isoformat(),\n"
                "            'Monthly cutoff changed after candidate selection. "
                "Use fresh discovery for the current window.')"
            ).body[0]
            matches = [node for node in admission.body if ast.dump(node) == ast.dump(exact_check)]
            if len(matches) != 1 or not isinstance(admission.args.kw_defaults[index], ast.Constant) \
                    or admission.args.kw_defaults[index].value is not False:
                raise ReceiptInputsChanged('Cannot establish the freshness-only maintenance cutoff check')
            admission.body.remove(matches[0])
            del admission.args.kwonlyargs[index]
            del admission.args.kw_defaults[index]
            break
    return ast.dump(source)


def drop_staging_sdk_list(source):
    sdk_lookup = [node for node in source.body if isinstance(node, ast.FunctionDef)
                  and node.name == 'sdk_ready_commit' and not node.decorator_list]
    if len(sdk_lookup) != 1:
        return
    # Keep changes to the registry lookup itself in the comparison.
    for statement in source.body:
        if statement is sdk_lookup[0]:
            continue
        if any(isinstance(node, ast.Name) and isinstance(node.ctx, ast.Load)
               and node.id in {'SDK_ARTIFACTS', 'sdk_ready_commit'}
               for node in ast.walk(statement)):
            return
    lists = [node for node in source.body if isinstance(node, ast.Assign) and len(node.targets) == 1
             and isinstance(node.targets[0], ast.Name) and node.targets[0].id == 'SDK_ARTIFACTS'
             and isinstance(node.value, ast.Tuple)
             and all(isinstance(item, ast.Constant) and isinstance(item.value, str) for item in node.value.elts)]
    if len(lists) == 1:
        source.body.remove(lists[0])


def preserve_cadence_recovery(root, producer, controller, paths):
    if CADENCE_CHECK in paths:
        if cadence_recovery_source(root, producer) != cadence_recovery_source(root, controller):
            raise ReceiptInputsChanged('Controller changed maintenance admission used by recovery')
        paths.remove(CADENCE_CHECK)


def reviewed_quote_runner_transition(root, producer, controller, path):
    previous = git(root, 'ls-tree', producer, '--', path).decode().rstrip('\n')
    current = git(root, 'ls-tree', controller, '--', path).decode().rstrip('\n')
    return any(previous == f'100644 blob {before}\t{path}' and current == f'100644 blob {after}\t{path}'
               for before, after in REVIEWED_QUOTE_RUNNER_TRANSITIONS[path])


def verify_delta(root, source, original, controller, *, funded=False, preclaim_stage=None, find_linked_preclaim=None):
    verify_build_candidate(root, source, original)
    require(original != controller and git(root, 'merge-base', original, controller).decode().strip() == original,
            'Quote recovery requires a descendant controller')
    paths = recovery_paths(root, original, controller)
    preserve_cadence_recovery(root, original, controller, paths)
    if funded:
        if CLAIM_SCRIPT in paths:
            require(shared_claim_functions(root, original) == shared_claim_functions(root, controller),
                    'Controller changed shared funded recovery claim code')
            paths.remove(CLAIM_SCRIPT)
        paths = {path for path in paths
                 if path not in REVIEWED_QUOTE_RUNNER_TRANSITIONS
                 or not reviewed_quote_runner_transition(root, original, controller, path)}
        require(paths <= FUNDED_RECOVERY_PATHS | PUBLICATION_PATHS, 'Controller changed outside funded recovery paths')
        return None
    changed = paths - RECOVERY_PATHS - PUBLICATION_PATHS
    if changed:
        require(changed <= DIRECT_RECOVERY_PATHS, 'Controller changed outside quote recovery paths')
        from acceptance_policy import needs_live_tor_probe

        if needs_live_tor_probe(source, root):
            require(changed <= PRECLAIM_DIAGNOSTIC_PATHS,
                    'Controller changed outside quote recovery paths for a Tor candidate')
            stage = find_linked_preclaim() if find_linked_preclaim else preclaim_stage
            require(stage in PRECLAIM_DIAGNOSTIC_STAGES,
                    'Controller changed outside quote recovery paths for a Tor candidate')
            return stage
    return None

class UnpublishedRun:
    """Keep the original stage decisions and inspect every attempt for publication."""

    def __init__(self, metadata, run, *, original=False):
        self.metadata = metadata
        self.run = run
        self.path = f'/actions/runs/{run["id"]}'
        latest = run['run_attempt']
        require(type(latest) is int and latest >= 1, 'Invalid recovery run attempt')
        self.attempts = {latest: run}
        self.jobs = {}
        self.artifacts = metadata.pages(self.path + '/artifacts', 'artifacts')
        self.artifact_upload_times = {}
        require(not any(row['name'].startswith('release-attestation-') for row in self.artifacts),
                'Resolve the retained publication attestation before another signing attempt' if original
                else 'Prior recovery must have no publication attestation')
        for number in range(1, latest + 1):
            jobs = metadata.pages(f'{self.path}/attempts/{number}/jobs', 'jobs')
            require(all(job['run_id'] == run['id'] and job['head_sha'] == run['head_sha']
                        and job['run_attempt'] == number for job in jobs),
                    'Recovery job run, attempt or controller differs')
            self.jobs[number] = jobs
            publisher = self.job('publish', number)
            active = number == latest and run['status'] != 'completed'
            require(publisher is None or (publisher['status'] == 'completed'
                                          and publisher['conclusion'] in ('skipped', 'failure', 'cancelled'))
                    or (active and publisher['conclusion'] is None),
                    'Recovery job did not reach the required boundary: build / publish')

    def attempt(self, number):
        if number not in self.attempts:
            value = self.metadata.api(f'{self.path}/attempts/{number}')
            require(trusted_producer(value, str(self.run['id']), maintenance=True)
                    and value['head_sha'] == self.run['head_sha'] and value['run_attempt'] == number
                    and value['path'] == self.run['path'] and value['event'] == self.run['event'],
                    'Recovery attempt identity differs from the trusted run')
            self.attempts[number] = value
        return self.attempts[number]

    def job(self, name, number):
        names = hosted_release_job_names(self.run['path'], name)
        matching = [job for job in self.jobs[number] if job['name'] in names]
        require(len(matching) <= 1, 'Ambiguous recovery job: build / ' + name)
        return next(iter(matching), None)

    def state(self, name, allowed=None, *, attempt=1):
        job = self.job(name, attempt)
        if job is not None:
            require(job['status'] == 'completed' and job['conclusion'] is not None,
                    'Recovery job did not reach the required boundary: build / ' + name)
        result = job['conclusion'] if job else None
        require(allowed is None or result in allowed,
                'Recovery job did not reach the required boundary: build / ' + name)
        return result

    def completed_success(self, name):
        return any(job['status'] == 'completed' and job['conclusion'] == 'success'
                   for number in self.jobs if (job := self.job(name, number)) is not None)

    def contains(self, *names):
        return any(row['name'] in names for row in self.artifacts)

    def archive_available(self, name):
        # Missing/expired evidence can be repeated. Present metadata still needs strict validation.
        return any(row['name'] == name and row.get('expired') is not True for row in self.artifacts)

    def retained(self, name, *roles, first_attempt=False, publication_delay_minutes=None, valid_through=None,
                 confirm_upload=False):
        from hosted_release import artifact_record

        rows = [row for row in self.artifacts if row['name'] == name]
        require(len(rows) == 1, 'Expected one live artifact for recovery: ' + name)
        value = artifact_record(self.metadata, rows[0]['id'], name, self.run['id'], self.run['head_sha'])
        names = set().union(*(hosted_release_job_names(self.run['path'], job)
                             for job in (roles or (ARTIFACT_JOBS[name],))))
        jobs = [job for group in self.jobs.values() for job in group if job['name'] in names]
        producer = artifact_producer_job(self.run, jobs, value, self.attempt, role=name, strict_timestamps=True)
        require(not first_attempt or producer['run_attempt'] == 1,
                'Recovery requires the original attempt for ' + name)
        self.state('admit_hosted', ('success',), attempt=producer['run_attempt'])
        if publication_delay_minutes is not None:
            from publication_attestation import archive_expiry, attestation_retention_days

            earliest_signing = datetime.now(timezone.utc) + timedelta(minutes=publication_delay_minutes)
            attestation_retention_days(archive_expiry(value), now=earliest_signing)
        artifact_id = str(value['id'])
        self.artifact_upload_times[artifact_id] = job_timestamp(value.get('created_at'))
        if confirm_upload:
            self.require_successful_upload(artifact_id, producer)
        if valid_through is not None:
            from publication_attestation import archive_expiry

            if archive_expiry(value) <= valid_through:
                return None
        return artifact_id, producer

    def require_successful_upload(self, artifact_id, producer):
        created = self.artifact_upload_times[artifact_id]
        start, end = job_timestamp(producer['started_at']), job_timestamp(producer['completed_at'])
        matching = [step for step in producer.get('steps', ())
                    if step['name'].startswith('Run actions/upload-artifact@')
                    and step['conclusion'] == 'success'
                    and start <= job_timestamp(step.get('started_at')) <= created
                    <= job_timestamp(step.get('completed_at')) <= end]
        runner = producer.get('runner_id')
        require(type(runner) is int and runner > 0 and len(matching) == 1,
                'Rerun archive requires one successful upload in its proven producer execution')



def require_wallet_archive_lifetime(archive):
    from publication_attestation import archive_expiry, attestation_retention_days

    # Recompute after the hosted wallet runner queues, using its full time budget.
    attestation_retention_days(
        archive_expiry(archive), now=datetime.now(timezone.utc) + timedelta(minutes=WALLET_JOB_MINUTES))


def require_wallet_recovery_inputs(metadata, run, controller, *, core_id, emulator_id, quote_receipt='',
                                   production_id=None):
    from hosted_release import artifact_record
    from publication_attestation import archive_expiry

    if production_id is not None:
        production = artifact_record(metadata, production_id, ARTIFACTS['production_id'], run, controller)
        require_wallet_archive_lifetime(production)
    through_publisher = datetime.now(timezone.utc) + timedelta(minutes=WALLET_JOB_MINUTES + PUBLISH_JOB_MINUTES)
    inputs = [
        (core_id, ARTIFACTS['core_id'], run, controller),
        (emulator_id, ARTIFACTS['quote_id'], run, controller),
    ]
    if quote_receipt:
        matched = re.fullmatch(r'([1-9][0-9]*):([1-9][0-9]*):([a-f0-9]{40})', quote_receipt)
        require(matched is not None, 'Exact selected quote receipt and producer required for wallet recovery')
        receipt_id, receipt_run, receipt_controller = matched.groups()
        inputs.append((receipt_id, 'hosted-quote-receipt', receipt_run, receipt_controller))
    for artifact_id, name, producer_run, producer_controller in inputs:
        archive = artifact_record(metadata, artifact_id, name, producer_run, producer_controller)
        require(archive_expiry(archive) > through_publisher, f'{name} expires before recovery wallet and signing can finish')


def require_recovery_reservation_archive(run_id, archive_id, controller, metadata, *, core_id, emulator_id,
                                         quote_receipt=''):
    require(re.fullmatch(r'[1-9][0-9]*', run_id), 'Exact original APK-producing run required')
    run = metadata.api('/actions/runs/' + run_id)
    require(trusted_producer(run, run_id, maintenance=True) and run['head_sha'] == controller,
            'Recovery reservation requires the original build controller')
    # A funded wallet job can run for up to 44 minutes before publication starts.
    history = UnpublishedRun(metadata, run, original=True)
    production = history.retained(ARTIFACTS['production_id'], publication_delay_minutes=WALLET_JOB_MINUTES)
    require(production[0] == archive_id, 'Recovery reservation archive differs from the admitted production ID')
    core = history.retained(ARTIFACTS['core_id'])
    emulator = history.retained(ARTIFACTS['quote_id'])
    require(core[0] == core_id and emulator[0] == emulator_id,
            'Recovery reservation differs from the admitted testnet or emulator APK')
    require_wallet_recovery_inputs(metadata, run_id, controller, core_id=core_id, emulator_id=emulator_id,
                                   quote_receipt=quote_receipt)
    archives = (production, core, emulator)
    if any(job['run_attempt'] > 1 for _, job in archives):
        require_unused_build_rerun(history)
        for record in archives:
            history.require_successful_upload(*record)
        if history.attempt(1)['conclusion'] == 'cancelled':
            require_cancelled_build_replacement(history, zip(BUILD_PRODUCERS, archives, strict=True))


def require_funded_build_rerun(root, source, controller, history, metadata, prior, *, signing):
    from funded_reuse import select

    require(signing or os.environ.get('GITHUB_RUN_ATTEMPT') == '1', 'Wallet recovery requires a fresh dispatch')
    require(prior == select(source, controller, metadata, root=root),
            'Build rerun must retain the original funded evidence and upgrade fixture')
    require_no_reservation(root, source, metadata)


def require_no_reservation(root, source, metadata):
    from hosted_claim import PREFIX
    from release_inputs import version_code

    ref = PREFIX + 'release-' + str(version_code(root, source))
    reservations = metadata.api('/git/matching-refs/' + ref.removeprefix('refs/'))
    require(not any(row['ref'] in (ref, ref + '-preclaim-recovery') for row in reservations),
            'This release already has a protected funding reservation')


BUILD_PRODUCERS = (
    ARTIFACT_JOBS[ARTIFACTS['production_id']],
    ARTIFACT_JOBS[ARTIFACTS['core_id']],
    ARTIFACT_JOBS[ARTIFACTS['quote_id']],
)
BUILD_GATES = ('preflight', 'quote_bridge / bridge')
WALLET_ENTRY_JOBS = ('hosted_core / reserve', 'hosted_core / wallet')


def skipped_before_start(job):
    return (job is not None and job['status'] == 'completed'
            and job['conclusion'] == 'skipped' and job.get('steps') == [])


def recovered_build_gate(history):
    if not any(history.state(gate) == 'failure' for gate in BUILD_GATES):
        return False
    first_core = history.job('hosted_core', 1)
    require(skipped_before_start(first_core) or all(
        skipped_before_start(history.job(role, 1)) for role in WALLET_ENTRY_JOBS
    ), 'Failed build gate did not prove wallet and reservation were skipped')
    latest = history.run['run_attempt']
    require(all(skipped_before_start(history.job(role, 1) or history.job(role.removesuffix(' / testnet'), 1))
                for role in BUILD_PRODUCERS)
            and all(history.state(gate, attempt=latest) == 'success' for gate in BUILD_GATES),
            'Rerun did not recover a failed original build gate with skipped APK producers')
    require(skipped_before_start(history.job('publish', latest)),
            'Build gate recovery requires skipped publication')
    return True


def cancelled_build_before_upload(history, role):
    job = history.job(role, 1)
    if job is None or job['conclusion'] != 'cancelled':
        return False
    uploads = [step['conclusion'] for step in job.get('steps', ())
               if step['name'].startswith('Run actions/upload-artifact@')]
    return uploads == ['skipped']


def require_cancelled_build_replacement(history, producers):
    require(any(job['run_attempt'] > 1 and cancelled_build_before_upload(history, role)
                for role, (_, job) in producers),
            'Rerun did not upload a replacement for an original APK build cancelled before upload')
    history.state('publish', ('skipped',), attempt=history.run['run_attempt'])


def require_unused_build_rerun(history):
    require(history.run['run_attempt'] > 1, 'Expected an original APK-producing run with a build rerun')
    require(not history.contains(*WALLET_RECEIPTS), 'Build rerun already has wallet acceptance evidence')
    latest = history.run['run_attempt']
    for number, jobs in history.jobs.items():
        attempt = history.attempt(number)
        require(attempt['status'] == 'completed' and jobs and all(job['status'] == 'completed' for job in jobs)
                and len({job['name'] for job in jobs}) == len(jobs),
                'Build rerun has incomplete or ambiguous attempt history')
        history.state('admit_hosted', ('success',), attempt=number)
        core = history.job('hosted_core', number)
        core_skipped = skipped_before_start(core)
        require(core is None or core_skipped, 'Build rerun already entered wallet acceptance')
        allowed = (None, 'skipped') if number != latest or core_skipped else ('skipped',)
        for role in WALLET_ENTRY_JOBS:
            job = history.job(role, number)
            require(history.state(role, allowed, attempt=number) is None or not job.get('steps'),
                    'Build rerun already entered wallet acceptance')
        publisher = history.job('publish', number)
        absent_cancelled_publisher = publisher is None and number < latest and attempt['conclusion'] == 'cancelled'
        cancelled_before_publisher = (
            number == 1 and attempt['conclusion'] == 'cancelled'
            and publisher is not None and publisher['conclusion'] == 'cancelled'
            and publisher.get('steps') == []
            and any(cancelled_build_before_upload(history, role) for role in BUILD_PRODUCERS)
        )
        require(absent_cancelled_publisher or cancelled_before_publisher or stopped_build_publisher(publisher),
                'Build rerun does not prove signing and publication stopped')
    return recovered_build_gate(history)


def stopped_build_publisher(job):
    if job is None or job['status'] != 'completed':
        return False
    if job['conclusion'] == 'skipped':
        return not job.get('steps')
    if job['conclusion'] != 'failure':
        return False
    steps = job.get('steps', ())
    signing = [step['conclusion'] for step in steps if step['name'] == 'Sign and verify the validated APK']
    publication = [step['conclusion'] for step in steps if step['name'] == 'Publish the signed APK and checksum']
    return (signing in (['failure'], ['skipped']) and publication == ['skipped']
            and not any(step['conclusion'] == 'success' and step['name'].startswith('Run actions/upload-artifact@')
                        for step in steps))


def stopped_before_wallet(history):
    if any(history.state(name) != 'skipped' for name in
           ('hosted_core / reserve', 'hosted_core / wallet', 'publish')):
        return False
    conclusion = history.attempt(1)['conclusion']
    failures = ('failure', 'cancelled') if conclusion == 'cancelled' else ('failure',)
    return any(history.state(name) in failures for name in
               ('hosted_core / prepare-direct', 'hosted_core / provision-tor'))


def interrupted_unfunded_upload(history):
    wallet, reserve = 'hosted_core / wallet', 'hosted_core / reserve'
    return (history.contains('hosted-upgrade-receipt') and not history.contains('hosted-core-receipt')
            and history.state(wallet) in ('failure', 'cancelled') and not history.completed_success(wallet)
            and history.state(reserve) == 'skipped'
            and all(history.state(reserve, attempt=attempt) in (None, 'skipped') for attempt in history.jobs))


def require_original_unfunded_inputs(root, source, original, controller, metadata):
    from funded_reuse import select

    original_selection = select(source, original, metadata, root=root)
    require(original_selection is not None and original_selection == select(source, controller, metadata, root=root),
            'Fresh installed upgrade must retain the original funded evidence and upgrade fixture')
    require_no_reservation(root, source, metadata)


def resolve(root, source, controller, run_id, metadata, quote_run='', *, signing=False, preclaim_run='', core_run=''):
    from hosted_release import require_current_hosted_upgrade, verify_recovered_receipts

    require(re.fullmatch(r'[1-9][0-9]*', run_id), 'Exact original run required')
    dispatch = require_dispatch(source, controller, metadata, publish=True, recover_run=run_id, quote_run=quote_run,
                                preclaim_run=preclaim_run, core_run=core_run)
    require(not (preclaim_run and core_run), 'Choose a passing wallet run or a failed pre-claim run')
    require_current_hosted_upgrade(root, metadata)
    run = metadata.api('/actions/runs/' + run_id)
    original = run['head_sha']
    require(trusted_producer(run, run_id, maintenance=True)
            and run['conclusion'] in ('cancelled', 'failure', 'success'),
            'Expected the original trusted custom run or maintenance run before publication')
    if run['path'] == MAINTENANCE_WORKFLOW:
        verify_maintenance_recovery(root, source, original, run, metadata)
    history = UnpublishedRun(metadata, run, original=True)
    initial = history.attempt(1)
    state = history.state
    same = original == controller
    if same:
        require(not preclaim_run and not core_run,
                'Same-controller recovery requires the exact original attempt without a wallet selector')
        verify_build_candidate(root, source, original)

    wallet = state('hosted_core / wallet')
    reserve = state('hosted_core / reserve')
    prepared = state('hosted_core / prepare-direct')
    publisher = state('publish')
    quote_result = state(QUOTE_JOBS[0])
    before_wallet = wallet == 'skipped' and stopped_before_wallet(history)
    # A failed upload can leave an archive behind. Quote reuse requires a completed producer
    # regardless of where the wallet stopped. Retained artifacts still need exact verification.
    quote_succeeded = history.completed_success(QUOTE_JOBS[0])
    original_quote = quote_succeeded and history.archive_available('hosted-quote-receipt')
    own_quote_retry = (same and not quote_succeeded and not quote_run and quote_result == 'failure'
                       and int(os.environ.get('GITHUB_RUN_ATTEMPT', '1')) > 1)
    original_preclaim = preclaim_run == run_id
    orphaned_upgrade = interrupted_unfunded_upload(history)
    approved_upgrade = wallet == 'success' and reserve == 'skipped' and history.contains('hosted-upgrade-receipt')
    builds = {
        key: history.retained(name, publication_delay_minutes=0 if key == 'production_id' and not signing else None)
        for key, name in ARTIFACTS.items() if key != 'core_receipt_id'
    }
    later_build = any(job['run_attempt'] > 1 for _, job in builds.values())
    after_build_rerun = later_build and not same and not core_run and wallet != 'success'
    prior_funded = None
    gate_rerun = False
    if after_build_rerun:
        from funded_reuse import select

        require(initial['conclusion'] in ('failure', 'cancelled'), 'Expected an interrupted original APK build')
        gate_rerun = require_unused_build_rerun(history)
        for record in builds.values():
            history.require_successful_upload(*record)
        prior_funded = select(source, original, metadata, root=root)
        if initial['conclusion'] == 'cancelled':
            require_cancelled_build_replacement(
                history, ((ARTIFACT_JOBS[ARTIFACTS[key]], record) for key, record in builds.items()),
            )
    funded_build_rerun = prior_funded is not None
    fresh_build_rerun = False
    outputs = {'original_controller': original, **{key: value[0] for key, value in builds.items()}}
    refresh_upgrade = False
    if wallet == 'success':
        receipt = 'hosted-upgrade-receipt' if approved_upgrade else 'hosted-core-receipt'
        other = next(name for name in WALLET_RECEIPTS if name != receipt)
        require(not history.contains(other), 'Ambiguous original wallet receipts')
        try:
            verify_receipt_delta(root, original, controller, 'Wallet')
            if approved_upgrade and not direct_preparation_matches(root, original, controller):
                raise ReceiptInputsChanged('Wallet direct preparation inputs changed')
        except ReceiptInputsChanged:
            if not approved_upgrade or later_build:
                raise
            refresh_upgrade = True
        if not refresh_upgrade:
            outputs.update(core_receipt_id=history.retained(receipt, first_attempt=True)[0],
                           core_controller=original, core_run=int(run_id))
            if prepared == 'success':
                outputs['prepared_id'] = history.retained('core-direct-candidate', first_attempt=True)[0]
    funded = False
    selected_wallet_started = None
    if funded_build_rerun:
        require(not preclaim_run and not quote_run,
                'Build rerun recovery uses the original evidence without overrides')
        require_funded_build_rerun(root, source, controller, history, metadata, prior_funded, signing=signing)
        funded = True
    elif core_run:
        require(core_run != run_id and
                (refresh_upgrade or orphaned_upgrade or (wallet != 'success' and not history.contains(*WALLET_RECEIPTS))),
                'The original run already has wallet acceptance evidence')
        if orphaned_upgrade:
            require_original_unfunded_inputs(root, source, original, controller, metadata)
        wallet_outputs, selected_wallet_started = resolve_core(
            root, source, controller, original, core_run, metadata,
            original_history=history, require_unfunded=refresh_upgrade or orphaned_upgrade,
        )
        outputs.update(wallet_outputs)
        funded = outputs.get('reuse_funded') == 'true'
    elif approved_upgrade:
        require(not preclaim_run, 'Passing installed upgrade cannot start a linked claim')
        state('hosted_core / prepare-direct', ('success',))
        funded = True
    elif (not after_build_rerun and not same and not preclaim_run and wallet != 'success'
            and (initial['conclusion'] == 'cancelled' or (initial['conclusion'] == 'failure'
                 and (wallet == 'failure' or before_wallet)))):
        from funded_reuse import select

        funded = select(source, controller, metadata, root=root) is not None
    if not same and not preclaim_run:
        verify_delta(root, source, original, controller, funded=funded,
                     preclaim_stage=outputs.get('preclaim_diagnostic'))
    if refresh_upgrade:
        require(core_run or signing or os.environ.get('GITHUB_RUN_ATTEMPT') == '1',
                'Wallet recovery requires a fresh dispatch')
        for number in history.jobs:
            history.state('hosted_core / reserve', (None, 'skipped'), attempt=number)
        require_original_unfunded_inputs(root, source, original, controller, metadata)
        if not core_run:
            outputs.update(retained_direct_preparation(root, history, prepared, controller))
    if approved_upgrade or funded_build_rerun:
        outputs['reuse_funded'] = 'true'
    elif funded and not core_run:
        if orphaned_upgrade:
            require(signing or os.environ.get('GITHUB_RUN_ATTEMPT', '1') == '1',
                    'An interrupted installed upgrade requires a fresh dispatch')
            require_original_unfunded_inputs(root, source, original, controller, metadata)
        outputs.update(funded_recovery_artifacts(root, source, controller, history, metadata,
                                                orphaned_upgrade=orphaned_upgrade))
        outputs['reuse_funded'] = 'true'
    elif wallet == 'success':
        require(not preclaim_run, 'Passing wallet cannot start a linked claim')
    elif not core_run:
        # A verified cancelled build rerun can omit jobs the first attempt never created.
        verified_cancelled_rerun = after_build_rerun and initial['conclusion'] == 'cancelled'
        core_state = state('hosted_core')
        missing_core = gate_rerun or core_state == 'skipped' or (verified_cancelled_rerun and core_state is None)
        require(not same and (missing_core or original_preclaim or before_wallet),
                'Original job did not reach the required boundary: wallet or qualified funded reuse')
        publisher_stopped = publisher == 'skipped' or (verified_cancelled_rerun and publisher in (None, 'cancelled'))
        require(publisher_stopped and not history.contains(*WALLET_RECEIPTS),
                'Wallet recovery requires a stopped publisher and no previous wallet receipt')
        if missing_core and not (original_preclaim or gate_rerun):
            prefixes = tuple(hosted_release_job_names(history.run['path'], 'hosted_core /'))
            require(not any(job['name'].startswith(prefixes) for job in history.jobs[1]),
                    'Skipped-wallet recovery requires no previous wallet execution')
        if later_build:
            require(after_build_rerun and not original_preclaim and run['conclusion'] in ('failure', 'success'),
                    'Fresh wallet build rerun needs an interrupted run that never entered wallet acceptance')
            if initial['conclusion'] == 'failure' and run['conclusion'] == 'success' and not gate_rerun:
                require(any(state(role, attempt=1) == 'failure' for role in BUILD_PRODUCERS),
                        'Successful rerun did not recover a failed original APK producer')
                state('publish', ('skipped',), attempt=run['run_attempt'])
            require(signing or os.environ.get('GITHUB_RUN_ATTEMPT') == '1',
                    'Wallet recovery requires a fresh dispatch')
            fresh_build_rerun = True
        from hosted_claim import PREFIX
        from release_inputs import version_code

        ref = PREFIX + 'release-' + str(version_code(root, source))
        if preclaim_run:
            preclaim = unused_reservation(root, source, controller, run_id, original, preclaim_run, metadata)
            outputs['previous_reservation'] = preclaim.commit
            diagnostic = verify_delta(root, source, original, controller, preclaim_stage=preclaim.stage)
            if diagnostic:
                outputs['preclaim_diagnostic'] = diagnostic
        if not signing:
            reservations = metadata.api('/git/matching-refs/' + ref.removeprefix('refs/'))
            linked = ref + '-preclaim-recovery'
            forbidden = (linked,) if preclaim_run else (ref, linked)
            require(not any(row['ref'] in forbidden for row in reservations),
                    'This release already has a protected funding reservation')
        outputs['run_missing_core'] = 'true'
    if same and not quote_succeeded and quote_result == 'failure':
        if not quote_run and not own_quote_retry:
            outputs['same_controller_retry'] = 'true'
    elif same:
        require(original_quote, 'Same-controller quote retry requires a live receipt or the original transient failure')
    wallet_pending = ('core_receipt_id' not in outputs and
                      (outputs.get('run_missing_core') == 'true' or outputs.get('reuse_funded') == 'true'))
    quote_valid_through = None
    if wallet_pending and (original_quote or quote_run):
        # Use the same dispatch creation time at admission and signing. The wallet
        # runner checks actual remaining retention again before a reservation.
        quote_valid_through = (job_timestamp(dispatch.get('created_at')) +
                               timedelta(minutes=WALLET_JOB_MINUTES + PUBLISH_JOB_MINUTES))
    quote_too_short = False
    if original_quote and quote_inputs_match(root, original, controller):
        original_valid_through = quote_valid_through
        if core_run and quote_run:
            # Retain the wallet dispatch's quote-selection window in a later signing recovery.
            original_valid_through = (job_timestamp(selected_wallet_started) +
                                      timedelta(minutes=WALLET_JOB_MINUTES + PUBLISH_JOB_MINUTES))
        quote_record = history.retained('hosted-quote-receipt', QUOTE_JOBS[0], valid_through=original_valid_through,
                                        confirm_upload=after_build_rerun)
        quote_too_short = quote_record is None
        if quote_record is not None:
            require(not quote_run, 'The original run already has a passing quote receipt')
            outputs.update(quote_receipt_id=quote_record[0], quote_controller=original, quote_run=int(run_id))
    if quote_run:
        outputs.update(resolve_quotes(root, source, controller, original, quote_run, metadata, original_run=run_id,
                                      retry_allowed=quote_result == 'failure' and not quote_succeeded, funded=funded,
                                      preclaim=bool(preclaim_run),
                                      preclaim_stage=outputs.get('preclaim_diagnostic'), valid_through=quote_valid_through))
    if (fresh_build_rerun or (quote_too_short and outputs.get('run_missing_core') == 'true')) and \
            'quote_receipt_id' not in outputs:
        outputs['quote_before_claim'] = 'true'
    if own_quote_retry:
        outputs.update(resolve_quotes(root, source, controller, original, os.environ['GITHUB_RUN_ID'], metadata,
                                      original_run=run_id, retry_allowed=True, historical=True))
    if quote_result == 'failure' and not quote_succeeded and (outputs.get('same_controller_retry')
                                                             or outputs.get('quote_controller') == original):
        require_transient_quote_failure(metadata, history.job(QUOTE_JOBS[0], 1))
    if signing and outputs.get('same_controller_retry'):
        same_controller_retry(source, controller, run_id, metadata, signing=True)
    verify_recovered_receipts(root, source, controller, run_id, outputs, metadata,
                             original_prepared=prepared, original_reserve=reserve)
    return outputs


def funded_recovery_artifacts(root, source, controller, history, metadata, *, orphaned_upgrade=False):
    from hosted_claim import binding, ref_for, verify
    from release_inputs import version_code

    run = history.attempt(1)
    state = history.state
    cancelled = run['conclusion'] == 'cancelled'
    interrupted = ('cancelled', None) if cancelled else ()
    wallet = state('hosted_core / wallet', ('failure', 'skipped', *interrupted))
    reserve = state('hosted_core / reserve', ('success', 'skipped', *interrupted))
    state('publish', ('skipped', *interrupted))
    prepared = state('hosted_core / prepare-direct', ('success', 'failure', 'cancelled', 'skipped', None))
    require(orphaned_upgrade or not history.contains(*WALLET_RECEIPTS),
            'Funded recovery requires no previous wallet receipt')
    require(cancelled or wallet != 'skipped' or stopped_before_wallet(history),
            'Skipped wallet requires a verified preparation failure')
    require(reserve != 'skipped' or wallet != 'failure' or prepared == 'success',
            'Unfunded wallet failure requires a passing direct preparation')

    value = binding(source, run['head_sha'], version_code(root, source), run['id'], False)
    ref = ref_for(value)
    reservations = metadata.api('/git/matching-refs/' + ref.removeprefix('refs/'))
    require(not any(row['ref'] == ref + '-preclaim-recovery' for row in reservations),
            'This release already has a linked funding reservation')
    existing = [row for row in reservations if row['ref'] == ref]
    if reserve == 'success' or existing:
        require(len(existing) == 1, 'Expected the original protected funding reservation')
        verify(value, existing[0]['object']['sha'], metadata)

    return retained_direct_preparation(root, history, prepared, controller)


def direct_preparation_matches(root, producer, controller):
    if producer == controller:
        return True
    delta = git(root, 'diff', '--no-renames', '--name-only', '-z', producer, controller)
    changed = set(filter(None, delta.decode().split('\0')))
    if changed & DIRECT_PREPARATION_INPUTS:
        return False
    if HOSTED_CORE_WORKFLOW not in changed:
        return True

    def prepare_job(revision):
        workflow = git(root, 'show', f'{revision}:{HOSTED_CORE_WORKFLOW}')
        # A YAML alias can import values from a sibling job. Re-prepare on a
        # changed workflow with possible aliases instead of resolving them here.
        if b'*' in workflow:
            return None
        before, marker, remainder = workflow.partition(b'\njobs:\n')
        if not marker:
            return None
        key = rb'''(?:[A-Za-z_][\w-]*|'[^'\r\n]+'|"[^"\r\n]+")[ \t]*:'''
        boundary = re.search(rb'(?m)^' + key, remainder)
        jobs, after = (remainder[:boundary.start()], remainder[boundary.start():]) if boundary else (remainder, b'')
        entries = re.split(rb'(?m)(?=^  ' + key + rb')', jobs)
        shape = rb'''^  (?:prepare-direct|'prepare-direct'|"prepare-direct")[ \t]*:'''
        prepare = [entry for entry in entries if re.match(shape, entry)]
        if len(prepare) != 1 or re.search(rb'\bneeds\b', prepare[0]):
            return None
        return before, after, prepare[0]

    original, current = prepare_job(producer), prepare_job(controller)
    return original is not None and original == current


def retained_direct_preparation(root, history, prepared, controller):
    candidates = [row for row in history.artifacts if row['name'] == 'core-direct-candidate']
    require(len(candidates) <= 1, 'Expected one original direct preparation artifact')
    if (prepared == 'success' and candidates and candidates[0].get('expired') is False
            and direct_preparation_matches(root, history.run['head_sha'], controller)):
        return {'prepared_id': history.retained('core-direct-candidate', first_attempt=True)[0]}
    return {}


def unused_reservation(root, source, controller, original_run, original, prior_run, metadata):
    from hosted_claim import binding, ref_for, verify
    from release_inputs import version_code

    require(re.fullmatch(r'[1-9][0-9]*', prior_run),
            'Exact prior pre-claim run required')
    run = metadata.api('/actions/runs/' + prior_run)
    prior = run['head_sha']
    require(trusted_producer(run, prior_run, maintenance=prior_run == original_run) and prior != controller
            and git(root, 'merge-base', prior, controller).decode().strip() == prior,
            'Prior pre-claim run does not match the trusted recovery controller')
    if prior_run == original_run:
        require(prior == original, 'Original pre-claim run has a different controller')
    else:
        verify_delta(root, source, original, prior)
    history = UnpublishedRun(metadata, run)
    initial = history.attempt(1)
    interrupted = initial['conclusion'] == 'cancelled'
    require(initial['conclusion'] in ('failure', 'cancelled') and not history.contains(*WALLET_RECEIPTS),
            'Expected a failed or cancelled first pre-claim attempt without a wallet receipt')
    reserve_name, wallet_name = 'hosted_core / reserve', 'hosted_core / wallet'
    history.state('admit_hosted', ('success',))
    acknowledged = history.state(reserve_name, ('success', 'failure', 'cancelled')) == 'success'
    wallet_outcomes = ('skipped',)
    if acknowledged:
        wallet_outcomes = ('failure', 'cancelled', 'skipped') if interrupted else ('failure',)
    wallet_state = history.state(wallet_name, wallet_outcomes)
    history.state('publish', ('skipped',))
    reserve = history.job(reserve_name, 1)
    for number in range(2, run['run_attempt'] + 1):
        require(history.state(wallet_name, attempt=number) in ('skipped', None),
                'A later attempt executed the prior wallet')
        if not acknowledged:
            later_wallet = history.job(wallet_name, number)
            require(later_wallet is None or not later_wallet.get('steps'),
                    'Skipped wallet metadata describes executed steps')
        later = history.job(reserve_name, number)
        if history.state(reserve_name, attempt=number) in ('skipped', None):
            continue
        require(acknowledged and copied_job_matches(reserve, later) and
                job_timestamp(initial.get('run_started_at')) <= job_timestamp(reserve.get('started_at')) <=
                job_timestamp(reserve.get('completed_at')) <
                job_timestamp(history.attempt(number).get('run_started_at')),
                'A later attempt executed a new funding reservation')
    wallet = history.job(wallet_name, 1)
    if wallet_state == 'skipped':
        require(not wallet.get('steps'), 'Skipped wallet metadata describes executed steps')
        stage = 'wallet_not_admitted'
    elif wallet_stopped_at_artifact_intake(wallet, interrupted):
        stage = 'artifact_intake'
    else:
        require(not interrupted, 'Cancelled wallet did not prove it stopped before the driver')
        stage = wallet_log_preclaim_stage(metadata, wallet['id'])
    value = binding(source, prior, version_code(root, source), int(prior_run), False)
    commit = metadata.api('/git/ref/' + ref_for(value).removeprefix('refs/'))['object']['sha']
    verify(value, commit, metadata)
    return PreclaimReservation(commit, stage)


def wallet_stopped_at_artifact_intake(wallet, interrupted=False):
    # GitHub uses these exact names for the pinned actions in the first wallet job.
    intake_names = {
        'Run actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1',
        'Verify one-use reservation',
        'Run actions/setup-java@77dd5b2ce225ea11469928ac317850245a74ae78',
        'Run actions/setup-node@949feb2413d6458794dcd2491c4babbbce0c15c1',
        'Run actions/download-artifact@9000827ccba6bdab643e8b6fd33ac0654aef8333',
        'Verify and run the staged Tor binary without a download',
        'Run oras-project/setup-oras@5e2f2482b30b0cb3e14e67f89a80c88c659a7c63',
        'Retrieve exact private upgrade pair',
        'Fetch bound testnet pair',
        'Prepare reviewed wallet acceptance inputs',
    }
    steps = wallet.get('steps') or ()
    intake = [step for step in steps if step.get('name') in intake_names]
    endings = ('failure', 'cancelled') if interrupted else ('failure',)
    failed = [step for step in intake if step.get('conclusion') in endings]
    driver = [step for step in steps if step.get('name') == 'Run isolated testnet acceptance']
    return (len(failed) == len(driver) == 1 and len({step['name'] for step in intake}) == len(intake)
            and failed[0].get('status') == driver[0].get('status') == 'completed'
            and driver[0].get('conclusion') == 'skipped'
            and type(failed[0].get('number')) is int and type(driver[0].get('number')) is int
            and 0 < failed[0]['number'] < driver[0]['number'])


def proved_public_faucet_readiness_failure(lines, failure):
    prefix = b'Hosted faucet readiness '
    reports = [(index, line.removeprefix(prefix)) for index, line in enumerate(lines) if line.startswith(prefix)]
    probe_stages = [line for line in lines if line.startswith(b'CORE_STAGE ')]
    receipt = b'CORE_STAGE receiptProbe passed'
    rpc = b'CORE_STAGE rpcProbe passed'
    if len(reports) != 1 or probe_stages not in ([receipt], [receipt, rpc]):
        return False
    index, report = reports[0]
    failed = lines.index(failure)
    if lines.index(probe_stages[-1]) >= failed or index <= failed or not report.startswith(b'{'):
        return False
    try:
        pairs = json.loads(report, object_pairs_hook=tuple)
    except ValueError:
        return False
    status = dict(pairs)
    return (len(status) == len(pairs) and status.get('stage') == 'faucet_status'
            and type(status.get('claim_requests')) is int and status['claim_requests'] == 0)


def wallet_log_preclaim_stage(metadata, wallet_id):
    log = subprocess.check_output([metadata.gh, 'api', '--allow-escape-sequences',
                                   metadata.repo + f'/actions/jobs/{int(wallet_id)}/logs'], timeout=30)
    lines = [re.sub(rb'^[0-9]{4}-[0-9TZ:.-]+Z ', b'', line) for line in log.splitlines()]
    prefix = b'Hosted lifecycle failed at '
    failure_lines = [line.removeprefix(prefix) for line in lines if line.startswith(prefix)]
    provision_prefix = b'Hosted wallet provisioning stopped at '
    provision_lines = [line.removeprefix(provision_prefix) for line in lines if line.startswith(provision_prefix)]
    if provision_lines:
        stages = (b'emulator_runtime', b'emulator_image', b'emulator_boot', b'wallet_input_preparation')
        require(len(log) <= 1024**2 and len(provision_lines) == 1 and not failure_lines
                and provision_lines[0] in (stage + b', claim state no-POST' for stage in stages)
                and b'Hosted wallet lifecycle entered' not in lines
                and not any(line.startswith(b'CORE_STAGE ') for line in lines),
                'Prior wallet did not prove failure before any funding request')
        return provision_lines[0].split(b',', 1)[0].decode('ascii')
    recipient, sender = b'CORE_STAGE recipient passed', b'CORE_STAGE sender passed'
    startup_failed = (len(failure_lines) == 1
                      and failure_lines[0] in (b'networkTargets, claim state no-POST',
                                               b'receiptProbe, claim state no-POST',
                                               b'rpcProbe, claim state no-POST',
                                               b'torModeSave, claim state no-POST',
                                               b'torModeResume, claim state no-POST')
                      and recipient not in lines and sender not in lines)
    readiness_failed = (failure_lines == [b'preclaim_readiness, claim state no-POST']
                        and sender in lines)
    budget_closed = (failure_lines == [b'funding_time_budget, claim state no-POST']
                     and sender in lines)
    receipt_probe = b'CORE_STAGE receiptProbe passed'
    readiness_body_failed = (failure_lines == [b'faucet_readiness_body, claim state no-POST']
                             and lines.count(receipt_probe) == 1 and recipient not in lines and sender not in lines
                             and lines.index(receipt_probe) < lines.index(prefix + failure_lines[0]))
    public_faucet_failed = (failure_lines == [b'faucet_readiness, claim state no-POST']
                            and proved_public_faucet_readiness_failure(lines, prefix + failure_lines[0]))
    status_failed = (failure_lines in ([b'faucet_status_body, claim state no-POST'],
                                       [b'faucet_status_decode, claim state no-POST'],
                                       [b'faucet_wallet_unhealthy, claim state no-POST'])
                     and lines.count(recipient) == lines.count(sender) == 1
                     and lines.index(recipient) < lines.index(sender) < lines.index(prefix + failure_lines[0]))
    cap_refusal = (b'RuntimeError: Faucet challenge refused: '
                   b'{"error": "Daily payout cap reached. Try again tomorrow."}; no claim')
    cap_closed = (failure_lines == [b'funding_setup, claim state no-POST']
                  and all(lines.count(marker) == 1 for marker in (recipient, sender, cap_refusal))
                  and lines.index(recipient) < lines.index(sender) < lines.index(prefix + failure_lines[0])
                  < lines.index(cap_refusal))
    require(len(log) <= 1024**2 and (startup_failed or readiness_failed or budget_closed or
                                    readiness_body_failed or public_faucet_failed or status_failed or cap_closed)
            and b'CORE_STAGE fund passed' not in lines,
            'Prior wallet did not prove failure before any funding request')
    return failure_lines[0].split(b',', 1)[0].decode('ascii')


def stopped_recovery(run_id, metadata, *, historical=False):
    run = metadata.api('/actions/runs/' + run_id)
    require(trusted_producer(run, run_id, completed=not historical),
            'Expected the exact trusted recovery attempt before publication')
    history = UnpublishedRun(metadata, run)
    require(history.attempt(1)['conclusion'] in ('failure', 'cancelled', 'success'),
            'Expected a stopped initial recovery attempt')
    return history


def acceptance_workflow(root, revision, stage, *, linked_wallet=False):
    workflow = git(root, 'show', f'{revision}:{RELEASE_WORKFLOW}')
    # The canonical workflow places all acceptance and artifact production before publication.
    acceptance, marker, publication = workflow.partition(b'\n  publish:\n')
    headers = [line for line in (marker + publication).splitlines()
               if line.strip() and not line.startswith((b'    ', b'#', b'  #'))]
    expected = {b'  ' + name + b':' for name in PUBLICATION_JOBS}
    if not marker or len(headers) != len(set(headers)) or not set(headers) <= expected:
        raise ReceiptInputsChanged('Cannot establish the shared release workflow acceptance boundary')
    cutoff_input = (b'      monthly_cutoff:\n'
                    b'        description: UTC cutoff used for this routine discovery and preparation\n'
                    b"        type: string\n        default: ''\n")
    cutoff_env = b'          SELECTED_MONTHLY_CUTOFF: ${{ inputs.monthly_cutoff }}\n'
    call_inputs = re.search(rb'(?ms)^  workflow_call:\n    inputs:\n(.*?)(?=^    [^ ]|^  [^ ]|^[^ ]|\Z)',
                            acceptance)
    admit = re.search(rb'(?ms)^  admit_hosted:\n.*?(?=^  [^ ]|\Z)', acceptance)
    admission_env = re.search(rb'(?m)^      - id: admission\n        env:\n((?: {10}[^\n]+\n)+)'
                              rb'^        run: \|\n', admit.group()) if admit else None
    if (call_inputs and call_inputs.group(1).count(cutoff_input) == 1
            and admission_env and admission_env.group(1).count(cutoff_env) == 1
            and acceptance.count(cutoff_input) == acceptance.count(cutoff_env) == 1):
        acceptance = acceptance.replace(cutoff_input, b'').replace(cutoff_env, b'')
    quote_controller_output = b'      quote_receipt_controller: ${{ steps.admission.outputs.quote_controller }}\n'
    if admit and admit.group().count(quote_controller_output) == acceptance.count(quote_controller_output) == 1:
        acceptance = acceptance.replace(quote_controller_output, b'')
    # The opposite acceptance job cannot provide artifacts or execute a step for this receipt.
    if stage == 'Quote':
        independent = (b'hosted_core',)
    else:
        independent = (b'hosted_quotes', b'reserve_quote_retry')
        if not linked_wallet:
            independent += (b'recovery_quotes',)
    for name in independent:
        acceptance = re.sub(rb'(?ms)^  ' + name + rb':\n.*?(?=^  [^ ]|\Z)', b'', acceptance)
    if stage == 'Wallet':
        core = re.search(rb'(?ms)^  hosted_core:\n.*?(?=^  [^ ]|\Z)', acceptance)
        retained_quote_receipt = (
            b'      original_quote_receipt: >-\n'
            b'        ${{ needs.admit_hosted.outputs.quote_receipt_id\n'
            b"        && format('{0}:{1}:{2}', needs.admit_hosted.outputs.quote_receipt_id,\n"
            b'        needs.admit_hosted.outputs.quote_receipt_run, needs.admit_hosted.outputs.quote_receipt_controller)'
        )
        reservation_inputs = (
            b'      original_quote_id: ${{ needs.admit_hosted.outputs.quote_id }}\n',
            retained_quote_receipt + b" || '' }}\n",
            retained_quote_receipt + (
                b"\n        || (needs.recovery_quotes.result == 'success' && needs.recovery_quotes.outputs.receipt_id\n"
                b"        && format('{0}:{1}:{2}', needs.recovery_quotes.outputs.receipt_id, github.run_id, github.sha))"
                b" || '' }}\n"
            ),
        )
        if core:
            body = core.group()
            for line in reservation_inputs:
                if body.count(line) == 1:
                    body = body.replace(line, b'', 1)
            acceptance = acceptance[:core.start()] + body + acceptance[core.end():]
    unsigned = re.search(rb'(?ms)^  unsigned:\n.*?(?=^  [^ ]|\Z)', acceptance)
    if unsigned:
        archive_retention = (
            rb'(?m)^( {10}name: validated-unsigned-apk\n {10}path: artifact/\n'
            rb' {10}if-no-files-found: error\n {10}retention-days: )[37]$'
        )
        normalized, count = re.subn(archive_retention, rb'\g<1>7', unsigned.group())
        if count == 1:
            acceptance = acceptance[:unsigned.start()] + normalized + acceptance[unsigned.end():]
    return acceptance


def quote_inputs_match(root, producer, controller):
    try:
        verify_receipt_delta(root, producer, controller, 'Quote')
    except ReceiptInputsChanged as error:
        print(f'{error}. Require a fresh unfunded quote receipt.')
        return False
    return True


def shared_claim_functions(root, revision):
    source = git(root, 'show', f'{revision}:{CLAIM_SCRIPT}')
    functions = [node for node in ast.parse(source).body
                 if isinstance(node, ast.FunctionDef) and node.name == 'main' and not node.decorator_list]
    if len(functions) != 1:
        raise ReceiptInputsChanged('Cannot establish the hosted claim command boundary')
    command = functions[0]
    lines = source.splitlines(keepends=True)
    if lines[command.lineno - 1] != b'def main():\n' or command.body[0].lineno <= command.lineno:
        raise ReceiptInputsChanged('Cannot establish the hosted claim command signature')
    # The CLI is used to reserve a funded wallet run. Receipt verification and
    # the independent quote reservation import the shared functions above it.
    return b''.join(lines[:command.lineno] + lines[command.end_lineno:])


def wallet_claim_wiring(root, revision):
    source = git(root, 'show', f'{revision}:{HOSTED_CORE_WORKFLOW}')
    # The same source and build-tools commands can run in a separate, unprivileged pre-driver step.
    preparation = (
        b'          git cat-file -e "$ZEC_CORE_SOURCE^{commit}" 2>/dev/null || git fetch --no-tags origin "$ZEC_CORE_SOURCE"\n'
        b'          if [[ ! -x "$ANDROID_HOME/build-tools/36.0.0/zipalign" ]]; then\n'
        b"""            timeout 180 "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --install 'build-tools;36.0.0'\n"""
        b'          fi\n'
    )
    driver = (
        b'      - name: Run isolated testnet acceptance\n'
        b'        env:\n'
        b"          ZEC_CORE_RESULT: ${{ runner.temp }}/${{ inputs.reuse_funded && 'hosted-upgrade.json' || 'hosted-core.json' }}\n"
        b'        run: |\n'
    )
    split = b'      - name: Prepare reviewed wallet acceptance inputs\n        run: |\n' + preparation + driver
    if source.count(split) == 1:
        source = source.replace(split, driver + preparation, 1)
    # These exact additions check expiry at reservation and at the queued wallet, without changing receipt bytes.
    expiry_guard = (
        b"      original_quote_receipt:\n        type: string\n        default: ''\n",
        b'          ORIGINAL_QUOTE_RECEIPT: ${{ inputs.original_quote_receipt }}\n',
        (b'          RECOVERY_TESTNET_ID: ${{ inputs.artifact_id }}\n'
         b'          RECOVERY_EMULATOR_ID: ${{ inputs.original_quote_id }}\n'
         b'          RECOVERY_QUOTE_RECEIPT: ${{ inputs.original_quote_receipt }}\n'),
        b'          from quote_recovery import require_wallet_recovery_inputs\n',
        (b"              require_wallet_recovery_inputs(Metadata(), run, controller, core_id=os.environ['RECOVERY_TESTNET_ID'],\n"
         b"                                             emulator_id=os.environ['RECOVERY_EMULATOR_ID'],\n"
         b"                                             quote_receipt=os.environ['RECOVERY_QUOTE_RECEIPT'])\n"),
    )
    if all(source.count(part) == 1 for part in expiry_guard):
        for part in expiry_guard:
            source = source.replace(part, b'', 1)
    # The no-claim upgrade adds the same intake check without changing a passing Wallet receipt.
    upgrade_expiry_guard = (
        (b'          UPGRADE_RECOVERY_RUN: ${{ inputs.original_run }}\n'
         b'          UPGRADE_EMULATOR_ID: ${{ inputs.original_quote_id }}\n'
         b'          UPGRADE_QUOTE_RECEIPT: ${{ inputs.original_quote_receipt }}\n'),
        (b'          from quote_recovery import require_wallet_recovery_inputs as check_upgrade_inputs\n'
         b'          from release_metadata import Metadata\n'),
        (b"          if os.environ['UPGRADE_RECOVERY_RUN']:\n"
         b"              check_upgrade_inputs(Metadata(), os.environ['ORIGINAL_RUN'], os.environ['ORIGINAL_CONTROLLER'],\n"
         b"                                   core_id=os.environ['ORIGINAL_CORE_ID'], emulator_id=os.environ['UPGRADE_EMULATOR_ID'],\n"
         b"                                   quote_receipt=os.environ['UPGRADE_QUOTE_RECEIPT'])\n"),
    )
    production_expiry_guard = upgrade_expiry_guard[-1].replace(
        b"quote_receipt=os.environ['UPGRADE_QUOTE_RECEIPT'])\n",
        b"quote_receipt=os.environ['UPGRADE_QUOTE_RECEIPT'],\n"
        b"                                   production_id=os.environ['PRODUCTION_ID'])\n",
    )
    guards = (upgrade_expiry_guard, (*upgrade_expiry_guard[:-1], production_expiry_guard))
    for guard in guards:
        if all(source.count(part) == 1 for part in guard):
            for part in guard:
                source = source.replace(part, b'', 1)
            break
    existing = (b'          ORIGINAL_ARTIFACT_RUN: ${{ inputs.original_run }}\n'
                b'          PREVIOUS_RESERVATION:')
    guarded = existing.replace(b'          PREVIOUS_RESERVATION:',
                               b'          ORIGINAL_PRODUCTION_ID: ${{ inputs.production_id }}\n'
                               b'          PREVIOUS_RESERVATION:')
    if source.count(guarded) == 1:
        source = source.replace(guarded, existing, 1)
    # These inputs are read only by the reservation command.
    original_ids = (b'          ORIGINAL_TESTNET_ID: ${{ inputs.artifact_id }}\n'
                    b'          ORIGINAL_EMULATOR_ID: ${{ inputs.original_quote_id }}\n')
    full_guard = guarded.replace(b'          PREVIOUS_RESERVATION:',
                                 original_ids + b'          PREVIOUS_RESERVATION:')
    input_def = b"      original_quote_id:\n        type: string\n        default: ''\n"
    if source.count(full_guard) == source.count(input_def) == 1:
        source = source.replace(full_guard, existing, 1).replace(input_def, b'', 1)
    # A recovery wallet checks the same production artifact after the runner queues.
    # The extra check leaves the verified byte identity and all acceptance steps unchanged.
    guarded_import = (b'          from hosted_release import artifact_record, stage\n'
                       b'          from quote_recovery import require_wallet_archive_lifetime\n')
    guarded_product = (b"          archive = artifact_record(Metadata(), os.environ['PRODUCTION_ID'], 'validated-unsigned-apk',\n"
                       b'                                    run, controller)\n'
                       b"          if os.environ['ORIGINAL_CONTROLLER']:\n"
                       b'              require_wallet_archive_lifetime(archive)\n'
                       b"          product = {key: archive[key] for key in ('id', 'digest', 'size_in_bytes')}\n")
    if source.count(guarded_import) == source.count(guarded_product) == 1:
        source = source.replace(guarded_import, b'          from hosted_release import artifact, stage\n', 1)
        source = source.replace(guarded_product, (b"          product = artifact(Metadata(), os.environ['PRODUCTION_ID'], 'validated-unsigned-apk',\n"
                       b'                             run, controller)\n'), 1)
    return source


def verify_receipt_delta(root, producer, controller, stage, *, linked_wallet=False):
    if producer == controller:
        return
    require(git(root, 'merge-base', producer, controller).decode().strip() == producer,
            stage + ' receipt controller is not an ancestor of the signer')
    delta = git(root, 'diff', '--no-renames', '--name-only', '-z', producer, controller)
    paths = PUBLICATION_PATHS - SHARED_ACCEPTANCE_PATHS
    if stage == 'Quote':
        paths = paths | {
            '.github/workflows/hosted-core.yml', '.private/hosted_core.py',
            '.private/prepare_direct_core.py',
        } | PRECLAIM_DIAGNOSTIC_PATHS
    elif stage == 'Wallet':
        paths = paths | {
            '.private/hosted_quote_probe.py', '.private/tor_resident_ui_driver.py',
            '.private/size_workflow_ui_scenario.py', '.github/workflows/hosted-acceptance-probe.yml',
            '.github/workflows/quote-bridge.yml',
        }
    changed = set(filter(None, delta.decode().split('\0')))
    preserve_cadence_recovery(root, producer, controller, changed)
    if (stage == 'Wallet' and QUOTE_BRIDGE_SOURCE in changed
            and reviewed_quote_runner_transition(root, producer, controller, QUOTE_BRIDGE_SOURCE)):
        changed.remove(QUOTE_BRIDGE_SOURCE)
    if CLAIM_SCRIPT in changed:
        if shared_claim_functions(root, producer) != shared_claim_functions(root, controller):
            raise ReceiptInputsChanged(stage + ' execution inputs changed in the shared claim code')
        changed.remove(CLAIM_SCRIPT)
    if stage == 'Wallet' and HOSTED_CORE_WORKFLOW in changed:
        if wallet_claim_wiring(root, producer) != wallet_claim_wiring(root, controller):
            raise ReceiptInputsChanged('Wallet execution inputs changed in the hosted core workflow')
        changed.remove(HOSTED_CORE_WORKFLOW)
    if not changed <= paths:
        raise ReceiptInputsChanged(stage + ' execution inputs changed after the passing receipt')
    if RELEASE_WORKFLOW in changed:
        before = acceptance_workflow(root, producer, stage, linked_wallet=linked_wallet)
        current = acceptance_workflow(root, controller, stage, linked_wallet=linked_wallet)
        if before != current:
            raise ReceiptInputsChanged(stage + ' execution inputs changed in the shared release workflow')


def diagnostic_stage_for_linked_wallet(root, source, original, controller, original_run, core_run, metadata):
    from hosted_claim import binding, ref_for, verify
    from release_inputs import version_code

    version = version_code(root, source)
    value = binding(source, controller, version, int(core_run), False)
    primary_ref = ref_for(value).removeprefix('refs/')
    primary = metadata.api('/git/ref/' + primary_ref)['object']['sha']
    linked = metadata.api('/git/ref/' + primary_ref + '-preclaim-recovery')['object']['sha']
    verify(binding(source, controller, version, int(core_run), False, primary), linked, metadata)
    first = json.loads(metadata.api('/git/commits/' + primary)['message'])
    prior = unused_reservation(root, source, controller, original_run, original, str(first['run']), metadata)
    require(prior.commit == primary, 'Linked recovery names a different unused reservation')
    return prior.stage


def resolve_core(root, source, controller, original, core_run, metadata, *, original_history, require_unfunded=False):
    require(re.fullmatch(r'[1-9][0-9]*', core_run), 'Exact wallet recovery run required')
    history = stopped_recovery(core_run, metadata)
    core_controller, state = history.run['head_sha'], history.state
    state('hosted_core / wallet', ('success',))
    reserve = state('hosted_core / reserve', ('success', 'skipped'))
    funded = reserve == 'skipped'
    require(not require_unfunded or funded, 'Replacing an unfunded upgrade requires a zero-claim wallet run')
    def find_linked_preclaim():
        return diagnostic_stage_for_linked_wallet(
            root, source, original, core_controller, str(original_history.run['id']), core_run, metadata)

    diagnostic = verify_delta(root, source, original, core_controller, funded=funded,
                              find_linked_preclaim=find_linked_preclaim)
    verify_receipt_delta(root, core_controller, controller, 'Wallet')
    receipt = 'hosted-upgrade-receipt' if funded else 'hosted-core-receipt'
    other = 'hosted-core-receipt' if funded else 'hosted-upgrade-receipt'
    require(not history.contains(other), 'Ambiguous wallet recovery receipts')
    result = dict(core_receipt_id=history.retained(receipt, first_attempt=True)[0],
                  core_run=int(core_run), core_controller=core_controller)
    if diagnostic:
        result['preclaim_diagnostic'] = diagnostic
    prepared = state('hosted_core / prepare-direct', ('success', 'skipped', None) if funded else ('success',))
    if prepared == 'success':
        prepared_history = history
    else:
        require(original_history.state('hosted_core / prepare-direct') == 'success',
                'Prior upgrade requires a passing direct preparation job')
        prepared_history = original_history
    require(direct_preparation_matches(root, prepared_history.run['head_sha'], core_controller),
            'Wallet recovery used direct preparation from different inputs')
    result.update(prepared_id=prepared_history.retained('core-direct-candidate', first_attempt=True)[0],
                  prepared_run=prepared_history.run['id'], prepared_controller=prepared_history.run['head_sha'])
    if funded:
        result['reuse_funded'] = 'true'
    return result, history.run.get('created_at')


def resolve_quotes(root, source, controller, original, quote_run, metadata, *, original_run='', retry_allowed=False,
                   funded=False, historical=False, preclaim=False, preclaim_stage=None, valid_through=None):
    require(re.fullmatch(r'[1-9][0-9]*', quote_run) and quote_run != original_run, 'Exact quote recovery run required')
    history = stopped_recovery(quote_run, metadata, historical=historical)
    quote_controller = history.run['head_sha']
    selected = history.retained('hosted-quote-receipt', *QUOTE_JOBS,
                                first_attempt=historical or quote_controller == original, valid_through=valid_through)
    require(selected is not None, 'Selected quote recovery receipt expires before wallet and signing can finish')
    receipt, producer = selected
    linked = producer['name'] in hosted_release_job_names(history.run['path'], QUOTE_JOBS[1])
    if quote_controller == original:
        require(retry_allowed and original_run and not linked,
                'Same-controller quote receipt requires the original transient quote failure')
        history.state('reserve_quote_retry', ('success',))
        verify_quote_reservation(source, original, original_run, quote_run, metadata)
    else:
        require(not historical, 'Signer rerun requires the original quote retry controller')
        verify_delta(root, source, original, quote_controller, funded=funded and not linked,
                     preclaim_stage=preclaim_stage)
    if preclaim and linked:
        require(quote_controller != controller and producer['run_attempt'] == 1,
                'Linked claim requires the prior stopped quote recovery')
        require(stopped_before_wallet(history), 'Linked claim requires a wallet stopped before reservation')
    verify_receipt_delta(root, quote_controller, controller, 'Quote')
    return dict(quote_receipt_id=receipt, quote_controller=quote_controller, quote_run=int(quote_run))
