# Changelog

## Upcoming Breaking Changes

## Current Releases

## Unreleased Changes

### Breaking Changes

### Additions and Improvements

### Bug Fixes
- Gloas: Teku now verifies signatures on backfilled execution payload envelopes when the signer can be identified reliably. Self-built payloads are verified against the proposer’s public key, and builder-produced payloads are verified against the original builder’s public key when the builder index has not been reused. Signatures are skipped for reused or invalid builder indices, while envelope consistency checks are still performed. [#12062](https://github.com/Consensys-Incorporated/teku/pull/12062)
- Gloas: Teku now persists detected block proposer equivocations and rejects execution payload envelopes referencing either the original or rival block once a valid equivocation is confirmed. [#12096](https://github.com/Consensys-Incorporated/teku/pull/12096)