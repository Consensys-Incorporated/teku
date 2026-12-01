# Changelog

## Upcoming Breaking Changes

## Current Releases

## Unreleased Changes

### Breaking Changes

### Additions and Improvements

### Bug Fixes
 - Attestations waiting for a block or execution payload are now applied to fork choice in batches once it is imported, instead of one fork choice task each. Since 26.11.0 these attestations are already verified when they arrive, so a late block released thousands of them at once, overflowing the fork choice queue (`executor_rejected_execution_total{name="forkchoice"}`). Those attestations were then dropped from fork choice, from the aggregation pool, and from validator liveness tracking. [#11752](https://github.com/Consensys-Incorporated/teku/issues/11752)
- `BlobSidecarsByRoot` requests longer than the spec limit are now rejected before they are read.
