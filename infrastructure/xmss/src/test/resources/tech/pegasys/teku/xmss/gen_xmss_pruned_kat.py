"""
Writes xmss_pruned_kat.json, a key and signature as the consensus-specs test helpers make them,
next to this file. XmssTest builds the same key and expects the same bytes.

Run it with a Python environment that has the consensus-specs package installed, and pass the
package's release or commit:

    python gen_xmss_pruned_kat.py <spec release>
"""

import json
import sys
from pathlib import Path

from eth_consensus_specs.utils import xmss

SEED = bytes.fromhex("07" * 32)
LEAF_INDEX = 5
# A signing root padded to 40 bytes, as compute_signing_root pads it
MESSAGE = bytes(range(32, 64)) + bytes(8)


def main():
    xmss.xmss_active = True
    kat = {
        "spec_version": sys.argv[1],
        "seed": SEED.hex(),
        # The spec's test keys are pruned to their first leaves
        "first_leaf_index": 0,
        "last_leaf_index": xmss.TEST_KEY_LEAVES - 1,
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
