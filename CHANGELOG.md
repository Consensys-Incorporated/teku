# Changelog

## Upcoming Breaking Changes

## Current Releases

## Unreleased Changes

### Breaking Changes

### Additions and Improvements

### Bug Fixes
- Gloas: Teku now verifies signatures on backfilled execution payload envelopes when the signer can be identified reliably. Self-built payloads are verified against the proposer’s public key, and builder-produced payloads are verified against the original builder’s public key when the builder index has not been reused. Signatures are skipped for reused or invalid builder indices, while envelope consistency checks are still performed. [#12062](https://github.com/Consensys-Incorporated/teku/pull/12062)
- Gloas: Fixed Teku repeatedly downloading and discarding the data column sidecars of a block that is waiting for its parent block or parent payload. Peers could disconnect Teku for it.
- Gossip messages that can be decoded but belong to a different fork than their topic, such as late attestations around a fork, are now ignored instead of rejected.
- Gloas: Fixed the backfill of data column sidecars getting stuck on a block whose execution payload was never delivered. Teku kept requesting columns that no peer has and never got to earlier blocks. [#12111](https://github.com/Consensys-Incorporated/teku/pull/12111)
