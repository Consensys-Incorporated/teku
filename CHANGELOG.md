# Changelog

## Upcoming Breaking Changes

## Current Releases

## Unreleased Changes

### Breaking Changes

### Additions and Improvements

### Bug Fixes
- `BlobSidecarsByRoot` requests longer than the spec limit are now rejected before they are read.
- Error responses such as `404` from `GET /teku/v1/beacon/blocks/{block_id}/state` and `GET /eth/v1/checkpoint/finalized_state` are now returned as JSON with their own status when the request's `Accept` header is `application/octet-stream`, matches no supported type, or is missing. Previously these requests got a generic `500` and logged an error. [#11755](https://github.com/Consensys-Incorporated/teku/issues/11755)