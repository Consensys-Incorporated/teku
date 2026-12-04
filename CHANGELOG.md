# Changelog

## Upcoming Breaking Changes

## Current Releases

## Unreleased Changes

### Breaking Changes

### Additions and Improvements
- The light client server is now enabled by default. Use `--Xlight-client-server-enabled=false` to disable it. [#11811](https://github.com/Consensys-Incorporated/teku/pull/11811)

### Bug Fixes
- An attester slashing gossiped again after a slashing of more than 10,000 validators was accepted is now ignored. The set of seen attester slashing indices could not hold all indices of such a slashing.
- `DataColumnSidecarsByRange` requests with an empty column list now get an empty response, whatever their count.
- Slashing a validator now also clears the cached list of active unslashed effective balances of the state, so fork choice no longer counts a validator slashed in the first block of an epoch when that block's state becomes the justified state. [#11877](https://github.com/Consensys-Incorporated/teku/issues/11877)
- `BlobSidecarsByRoot` requests longer than the spec limit are now rejected before they are read.
- `admin weak-subjectivity` subcommands no longer reset the recorded data storage mode of an existing database to `prune`.
- Deleting a key through the key manager API (`DELETE /eth/v1/keystores` or `DELETE /eth/v1/remotekeys`) while its import is still waiting for doppelganger detection now cancels the import and reports the key as `deleted`. Previously the delete reported `not_active` or `not_found`, and the key was activated when detection finished. Importing a key that is already waiting for doppelganger detection now reports `duplicate`.
- Gloas data column sidecars received over gossip are now rejected when their block is known to be invalid, and ignored when they are from a future slot.
- Blob and Fulu data column sidecars received over gossip are now rejected when their block's parent is known to be invalid. Previously they were ignored, because an invalid parent is never imported and was treated as not yet seen.
- Slashing protection import errors for an unsupported interchange format version now show the file's version instead of the `interchange_format` field.
