"""Create an atomic, durable one-claim reservation for a hosted lifecycle."""
import json
import os
import re
import subprocess
from urllib.parse import quote

from release_metadata import Metadata, require
from published_history import claim_revision

PREFIX = 'refs/heads/testnet-claims/'


def binding(source, controller, version, run, rehearsal, previous=None):
    require(all(re.fullmatch(r'[a-f0-9]{40}', sha) for sha in (source, controller)),
            'Exact source and controller required')
    require(type(version) is int and 0 < version <= 2_100_000_000
            and type(run) is int and run > 0 and type(rehearsal) is bool,
            'Exact version, run and mode required')
    value = dict(source=source, controller=controller, version=version, run=run, rehearsal=rehearsal)
    if previous:
        require(not rehearsal and re.fullmatch(r'[a-f0-9]{40}', previous), 'Exact unused reservation required')
        value['previous'] = previous
    return value


def ref_for(value):
    mode = 'rehearsal' if value['rehearsal'] else 'release'
    suffix = '-preclaim-recovery' if value.get('previous') else ''
    return PREFIX + f'{mode}-{value["version"]}' + suffix


def reserve(value, metadata, post):
    return reserve_ref(ref_for(value), value, metadata, post)


def reserve_ref(ref, value, metadata, post):
    controller = value['controller']
    require(metadata.api('/git/ref/heads/main')['object']['sha'] == controller,
            'Main advanced before claim reservation')
    tree = metadata.api('/git/commits/' + controller)['tree']['sha']
    commit = post('/git/commits', dict(message=json.dumps(value, sort_keys=True),
                                       tree=tree, parents=[controller]))['sha']
    # POST creates the ref atomically. Existing refs and ambiguous responses
    # never grant permission, even if the existing binding names this run.
    created = post('/git/refs', dict(ref=ref, sha=commit))
    require(created['ref'] == ref and created['object']['sha'] == commit,
            'Claim reservation identity mismatch')
    return commit


def verify(value, commit, metadata):
    verify_ref(ref_for(value), value, commit, metadata)


def verify_ref(ref, value, commit, metadata):
    require(re.fullmatch(r'[a-f0-9]{40}', commit), 'Exact protected reservation required')
    live_commit = claim_revision(commit, ref=ref)
    live = metadata.api('/git/ref/' + ref.removeprefix('refs/'))
    require(live['object']['sha'] == live_commit
            and json.loads(metadata.api('/git/commits/' + live_commit)['message']) == value,
            'Protected reservation belongs to different inputs')
    verify_ref_rules(ref, metadata)


def verify_ref_rules(ref, metadata):
    branch = quote(ref.removeprefix('refs/heads/'), safe='')
    rules = metadata.api('/rules/branches/' + branch)
    require({'update', 'deletion'} <= {rule['type'] for rule in rules},
            'Reservation is missing its update and deletion protections')


def post_ref(metadata, path, data):
    return json.loads(subprocess.check_output(
        [metadata.gh, 'api', '-X', 'POST', metadata.repo + path, '--input', '-'],
        input=json.dumps(data), text=True, timeout=30))


def rehearsal_version(base, controller, metadata, *, number):
    require(1 <= number <= 8, 'Expected a bounded test-only rehearsal number')
    for previous in range(base + 1, base + number):
        prior_ref = ref_for({'rehearsal': True, 'version': previous})
        marker = metadata.api('/git/ref/' + prior_ref.removeprefix('refs/'))['object']['sha']
        prior = json.loads(metadata.api('/git/commits/' + marker)['message'])
        require(prior.get('rehearsal') is True and prior.get('version') == previous
                and prior.get('source') == prior.get('controller') and prior['controller'] != controller,
                'A follow-up requires protected prior rehearsals on earlier controllers')
        verify(prior, marker, metadata)
        run = metadata.api(f"/actions/runs/{prior['run']}")
        require(run['path'] == '.github/workflows/hosted-core.yml' and run['head_sha'] == prior['controller']
                and run['event'] == 'workflow_dispatch' and run['status'] == 'completed'
                and run['conclusion'] == 'failure', 'Prior rehearsal has not completed with a failure')
    return base + number


def main():
    from acceptance_policy import ROOT, verify_promotion_revision
    from release_inputs import version_code

    require(os.environ['GITHUB_REF'] == 'refs/heads/main' and os.environ['GITHUB_RUN_ATTEMPT'] == '1',
            'Only the initial trusted main run may reserve funding')
    controller = os.environ['GITHUB_SHA']
    rehearsal = os.environ['REHEARSAL'] == 'true'
    number = int(os.environ.get('REHEARSAL_NUMBER', '1'))
    require(number == 1 or rehearsal, 'Follow-up reservation is exclusive to testnet rehearsals')
    if rehearsal:
        require(os.environ['GITHUB_EVENT_NAME'] == 'workflow_dispatch' and
                os.environ['GITHUB_WORKFLOW_REF'].endswith('/.github/workflows/hosted-core.yml@refs/heads/main'),
                'Rehearsals require the dedicated hosted workflow')
    source = os.environ.get('SOURCE_SHA') or controller
    original = os.environ.get('ORIGINAL_BUILD_CONTROLLER', '')
    if original:
        from quote_recovery import verify_delta

        require(not rehearsal, 'Recovery requires the original release candidate')
    else:
        verify_promotion_revision(source, controller, ROOT)
    base = json.loads((ROOT / '.private/hosted-fixture.json').read_text())['version_code']
    metadata = Metadata(repo=os.environ['GITHUB_REPOSITORY'])
    version = (rehearsal_version(base, controller, metadata, number=number)
               if rehearsal else version_code(ROOT, source))
    require(version > base and (not rehearsal or source == controller), 'Expected an advancing testnet candidate')
    previous = os.environ.get('PREVIOUS_RESERVATION', '')
    if previous:
        from quote_recovery import unused_reservation

        run_id = os.environ['PRECLAIM_RUN']
        require(bool(original), 'Linked recovery requires the original build controller')
        preclaim = unused_reservation(ROOT, source, controller, os.environ['ORIGINAL_ARTIFACT_RUN'],
                                      original, run_id, metadata)
        require(previous == preclaim.commit, 'Pre-claim failure or reservation changed after admission')
        verify_delta(ROOT, source, original, controller, preclaim_stage=preclaim.stage)
    elif original:
        verify_delta(ROOT, source, original, controller)
    value = binding(source, controller, version, int(os.environ['GITHUB_RUN_ID']), rehearsal, previous)

    if original:
        from quote_recovery import require_recovery_reservation_archive

        require_recovery_reservation_archive(
            os.environ['ORIGINAL_ARTIFACT_RUN'], os.environ['ORIGINAL_PRODUCTION_ID'], original, metadata,
            core_id=os.environ['ORIGINAL_TESTNET_ID'], emulator_id=os.environ['ORIGINAL_EMULATOR_ID'],
            quote_receipt=os.environ['ORIGINAL_QUOTE_RECEIPT'])
    commit = reserve(value, metadata, lambda path, data: post_ref(metadata, path, data))
    with open(os.environ['GITHUB_OUTPUT'], 'a', encoding='utf-8') as stream:
        stream.write(f'reservation={commit}\nversion={version}\n')


if __name__ == '__main__':
    main()
