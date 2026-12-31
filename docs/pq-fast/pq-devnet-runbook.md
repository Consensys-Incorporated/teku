# Running a PQ network with Teku

How to run Teku on a `pq-orbit` network (EIP-8558) from branch `pq-fast-yolo`. The plan is [pq-fast-plan.md](pq-fast-plan.md) and the state of the work [pq-fast-status.md](pq-fast-status.md).

Version 1 starts PQ at genesis: every fork epoch, `PQ_FORK_EPOCH` included, is 0. The upgrade from Heze is phase U.

## Build

```bash
./gradlew installDist     # build/install/teku/bin/teku
./gradlew localDocker     # local/teku:develop, an image for Kurtosis
```

## What a PQ node refuses

A node refuses to start when its network has PQ and any of these holds (M1):

- `PQ_FORK_EPOCH` is not 0;
- fast confirmation;
- a validator client in another process: the beacon node and validator client must run together (`teku`, not `teku vc`);
- external signers (K4).

A PQ node does not start the light client server, the sync committee pools, eth1 deposit tracking, or the voluntary exit and BLS change pools (M2). A validator exits with an execution layer request, not a signed voluntary exit.

## One node

Interop mode builds the PQ genesis itself. Every Teku node given the same genesis time and validator count builds the same state.

```bash
GT=$(( $(date +%s) + 60 ))
build/install/teku/bin/teku \
  --network=minimal --Xnetwork-pq-fork-epoch=0 \
  --Xinterop-enabled=true --Xinterop-genesis-time=$GT --Xinterop-number-of-validators=64 \
  --Xinterop-owned-validator-start-index=0 --Xinterop-owned-validator-count=64 \
  --ee-endpoint=unsafe-test-stub:blobs=0 \
  --p2p-port=19401 --p2p-discovery-enabled=false --Xstartup-target-peer-count=0 \
  --data-path=/path/to/node-a \
  --validators-proposer-default-fee-recipient=0x0000000000000000000000000000000000000001 \
  --rest-api-enabled=true --rest-api-port=15061
```

- `--Xnetwork-pq-fork-epoch=0` sets PQ at epoch 0. Teku sets every earlier fork to 0 with it.
- `unsafe-test-stub` is Teku's built-in execution layer stub. Without `:blobs=0` it adds blobs to every payload, and building them takes over a second per block. That makes blocks late on a laptop.
- On minimal, a slot is 6 seconds and an epoch is 8 slots. With every validator online, epoch 2 is finalized by epoch 4, about 4 minutes after genesis.
- Before genesis the validator client builds each validator's XMSS key (about 1 s) and VRF tree (about 0.25 s). The cores are busy for the first minute or so.

`PqSingleNodeTest` (`teku/src/integration-test`) does the same, then restarts the node.

## Two nodes

Give each node half the validators and point the second at the first. Neither node can justify alone, so finality shows they gossip blocks, payloads and attestations to each other.

```bash
# Node A: validators 0-31, as above but with
  --Xinterop-owned-validator-start-index=0 --Xinterop-owned-validator-count=32 \
  --p2p-port=19401 --rest-api-port=15061 --data-path=/path/to/node-a
# Node B: validators 32-63, dialling A
  --Xinterop-owned-validator-start-index=32 --Xinterop-owned-validator-count=32 \
  --p2p-port=19402 --rest-api-port=15062 --data-path=/path/to/node-b \
  --p2p-static-peers=/ip4/127.0.0.1/tcp/19401/p2p/<A's peer id>
```

A's peer id is in its log ("Listening for connections on: …/p2p/<id>") and at `/eth/v1/node/identity`. Both nodes must have the same genesis time. `PqTwoNodesTest` does this.

Two nodes cannot start in one JVM: each registers the JVM metrics in Prometheus's global registry. Run each as a process of its own.

## Checkpoint sync

A PQ node starts from a finalized state as on any network, since 2026-12-21 (O5, issue #12058): `--checkpoint-sync-url=<a beacon node's API or checkpointz>`, or `--initial-state=<file or URL>`. Before that it refused both and synced from genesis.

- It checks the state against PQ's weak subjectivity period, which counts the core's stake, and backfills the blocks before it, checking each one's XMSS signature.
- `PqTwoNodesTest`, once its two nodes finalize, starts a third from node A's finalized state through A's Beacon API (`--checkpoint-sync-url=http://127.0.0.1:<A's REST port>`).

To resync a node, delete `<data-path>/beacon` only. `<data-path>/validator` holds the leaf counters and slashing protection, and a key whose counter is gone skips at least 64 leaves ("Leaf counters" below).

## A network from a written genesis

Nodes that do not build the genesis themselves, as under Kurtosis, load one that Teku writes. Take Teku's `minimal.yaml` (`ethereum/spec/src/main/resources/tech/pegasys/teku/spec/config/configs/`), set every `*_FORK_EPOCH`, `PQ_FORK_EPOCH` included, to 0, then:

```bash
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
- `--Xpq-mnemonic-file`: the validators' PQ keys come from an ERC-8517 mnemonic (validator i is account i, chain id `DEPOSIT_CHAIN_ID`), as Prysm and Lodestar take them. Give the nodes `--Xinterop-pq-mnemonic-file` with the same file.

## Keys and leaves

On a PQ network the validator client derives each validator's PQ keys from its BLS secret key, as the genesis tool, Prysm and Lighthouse do, or with `--Xinterop-pq-mnemonic-file` from an ERC-8517 mnemonic (seeds at `m/5326/3600/<chain id>/0/<account>/0`), over the network's ranges:

- XMSS seed `sha256("leanxmss-seed" ‖ sk)`, a key over the leaves of `--xmss-leaves`, by default `0:65535`;
- VRF seed `sha256("vrf-seed" ‖ sk)`, a tree over the slots of `--vrf-slots`, by default `0:1048575`.

Both take `first:last`, both included, or `full`, as eth2-val-tools `pq-keys`, Prysm and Lighthouse take them. The leaves are always `0` to `2^n − 1`, the only keys `eth-xmss-vrf` builds; Teku refuses other ranges, such as `16:65535`. The slots can be any range. The genesis must hold the keys and VRF roots of those same ranges: a pruned key's public key and a pruned tree's root depend on the range. Teku's interop genesis and `teku genesis mock` use the same flags. A key of 2^16 leaves takes about 2.3 s of CPU time to build and one of 2^20 leaves about 37 s (Apple M-series), spread over every core: 0.2 s and 2.8 s on 14 of them. The validator client builds one at a time and caches each. The library has no setting for fewer cores, so a node that is still building keys has little CPU left for anything else.

### ERC-8519 keystores

For a genesis built by eth-beacon-genesis (ethereum-package, egg), give `--validator-keys` the network's ERC-8519 keystores, without interop mode: `--validator-keys=<dir>/teku-keys:<dir>/teku-secrets`, which hold `0x<XMSS key>.json` and `0x<XMSS key>.txt`. Each names the leaves and slots of its own key, so `--xmss-leaves` and `--vrf-slots` don't apply to them. Teku recognises a keystore of version 5 and scheme `leanxmss` in the same directories as EIP-2335 keystores:

- it decrypts the ERC-8517 account seed and expands it into the XMSS and VRF seeds, as Prysm and Lodestar do;
- it refuses to start if the seed doesn't give the keystore's `pubkey` and `vrf_root`, or if the keystore is of another chain or a builder's;
- it refuses a pruned key (fewer than 2^32 leaves or slots) on mainnet, Gnosis, LUKSO, Sepolia, Hoodi, Holesky and Chiado, by chain ID. Other networks, such as devnets, may have them;
- the validator has no BLS key, and duties never need one on PQ. Teku keeps the validator under a placeholder BLS key derived from its XMSS key, which the log line `Loading PQ validator 0x<XMSS key> from the ERC-8519 keystore` names. The key manager API, slashing protection export and `pq-keys/<BLS key>.xmss-cache` use the placeholder;
- the node refuses to start with such a keystore unless the network has the PQ fork.

This is ERC-8519 at `6604c3ba`. Its checksum also covers the keystore's public fields, so keystores written before it are refused and have to be generated again.

Put each key's caches next to its keystore, as `0x<XMSS key>.xmsscache` and `0x<XMSS key>.vrfcache`, and Teku builds nothing. They are checked against the keystore's `pubkey` and `vrf_root`. One that is damaged or of another key is ignored with a warning.

Building 2^20-leaf keys on a first start takes hours for a node of 1,000 validators: after the #12004 fix was deployed, orb-devnet-0's Teku nodes took 1 to 3 hours, with no duties until the last key had loaded. (That was with `lean-pq`; `eth-xmss-vrf` needs about 1.7 times the CPU.) Without cache files next to the keystores, give Teku the network's published key caches, with the hidden `--xmss-cache-url=<URL or path>` (also `--Xvalidators-pq-xmss-cache-url`), as ethereum-package's `xmss_cache_url` names them and Lighthouse and Lodestar load them:

- the file holds one leanXMSS cache per account of the keys' mnemonic, in account order, each an ERC-8519 cache file of the key's size (2,570 bytes for 2^20 leaves: 10 bytes, then 20 per 8,192 leaves);
- a keystore's `path` (`m/5326/3600/<chain id>/0/<account>/0`) names its account, and Teku reads that record by an HTTP range request for its block of 64 accounts, which keys loading in parallel share (about 1.4 s a block from `pq-keys.ethpandaops.io`), or from a local file;
- a record only loads for the keystore's seed, `pubkey` and leaves, so the file needn't be trusted. When a record can't be read or isn't the key's, Teku builds the key instead and warns once (the rest at debug);
- a key loaded from the file is saved to `pq-keys/<BLS key>.xmss-cache` as a built one is, so later starts don't fetch it again. Keys without an ERC-8519 keystore account are always built.

The log line `leanXMSS keys loaded so far: … from the caches next to their keystores, … from the local cache, … from the published caches, … built from their seeds` shows whether the caches were used. It is logged once all keys have loaded, and when duties start before that.

On a PQ network, duties wait up to a minute for all keys, then start with the validators loaded so far. The others start within an epoch of loading. The key manager API and a configuration reload (SIGHUP) wait for every key. So do duties when doppelganger detection is on. A key that fails to load still stops Teku, even after duties have started.

ethereum-package's `pq-orb` launchers pass Teku `--xmss-leaves`, `--vrf-slots` and, when `xmss_cache_url` is set, `--xmss-cache-url` on a PQ network, both to validators in the beacon node and to a separate validator client. They have done so since ethpandaops/ethereum-package#1571, merged on 2026-12-17; before it they passed none of these. The image must include #12006 (`ethpandaops/teku:orb-devnet-0` does since 2026-12-17 03:53 UTC). An older Teku doesn't know `--xmss-cache-url` and exits.

FOCIL (EIP-7805) is declined for Hegotá, and Teku no longer has it: Heze has no configuration or preset of its own. Teku ignores FOCIL's keys (`INCLUSION_LIST_DUE_BPS`, `MAX_REQUEST_INCLUSION_LIST`, `MIN_SLOTS_FOR_INCLUSION_LISTS_REQUESTS`, `MAX_TRANSACTIONS_BYTES_PER_INCLUSION_LIST`, `INCLUSION_LIST_COMMITTEE_SIZE`, `EIP7805_FORK_*`) in a config that has them, and needs none, as eth-beacon-genesis writes none.

Each XMSS signature uses a new leaf, starting one past the first leaf of the key's range, which signs the EIP-8483 proof of possession. The validator data directory holds:

- `slashprotection/<XMSS key>.xmss-leaf-counter`: the next leaf, `next_leaf_index: N`. It is written and synced before each signature.
- `slashprotection/xmss-leaf-counters.lock`: locked while a node uses the counters. A second node with the same directory refuses to start.
- `pq-keys/<BLS key>.xmss-cache`: the XMSS key's cache, rebuilt when missing, over other leaves or written by `eth-xmss-vrf` before 0.7.0. A key over other leaves is another key, with its own leaf counter.
- `pq-keys/<BLS key>.vrf-cache`: the VRF tree's cache (its slots, root and tree), derived again when missing, damaged, of another seed or over other slots than `--vrf-slots`. Deriving a tree over 2^20 slots takes about a quarter of a second, about a minute at every start for 1,000 validators without it.

With 64 validators on minimal, a validator used about 1.6 leaves an epoch (an attestation, and a share of the PTC messages, proposals, envelopes and preferences), so a key of 2^16 leaves lasts about 40,000 epochs: 22 days on minimal. One of 2^20 leaves lasts 16 times as long.

### Leaf counters

Two signatures at one leaf let anyone forge there, while skipping leaves is harmless. So a key without a counter, whether it is new or has lost it, starts past every leaf it can have used. No flag is needed, and a launch command never has to change.

- **The limit.** By a given slot a key may have used at most `64 + slots since the first PQ slot` leaves. A validator uses one or two an epoch, and three for each block it proposes. Teku enforces the limit: no key signs at or past it, so this holds however often a counter is lost.
- **Networks of about three validators or fewer.** A validator that proposes about a third of all slots or more needs over a leaf a slot, so it reaches the limit and misses duties (`Not signing with XMSS key … yet`). Other clients and older Teku builds don't hold keys to the limit, so when such a key moves here, write its counter by hand (below).
- **A new network.** Keys that load before genesis, or before the fork to PQ, start at leaf 1.
- **A lost counter, a new validator, or a key moved from another client.** The key starts at the limit of the slot it loaded in and signs from the next slot on, one leaf for each slot since. So in its first slots it can miss a second duty in one slot, such as the envelope of its block or a payload attestation beside its attestation. Teku logs `… of these leanXMSS keys have no leaf counter, so they are new or have lost it`. Stop the other client first.
- **How long this works.** With 12 s slots, the limit passes 2^16 leaves (Teku's default range) after about 9 days, 2^20 (orb-devnet-1) after about 145 days, and a full key's 2^32 after about 1,600 years. After that a key without a counter signs nothing, and Teku logs an error with the file to write by hand, for example `next_leaf_index: 50000`. It must be past every leaf the key has used. Teku reads it at the key's next signature, without a restart. Keys that have their counter are not affected.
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
- `/eth/v1/beacon/pool/payload_attestations` answers an empty list: PQ blocks carry no payload attestations, and XMSS signatures do not aggregate;
- block production over REST answers 400: only the validator client in the beacon node's process produces PQ blocks.

A PQ state holds no BLS keys, so attester, proposer and PTC duties and validator identities name a validator's XMSS key in 48 bytes: 8 zero bytes (`XMSS_DEPOSIT_PREFIX`) and the key. Validator ids take this form or the 40-byte key. The validator client finds its own validators by index.

## Telemetry

`--telemetry-events` exports the events of [pq-measurement-spec](https://github.com/ethDreamer/pq-measurement-spec) (at `fbd0188`: registry 0.19.0, `eth.telemetry/0.6`) as OTLP logs. orb-devnet-0 asks for `cl,orbit,cl-attestation`; `cl-ptc` is also there. The exporter takes the standard OpenTelemetry variables:

```bash
OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf OTEL_EXPORTER_OTLP_ENDPOINT=http://collector:4318 \
OTEL_RESOURCE_ATTRIBUTES=eth.node.id=teku-0,service.name=teku-0 \
teku ... --telemetry-events=cl,orbit,cl-attestation
```

- `cl`: each gossip object's receipt, stages, processing and publication. `cl-attestation` and `cl-ptc`: the single attestations and PTC messages of the slots `--telemetry-attestation-slots` and `--telemetry-ptc-slots` pick.
- `orbit`, from the first PQ slot:
  - `duty_scheduled` and `duty_completed`: the proposer duties of the validator client in the node's process, each closed with the block's CL publication result (`published`, or `failed` with its stage). A duty not performed within two slots closes as `unknown`.
  - `proposal_attempt`: each block the node builds, with its packing: the single attestations that pass the block's checks (`eligible`) and those packed (`selected`), by core and orbit, within `MAX_ATTESTATION_SIGNATURES_PER_BLOCK`.
  - `block_verification`: the attestation signature phase of each PQ block the node imports: how many signatures it checked and how long it took. Teku keeps no XMSS signature cache, so `cache_hits` is 0.
  - Not reported: `missed_deadline`, as Teku has no proposal deadline.

To check a node's output, decode it with the spec's `tools/otlp.py` and run `validate_orbit.check_record` and `check_sequence` and `cl.check_sequence` over the records.

## Kurtosis

A network of Teku nodes runs under Kurtosis from `ethpandaops/ethereum-package`'s `pq` branch with a patch, [kurtosis/](kurtosis/), that is not upstream. That branch's genesis tool writes the upstream `pq` genesis, which `pq-orbit` clients cannot read, so in the patch Teku writes the genesis:

- `0001`: a network parameter, `pq_orbit_genesis_image`. After the package's genesis step, that image replaces `config.yaml` with Teku's minimal config with every fork at epoch 0, and `genesis.ssz` with what `teku genesis mock` writes, as above. `pq_fork_epoch` stays unset, so the launchers add none of the upstream `pq` flags (leanVM sidecar, key files). Every participant must be Teku on the minimal preset. A network whose participants all have `el_type: none` boots its nodes from the first one, with no EL bootnode.
- `0002`: only for Kurtosis 1.20, which lacks `PortSpec`'s `host_ip` (the branch needs Kurtosis 1.23 since 2026-11-13). Leave it out with 1.23.

```bash
./gradlew localDocker && docker tag local/teku:develop teku:pq-orbit-local
git -C /path/to/ethereum-package checkout -b teku-pq-orbit a2ad4ea   # pq, when the patch was made
git -C /path/to/ethereum-package apply /path/to/teku/docs/pq-fast/kurtosis/0001-pq-orbit-teku-network.patch
git -C /path/to/ethereum-package apply /path/to/teku/docs/pq-fast/kurtosis/0002-kurtosis-1.20-no-host-ip.patch   # Kurtosis 1.20 only
kurtosis run --enclave pq-orbit-teku /path/to/ethereum-package \
  --args-file /path/to/ethereum-package/.github/tests/pq-orbit-teku.yaml
kurtosis enclave inspect pq-orbit-teku    # each node's REST port, as http: 4000/tcp -> 127.0.0.1:<port>
curl -s 127.0.0.1:<port>/eth/v1/beacon/states/head/finality_checkpoints
kurtosis enclave stop pq-orbit-teku && kurtosis enclave rm pq-orbit-teku
```

On OrbStack, set `DOCKER_HOST=unix://$HOME/.orbstack/run/docker.sock` for Kurtosis. The args file, `.github/tests/pq-orbit-teku.yaml`, gives two nodes 32 validators each:

- `el_type: none`, and `--ee-endpoint=unsafe-test-stub:blobs=0` in `cl_extra_params`: each node runs Teku's execution layer stub;
- `--Xinterop-enabled=true` with `--Xinterop-owned-validator-start-index` and `-count`: each node signs for its share of the interop validators, which are the ones in the genesis. The keystores the package makes from its mnemonic are not in the genesis, and interop mode leaves them unused;
- `supernode: true`: the package asks for one when Fulu is on at genesis;
- `preset: minimal`, 6-second slots and `genesis_delay: 120`, enough for the nodes to build their validators' XMSS keys and VRF trees.

A run on a laptop: genesis came 2 minutes after the first node started; the second node found the first by discovery at slot 6; epoch 2 was finalized at slot 32, and epoch 5 two and a half minutes later, with both nodes on the same head and finalized roots. Blocks are `pq`, with XMSS signatures of 1,894 bytes (lean-pq 0.23; 2,264 since 0.24). The duties of the slots before the nodes met fail as "past slot" once they meet.

## Other clients

[interop/run.sh](interop/run.sh) runs Teku against Prysm, Lighthouse, Lodestar, Silver or Nimbus, all in Docker, mainnet preset, 64 validators unless `VALIDATORS` says otherwise. The script's header lists its options. It writes its files under `build/pq-interop`:

```bash
./gradlew installDist localDocker
PEER=prysm docs/pq-fast/interop/run.sh up       # genesis 5 minutes later (GENESIS_DELAY)
PEER=prysm docs/pq-fast/interop/run.sh status   # each node's head, finality and peers
docs/pq-fast/interop/run.sh down
```

With 12-second slots the first finality (epoch 2) comes about 26 minutes after genesis. `SLOT_MS=4000 GENESIS_DELAY=120` shortens that to about 9: `SLOT_DURATION_MS` is a config value that both clients read. The minimal preset is not an option with Lodestar, whose minimal `MAX_ORBIT_ATTESTATION_SIGNATURES_PER_BLOCK` is 32, not the spec's 16, so its block roots would differ from Teku's.

For orb-devnet-2 no client has published images yet, so build them from the clients' branches, as `local/prysm-beacon-chain`, `local/prysm-validator`, `local/lighthouse` and `local/lodestar`, all `:orb-devnet-2`:

- Prysm: `orb-devnet-2` of `OffchainLabs/prysm`. It takes a mnemonic or keystores, pruned ones with `--pq-allow-pruned-keys`.
- Lighthouse: `orb-devnet-2` of `sigp/lighthouse`. It takes keystores only, pruned ones with `--allow-devnet-pruning`, and each new key's signing history in an EIP-8559 file (`lighthouse account validator slashing-protection import`): `--init-slashing-protection` doesn't cover XMSS keys. It never dials the peers of `--libp2p-addresses`, so give Teku's address as `--boot-nodes`.
- Lodestar: `nflaig/orb-devnet-2` of `ChainSafe/lodestar`. At `312d8e171` it still has orb-devnet-1's key derivation and keystores, so its keys match a Teku only up to `5c244c506a`.

What it sets up:

- Two geth nodes (`ethpandaops/geth:hegota-devnet-0`, which has the Engine API's `newPayloadV5`, `getPayloadV6` and `forkchoiceUpdatedV4`), peered with `admin_addPeer`, from one execution genesis: chain id 3151908, every fork up to Amsterdam at time 0, a 60M gas limit.
- A config from Teku's `mainnet.yaml` with every fork epoch 0, `MIN_GENESIS_ACTIVE_VALIDATOR_COUNT` 64, the chain and network id 3151908 and distinct fork versions. Prysm refuses `SUBNETS_PER_NODE_PQ`, which it does not know, so it gets a copy without it. Lodestar ignores unknown keys and reads `PQ_FORK_*` as its `IZAR_FORK_*`.
- The genesis from `teku genesis mock --Xpq-mnemonic-file=mnemonic.txt --Xexecution-block-hash=<hash> --Xexecution-gas-limit=<gas>`.
- Teku with `--Xinterop-owned-validator-start-index=0 --Xinterop-owned-validator-count=32 --Xinterop-pq-mnemonic-file=mnemonic.txt`.
- The other client's validators 32 to 63 from the same mnemonic, over Teku's ranges:
  - Prysm (`ethpandaops/prysm-beacon-chain:orb-devnet-0-linux-arm64`, `ethpandaops/prysm-validator:orb-devnet-0`): beacon node `--chain-config-file --genesis-state --peer=<Teku's multiaddr>`; validator client `--pq-mnemonic-file --pq-accounts=32:63 --xmss-leaves=0:65535 --vrf-slots=0:1048575 --init-signing-protection`.
  - Lodestar (built from `nflaig/orb-devnet-0-impl`): `beacon --paramsFile --genesisStateFile --directPeers=<Teku's multiaddr>`; `validator --pq.mnemonicFile --pq.accounts=32..63 --pq.xmssLeaves=0:65535 --pq.vrfSlots=0:1048575 --pq.initLeafRecords`.
  - Silver (`ethpandaops/silver:orb-devnet-1`): QUIC only, so Teku dials it with `--Xp2p-quic-enabled=true --p2p-static-peers=<silver's QUIC multiaddr>`. `silver-vc --mnemonic-file --accounts 32..64 --key-ranges <json of the ranges> --init-leaf-records`; it reads only an owner-only mnemonic.
  - Nimbus (`local/nimbus-eth2:orb-devnet-1`, set by `NIMBUS`): one process. Nimbus takes BLS keystores, so `eth2-val-tools keystores` writes those of 32–63, and `--pq-seed-mnemonic-file --pq-seed-account-min=32 --pq-seed-account-max=64` derives their PQ keys. Also `--pq-xmss-leaves --pq-vrf-slots --direct-peer=<Teku's multiaddr>`.

Nimbus has no published `orb-devnet-1` image. `docker/pq-devnet/Dockerfile` copies a host-built binary into Ubuntu 24.04, so on macOS build the binary in an `ubuntu:24.04` container with Rust 1.99 or later: `make nimbus_beacon_node NIMFLAGS="-d:disableMarchNative"`. Then run `docker build -f docker/pq-devnet/Dockerfile -t local/nimbus-eth2:orb-devnet-1 .`.

Prysm: `PEER=prysm` with the `orb-devnet-0` images above. Prysm has been updated since 2026-12-15, and this branch at `20abf3f027` was tested on 2026-12-16 and is fully compliant.

Lodestar (PR 11176, `nflaig/orb-devnet-0-impl` at `0f2b0bd796`): no image is published, so build one from the branch (`docker build -t local/lodestar:orb-devnet-0 .`). At that commit two return values in `packages/era/src/era/reader.ts` need a cast (`as unknown as BeaconState`, `as unknown as SignedBeaconBlock`) for `tsc` to pass. Then `PEER=lodestar LODESTAR=local/lodestar:orb-devnet-0 docs/pq-fast/interop/run.sh up`. On 2026-12-15 the two clients agreed on the genesis block, proposed 55 and 77 of the first 130 slots with none missed, and finalized epoch 2 together about 26 minutes after genesis. Lodestar logs errors at genesis only: proposer preferences and attestations sent before Teku subscribes to gossip. After FOCIL's removal (`b22ee6a064`), with a config that has no FOCIL keys and 4-second slots, the two finalized epoch 2 together 8 minutes 40 seconds after genesis: Teku proposed 70 and Lodestar 58 of the first 128 slots, with none missed and no errors logged.
