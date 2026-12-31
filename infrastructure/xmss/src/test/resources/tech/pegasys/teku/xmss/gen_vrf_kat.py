"""
Writes vrf_kat.json, the VRF known answers that VrfTreeTest checks against, next to this file.

Run it with a Python environment that has the consensus-specs package installed at the commit
vrf_kat.json names, where the fork is still called pq, and pass that commit:

    python gen_vrf_kat.py <spec commit> [--full-tree]

--full-tree adds the root of one full tree, hashed with the spec's rules on every core: 2^33
SHAKE256 calls, a few minutes on 14 cores.
"""

import json
import sys
from hashlib import shake_256
from multiprocessing import Pool, cpu_count
from pathlib import Path

from eth_consensus_specs.pq import minimal as spec
from eth_consensus_specs.test.helpers import keys

VALIDATOR_INDEX = 3
HELPER_SLOT = 9
SEED = bytes.fromhex("07" * 32)
# A slot near each end of the tree
DERIVED_SLOTS = [5, 2 ** int(spec.VRF_TREE_DEPTH) - 1]
# compute_vrf_node hashes 2**height leaves, so only the lowest siblings are affordable
DERIVED_HEIGHTS = 6

SECRET_DOMAIN = bytes(spec.VRF_SECRET_DOMAIN)
LEAF_DOMAIN = bytes(spec.VRF_LEAF_DOMAIN)
BATCH_SIZE = int(spec.VRF_SECRET_BATCH_SIZE)
BATCH_HEIGHT = BATCH_SIZE.bit_length() - 1
DEPTH = int(spec.VRF_TREE_DEPTH)
# The full tree is hashed as 2**SPLIT_HEIGHT subtrees, one task each
SPLIT_HEIGHT = 8


def to_hex(value):
    return "0x" + bytes(value).hex()


def derived(slot):
    seed = spec.Bytes32(SEED)
    return {
        "slot": slot,
        "secret": to_hex(spec.compute_vrf_secret(seed, spec.Uint64(slot))),
        "siblings": [
            to_hex(
                spec.compute_vrf_node(seed, spec.Uint64(height), spec.Uint64((slot >> height) ^ 1))
            )
            for height in range(DERIVED_HEIGHTS)
        ],
    }


def shake256(data):
    return shake_256(data).digest(40)


def parents(nodes):
    return [shake256(nodes[i] + nodes[i + 1]) for i in range(0, len(nodes), 2)]


def batch_node(seed, batch):
    """compute_vrf_node at the height of a batch of secrets, from one SHAKE256 stream."""
    secrets = shake_256(SECRET_DOMAIN + seed + batch.to_bytes(8, "little")).digest(40 * BATCH_SIZE)
    first = batch * BATCH_SIZE
    nodes = [
        shake256(LEAF_DOMAIN + secrets[40 * i : 40 * i + 40] + (first + i).to_bytes(8, "little"))
        for i in range(BATCH_SIZE)
    ]
    while len(nodes) > 1:
        nodes = parents(nodes)
    return nodes[0]


def node(seed, height, index):
    """compute_vrf_node for heights from a batch up, without its recursion."""
    nodes = [
        batch_node(seed, batch)
        for batch in range(index << (height - BATCH_HEIGHT), (index + 1) << (height - BATCH_HEIGHT))
    ]
    while len(nodes) > 1:
        nodes = parents(nodes)
    return nodes[0]


def subtree(index):
    return node(SEED, DEPTH - SPLIT_HEIGHT, index)


def full_tree_root():
    # The form used here against the spec's own function, where that is affordable
    for height, index in ((BATCH_HEIGHT, 0), (BATCH_HEIGHT, 3), (BATCH_HEIGHT + 2, 1)):
        expected = spec.compute_vrf_node(spec.Bytes32(SEED), spec.Uint64(height), spec.Uint64(index))
        assert node(SEED, height, index) == bytes(expected), (height, index)
    with Pool(cpu_count()) as pool:
        nodes = pool.map(subtree, range(2**SPLIT_HEIGHT))
    while len(nodes) > 1:
        nodes = parents(nodes)
    return nodes[0]


def main():
    kat = {
        "spec_commit": sys.argv[1],
        # The placeholder tree of the spec's test helpers, which passes is_valid_vrf_proof
        "helper_tree": {
            "root": to_hex(keys.get_vrf_root(VALIDATOR_INDEX)),
            "slot": HELPER_SLOT,
            "proof": [to_hex(part) for part in keys.get_vrf_proof(VALIDATOR_INDEX, HELPER_SLOT)],
        },
        # The secret of a slot and the lowest siblings of its leaf, as the spec derives them
        "derived": {
            "seed": to_hex(SEED),
            "slots": [derived(slot) for slot in DERIVED_SLOTS],
        },
    }
    if "--full-tree" in sys.argv[2:]:
        # compute_vrf_root of the same seed
        kat["full_tree"] = {"seed": to_hex(SEED), "root": to_hex(full_tree_root())}
    with open(Path(__file__).with_name("vrf_kat.json"), "w") as file:
        json.dump(kat, file, indent=2)
        file.write("\n")


if __name__ == "__main__":
    main()
