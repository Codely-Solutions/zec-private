"""One bounded TAZ faucet claim through task-owned Tor; preserve its claim ledger.

No app keys enter this helper. Native SDK Tor remains enabled in the wallet.
Funding uses pinned owned Tor and a real unavailable-proxy negative check;
an external exit-IP service is not a dependency of wallet acceptance.
The official Windows expert bundle is the latest stable prebuilt distribution
verified 2026-11-05; its tor 0.4.9.15 trails source-only stable 0.4.9.16.
"""
from contextlib import closing, contextmanager
from decimal import Decimal
import hashlib
import http.client
import json
import os
import re
import shutil
import socket
import ssl
import subprocess
import tarfile
import time
import urllib.request
from pathlib import Path
from urllib.parse import quote

BUNDLE='https://archive.torproject.org/tor-package-archive/torbrowser/16.0/tor-expert-bundle-windows-x86_64-16.0.tar.gz'
BUNDLE_SHA256='2ee123e9167318a3742778ff704e75f01d4780f05a14522d451fe011011077c4'
FAUCET='zcash-faucet.vercel.app'
VALAR_HOST = 'faucet.testnet.valargroup.dev'
VALAR_PROVIDER = 'valar-testnet'
VALAR_SOURCE = '586cb5d98b10694dee1942a24f9ab52e591aaaa4'
VALAR_PAYOUT = '0.125'
FAUZEC_HOST = 'fauzec.com'
FAUZEC_PROVIDER = 'fauzec-testnet'
FAUZEC_API = 'https://fauzec.com/.well-known/openapi.json'
FIRST_FAUZEC_VERSION = 3234065
TESTNET_NU8 = 4_726_000
DRIP_ZAT = 100_000_000
FIRST_VALAR_VERSION = 3234056
# The prior primary payout failed consensus even with a positive status response.
PRIMARY_REJECTION_RUN = 49811941832


def exact(sock,size):
    data=b''
    while len(data)<size:
        part=sock.recv(size-len(data))
        if not part:raise ConnectionError('Tor SOCKS connection closed')
        data+=part
    return data


class TorHTTPS(http.client.HTTPSConnection):
    hosts = (FAUCET, VALAR_HOST, FAUZEC_HOST)

    def __init__(self,host,port):
        if host not in self.hosts or not 1<=port<=65535:
            raise ValueError('Only explicit test setup hosts and loopback Tor are allowed')
        super().__init__(host,timeout=90,context=ssl.create_default_context())
        self.socks_port=port

    def connect(self):
        # The target hostname is sent to SOCKS; it is never resolved locally.
        sock=socket.create_connection(('127.0.0.1',self.socks_port),timeout=30)
        try:
            sock.sendall(b'\x05\x01\x00')
            if exact(sock,2)!=b'\x05\x00':raise ConnectionError('Tor SOCKS negotiation failed; direct fallback forbidden')
            host=self.host.encode('idna')
            sock.sendall(b'\x05\x01\x00\x03'+bytes([len(host)])+host+b'\x01\xbb')
            version,status,_,kind=exact(sock,4)
            if version!=5 or status!=0:raise ConnectionError('Tor SOCKS request failed; direct fallback forbidden')
            length={1:4,4:16}.get(kind)
            if kind==3:length=exact(sock,1)[0]
            if length is None:raise ConnectionError('Invalid Tor SOCKS response')
            exact(sock,length+2)
            sock.settimeout(90)
            self.sock=self._context.wrap_socket(sock,server_hostname=self.host)
        except BaseException:
            sock.close();raise


def sanitized_error(value):
    """Retain explicit errors, scrub addresses/hex and bound output."""
    fields={key:value[key] for key in ('code','message','error') if key in value and isinstance(value[key],(str,int,float))}
    text=json.dumps(fields,ensure_ascii=True)
    text=re.sub(r'utest1[a-z0-9]+','[test address]',text,flags=re.I)
    return re.sub(r'[0-9a-fA-F]{32,}','[hex]',text)[:400]


def request(client,method,path,body=None):
    payload=json.dumps(body,separators=(',',':')).encode() if body is not None else None
    client.request(method,path,body=payload,headers={'Connection':'keep-alive','Content-Type':'application/json'})
    reply=client.getresponse()
    raw=reply.read(65537)
    if len(raw)>65536:raise ValueError('Testnet funding response exceeds bound')
    return reply.status,raw


def node_executable():
    installed=Path(r'C:\Program Files\nodejs\node.exe')
    node=str(installed) if installed.is_file() else shutil.which('node')
    if not node:raise RuntimeError('Existing Node runtime required for faucet work')
    feature=subprocess.run([node,'-p',"typeof require('node:crypto').argon2Sync"],
        capture_output=True,timeout=10,creationflags=0x08000000 if os.name=='nt' else 0)
    if feature.returncode or feature.stdout.strip()!=b'function':
        raise RuntimeError('Existing Node 24.7 or newer with built-in Argon2 is required')
    return node


def solve_work(challenge):
    node=node_executable()
    result=subprocess.run([node,str(Path(__file__).with_name('faucet_pow.cjs'))],
        input=json.dumps({k:challenge[k] for k in ('seed','difficulty')}).encode(),capture_output=True,timeout=200,
        creationflags=0x08000000 if os.name=='nt' else 0)
    if result.returncode:raise RuntimeError('Bounded faucet work did not complete; no claim')
    proof=json.loads(result.stdout)
    if not re.fullmatch(r'\d{1,15}',str(proof.get('nonce',''))):raise ValueError('Invalid nonce')
    return proof


def verify_unavailable_proxy(host=FAUCET):
    # Hold a non-listening loopback port so this cannot reach a real proxy or provider.
    with socket.socket() as reserved:
        reserved.bind(('127.0.0.1',0))
        client=TorHTTPS(host,reserved.getsockname()[1])
        try:
            client.request('GET','/api/status')
        except ConnectionRefusedError:
            return True
        finally:
            client.close()
    raise RuntimeError('Unavailable Tor proxy did not fail closed')


def bundle_archive(root, supplied=None):
    """Verify public cache bytes; supplied archives remain owned by the caller."""
    provided=supplied is not None
    archive=Path(supplied) if provided else Path(root)/'faucet-tor.tar.gz'
    if provided and (not archive.is_file() or archive.is_symlink()):raise ValueError('Supplied Tor bundle must be a regular file')
    digest=hashlib.sha256();total=0
    try:
        source=archive.open('rb') if provided else urllib.request.urlopen(BUNDLE,timeout=30)
        deadline=time.monotonic()+180
        with source:
            target=None if provided else archive.open('wb')
            try:
                while True:
                    if time.monotonic()>=deadline:raise TimeoutError('Tor bundle time budget exhausted')
                    # read1 returns available bytes, allowing deadline checks between network reads.
                    chunk=(source.read1 if hasattr(source,'read1') else source.read)(65536)
                    if time.monotonic()>=deadline:raise TimeoutError('Tor bundle time budget exhausted')
                    if not chunk:break
                    total+=len(chunk)
                    if total>128*1024*1024:raise ValueError('Tor archive exceeds budget')
                    digest.update(chunk)
                    if target is not None:target.write(chunk)
            finally:
                if target is not None:target.close()
        if digest.hexdigest()!=BUNDLE_SHA256:raise ValueError('Official Tor bundle digest mismatch')
        return archive,0 if provided else total
    except BaseException:
        if not provided:archive.unlink(missing_ok=True)
        raise


# Source: https://github.com/anukulpandey/zcash-faucet/blob/main/server/server.js
# Verified server blob: 25e617b8f3f3010e1e5b2b17bc81b9661afadf16 (version 1.3.1).
PARAMS=dict(parallelism=1,tagLength=32,memory=19456,passes=2)

class PrimaryWalletUnhealthy(RuntimeError):
    """The expected testnet provider explicitly reported an unhealthy wallet."""


def status_readiness(client):
    """Read public status only; never request a challenge or submit a claim."""
    status,raw=request(client,'GET','/api/status')
    value=json.loads(raw)
    if not isinstance(value,dict):raise ValueError('Malformed faucet status')
    if status!=200 or value.get('network')!='testnet' or value.get('healthy') is not True or value.get('auth')!='pow':
        error_type = (
            PrimaryWalletUnhealthy if status == 200 and value.get('network') == 'testnet'
            and value.get('auth') == 'pow' and value.get('healthy') is False else RuntimeError
        )
        error=error_type('Faucet status unavailable or incompatible; no claim')
        error.http_status=status
        code=value.get('code')
        if isinstance(code,str) and re.fullmatch('[A-Z][A-Z0-9_]{0,47}',code):error.server_code=code
        raise error
    spendable=value.get('spendableTaz')
    if type(spendable) not in (int,float) or not .1001<=spendable<float('inf') or type(value.get('dripTaz')) not in (int,float) or value['dripTaz']!=.1:
        raise ValueError('Unexpected faucet funding posture')
    return dict(passed=True,network='testnet',healthy=True,auth='pow',funding_posture='available',http_status=status,claim_requests=0)


def hosted_fallback_allowed():
    version = os.environ.get('ZEC_CORE_VERSION', '')
    return (
        os.environ.get('GITHUB_ACTIONS') == 'true'
        and os.environ.get('GITHUB_REPOSITORY') == 'Codely-Solutions/zec-private'
        and os.environ.get('GITHUB_REF') == 'refs/heads/main'
        and os.environ.get('ZEC_CORE_REHEARSAL') == 'false'
        and re.fullmatch(r'[1-9][0-9]{0,9}', version) is not None
        and FIRST_VALAR_VERSION <= int(version) <= 2_100_000_000
        and all(re.fullmatch('[a-f0-9]{40}', os.environ.get(key, ''))
                for key in ('ZEC_CORE_RESERVATION', 'ZEC_CORE_SOURCE', 'GITHUB_SHA'))
        and re.fullmatch('[1-9][0-9]*', os.environ.get('GITHUB_RUN_ID', '')) is not None
    )


def valar_readiness(client):
    status, raw = request(client, 'GET', '/api/status')
    value = json.loads(raw)
    if (
        status != 200 or not isinstance(value, dict) or value.get('network') != 'testnet'
        or value.get('ready') is not True or value.get('walletSynced') is not True
        or value.get('payout') != VALAR_PAYOUT
    ):
        raise RuntimeError('Valar testnet wallet is unavailable or incompatible; no claim')
    remaining = value.get('capRemaining')
    valid = isinstance(remaining, str) and re.fullmatch(r'[0-9]{1,10}(?:\.[0-9]{1,8})?', remaining)
    if not valid or Decimal(remaining) < Decimal(VALAR_PAYOUT):
        code = 'VALAR_GLOBAL_CAP' if valid else 'VALAR_CAP_UNKNOWN'
        error = RuntimeError(f'Valar capacity unavailable ({code}); no claim')
        error.server_code = code
        error.http_status = status
        raise error
    return dict(passed=True, network='testnet', provider=VALAR_PROVIDER, healthy=True,
                primary_rejection_run=PRIMARY_REJECTION_RUN, funding_posture='available', http_status=status, claim_requests=0)


def fauzec_config(data):
    kinds = data.get('supported_address_kinds')
    return dict(testnet=data.get('network') == 'testnet',
                open_for_claims=data.get('launch_phase') == 'open',
                unified=isinstance(kinds, list) and 'unified' in kinds,
                # The published CI policy permits direct API requests in website Turnstile mode.
                website_turnstile=data.get('captcha_mode') == 'turnstile',
                one_taz=type(data.get('drip_zat')) is int and data['drip_zat'] == DRIP_ZAT)


def fauzec_wallet(data):
    view = data['view']
    amount = data['balance']['spendable_zat']
    tip = view.get('chain_tip_height')
    return dict(testnet=data.get('network') == 'testnet', ready=data.get('cause') == 'ready',
                caught_up=type(tip) is int and tip >= TESTNET_NU8 and view.get('scanned_height') == tip
                          and type(view.get('lag_blocks')) is int and view['lag_blocks'] == 0,
                unblocked=view.get('parked') is False and not view.get('blocked_reason'),
                funded=type(amount) is int and amount >= DRIP_ZAT)


def fauzec_readiness(port):
    for path, check in (('/api/v1/network', fauzec_config), ('/api/v1/faucet-status', fauzec_wallet)):
        with closing(TorHTTPS(FAUZEC_HOST, port)) as client:
            status, raw = request(client, 'GET', path)
            if status != 200 or not all(check(json.loads(raw)).values()):
                raise RuntimeError('Fauzec readiness unverified; no claim')
    return dict(passed=True, network='testnet', provider=FAUZEC_PROVIDER, healthy=True,
                primary_rejection_run=PRIMARY_REJECTION_RUN, funding_posture='available', http_status=200,
                claim_requests=0)


def check_release_status(port, post_by):
    """Repeat only public GETs once after a transport interruption, never a funding call."""
    require_funding_window(post_by)
    try:
        return select_faucet(port, allow_fallback=True)
    except (ConnectionError, TimeoutError, http.client.IncompleteRead):
        require_funding_window(post_by)
        print('Provider status transport interrupted. Repeating public checks once over Tor.', flush=True)
        return select_faucet(port, allow_fallback=True)


def select_faucet(port, allow_fallback):
    # Keep the primary out of funded acceptance until NU8 payouts are independently verified.
    replacement = allow_fallback and hosted_fallback_allowed()
    with closing(TorHTTPS(FAUCET, port)) as client:
        try:
            primary = status_readiness(client)
            if not replacement:
                return primary, claim
        except PrimaryWalletUnhealthy:
            if not replacement:
                raise
    with closing(TorHTTPS(VALAR_HOST, port)) as client:
        try:
            return valar_readiness(client), claim_valar
        except RuntimeError as error:
            if (getattr(error, 'server_code', None) != 'VALAR_GLOBAL_CAP'
                    or int(os.environ['ZEC_CORE_VERSION']) < FIRST_FAUZEC_VERSION):
                raise
    return fauzec_readiness(port), claim_fauzec


@contextmanager
def ready_session(root, *, allow_release_fallback=True, post_by=None):
    """Reuse one owned Tor lifetime for pre-wallet status and the later sole claim."""
    root=Path(root)
    began=time.monotonic()
    result=dict(stage='local_setup',claim_requests=0)
    try:
        ledger=Path(os.environ.get('CORE_FAUCET_LEDGER',str(root/'funding-claim-ledger.json')))
        if ledger.exists():raise RuntimeError('Claim already attempted; preserve ledger, no resubmission')
        with owned_tor(root) as (port,negative,metadata):
            result['stage']='faucet_status'
            readiness, fund = select_faucet(port, allow_release_fallback and hosted_fallback_allowed())
            result.update(readiness)
            result.update(metadata)
            result['elapsed_seconds']=time.monotonic()-began
            (root/'faucet-readiness.json').write_text(json.dumps(result,indent=2)+'\n')
            def fund_ready(address):
                if not isinstance(address,str) or not re.fullmatch('utest1[a-z0-9]{40,505}',address):
                    raise ValueError('Only a testnet unified address may be funded')
                funded=fund(address,root,port,negative,post_by=post_by)
                funded.update(metadata)
                return funded
            yield result,fund_ready
    except Exception as error:
        if not result.get('passed'):
            exception_class = 'RuntimeError' if isinstance(error, PrimaryWalletUnhealthy) else type(error).__name__
            result.update(passed=False,exception_class=exception_class,elapsed_seconds=time.monotonic()-began)
            for key in ('http_status','server_code','bootstrap_percent'):
                if hasattr(error,key):result[key]=getattr(error,key)
            (root/'faucet-readiness.json').write_text(json.dumps(result,indent=2)+'\n')
            raise RuntimeError('Faucet readiness failed: '+exception_class) from None
        raise


def readiness(root):
    with ready_session(root, allow_release_fallback=False) as (result,_):return result


class FundingWindowExpired(TimeoutError):
    'A time check failed before reserving a claim in the ledger.'


def require_funding_window(post_by, expires=None, *, reserved=False):
    error = TimeoutError if reserved else FundingWindowExpired
    if post_by is not None and time.monotonic() >= post_by:
        raise error('Insufficient remaining time for funded acceptance')
    if expires is not None and time.time() >= expires:
        raise error('Faucet proof expired before the claim')


def claim(address,root,port,negative,*,post_by=None):
    require_funding_window(post_by)
    if not isinstance(address,str) or not re.fullmatch('utest1[a-z0-9]{40,505}',address):
        raise ValueError('Only a testnet unified address may be funded')
    began=time.monotonic()
    ledger=Path(os.environ.get('CORE_FAUCET_LEDGER',str(Path(root)/'funding-claim-ledger.json')))
    if ledger.exists():raise RuntimeError('Claim already attempted; preserve ledger, no resubmission')
    client=TorHTTPS(FAUCET,port)
    state=None
    owns_ledger=False
    def save():ledger.write_text(json.dumps(state,indent=2)+'\n')
    try:
        client.connect()
        status_readiness(client)
        status,raw=request(client,'GET','/api/challenge?address='+quote(address,safe=''))
        challenge=json.loads(raw)
        if status!=200 or challenge.get('ok') is not True:raise RuntimeError('Faucet challenge refused: '+sanitized_error(challenge)+'; no claim')
        if challenge.get('params')!=PARAMS or type(challenge.get('difficulty')) is not int or not 1<=challenge['difficulty']<=14:
            raise ValueError('Faucet work exceeds reviewed bounds')
        if not re.fullmatch('[0-9a-f]{32}',str(challenge.get('seed',''))) or not re.fullmatch('[0-9a-f]{64}',str(challenge.get('sig',''))):
            raise ValueError('Invalid signed challenge')
        now = time.time()
        expires = challenge.get('exp', 0)
        if type(expires) not in (int, float) or not now+200 <= expires <= now+905:
            raise ValueError('Challenge expiry')
        # This faucet binds its signature to the address, not IP or TLS session.
        # Close the challenge connection during CPU work; claim/poll share new TLS.
        client.close()
        require_funding_window(post_by, expires)
        proof=solve_work(challenge)
        require_funding_window(post_by, expires)
        nonce=proof.get('nonce','')
        if not re.fullmatch(r'\d{1,15}',nonce):raise ValueError('Invalid nonce')
        client=TorHTTPS(FAUCET,port);client.connect();pinned=client.sock
        if pinned is None:raise RuntimeError('Missing claim TLS connection; no claim')
        state=dict(provider='argon-testnet',status='request-starting',created_at=time.time(),claim_requests=1,
                   address_sha256=hashlib.sha256(address.encode()).hexdigest())
        require_funding_window(post_by, expires)
        with ledger.open('x') as stream:
            json.dump(state,stream);stream.flush();os.fsync(stream.fileno())
        owns_ledger=True
        payload=dict(address=address,pow={**{k:challenge[k] for k in ('seed','difficulty','exp','sig')},'nonce':nonce},**{'async':True})
        require_funding_window(post_by, expires, reserved=True)
        status,raw=request(client,'POST','/api/claim',payload)
        reply=json.loads(raw)
        if status!=202 or reply.get('ok') is not True or reply.get('pending') is not True:
            state.update(status='refused-or-unknown',http_status=status,server_error=sanitized_error(reply));save()
            raise RuntimeError('Faucet sole POST refused or uncertain: '+sanitized_error(reply)+'; no resubmission')
        claim_id=reply.get('id','')
        if not re.fullmatch('[0-9a-f]{16}',claim_id):raise RuntimeError('Unknown claim identity; no resubmission')
        state.update(status='pending',claim_id=claim_id);save()
        stop=time.monotonic()+330
        while time.monotonic()<stop:
            if client.sock is not pinned:raise RuntimeError('Claim TLS changed; preserve outcome, no resubmission')
            status,raw=request(client,'GET','/api/claim/'+claim_id)
            reply=json.loads(raw)
            if status!=200 or reply.get('ok') is not True:
                state.update(status='failed-or-unknown',http_status=status,server_error=sanitized_error(reply));save()
                raise RuntimeError('Claim failed or unknown: '+sanitized_error(reply)+'; no resubmission')
            if reply.get('pending') is True:time.sleep(2);continue
            txid=reply.get('txid','')
            if not re.fullmatch('[0-9a-f]{64}',str(txid)):raise RuntimeError('Claim lacks txid; no resubmission')
            if reply.get('amountZat')!=10000000:raise RuntimeError('Unexpected test funding amount')
            state.update(status='broadcast',txid=txid);save()
            return dict(provider='argon-testnet',txid=txid,claim_id=claim_id,claim_requests=1,
                tor_transport_verified=True,proxy_unavailable_failed_closed=negative,persistent_tor_connection=True,
                challenge_claim_same_tls=False,claim_poll_same_tls=True,challenge_ip_bound=False,
                route_evidence='Pinned owned Tor; unavailable-proxy negative; validated TLS; sole claim and status polling share TLS',
                source_blob='25e617b8f3f3010e1e5b2b17bc81b9661afadf16',
                source_url='https://github.com/anukulpandey/zcash-faucet/blob/main/server/server.js',
                proof_seconds=proof['seconds'],proof_workers=proof['workers'],seconds=time.monotonic()-began)
        raise TimeoutError('Claim pending; preserve ledger and never resubmit')
    except BaseException:
        if owns_ledger and state['status'] in ('request-starting','pending'):
            state['status']='outcome-uncertain';save()
        raise
    finally:client.close()


def retain_hosted_state(state, destination):
    """Keep only the validated testnet claim identity outside emulator scratch."""
    if not destination:
        return
    path = Path(destination)
    temporary = path.with_suffix('.tmp')
    receipt = dict(provider=state["provider"], status=state['status'], claim_requests=1,
                   source_sha=os.environ['ZEC_CORE_SOURCE'], version_code=os.environ['ZEC_CORE_VERSION'],
                   reservation=os.environ['ZEC_CORE_RESERVATION'], run_id=os.environ['GITHUB_RUN_ID'],
                   controller=os.environ['GITHUB_SHA'])
    for key in ('claim_id', 'txid', 'limit_reason', 'retry_after_seconds'):
        if key in state:
            receipt[key] = state[key]
    with temporary.open('w') as stream:
        json.dump(receipt, stream, indent=2)
        stream.write('\n')
        stream.flush()
        os.fsync(stream.fileno())
    os.replace(temporary, path)


def claim_valar(address, root, port, negative, *, post_by=None):
    return claim_hosted(address, root, port, negative, False, post_by)


def claim_fauzec(address, root, port, negative, *, post_by=None):
    return claim_hosted(address, root, port, negative, True, post_by)


def claim_hosted(address, root, port, negative, fauzec, post_by):
    host = FAUZEC_HOST if fauzec else VALAR_HOST
    provider = FAUZEC_PROVIDER if fauzec else VALAR_PROVIDER
    require_funding_window(post_by)
    if not hosted_fallback_allowed() or not negative:
        raise RuntimeError('Valar requires a reserved hosted release')
    if not isinstance(address, str) or not re.fullmatch('utest1[a-z0-9]{40,505}', address):
        raise ValueError('Only a testnet unified address may be funded')
    began = time.monotonic()
    ledger = Path(os.environ.get('CORE_FAUCET_LEDGER', str(Path(root) / 'funding-claim-ledger.json')))
    if ledger.exists():
        raise RuntimeError('Claim already attempted; preserve ledger, no resubmission')

    # Recheck both providers. A positive status did not establish NU8 payout compatibility.
    try:
        _, fund = check_release_status(port, post_by)
    except FundingWindowExpired:
        raise
    except Exception as error:
        reason = ('transport' if isinstance(error, (ConnectionError, TimeoutError, http.client.IncompleteRead))
                  else 'tls' if isinstance(error, ssl.SSLError) else 'response')
        raise RuntimeError(f'Hosted provider recheck failed ({reason}); no claim') from None
    if fund is not (claim_fauzec if fauzec else claim_valar):
        raise RuntimeError('Hosted fallback requires the reviewed provider; no claim')
    alternate_negative = verify_unavailable_proxy(host)
    if not alternate_negative:
        raise RuntimeError('Missing proxy negative check')
    state = dict(provider=provider, status='request-starting', created_at=time.time(), claim_requests=1,
                 address_sha256=hashlib.sha256(address.encode()).hexdigest())

    destination = os.environ.get('ZEC_CORE_FUNDING_FAILURE')

    def save():
        retain_hosted_state(state, destination)
        ledger.write_text(json.dumps(state, indent=2) + '\n')

    with closing(TorHTTPS(host, port)) as client:
        client.connect()
        pinned = client.sock
        if pinned is None:
            raise RuntimeError('Missing claim TLS connection; no claim')
        require_funding_window(post_by)
        with ledger.open('x') as stream:
            json.dump(state, stream)
            stream.flush()
            os.fsync(stream.fileno())
        retain_hosted_state(state, destination)
        try:
            require_funding_window(post_by, reserved=True)
            if fauzec:
                return submit_fauzec(client, pinned, address, state, save, began)
            status, raw = request(client, 'POST', '/api/claim', dict(address=address))
            if status == 429:
                # Diagnostic only. The protected reservation and uncertain outcome still stand.
                try:
                    refusal = json.loads(raw)
                except (ValueError, RecursionError):
                    refusal = None
                if isinstance(refusal, dict):
                    reason = refusal.get('error')
                    if reason in ('global_cap', 'ip_limit', 'address_cooldown', 'queue_full', 'too_many_attempts'):
                        state['limit_reason'] = reason
                    delay = refusal.get('retryAfterSeconds')
                    if type(delay) is int and 0 < delay <= 86400:
                        state['retry_after_seconds'] = delay
            if status != 202:
                raise RuntimeError(f'Valar sole claim HTTP {status}; no resubmission')
            reply = json.loads(raw)
            claim_id = reply.get('id') if isinstance(reply, dict) else None
            if not isinstance(claim_id, str) or not re.fullmatch('[0-9a-f]{32}', claim_id):
                raise RuntimeError('Valar claim identity unrecognized; no resubmission')
            state.update(status='pending', claim_id=claim_id)
            save()
            stop = time.monotonic() + 210
            while time.monotonic() < stop:
                if client.sock is not pinned:
                    raise RuntimeError('Valar claim TLS changed; preserve outcome, no resubmission')
                status, raw = request(client, 'GET', '/api/claim/' + claim_id)
                reply = json.loads(raw)
                if status != 200 or not isinstance(reply, dict) or reply.get('id') != claim_id:
                    raise RuntimeError('Valar claim status unbound; no resubmission')
                if reply.get('status') in ('queued', 'sending'):
                    time.sleep(3)
                    continue
                txid = reply.get('txid')
                if (reply.get('status') != 'sent' or reply.get('amount') != VALAR_PAYOUT
                        or not isinstance(txid, str) or not re.fullmatch('[0-9a-f]{64}', txid)):
                    raise RuntimeError('Valar claim failed, uncertain, or unexpected; no resubmission')
                state.update(status='broadcast', txid=txid)
                save()
                return dict(provider=VALAR_PROVIDER, txid=txid, claim_id=claim_id, claim_requests=1,
                            tor_transport_verified=True, proxy_unavailable_failed_closed=alternate_negative,
                            persistent_tor_connection=True, claim_poll_same_tls=True,
                            primary_rejection_run=PRIMARY_REJECTION_RUN, source_blob=VALAR_SOURCE,
                            source_url='https://github.com/valargroup/valar-testnet-faucet/blob/'
                                       + VALAR_SOURCE + '/internal/web/server.go',
                            seconds=time.monotonic() - began)
            raise TimeoutError('Valar claim pending; preserve ledger, no resubmission')
        except BaseException:
            if state['status'] in ('request-starting', 'pending'):
                state['status'] = 'outcome-uncertain'
                try:
                    save()
                except OSError:
                    # Keep the last confirmed sidecar and the original funding failure.
                    pass
            if fauzec:
                raise RuntimeError('Fauzec claim incomplete; preserve reservation, no resubmission') from None
            raise


def submit_fauzec(client, pinned, address, state, save, began):
    # A 202 may already have paid. Poll only this ID, never re-submit.
    status, raw = request(client, 'POST', '/api/v1/claim', dict(network='testnet', address=address))
    if status not in (200, 202):
        raise RuntimeError(f'Fauzec sole claim HTTP {status}; no resubmission')
    reply = json.loads(raw)
    identity = reply.get('request_id')
    if (not isinstance(identity, str) or not re.fullmatch('[A-Za-z0-9_-]{1,128}', identity)
            or reply.get('network') != 'testnet' or reply.get('state') == 'failed'
            or reply.get('outcome') in ('refused', 'failed')):
        raise RuntimeError('Unexpected Fauzec claim; no resubmission')
    # The lookup token reveals the address and memo. Never persist it.
    state.update(status='pending')
    save()
    stop = time.monotonic() + 210
    while time.monotonic() < stop:
        if client.sock is not pinned:
            raise RuntimeError('Fauzec claim connection closed; no resubmission')
        status, raw = request(client, 'GET', '/api/v1/status/testnet/' + identity)
        receipt = json.loads(raw)
        if (status != 200 or receipt.get('network') != 'testnet' or receipt.get('request_id') != identity
                or receipt.get('address') != address or receipt.get('address_kind') != 'unified'
                or receipt.get('privacy_policy') != 'full_privacy' or type(receipt.get('amount_zat')) is not int
                or receipt['amount_zat'] != DRIP_ZAT or receipt.get('outcome') in ('refused', 'failed')):
            raise RuntimeError('Unbound Fauzec status; no resubmission')
        if receipt.get('state') in ('pending', 'broadcasting'):
            time.sleep(3)
            continue
        txid = receipt.get('txid')
        height = receipt.get('confirmed_height')
        if (receipt.get('state') != 'confirmed' or not isinstance(txid, str)
                or not re.fullmatch('[0-9a-f]{64}', txid) or type(height) is not int or height < TESTNET_NU8):
            raise RuntimeError('Unconfirmed NU8 payout; no resubmission')
        state.update(status='broadcast', txid=txid)
        save()
        return dict(provider=FAUZEC_PROVIDER, txid=txid, claim_requests=1,
                    tor_transport_verified=True, proxy_unavailable_failed_closed=True,
                    persistent_tor_connection=True, claim_poll_same_tls=True, source_url=FAUZEC_API,
                    primary_rejection_run=PRIMARY_REJECTION_RUN, confirmed_height=height,
                    amount_zat=DRIP_ZAT, valar_reason='VALAR_GLOBAL_CAP', seconds=time.monotonic() - began)
    raise TimeoutError('Fauzec claim pending; preserve ledger, no resubmission')


def tor_binary(root):
    if os.name != 'nt':
        runtime = Path(os.environ['RUNNER_TEMP']) / 'zec-tor-runtime'
        tor = runtime / 'tor/tor'
        if not tor.is_file():
            raise RuntimeError('Prepare the authenticated Linux Tor runtime before acceptance')
        return tor, {'bundle_sha256': (runtime / 'upstream-sha256.txt').read_text().strip()}

    supplied_bundle=os.environ.get('CORE_FAUCET_TOR_BUNDLE')
    archive,total=bundle_archive(root,supplied_bundle)
    folder=root/'faucet-tor';folder.mkdir()
    expanded=0
    with tarfile.open(archive,'r:gz') as bundle:
        members=bundle.getmembers()
        if len(members)>2000:raise ValueError('Tor bundle member count exceeds budget')
        for member in members:
            parts=Path(member.name).parts
            if 'tor' not in parts:continue
            relative=Path(*parts[parts.index('tor'):])
            if len(relative.parts)!=2 or relative.suffix.lower() not in ('.exe','.dll'):continue
            if not member.isfile() or member.issym() or member.islnk():raise ValueError('Tor executable must be regular data')
            target=(folder/relative).resolve()
            if not target.is_relative_to(folder.resolve()):raise ValueError('Tor member escaped output')
            expanded+=member.size
            if expanded>128*1024*1024:raise ValueError('Tor executable expansion exceeds budget')
            target.parent.mkdir(exist_ok=True)
            with bundle.extractfile(member) as source,target.open('wb') as output:shutil.copyfileobj(source,output,1024*1024)
    if supplied_bundle is None:archive.unlink()
    return folder/'tor/tor.exe', dict(bundle_sha256=BUNDLE_SHA256,download_bytes=total,
        bundle_cache_hit=supplied_bundle is not None,expanded_bytes=expanded)


def tor_environment(tor):
    if os.name == 'nt':
        return None
    return dict(os.environ, LD_LIBRARY_PATH=str(tor.parent))


@contextmanager
def owned_tor(root):
    root=Path(root)
    proxy_unavailable_failed_closed=verify_unavailable_proxy()
    setup_started=time.monotonic()
    tor, metadata = tor_binary(root)
    flags = 0x08000000 if os.name == 'nt' else 0
    environment = tor_environment(tor)
    version=subprocess.check_output([str(tor),'--version'],text=True,timeout=10,creationflags=flags,
                                    env=environment).splitlines()[0]
    if os.name == 'nt' and 'Tor version 0.4.9.15' not in version:
        raise ValueError('Unexpected stable Tor binary version')
    torrc=root/'faucet-torrc'
    torrc.write_bytes(b'')
    setup_seconds=time.monotonic()-setup_started
    bootstrap_started=time.monotonic()
    progress=0
    # Retry only a stuck bootstrap, while the caller has no proxy and cannot
    # issue a request. A fresh private directory avoids reusing stuck guards.
    for attempt in (1, 2):
        with socket.socket() as listener:
            listener.bind(('127.0.0.1',0));port=listener.getsockname()[1]
        console=root/f'faucet-tor-{attempt}.log'
        with console.open('wb') as console_stream:
            process=subprocess.Popen([str(tor),'-f',str(torrc),'--ClientOnly','1',
                                      '--DataDirectory',str(root/f'faucet-tor-data-{attempt}'),
                                      '--SocksPort','127.0.0.1:'+str(port),'--AvoidDiskWrites','1',
                                      '--Log','notice stdout'], stdout=console_stream,
                                     stderr=subprocess.STDOUT,creationflags=flags,env=environment)
            try:
                deadline=time.monotonic()+90
                while time.monotonic()<deadline:
                    if process.poll() is not None:
                        raise RuntimeError('Task Tor exited before bootstrap')
                    if console.stat().st_size>131072:
                        raise RuntimeError('Task Tor log exceeded bound')
                    percentages=re.findall(r'\bBootstrapped (\d{1,3})%', console.read_text(errors='replace'))
                    progress=int(percentages[-1]) if percentages else 0
                    if progress==100:
                        metadata.update(setup_seconds=setup_seconds,bootstrap_seconds=time.monotonic()-bootstrap_started,
                                        tor_start_attempts=attempt,tor_binary_sha256=hashlib.sha256(tor.read_bytes()).hexdigest(),
                                        tor_version=version)
                        yield port,proxy_unavailable_failed_closed,metadata
                        return
                    time.sleep(.5)
            finally:
                process.terminate()
                try:process.wait(timeout=10)
                except subprocess.TimeoutExpired:process.kill();process.wait(timeout=10)
                if process.poll() is None:raise RuntimeError('Task Tor did not exit')
    error=TimeoutError('Task Tor bootstrap timed out before any faucet request')
    error.bootstrap_percent=progress
    raise error


def fund(address,root):
    if not isinstance(address,str) or not re.fullmatch('utest1[a-z0-9]{40,505}',address):
        raise ValueError('Only a testnet unified address may be funded')
    root=Path(root)
    ledger=Path(os.environ.get('CORE_FAUCET_LEDGER',str(root/'funding-claim-ledger.json')))
    if ledger.exists():raise RuntimeError('Claim already attempted; preserve ledger, no resubmission')
    began=time.monotonic()
    with owned_tor(root) as (port,negative,metadata):
        result=claim(address,root,port,negative)
        result.update(metadata,seconds=time.monotonic()-began)
        return result
