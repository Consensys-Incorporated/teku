# Heze PQ Data And Transport Extraction

Approved in chat: extract PR 1 from the proposed three-PR stack.

## Goal And Constraints

Create `hegota-devnet-0-pq-data-transport` from `hegota-devnet-0` and extract the
data, transport, API, and fork-boundary part of the complete PQ implementation.
Use the current checkout, preserving the full implementation branch and the
existing untracked design notes. Stage changes only; do not commit, push, create
a PR, or modify PR #11934.

Base: `c06eb529a2`. Source: `814ccf9f54` on
`hegota-devnet-0-pq-registration`, including its local wording cleanup.

## Approaches

A two-PR split would leave processing and reference infrastructure mixed together.
The approved three-PR stack separates data/transport, processing, and reference
tests/specrefs. This task extracts only the first PR.

## Included

- PQ request and state registration containers, SSZ schemas, Heze state fields,
  empty upgrade initialization, config and presets, and schema registry wiring.
- Seven-field execution requests, request codec types 0x05/0x06 and limits.
- Heze body construction, the Gloas parent commitment bridge, fork-agnostic
  handling of the existing five request types, and execution bid validation.
- Opaque request hashing, Engine API transport tests, REST JSON/SSZ schema
  selection and unsupported-fork rejection, OpenAPI and client snapshots.
- Corresponding unit, property, block factory, and API integration tests.

## Excluded

- Registration processing interface additions, parent-payload PQ dispatch,
  authorization/overwrite/uniqueness processing, lifecycle cleanup, and its tests.
- Consolidation extraction into the Electra mutator and Heze SpecLogic wiring.
- All reference-test harness changes and all specref changes.

This is a preparatory branch, not complete Heze registration support. The second
PR must provide request processing before this is used as a full Heze client.

## Verification

Keep each test with the code it covers. Verify schema/config/codec/upgrade,
pre-/post-fork parent commitments (including skipped slots and nonempty legacy
requests), block proposal, Engine transport, REST rejection/round trips, and API
snapshots. Compile the reference harness against the extracted API without
enabling Heze reference discovery. Confirm excluded files remain identical to
the base and the original full branch still points to its original commit.
