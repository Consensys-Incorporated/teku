# FOCIL and Frames Implementation Plan

> **For agentic workers:** Use test-driven development. Check off tasks as their
> implementation and verification complete. Do not commit.

**Goal:** Implement #5772 and #960 without changing the beta.5 base or Gloas.

**Architecture:** Heze-only SSZ extensions and Engine V7 getPayload support.
Consensus supplies nested, committee-aligned lists and authenticated claims;
the EL owns their semantic interpretation.

**Tech Stack:** Java 25, Gradle, Teku SSZ, SafeFuture, JUnit/AssertJ.

**Spec:** ../specs/2026-11-30-focil-frames-design.md

## Global Constraints

- Work on the current focil-frames branch; no commit or base update.
- MAX_OMISSION_CLAIMS = 4096; raise Heze signed bid bound by 32 bytes.
- Preserve Gloas serialization, method routing and behavior.
- Use imports, final variables, SafeFuture and Google Java formatting.

## Review Focus

- Duplicate committee members and duplicate transactions retain their positions.
- All-empty Heze lists are committee-sized, not an absent outer list.
- Root mismatches are rejected outside gossip and during checkpoint import.
- Blinded storage round trips preserve claims and their signing root.
- Claims and payload originate from the same build response, including caches.

### Task 1: Heze SSZ and Presets

Files: spec epbs data structures, schemas/registry, config/presets, Heze upgrade,
related schema tests and DataStructureUtil fixtures.

Produces: `execution.versions.heze.OmissionClaim`, `OmissionClaimSchema`;
`SchemaDefinitionsHeze.getOmissionClaimsSchema()` returning an SSZ list schema;
common envelope `getOmissionClaims(): Optional<SszList<OmissionClaim>>`;
Heze bid `getOmissionClaimsRoot(): Bytes32`; Heze bid creation accepts the root;
envelope schema creation supports claims in addition to its existing fields.

- [x] Add failing SSZ bounds, round-trip, blinding and empty-root upgrade tests.
- [x] Implement Heze extensions without modifying Gloas wire formats.
- [x] Adapt fixtures and verify schema, upgrade and invariant tests.

### Task 2: Engine Transport

Files: ethereum/executionclient, executionlayer method resolver and handler.

Consumes: task 1 claims schema; task 3 request/response contracts.
Produces: PayloadAttributesV5.inclusionLists; newPayloadV6 six parameters;
GetPayloadV7Response and EngineGetPayloadV7; unchanged Gloas V6 routing.

- [x] Add failing nested JSON, claims encoding, V7 conversion and routing tests.
- [x] Update client interfaces and wrappers, schemas, methods and resolver.
- [x] Verify executionclient tests and HTTP integration tests.

### Task 3: Shared Request Types and IL Store

Files: NewPayloadRequest, GetPayloadResponse, PayloadBuildingAttributes,
InclusionListStore, spec verifier and block processor, stub and focused tests.

Produces: `PayloadBuildingAttributes.inclusionLists(): List<List<Bytes>>`;
`NewPayloadRequest.getInclusionLists(): Optional<List<List<Transaction>>>`;
`getOmissionClaims(): Optional<SszList<OmissionClaim>>`, a six-argument constructor;
`GetPayloadResponse.getOmissionClaims(): Optional<SszList<OmissionClaim>>`
and a six-argument constructor appending claims;
store `getInclusionLists(IntList, SlotAndBlockRoot, boolean): List<List<Bytes>>`.

- [x] Add failing order, holes, repeated-member and duplicate-preservation tests.
- [x] Implement shared types and store retrieval.
- [x] Verify root commitments in the spec import path and encode requests.
- [x] Verify focused spec tests.

### Task 4: Runtime Integration

Files: ethereum/statetransition, payload attributes event and related data,
network/storage adapters only when required by envelope changes.

Consumes: tasks 1-3 contracts.
Produces: end-to-end committee-aligned lists and immutable claims propagation
from payload response through bids/envelopes and execution verification.

- [x] Add failing runtime propagation and gossip mismatch rejection tests.
- [x] Update proposer preparation, fork-choice execution, local bid/envelope
      construction, event serialization and tests.
- [x] Verify statetransition, API, storage and networking regressions.

### Task 5: Integrated Verification and Review

- [x] Compile all affected modules and resolve contract mismatches.
- [x] Apply Spotless and run affected suites, then broad unit tests as feasible.
- [x] Independently review the diff for Heze isolation and missing pathways.
- [x] Address important findings with reproducing tests.
- [x] Report verification results and any limitations; leave changes uncommitted.

## Execution Notes

- Working directly on the user-requested `focil-frames` branch, without commits.
- Store duplicate-preservation regression observed failing before replacement.
- Ordinary and checkpoint verifier regressions observed accepting uncommitted
  claims before the Heze verification hook; stub lacked required Heze claims.
- Focused green run: `./gradlew :ethereum:spec:test --tests '*InclusionListStoreTest'
  --tests '*InclusionListPayloadDataTest' --tests '*ExecutionPayloadVerifierHezeTest'
  --tests '*ExecutionPayloadVerifierGloasTest' --tests '*ExecutionLayerChannelStubTest'
  --tests '*BlockProcessorHezeTest' --console=plain -q` exited 0.
- Complete executionclient unit and HTTP integration suites and executionlayer
  unit suite exited 0.
- Payload envelope/bid property tests exited 0.
- `ethspecify check --path=specrefs` validates all 1210 references; no duplicate
  reference names.
- Independent read-only review found no actionable issues. Live EL
  interoperability and official draft Heze reference vectors remain unverified.
- Initial broad unit run exposed test-fixture assumptions, a French-locale
  logging assertion, and an unrelated macOS native KZG loader failure
  (`mis-aligned LINKEDIT content`). Corrected undersized/inactive validator
  fixtures and the test envelope helper that discarded claims; nonempty claims
  are asserted through successful import and the Engine request.
- Final broad run exited 0:
  `env JAVA_TOOL_OPTIONS='-Duser.language=en -Duser.country=US' ./gradlew test
  --continue -x :infrastructure:kzg:test --console=plain -q`.
  Reports outside KZG: 44,583 tests, 1,371 skipped, zero failures/errors.
  The unexcluded full suite is not green because the native KZG library cannot
  load in this macOS environment; no KZG or logging source was changed.
- Final `spotlessApply`, `spotlessCheck`, and `git diff --check` exited 0.
- HEAD remains `bee2aac523a9e65fb5c49852dadb8dbf776b94ca`; the index is empty.
  All implementation, tests and notes remain uncommitted on `focil-frames`.
