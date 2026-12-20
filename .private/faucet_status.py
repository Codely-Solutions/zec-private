"""Public discovery only. No wallet, claim or provider selection."""
from contextlib import closing
import json
import core_faucet as core


class Discovery(core.TorHTTPS):
    hosts = ('fauzec.com', 'zcashfaucet.jinolabs.xyz')
    routes = (
        ('fauzec.com', '/api/v1/network'),
        ('fauzec.com', '/api/v1/faucet-status'),
        ('zcashfaucet.jinolabs.xyz', '/api/status'),
    )

    def request(self, method, url, body=None, headers=None, **kwargs):
        if method != 'GET' or body is not None or (self.host, url) not in self.routes:
            raise ValueError('Public status GET only')
        super().request(method, url, headers=headers or {})


def observations(port):
    try:
        with closing(core.TorHTTPS(core.VALAR_HOST, port)) as client:
            core.valar_readiness(client)
        valar = 'available'
    except Exception as error:
        code = getattr(error, 'server_code', None)
        valar = code if code in ('VALAR_GLOBAL_CAP', 'VALAR_CAP_UNKNOWN') else 'unavailable'
    yield dict(provider='Valar', capacity=valar)
    for host, path in Discovery.routes:
        result = dict(host=host, path=path)
        try:
            with closing(Discovery(host, port)) as client:
                status, raw = core.request(client, 'GET', path)
            result['http'] = status
            if status == 200:
                data = json.loads(raw)
                if path.endswith('/network'):
                    result.update(testnet=data.get('network') == 'testnet',
                                  no_challenge=data.get('captcha_mode') in ('off', 'none', 'disabled'),
                                  one_taz=data.get('drip_zat') == 100000000)
                elif path.endswith('/faucet-status'):
                    view = data['view']
                    amount = data['balance']['spendable_zat']
                    result.update(caught_up=view.get('lag_blocks') == 0,
                                  unblocked=view.get('parked') is False and not view.get('blocked_reason'),
                                  funded=type(amount) is int and amount >= 100000000)
                else:
                    result.update(can_build=data['node'].get('canBuildTx') is True)
        except Exception:
            result['unverified'] = True
        yield result


def primary_status(port):
    try:
        with closing(core.TorHTTPS(core.FAUCET, port)) as client:
            return core.status_readiness(client)
    except Exception:
        raise RuntimeError('Primary status unavailable or invalid') from None
