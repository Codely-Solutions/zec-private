"""Unfunded API contract checks using public SDK addresses, never a real wallet."""
from decimal import Decimal
import datetime,json,os,re,subprocess,time,urllib.parse
from pathlib import Path

ROOT=Path(__file__).resolve().parents[1]
BASE='https://1click.chaindefuser.com'
FIXTURE=json.loads((ROOT/'.private/public-api-fixture.json').read_text())

def request(path,body=None):
    proxy = os.environ.get('PRIVATE_TOR_SOCKS', '')
    if not re.fullmatch(r'127\.0\.0\.1:[0-9]{2,5}', proxy):
        raise RuntimeError('A loopback Tor SOCKS endpoint is required; direct requests are forbidden')
    data=None if body is None else json.dumps(body).encode()
    for attempt in range(3):
        # curl is a documented, supported API client. The edge service rejects
        # urllib's client signature (1010) on hosted runners; no identity is spoofed.
        args=['curl','--socks5-hostname',proxy,'--noproxy','','--silent','--show-error','--max-time','45','--max-filesize','4194304',
              '--write-out','\n%{http_code}',BASE+path]
        if data is not None: args+=['--header','Content-Type: application/json','--data-binary','@-']
        try:
            result=subprocess.run(args,input=data,capture_output=True,timeout=50)
        except subprocess.TimeoutExpired:
            result=None
        if result is None or result.returncode!=0:
            if attempt<2:
                time.sleep(attempt+1);continue
            raise RuntimeError('NEAR API transport unavailable; publication stopped')
        raw,status_bytes=result.stdout.rsplit(b'\n',1)
        status=int(status_bytes)
        if len(raw)>4*1024*1024: raise RuntimeError('Oversized API response')
        if status==429 or status>=500:
            if attempt<2:
                time.sleep(attempt+1);continue
        if status>=400:
            text=raw.decode('utf-8',errors='replace')
            try:
                parsed=json.loads(text)
                reason=str(parsed.get('message',parsed.get('error','HTTP error')))
            except json.JSONDecodeError:
                title=re.search(r'<title>(.*?)</title>',text,re.I|re.S)
                reason=title[1].strip() if title else text[:200]
            reason=re.sub(r'[A-Za-z0-9_-]{30,}','[redacted]',reason)[:400]
            return status,{'http_error':reason}
        return status,json.loads(raw)

def quote(mode,incoming,dry=True):
    body=dict(dry=dry,swapType=mode,slippageTolerance=100,
              originAsset='nep141:btc.omft.near' if incoming else 'nep141:zec.omft.near',
              destinationAsset='nep141:zec.omft.near' if incoming else 'nep141:btc.omft.near',
              amount='100000' if mode=='EXACT_OUTPUT' else ('1000000' if incoming else '100000000'),
              refundTo=FIXTURE['bitcoin'] if incoming else FIXTURE['unified'],
              recipient=FIXTURE['unified'] if incoming else FIXTURE['bitcoin'],
              depositType='ORIGIN_CHAIN',refundType='ORIGIN_CHAIN',recipientType='DESTINATION_CHAIN',
              deadline=(datetime.datetime.now(datetime.timezone.utc)+datetime.timedelta(hours=2)).isoformat(),quoteWaitingTimeMs=3000,
              appFees=[])
    status,result=request('/v0/quote',body)
    if status not in (200,201) or not result:
        reason=result.get('http_error','') if result else ''
        raise RuntimeError('Unauthenticated '+mode+' quote failed: HTTP '+str(status)+' '+reason)
    echo=result['quoteRequest']
    details=result['quote']
    require_quote_terms(body, echo, details)
    if not dry:
        require_wallet_response(result)
        require_funding_terms(body, echo, details)
    return result


def require_quote_terms(requested, echo, details):
    for field in ('swapType', 'originAsset', 'destinationAsset', 'recipient', 'refundTo', 'slippageTolerance'):
        if type(echo.get(field)) is not type(requested[field]) or echo.get(field) != requested[field]:
            raise RuntimeError('NEAR changed quote field: '+field)
    if echo.get('dry') is not requested['dry'] or echo.get('appFees') != []:
        raise RuntimeError('Unexpected NEAR quote mode or fees')
    # The public ZEC and BTC fixtures both have eight decimal places.
    exact_output=requested['swapType']=='EXACT_OUTPUT'
    fixed, floating=('Out','In') if exact_output else ('In','Out')
    amounts={}
    for side in (fixed, floating):
        field='amount'+side
        amount=atomic(details, field)
        if decimal_field(details, field+'Formatted') != Decimal(amount).scaleb(-8):
            raise RuntimeError('NEAR changed the displayed amount')
        amounts[side]=amount
    if amounts[fixed] != atomic(requested, 'amount') or atomic(echo, 'amount') != amounts[fixed]:
        raise RuntimeError('NEAR changed the requested amount')
    # Match the integer floor in NearSwapQuote for the floating side only.
    minimum=atomic(details, 'minAmount'+floating)
    floor=amounts[floating]*(10000-requested['slippageTolerance'])//10000
    if not floor <= minimum <= amounts[floating]:
        raise RuntimeError('NEAR quote outside requested slippage')
    if requested['swapType']=='FLEX_INPUT' and atomic(details,'minAmountIn') > amounts['In']:
        raise RuntimeError('NEAR deposit minimum exceeds the requested input')


def decimal_field(data, key):
    value=data.get(key)
    # BigDecimalSerializer requires strings. Bound parsing for these small, fixed fixtures.
    if not isinstance(value,str) or not re.fullmatch(r'[+]?[0-9]{1,24}(?:[.][0-9]{1,24})?(?:[eE][+-]?[0-9]{1,2})?',value):
        raise RuntimeError('Invalid NEAR decimal: '+key)
    return Decimal(value)


def atomic(data, key):
    value=decimal_field(data,key)
    if value <= 0 or value != value.to_integral_value() or value >= 10**24:
        raise RuntimeError('Invalid NEAR atomic amount: '+key)
    return int(value)


def instant(value):
    if isinstance(value,str) and re.fullmatch(
        r'[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:[.][0-9]{1,9})?(?:Z|[+-](?:(?:0[0-9]|1[0-7]):[0-5][0-9]|18:00))', value
    ):
        try:
            return datetime.datetime.fromisoformat(value.replace('Z','+00:00'))
        except ValueError:
            pass
    raise RuntimeError('Invalid NEAR timestamp')


def require_wallet_response(response):
    # Historical receipts must still decode after their funding window closes.
    echo, details=response['quoteRequest'], response['quote']
    instant(response.get('timestamp'))
    instant(echo.get('deadline'))
    instant(details.get('deadline'))
    address=details.get('depositAddress')
    if not isinstance(address,str) or not address.strip():
        raise RuntimeError('Missing NEAR deposit address')
    for field in ('amountInUsd','amountOutUsd','minAmountIn','minAmountOut'):
        decimal_field(details,field)


def require_pending_status(result, poll):
    if poll.get('status')!='PENDING_DEPOSIT':
        raise RuntimeError('Unauthenticated unused-quote status contract changed')
    if not isinstance(poll.get('updatedAt'),str):
        raise RuntimeError('Missing NEAR status update time')
    response=poll['quoteResponse']
    require_wallet_response(response)
    if response['quote'].get('depositAddress') != result['quote']['depositAddress']:
        raise RuntimeError('NEAR status changed the deposit address')
    require_quote_terms(result['quoteRequest'], response['quoteRequest'], response['quote'])


def require_funding_terms(requested, echo, details):
    for key in ('depositType', 'refundType', 'recipientType'):
        if echo.get(key) not in (None, requested[key]):
            raise RuntimeError('Unexpected swap route in production quote')
    ends=[instant(value) for value in (requested['deadline'], echo['deadline'], details['deadline'])]
    if min(ends) <= datetime.datetime.now(datetime.timezone.utc):
        raise RuntimeError('NEAR funding window already closed')
    if echo.get('depositMode') not in (None, 'SIMPLE') or details.get('depositMemo') is not None:
        raise RuntimeError('Unsupported swap deposit instructions')

def main():
    for mode,incoming in [('FLEX_INPUT',True),('EXACT_INPUT',False),('EXACT_OUTPUT',False)]:
        quote(mode,incoming)
        print('Unauthenticated '+mode+' dry contract passed.')
    result=quote('EXACT_INPUT',False,dry=False)
    address=result['quote']['depositAddress']
    if address.lower().startswith('tex'):
        raise RuntimeError('Provider requires a TEX transparent intermediate; publication stopped')
    if not address.startswith(('t1','t3','u1','zs1')):
        raise RuntimeError('Unrecognized provider Zcash deposit address type')
    status,poll=request('/v0/status?'+urllib.parse.urlencode({'depositAddress':address}))
    if status!=200:
        raise RuntimeError('Unauthenticated unused-quote status contract changed')
    require_pending_status(result, poll)
    status,_=request('/v0/deposit/submit',{})
    if status not in (400,422):
        raise RuntimeError('Unauthenticated deposit input-validation contract changed: HTTP '+str(status))
    receipt=dict(success=True,source_sha=subprocess.check_output(['git','rev-parse','HEAD'],cwd=ROOT,text=True).strip(),
                 utc=datetime.datetime.now(datetime.timezone.utc).isoformat(),
                 dry_modes_passed=3,unused_quote_status_passed=True,provider_deposit_requires_transparent_intermediate=False,
                 deposit_validation_passed=True,funds_transferred=False,wallet_secrets_used=False,
                 transport='Tor SOCKS5 with remote DNS; no direct fallback')
    out=ROOT/'artifact';out.mkdir(exist_ok=True)
    (out/'near-contract.json').write_text(json.dumps(receipt,indent=2)+'\n')
    print('Live NEAR contracts passed. No funds or wallet secrets were used; no blockchain transaction was submitted.')

if __name__=='__main__': main()
