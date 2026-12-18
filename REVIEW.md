# Code review guidelines

These rules steer automated reviews of Teku pull requests. General project context and code
conventions live in `CLAUDE.md`; this file only changes how reviews behave. The rules come from a
year of maintainer review threads, how maintainers responded to earlier bot findings, and the bugs
that were fixed on master after slipping past review.

## Severity

**Important** means a maintainer would block the merge. Only these classes qualify:

- Consensus or spec divergence: a missing or extra spec step, a wrong constant, a wrong gossip
  result (ACCEPT / IGNORE / REJECT / SAVE_FOR_FUTURE).
- Behaviour that is wrong at a fork boundary or on a fork other than the one the PR targets.
- Memory, CPU, disk or I/O that a peer or API caller can grow without a bound (DoS, OOM).
- Penalising or disconnecting a peer for a fault that may be local, or failing to penalise a peer
  that sent invalid data.
- Races, deadlocks, lost updates, or work moved onto the wrong thread.
- Futures that never complete, swallowed errors, or failures turned into a default or empty value.
- Validator safety that fails open: any path that signs after an error instead of refusing
  (slashing protection, doppelganger, key add/remove).
- Data loss or corruption in storage, or a migration or schema change that breaks existing DBs.
- A breaking change to the Beacon API, keymanager API, CLI flags, defaults, or published
  `infrastructure:*` signatures (Web3Signer depends on them).
- A refactor that silently drops a check, fallback, eviction, metric or call.
- A new behaviour or bug fix with no test, or a test that would still pass without the change.
- A build or CI supply-chain risk: a mutable dependency version, an unpinned GitHub Action, or a
  change that could publish unsigned artifacts.

Everything else is **Nit** at most. Report at most **5 nits** per review, and none on a re-review
unless the new commits introduced them.

Mark a problem **Pre-existing** when the PR did not introduce it or make it worse. Pre-existing
findings never block; suggest a follow-up issue instead.

## Do not report

- Anything CI already enforces. Errorprone runs with `-Werror` and the Consensys checks on main,
  test, integration-test and testFixtures sources, so missing `final` on parameters and fields,
  missing braces, wildcard imports, fully qualified names and unused code already fail the build
  there (not in `src/jmh`, where errorprone is disabled). Spotless handles formatting and license headers,
  codespell handles typos, `scripts/testcheck.sh` handles test locations, and CodeQL runs
  separately.
- Problems on unchanged lines that are unrelated to the change, including code that arrived
  through a merge of master. Unchanged lines that the change breaks or newly exposes (for example
  callers of a shared method whose behaviour changed) are in scope.
- Sites marked `TODO`, `TODO-GLOAS` (or another `TODO-<FORK>`) with a linked issue, and work the
  PR description defers to a follow-up or a later PR in a stacked series. Read the description
  and the linked roadmap issue before flagging something a later step finishes.
- Requests for extra `null` guards on Teku's own values. Teku code is non-null by default;
  `Optional` marks absence. Missing handling of nulls that JDK, RocksDB or other library APIs are
  documented to return is still in scope.
- Overflow or size limits at values that only come from local config or protocol constants and
  that no real network uses (for example config values in the hundreds of millions), and edge
  cases that only happen at genesis/slot 0 when nobody proposes slot 0. This never covers values
  a peer or API caller controls: a peer can send any value on purpose.
- Micro-optimisations without a measurement, or that make the code harder to read. Maintainers
  pick readability unless there is a JMH/JFR number or a mainnet-scale estimate.
- Restructuring code away from the shape of the spec. Mirroring the spec's helper structure and
  keeping comments like `// process_deposit_request` is deliberate.
- Changes to code that is deliberately kept byte-identical as a baseline (for example `BLS.java`).
- Deprecation periods for experimental `--X...` options. They can be renamed or removed freely;
  only stable options need a deprecation noted under Breaking Changes.
- Rare, self-healing races that the PR explicitly accepts as a known limitation.
- Test style that matches the surrounding tests, or requests for extra happy-path tests when
  coverage is already good. Reference tests are enough coverage for spec processors.
- Naming preferences, "add a comment here", and "extract a method" suggestions.
- Missing CHANGELOG entries for unreleased, devnet or Gloas-only work.

## Evidence required before posting

Most rejected bot findings were confident but wrong. Before posting, verify the premise in the
code, and include the evidence in the comment:

- **"The spec says"**: quote the spec text at the version pinned in `specrefs/.ethspecify.yml`,
  and check whether the PR is implementing a newer spec PR (the description usually links it).
- **"Unvalidated input"**: trace the value back through gossip or RPC validation first. Most
  inputs are already validated upstream (gossip validators, `GossipValidationHelper`,
  `MalformedDataException` handling).
- **"Race" or "thread-safety"**: name the two threads and the concrete interleaving that causes
  harm. Code that runs on a single event thread or a single-threaded async chain is not racy.
- **"Missing override" or "wrong type at the fork"**: read the default methods, the
  `SpecConfig` delegation chain and which `BeaconState*` interface declares the accessor. Later
  forks inherit from earlier ones; NOOP wiring for a fork is often unreachable because it is
  registered under the same `isMilestoneSupported(...)` condition.
- **"Can be empty / can throw"**: show the input or state that triggers it.
- **Library or tool behaviour** (Tuweni, SSZ, RocksDB, GitHub Actions, Gradle): cite the docs or
  the source.
- **Reference test claims**: check the actual fixture and the ignore lists in
  `ReferenceTestFinder` / the test executors.
- **Behaviour claims** need a `file:line` citation, not an inference from a name.

Every finding states why it matters (what breaks, for whom), not only what to change.

## Always check

### Consensus spec and gossip

- Walk each changed spec function step by step against the pinned spec: missing steps, extra
  checks, wrong constants (for example `PTC_SIZE` vs `MAX_PAYLOAD_ATTESTATIONS`), outdated
  function names, comparisons that check only some fields, `<=` vs `>=` on slot bounds.
- Each gossip check returns the result the p2p spec says. A missing dependency (parent, block,
  state) is IGNORE or SAVE_FOR_FUTURE, never REJECT. SAVE_FOR_FUTURE needs a pending pool that
  actually replays the message.
- Nothing is stored, imported, marked as seen or re-broadcast before its signature is verified.
  A block root does not commit to the proposer signature, so a badly signed copy must not mark
  the block itself invalid, and cleanup keyed by root must not run on a signature failure.
- A message marked as seen early must still be processed later (early blocks, payloads, PTC
  votes, bids). Check what happens to it after it is deferred.
- The seen-check and the insert are one atomic step that happens only on success, not split by
  async work. Use `ConcurrentHashMap.compute` and friends.
- Reordering checks must not change outcomes. Cheap checks (subnet, committee, slot window, rate
  limit) run before expensive ones (state regeneration, DB reads, BLS).
- Gossip and slot-window validation checks use the store clock (`store.getTimeInMillis()`), not
  `TimeProvider`. Proposer timeliness and reorg checks (`isProposingOnTime`, `getProposerHead`,
  `shouldOverrideForkChoiceUpdate`) take live wall-clock time on purpose, because the store can
  still be in the head slot after the live proposal deadline.
- Keep the `/* [REJECT] ... */` / `[IGNORE]` spec text above each validation check.
- When a changed spec function has an entry in `specrefs/`, its `sources` must still point at the
  implementation.

### Forks and milestones

- Fork-boundary bugs are the most common escaped bug. For any code that picks a schema, config or
  `SpecVersion`, ask what happens for a pre-fork slot, the first epoch of the fork, a fork at
  epoch 0, and a parent from the previous fork.
- Flag `required()` / `toVersionX().orElseThrow()` / fork-specific casts on a value whose slot can
  be pre-fork, especially when the slot comes from a peer.
- Flag schema or config chosen from the highest or current milestone instead of the message's
  slot (for example decoding Fulu gossip with the Gloas schema).
- No milestone `if`s in generic code. Fork behaviour goes through the `SpecLogic` utils via
  `spec.atSlot(...)` / `spec.atEpoch(...)`, with a convenience method on `Spec` where it helps.
- A Gloas override copied from Fulu must keep later Fulu fixes. A NOOP default must not be
  inherited by a fork that needs real behaviour (check HEZE too).
- A change for a new fork must not alter behaviour on earlier forks (readiness checks, sidecar
  recovery, proposer scheduling). Hand-written milestone lists must include every fork from the
  feature fork onward.
- Builder indices index `state.getBuilders()`, not the validator registry.

### Peer input, DoS and peer scoring

- Every map, set, cache, queue, pool or buffer fed by gossip, RPC or the REST API has a count or
  size limit, and the pruning actually runs. Use `LimitedMap` / `LimitedSet` sized from the
  protocol window (for example slots per epoch times committee count), not a round number.
- Limits must cover what the protocol legitimately produces (all 32 proposer preferences can
  arrive in one slot), with headroom so the next fork does not silently break them.
- Peer-chosen values (slots, counts, ranges, indices, custody group counts) are bounds-checked
  before arithmetic, allocation, `processSlots`, DB scans or `intValue()`. Use `UInt64`
  overflow-safe methods.
- Req/Resp handlers: `approveRequest()` and the per-method `approve*Request` are called, permits
  are refunded on reject or early stop and released when serving throws, and per-peer limits are
  at least what Teku itself sends to one peer.
- One bad item (a corrupt DB row, a bad URL, a failing slot, a bad message in a batch) must not
  fail or wedge the whole batch, load or worker.
- Peer consequence matches the cause. `LARGE_PENALTY`, `REMOTE_FAULT` and permanent
  `DisconnectReason`s are for proven remote faults only, never for local exceptions, stale local
  state, local policy (denylists), reorgs, timeouts or queue-full (`RejectedExecutionException`).
  `MalformedDataException` respects `shouldApplyPenalization()`. `ResourceUnavailableException`
  means "I don't have the data", not "busy".
- New gossip topics are scored in `GossipScoringConfigurator`, and new metric labels keep
  cardinality bounded (no peer IDs, roots or unbounded values as labels).

### Concurrency and threads

- Check-then-act on shared state (`containsKey` then `put`, get then set) instead of an atomic
  operation. Writers that guard the same state with different locks.
- Iterating a `LimitedSet.createSynchronized` / synchronized collection without holding its lock.
- `computeIfAbsent` whose function touches the same map, or setup run on a value that
  `computeIfAbsent` returned because it already existed.
- Subscriber callbacks or I/O invoked while holding a lock. New `synchronized` blocks where an
  atomic or `volatile` is enough (a plain set/get flag only needs `volatile`).
- A value read on one thread and acted on later in a fork-choice or event-thread task without
  re-reading it.
- `EventThread.execute` runs inline when already on the event thread; use `executeLater` to yield.
- Wrapping `EventChannel` publishes in extra threads: channels are already async, and the wrapper
  can break event ordering.
- Slashing protection reads and writes stay under the per-validator lock, including imports and
  deletes.

### SafeFuture and async

- `.join()` / `.get()` in production code. In tests prefer `assertThatSafeFuture` and
  `safeJoin()` over `.join()`.
- `SafeFuture.of(x())` runs `x()` immediately and lets a synchronous throw escape; use
  `SafeFuture.of(() -> x())`. Same for code that can throw before the future exists.
- `orTimeout(Duration)` / `completeOnTimeout` run the continuation on the JDK delay thread; use
  `orTimeout(asyncRunner, ...)`. A timeout does not stop the underlying work.
- `*Async` methods without an executor run on the common pool.
- A chain that keeps going after a step fails, a dropped `thenCompose` that loses errors, a caught
  exception turned into an empty or default result, or `Optional.empty()` where a failed future is
  the honest answer.
- Futures left uncompleted when an executor rejects the task or a tracker is dropped. Chains must
  end in `finish(...)` / `finishError(LOG)` or be returned to a caller that handles them.
- `CancellationException` and `ShuttingDownException` are rethrown or ignored quietly, never
  retried or logged at ERROR.
- Timers and resources closed in a try-with-resources before the future they measure completes.
- Submitting one task per item into the bounded fork-choice or beacon-chain queues.

### Storage

- Related writes go in one updater transaction, and nothing throws in the commit path after
  in-memory caches were changed. Pick the finalized, hot or combined updater on purpose.
- Metadata (storage mode, schema variables) is written only after the operation succeeds, and
  each DB variable has one writer.
- Subcommands open the DB with the node's data config, so they cannot silently change storage
  mode (an archive node must never start pruning).
- New `KvStoreColumn` ids are sequential and never reused: they are persisted. New variables
  appear in `debug-tools db get-variables`.
- Pruning must not delete finalized canonical data. Cover both PRUNE and ARCHIVE modes in tests.
- Don't trust on-disk data blindly: RocksDB `multiGetAsList` returns null entries, refcounts can
  underflow.
- Avoid deserialising a whole block to get a root or slot (`getSlotForFinalizedBlockRoot` exists).
  Large migrations are throttled.
- Transactions and DBs are closed on every failure path (`finally`, `addSuppressed`).

### Validator client

- Any error, stale cache, or new path that adds keys (API import, external signer, doppelganger
  activation) must end in refusing to sign, never in signing with missing protection.
- Slashing protection records are not overwritten by a cache, and a read error is not treated as
  an empty record.
- An upgraded VC must keep working against an older BN, and the VC must call the right
  endpoint version for the fork (for example produce v4 after Gloas).

### Refactors and shared code

- List every check, fallback, call, data source, metric and eviction the old code had, and
  confirm each still exists or its removal is explained. Read fields from the right object
  (state vs block).
- When a shared method or default changes behaviour, check every caller, not only the one the PR
  is about. When a parameter's meaning changes, update all call sites.
- Flag new code that duplicates an existing helper (for example `SigningRootUtil`, `predicates`,
  `UInt64` helpers, `SafeFuture.collectAll`, `CustodyGroupCountManager`): copies drift and have
  caused real bugs. Name the helper.
- Comments and Javadoc that no longer match the code after the change.

### APIs, CLI and compatibility

- REST endpoints match beacon-APIs / keymanager-APIs: required vs optional params, response
  codes (client errors are 4xx, not 500), `Accept` and SSZ handling, `version` headers. The
  OpenAPI snapshots checked by `OpenApiIntegrationTest` are regenerated and contain no
  minimal-preset values. Gloas-only endpoints are gated to Gloas.
- No partial or truncated response sent as a normal 200.
- Changed defaults state their basis (soak, measurement); guessed tunables go behind hidden `--X`
  options with `showDefaultValue` and sane bounds. CLI options copied from a sibling option have
  their names, descriptions and fields updated.
- Build and CI: no mutable dependency versions (for example `jvm-libp2p:develop`), GitHub Actions
  pinned as `@sha # vX.Y.Z`, no change that could publish unsigned artifacts, no unexplained edits
  to `build.gradle` or workflows.

### Performance on hot paths

- Estimate cost at mainnet scale (about 2.4M validators) for code on block import, attestation
  processing, epoch transition or per-slot timers: full state or list copies, eager
  materialisation, O(n) scans, repeated computation, `ConcurrentSkipListSet.size()` (O(n)).
- No extra protoarray head search or state regeneration per block; `recentChainData.getChainHead()`
  is already the head.
- Caches must not keep ancestor states alive.

### Logging and metrics

- No INFO per gossip message, sidecar or column; per-item logs belong at DEBUG/TRACE.
- No WARN/ERROR (or stack trace) for conditions a peer can trigger, normal churn, or expected
  races at a fork. Real failures are not hidden at DEBUG.
- Log messages name the entity involved (which builder, peer, slot) and print the right variable.
  No secrets or tokens in logs.
- Counters don't mix causes, and gauges are not reset in a way that flaps.

### Tests

- The regression test fails on the code before the fix. Flag stubs that force the expected value,
  assertions on values that cannot change, endpoints compared with themselves, and mocks that
  remove the behaviour under test.
- New error branches, limits, fallbacks and fork-specific branches have tests. Fork-specific
  behaviour is tested on the neighbouring forks too (`@TestSpecContext(allMilestones = true,
  ignoredMilestones = ...)` or a milestone list that includes every later fork).
- Removed tests are replaced by equal coverage elsewhere.
- Negative checks are broad enough: `verify(..., never())` with `any()` matchers, and
  `verify(never())` on expensive paths (state fetch, BLS, DB, EL calls) that the change should
  skip.
- Time and scheduling are driven by `StubAsyncRunner` / `StubTimeProvider`, not sleeps or
  `System.gc()`. `InlineEventThread` can hide threading bugs.
- Inside a `@TestTemplate`, use `specContext.getDataStructureUtil()` and don't mix `@Test` with
  `@TestTemplate`.
- Reference tests: unsupported cases go in the explicit ignore lists, never in a hidden
  `continue` inside an executor.

## Areas with a higher bar

These areas had the most fix commits after review. Read changes here with extra care:
`BeaconChainController` wiring, `ethereum/statetransition/.../datacolumns`,
`ethereum/statetransition/.../validation`, `networking/eth2/.../rpc/beaconchain/methods`,
`ForkChoice` and `protoarray`, `RecentChainData`, `KvStoreDatabase`, `GossipValidationHelper`,
`ValidatorApiHandler`, `P2POptions` and slashing protection.

For changes only under `.github/`, `scripts/`, `specrefs/`, docs, and test fixtures, report only
near-certain Important findings. Build and CI supply-chain risks are Important, so they are still
reported there.
