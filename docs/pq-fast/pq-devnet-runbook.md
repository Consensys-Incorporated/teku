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
- checkpoint sync, or an initial state other than the genesis state;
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

## Keys and leaves

On a PQ network the validator client derives each validator's PQ keys from its BLS secret key, as the genesis tool, Prysm and Lighthouse do:

- XMSS seed `sha256("leanxmss-seed" ‖ sk)`, a key over leaves [0, 2^16);
- VRF seed `sha256("vrf-seed" ‖ sk)`, a tree over slots [0, 2^20).

The genesis must hold the keys and VRF roots of those same ranges: a pruned key's public key and a pruned tree's root depend on the range. Teku's interop genesis does.

Each XMSS signature uses a new leaf. The validator data directory holds:

- `slashprotection/<XMSS key>.xmss-leaf-counter`: the next leaf, `next_leaf_index: N`. It is written and synced before each signature.
- `pq-keys/<BLS key>.xmss-cache`: the XMSS key's cache, rebuilt when missing.

Never copy a validator directory to a second node that runs at the same time, and never restore an older one. Two signatures at one leaf break the key's security. With 64 validators on minimal, a validator used about 1.6 leaves an epoch (an attestation, and a share of the PTC messages, proposals, envelopes and preferences), so a key of 2^16 leaves lasts about 40,000 epochs: 22 days on minimal.

## Beacon API

On a live two-node network these serve PQ JSON:

- blocks (`/eth/v2/beacon/blocks/{id}`, blinded blocks), block headers and states (`/eth/v2/debug/beacon/states/{id}`);
- validators and balances: a PQ validator's `pubkey` is its 36-byte XMSS key, with its `vrf_root`, and validator ids take XMSS keys as well as indices;
- `/eth/v2/beacon/blocks/{id}/attestations` and the attestation pool: attestations with one XMSS signature per attester;
- committees, the proposer lookahead, RANDAO, finality checkpoints, fork choice, duties (attester, proposer, PTC), the operation pools, and the block and attestation rewards;
- events: `head`, `block`, `block_gossip`, `finalized_checkpoint`, `single_attestation`, `execution_payload`, `execution_payload_available`, `payload_attestation_message`, `proposer_preferences`, `payload_attributes`, with XMSS signatures. Send `Accept: text/event-stream`, as event clients do.

What PQ removed answers empty or with a 400:

- sync committees: `/eth/v1/beacon/states/{id}/sync_committees` answers empty lists, as before Altair; sync committee rewards answer 400; sync duties answer an empty list;
- the light client endpoints are not served, as the light client server does not start;
- `/eth/v1/beacon/pool/payload_attestations` answers an empty list: PQ blocks carry no payload attestations, and XMSS signatures do not aggregate;
- block production over REST answers 400: only the validator client in the beacon node's process produces PQ blocks.

Attester, proposer and PTC duties name the all-zero key, as a PQ state holds no BLS keys. The validator client finds its own validators by index.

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

A run on a laptop: genesis came 2 minutes after the first node started; the second node found the first by discovery at slot 6; epoch 2 was finalized at slot 32, and epoch 5 two and a half minutes later, with both nodes on the same head and finalized roots. Blocks are `pq`, with 1,894-byte XMSS signatures. The duties of the slots before the nodes met fail as "past slot" once they meet.

## Prysm

Prysm's `pq-fast-path` and `pq-orbit` branches still pin upstream `pq` (plan 3.4), so there is no Prysm to run against `pq-orbit` yet.
