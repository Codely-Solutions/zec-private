"""Trusted acceptance requirements, reusable input bindings and strict receipts.

No candidate modules are imported by the signing controller. Hashes identify
normalized tracked bytes; APK digests identify the binaries actually executed.
"""
import hashlib
import json
import re
import subprocess
from pathlib import Path

from published_history import source_revision

ROOT = Path(__file__).resolve().parents[1]
POLICY_VERSION = 1
CORE_TEST_SOURCE = '.private/core-wallet/src/co/electriccoin/zcash/app/CoreWalletAcceptance.kt'
DETERMINISTIC_TEST_SOURCE_SETS = ('/src/test/', '/src/androidTest/', '/src/commonTest/')
PROFILES = {'core-testnet', 'core-build', 'production-quotes', 'core-runtime'}
CORE_BINDING = 'core-runtime-v1'
CORE_STAGES = {'fund', 'upgrade', 'send', 'restart', 'restore', 'interruption'}
BASELINE_INSTRUMENTATION_STAGES = {'networkTargets', 'recipient', 'sender', 'fund'}
CANDIDATE_INSTRUMENTATION_STAGES = {'upgrade', 'transport', 'send', 'restart', 'restore'}
TOR_MODE_GATE = 'ui-lib/src/main/java/co/electriccoin/zcash/global/WalletSdkTransportGate.kt'
TOR_MODE_STAGES = (('torModeSave', False), ('torModeResume', True),
                   ('torModeSave', True), ('torModeResume', False))
TOR_MODE_INPUTS = {
    TOR_MODE_GATE,
    'gradle.properties',
    'settings.gradle.kts',
    'ui-lib/src/main/java/co/electriccoin/zcash/di/CoreModule.kt',
    'ui-lib/src/main/java/co/electriccoin/zcash/di/ProviderModule.kt',
    'ui-lib/src/main/java/co/electriccoin/zcash/global/WalletCoordinatorFactory.kt',
    'ui-lib/src/main/java/co/electriccoin/zcash/ui/MainActivity.kt',
    'ui-lib/src/main/java/co/electriccoin/zcash/ui/RootNavGraph.kt',
    'ui-lib/src/main/java/co/electriccoin/zcash/ui/common/provider/HttpClientProvider.kt',
    'ui-lib/src/main/java/co/electriccoin/zcash/ui/common/provider/IsTorEnabledStorageProvider.kt',
    'ui-lib/src/main/java/co/electriccoin/zcash/ui/common/provider/SynchronizerProvider.kt',
    'ui-lib/src/main/java/co/electriccoin/zcash/ui/common/provider/WalletTransportAccess.kt',
    'ui-lib/src/main/java/co/electriccoin/zcash/ui/common/repository/WalletRepository.kt',
    'ui-lib/src/main/java/co/electriccoin/zcash/ui/common/usecase/OptInExchangeRateAndTorUseCase.kt',
}
TOR_MODE_SETTINGS_PATH = 'ui-lib/src/main/java/co/electriccoin/zcash/ui/screen/tor/settings/'

# Unknown product changes retain live Tor acceptance. Keep this list limited
# to reviewed presentation and fiat refresh scheduling inputs.
DIRECT_PRODUCT_PATHS = {
    'ui-lib/src/main/java/co/electriccoin/zcash/ui/common/repository/ExchangeRateRepository.kt',
    'ui-lib/src/main/java/co/electriccoin/zcash/ui/common/wallet/StaleLock.kt',
    'ui-lib/src/main/java/co/electriccoin/zcash/ui/common/wallet/RefreshLock.kt',
    'ui-design-lib/src/main/res/ui/common/values/strings.xml',
    'ui-design-lib/src/main/res/ui/common/values-es/strings.xml',
}
DIRECT_PRESENTATION_PREFIXES = (
    'ui-lib/src/main/java/co/electriccoin/zcash/ui/screen/exchangerate/widget/',
)


def needs_live_tor_probe(source, root=ROOT, *, baseline=None):
    """Recheck live Tor when tracked runtime inputs may have changed its behavior."""
    if baseline is None:
        fixture = json.loads((root / '.private/hosted-fixture.json').read_bytes())
        baseline = fixture['source_sha']
    if not re.fullmatch('[a-f0-9]{40}', baseline):
        raise ValueError('Expected an exact hosted transport baseline')
    previous = input_manifest(baseline, root=root, profile='core-runtime')
    current = input_manifest(source, root=root, profile='core-runtime')
    for path in previous.keys() | current.keys():
        if (path.startswith(('.private/', '.github/')) or path in DIRECT_PRODUCT_PATHS
                or path.startswith(DIRECT_PRESENTATION_PREFIXES)):
            continue
        if previous.get(path) != current.get(path):
            return True
    return False


def needs_tor_mode_transition(source, root=ROOT, *, baseline):
    """Require installed-app mode transitions when the restart-based contract changes."""
    previous = input_manifest(baseline, root=root, profile='core-runtime')
    current = input_manifest(source, root=root, profile='core-runtime')
    if TOR_MODE_GATE not in current and TOR_MODE_GATE not in previous:
        return False
    return any(previous.get(path) != current.get(path) for path in previous.keys() | current.keys()
               if path in TOR_MODE_INPUTS or path.startswith(TOR_MODE_SETTINGS_PATH))


def validate_tor_mode_transition(probe, candidate, original_apk, preparations):
    if not isinstance(probe, dict):
        raise ValueError('Missing exact installed wallet Tor transition')
    installed = probe.get('installed_apk_sha256')
    steps = probe.get('steps')
    if (not isinstance(installed, str) or not re.fullmatch('[0-9a-f]{64}', installed) or
            sum(entry.get('originalSha256') == original_apk and entry.get('testedSha256') == installed
                and entry.get('executionEntriesUnchanged') is True for entry in preparations.values()) != 1 or
            not isinstance(steps, list) or len(steps) != len(TOR_MODE_STAGES)):
        raise ValueError('Missing exact installed wallet Tor transition')
    for step, (stage, tor) in zip(steps, TOR_MODE_STAGES, strict=True):
        saving = stage == 'torModeSave'
        if (not isinstance(step, dict) or step.get('stage') != stage or step.get('tor_enabled') is not tor or
                step.get('network') != 'zcash-testnet' or step.get('passed') is not True or
                step.get('wallet_preserved') is not True or
                step.get('admission_blocked_until_restart') is not saving or
                step.get('saved_mode') is not (not tor if saving else tor) or
                type(step.get('process_id')) is not int or step['process_id'] < 1 or
                step.get('role') != 'candidate' or step.get('installed_hash_verified') is not True or
                any(step.get(key) != value for key, value in candidate.items())):
            raise ValueError('Wrong stage or candidate in installed wallet Tor transition')
        if not saving:
            network = step.get('network_probe')
            if (not isinstance(network, dict) or network.get('sdk_request_entered') is not True or
                    network.get('direct_tls') is not True or
                    network.get('sdk_endpoint_ready_during_interruption') is not (not tor) or
                    network.get('sdk_endpoint_recovered') is not True or
                    type(network.get('blocked_tcp_packets')) is not int or
                    network['blocked_tcp_packets'] < int(tor)):
                raise ValueError('Installed SDK route did not pass the scoped interruption check')
    if len({step['process_id'] for step in steps}) != len(TOR_MODE_STAGES):
        raise ValueError('Installed wallet Tor transition did not restart the Android process')


def validate_instrumentation_pairing(receipt, baseline, *, use_tor=True, prepared=None):
    expected_baseline = (baseline['instrumentation_apk_sha256'] if 'reference' in baseline
                         else baseline['instrumentation']['apk_sha256'])
    if prepared is not None:
        expected_baseline = prepared['baseline_instrumentation_sha256']
    if receipt.get('baseline_instrumentation_apk_sha256') != expected_baseline:
        raise ValueError('Instrumentation differs from selected upgrade baseline')
    pairing = receipt.get('instrumentation_pairing', {})
    for role, original, source, version in (
            ('baseline', expected_baseline, baseline['source_sha'], baseline['version_code']),
            ('candidate', receipt['instrumentation_apk_sha256'], receipt['build_source_sha'],
             receipt['candidate_version_code'])):
        value = pairing.get(role, {})
        if (value.get('original_sha256') != original or value.get('source_sha') != source or
                value.get('app_version_code') != version or
                not re.fullmatch('[0-9a-f]{64}', str(value.get('executed_sha256', '')))):
            raise ValueError('Missing exact original/executed instrumentation identity: ' + role)
    stages = pairing.get('stages', {})
    expected_stages = BASELINE_INSTRUMENTATION_STAGES | CANDIDATE_INSTRUMENTATION_STAGES
    if not use_tor:
        expected_stages -= {'networkTargets', 'transport'}
        expected_stages.add('restoreProbe')
    if set(stages) != expected_stages:
        raise ValueError('Missing version-paired instrumentation stages')
    for stage, value in stages.items():
        role = 'baseline' if stage in BASELINE_INSTRUMENTATION_STAGES or stage == 'restoreProbe' else 'candidate'
        if (value.get('role') != role or value.get('installed_hash_verified') is not True or
                any(value.get(key) != expected for key, expected in pairing[role].items())):
            raise ValueError('Wrong app/instrumentation pair for stage: ' + stage)


def git(*args, root=ROOT):
    return subprocess.check_output(['git', *args], cwd=root)


def relevant(path):
    # Docs/receipts cannot change app behavior. Build, source, native and test
    # inputs remain included; unknown retained paths fail conservatively.
    if path.startswith(('.private/', '.github/')):
        return path.startswith(('.private/core-wallet/',)) or path in {
            '.private/acceptance_policy.py', '.private/core_testnet_driver.py',
            '.private/run_tor_emulator.py', '.private/admit_core_emulator.py', '.private/core-network-policy.json',
            '.private/emulator_session.py', '.private/emulator_batch.py', '.private/admit_emulator_batch.py',
            '.private/tor_differential_driver.py', '.private/strip_emulator_apk.py',
            '.private/core_faucet.py', '.private/faucet_pow.cjs', '.private/upgrade-baseline.json',
            '.private/tor-ui-abi.gradle', '.github/workflows/core-validation.yml',
            '.private/prepared_apks.py', '.private/ui_capture.py', '.private/ui_step.py'}
    if path.startswith(('.idea/','docs/')) or any(part in path for part in DETERMINISTIC_TEST_SOURCE_SETS):
        return False
    if any(part in path for part in ('/screen/theme/','/design/theme/','/screen/about/','/screen/whatsnew/',
                                     '/res/ui/about/','/res/ui/whatsnew/','/res/ui/theme/')):
        return False
    return not (path in {'README.md', 'LICENSE', '.gitignore', '.gitattributes'} or
                path.endswith(('.md', '.png', '.jpg', '.webp', '.svg')))


def input_manifest(revision='HEAD', root=ROOT, profile='core-testnet'):
    # One bounded Git inventory. Blob IDs refer to canonical committed bytes,
    # independent of Windows checkout line endings; no subprocess per file.
    if profile not in PROFILES:
        raise ValueError('Unknown acceptance profile: '+profile)
    revision = source_revision(revision, root)
    rows = git('ls-tree', '-r', '-z', revision, root=root).decode().split('\0')
    entries = {}
    test_source_metadata = None
    for row in rows:
        if not row:
            continue
        metadata, path = row.split('\t', 1)
        if path == CORE_TEST_SOURCE:
            test_source_metadata = metadata
        selected = profile_input(path, profile)
        if selected:
            entries[path] = metadata
    if profile=='core-runtime' and not (test_source_metadata or '').startswith('100644 blob '):
        raise ValueError('Dedicated instrumentation must remain a normal tracked source file')
    # Version increments select an update target, not a different wallet engine.
    # All other Gradle properties (identity, SDK and behavior switches) stay bound.
    if 'gradle.properties' in entries:
        properties=git('show',f'{revision}:gradle.properties',root=root).decode().replace('\r\n','\n')
        properties='\n'.join(line for line in properties.splitlines() if not line.startswith(('ZCASH_VERSION_CODE=','ZCASH_VERSION_NAME=')))
        entries['gradle.properties']=hashlib.sha256(properties.encode()).hexdigest()
    return entries


def input_fingerprint(revision='HEAD', root=ROOT, profile='core-testnet'):
    entries = input_manifest(revision, root=root, profile=profile)
    return hashlib.sha256(json.dumps(entries, sort_keys=True, separators=(',', ':')).encode()).hexdigest()


def direct_core_build_fingerprint(source, harness_controller, root=ROOT):
    entries = input_manifest(source, root=root, profile='core-build')
    harness = input_manifest(harness_controller, root=root, profile='core-build')
    entries[CORE_TEST_SOURCE] = harness[CORE_TEST_SOURCE]
    return hashlib.sha256(json.dumps(entries, sort_keys=True, separators=(',', ':')).encode()).hexdigest()


def profile_input(path, profile='core-testnet'):
    """Share the v1 receipt boundary between hashing and selection.

    Swap composition reaches wallet funding/navigation; both profiles remain
    required until a narrower product boundary can be established.
    """
    if profile not in PROFILES:
        raise ValueError('Unknown acceptance profile: '+profile)
    if path in {'.private/hosted_core.py', '.private/hosted_claim.py', '.private/hosted_release.py',
                '.private/pull_hosted_fixture.sh', '.private/run_tor_ci.sh', '.private/hosted-fixture.json',
                '.github/workflows/hosted-core.yml'}:
        return profile == 'core-testnet'
    selected = relevant(path)
    if profile == 'core-runtime' and path == CORE_TEST_SOURCE:
        return False
    if profile == 'production-quotes' and path.startswith(('.private/', '.github/')):
        return False
    if profile == 'core-build' and path.startswith(('.private/', '.github/')):
        return path.startswith('.private/core-wallet/') or path in {
            '.private/tor-ui-abi.gradle', '.github/workflows/core-validation.yml'}
    return selected


def changed_inputs(previous, revision='HEAD', root=ROOT, profile='core-testnet'):
    before = input_manifest(previous, root=root, profile=profile)
    after = input_manifest(revision, root=root, profile=profile)
    return sorted(path for path in before.keys() | after.keys()
                  if before.get(path) != after.get(path))


def requirements(paths):
    profiles = set()
    reasons = []
    profile_reasons = {}
    for path in paths:
        selected = [profile for profile in ('core-testnet', 'production-quotes')
                    if profile_input(path, profile)]
        if any(part in path for part in DETERMINISTIC_TEST_SOURCE_SETS):
            selected.append('deterministic-regressions')
        # Preserve the explicit signing-controller review gate.
        if path in {'.private/proof.py', '.private/publish.py', '.private/promotion.py'}:
            selected.append('core-testnet')
        if selected:
            reasons.append(path)
        for profile in selected:
            profiles.add(profile)
            profile_reasons.setdefault(profile, []).append(path)
    return {'policy_version': POLICY_VERSION, 'profiles': sorted(profiles), 'reasons': reasons,
            'profile_reasons': profile_reasons}


def validate_core(receipt, expected_inputs, root=ROOT, *, baseline=None, use_tor=True, prepared=None):
    if receipt.get('schema') != POLICY_VERSION or receipt.get('input_fingerprint') != expected_inputs:
        raise ValueError('Core acceptance inputs/policy mismatch')
    if receipt.get('evidence_class') != 'real-app-testnet' or receipt.get('network') != 'zcash-testnet':
        raise ValueError('Real testnet app evidence required')
    if receipt.get('passed') is not True or receipt.get('clearnet_fallback') is not False:
        raise ValueError('Core acceptance failed or transport not established')
    if receipt.get('tor_enabled', True) is not use_tor:
        raise ValueError('Wallet receipt used the wrong app transport')
    if receipt.get('personal_wallet_access') is not False or receipt.get('real_funds_used') is not False:
        raise ValueError('Unsafe wallet evidence')
    stages = receipt.get('stages', {})
    if set(stages) != (CORE_STAGES if use_tor else CORE_STAGES - {'interruption'}) or any(
            v.get('passed') is not True for v in stages.values()):
        raise ValueError('Missing required core acceptance stage')
    if use_tor:
        enforcement = receipt.get('network_enforcement', {})
        if (enforcement.get('passed') is not True or enforcement.get('metadata_no_direct_fallback_observed') is not True
                or not enforcement.get('direct_bulk_targets')):
            raise ValueError('Missing scoped Tor policy and authorized bulk transport evidence')
    elif (any(v.get('tor_enabled') is not False for v in stages.values())
          or receipt.get('preclaim_readiness') != dict(passed=True, route='direct', role='baseline',
                                                      restore_verified=True)):
        raise ValueError('Direct execution and pre-claim readiness evidence required')
    preflight=receipt.get('sync_preflight',{})
    if (preflight.get('passed') is not True or preflight.get('mode') not in ('caught-up','advancing-scan') or
            not 0<preflight.get('scanned_height',0)<=preflight.get('network_height',0)):
        raise ValueError('Missing real pre-funding synchronization readiness')
    recovery=stages.get('interruption', {})
    if use_tor and (not all(recovery.get(key) is True for key in ('sync_restarted','synced','balance_preserved','history_preserved',
                                                    'metadata_blocked','direct_bulk_reachable','metadata_recovered')) or
            recovery.get('blocked_packets',0)<=0 or recovery.get('scanned_height',0)<=0):
        raise ValueError('Actual wallet synchronization interruption/recovery required')
    if 'update_http_status_after' in recovery:
        status = recovery['update_http_status_after']
        after = ((status == 200 and recovery.get('update_metadata_valid_after') is True) or
                 (status in (403, 429) and recovery.get('update_rate_limited_after') is True
                  and recovery.get('update_metadata_valid_after') is False))
        if not after or recovery.get('update_metadata_valid_before') is not True:
            raise ValueError('Updater recovery requires parsed metadata and a verified post-outage response')
    if (not re.fullmatch('[0-9a-f]{64}',str(stages['fund'].get('funding_txid',''))) or
            stages['fund'].get('balance_zatoshi',0)<=0 or stages['send'].get('fee_zatoshi',0)<=0 or
            stages['restore'].get('mined_height',0)<=0 or stages['restore'].get('amount_zatoshi')!=1000000):
        raise ValueError('Missing real transaction accounting/confirmation evidence')
    send=stages['send']
    if not all(send.get(key) is True for key in ('ui_review','ui_cancel_no_submission','ui_approval')):
        raise ValueError('Actual review/cancellation/approval UI evidence required')
    if (not all(send.get(key) is True for key in ('shielded_donation', 'multi_recipient_sdk_accepted',
                                                 'multi_recipient_wallet_rejected')) or
            send.get('automatic_identifying_memo') is not False or send.get('reviewed_memo_verified') is not True or send.get('multi_recipient_submitted') is not False):
        raise ValueError('Real shielded donation and fail-closed multi-recipient review evidence required')
    if not all(send.get(key) is True for key in ('clipboard_metadata_verified','newer_clipboard_preserved')):
        raise ValueError('Real isolated clipboard ownership/metadata evidence required')
    if stages['restore'].get('reviewed_memo_verified') is not True:
        raise ValueError('Restored recipient memo must match explicit review')
    if send.get('ui_approval_actions') != 1:
        raise ValueError('Exactly one real UI approval action required')
    if stages['fund'].get('app_transaction_state') != 'Confirmed':
        raise ValueError('The reused incoming funding transaction must reach the app confirmed state')
    funding=receipt.get('funding_setup',{})
    if (funding.get('tor_transport_verified') is not True or
            funding.get('proxy_unavailable_failed_closed') is not True or
            funding.get('persistent_tor_connection') is not True or
            funding.get('txid')!=stages['fund']['funding_txid']):
        raise ValueError('Missing Tor-only setup payment provenance')
    for key in ('candidate_apk_sha256', 'baseline_apk_sha256', 'instrumentation_apk_sha256', 'harness_sha256'):
        if not re.fullmatch('[0-9a-f]{64}', str(receipt.get(key, ''))):
            raise ValueError('Missing executed artifact/harness digest: ' + key)
    if not re.fullmatch('[0-9a-f]{64}',str(receipt.get('runtime_input_fingerprint',''))):
        raise ValueError('Missing product-runtime input fingerprint')
    if not re.fullmatch('[0-9a-f]{64}',str(receipt.get('build_input_fingerprint',''))):
        raise ValueError('Missing relevant executed-build input fingerprint')
    if not re.fullmatch('[0-9a-f]{40}', str(receipt.get('build_source_sha', ''))):
        raise ValueError('Missing build source identity')
    if baseline is None:
        baseline = json.loads((Path(root) / '.private/upgrade-baseline.json').read_text())
    elif receipt.get('hosted_fixture') != baseline or receipt['baseline_apk_sha256'] != baseline['candidate_apk_sha256']:
        raise ValueError('Hosted baseline differs from protected fixture')
    if (receipt.get('baseline_source_sha') != baseline['source_sha'] or
            receipt.get('baseline_version_code') != baseline['version_code']):
        raise ValueError('Unexpected migration baseline')
    validate_instrumentation_pairing(receipt, baseline, use_tor=use_tor, prepared=prepared)
    if receipt.get('candidate_version_code', 0) <= receipt.get('baseline_version_code', 0):
        raise ValueError('Update did not increase versionCode')
    txids = {stages[name].get('txId') for name in ('send', 'restart', 'restore')}
    if len(txids) != 1 or not re.fullmatch('[0-9a-f]{64}', str(next(iter(txids)))):
        raise ValueError('Transaction identity not preserved through restart/restore')
    return True


def validate_direct_core_candidate(receipt, source, version):
    if receipt.get('build_source_sha') != source or receipt.get('candidate_version_code') != version:
        raise ValueError('Direct release requires wallet acceptance for the exact candidate source and version')


def validate_core_sources(receipt, product_revision='HEAD', acceptance_revision=None, root=ROOT, *, baseline=None,
                          use_tor=True, prepared=None):
    # For late test-only attestations use the trusted current acceptance source.
    # A controller-prepared upstream child instead owns its candidate app inputs,
    # preserving the existing separately gated upstream integration path.
    acceptance_revision = acceptance_revision or product_revision
    validate_core(receipt, input_fingerprint(acceptance_revision, root=root), root=root, baseline=baseline,
                  use_tor=use_tor, prepared=prepared)
    runtime = input_fingerprint(product_revision, root=root, profile='core-runtime')
    # Host/controller inputs still bind current acceptance to the product candidate.
    # The APK producer is checked separately against compiled inputs below: host
    # Python corrections require fresh acceptance, but are not compiled into APKs.
    if input_fingerprint(acceptance_revision, root=root, profile='core-runtime') != runtime:
        raise ValueError('Executed wallet runtime differs from the production candidate')
    if receipt.get('runtime_input_fingerprint') != runtime:
        raise ValueError('Receipt wallet runtime binding mismatch')
    if needs_tor_mode_transition(product_revision, root, baseline=receipt['baseline_source_sha']):
        validate_tor_mode_transition(receipt.get('tor_mode_transition'),
                                     receipt['instrumentation_pairing']['candidate'],
                                     receipt['candidate_apk_sha256'], receipt.get('apk_preparation', {}))
    compiled = receipt['build_input_fingerprint']
    if prepared is not None:
        if use_tor or direct_core_build_fingerprint(product_revision, prepared['harness_controller'], root) != compiled:
            raise ValueError('Direct instrumentation differs from the trusted build inputs')
        if needs_live_tor_probe(product_revision, root, baseline=receipt['baseline_source_sha']):
            probe = receipt.get('live_tor_probe', {})
            candidate = receipt['instrumentation_pairing']['candidate']
            if (probe.get('passed') is not True or probe.get('tor_enabled') is not True
                    or probe.get('installed_hash_verified') is not True
                    or any(probe.get(key) != value for key, value in candidate.items())):
                raise ValueError('Changed transport inputs require a passing native Tor probe on the exact candidate')
        return runtime
    for revision in (acceptance_revision, receipt['build_source_sha']):
        if input_fingerprint(revision, root=root, profile='core-build') != compiled:
            raise ValueError('Executed instrumentation differs from current compiled test inputs')
    return runtime


def validate_quotes(receipt, expected_inputs, *, use_tor=True):
    if (receipt.get('schema')!=POLICY_VERSION or receipt.get('input_fingerprint')!=expected_inputs or
            receipt.get('evidence_class')!='real-app-production-quotes' or receipt.get('passed') is not True or
            receipt.get('tor_enabled') is not use_tor or receipt.get('funds_transferred') is not False or
            receipt.get('personal_wallet_access') is not False):
        raise ValueError('Missing real unfunded production quote acceptance')
    if min(receipt.get(key,0) for key in ('quote_requests','quote_reviews','dismissals'))<3:
        raise ValueError('Repeated quote/dismiss path not established')
    if not all(receipt.get(key) is True for key in (
            'recipient_network_mismatch_blocked', 'corrected_without_leaving_form')):
        raise ValueError('Recipient mismatch and same-form correction not established')
    if receipt.get('independent_comparisons', 0) < 1:
        raise ValueError('No completed independent market comparison executed')
    if not re.fullmatch('[0-9a-f]{64}',str(receipt.get('executed_apk_sha256',''))):
        raise ValueError('Missing executed quote artifact digest')
    if not re.fullmatch('[0-9a-f]{40}',str(receipt.get('build_source_sha',''))):
        raise ValueError('Missing executed quote source')
    return True


BRIDGE_RECIPE_PATHS = (
    '.github/workflows/ui-bridge.yml', '.private/build_ui_bridge.py', '.private/gradle_resolution.py',
    '.private/ui-bridge', 'gradle.properties', 'gradle/verification-metadata.xml',
    'gradle/wrapper', 'gradlew',
)


def direct_bridge_inputs(revision, root=ROOT):
    if revision != 'HEAD' and not re.fullmatch('[0-9a-f]{40}', revision):
        raise ValueError('Exact local quote bridge source required')
    objects = subprocess.check_output(
        ['git', 'rev-parse', *(revision + ':' + path for path in BRIDGE_RECIPE_PATHS)], cwd=root, timeout=30,
    )
    return hashlib.sha256(objects).hexdigest()


def validate_direct_quotes(receipt, expected_inputs, revision, root=ROOT):
    validate_quotes(receipt, expected_inputs)
    binding = receipt.get('ui_bridge') or {}
    artifact = binding.get('artifact') or {}
    producer = binding.get('producer') or {}
    apk = binding.get('apk_preparation') or {}
    source = receipt['build_source_sha']
    if (binding.get('archive_verified') is not True or
            producer.get('workflow') != 'ui-bridge.yml' or producer.get('head_branch') != 'main' or
            producer.get('event') != 'workflow_dispatch' or producer.get('head_sha') != source or
            producer.get('producer_job_name') != 'probe' or producer.get('producer_job_conclusion') != 'success' or
            producer.get('artifact_name') != 'android-ui-bridge' or
            any(type(producer.get(field)) is not int or producer[field] < 1
                for field in ('run_id', 'run_attempt', 'producer_job_id')) or
            type(artifact.get('id')) is not int or artifact['id'] < 1 or
            type(artifact.get('size_in_bytes')) is not int or not 0 < artifact['size_in_bytes'] <= 1024**2 or
            not re.fullmatch(r'sha256:[0-9a-f]{64}', artifact.get('digest') or '') or
            artifact.get('source_sha') != source or apk.get('executionEntriesUnchanged') is not True or
            any(not re.fullmatch('[0-9a-f]{64}', apk.get(field) or '')
                for field in ('originalSha256', 'testedSha256'))):
        raise ValueError('Fresh local quote acceptance requires the exact verified bridge producer and execution')
    expected = direct_bridge_inputs(revision, root)
    if binding.get('input_fingerprint') != expected or direct_bridge_inputs(source, root) != expected:
        raise ValueError('Verified quote bridge inputs differ from the original execution')
    return True


def validate_binding(proof, profile, expected_inputs, trusted_bytes, artifact_bytes, allow_late=False):
    bound=proof.get(profile,{})
    if profile=='core_acceptance' and bound.get('binding')!=CORE_BINDING:
        raise ValueError('Missing versioned core product-runtime binding')
    if (allow_late and bound.get('status')=='pending' and bound.get('input_fingerprint')==expected_inputs
            and artifact_bytes is None):
        # The trusted controller has independently validated the real receipt.
        # Its addition after a candidate build must not force another APK build.
        return
    if (bound.get('status')!='passed' or bound.get('input_fingerprint')!=expected_inputs or
            bound.get('receipt_sha256')!=hashlib.sha256(trusted_bytes).hexdigest() or
            artifact_bytes!=trusted_bytes):
        raise ValueError('Missing or mismatched trusted acceptance: '+profile)


ATTESTATION_PATHS={'.private/core-acceptance.json','.private/quote-acceptance.json',
                   '.private/core-validation-summary.json','.private/core-coverage.md','.private/STATUS.md'}
UPSTREAM_CANDIDATE_RECORDS = {'.private/candidate.json', '.private/source-state.json'}
DERIVED_UPSTREAM_RECORDS = {'.private/fork.patch', '.private/release-revision.json'}
MAINTENANCE_CANDIDATE = '.private/maintenance-candidate.json'


def validate_attestation_changes(paths):
    if set(paths)-(ATTESTATION_PATHS | {CORE_TEST_SOURCE}):
        raise ValueError('Candidate or controller changed after validation; rebuild required')


def verify_canonical_patch(candidate, controller, upstream, root):
    from refresh_source import patch_paths

    exclusions = json.loads(git('show', f'{controller}:.private/excluded-features.json', root=root))['forbidden_projects']
    patch = git('diff', '--no-ext-diff', '--no-textconv', '--binary', '--unified=0',
                '-I', '^ZCASH_VERSION_(CODE|NAME)=', upstream, candidate, '--',
                *patch_paths(exclusions), root=root)
    if patch != git('show', f'{candidate}:.private/fork.patch', root=root):
        raise ValueError('Fork patch differs from the canonical candidate delta')


def verify_derived_upstream_records(candidate, controller, root):
    def read(path):
        return git('show', f'{candidate}:{path}', root=root)

    record = json.loads(read('.private/candidate.json'))
    upstream = record['sha']
    parents = git('rev-list', '--parents', '-n', '1', candidate, root=root).decode().split()
    if (not re.fullmatch(r'[0-9a-f]{40}', upstream) or parents != [candidate, controller, upstream]
            or not re.fullmatch(r'\d+\.\d+\.\d+-\d+', record['tag'])):
        raise ValueError('Upstream records require an exact controller and upstream parent')
    recorded_revision = json.loads(read('.private/release-revision.json'))
    revision = recorded_revision.get('private_revision')
    old = json.loads(git('show', f'{controller}:.private/release-revision.json', root=root))['private_revision']
    if set(recorded_revision) != {'private_revision'} or type(revision) is not int or not old < revision <= 999:
        raise ValueError('Upstream release revision must advance')
    verify_canonical_patch(candidate, controller, upstream, root)
    if 'wrapper' in record:
        from maintenance_watch import WRAPPER_PROPERTIES, official_checksum, wrapper_patch

        before = git('show', f'{controller}:{WRAPPER_PROPERTIES}', root=root).decode('ascii')
        after = read(WRAPPER_PROPERTIES).decode('ascii')
        if (not re.fullmatch(r'[a-f0-9]{40}', record.get('wrapper_head', ''))
                or wrapper_patch(before, after, official_checksum) != record['wrapper']):
            raise ValueError('Upstream batch differs from the verified Gradle wrapper patch')


def verify_maintenance_child(candidate, controller, root):
    from maintenance_watch import WRAPPER_PROPERTIES, official_checksum, wrapper_patch

    def read(revision, path):
        return git('show', f'{revision}:{path}', root=root)

    allowed = DERIVED_UPSTREAM_RECORDS | UPSTREAM_CANDIDATE_RECORDS | {
        MAINTENANCE_CANDIDATE, WRAPPER_PROPERTIES, 'gradle.properties'}
    paths = set(filter(None, git('diff', '--no-renames', '--name-only', '-z',
                                controller, candidate, root=root).decode().split('\0')))
    parents = git('rev-list', '--parents', '-n', '1', candidate, root=root).decode().split()
    if paths - allowed or parents != [candidate, controller]:
        raise ValueError('Maintenance proposal changed files outside the exact wrapper update')
    if git('ls-tree', '--name-only', candidate, '--', '.private/candidate.json', root=root):
        raise ValueError('Maintenance proposal contains an upstream candidate marker')
    identity = json.loads(read(candidate, MAINTENANCE_CANDIDATE))
    state = json.loads(read(controller, '.private/upstream.json'))
    revised = json.loads(read(candidate, '.private/release-revision.json'))
    previous = json.loads(read(controller, '.private/release-revision.json'))
    if (identity['kind'] != 'gradle-wrapper-patch' or identity['controller_sha'] != controller
            or not re.fullmatch(r'[0-9a-f]{40}', identity['proposal_head'])
            or type(identity['proposal']) is not int or identity['proposal'] < 1
            or set(revised) != {'private_revision'}
            or type(revised['private_revision']) is not int
            or not previous['private_revision'] < revised['private_revision'] <= 999
            or identity['private_revision'] != revised['private_revision']
            or type(identity['version_code']) is not int or not state['versionCode'] < identity['version_code'] <= 2_100_000_000):
        raise ValueError('Invalid maintenance proposal release identity')
    expected, replacements = re.subn(rb'^ZCASH_VERSION_CODE=[0-9]+$',
                                     f'ZCASH_VERSION_CODE={identity["version_code"]}'.encode(),
                                     read(controller, 'gradle.properties'), flags=re.M)
    if replacements != 1 or expected != read(candidate, 'gradle.properties'):
        raise ValueError('Maintenance proposal changed Gradle settings other than versionCode')
    version = wrapper_patch(read(controller, WRAPPER_PROPERTIES).decode('ascii'),
                            read(candidate, WRAPPER_PROPERTIES).decode('ascii'), official_checksum)
    if identity['gradle'] != version:
        raise ValueError('Maintenance proposal Gradle version differs from verified distribution')
    verify_canonical_patch(candidate, controller, state['sha'], root)


def verify_promotion_revision(candidate, controller, root=ROOT):
    if not all(re.fullmatch('[0-9a-f]{40}',value) for value in (candidate,controller)):
        raise ValueError('Invalid promotion revision')
    if candidate==controller:return False
    # The upstream controller can prepare a reviewed child candidate. This is
    # the existing update path, independently gated by current real receipts.
    child=subprocess.run(['git','merge-base','--is-ancestor',controller,candidate],cwd=root,
                         stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
    if child.returncode == 0:
        protected_changes = git('diff', '--no-renames', '--name-only', '-z', controller, candidate,
                                '--', '.github', '.private', 'LICENSE', root=root).decode().split('\0')
        protected = set(filter(None, protected_changes))
        from custom_release import MARKER as CUSTOM_MARKER, verify_custom_child

        if CUSTOM_MARKER in protected:
            verify_custom_child(candidate, controller, root)
            return False
        if MAINTENANCE_CANDIDATE in protected:
            from maintenance_cadence import changed_marker, verify_security_child

            marker = changed_marker(root, candidate, controller, MAINTENANCE_CANDIDATE)
            if marker.get('kind') == 'security':
                verify_security_child(candidate, controller, root)
            else:
                verify_maintenance_child(candidate, controller, root)
            return False
        if protected - UPSTREAM_CANDIDATE_RECORDS - DERIVED_UPSTREAM_RECORDS:
            raise ValueError('Upstream candidate changed controller-owned files')
        if protected & DERIVED_UPSTREAM_RECORDS:
            verify_derived_upstream_records(candidate, controller, root)
        return False
    subprocess.run(['git','merge-base','--is-ancestor',candidate,controller],cwd=root,check=True,
                   stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
    paths=git('diff','--no-renames','--name-only',candidate,controller,root=root).decode().splitlines()
    validate_attestation_changes(paths)
    if input_fingerprint(candidate,root=root,profile='core-runtime') != input_fingerprint(controller,root=root,profile='core-runtime'):
        raise ValueError('Product runtime changed after the validated candidate')
    return True


if __name__ == '__main__':
    print(json.dumps({'input_fingerprint': input_fingerprint()}, sort_keys=True))
