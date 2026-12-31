"""Writes the validators' ERC-8519 keystores, passwords and caches, from ERC-8517's and ERC-8519's
texts and eth-xmss-vrf only, so that no client's own code is behind them.

Usage: keystores.py <mnemonic file> <chain ID> <first account> <end account> <XMSS log lifetime>
           <VRF log lifetime> <output directory>
Needs: pip install eth-xmss-vrf==0.7.0 cryptography
"""

import hashlib, hmac, json, os, sys, uuid
from concurrent.futures import ProcessPoolExecutor

from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
from eth_xmss_vrf import VrfSecretKey, XmssSecretKey

PASSWORD = "orb-devnet"
# Far fewer than a real keystore needs, so that a client loads thousands of them in seconds
ROUNDS = 2**14


def hmac512(key, data):
    return hmac.new(key, data, hashlib.sha512).digest()


def account_seed(mnemonic, path):
    seed = hashlib.pbkdf2_hmac("sha512", mnemonic.encode(), b"mnemonic", 2048)
    node = hmac512(b"Ethereum PQ seed", seed)
    for index in path:
        node = hmac512(node[32:], b"\0" + node[:32] + (index + 2**31).to_bytes(4, "big"))
    return node[:32]


def expand(prk, info):
    return hmac.new(prk, info + b"\1", hashlib.sha256).digest()


def write(job):
    mnemonic, chain_id, account, leaves, slots, out = job
    seed = account_seed(mnemonic, (5326, 3600, chain_id, 0, account, 0))
    xmss = XmssSecretKey.from_seed(expand(seed, b"leanXMSS key"), leaves, threads=1)
    vrf = VrfSecretKey.from_seed(expand(seed, b"VRF key"), 0, 2**slots - 1, threads=1)
    salt, iv = os.urandom(32), os.urandom(16)
    key = hashlib.pbkdf2_hmac("sha256", PASSWORD.encode(), salt, ROUNDS, 64)
    cipher = Cipher(algorithms.AES(key[:32]), modes.CTR(iv)).encryptor()
    message = cipher.update(seed) + cipher.finalize()
    numbers = b"".join(n.to_bytes(4, "big") for n in (chain_id, 0, leaves, slots))
    checksum = hashlib.sha256(
        key[32:] + iv + message + xmss.public_key + vrf.public_key + numbers).hexdigest()
    keystore = {
        "crypto": {
            "kdf": {
                "function": "pbkdf2",
                "params": {"dklen": 64, "c": ROUNDS, "prf": "hmac-sha256", "salt": salt.hex()},
                "message": "",
            },
            "checksum": {"function": "sha256", "params": {}, "message": checksum},
            "cipher": {
                "function": "aes-256-ctr", "params": {"iv": iv.hex()}, "message": message.hex()},
        },
        "scheme": "leanxmss",
        "chain_id": chain_id,
        "role": 0,
        "xmss_log_lifetime": leaves,
        "vrf_log_lifetime": slots,
        "pubkey": xmss.public_key.hex(),
        "vrf_root": vrf.public_key.hex(),
        "path": f"m/5326/3600/{chain_id}/0/{account}/0",
        "uuid": str(uuid.uuid4()),
        "version": 5,
    }
    name = "0x" + xmss.public_key.hex()
    with open(f"{out}/keys/{name}.json", "w") as f:
        json.dump(keystore, f, indent=2)
    with open(f"{out}/secrets/{name}.txt", "w") as f:
        f.write(PASSWORD)
    # The library writes the ERC's endpoints and nodes, at the ERC's default levels
    for extension, level, cache in (
        ("xmsscache", 13, xmss.cache_to_bytes()),
        ("vrfcache", (slots + 1) // 2, vrf.cache_to_bytes()),
    ):
        with open(f"{out}/keys/{name}.{extension}", "wb") as f:
            f.write(bytes((1, level)) + cache)


if __name__ == "__main__":
    mnemonic = open(sys.argv[1]).read().strip()
    chain_id, first, end, leaves, slots = (int(a) for a in sys.argv[2:7])
    out = sys.argv[7]
    for directory in ("keys", "secrets"):
        os.makedirs(f"{out}/{directory}", exist_ok=True)
        # An earlier run's can be of other accounts
        for file in os.scandir(f"{out}/{directory}"):
            os.remove(file)
    with ProcessPoolExecutor() as pool:
        jobs = [(mnemonic, chain_id, a, leaves, slots, out) for a in range(first, end)]
        list(pool.map(write, jobs))
