# Changelog

## Upcoming Breaking Changes

## Current Releases

## Unreleased Changes

### Breaking Changes

### Additions and Improvements

### Bug Fixes
- Fixed `GET /eth/v1/debug/beacon/data_column_sidecars/{block_id}` returning 500 when SSZ is requested. It now returns the sidecars as the SSZ list the Beacon API specifies.
- Gloas: Teku now verifies signatures on backfilled execution payload envelopes when the signer can be identified reliably. Self-built payloads are verified against the proposer’s public key, and builder-produced payloads are verified against the original builder’s public key when the builder index has not been reused. Signatures are skipped for reused or invalid builder indices, while envelope consistency checks are still performed. [#12062](https://github.com/Consensys-Incorporated/teku/pull/12062)
