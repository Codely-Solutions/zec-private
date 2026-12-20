"""Bind the exact shipping upgrade and the separate NU8-funded compatibility lifecycle."""
import json
import re
import os
import shutil
from pathlib import Path
from datetime import datetime, timedelta, timezone

from release_metadata import require

SHIPPING = '32345925edc1872ae6928c731d765443d6db5e89'
PIN = json.loads(Path(__file__).with_name('nu8-transition.json').read_bytes())
SOURCE = PIN['head_sha']
RUN = PIN['run_id']
ARTIFACT = PIN['artifact']
COMPATIBILITY = dict(
    source_sha=SOURCE, version_code=3234052, reference=f'actions:{RUN}/{ARTIFACT["id"]}',
    candidate_apk_sha256='1bb2da3e3330981363e50593acb68397b87fb792e19474b6664533d24d48384b',
    instrumentation_apk_sha256='51e781a412c531ccb81c690655a8966d154c06437871177e4c038739ae68904d',
    producer=ARTIFACT, evidence_class='nu8-testnet-compatibility', shipping_source=SHIPPING,
)


def required(fixture, version):
    if fixture['source_sha'] != SHIPPING or version <= 3234054:
        return False
    require(version == 3234056, 'Review the NU8 transition for this replacement version')
    require(fixture['version_code'] == COMPATIBILITY['version_code'] and
            fixture['release'] == 'v3.19.0-private.49', 'Unexpected shipping fixture for NU8')
    return True


def admit(fixture, released_core):
    from hosted_release import artifact
    from release_metadata import Metadata
    metadata = Metadata()
    value = metadata.api('/actions/artifacts/' + str(ARTIFACT['id']))
    require_lifetime(value, datetime.now(timezone.utc))
    require(artifact(metadata, ARTIFACT['id'], 'core-testnet-candidate', RUN, SOURCE) == ARTIFACT,
            'NU8 compatibility artifact unavailable before reservation')
    validate_history(fixture, released_core)


def require_lifetime(value, now):
    # Leave enough time for wallet, quotes and final signing verification.
    require(datetime.fromisoformat(value['expires_at'].replace('Z', '+00:00')) > now + timedelta(hours=3),
            'Refresh the compatibility pair before reservation')


def validate_history(fixture, core):
    restore = core['instrumentation_pairing']['stages']['restore']
    require(core['passed'] is True and core['network'] == 'zcash-testnet' and
            core['evidence_class'] == 'real-app-testnet' and core['rehearsal'] is False and
            core['build_source_sha'] == fixture['source_sha'] == SHIPPING and
            core['candidate_version_code'] == fixture['version_code'] and
            core['candidate_apk_sha256'] == fixture['candidate_apk_sha256'] and
            core['instrumentation_apk_sha256'] == fixture['instrumentation_apk_sha256'] and
            restore['source_sha'] == SHIPPING and restore['installed_hash_verified'] is True and
            restore['original_sha256'] == fixture['instrumentation_apk_sha256'] and restore['role'] == 'candidate' and
            all(core['stages'][stage]['passed'] is True for stage in ('fund', 'send', 'restart', 'restore')),
            'Missing historical funded Restore for the exact shipping pair')


def stage_compatibility(directory):
    from hosted_release import stage
    value = stage(directory, ARTIFACT['id'], 'core-testnet-candidate', run=RUN, controller=SOURCE)
    require(value == ARTIFACT, 'NU8 compatibility producer mismatch')
    compatibility_pair(directory)


def compatibility_pair(directory):
    from hosted_core import candidate_pair, sha
    require(json.loads((directory / 'producer.json').read_bytes()) == ARTIFACT,
            'NU8 compatibility archive provenance mismatch')
    app, test = sorted(candidate_pair(directory, SOURCE), key=lambda p: 'androidTest' in p.name)
    require(sha(app) == COMPATIBILITY['candidate_apk_sha256'] and
            sha(test) == COMPATIBILITY['instrumentation_apk_sha256'],
            'NU8 compatibility app or instrumentation mismatch')
    return app, test


def funded_binding(direct):
    return dict(direct, baseline_source=SOURCE,
                baseline_apk_sha256=COMPATIBILITY['candidate_apk_sha256'],
                baseline_instrumentation_sha256=COMPATIBILITY['instrumentation_apk_sha256'])


def verify_funded_provider(core, version):
    from core_faucet import FIRST_VALAR_VERSION
    if version < FIRST_VALAR_VERSION:
        return
    from core_faucet import PRIMARY_REJECTION_RUN, VALAR_PROVIDER, VALAR_SOURCE
    funding = core.get('funding_setup')
    require(isinstance(funding, dict) and funding.get('claim_poll_same_tls') is True and
            funding.get('primary_rejection_run') == PRIMARY_REJECTION_RUN and
            type(funding.get('claim_requests')) is int and funding['claim_requests'] == 1,
            'Expected one reviewed Valar or eligible Fauzec payment')
    from core_faucet import FAUZEC_PROVIDER, FAUZEC_API, FIRST_FAUZEC_VERSION, TESTNET_NU8, DRIP_ZAT
    if version >= FIRST_FAUZEC_VERSION and funding.get('provider') == FAUZEC_PROVIDER:
        require(funding.get('source_url') == FAUZEC_API and funding.get('valar_reason') == 'VALAR_GLOBAL_CAP'
                and type(funding.get('confirmed_height')) is int and funding['confirmed_height'] >= TESTNET_NU8
                and type(funding.get('amount_zat')) is int and funding['amount_zat'] == DRIP_ZAT
                and all(funding.get(key) is True for key in ('tor_transport_verified',
                        'proxy_unavailable_failed_closed', 'persistent_tor_connection'))
                and isinstance(funding.get('txid'), str) and re.fullmatch('[a-f0-9]{64}', funding['txid'])
                and not {'claim_id', 'request_id', 'address', 'memo'}.intersection(funding)
                and type(core['stages']['fund'].get('balance_zatoshi')) is int
                and core['stages']['fund']['balance_zatoshi'] == DRIP_ZAT
                and core['stages']['fund']['funding_txid'] == funding.get('txid')
                and core['stages']['fund']['app_transaction_state'] == 'Confirmed',
                'Expected confirmed NU8 payment from Fauzec')
    else:
        require(funding.get('provider') == VALAR_PROVIDER and funding.get('source_blob') == VALAR_SOURCE,
                'Expected one reviewed Valar payout for this hosted release')


def verify_transition(core, fixture, *, source, version, production, producer, original_core, run, controller):
    from hosted_core import validate_upgrade
    require(required(fixture, version), 'Unexpected NU8 transition')
    verify_funded_provider(core, version)
    proof = core['shipping_upgrade']
    validate_upgrade(proof, source=source, version=version, production=production, producer=producer,
                     original_core=original_core, fixture=fixture, run=run, controller=controller,
                     producer_run=run, producer_controller=controller)
    require(proof['baseline_instrumentation_apk_sha256'] == fixture['instrumentation_apk_sha256'],
            'Original Release 49 instrumentation required')
    require(all(core[key] == proof[key] for key in ('candidate_apk_sha256', 'instrumentation_apk_sha256')),
            'Both installed upgrades must execute the same candidate pair')
    require(core['hosted_fixture'] == COMPATIBILITY and
            core['direct_preparation'] == proof['direct_preparation'] and
            core['compatibility_preparation'] == funded_binding(core['direct_preparation']) and
            core['baseline_source_sha'] == SOURCE and
            core['baseline_apk_sha256'] == COMPATIBILITY['candidate_apk_sha256'] and
            core['baseline_instrumentation_apk_sha256'] == COMPATIBILITY['instrumentation_apk_sha256'],
            'Fresh lifecycle must use the reviewed NU8 compatibility pair')


def exercise_shipping_upgrade(session, root, apks, manifest, direct, fixture, candidate):
    """Run the real public-to-candidate transition before invoking any faucet helper."""
    from core_testnet_driver import PACKAGE, run
    from emulator_session import SDK
    from hosted_core import validate_upgrade
    from strip_emulator_apk import prepare

    work = root / 'shipping-upgrade'
    work.mkdir()
    original = [work / path.name for path in apks]
    for source, target in zip(apks, original, strict=True):
        shutil.copyfile(source, target)
    prepared = prepare(original, work, SDK)
    run(session.adb, work, original, manifest, installed_upgrade=True, use_tor=False, shipping_upgrade=True)
    result = json.loads((work / 'core-testnet-result.json').read_bytes())
    producer = json.loads((candidate / 'producer.json').read_bytes())
    production = json.loads((candidate / 'production.json').read_bytes())
    execution = int(os.environ['GITHUB_RUN_ID'])
    controller = os.environ['GITHUB_SHA']
    result.update(apk_preparation=prepared, hosted_fixture=fixture, direct_preparation=direct,
                  producer=producer, production_artifact=production, original_core=direct['original_core'],
                  artifact_id=producer['id'], artifact_run_id=execution, producer_controller_sha=controller,
                  workflow_run_id=execution, workflow_controller_sha=controller, rehearsal=False)
    validate_upgrade(result, source=manifest['build_source_sha'], version=manifest['candidate_version_code'],
                     production=production, producer=producer, original_core=direct['original_core'], fixture=fixture,
                     run=execution, controller=controller, producer_run=execution, producer_controller=controller)
    require(result['baseline_instrumentation_apk_sha256'] == fixture['instrumentation_apk_sha256'],
            'Public baseline must use its original instrumentation')
    for package in (PACKAGE + '.test', PACKAGE):
        response = session.adb('uninstall', package, timeout=30)
        require(response.stdout.strip() == b'Success', 'Could not remove empty upgrade wallet')
    return result
