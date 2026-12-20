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
                    result.update(core.fauzec_config(data))
                elif path.endswith('/faucet-status'):
                    result.update(core.fauzec_wallet(data))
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
