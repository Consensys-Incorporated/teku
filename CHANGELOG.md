# Changelog

## Upcoming Breaking Changes

## Current Releases

## Unreleased Changes

### Breaking Changes

### Additions and Improvements

### Bug Fixes
- Gloas: Teku now verifies signatures on backfilled execution payload envelopes when the signer can be identified reliably. Self-built payloads are verified against the proposer’s public key, and builder-produced payloads are verified against the original builder’s public key when the builder index has not been reused. Signatures are skipped for reused or invalid builder indices, while envelope consistency checks are still performed. [#12062](https://github.com/Consensys-Incorporated/teku/pull/12062)
- Fixed Teku advertising a wrong message id for gossip messages it publishes to topics it isn't subscribed to, such as data column sidecars outside its custody. Peers could not fetch these messages by id, and Prysm banned Teku nodes for it.
