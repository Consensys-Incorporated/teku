"""
Writes xmss_pruned_kat.json, a key and signature as the consensus-specs test helpers make them,
next to this file. XmssTest builds the same key and expects the same bytes.

Run it with a Python environment that has the consensus-specs package installed at the commit
docs/pq-fast/pq-fast-plan.md pins, and pass that commit:

    python gen_xmss_pruned_kat.py <spec commit>
"""

import json
import sys
from pathlib import Path

from eth_consensus_specs.utils import xmss

SEED = bytes.fromhex("07" * 32)
FIRST_LEAF = xmss.TEST_KEY_FIRST_LEAF
LAST_LEAF = xmss.TEST_KEY_FIRST_LEAF + xmss.TEST_KEY_LEAVES - 1
LEAF_INDEX = FIRST_LEAF + 5
# A signing root padded to 40 bytes, as compute_signing_root pads it
MESSAGE = bytes(range(32, 64)) + bytes(8)


def main():
    xmss.xmss_active = True
    kat = {
        "spec_commit": sys.argv[1],
        "seed": SEED.hex(),
        # The spec's test keys are pruned to these leaves
        "first_leaf_index": FIRST_LEAF,
        "last_leaf_index": LAST_LEAF,
        "leaf_index": LEAF_INDEX,
        "message": MESSAGE.hex(),
        "pubkey": bytes(xmss.SkToPk(SEED)).hex(),
        "signature": bytes(xmss.Sign(SEED, LEAF_INDEX, MESSAGE)).hex(),
    }
    with open(Path(__file__).with_name("xmss_pruned_kat.json"), "w") as file:
        json.dump(kat, file, indent=2)
        file.write("\n")


if __name__ == "__main__":
    main()
