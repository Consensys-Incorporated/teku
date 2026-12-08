# Changelog

## Upcoming Breaking Changes

## Current Releases

## Unreleased Changes

### Breaking Changes

### Additions and Improvements
- The light client server is now enabled by default. Use `--Xlight-client-server-enabled=false` to disable it. [#11811](https://github.com/Consensys-Incorporated/teku/pull/11811)

### Bug Fixes
- A valid block is no longer rejected after a peer served a copy of it with an invalid proposer signature. Previously the badly signed copy failed import and marked the block itself as invalid.
- An attester slashing gossiped again after a slashing of more than 10,000 validators was accepted is now ignored. The set of seen attester slashing indices could not hold all indices of such a slashing.
- `DataColumnSidecarsByRange` requests with an empty column list now get an empty response, whatever their count.
- `BlobSidecarsByRoot` requests longer than the spec limit are now rejected before they are read.
- `admin weak-subjectivity` subcommands no longer reset the recorded data storage mode of an existing database to `prune`.
- Deleting a key through the key manager API (`DELETE /eth/v1/keystores` or `DELETE /eth/v1/remotekeys`) while its import is still waiting for doppelganger detection now cancels the import and reports the key as `deleted`. Previously the delete reported `not_active` or `not_found`, and the key was activated when detection finished. Importing a key that is already waiting for doppelganger detection now reports `duplicate`.
- Gloas data column sidecars received over gossip are now rejected when their block is known to be invalid, and ignored when they are from a future slot.
- Blob and Fulu data column sidecars received over gossip are now rejected when their block's parent is known to be invalid. Previously they were ignored, because an invalid parent is never imported and was treated as not yet seen.
- Slashing protection import errors for an unsupported interchange format version now show the file's version instead of the `interchange_format` field.
- Forward sync now drops execution payload envelopes whose block is not among the blocks returned for the same range, and rejects `ExecutionPayloadEnvelopesByRange` responses that contain an envelope outside the requested slots, out of slot order, or at a different slot from its block. Single-peer sync now also disconnects peers that send an invalid execution payload envelope response, or an envelope for a different block than the one returned at a slot they have finalized, instead of logging an error and syncing from the same peer again. Historical sync now also disconnects peers whose `ExecutionPayloadEnvelopesByRange` response contains an envelope outside the requested slots or out of slot order.
- Fixed a burst of verified gossip signatures (for example after a late first block of an epoch) overflowing the `beaconchain` task queue, which dropped attestations and could reject block import.
- Fixed a REST API response header, such as `Eth-Consensus-Version`, being added to the next response on the same connection when it was set after its own request had timed out.
