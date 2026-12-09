# Heze PQ Registration

## Intent

Implement the EIP-8483 consensus-layer registration feature for hegota-devnet-0
as one complete change, adapting Teku PRs #11649, #11855 and the applicable
reference-test handling from #11859. The user approved this scope in chat.

The authoritative target is consensus-specs
`5b3e787519c0e1a6a09219bd3c4d47bd75874547`, particularly
`specs/heze/beacon-chain.md` and `specs/heze/fork.md`. This includes the validator
self-overwrite correction in consensus-specs #5956.

## Goals And Constraints

- Integrate directly into `HEZE`, following `GLOAS`; add no `EIP8483` milestone,
  fork version, fork epoch, network option or REST consensus-version value.
- Preserve EIP-8015's removed fields and SSZ gaps and EIP-8365's existing
  withdrawal-credential behavior. Reintroduce no FOCIL behavior.
- Register opaque public PQ material: 64 bytes for validators, 32 for builders.
  No consensus signature changes, leanXMSS library, proof-generation tooling or
  execution-layer predeploy implementation are part of this change.
- Keep earlier milestones' schemas, request acceptance and transition rules
  unchanged.
- Follow Java 25, existing SSZ/schema-registry conventions, final parameters and
  locals, SafeFuture composition and the existing test framework.
- Work on the user's current branch. Do not commit, push or create a GitHub PR
  without a separate explicit request.

## Approaches

The selected approach is one PR containing schemas, state transition, boundary
handling, API integration and tests. This presents one valid fork implementation
for review and avoids first introducing obsolete behavior from the original
standalone EIP-8483 fork.

Stacked schema and processing PRs were considered. They reduce individual diff
size but leave an incomplete fork between merges and repeatedly touch shared
wiring. Blind cherry-picks were rejected because the old state layout and fork
hierarchy no longer match Heze.

## Data And Configuration

Add the four spec containers using existing `Pq` Java naming conventions and
`PQ` JSON container names:

- `ValidatorPqRegistrationRequest`: source address, BLS public key, 64-byte data;
  execution request type `0x05`, 132-byte record.
- `BuilderPqRegistrationRequest`: source address, BLS public key, 32-byte data;
  execution request type `0x06`, 100-byte record.
- `ValidatorPqRegistration`: validator index and 64-byte data.
- `BuilderPqRegistration`: builder public key and 32-byte data. Do not key by
  builder index because those indices can be reused.

Extend Heze execution requests to a seven-field progressive container. Add both
`MAX_*_PQ_REGISTRATION_REQUESTS_PER_PAYLOAD` presets with value 1024 and expose
them through Heze configuration and the REST config endpoint. Enforce request
limits with bounded progressive-list schemas, as existing operation limits are
enforced.

Append state fields at tree indices 46 and 47, following Gloas's
`payload_expected_withdrawals` and `ptc_window`. The state has active-field width
48 and retains gaps `(8, 9, 10, 28)`. Registration state lists are progressive
lists, not lists limited to 1024; 1024 limits requests per payload only.

Initialize both state lists empty at the Gloas-to-Heze upgrade and direct Heze
genesis. Preserve the latest execution payload bid verbatim at upgrade.

## Processing

Install Heze execution-request processing and mutators in `SpecLogicHeze`.
Process registration requests from the parent's payload after the existing
request types and before recording availability and the latest execution hash.
Both block import and block production must use this same path.

Validator requests are ignored for unknown validators, initiated exits,
credentials other than `0x02`, wrong source addresses, or a first 32-byte value
already registered by another validator. Pending validators are eligible.
Existing registrations can be overwritten in place. A validator's own key must
not cause rejection when only the second half changes. The second half is
opaque and need not be unique.

Builder requests require a known builder, no initiated exit, matching execution
address and unique 32-byte data. Existing registrations can be overwritten;
duplicate data is handled in the exact order specified by the target spec.
Invalid requests are ignored. Builder duplicate checking includes its own
current data; validator and builder key uniqueness are separate namespaces.

Preserve sequential batch semantics. Adapt the original port's batch-local
lookup maps rather than introducing persistent caches. On overwrite, release
the old key only after all checks pass, so a rejected request changes nothing.
Overwrite in place, append new registrations, and preserve surviving list order
on removal; map iteration or swap-removal must not change consensus state order.
Build batch lookup maps after earlier request types have mutated the state.
In particular, a same-payload compounding-credential switch can enable a
registration, a queued validator deposit does not immediately create a
validator, and an immediately applied builder deposit can create a registrant.

Remove registrations when a validator exit is actually initiated, on source
validator consolidation and on builder exit. This includes exits reached via
slashing, ejection and execution withdrawal requests, not just voluntary exits.
Extract the existing Electra consolidation mutation into a mutator method so
Heze can extend it without duplicating its validation and churn calculation.
Only a successful source-exiting consolidation removes its source registration;
self-consolidation credential switches, rejected requests and the target
validator's registration are unaffected.

## Fork Boundary And Cross-Module Integration

Provide schema conversion that retains all representable request fields and
rejects nonempty fields an older schema cannot represent.
Keep that rejection in conversion, without changing historical builder
semantics. Earlier-fork EL decoding must reject PQ request groups through
unsupported schema access, not silently drop them through optional builders.

For a full parent whose bid slot is before the Heze fork, require both PQ
request lists to be empty and verify the commitment with the Gloas request
schema. For a parent at or after the fork, require the Heze root. Do not accept
either root indiscriminately or use the latest block header's slot to decide
the commitment type. Empty-parent behavior remains unchanged.

Use the request interface in shared Gloas processing instead of casting Heze's
seven-field container to the concrete five-field Gloas container. Keep
Heze-specific root selection in Heze, behind a narrowly scoped shared hook.

Convert stored Gloas parent requests to the Heze schema when constructing a
Heze block. Ensure envelope REST handlers select the actual milestone's
schema, not hard-coded Gloas. Keep the existing Amsterdam Engine API versions
unless the target execution API specification requires a change.

## Verification And Delivery

Use failing focused tests before production changes for each task. Cover
schema bytes and field positions, config loading, codec errors and limits,
registration authorization and overwrite ordering, lifecycle removal, the
fork-boundary commitment, block production and API serialization.

Enable Heze reference discovery and operation/SSZ executors, then run vectors
generated from the pinned consensus-specs source. Do not change the published
reference-test release version until a compatible Heze release exists. Port
limit fixtures only when a vector is proven to be rejected by the correct SSZ
limit. Do not blanket-ignore registration, upgrade or boundary failures.

Regenerate OpenAPI snapshots using the repository's integration-test support.
Update specrefs with stable implementation anchors and retain exceptions only
where justified. Run focused module tests, formatting, integration tests,
reference tests and a broad build, reporting environmental failures separately.

Kurtosis interop, EL contract deployment and leanXMSS registration tooling
remain separate work. No GitHub PR is created by this implementation task.
