# Changelog

## Upcoming Breaking Changes

## Current Releases

## Unreleased Changes

### Breaking Changes
- `--force-clear-db` no longer keeps the data storage mode recorded by the database it deletes. Unless `--data-storage-mode` is set, the new database uses the mode of a new node (`minimal`), and a warning names the mode that was dropped. An `archive` or `prune` node that relied on the recorded mode must set `--data-storage-mode` to keep it. Likewise, a node whose database was removed by hand now starts in `minimal` instead of `prune`. [#11810](https://github.com/Consensys-Incorporated/teku/issues/11810)

### Additions and Improvements
- Added the `clear-database` subcommand, which deletes the beacon chain database and the files recording how it was created (`db.version`, `data-storage-mode.txt`, `blob-db-mode.txt`, `metadata.yml`, `network.yml`). The node identity and validator data are kept. It asks for confirmation unless `--yes` is given, refuses to run while Teku has the database open, and keeps Teku from opening the database until it has finished. [#11810](https://github.com/Consensys-Incorporated/teku/issues/11810)
- The light client server is now enabled by default. Use `--Xlight-client-server-enabled=false` to disable it. [#11811](https://github.com/Consensys-Incorporated/teku/pull/11811)

### Bug Fixes
- `--force-clear-db` now also deletes `blob-db-mode.txt`. [#11810](https://github.com/Consensys-Incorporated/teku/issues/11810)
- The Ephemery database reset now deletes the whole beacon chain database, as `--force-clear-db` does. A node with a V4 or V5 database previously kept the finalized data of the previous period in `archive`, along with `db.version`, `blob-db-mode.txt` and `metadata.yml`. The new database keeps the node's data storage mode and is created with the configured database version. Slashing protection is now deleted before the database, so a reset that fails or stops part way, including while deleting slashing protection, is done again on the next start. [#11810](https://github.com/Consensys-Incorporated/teku/issues/11810)
- Gossip attestations and aggregates that vote for an ancestor of a chain head are no longer validated against that head's state when the head's chain has blocks after the voted block that change the committees of the target epoch. Such attestations could be rejected although they were valid.
- A valid block is no longer rejected after a peer served a copy of it with an invalid proposer signature. Previously the badly signed copy failed import and marked the block itself as invalid.
- An attester slashing gossiped again after a slashing of more than 10,000 validators was accepted is now ignored. The set of seen attester slashing indices could not hold all indices of such a slashing.
- `DataColumnSidecarsByRange` requests with an empty column list now get an empty response, whatever their count.
- Slashing a validator now also clears the cached list of active unslashed effective balances of the state, so fork choice no longer counts a validator slashed in the first block of an epoch when that block's state becomes the justified state. [#11877](https://github.com/Consensys-Incorporated/teku/issues/11877)
- Data column sidecars rebuilt by reconstruction are now recorded as seen for gossip, so a later gossip copy of the same column is ignored instead of verified and forwarded again.
- The block rewards API (`/eth/v1/beacon/rewards/blocks/{block_id}`) now computes the rewards of a non-canonical block on its parent's state instead of the canonical chain's state.
- The block rewards API (`/eth/v1/beacon/rewards/blocks/{block_id}`) now reports slashing rewards with the Electra whistleblower reward quotient from Electra on, and counts an attester slashing index only if it is slashable and not already slashed earlier in the block.
- The attestation rewards API (`/eth/v1/beacon/rewards/attestations/{epoch}`) now lists `ideal_rewards` up to the maximum effective balance of the fork (2048 ETH from Electra) instead of stopping at 32 ETH.
- `BlobSidecarsByRoot` requests longer than the spec limit are now rejected before they are read.
- `admin weak-subjectivity` subcommands no longer reset the recorded data storage mode of an existing database to `prune`.
- Deleting a key through the key manager API (`DELETE /eth/v1/keystores` or `DELETE /eth/v1/remotekeys`) while its import is still waiting for doppelganger detection now cancels the import and reports the key as `deleted`. Previously the delete reported `not_active` or `not_found`, and the key was activated when detection finished. Importing a key that is already waiting for doppelganger detection now reports `duplicate`.
- Gloas data column sidecars received over gossip are now rejected when their block is known to be invalid, and ignored when they are from a future slot.
- Blob and Fulu data column sidecars received over gossip are now rejected when their block's parent is known to be invalid. Previously they were ignored, because an invalid parent is never imported and was treated as not yet seen.
- Slashing protection import errors for an unsupported interchange format version now show the file's version instead of the `interchange_format` field.
- Forward sync now drops execution payload envelopes whose block is not among the blocks returned for the same range, and rejects `ExecutionPayloadEnvelopesByRange` responses that contain an envelope outside the requested slots, out of slot order, or at a different slot from its block. Single-peer sync now also disconnects peers that send an invalid execution payload envelope response, or an envelope for a different block than the one returned at a slot they have finalized, instead of logging an error and syncing from the same peer again. Historical sync now also disconnects peers whose `ExecutionPayloadEnvelopesByRange` response contains an envelope outside the requested slots or out of slot order.
- Fixed a burst of verified gossip signatures (for example after a late first block of an epoch) overflowing the `beaconchain` task queue, which dropped attestations and could reject block import.
- Fixed a REST API response header, such as `Eth-Consensus-Version`, being added to the next response on the same connection when it was set after its own request had timed out.
- The era file verifier now accepts an era whose first slot is empty, and checks each empty slot against the root of the slot before it in the reference state.
- Error responses such as `404` from `GET /teku/v1/beacon/blocks/{block_id}/state` and `GET /eth/v1/checkpoint/finalized_state` are now returned as JSON with their own status when the request's `Accept` header is `application/octet-stream`, matches no supported type, or is missing. Previously these requests got a generic `500` and logged an error. [#11755](https://github.com/Consensys-Incorporated/teku/issues/11755)