# Heze Consolidation Hook Implementation Plan

> **For agentic workers:** Use superpowers:executing-plans for this refactor.

**Goal:** Keep consolidation mutation/logging in the processor and isolate PQ
cleanup in a Heze-only hook override.

**Architecture:** A protected post-success hook in the Electra processor is
no-op until Heze. Heze calls its existing registration-removal helper. The
Electra mutator is restored unchanged.

**Tech Stack:** Java 25, JUnit, Gradle.

**Spec:** `docs/superpowers/specs/2026-12-08-heze-consolidation-hook-design.md`

## Global Constraints

- Current branch: hegota-devnet-0-registration-processing.
- Preserve other staged registration work and untracked documents.
- No new logging or PQ-specific behavior in earlier forks.
- No reference-test/specref edits, commits, or pushes.
- Gradle invocations run sequentially; retain the known macOS RustKZG caveat.

## Review Focus

- Hook executes only after successful source-exiting consolidation.
- Rejections and credential switches leave registrations intact.
- Source removal preserves the target's registration and surviving list order.
- Same-payload registration can reuse the released source key.
- Electra mutation and logger category/message remain unchanged.

## Task 1: Refactor And Verify

Files: Electra processor/mutator, Heze processor/mutator/SpecLogic, both existing
Heze test classes, and a fork-parametrized consolidation request test class.

- [x] Add request-level Heze and cross-fork consolidation regression tests; run
  against the existing implementation. Expected: PASS (behavior-preserving).
- [x] Restore the original Electra mutation/logging, add its no-op hook, remove
  the old mutator method/override and direct helper-level test.
- [x] Run new Heze cleanup tests without the Heze hook override.
  Expected: FAIL because source PQ registrations remain.
- [x] Add the Heze hook override and typed mutator wiring; rerun focused tests.
  Expected: PASS.
- [x] Run unit/property verification, formatting, and existing reference-harness
  compilation; independently review the final diff. Expected: PASS except the
  separately documented native RustKZG environment issue.
- [x] Confirm Electra mutator matches b30528000a, stage the revised scope, check
  whitespace and source branch preservation, report results.

## Verification Record

- Existing implementation + new request-level tests: PASS, 13s.
- New default hook without Heze override: 12 cases, exactly 2 expected failures
  (source cleanup and same-payload key reuse); all earlier-fork cases passed.
- Heze hook installed + focused registration/mutator/older-fork regressions:
  PASS, 12s.
- Electra mutator restored exactly; Electra processor only adds six lines.
- Later part-3 specref mappings must point to the processor mutation/Heze hook,
  not the removed mutator consolidation helper.
- Independent read-only review: no actionable findings.
- Full spec unit suite: 2,811 cases, zero failures/errors, 18 skipped. All
  50 feature-class cases passed (8 cross-fork, 37 processor, 5 mutator).
- Broad unit verification: 80 projects, 44,593 reported cases, zero failures/
  errors, 1,321 skipped. The previously diagnosed native KZG module was explicitly
  excluded; no source change hides or fixes that separate environment failure.
- Spec property suite: all 177 cases passed. Formatting and unchanged
  reference-harness compilation passed. Broad build succeeded in 7m 33s.
- Only two test files changed during formatting. Post-format spec unit/property,
  formatting, and reference-compilation verification passed in 34s.
- Revised nine-file registration PR staged; Electra mutator removed from diff.
  Documents untracked. No commits or pushes.
