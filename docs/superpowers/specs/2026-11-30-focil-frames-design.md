# FOCIL and Frames Backport

## Intent

Backport consensus-specs PR #5772 and execution-apis PR #960 onto the existing
FOCIL branch based on consensus-specs v1.7.0-beta.5. Preserve Gloas behavior,
avoid unrelated fork changes, and do not commit.

Source revisions: consensus-specs `c2165bc5ff1ac73a76536a4eb4737df821850830`
and execution-apis `6d6e43df31f4541d90ec452576c5d2e32341234f`.
Generated specrefs remain pinned to the existing base; implementation anchors
are maintained when a backported helper replaces a base helper.

## Approach

Keep transaction semantics in the EL. Replace flattened inclusion transactions
with committee-position-ordered transaction lists, preserving duplicates and
empty positions. Add bounded omission claims to Heze envelopes and commit their
SSZ root in Heze bids. Obtain claims with getPayloadV7 and forward the revealed
claims unchanged with newPayloadV6.

The alternative #5698/#911 verdict model is outside this backport. Preserve the
existing fork-choice satisfaction model, including FCU verdicts, as in #960.

## Contracts

- Exactly one inclusion list per committee position at the Heze Engine boundary.
- Missing, equivocating and filtered untimely members produce empty positions.
- Repeated committee members repeat their original list; no CL deduplication.
- OmissionClaim contains transaction_hash: Bytes32 and evaluation_index: uint64.
- MAX_OMISSION_CLAIMS is a preset with value 4096.
- Heze bids append omission_claims_root; Heze envelopes append omission_claims.
- Empty claims commit to the empty bounded list's SSZ root, not Bytes32.ZERO.
- Both gossip and non-gossip imports verify the commitment.
- EL alone interprets claims, transaction profiles and VERIFY budgets.
- Blinding, storage and slot extraction support both envelope versions.
- Gloas retains its existing schemas, signatures and Engine method versions.

## Verification

Exercise SSZ round trips and limits, fork upgrades, committee ordering and
placeholders, duplicate preservation, Engine JSON encodings and method routing,
commitment mismatch rejection, and local build/reveal/import claims propagation.
Run affected module tests, integration tests and formatting checks. Record any
verification blocked by the environment.
