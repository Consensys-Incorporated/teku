# Changelog

## Upcoming Breaking Changes

## Current Releases

## Unreleased Changes

### Breaking Changes

### Additions and Improvements

### Bug Fixes
- `BlobSidecarsByRoot` requests longer than the spec limit are now rejected before they are read.
- `admin weak-subjectivity` subcommands no longer reset the recorded data storage mode of an existing database to `prune`.
- Fixed a burst of verified gossip signatures (for example after a late first block of an epoch) overflowing the `beaconchain` task queue, which dropped attestations and could reject block import.