# Heze PQ Data And Transport Implementation Plan

> **For agentic workers:** Use superpowers:executing-plans for this extraction.

**Goal:** Extract the data/transport PR onto the requested branch without changing
the original implementation branch.

**Architecture:** Restore the approved data/transport files from `814ccf9f54`
onto `c06eb529a2`, leaving processing and reference infrastructure at the base.
Split `BlockProcessorGloas` so it supports Heze request objects and parent roots
but does not dispatch PQ registration requests yet.

**Tech Stack:** Java 25, Gradle, SSZ, JUnit, git.

**Spec:** `docs/superpowers/specs/2026-12-08-heze-pq-data-transport-design.md`

## Global Constraints

- Work on `hegota-devnet-0-pq-data-transport` in the current checkout.
- Preserve `hegota-devnet-0-pq-registration` at `814ccf9f54`.
- No commits, pushes, PR creation, or remote PR modifications.
- Keep tests with their implementation; leave design notes untracked.
- Do not claim this preparatory branch fully processes PQ registrations.

## Review Focus

- Source files must not depend on excluded registration processor/mutator classes.
- Existing five request types must work with seven-field Heze request objects.
- Pre-Heze commitments and nonempty PQ rejection must survive the fork boundary.
- REST/Engine transport must preserve PQ lists and reject unsupported forks.
- OpenAPI and remote-client fixtures must match the extracted schemas.

## Task 1: Extract And Verify

Files: all source-vs-base changes except `eth-reference-tests/**`, `eth-tests/**`,
`specrefs/**`, and the following processing-owned files:

- `ExecutionRequestsProcessor.java` (common execution interface).
- `ExecutionRequestsProcessorElectra.java` and `BeaconStateMutatorsElectra.java`.
- `SpecLogicHeze.java`, `ExecutionRequestsProcessorHeze.java`,
  `BeaconStateMutatorsHeze.java`.
- `ExecutionRequestsProcessorHezeTest.java` and `BeaconStateMutatorsHezeTest.java`.

Shared file: `BlockProcessorGloas.java`; omit only the new validator/builder PQ
dispatch calls.

Interfaces: retain the base `ExecutionRequestsProcessor` API and Heze logic
factories; introduce data/schema/codec additions from the source branch.

- [x] Create the requested branch from `hegota-devnet-0`.
- [x] Run existing Heze config/body/upgrade tests against the clean base.
- [x] Restore the data/transport tests first and observe missing-feature failures.
- [x] Restore the included implementation/resources from the source commit.
- [x] Remove the PQ registration dispatch hunk from `BlockProcessorGloas`.
- [x] Run affected unit/property tests, API integrations, reference compilation,
  formatting, and whitespace checks.
- [x] Review the extraction independently and fix any dependency/coverage gaps.
- [x] Compare included/excluded paths against base/source, stage the extraction,
  and report the source branch preserved and all verification caveats.

## Verification Record

- Clean-base Heze config/body/upgrade tests passed.
- Test-first run failed at test-fixture compilation with seven missing PQ
  data/schema API errors, before restoring production code.
- Focused schema/config/state/genesis/upgrade/parent-root tests passed.
- Six affected unit suites reported 8,241 cases, zero failures/errors, and
  211 skips. Spec property suite passed all 177 cases.
- Independent read-only review found no actionable extraction-induced issues.
- Formatting passed without tracked changes. REST/OpenAPI integrations passed
  7 cases. Remote block-production integrations reported 108 cases, zero
  failures/errors, and 58 skips. Networking integrations passed all 148 cases.
- Reference harness compiled with `-x generateReferenceTestClasses`; class/vector
  generation belongs to the later reference-test PR.
- Byte-comparison audit: 82 included paths match the source except the deliberate
  Gloas PQ-dispatch omission; 23 excluded paths match the base. Original source
  branch remains at 814ccf9f54. All included paths staged; docs remain untracked.
- Final formatting/integration/reference-compilation build succeeded in 3m 13s.
- No commit, push, PR creation, or remote PR modification performed.
