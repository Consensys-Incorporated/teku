# Changelog

## Upcoming Breaking Changes

## Current Releases

## Unreleased Changes

### Breaking Changes
- `GET /eth/v1/beacon/blobs/{block_id}` now returns `404` when the node does not have every blob requested, instead of `200` with a shortened or empty list. This applies to blocks whose blobs were pruned, blocks with only some of their blob sidecars stored, and Fulu and later blocks whose blobs the node cannot reconstruct. The error message gives the first missing versioned hash. Clients that treat an empty `data` list as "blobs not available" need to handle `404` instead, which now means either that the block was not found or that its blobs are not available. A block without blobs, and `versioned_hashes` that match no blob in the block, still return `200` with an empty list. [#11923](https://github.com/Consensys-Incorporated/teku/issues/11923)

### Additions and Improvements
- The light client server is now enabled by default. Use `--Xlight-client-server-enabled=false` to disable it. [#11811](https://github.com/Consensys-Incorporated/teku/pull/11811)

### Bug Fixes
 - Attestations waiting for a block or execution payload are now applied to fork choice in batches once it is imported, instead of one fork choice task each. Since 26.11.0 these attestations are already verified when they arrive, so a late block released thousands of them at once, overflowing the fork choice queue (`executor_rejected_execution_total{name="forkchoice"}`). Those attestations were then dropped from fork choice, from the aggregation pool, and from validator liveness tracking. [#11752](https://github.com/Consensys-Incorporated/teku/issues/11752)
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
- `GET /eth/v1/beacon/blobs/{block_id}` now handles blocks that contain the same KZG commitment more than once as the Beacon API specifies. Without `versioned_hashes` it returns every blob in the block, including repeated ones, instead of dropping them. With `versioned_hashes` it returns blobs in the order of the first occurrence of their commitment in the block, instead of the last. [#11715](https://github.com/Consensys-Incorporated/teku/issues/11715)
- Error responses such as `404` from `GET /teku/v1/beacon/blocks/{block_id}/state` and `GET /eth/v1/checkpoint/finalized_state` are now returned as JSON with their own status when the request's `Accept` header is `application/octet-stream`, matches no supported type, or is missing. Previously these requests got a generic `500` and logged an error. [#11755](https://github.com/Consensys-Incorporated/teku/issues/11755)
- Fixed LevelDB databases failing to close at shutdown with `NegativeArraySizeException`. Streams and lookups running on different threads could corrupt the list of open iterators, which could also leave an iterator open. A stream opened while the database is closing now fails as shutting down instead of using the closed database. [#9894](https://github.com/Consensys-Incorporated/teku/issues/9894)
