"""Fresh-wallet unfunded size/workflow quote acceptance inside the guarded emulator Job."""
import json
import re
import time
from quote_recovery import TRANSIENT_FAILURE

TOR_RESTART = 'Reopen to apply Tor setting'


def tor_http_failure(before, records):
    latest_request = next((stage for key, stage in reversed(records.items())
                           if key not in before and stage.startswith('stage=HTTP_REQUEST ')), '')
    return re.fullmatch(r'stage=HTTP_REQUEST elapsedMs=\d+ exception=RuntimeException status=none',
                        latest_request) is not None


def quote_footer(nodes):
    return next((node for node in nodes if node.get('id') == 'SWAP_REVIEW_BUTTON'), None)


def quote_footer_needs_scroll(labels, footer):
    return footer is None and {'from', 'to'} <= labels


def market_reference_state(labels):
    if 'kraken' in labels:
        return 'compared'
    if 'market comparison' in labels and any(
            label == 'in line with market' or re.fullmatch(r'[0-9]+\.[0-9]{2}% (less|more) value', label)
            for label in labels):
        return 'compared'
    if 'price check unavailable' in labels:
        return 'unavailable'
    if any('below market reference' in label for label in labels):
        return 'warning'
    return None


def settled_quote_review(state, action, *, clock=time.monotonic):
    # SwapQuoteVM replaces the initial price notice within eight seconds. Let the sheet
    # settle before expanding it, then require the current review again.
    until = clock() + 8
    while clock() < until:
        labels = {n.get('text', '').casefold() for n in state.get('nodes', [])}
        if market_reference_state(labels) is not None or 'get a quote' in labels:
            break
        state = action('snapshot')
    return state


class DismissOnlyReview(RuntimeError):
    """After expansion the target window reported only its dismiss control."""


def inspect_and_dismiss(state, action, wait, references, *, allow_discard):
    try:
        reference = inspect_market_reference(state, action)
    except DismissOnlyReview:
        if not allow_discard:
            raise
        reference = None
    action('back')
    wait('Get a quote', timeout=15)
    action('assert_quote_dismissed')
    if reference is None:
        print('Discarded one dismiss-only hierarchy after verified return to the quote form.', flush=True)
    else:
        references.append(reference)


def inspect_market_reference(state, action, *, clock=time.monotonic):
    deadline = clock() + 22
    expansion_seconds = None
    expansion_observed = False
    scrolls = 0
    safe_labels = {'review quote', 'quote details', 'checking market price…', 'confirm', 'swap anyway',
                   'market reference', 'reference difference', 'market comparison',
                   'price check unavailable', 'no market reference for this asset'}
    seen = set()
    samples = []
    while True:
        nodes = state.get('nodes', [])
        current = {node['text'].casefold() for node in nodes if node.get('text')}
        seen.update(current & safe_labels)
        flags = tuple(sum(bool(n.get(key)) for n in nodes) for key in ('text', 'clickable', 'editable', 'enabled'))
        dismissal = bool(current & {'close sheet', 'dismiss', 'close bottom sheet', 'dismiss sheet'})
        sample = (len(nodes), flags, state.get('quoteExpanded'), dismissal)
        if not samples or samples[-1] != sample:
            samples.append(sample)
        expansion_observed |= state.get('quoteExpanded') is True
        on_review = 'review quote' in current or (
            'quote details' in current and bool(current & {'confirm', 'swap anyway'})
        )
        on_form = not on_review and bool(current & {'get a quote', 'quote unavailable', 'edit swap', 'select token'})
        result = None if on_form else market_reference_state(current)
        if result is not None:
            return result
        if clock() >= deadline:
            break
        # Expanded details can fill the visible hierarchy and push the title and footer off screen.
        # A blank clickable container during expansion is not evidence of readable details.
        can_scroll = on_review or (
            (expansion_observed or expansion_seconds is not None)
            and (len(current) > 1 or bool(current & {'minimum deposit', 'quote details', 'market comparison'}))
            and not on_form
        )
        if expansion_seconds is not None and (state.get('quoteExpanded') is False or (
            not expansion_observed and on_review
            and not current & {'quote details', 'minimum deposit', 'market comparison'}
        )):
            state = action('snapshot')
        elif on_review and 'quote details' in current and expansion_seconds is None and not expansion_observed:
            started = clock()
            state = action('click_text', text='Quote details')
            acknowledged = clock()
            expansion_seconds = round(acknowledged - started, 1)
            deadline = acknowledged + 22
        elif can_scroll and scrolls < 3 and 'checking market price…' not in current:
            scrolls += 1
            try:
                state = action('scroll')
            except RuntimeError as error:
                if str(error) != 'UI command failed: scroll IllegalStateException':
                    raise
                state = action('snapshot')
        else:
            state = action('snapshot')
    if (expansion_seconds is not None and not expansion_observed and not scrolls and
            len(samples) == 2 and samples[-1] == (1, (1, 1, 0, 1), None, True) and
            {'review quote', 'quote details', 'confirm'} <= seen):
        raise DismissOnlyReview('Quote details exposed only the dismiss control after expansion')
    raise RuntimeError(f'Quote market result unavailable to the UI test (expansion_seconds={expansion_seconds}, '
                       f'scrolls={scrolls}, controls={sorted(seen)}, last_controls={sorted(current & safe_labels)}, '
                       f'last_nodes={len(nodes)}, expanded={expansion_observed}, returned_to_form={on_form}, shapes={samples[-8:]})')


def set_quote_tor_mode(use_tor, action, click, wait, back):
    def open_tor():
        # Advanced Settings is a scrollable list. The Tor button may be below the fold.
        for attempt in range(3):
            try:
                action('click_text', text='Tor Protection')
            except RuntimeError as error:
                if str(error) != 'UI command failed: click_text IllegalArgumentException' or attempt == 2:
                    raise
                action('scroll')
            else:
                wait('Save changes', timeout=30)
                return

    def save_enabled():
        # Text descendants can report enabled even when their button is disabled.
        state = action('inspect_tor_save').get('torSaveEnabled')
        if type(state) is not bool:
            raise RuntimeError('Tor settings did not expose the actionable Save changes control')
        return state

    def select(option):
        wait(option, timeout=15)
        action('select_tor_setting', text=option)

    desired, opposite = ('Enable', 'Disable') if use_tor else ('Disable', 'Enable')
    click('Advanced Settings', 'Choose a Server')
    open_tor()
    select(desired)
    if save_enabled():
        click('Save changes')
        result = wait('Advanced Settings', alternative=TOR_RESTART)
        if any(node.get('text') == TOR_RESTART for node in result['nodes']):
            action('restart_for_tor')
            click('More', 'Address Book')
            click('Advanced Settings', 'Choose a Server')
        open_tor()
    select(opposite)
    if not save_enabled():
        raise RuntimeError('Tor settings did not enable Save changes for the opposite route')
    select(desired)
    if save_enabled():
        raise RuntimeError('Tor settings did not retain the requested quote route')
    back('Advanced Settings')
    back('Address Book')
    return use_tor


def run(root, stop, quote_stage_records, *, use_tor=True):
    sequence=0

    def read_state():
        for _ in range(10):
            try:return json.loads((root/'ui-state.json').read_text())
            except (PermissionError,FileNotFoundError,json.JSONDecodeError):
                if stop.wait(.05):raise InterruptedError('UI driver stopped')
        raise RuntimeError('UI state remained unavailable')

    def action(kind,**fields):
        nonlocal sequence
        if stop.is_set():raise InterruptedError('UI driver stopped')
        sequence+=1
        command=dict(action=kind,sequence=sequence,**fields)
        pending=root/'scenario-command.next'
        pending.write_text(json.dumps(command))
        for attempt in range(10):
            try:
                pending.replace(root/'ui-command.json')
                break
            except PermissionError:
                if attempt==9:raise
                if stop.wait(.05):raise InterruptedError('UI driver stopped')
        deadline=time.monotonic()+(120 if kind == 'restart_for_tor' else 60)
        while time.monotonic()<deadline:
            if stop.wait(.15):raise InterruptedError('UI driver stopped')
            state=read_state()
            if state.get('sequence')==sequence:
                if state.get('error'):raise RuntimeError('UI command failed: '+kind+' '+str(state['error']))
                return state
        raise RuntimeError('UI command response timed out: '+kind)

    def labels(state):
        return {n['text'].casefold() for n in state.get('nodes',[]) if n.get('text')}

    def wait_for_quote_form(retry_catalog=False):
        deadline = time.monotonic() + (120 if retry_catalog else 60)
        retried = False
        scrolls = 0
        known = {'from', 'to', 'loading', 'loading…', 'try again', 'get a quote', 'processing',
                 'review quote', 'quote unavailable', 'select token', 'phase1fixture',
                 'the service is unavailable', 'unexpected error'}
        while time.monotonic() < deadline:
            state = action('snapshot')
            current = labels(state)
            footer = quote_footer(state['nodes'])
            if 'get a quote' in current:
                return state
            if 'the service is unavailable' in current:
                raise RuntimeError('Swap asset catalog returned service unavailable')
            retry = next((node for node in state['nodes'] if node['text'].casefold() == 'try again'
                          and node.get('enabled')), None)
            if retry_catalog and not retried and retry:
                action('click_text', text='Try again')
                retried = True
                print('Retried the swap catalog through the visible Try again action.', flush=True)
            elif scrolls < 2 and 'try again' not in current and quote_footer_needs_scroll(current, footer):
                # The amount field receives focus on entry. Scroll the form to
                # expose its footer even if amount or balance rows still say Loading.
                try:
                    action('scroll')
                except RuntimeError as error:
                    if str(error) != 'UI command failed: scroll IllegalStateException':
                        raise
                scrolls += 1
            if stop.wait(.5):
                raise InterruptedError('UI driver stopped')
        raise RuntimeError('Quote form did not become ready; visible known controls: ' +
                           ', '.join(sorted(known & current)) +
                           '; footer: ' + (footer['text'].casefold() if footer and
                                           footer['text'].casefold() in known else 'not identified'))

    def wait(text, timeout=240, *, alternative=None):
        expected = {value.casefold() for value in (text, alternative) if value}
        deadline=time.monotonic()+timeout
        while time.monotonic()<deadline:
            state=action('snapshot')
            if expected & labels(state):return state
            if stop.wait(.5):raise InterruptedError('UI driver stopped')
        raise RuntimeError('UI label timed out: '+text)

    def click(text,next_text=None):
        wait(text)
        state=action('click_text',text=text)
        return wait(next_text) if next_text else state

    def back(next_text):
        action('back')
        return wait(next_text)

    try:
        wait('Create New Wallet')
        click('Restore Existing Wallet','Seed Recovery Phrase')
        action('assert_text',text='Seed Recovery Phrase')
        back('Create New Wallet')
        click('Create New Wallet','More')
        click('More','Address Book')
        action('assert_text',text='Redeem Gift Card')
        tor_enabled = set_quote_tor_mode(use_tor, action, click, wait, back)
        click('Address Book','Add New Contact')
        click('Add New Contact','Manual entry')
        click('Manual entry','Select…')
        action('set_text',index=0,value='1BoatSLRHtKNngkdXEeobR76b53LETtpyT')
        action('set_text',index=1,value='Phase1Fixture')
        click('Select…','Bitcoin')
        click('Bitcoin','Save')
        click('Save','Phase1Fixture')
        action('assert_text',text='Phase1Fixture')
        back('SETTINGS')
        back('More')
        click('Swap','From')
        action('set_text',index=0,value='0.001')
        click('Open address book','Phase1Fixture')
        click('Phase1Fixture')
        wait_for_quote_form(retry_catalog=True)
        # Keep the BTC contact visible while selecting an incompatible network,
        # then correct the token in this same form before requesting any quote.
        click('BTC', 'Select Token')
        action('set_text', index=0, value='LTC')
        click('Litecoin')
        wait_for_quote_form()
        state = wait('Choose a recipient on LTC or change the asset.', timeout=20)
        if 'phase1fixture' not in labels(state):
            raise RuntimeError('Network edit discarded the selected recipient')
        quote_buttons = [n for n in state['nodes'] if n.get('id') == 'SWAP_REVIEW_BUTTON']
        if not quote_buttons or any(n.get('enabled') for n in quote_buttons):
            raise RuntimeError('Incompatible recipient did not block quote action')
        click('LTC', 'Select Token')
        action('set_text', index=0, value='BTC')
        click('Bitcoin')
        wait_for_quote_form()
        state = action('snapshot')
        if any('choose a recipient on' in label for label in labels(state)):
            raise RuntimeError('Corrected recipient validation remained stale')
        provider_errors=[]
        transport_retries = 0
        independent_comparisons = 0
        reference_states = []
        for index in range(4):
            if len(reference_states) >= 3 and independent_comparisons:
                break
            for attempt in range(3):
                previous_quote_stages = set(quote_stage_records())
                state=click('Get a quote')
                deadline=time.monotonic()+180
                while time.monotonic()<deadline:
                    state=action('snapshot')
                    current=labels(state)
                    if {'mistakes under $300', 'no refunds under $300'} & current:
                        click('Continue')
                    elif 'review quote' in current:
                        break
                    elif 'quote unavailable' in current:
                        messages=[n['text'] for n in state['nodes'] if 'timeout' in n['text'].lower()]
                        if use_tor and tor_http_failure(previous_quote_stages, quote_stage_records()):
                            if attempt == 2:
                                print(TRANSIENT_FAILURE + ' tor_http', flush=True)
                                raise RuntimeError('Tor HTTP retry budget exhausted')
                            transport_retries += 1
                            print('Retrying unfunded quote after Tor HTTP failure without a response.', flush=True)
                        elif any('25000ms' in message for message in messages):
                            provider_errors.append({'cycle':index+1,'attempt':attempt+1,'messages':messages})
                        else:
                            raise RuntimeError('Unexpected provider quote failure')
                        click('Edit swap','Get a quote')
                        if stop.wait(15):raise InterruptedError('UI driver stopped')
                        break
                    if stop.wait(.5):raise InterruptedError('UI driver stopped')
                if 'review quote' in labels(state):break
            else:raise RuntimeError('Quote transport retry budget exhausted')
            if 'review quote' not in labels(state):raise RuntimeError('Quote response deadline exceeded')
            action('assert_text',text='Review Quote')
            state=action('snapshot')
            ready_until = time.monotonic() + 15
            while not (labels(state) & {'confirm', 'swap anyway'}) and time.monotonic() < ready_until:
                state=action('snapshot')
            if not (labels(state) & {'confirm', 'swap anyway'}):
                raise RuntimeError('Quote review action did not become available')
            inspect_and_dismiss(settled_quote_review(state, action), action, wait, reference_states,
                                allow_discard=index == len(reference_states) and index < 3)
            independent_comparisons = sum(r in ('compared', 'warning') for r in reference_states)
            # Try a second quote while partial observations from a timeout are fresh.
            # If both miss, clear any provider backoff before the final two checks.
            if index == 1 and independent_comparisons == 0 and stop.wait(61):
                raise InterruptedError('UI driver stopped')
        if len(reference_states) < 3:
            raise RuntimeError('Three readable quote reviews and dismissals required')
        back('More')
        click('More','Address Book')
        action('assert_text',text='Redeem Gift Card')
        state=wait('Advanced Settings')
        current=labels(state)
        action('assert_text',text='Advanced Settings')
        if 'about' not in current:
            action('scroll')
            current.update(labels(wait('About', timeout=15)))
        forbidden={'beta: coinholder polling','send us feedback','pay with flexa'}
        if current & forbidden:raise RuntimeError('Excluded menu entries remain')
        action('assert_text',text='About')
        action('assert_text',text="What's New")
        result={'passed':True,'freshIsolatedWallet':True,'quotesReviewedAndDismissed':len(reference_states),
                'providerTimeouts':provider_errors,'excludedSettingsAbsent':True,'settingsLabels':sorted(current),
                'dismissalAction':'Android back; return to same form verified',
                'recipientNetworkMismatchBlocked':True,'correctedWithoutLeavingForm':True,'fundsTransferred':False}
        result.update(independentComparisons=independent_comparisons, referenceStates=reference_states,
                      torHttpRetries=transport_retries, torEnabledVerified=tor_enabled)
        (root/'phase1-scenario-result.json').write_text(json.dumps(result,indent=2)+'\n')
        action('finish')
    except Exception as error:
        if stop.is_set():return
        (root/'phase1-scenario-error.json').write_text(json.dumps({'error':str(error)},indent=2)+'\n')
        print('PHASE1_SCENARIO_FAILED: '+str(error),flush=True)
        try:action('finish')
        except Exception:pass
