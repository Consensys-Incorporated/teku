# Post-quantum Teku

Izar is the fork after Heze. It replaces BLS with leanXMSS signatures and a VRF for RANDAO, and it drops signature aggregation: only an attesting set votes, a *core* that counts for finality and fork choice and a small *orbit* that is drawn again each epoch.

The milestone, the config keys and the fork epoch flag are named after Izar. Java classes and most other flags still say `Pq`, from before the fork had a name.

| Page | What it has |
|---|---|
| This page | what is true now |
| [runbook.md](runbook.md) | running a node or a network, keys and leaves, the Beacon API, telemetry, other clients |
| [log.md](log.md) | what was done and tested, by devnet, newest first |
| [../../eth-reference-tests/PQ.md](../../eth-reference-tests/PQ.md) | the reference tests |
| [interop/](interop/) | the script that runs Teku with another client in Docker |
| [history/](history/) | the finished work plan and the old Kurtosis patches, not updated |

## Now (2026-12-31)

Branch `orb-devnet-2`, for [orb-devnet-2](https://notes.ethereum.org/@ethpandaops/orb-devnet-2), which starts at Izar. Its image is `ethpandaops/teku:orb-devnet-2`. The branches before it were `pq-fast-yolo` (also `orb-devnet-0`) and `orb-devnet-1`. None of this is on `master`.

| What | Version |
|---|---|
| consensus-specs | `3da78e0f`: v1.7.5 and the Orbit measurements |
| Reference tests, spec references | v1.7.5 |
| Key derivation | ERC-8517 at `7bfb4399` |
| Keystores and key caches | ERC-8519 at `6604c3ba` |
| Crypto | `org.ethereum:eth-xmss-vrf` 0.7.0 |
| Telemetry | pq-measurement-spec at `fbd01887` |

Teku's mainnet config and preset have the devnet's measurement values, not the spec's: a core that grows from 4,096 to 19,456 validators and starts again, and up to 1,600 attestation signatures in a block.

## What works

- A network that starts at Izar, and the upgrade from Heze. All of v1.7.5's reference tests that Teku runs pass.
- Beacon node and validator client in one process, with keys from ERC-8519 keystores, a mnemonic or BLS keys.
- Checkpoint sync, restarts, and a validator directory that lost its leaf counters.
- Finality together with Prysm and Lighthouse on this branch, with Lodestar before the branch's new key format, and with Silver and Nimbus on `orb-devnet-1`.
- Reading the chain over the Beacon API, and the telemetry profiles `cl`, `cl-ptc`, `cl-attestation` and `orbit`.

## What does not

Teku refuses the first three at startup.

- A validator client in a process of its own, so no block production over REST either.
- External signers.
- Fast confirmation: Izar changes the rule, and Teku has not implemented that.
- Generating keys, and bids from the Builder API.
- Checkpoint sync from a state whose latest block is from before Izar. Teku refuses to start and says so (issue 12084).

Not tested: an execution client with the EIP-8394 deposit contract, and a live network with a core above 6,000 validators.

## Gaps at the upgrade from Heze

These don't matter on a network that starts at Izar, as orb-devnet-2 does.

- **Needs registrations.** Validators must have registered an XMSS key in a block that is final in the justified checkpoint's own state, or the upgraded state has no active validator and the chain stops.
- **Backfill** from a checkpoint after the upgrade fails at blocks and envelopes from before it: they are checked against BLS keys that an Izar state no longer has.
- **Subnets.** Gossip scoring and the ENR's `syncnets` follow the genesis fork, so after the upgrade the one attestation subnet is weighted as one of 64, and sync committee subnets are still advertised.
- **Beacon API.** The proposer slashing endpoints only take the genesis fork's type.
- **Validator client.** A validator with a BLS keystore builds XMSS keys it never uses.
- **Performance tracking** does not report attestations for the last epoch before Izar.

## Gaps on every Izar network

- **Doppelganger detection** looks validators up by BLS key only, so it finds none in Izar and never warns.
- **Builders by key.** `/eth/v1/beacon/states/{state_id}/builders` with a builder's key fails with a 500 once the state has a builder. An index works.
