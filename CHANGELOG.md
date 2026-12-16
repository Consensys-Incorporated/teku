# Changelog

## Upcoming Breaking Changes

## Current Releases

## Unreleased Changes

### Breaking Changes
- `teku slashing-protection import` now rejects interchanges from another network. Set the destination network with `--network`, or with `--genesis-validators-root` (`data.genesis_validators_root` from that network's `GET /eth/v1/beacon/genesis` response) when its root can't be read from the network's genesis or initial state. Without either option, an interchange with a genesis validators root is checked against mainnet, and one without a root is imported as before. `--network` must now come after `import`: `teku --network <NETWORK> slashing-protection import` is rejected.

### Additions and Improvements
- `GET /eth/v1/beacon/blobs/{block_id}` now serves blobs from the blob sidecars archive, when archiving is enabled, for blocks whose blob sidecars are no longer in the database.

### Bug Fixes
- The key manager rejects keystore imports with slashing protection from another network, even for new keys. If the beacon node's genesis data is not yet available when a key is imported with slashing protection data, the request returns HTTP 503 and can be retried. [#11862](https://github.com/Consensys-Incorporated/teku/issues/11862)
