# Running a PQ network with Teku

How to run Teku on a network with Izar, the post-quantum fork, from branch `orb-devnet-2`. [README.md](README.md) says what works and what doesn't. This page calls such a network a PQ network, as most flags do.

The networks below start at Izar: every fork epoch, `IZAR_FORK_EPOCH` included, is 0. An upgrade from Heze works too, with the gaps the README lists.

## Build

```bash
./gradlew installDist     # build/install/teku/bin/teku
./gradlew localDocker     # local/teku:develop, for Kurtosis and interop/run.sh
```

## What a PQ node refuses

A node refuses to start when its network has Izar and any of these holds:

- fast confirmation is on;
- the validator client is in another process: it must run with the beacon node (`teku`, not `teku vc`);
- validators use an external signer;
- the initial state was upgraded to Izar after its latest block. Take a later finalized state.

A node on a network that starts at Izar does not start the light client server, the sync committee pools, eth1 deposit tracking, or the voluntary exit and BLS change pools. A validator exits with an execution layer request, not a signed voluntary exit.

## One node

Interop mode builds the PQ genesis itself. Every Teku node given the same genesis time and validator count builds the same state.

```bash
GT=$(( $(date +%s) + 60 ))
build/install/teku/bin/teku \
  --network=minimal --Xnetwork-izar-fork-epoch=0 \
  --Xinterop-enabled=true --Xinterop-genesis-time=$GT --Xinterop-number-of-validators=64 \
  --Xinterop-owned-validator-start-index=0 --Xinterop-owned-validator-count=64 \
  --ee-endpoint=unsafe-test-stub:blobs=0 \
  --p2p-port=19401 --p2p-discovery-enabled=false --Xstartup-target-peer-count=0 \
  --data-path=/path/to/node-a \
  --validators-proposer-default-fee-recipient=0x0000000000000000000000000000000000000001 \
  --rest-api-enabled=true --rest-api-port=15061
```

- `--Xnetwork-izar-fork-epoch=0` sets Izar at epoch 0. Teku sets every earlier fork to 0 with it.
- `unsafe-test-stub` is Teku's built-in execution layer stub. Without `:blobs=0` it adds blobs to every payload, and building them takes over a second per block. That makes blocks late on a laptop.
- On minimal, a slot is 6 seconds and an epoch is 8 slots. With every validator online, epoch 2 is finalized by epoch 4, about 4 minutes after genesis.
- Before genesis the validator client builds each validator's XMSS key and VRF tree. That takes about 10 seconds for 64 validators on 14 cores, all of them busy.

`PqSingleNodeTest` (`teku/src/integration-test`) does the same, then restarts the node.

## Two nodes

Give each node half the validators and point the second at the first. Neither node can justify alone, so finality shows they gossip blocks, payloads and attestations to each other.

```bash
# Node A: validators 0-31, as above but with
  --Xinterop-owned-validator-start-index=0 --Xinterop-owned-validator-count=32 \
  --p2p-port=19401 --p2p-quic-port=19411 --rest-api-port=15061 --data-path=/path/to/node-a
# Node B: validators 32-63, dialling A
  --Xinterop-owned-validator-start-index=32 --Xinterop-owned-validator-count=32 \
  --p2p-port=19402 --p2p-quic-port=19412 --rest-api-port=15062 --data-path=/path/to/node-b \
  --p2p-static-peers=/ip4/127.0.0.1/tcp/19401/p2p/<A's peer id>
```

A's peer id is in its log ("Listening for connections on: …/p2p/<id>") and at `/eth/v1/node/identity`. Both nodes must have the same genesis time. QUIC is on by default, at port 9001, so nodes on one machine need a `--p2p-quic-port` each. `PqTwoNodesTest` does this.

## Checkpoint sync

A PQ node starts from a finalized state as on any network: `--checkpoint-sync-url=<a beacon node's API or checkpointz>`, or `--initial-state=<file or URL>`.

- It checks the state against PQ's weak subjectivity period, which counts the core's stake, and backfills the blocks before it, checking each one's XMSS signature.
- `PqTwoNodesTest`, once its two nodes finalize, starts a third from node A's finalized state through A's Beacon API (`--checkpoint-sync-url=http://127.0.0.1:<A's REST port>`).

To resync a node, delete `<data-path>/beacon` only. `<data-path>/validator` holds the leaf counters and slashing protection, and a key whose counter is gone skips at least 64 leaves ("Leaf counters" below).

## A network from a written genesis

Nodes that do not build the genesis themselves, as under Kurtosis, load one that Teku writes. Take Teku's `minimal.yaml` and set every `*_FORK_EPOCH`, `IZAR_FORK_EPOCH` included, to 0, then:

```bash
sed -E 's/^([A-Z0-9]+_FORK_EPOCH):.*/\1: 0/' <Teku>/ethereum/spec/src/main/resources/tech/pegasys/teku/spec/config/configs/minimal.yaml > config.yaml
GT=$(( $(date +%s) + 120 ))
build/install/teku/bin/teku genesis mock --network=config.yaml \
  --genesis-time=$GT --validator-count=64 --output-file=genesis.ssz
```

It takes about 11 seconds for 64 validators, most of it building their XMSS keys and VRF trees. The genesis validators root is bytes 8 to 40 of the file:

```bash
printf '0x%s\n' $(od -An -tx1 -j8 -N32 genesis.ssz | tr -d ' \n')
```

Each node loads it and signs for its share of the interop validators:

```bash
build/install/teku/bin/teku --network=config.yaml --genesis-state=genesis.ssz \
  --Xinterop-enabled=true \
  --Xinterop-owned-validator-start-index=0 --Xinterop-owned-validator-count=32 \
  --ee-endpoint=unsafe-test-stub:blobs=0 ...
```

With `--genesis-state`, interop mode builds no genesis: it only gives the validator client the interop keys, in place of any `--validator-keys`.

With a real execution client, and with other clients, `genesis mock` takes three more options:

- `--Xexecution-block-hash` and `--Xexecution-gas-limit`: the execution genesis block's hash and gas limit, for the genesis bid. Without them the bid names a mock block that no execution client has.
- `--Xpq-mnemonic-file`: the validators' PQ keys come from an ERC-8517 mnemonic (validator i is account i of generation 0, chain id `DEPOSIT_CHAIN_ID`), as Prysm and Lodestar take them. Give the nodes `--Xinterop-pq-mnemonic-file` with the same file.

## Keys and leaves

A validator on a PQ network has an XMSS key and a VRF tree. Their seeds come from one of these:

- its ERC-8519 keystore (below), as on the devnets;
- with `--Xinterop-pq-mnemonic-file`, for interop validators: an ERC-8517 mnemonic, at `m/5326/3600/<chain id>/0/<account>/0`;
- otherwise its BLS secret key: `sha256("leanxmss-seed" ‖ sk)` and `sha256("vrf-seed" ‖ sk)`. Only Teku's own test networks use this.

A keystore names the leaves and slots its keys are built over. For the other two, `--xmss-leaves` (by default `0:65535`) and `--vrf-slots` (by default `0:1048575`) do. Both take `first:last`, both included, or `full`. The leaves are always `0` to `2^n − 1`, the only keys `eth-xmss-vrf` builds; Teku refuses other ranges, such as `16:65535`. The slots can be any range. The genesis must hold the keys and VRF roots of those same ranges: a pruned key's public key and a pruned tree's root depend on the range. Teku's interop genesis and `teku genesis mock` use the same flags. A key of 2^16 leaves takes about 2.3 s of CPU time to build and one of 2^20 leaves about 37 s (Apple M-series), spread over every core: 0.2 s and 2.8 s on 14 of them. The validator client builds one at a time and caches each. The library has no setting for fewer cores, so a node that is still building keys has little CPU left for anything else.

### ERC-8519 keystores

For a genesis built by eth-beacon-genesis (ethereum-package, egg), give `--validator-keys` the network's ERC-8519 keystores, without interop mode: `--validator-keys=<dir>/teku-keys:<dir>/teku-secrets`, which hold `0x<XMSS key>.json` and `0x<XMSS key>.txt`. Teku recognises a keystore of version 5 and scheme `leanxmss` in the same directories as EIP-2335 keystores:

- it decrypts the ERC-8517 account seed and expands it into the XMSS and VRF seeds, as Prysm and Lodestar do;
- it refuses to start if the seed doesn't give the keystore's `pubkey` and `vrf_root`, or if the keystore is of another chain or a builder's;
- it refuses a pruned key (fewer than 2^32 leaves or slots) on mainnet, Gnosis, LUKSO, Sepolia, Hoodi, Holesky and Chiado, by chain ID. Other networks, such as devnets, may have them;
- the validator has no BLS key, and duties never need one on PQ. Teku keeps the validator under a placeholder BLS key derived from its XMSS key, which the log line `Loading PQ validator 0x<XMSS key> from the ERC-8519 keystore` names. The key manager API, slashing protection export and `pq-keys/<BLS key>.xmss-cache` use the placeholder;
- the node refuses to start with such a keystore unless the network has Izar.

This is ERC-8519 at `6604c3ba`. Its checksum also covers the keystore's public fields, so keystores written before it are refused and have to be generated again.

Put each key's caches next to its keystore, as `0x<XMSS key>.xmsscache` and `0x<XMSS key>.vrfcache`, and Teku builds nothing. They are checked against the keystore's `pubkey` and `vrf_root`. One that is damaged or of another key is ignored with a warning.

Building 2^20-leaf keys on a first start takes hours for a node of 1,000 validators: orb-devnet-0's Teku nodes took 1 to 3 hours. Without cache files next to the keystores, give Teku the network's published key caches, with the hidden `--xmss-cache-url=<URL or path>` (also `--Xvalidators-pq-xmss-cache-url`), which ethereum-package calls `xmss_cache_url`:

- the file holds one leanXMSS cache per account of the keys' mnemonic, in account order, each an ERC-8519 cache file of the key's size (2,570 bytes for 2^20 leaves: 10 bytes, then 20 per 8,192 leaves);
- a keystore's `path` (`m/5326/3600/<chain id>/0/<account>/0`) names its account, and Teku reads that record by an HTTP range request for its block of 64 accounts, which keys loading in parallel share (about 1.4 s a block from `pq-keys.ethpandaops.io`), or from a local file;
- a record only loads for the keystore's seed, `pubkey` and leaves, so the file needn't be trusted. When a record can't be read or isn't the key's, Teku builds the key instead and warns once (the rest at debug);
- a key loaded from the file is saved to `pq-keys/<BLS key>.xmss-cache` as a built one is, so later starts don't fetch it again. Keys without an ERC-8519 keystore account are always built.

The log line `leanXMSS keys loaded so far: … from the caches next to their keystores, … from the local cache, … from the published caches, … built from their seeds` shows whether the caches were used. It is in the log file (`<data-path>/logs/teku.log`), not on the console, once all keys have loaded, and when duties start before that.

On a PQ network, duties wait up to a minute for all keys, then start with the validators loaded so far. The others start within an epoch of loading. The key manager API and a configuration reload (SIGHUP) wait for every key. So do duties when doppelganger detection is on. A key that fails to load still stops Teku, even after duties have started.

Teku has no FOCIL (EIP-7805), which is declined for Hegotá, and ignores its keys in a network config.

Each XMSS signature uses a new leaf, starting one past the first leaf of the key's range, which signs the EIP-8483 proof of possession. The validator data directory holds:

- `slashprotection/<XMSS key>.xmss-leaf-counter`: the next leaf, `next_leaf_index: N`. It is written and synced before each signature.
- `slashprotection/xmss-leaf-counters.lock`: locked while a node uses the counters. A second node with the same directory refuses to start.
- `pq-keys/<BLS key>.xmss-cache`: the XMSS key's cache, rebuilt when missing, over other leaves or written by `eth-xmss-vrf` before 0.7.0. A key over other leaves is another key, with its own leaf counter.
- `pq-keys/<BLS key>.vrf-cache`: the VRF tree's cache (its slots, root and tree), derived again when missing, damaged, of another seed or over other slots than `--vrf-slots`. Deriving a tree over 2^20 slots takes about a quarter of a second, about a minute at every start for 1,000 validators without it.

With 64 validators on minimal, a validator used about 1.6 leaves an epoch (an attestation, and a share of the PTC messages, proposals, envelopes and preferences), so a key of 2^16 leaves lasts about 40,000 epochs: 22 days on minimal. One of 2^20 leaves lasts 16 times as long.

### Leaf counters

Two signatures at one leaf let anyone forge there, while skipping leaves is harmless. So a key without a counter, whether it is new or has lost it, starts past every leaf it can have used. No flag is needed, and a launch command never has to change.

- **The limit.** By a given slot a key may have used at most `64 + slots since the first Izar slot` leaves. A validator uses one or two an epoch, and three for each block it proposes. Teku enforces the limit: no key signs at or past it, so this holds however often a counter is lost.
- **Networks of about three validators or fewer.** A validator that proposes about a third of all slots or more needs over a leaf a slot, so it reaches the limit and misses duties (`Not signing with XMSS key … yet`). Other clients and older Teku builds don't hold keys to the limit, so when such a key moves here, write its counter by hand (below).
- **A new network.** Keys that load before genesis, or before the upgrade to Izar, start at leaf 1.
- **A lost counter, a new validator, or a key moved from another client.** The key starts at the limit of the slot it loaded in and signs from the next slot on, one leaf for each slot since. So in its first slots it can miss a second duty in one slot, such as the envelope of its block or a payload attestation beside its attestation. Teku logs `… of these leanXMSS keys have no leaf counter, so they are new or have lost it`. Stop the other client first.
- **How long this works.** With 12 s slots, the limit passes 2^16 leaves (Teku's default range) after about 9 days, 2^20 after about 145 days, and a full key's 2^32 after about 1,600 years. After that a key without a counter signs nothing, and Teku logs an error with the file to write by hand, for example `next_leaf_index: 50000`. It must be past every leaf the key has used. Teku reads it at the key's next signature, without a restart. Keys that have their counter are not affected.
- **The clock must be right** when a key without a counter loads: one set too far back makes the key start too low.
- **Never restore an older validator directory, or run a copy of one on a second node.** Teku can't detect either: only a directory shared by two nodes is refused.

### When a key runs out of leaves

With 12 s slots and 1.6 leaves an epoch, a key of 2^16 leaves lasts about 6 months, one of 2^20 about 8 years and a full key about 30,000 years. Teku warns once less than a tenth of a key's leaves are left (`XMSS key … has … of its … leaves left`), about 18 days before a key of 2^16 leaves runs out. After its last leaf the key signs nothing: the validator misses its duties, but is not slashed.

Izar has no way to give a validator another key, and other `--xmss-leaves` make another key. So replace the validator:

1. Exit it with a withdrawal request of amount 0 from its execution address. This takes no XMSS signature, so it works without leaves. The validator must have been active for `SHARD_COMMITTEE_PERIOD` (256) epochs.
2. Deposit a new validator with a new key.

A consolidation request moves the stake to another active validator instead, if that one's maximum effective balance allows.

## Beacon API

On a live two-node network these serve PQ JSON:

- blocks (`/eth/v2/beacon/blocks/{id}`, blinded blocks), block headers and states (`/eth/v2/debug/beacon/states/{id}`);
- validators and balances: a PQ validator's `pubkey` is its 40-byte XMSS key, with its `vrf_root`, and validator ids take XMSS keys as well as indices;
- `/eth/v2/beacon/blocks/{id}/attestations` and the attestation pool: attestations with one XMSS signature per attester;
- committees, the proposer lookahead, RANDAO, finality checkpoints, fork choice, duties (attester, proposer, PTC), the operation pools, and the block and attestation rewards;
- events: `head`, `block`, `block_gossip`, `finalized_checkpoint`, `single_attestation`, `execution_payload`, `execution_payload_available`, `payload_attestation_message`, `proposer_preferences`, `payload_attributes`, with XMSS signatures. Send `Accept: text/event-stream`, as event clients do.

What PQ removed answers empty or with a 400:

- sync committees: `/eth/v1/beacon/states/{id}/sync_committees` answers empty lists, as before Altair; sync committee rewards answer 400; sync duties answer an empty list;
- the light client endpoints are not served, as the light client server does not start;
- `/eth/v1/beacon/states/{id}/pending_deposits` answers 400: Izar keeps its pending deposits in other fields;
- `/eth/v1/beacon/pool/payload_attestations` answers an empty list: PQ blocks carry no payload attestations, and XMSS signatures do not aggregate;
- block production over REST answers 400: only the validator client in the beacon node's process produces PQ blocks.

A PQ state holds no BLS keys, so attester, proposer and PTC duties and validator identities name a validator's XMSS key in 48 bytes: 8 zero bytes (`XMSS_DEPOSIT_PREFIX`) and the key. Validator ids take this form or the 40-byte key. The validator client finds its own validators by index.

## Telemetry

`--telemetry-events` exports the events of [pq-measurement-spec](https://github.com/ethDreamer/pq-measurement-spec) (at `fbd0188`: registry 0.19.0, `eth.telemetry/0.6`) as OTLP logs. orb-devnet-2 asks Teku for `cl,orbit,cl-attestation,cl-ptc`. The exporter takes the standard OpenTelemetry variables:

```bash
OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf OTEL_EXPORTER_OTLP_ENDPOINT=http://collector:4318 \
OTEL_RESOURCE_ATTRIBUTES=eth.node.id=teku-0,service.name=teku-0 \
teku ... --telemetry-events=cl,orbit,cl-attestation,cl-ptc
```

- `cl`: each gossip object's receipt, stages, processing and publication. `cl-attestation` and `cl-ptc`: the single attestations and PTC messages of the slots `--telemetry-attestation-slots` and `--telemetry-ptc-slots` pick.
- `orbit`, from the first Izar slot:
  - `duty_scheduled` and `duty_completed`: the proposer duties of the validator client in the node's process, each closed with the block's CL publication result (`published`, or `failed` with its stage). A duty not performed within two slots closes as `unknown`.
  - `proposal_attempt`: each block the node builds, with its packing: the single attestations that pass the block's checks (`eligible`) and those packed (`selected`), by core and orbit, within `MAX_ATTESTATION_SIGNATURES_PER_BLOCK`.
  - `block_verification`: the attestation signature phase of each PQ block the node imports: how many signatures it checked and how long it took. Teku keeps no XMSS signature cache, so `cache_hits` is 0.
  - Not reported: `missed_deadline`, as Teku has no proposal deadline.

To check a node's output, decode it with the spec's `tools/otlp.py` and run `validate_orbit.check_record` and `check_sequence` and `cl.check_sequence` over the records.

## Kurtosis

`ethpandaops/ethereum-package` can start a network at Izar with [PR 1580](https://github.com/ethpandaops/ethereum-package/pull/1580), whose branch is `izar-v1.7.3` although it is for v1.7.5. It needs Kurtosis 1.23 or later. The PR gives this command:

```bash
kurtosis run --privileged github.com/ethpandaops/ethereum-package@izar-v1.7.3 \
  --args-file .github/tests/orb-devnet-2.yaml
```

- It starts two nodes each of Lighthouse, Teku and Prysm with geth, on the public `orb-devnet-2` images, with 288 validators and a core that changes size as on the devnet. For a local Teku, run `./gradlew localDocker` and set `cl_image: local/teku:develop`.
- A network with the default settings loads published keys from `pq-keys.ethpandaops.io/public/v5/kurtosis/65536`. They were not uploaded yet on 2026-12-31, and without them the launch fails. With its own `xmss_leaves` and `vrf_slots`, a network builds its keys at launch instead.
- We have not run it ourselves yet.
- On OrbStack, set `DOCKER_HOST=unix://$HOME/.orbstack/run/docker.sock` for Kurtosis.

The patches in [history/kurtosis/](history/kurtosis/) were for the first version. They no longer give a PQ network: their config has `PQ_FORK_EPOCH`, which Teku now ignores, so the genesis is Heze's.

## Other clients

[interop/run.sh](interop/run.sh) runs Teku against Prysm, Lighthouse, Lodestar, Silver or Nimbus, all in Docker, mainnet preset, 64 validators unless `VALIDATORS` says otherwise. The script's header lists its options. It writes its files under `build/pq-interop`:

```bash
./gradlew installDist localDocker
PEER=prysm docs/pq/interop/run.sh up       # genesis 5 minutes later (GENESIS_DELAY)
PEER=prysm docs/pq/interop/run.sh status   # each node's head, finality and peers
docs/pq/interop/run.sh down
```

With 12-second slots the first finality (epoch 2) comes about 26 minutes after genesis. `SLOT_MS=4000 GENESIS_DELAY=120` shortens that to about 9.

What it sets up:

- Two geth nodes (`ethpandaops/geth:hegota-devnet-1`), peered with `admin_addPeer`, on one execution genesis from `ethereum-genesis-generator`, with Bogota and the EIP-8483 contracts.
- A config from Teku's `mainnet.yaml` with every fork at epoch 0, distinct fork versions and chain id 3151908. Prysm gets a copy without `SUBNETS_PER_NODE_IZAR`, which it does not know and refuses.
- A consensus genesis from `teku genesis mock`, with that execution genesis and the validators of one mnemonic.
- Teku with the first half of the validators, and the other client with the second.

| Client | Image | Its validators |
|---|---|---|
| Prysm | `ethpandaops/prysm-beacon-chain:orb-devnet-2`, `ethpandaops/prysm-validator:orb-devnet-2` | the mnemonic, or pruned keystores with `KEYSTORES=1` |
| Lighthouse | `ethpandaops/lighthouse:orb-devnet-2` | keystores only, so the script sets `KEYSTORES=1` |
| Lodestar | build `nflaig/orb-devnet-2` of `ChainSafe/lodestar` as `local/lodestar:orb-devnet-2` | the mnemonic |
| Silver | build it as `local/silver:orb-devnet-2` | the mnemonic |
| Nimbus | build it as `local/nimbus-eth2:orb-devnet-2` | the mnemonic, with BLS keystores beside it |

- **`KEYSTORES=1`** gives the clients pruned ERC-8519 keystores and caches, as on the devnet. `interop/keystores.py` writes them. It needs `eth-xmss-vrf` 0.7.0 and `cryptography`: name a Python that has them with `PYTHON`.
- **Lighthouse** needs each new key's signing history in an EIP-8559 file, which the script imports: `--init-slashing-protection` doesn't cover XMSS keys. It never dials the peers of `--libp2p-addresses`, so it gets Teku's address as `--boot-nodes`.
- **Lodestar** at `312d8e171` still has orb-devnet-1's key derivation and keystores, so its keys match a Teku only up to `5c244c506a`.
- **Silver** has QUIC only, so Teku dials it. Neither Silver nor Nimbus has been run on this branch: on 2026-12-31 neither had an image that reads the new keys.
- **Nimbus** has a `docker/pq-devnet/Dockerfile` that copies a host-built binary into Ubuntu 24.04. On macOS build the binary in an `ubuntu:24.04` container with Rust 1.99 or later: `make nimbus_beacon_node NIMFLAGS="-d:disableMarchNative"`.

The results of each run are in the [log](log.md).
