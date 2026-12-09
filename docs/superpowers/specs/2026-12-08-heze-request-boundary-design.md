# Explicit Heze Execution Request Boundary

Approved in chat on 2026-12-08.

## Intent And Scope

Remove the generic `ExecutionRequestsSchema.convertFrom` API without changing
valid Gloas/Heze behavior. Keep the existing user-selected checkout and staged PQ
registration work. No commits or pushes.

## Approaches

The generic converter hides fork-specific upgrade and validation rules in every
schema. A shared conversion utility would retain the same overly broad API.
The approved approach is two local operations owned by Heze.

## Design

- Restore direct request passthrough in `BeaconBlockBodyBuilderGloas`.
- Add a private `upgradeParentExecutionRequests` helper in the Heze body builder.
  Requests already using the target schema pass through. Gloas requests are
  rebuilt with the five legacy lists and two empty PQ registration lists.
- In `BlockProcessorHeze`, select the commitment schema by the parent bid slot.
  A pre-Heze parent must have empty PQ lists; explicitly reconstruct its Gloas
  requests with the existing schema factory before hashing.
- Expose the existing pre-fork schema with its concrete Gloas return type.
- Follow-up cleanup approved in chat: use the inherited `specConfig` and
  `miscHelpers` fields in `BlockProcessorHeze`, and expose the Heze body's parent
  execution requests schema with its concrete Heze return type so callers do not
  repeat the type check.
- Remove converter-only tests, retaining equivalent behavioral coverage through
  the Heze body builder, parent commitment validator, and block factory.

## Verification

Run boundary tests before the refactor, then affected module suites and formatting
afterward. Cover nonempty legacy lists, each nonempty PQ list independently,
post-fork PQ preservation, and a first Heze proposal across skipped slots.
