"""Reuse the accepted quote APK for a hosted-only unfunded transport probe."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import zipfile

from hosted_fixture import recorded_pair
from release_metadata import Metadata, require


BRIDGE_ARTIFACT = 'isolated-quote-bridge'


def retained_bridge(run, controller, metadata):
    from hosted_release import artifact

    require(re.fullmatch(r'[1-9][0-9]*', run), 'Exact prior bridge run required')
    matches = [row for row in metadata.pages(f'/actions/runs/{run}/artifacts', 'artifacts')
               if row['name'] == BRIDGE_ARTIFACT and row['expired'] is False]
    require(len(matches) <= 1, 'Ambiguous retained bridge')
    if matches:
        return artifact(metadata, matches[0]['id'], BRIDGE_ARTIFACT, run, controller)['id']
    return None


def stage_bridge(root, artifact_id, run):
    from hosted_release import stage

    require(re.fullmatch(r'[1-9][0-9]*', run), 'Exact bridge producer run required')
    controller = os.environ['GITHUB_SHA']
    producer = stage(root, artifact_id, BRIDGE_ARTIFACT, run=run, controller=controller)
    apk = root/'ui-bridge.apk'
    require({item.name for item in root.iterdir()} == {'ui-bridge.apk', 'source-sha.txt', 'producer.json'}
            and (root/'source-sha.txt').read_text().strip() == controller,
            'Bridge archive differs from the exact controller output')
    binding = dict(producer=producer, run_id=int(run), controller=controller,
                   apk_sha256=hashlib.sha256(apk.read_bytes()).hexdigest())
    (root/'bridge-receipt.json').write_text(json.dumps(binding, indent=2) + '\n')
    print('Verified quote bridge: ' + json.dumps(binding), flush=True)


def stage_candidate(root, source, quote_id, production_id, original_run='', original_controller='', *, use_tor=True):
    from hosted_release import artifact, stage
    from release_inputs import version_code

    metadata = Metadata()
    run = original_run or os.environ['GITHUB_RUN_ID']
    controller = original_controller or os.environ['GITHUB_SHA']
    producer = stage(root, quote_id, 'isolated-ui-repro-apk', metadata=metadata, run=run, controller=controller)
    production = artifact(metadata, production_id, 'validated-unsigned-apk',
                          run, controller)
    paths = list(root.glob('*.apk'))
    require(len(paths) == 1 and (root/'source-sha.txt').read_text().strip() == source,
            'Quote APK belongs to a different candidate')
    paths[0].rename(root/'quotes.apk')
    (root/'quote-manifest.json').write_text(json.dumps(dict(
        package='com.personal.zecprivate.foss.debug', expectedVersionCode=version_code(Path.cwd(), source),
        phase1Scenario=True, sizeWorkflowScenario=True, source=source, producer=producer,
        production_artifact=production, artifact_run_id=int(run), tor_enabled=use_tor)))


def stage_quote_apk(root, tag):
    evidence, core = recorded_pair(tag)
    source = evidence['source_sha']
    quote = evidence['production_quotes']
    require(quote['passed'] is True and quote['funds_transferred'] is False
            and quote['personal_wallet_access'] is False and quote['build_source_sha'] == source,
            'Exact release with unfunded quote evidence required')
    metadata = Metadata()
    if 'producer' in quote:
        # Hosted quote execution may occur in a recovery run, separate from the
        # original release build that emitted the installed APK.
        from hosted_release import artifact as hosted_artifact

        original_run = int(evidence['artifact_run_id'])
        require(quote['artifact_run_id'] == original_run, 'Quote receipt belongs to a different build')
        artifact = hosted_artifact(metadata, quote['producer']['id'], 'isolated-ui-repro-apk',
                                   original_run, quote.get('producer_controller_sha', core['producer_controller_sha']))
        require(artifact == quote['producer'], 'Hosted quote producer differs from release evidence')
    else:
        _, artifact, _ = metadata.producer(quote['workflow_run_id'], source, 'build-release.yml', 'emulator',
                                          'isolated-ui-repro-apk')
        require(artifact['id'] == quote['artifact_id'] and artifact['digest'] == 'sha256:' + quote['archive_sha256']
                and 0 < artifact['size_in_bytes'] <= 160 * 1024**2,
                'Quote producer differs from release evidence')
    with (root/'quote.zip').open('xb') as output:
        subprocess.run(['gh', 'api', metadata.repo + '/actions/artifacts/' + str(artifact['id']) + '/zip'],
                       stdout=output, timeout=120, check=True)
    path = root/'quote.zip'
    raw = path.read_bytes()
    require(len(raw) == artifact['size_in_bytes'] and 'sha256:' + hashlib.sha256(raw).hexdigest() == artifact['digest'],
            'Quote archive bytes differ from the executed producer')
    with zipfile.ZipFile(path) as archive:
        members = archive.infolist()
        apk = [member.filename for member in members if member.filename.endswith('.apk')]
        require(len(apk) == 1 and sum(member.file_size for member in members) <= 192 * 1024**2
                and archive.namelist().count('source-sha.txt') == 1
                and archive.read('source-sha.txt').decode().strip() == source,
                'Exact quote archive contents required')
        binary = archive.read(apk[0])
    require(hashlib.sha256(binary).hexdigest() == quote['original_apk_sha256'],
            'Quote APK differs from the original accepted executable')
    (root/'quotes.apk').write_bytes(binary)
    (root/'quote-manifest.json').write_text(json.dumps(dict(package='com.personal.zecprivate.foss.debug',
        expectedVersionCode=evidence['versionCode'], phase1Scenario=True, sizeWorkflowScenario=True)))
    path.unlink()


def report_market_failures(session):
    logs = session.adb('logcat', '-d', '-v', 'raw', '-t', '3000', timeout=15, check=False)
    categories = re.findall(r'Independent market check: (timeout|rate limited|HTTP \d{3}|rejected response|'
                            r'request failed \([A-Za-z0-9_$]+\)|market data failed comparison checks)',
                            logs.stdout.decode(errors='replace'))
    print('Market failure categories: ' + json.dumps(categories[-8:]), flush=True)
    return categories


def run(session, root, fixture):
    from emulator_session import SDK
    from quote_recovery import TRANSIENT_FAILURE
    from strip_emulator_apk import prepare
    from tor_resident_ui_driver import run as quote_scenario

    manifest = json.loads((fixture/'quote-manifest.json').read_text())
    bridge = fixture.with_name('zec-quote-bridge')
    bridge_binding = json.loads((bridge/'bridge-receipt.json').read_text())
    apks = [fixture/'quotes.apk', bridge/'ui-bridge.apk']
    prepared = prepare(apks, root, SDK)
    require(prepared['ui-bridge.apk']['originalSha256'] == bridge_binding['apk_sha256'],
            'Prepared quote bridge came from different bytes')
    try:
        quote_scenario(session.adb, root, apks, manifest)
    except RuntimeError:
        # The driver retains only stage, elapsed time, exception class and HTTP status.
        # Surface that evidence before the hosted guest and its files are discarded.
        diagnostics = root/'quote-stages.json'
        if diagnostics.is_file():
            print('Quote request stages: ' + diagnostics.read_text().strip(), flush=True)
        try:
            report_market_failures(session)
        except (OSError, subprocess.SubprocessError) as error:
            print('Market diagnostics unavailable: ' + type(error).__name__, flush=True)
        raise
    receipt = json.loads((root/'tor-ui-result.json').read_text())
    scenario = receipt['phase1Scenario']
    use_tor = manifest.get('tor_enabled', True)
    require(receipt['torOptInVerified'] is use_tor and receipt['torOptOutVerified'] is (not use_tor),
            'Quoted wallet did not select the required transport')
    print(json.dumps(dict(quote_reviews=receipt['quoteReviewsVerified'], dismissals=receipt['dismissals'],
                          independent_comparisons=scenario['independentComparisons'],
                          reference_states=scenario['referenceStates'],
                          tor_http_retries=scenario['torHttpRetries'],
                          tor_enabled=use_tor, funded=False)), flush=True)
    if scenario['independentComparisons'] == 0:
        safe = report_market_failures(session)
    require(receipt['passed'] is True and min(receipt['quoteRequests'], receipt['quoteReviewsVerified'],
                                             receipt['dismissals']) >= 3
            and scenario['recipientNetworkMismatchBlocked'] is True and scenario['correctedWithoutLeavingForm'] is True,
            'Required hosted quote cycles and correction missing')
    if scenario['independentComparisons'] == 0 and safe and set(safe) == {'timeout'}:
        print(TRANSIENT_FAILURE + ' market_timeout', flush=True)
    require(scenario['independentComparisons'] > 0, 'No independent price comparison passed in the hosted quote cycles')
    if 'source' in manifest:
        from acceptance_policy import input_fingerprint, validate_quotes
        source = manifest['source']
        result = dict(schema=1, evidence_class='real-app-production-quotes', passed=True,
                      build_source_sha=source, candidate_version_code=manifest['expectedVersionCode'],
                      input_fingerprint=input_fingerprint(source, profile='production-quotes'),
                      executed_apk_sha256=prepared['quotes.apk']['testedSha256'],
                      original_apk_sha256=prepared['quotes.apk']['originalSha256'],
                      quote_requests=receipt['quoteRequests'], quote_reviews=receipt['quoteReviewsVerified'],
                      dismissals=receipt['dismissals'], tor_enabled=use_tor,
                      funds_transferred=receipt['fundsTransferred'], personal_wallet_access=receipt['personalWalletAccess'],
                      recipient_network_mismatch_blocked=scenario['recipientNetworkMismatchBlocked'],
                      corrected_without_leaving_form=scenario['correctedWithoutLeavingForm'],
                      independent_comparisons=scenario['independentComparisons'], reference_states=scenario['referenceStates'],
                      production_artifact=manifest['production_artifact'], producer=manifest['producer'],
                      workflow_run_id=int(os.environ['GITHUB_RUN_ID']), artifact_run_id=manifest['artifact_run_id'],
                      bridge=bridge_binding,
                      quote_controller_sha=os.environ['GITHUB_SHA'])
        validate_quotes(result, result['input_fingerprint'], use_tor=use_tor)
        (fixture/'hosted-quotes.json').write_text(json.dumps(result, indent=2) + '\n')
