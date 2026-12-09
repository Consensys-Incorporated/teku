# Explicit Heze Request Boundary Implementation Plan

> **For agentic workers:** Use superpowers:executing-plans for this small inline refactor.

**Goal:** Replace generic execution request conversion with explicit Heze boundary handling.

**Architecture:** The Heze body builder upgrades stored Gloas requests. The Heze
block processor reconstructs only pre-Heze commitments after rejecting PQ data.
Common schemas and the Gloas builder do not perform conversion.

**Tech Stack:** Java 25, Gradle, JUnit 5, AssertJ.

**Spec:** `docs/superpowers/specs/2026-12-08-heze-request-boundary-design.md`

## Global Constraints

- Preserve the current branch and staged work; no commits or pushes.
- Use existing concrete schema factories, proper imports, and final locals.
- This is a behavior-preserving refactor, using the existing tests' refactor phase.

## Review Focus

- All five nonempty legacy request lists survive upgrade and commitment hashing.
- Validator-only PQ requests cannot be hidden in a pre-Heze commitment.
- Builder-only PQ requests cannot be hidden in a pre-Heze commitment.
- Already-Heze requests retain both PQ lists.
- Skipped slots do not change parent-bid-based fork selection.

## Task 1: Localize Boundary Handling

Production files: `ExecutionRequestsSchema`, `BeaconBlockBodyBuilderGloas`,
`BeaconBlockBodyBuilderHeze`, `BlockProcessorHeze`, `SchemaDefinitionsHeze`.
Test files: `ExecutionRequestsHezeTest`, `BeaconBlockBodyHezeTest`,
`ParentExecutionRequestsRootTest`, `BlockFactoryGloasTest`.

Interfaces: remove `convertFrom`; add private
`ExecutionRequests upgradeParentExecutionRequests(ExecutionRequestsSchemaHeze schema)`
in the Heze body builder; return `ExecutionRequestsSchemaGloas` from
`getPreForkExecutionRequestsSchema`.

- [x] Run the four named test classes as a green baseline.
- [x] Move converter assertions to boundary behavior tests; independently assert
  PQ-list rejection and use independently constructed Gloas expected roots.
- [x] Remove the shared converter and implement the two explicit local operations.
- [x] Run the spec, statetransition, and beacon validator unit suites plus formatting.
- [x] Review the focused diff, check no converter calls remain, and stage only
  implementation/test changes. Leave design notes untracked.

## Results

Both the original and strengthened boundary tests passed before the production
refactor. Afterward, the full spec, statetransition, and beacon validator unit
suites passed: 6652 cases, 173 skipped, no failures or errors. Targeted Java
Spotless checks and staged whitespace checks passed. A fresh read-only reviewer
found no issues in the nine-file refactor against the staged baseline.
No `convertFrom` calls remain in the affected modules. Implementation/test
changes are staged; no commits or pushes were made.

## Task 2: Remove Redundant Fields And Schema Check

Approved in chat after Task 1. Modify only `BlockProcessorHeze`,
`BeaconBlockBodySchemaHezeImpl`, and `BeaconBlockBodyBuilderHeze`.

- [x] Verify the base processor exposes both fields and required methods.
- [x] Run the existing Heze body builder and parent commitment tests as baseline.
- [x] Remove the two duplicate fields and assignments; use inherited fields.
- [x] Return `ExecutionRequestsSchemaHeze` from the body's parent schema getter
  and pass it directly to `upgradeParentExecutionRequests`.
- [x] Run affected tests and formatting, review the three-file diff, and stage
  only those Java files. Preserve the user's unstaged `BeaconStateFields` edit.

Task 2 verification: baseline boundary tests passed; then the full spec unit
suite, `BlockFactoryGloasTest`, and `:ethereum:spec:spotlessJavaCheck` passed.
The three-file diff was reviewed and staged, with a clean staged whitespace
check. The only remaining unstaged tracked file is the user's
`BeaconStateFields.java`. No commits or pushes.
