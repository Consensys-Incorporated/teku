# Changelog

## Upcoming Breaking Changes

## Current Releases

## Unreleased Changes

### Breaking Changes
- `teku slashing-protection import` now rejects interchanges from another network. Set the destination network with `--network`, or with `--genesis-validators-root` (`data.genesis_validators_root` from that network's `GET /eth/v1/beacon/genesis` response) when its root can't be read from the network's genesis or initial state. Without either option, an interchange with a genesis validators root is checked against mainnet, and one without a root is imported as before. `--network` must now come after `import`: `teku --network <NETWORK> slashing-protection import` is rejected.
- The `libp2p_gossip_gossipsub_slow_peer_events_total` and `libp2p_gossip_gossipsub_router_misbehaviour_events_total` metrics are no longer exported. Use `libp2p_gossipsub_slow_peer_events_total` and `libp2p_gossipsub_router_misbehaviour_events_total` instead, which need the `libp2p` metrics category, even when `libp2p_gossip` is enabled. [#12028](https://github.com/Consensys-Incorporated/teku/issues/12028)

### Additions and Improvements
- Scheduled the Gloas fork for MAINNET at epoch 505600 (26 Jan 2027, 14:40:23 UTC), raising the gas limit to 200M at the fork epoch. [#11991](https://github.com/Consensys-Incorporated/teku/issues/11991)
- `GET /eth/v1/config/spec` no longer returns `BUILDER_REGISTRY_LIMIT` or `BUILDER_PENDING_WITHDRAWALS_LIMIT`, which consensus-specs removed from the Gloas preset because the builder state lists are progressive. Network configurations that still set them load as before, and the values are ignored. [#11992](https://github.com/Consensys-Incorporated/teku/issues/11992)
- The `gossipsub_slow_peer_events_total` and `gossipsub_router_misbehaviour_events_total` metrics are now in the default `libp2p` metrics category and are exported as `libp2p_gossipsub_slow_peer_events_total` and `libp2p_gossipsub_router_misbehaviour_events_total`. Previously they were only exported with the experimental `libp2p_gossip` category enabled. [#12028](https://github.com/Consensys-Incorporated/teku/issues/12028)

### Bug Fixes
- Gossiped blocks that are ignored for their slot, for coming after another block of the same slot and proposer, or for a proposer that is not a known validator are now dropped before their block root is computed.
- A gossiped block found to come after another block of the same slot and proposer only once its block root is computed is now rejected, rather than ignored, if its proposer signature is invalid.
- A gossiped block rejected only for its proposer signature no longer drops the blob and data column sidecars tracked for its block root, which is also the root of the correctly signed block.
- A block that descends from an invalid block is now only remembered as invalid once its proposer signature is verified. It is rejected either way.
- The chain head is now recomputed at the start of each slot, once the previous slot's attestations apply and its proposer boost expires. Previously it was only recomputed when attestations were due or a reorging block arrived, so a node that first saw the losing block of an equivocating proposer kept it as head until then. Head events, the head API, forkchoiceUpdated calls and sync committee messages used that block. [#11979](https://github.com/Consensys-Incorporated/teku/issues/11979)
- The key manager rejects keystore imports with slashing protection from another network, even for new keys. If the beacon node's genesis data is not yet available when a key is imported with slashing protection data, the request returns HTTP 503 and can be retried. [#11862](https://github.com/Consensys-Incorporated/teku/issues/11862)
- Teku now refuses to start with a configuration error that names the problem when the p2p private key is not a secp256k1 key and a discovery node id has to be derived from it, which is the case with discovery enabled, with `--p2p-enabled=false` on networks that schedule Fulu, and for the bootnode. An ECDSA key previously failed with `IllegalArgumentException: key integer is too large`, and an Ed25519 key was accepted and advertised a node record that did not match the node's peer id. [#11972](https://github.com/Consensys-Incorporated/teku/issues/11972)
- Catching up after a short outage while reporting in sync no longer advances the head state to the next slot for every imported block. Payload attributes are now skipped without processing slots when no prepared validator can be the next proposer. Previously each block import could run a full epoch transition, using several cores and filling the heap. [#11795](https://github.com/Consensys-Incorporated/teku/issues/11795)
- Gloas: the execution payload block hash is now computed over the whole `uint64` range of the block number, gas limit and gas used.
- Failing to open an existing database with a different `--data-storage-mode` no longer changes its recorded storage mode. Previously the new mode was recorded before the database was opened, so after a failed open the next start without the option used the new mode, and could prune an archive database. [#12010](https://github.com/Consensys-Incorporated/teku/pull/12010)
- `GET /eth/v1/beacon/headers` no longer reports `finalized: true` when the response includes a non-canonical header.