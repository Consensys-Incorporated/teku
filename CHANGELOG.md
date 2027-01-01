# Changelog

## Upcoming Breaking Changes

## Current Releases

## Unreleased Changes

### Breaking Changes

### Additions and Improvements
- `POST /eth/v1/beacon/pool/attester_slashings` and `POST /eth/v2/beacon/pool/attester_slashings` reject attester slashings with 400 from the network's `ATTESTER_SLASHINGS_DISABLED_EPOCH` (EIP-8560).

### Bug Fixes
- Fixed `POST /eth/v2/beacon/pool/attester_slashings` returning 500 for Gloas and Heze attester slashings.
- Gloas: Teku now verifies signatures on backfilled execution payload envelopes when the signer can be identified reliably. Self-built payloads are verified against the proposer’s public key, and builder-produced payloads are verified against the original builder’s public key when the builder index has not been reused. Signatures are skipped for reused or invalid builder indices, while envelope consistency checks are still performed. [#12062](https://github.com/Consensys-Incorporated/teku/pull/12062)
- Gloas: Fixed Teku repeatedly downloading and discarding the data column sidecars of a block that is waiting for its parent block or parent payload. Peers could disconnect Teku for it.
- Gossip messages that can be decoded but belong to a different fork than their topic, such as late attestations around a fork, are now ignored instead of rejected.
