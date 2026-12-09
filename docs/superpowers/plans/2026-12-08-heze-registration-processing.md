# Heze Registration Processing Implementation Plan

> **For agentic workers:** Use superpowers:executing-plans for this extraction.

**Goal:** Extract part 2 onto the requested branch from the merged part 1.

**Architecture:** Copy processing-owned files from `814ccf9f54` onto
`b30528000a`. The data/config/transport APIs are already merged; only processing,
lifecycle hooks, wiring, and their tests are added.

**Tech Stack:** Java 25, Gradle, SSZ, JUnit.

**Spec:** `docs/superpowers/specs/2026-12-08-heze-registration-processing-design.md`

## Global Constraints

- Work in the current checkout on `hegota-devnet-0-registration-processing`.
- Preserve full source branch `hegota-devnet-0-pq-registration`.
- Keep included code identical to source unless a verified defect prevents it.
- Exclude reference-test, eth-tests, and specref changes.
- Stage code/tests only; keep documents untracked; no commits or pushes.
- Run Gradle invocations sequentially.

## Review Focus

- Heze factories must instantiate the new processor and mutator on all paths.
- Earlier request types must run before registration batches; exits must release
  registrations before subsequent requests in the same payload.
- Electra consolidation extraction must preserve pre-Heze state behavior.
- Rejected overwrites must not release old keys; ordering must remain stable.
- Lifecycle hooks must remove only the source/affected entity's registration.

## Task 1: Extract And Verify

**Files** (under `ethereum/spec/src/main/java/tech/pegasys/teku/spec/`):

- `logic/common/execution/ExecutionRequestsProcessor.java`
- `logic/versions/electra/execution/ExecutionRequestsProcessorElectra.java`
- `logic/versions/electra/helpers/BeaconStateMutatorsElectra.java`
- `logic/versions/gloas/block/BlockProcessorGloas.java`
- `logic/versions/heze/SpecLogicHeze.java`
- `logic/versions/heze/execution/ExecutionRequestsProcessorHeze.java`
- `logic/versions/heze/helpers/BeaconStateMutatorsHeze.java`

**Tests** (same package paths under `src/test/java`):

- `logic/versions/heze/execution/ExecutionRequestsProcessorHezeTest.java`
- `logic/versions/heze/helpers/BeaconStateMutatorsHezeTest.java`

**Interfaces:** Consume merged Heze registration containers/state/schema APIs.
Add default no-op registration batch methods before Heze; override in Heze.
Extract `initiateValidatorConsolidation` in the Electra mutator and extend it
along with exit hooks in the Heze mutator.

- [x] Confirm merged base and create the requested branch.
- [x] Run clean-base Electra/Gloas/config/parent-root tests.
  Expected: PASS.
- [x] Restore both Heze test classes from source and run them.
  Expected: missing processing API/class compilation failure.
- [x] Restore the seven production files from source.
- [x] Run both Heze tests plus Electra/Gloas regression tests.
  Expected: PASS.
- [x] Run the full unit suite, spec property suite, formatting, and unchanged
  reference-harness compilation (`-x generateReferenceTestClasses`).
  Expected: PASS, or separately diagnose/report environmental failures.
- [x] Review the staged extraction independently and address actionable defects.
- [x] Audit the nine included paths against source, excluded paths against base,
  source branch preservation, and staged whitespace. Expected: no mismatches.
- [x] Leave the nine files staged, documents untracked, and report verification.

## Verification Record

- Baseline focused suite passed in 11s.
- Test-first compilation failed with seven expected missing-method/class errors.
- New Heze processing/mutator tests and focused older-fork regressions passed
  after restoring production code (11s).
- Initial audit passed: nine staged files identical to source, all reference/
  eth-tests/specref changes excluded, source branch preserved, whitespace clean.
- Independent review found no actionable defects or extraction omissions.
- Full spec unit results: 2,800 cases, zero failures/errors, 18 skipped.
  Both new classes passed all 39 cases (33 processor, 6 lifecycle).
- Full unit run: 81 projects, 44,621 reported cases, 1,323 skipped, 16 failures.
  All failures are in RustKZGTest, caused by the existing macOS native library
  loader error: mis-aligned LINKEDIT content 'bind opcodes'. KZG/build/dependency
  sources are unchanged from the merged base, and KZG has no dependency on
  ethereum/spec. No source changes were made for this unrelated environment
  failure.
- Spec property suite passed all 177 cases.
- Formatting and existing reference-harness compilation passed.
- Final verification succeeded in 21s using `test -x :infrastructure:kzg:test`,
  the property suite, formatting, and reference-harness compilation with
  `-x generateReferenceTestClasses`. No failed tests were hidden by source edits.
- Nine files staged; documents untracked; no commits, pushes, or remote changes.
