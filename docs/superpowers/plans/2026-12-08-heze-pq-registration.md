# Heze PQ Registration Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use
> superpowers:subagent-driven-development or superpowers:executing-plans to
> implement this plan task-by-task. Steps use checkbox syntax for tracking.

**Goal:** Implement EIP-8483 registration directly in Heze for hegota-devnet-0,
with fork-boundary, API, codec and reference-test coverage.

**Architecture:** Adapt the registration portions of #11649 and #11855 into
existing Heze schemas and logic, preserving earlier milestones. Use bounded
progressive request lists, batch-local registration lookups, Heze mutators and
one shared parent-root hook. Reuse #11859's harness handling only after
reproducing the relevant Heze vector behavior.

**Tech Stack:** Java 25, Gradle, Teku SSZ/schema registry, JUnit 5, AssertJ,
Mockito, ethspecify and consensus-specs generated reference vectors.

**Spec:** `docs/superpowers/specs/2026-12-08-heze-pq-registration-design.md`

## Global Constraints

- Consensus target: `5b3e787519c0e1a6a09219bd3c4d47bd75874547`.
- Use `HEZE`, not a separate `EIP8483` milestone, epoch, version or CLI option.
- Validator material: 64 bytes; builder material: 32 bytes; request types:
  `0x05` and `0x06`; request limits: 1024 each per payload.
- State indices: 46 and 47; active width: 48; gaps: `(8, 9, 10, 28)`.
- State registration lists have no 1024-entry cap.
- Preserve EIP-8015, EIP-8365 and all pre-Heze behavior; no FOCIL or signature
  scheme migration.
- Follow AGENTS.md, proper imports, final locals/parameters, Google Java format
  and nonblocking SafeFuture composition.
- No commits, pushes or GitHub PR creation without separate user instructions.
- Use the current user-selected branch; do not rename it or switch checkouts.

## Review Focus

- A skipped-slot fork boundary must use the parent bid slot, not the header
  slot, and must not accept both Gloas and Heze roots.
- Self-overwrite, rejected overwrite and key reuse within one request batch
  must match sequential spec behavior.
- Exits reached through slashing, ejection, withdrawal and consolidation must
  remove registrations through the common mutator path.
- A first Heze proposal must carry converted Gloas parent requests without
  dropping old request types or accessing EIP-8015 removed fields.
- REST and Engine codec paths must retain both new lists and reject malformed,
  out-of-order, unsupported-fork and oversized request data.

## File Map

Paths below are relative to the repository root. Prefixes are exact:

- `M = ethereum/spec/src/main/java/tech/pegasys/teku/spec`
- `T = ethereum/spec/src/test/java/tech/pegasys/teku/spec`
- `F = ethereum/spec/src/testFixtures/java/tech/pegasys/teku/spec`
- `C = ethereum/spec/src/main/resources/tech/pegasys/teku/spec/config`

### Task 1: Heze Data Model, Configuration And Upgrade

**Create:**

- `M/datastructures/execution/versions/heze/ValidatorPqRegistrationRequest.java`
- `M/datastructures/execution/versions/heze/ValidatorPqRegistrationRequestSchema.java`
- `M/datastructures/execution/versions/heze/BuilderPqRegistrationRequest.java`
- `M/datastructures/execution/versions/heze/BuilderPqRegistrationRequestSchema.java`
- `M/datastructures/execution/versions/heze/ExecutionRequestsHeze.java`
- `M/datastructures/execution/versions/heze/ExecutionRequestsSchemaHeze.java`
- `M/datastructures/execution/versions/heze/ExecutionRequestsBuilderHeze.java`
- `M/datastructures/execution/versions/heze/ExecutionRequestsFieldsHeze.java`
- `M/datastructures/state/versions/heze/ValidatorPqRegistration.java`
- `M/datastructures/state/versions/heze/ValidatorPqRegistrationSchema.java`
- `M/datastructures/state/versions/heze/BuilderPqRegistration.java`
- `M/datastructures/state/versions/heze/BuilderPqRegistrationSchema.java`
- `T/datastructures/execution/versions/heze/ExecutionRequestsHezeTest.java`
- `T/genesis/GenesisGeneratorHezeTest.java`
- `C/presets/mainnet/heze.yaml`, `C/presets/minimal/heze.yaml`,
  `C/presets/gnosis/heze.yaml`, `C/presets/swift/heze.yaml`
- `ethereum/spec/src/test/resources/tech/pegasys/teku/spec/config/standard/presets/mainnet/heze.yaml`

**Modify:**

- `M/config/SpecConfigHeze.java`, `M/config/SpecConfigHezeImpl.java`,
  `M/config/builder/HezeBuilder.java`
- `M/datastructures/execution/ExecutionRequests.java`,
  `M/datastructures/execution/ExecutionRequestsBuilder.java`,
  `M/datastructures/execution/ExecutionRequestsSchema.java`
- `M/datastructures/execution/versions/gloas/ExecutionRequestsGloas.java`,
  `M/datastructures/execution/versions/gloas/ExecutionRequestsSchemaGloas.java`
- `M/datastructures/state/beaconstate/common/BeaconStateFields.java`
- `M/datastructures/state/beaconstate/versions/heze/BeaconStateHeze.java`,
  `MutableBeaconStateHeze.java`, `BeaconStateHezeImpl.java`,
  `MutableBeaconStateHezeImpl.java`, `BeaconStateSchemaHeze.java` in that folder
- `M/schemas/registry/SchemaTypes.java`, `SchemaRegistryBuilder.java`
- `M/schemas/SchemaDefinitionsHeze.java`
- `M/logic/versions/heze/forktransition/HezeStateUpgrade.java`
- `F/util/DataStructureUtil.java`, `F/util/BeaconStateBuilderGloas.java`
- `T/config/SpecConfigHezeTest.java`,
  `T/datastructures/state/beaconstate/versions/heze/BeaconStateHezeTest.java`,
  `T/logic/versions/heze/forktransition/HezeStateUpgradeTest.java`,
  `T/schemas/ProgressiveListLimitsSanityTest.java`

**Interfaces:**

- `ExecutionRequests` exposes `getBuilderDeposits()`, `getBuilderExits()`,
  `getValidatorPqRegistrations()` and `getBuilderPqRegistrations()` as typed
  lists, defaulting to empty where unsupported.
- `ExecutionRequestsSchema` exposes the four corresponding typed list-schema
  getters; unsupported schemas throw rather than decode newer request types.
- New builder methods accept `Supplier<List<ValidatorPqRegistrationRequest>>`
  and `Supplier<List<BuilderPqRegistrationRequest>>`, following existing
  supplier-based optional builder fields.
- Heze state getters return `SszList<ValidatorPqRegistration>` and
  `SszList<BuilderPqRegistration>`; mutable getters return `SszMutableList`.
  Add `required(BeaconState)` / `required(MutableBeaconState)` helpers.
- Heze config getters are `int getMaxValidatorPqRegistrationRequestsPerPayload()`
  and `int getMaxBuilderPqRegistrationRequestsPerPayload()`.
- SchemaDefinitionsHeze exposes the four container schemas and Heze requests.

- [ ] Add tests for 132/100-byte request records, invalid 63/65-byte validator
  material, seven active request fields, all request-list limits, and 1025
  stored registrations being valid state data.
- [ ] Add tests asserting state fields at indices 46/47, width 48, unchanged
  gaps, surviving Gloas field roots, and empty lists after upgrade.
- [ ] Add direct Heze genesis coverage for empty registrations, nonzero
  block-hash-derived RANDAO, populated validators, matching genesis body root
  and no removed-field-access errors.
- [ ] Add config tests asserting both defaults are 1024 and custom Heze
  overrides load without any FOCIL keys.
- [ ] Run `./gradlew :ethereum:spec:test --tests '*ExecutionRequestsHezeTest' --tests '*BeaconStateHezeTest' --tests '*HezeStateUpgradeTest' --tests '*GenesisGeneratorHezeTest' --tests '*SpecConfigHezeTest' --tests '*ProgressiveListLimitsSanityTest'`;
  confirm failure for missing functionality before production edits.
- [ ] Adapt the original containers/schema providers/config pattern with Heze
  naming, current indices and uncapped progressive state lists. Populate new
  fields in random fixtures; upgrade/genesis initialize them empty.
- [ ] Rerun the focused tests and existing Gloas schema/config tests; require
  zero failures.

### Task 2: Codec And Fork-Boundary Commitments

**Files:**

- Modify `M/datastructures/execution/ExecutionRequestsDataCodec.java`,
  `ExecutionRequestsSchema.java` in that folder.
- Modify `M/datastructures/blocks/blockbody/versions/gloas/BeaconBlockBodyBuilderGloas.java`
  and `versions/heze/BeaconBlockBodyBuilderHeze.java`.
- Modify `M/logic/versions/gloas/block/BlockProcessorGloas.java`,
  `M/logic/versions/heze/block/BlockProcessorHeze.java`,
  `M/schemas/SchemaDefinitionsHeze.java`.
- Extend `T/datastructures/execution/versions/electra/ExecutionRequestsDataCodecTest.java`
  using `@TestSpecContext` for Electra, Gloas and Heze rather than duplicating
  codec setup in a separate fork-only test.
- Create `T/logic/versions/heze/block/ParentExecutionRequestsRootTest.java`.
- Extend `T/datastructures/blocks/blockbody/versions/heze/BeaconBlockBodyHezeTest.java`.

**Interfaces:**

- Add `ExecutionRequests ExecutionRequestsSchema.convertFrom(ExecutionRequests source)`;
  copy all supported types and throw `IllegalArgumentException` if conversion
  would lose any nonempty list.
- Add protected `Bytes32 computeParentExecutionRequestsRoot(BeaconStateGloas state,
  ExecutionRequests requests) throws BlockProcessingException` to the Gloas
  processor; default returns the current root. Override in Heze.
- Heze schema definitions provide `ExecutionRequestsSchema<?> getPreForkExecutionRequestsSchema()`
  for the Gloas shape using the unchanged base request list schemas.

- [ ] Add codec round-trip tests for all seven types, omitted empty lists,
  exact record sizes, unknown types, duplicate/descending types, truncated
  records, unsupported pre-Heze decoding and the 1024/1025 boundary.
- [ ] Add conversion tests: Gloas-to-Heze retains five old lists; Heze-to-Gloas
  accepts only empty PQ lists; rejected conversion drops nothing silently.
- [ ] Add boundary tests for parent bid slots before, at and after the fork;
  skipped slots with a differing header epoch; pre-fork parent with nonempty
  PQ data; wrong-type roots; unchanged empty-parent checks.
- [ ] Add a real Heze-body-builder test that accepts Gloas parent requests and
  emits the Heze schema with the original five lists unchanged.
- [ ] Run the new tests and confirm the expected missing-feature failures.
- [ ] Extend the codec through schema-interface getters. Remove concrete
  five-field casts from the shared processing path. Convert parent requests
  through the receiving body's request schema during construction.
- [ ] Implement exclusive root selection in the Heze override using
  `state.getLatestExecutionPayloadBid().getSlot()`. Convert to the pre-fork
  schema only for a pre-Heze bid, wrapping lossy conversion as a block error.
- [ ] Rerun focused tests plus existing Electra codec and Gloas block tests;
  require zero failures.

### Task 3: Registration Processing And Lifecycle

**Files:**

- Create `M/logic/versions/heze/execution/ExecutionRequestsProcessorHeze.java`
  and `M/logic/versions/heze/helpers/BeaconStateMutatorsHeze.java`.
- Modify `M/logic/common/execution/ExecutionRequestsProcessor.java`,
  `M/logic/versions/heze/SpecLogicHeze.java`,
  `M/logic/versions/gloas/block/BlockProcessorGloas.java`.
- Modify `M/logic/versions/electra/helpers/BeaconStateMutatorsElectra.java`
  and `M/logic/versions/electra/execution/ExecutionRequestsProcessorElectra.java`.
- Create `T/logic/versions/heze/execution/ExecutionRequestsProcessorHezeTest.java`
  and `T/logic/versions/heze/helpers/BeaconStateMutatorsHezeTest.java`.
- Extend `T/logic/versions/heze/block/BlockProcessorHezeTest.java` and existing
  Electra mutator/execution-request tests for the extracted method.

**Interfaces:**

- Add `void processValidatorPqRegistrationRequests(MutableBeaconState state,
  List<ValidatorPqRegistrationRequest> requests)` and builder equivalent to
  the common processor, no-op before Heze; implement in the Heze processor.
- Add `void initiateValidatorConsolidation(MutableBeaconState state,
  int sourceIndex, int targetIndex)` in Electra's mutator and delegate the
  existing validated consolidation mutation to it.
- Heze mutator extends Gloas, overriding `initiateValidatorExit`,
  `initiateValidatorConsolidation` and `initiateBuilderExit` with the existing
  method contracts and registration removal.

- [ ] Add validator tests for pending/active eligibility, unknown keys,
  wrong address, `0x00`/`0x01` credentials, initiated exit and cross-validator
  key collisions. Invalid requests must leave the state root unchanged.
- [ ] Add self-overwrite tests retaining the first half and changing the
  second; shared second halves; rejected overwrite preserving the old key;
  old-key release and subsequent reuse within the same ordered batch.
- [ ] Add builder tests for unknown keys, wrong address, initiated exit,
  collisions, overwrite, same-key no-op and registration keyed by public key
  across builder-index reuse.
- [ ] Add removal tests for voluntary exit, slashing/ejection via the common
  exit mutator, full execution withdrawal, source consolidation and builder
  exit. Partial withdrawal/self-compounding, rejected consolidation and the
  consolidation target must retain registrations. Assert survivor ordering.
- [ ] Add a successful Heze block/parent-payload processing test with PQ and
  legacy execution deposit requests, asserting registration/deposit effects
  and no EIP-8015 access errors. Cover earlier request types exiting an entity
  before its PQ request is considered in that payload.
- [ ] Add same-payload tests where a compounding switch enables registration,
  a queued validator deposit does not yet create a registrant, an applied
  builder deposit does, and removal releases a key before PQ processing.
- [ ] Run the new focused tests; confirm missing registration behavior fails.
- [ ] Adapt batch-local key-owner and registration-position maps from the
  original work, preserving current spec order and allowing validator
  self-overwrite. Do not add persistent state caches.
- [ ] Extract Electra consolidation mutation without changing its result,
  install Heze mutators/processor, and dispatch both PQ types after existing
  parent-payload requests in the shared import/production path.
- [ ] Run `./gradlew :ethereum:spec:test :ethereum:spec:propertyTest :ethereum:statetransition:test :beacon:validator:test`;
  require no regressions.

### Task 4: API And Engine Integration

**Files:**

- Envelope schemas under `M/datastructures/epbs/versions/gloas/`.
- Registry and Heze schema definitions from Task 1.
- `data/beaconrestapi/src/main/java/tech/pegasys/teku/beaconrestapi/handlers/v1/beacon/PostExecutionPayloadEnvelope.java`
- `data/beaconrestapi/src/main/java/tech/pegasys/teku/beaconrestapi/handlers/v1/validator/GetExecutionPayloadEnvelope.java`
- Matching handler tests, OpenAPI snapshots, config response fixture and
  produce-block fixtures in beaconrestapi and validator/remote.
- `ethereum/executionclient/src/test/java/tech/pegasys/teku/ethereum/executionclient/methods/EngineGetPayloadV6Test.java`
- `T/logic/versions/gloas/execution/ExecutionPayloadVerifierGloasTest.java`
- `T/datastructures/execution/ExecutionPayloadBlockHashCalculatorTest.java`
- Existing execution-layer request/response tests and
  `ethereum/executionlayer/src/main/java/tech/pegasys/teku/ethereum/executionlayer/MilestoneBasedEngineJsonRpcMethodsResolver.java`
  only if a current-spec method mismatch is demonstrated.

**Interfaces:**

- Envelope schema constructors accept a milestone-specific container name
  where needed, preserving existing Gloas names.
- REST POST selects schema from the requested consensus version and REST GET
  selects from the envelope slot, retaining existing validation/error behavior.
- Engine request encoding and decoding use the Heze codec from Task 2, without
  a new engine-method version just for registration.

- [ ] Add Gloas/Heze-parametrized POST and GET tests carrying nonempty PQ lists
  only at Heze, including JSON and SSZ and mismatched consensus-version errors.
- [ ] Add Engine round-trip coverage demonstrating both new request prefixes
  reach getPayload/newPayload without dropping existing types, and that
  registration data changes the execution payload's requests hash.
- [ ] Run those focused tests and confirm hard-coded-Gloas or missing-field
  failures before implementation.
- [ ] Adapt milestone-specific envelope schema selection and naming from
  #11649, without adding a new REST consensus version. Update POST request
  documentation for both envelope-only and envelope-with-blob-data modes.
- [ ] Regenerate OpenAPI fixtures by temporarily exporting the sorted parsed
  Swagger `components.schemas` and `paths` from `OpenApiIntegrationTest`
  using its existing mapper into the integration `schema/` and `paths/`
  resources. Remove the temporary exporter and rerun all three OpenAPI tests.
  The current helper emits only the first differing fixture, so repeated
  manual replacement is not the generation method.
- [ ] Refresh produce-block fixtures; verify no EIP-8015 fields return and
  Gloas snapshots are unchanged except where shared responses gain Heze.
- [ ] Run `./gradlew :ethereum:executionclient:test :ethereum:executionlayer:test :data:beaconrestapi:test :data:beaconrestapi:integrationTest :validator:remote:integrationTest :networking:eth2:integrationTest`;
  inspect any environmental failures separately.

### Task 5: Reference Vectors, Specrefs And Final Verification

**Files:**

- `eth-tests/src/main/java/tech/pegasys/teku/ethtests/TestFork.java`
- `eth-tests/src/main/java/tech/pegasys/teku/ethtests/finder/ReferenceTestFinder.java`,
  `TestDefinition.java` in that folder
- `eth-reference-tests/src/referenceTest/java/tech/pegasys/teku/reference/common/operations/OperationProcessor.java`,
  `DefaultOperationProcessor.java`, `OperationsTestExecutor.java` in that folder
- `eth-reference-tests/src/referenceTest/java/tech/pegasys/teku/reference/phase0/ssz_static/SszTestExecutor.java`
- `eth-reference-tests/src/referenceTest/java/tech/pegasys/teku/reference/Eth2ReferenceTestCase.java`
- `eth-reference-tests/src/referenceTest/java/tech/pegasys/teku/reference/SszMaxLengthFixtures.java`
  only for reproduced SSZ-early-rejection cases
- `eth-tests/src/test/java/tech/pegasys/teku/ethtests/finder/ReferenceTestFinderTest.java`
- `specrefs/.ethspecify.yml`, `constants.yml`, `containers.yml`, `functions.yml`,
  `presets.yml` where new implementation anchors apply

**Interfaces:**

- `TestFork.HEZE` maps to `SpecMilestone.HEZE` and directory `heze`.
- Operation executors dispatch the two new request containers to the Task 3
  processor. SSZ static executors resolve all four schemas from Heze.
- Preserve tagged `refTestVersion`; generated vectors use
  `-Dteku.ref-test.root-dir=<pinned-source>/reftests`.

- [ ] Add finder/executor tests proving Heze discovery and both PQ operation
  suites are selected, while existing fork selection is unchanged; run red.
- [ ] Wire Heze discovery, schemas, fork transitions and operation dispatch
  using the existing framework and no additional milestone. Existing
  `ForkUpgradeTestExecutor` pre-state selection and
  `TransitionTestExecutor` Heze scheduling already work; retain them.
- [ ] Generate minimal Heze vectors from an isolated source snapshot of the
  pinned consensus-specs commit using
  `make test fork=heze preset=minimal reftests=true`. Do not switch or modify
  the user's consensus-specs checkout to generate them.
- [ ] Run `./gradlew :eth-tests:test --tests '*ReferenceTestFinderTest' --tests '*ReferenceTestRootTest'`,
  then `./gradlew :eth-reference-tests:referenceTest -Dteku.ref-test.root-dir=<pinned-source>/reftests --tests 'tech.pegasys.teku.reference.heze.*'`.
  Inspect discovery output to ensure Heze actually ran. Do not use the
  class-level-disabled manual runner as evidence of execution.
- [ ] Triage failures individually. Register oversized fixtures only after
  verifying the correct deserialization limit rejects them. Retain narrow
  known-issue exclusions only with reproduced failure and issue references.
  Do not suppress new registration/upgrade/boundary failures.
- [ ] Add stable specref anchors for the new containers, presets/constants,
  registration functions, mutators, upgrade and execution-request limits.
  Refresh the pinned ethspecify snapshot only when needed and available;
  report any target-snapshot mismatch explicitly.
- [ ] Run `ethspecify process --path=specrefs` and
  `ethspecify check --path=specrefs`. Inspect generated diffs and duplicate
  names; do not retain exceptions for implemented items.
- [ ] Run `./gradlew spotlessApply`, inspect scope of formatting changes, then
  `./gradlew spotlessCheck test propertyTest integrationTest` and
  `./gradlew build`, recording failures and completed coverage accurately.
- [ ] Obtain a fresh whole-change review for consensus rules, pre-Heze
  regressions and missed API/codec paths; address actionable findings and
  rerun affected tests.
- [ ] Summarize implementation, exact tests and any remaining environment or
  interop limitations. Do not commit, push or open a PR.
