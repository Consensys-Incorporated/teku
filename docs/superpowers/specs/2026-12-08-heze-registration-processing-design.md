# Heze Registration Processing Extraction

Approved in chat: extract part 2 of the three-PR split of PR #11934.

## Scope

Base: `b30528000a` on `hegota-devnet-0`, including data/transport PR #11935.
Source: `814ccf9f54` on `hegota-devnet-0-pq-registration`.
Target branch: `hegota-devnet-0-registration-processing`, current checkout.

Copy the nine processing-owned source/test files from the full implementation:
the common execution-request processor API, Electra processor and mutator,
Gloas parent-payload dispatch, Heze logic wiring, Heze processor and mutator,
and both Heze processing/mutator test classes.

Keep source behavior unchanged: validator and builder authorization, overwrite
and sequential-batch uniqueness rules, registration processing after the existing
request types, and registration cleanup on validator exit/consolidation and
builder exit. Pre-Heze processing remains unchanged. The Electra consolidation
mutation moves into the mutator so Heze can extend its lifecycle behavior.

Exclude all reference-test harness, eth-tests, and specref changes; these belong
to part 3. Preserve the original full branch and existing untracked documents.
Stage the extraction only; do not commit, push, create a PR, or modify remotes.

The original processing requirements and pinned spec target are documented in
`2026-12-08-heze-pq-registration-design.md`. No new signature verification,
leanXMSS dependency, or execution-layer contract implementation is included.

## Verification

Run existing Electra/Gloas processing and mutator tests plus Heze config and
parent-root tests before extraction. Restore both new test files first and
observe missing-feature failure, then restore production code and run the
focused suite. Verify the full unit suite, spec property tests, relevant block
production/state-transition consumers, formatting, and reference-harness
compilation without generating new reference cases.

Independently review the extraction and mechanically compare included paths with
the source, excluded paths with the base, and the preserved source branch.

## Approved Follow-up

The user subsequently approved replacing the Electra mutator consolidation
extraction with a post-success processor hook. Electra mutation/logging remains
in its processor, its mutator is unchanged, and only Heze's hook removes the PQ
registration. This supersedes the source-identical consolidation placement
above; see `2026-12-08-heze-consolidation-hook-design.md`. Registration rules
remain unchanged and request-level cross-fork regression tests now cover it.
