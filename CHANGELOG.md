# Changelog

## Upcoming Breaking Changes

## Current Releases

## Unreleased Changes

### Breaking Changes

### Additions and Improvements
- The light client server is now enabled by default. Use `--Xlight-client-server-enabled=false` to disable it. [#11811](https://github.com/Consensys-Incorporated/teku/pull/11811)

### Bug Fixes
- Gossiped blocks whose parent has an execution payload that the execution client found invalid are now ignored instead of rejected, as the Bellatrix p2p spec requires.
- `BlobSidecarsByRoot` requests longer than the spec limit are now rejected before they are read.
- `admin weak-subjectivity` subcommands no longer reset the recorded data storage mode of an existing database to `prune`.
- Deleting a key through the key manager API (`DELETE /eth/v1/keystores` or `DELETE /eth/v1/remotekeys`) while its import is still waiting for doppelganger detection now cancels the import and reports the key as `deleted`. Previously the delete reported `not_active` or `not_found`, and the key was activated when detection finished. Importing a key that is already waiting for doppelganger detection now reports `duplicate`.
