"""Fetch three pinned public transactions from NU8 activation. Never log transaction data."""
import hashlib
import json
from pathlib import Path
from urllib.request import urlopen

FIXTURES = {
    5: ('5c9ec1f97bf3942d1890178b709854c4e084c349d9f5def08b525e39ea93215d',
        '452c1748226cc49829bb9e8b38971391ee2621b61a09be84450b308eaffbc415'),
    6: ('a34de2637740c0a9b4d69f665a617e65cf0d0b08b7190d02fe8506a403529954',
        'dae46892109c0319b3a487123d45cc3b0e9bd037a3b12bf3ca31dd0af502cdce'),
    7: ('83f66776cfa231520328e554f860648cc35b5fd8887a9dd87538803c9cc55024',
        '1e8d4a6f347404c0afd180d2c87a1e1831420580c887d9bf63b5c357d8e25ee6'),
}


def fetch(version, txid, digest):
    with urlopen('https://api.blockchair.com/zcash/raw/transaction/' + txid, timeout=30) as response:
        body = json.loads(response.read(2_000_000))
    raw = bytes.fromhex(body['data'][txid]['raw_transaction'])
    if raw[0] != version or hashlib.sha256(raw).hexdigest() != digest:
        raise ValueError('Unexpected public fixture')
    return raw


if __name__ == '__main__':
    root = Path(__file__).parent / 'mainnet-observation/assets'
    root.mkdir(exist_ok=True)
    for version, (txid, digest) in FIXTURES.items():
        (root / f'nu8-{version}').write_bytes(fetch(version, txid, digest))
        (root / f'nu8-{version}.id').write_text(txid, encoding='ascii')
