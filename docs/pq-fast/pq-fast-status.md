# PQ fast path status (2026-12-14)

The plan is [pq-fast-plan.md](pq-fast-plan.md); this page says how far it got.

**Where it stands**

- Branch `pq-fast-yolo` on master `dab62cc901`. Phases A–G are done: a PQ spec has every PQ container, and its own state helpers, epoch processing and block processing pass every PQ `epoch_processing`, `operations`, `sanity`, `finality` and `rewards` vector. Tests build the spec's PQ genesis and chains of XMSS-signed blocks that finalize. PQ's fork choice passes the PQ `fork_choice` vectors but two that need a check Teku lacks on Gloas too. H (attestations without aggregation) is next.
- 47 of 73 version-1 plan entries are done (A1–A9, B1–B5, C1–C5, D1–D9, E1–E7, F1–F8, G1–G4). Phase U (live upgrade) has 10 more entries and phase O (deferred) has 7. This page counted 5 too many from phase D until F8.
- Spec pin: consensus-specs `pq-orbit` at `60cdd0746` (2026-12-11), `lean-pq` 0.23.0-beta.3.
- Prysm: `pq-fast-path` and `pq-orbit` still pin upstream `pq` `a4d16c5be5`, so no client to interoperate with on `pq-orbit` yet (plan 3.4).

**What works today**

- **PQ milestone (B):** `SpecMilestone.PQ` after Heze, its config and presets (minimal, mainnet), `--Xnetwork-pq-fork-epoch`. `SpecLogicPq` builds PQ's own helpers, epoch processor and block processor, and no sync committee or light client util.
- **PQ containers (D):** `SchemaDefinitionsPq` gives PQ's schemas since D9.
  - `ValidatorPq` and `BuilderPq` (36-byte XMSS keys, `vrf_root`), the preregistrations and the new request containers, PQ's `ExecutionRequests` with request types `0x00`–`0x09`.
  - The attestation family with one XMSS signature per attester, `AttestingSet`, and the PTC window of `PTC_SIZE_PQ`.
  - `BeaconStatePq` (53 slots, 9 gaps) and its mutable view, the PQ block body (13 slots, 6 gaps) with a `VRFProof` as its RANDAO reveal, and its builder.
  - Removed fields throw (`getEth1Data()`, sync committees, `getRandaoReveal()`, …). Exits, BLS changes and payload attestations read as empty lists.
  - The upgrade from Heze refuses with "PQ starts at genesis only": it would copy the eth1 fields that the PQ state does not have. Phase U adds the spec's upgrade.
- **Shared types (C):** `Validator` and `Builder` are interfaces. `SignedBeaconBlock`, `SignedBeaconBlockHeader`, `ProposerSlashing`, the bid, envelope, proposer preferences and PTC message each keep one class whose schema decides a BLS or an XMSS signature.
- **PQ reference vectors (C5):** generated locally from the pinned commit and run with `-Dteku.ref-test.root-dir` (`eth-reference-tests/PQ.md`).
  - The minimal set: 9,109 tests, 416 MB, about 31 minutes on six workers. They carry real leanXMSS signatures from pruned test keys; `bls_setting: 2` tests carry the stub.
  - 4 spec tests fail at the pin and write no vectors, all fast confirmation (`test_ffg`: two `..._fails_with_new_validator_activated_in_head_state`; `test_is_one_confirmed`: `..._inactive_attester_not_in_balance_source`, `..._inactive_non_attester_not_in_balance_source`).
  - `ssz_static`: every type Teku has passes, minimal and mainnet (6,860 minimal and 361 mainnet tests, 0 failures). 7 are types Teku never runs (`PowBlock`, `Eth1Block`, `NewPayloadRequest`, the partial-column ones). The mainnet set is only `ssz_static`, 403 cases; the spec skips mainnet `XMSSSignatures` as too slow.
- **PQ state helpers (E1–E4):** `PredicatesPq`, `MiscHelpersPq`, `BeaconStateAccessorsPq` and `BeaconStateMutatorsPq`: the padded signing root, VRF leaves and proofs, legacy and deposit keys, the maximum effective balance from the credentials, the attesting set accessors and totals, core ranks, PQ's flag weights, an XMSS key-to-index cache, and the registry mutators. Checked against known answers from the spec on crafted states.
- **PQ epoch processing (E5–E7):** `EpochProcessorPq`, `ValidatorStatusFactoryPq`, `RewardsAndPenaltiesCalculatorPq` and `AttestingSets`.
  - The core and orbit update every epoch, with the core's entry churn.
  - Justification counts the core's target votes against the current core.
  - Flag rewards are weighed against the previous attesting set; orbit flag deltas are scaled by the candidate count over the orbit size; inactivity penalties are not scaled.
  - Deposits name XMSS keys, or BLS keys whose new validators exit at once. Preregistrations expire by the latest payload bid's epoch.
  - Vectors: all 169 minimal `epoch_processing` cases with states pass as a single step, and the 164 that also ship a whole epoch pass that too. 6 `attesting_set_update` cases ship no states: they check the spec's own functions, and unit tests cover their rules.
- **PQ block processing (F1–F6):** `BlockProcessorPq`, `OperationSignatureVerifierPq`, `AttestationUtilPq`, `ExecutionPayloadVerifierPq` and `ExecutionRequestsProcessorPq`.
  - Blocks, proposer slashings, bids and envelopes are signed with leanXMSS; a self-built bid carries the all-zero signature. The XMSS verifier comes from the spec config, and the checks Teku runs with a no-op BLS verifier (block replay and production) skip XMSS too.
  - RANDAO takes the proposer's VRF proof for the slot. Operations are checked against the signature limits, then proposer slashings, attester slashings and attestations run, in that order; there are no exits, BLS changes, payload attestations or sync aggregate.
  - An indexed attestation holds its indices in validator order and one XMSS signature for each. The proposer's reward counts PQ's weights and the attester base reward.
  - Requests name keys by 48 bytes: the XMSS prefix and key, or a legacy BLS key. Deposits check and consume a preregistration; builder deposits need no signature, and a legacy key's new builder exits at once. Preregistrations and voluntary exits come as requests.
  - The requests of a FULL parent from before the upgrade must match the root of Heze's seven lists, with no preregistrations or exits.
  - Vectors: all 443 minimal `operations` cases pass, and the 169 `epoch_processing` cases still do.
- **Whole PQ blocks (F7):** PQ has no sync committee, so `SpecLogicPq` has no sync committee or light client util, and a PQ block skips Capella's check of BLS changes against pending deposits. `SyncCommitteeMetrics` reads the optional sync aggregate. The rewards vectors run with `RewardsAndPenaltiesCalculatorPq`.
  - Vectors: all 65 `sanity/blocks`, 17 `sanity/slots`, 5 `finality` and 46 `rewards` cases pass.
  - Every PQ vector Teku runs passes: 7,966 tests, 0 failures. The 1,331 skipped are fork choice (99), networking (236), fast confirmation (153), fork (38) and transition (7) for later phases, the 792 cases of the seven `ssz_static` types Teku never runs (750 minimal, 42 mainnet; this page said 750 until G4), and the 6 stateless `attesting_set_update` cases. The spec writes no `random` vectors for PQ.
- **PQ genesis and chains in tests (F8):**
  - `GenesisStateBuilderPq` builds a PQ genesis as the spec's test helper `create_genesis_state` does. The spec has no PQ genesis function.
    - Validators at or above `MIN_ACTIVATION_BALANCE` are active and form the core of epochs 0 and 1, with an empty orbit.
    - The bid names the execution genesis block hash, and 8 builders have 2 × `MIN_DEPOSIT_AMOUNT` each.
    - Execution payloads are all available, and the PTC window and proposer lookahead are filled.
  - `PqTestKeys` holds the spec's test keys: XMSS seeds from the index, pruned to leaves 2^15 ± 2^9 and signing at 2^15; builders use the XMSS key of validator 512 + i. `PqTestGenesis` adds the spec's withdrawal credentials and builder addresses.
  - A 64-validator minimal genesis equals the spec helper's state: state root `0xf15882db…3d05`, keys, VRF roots, credentials, builders, body root, attesting sets and proposer lookahead.
  - `ChainBuilder` starts PQ chains from that genesis. `BlockProposalTestUtil` reveals the proposer's placeholder VRF proof and signs blocks with XMSS; bids are self-built with the zero signature, envelopes are signed by the proposer, and parent requests are empty. `AttestationGenerator` gives one attestation per slot, with every committee and one signature per attester.
  - A chain of 64 validators justifies and finalizes in about 10 seconds. Replayed with every signature checked, it reaches the same state roots; a block signed with another key fails.
  - `DataStructureUtil` builds random PQ states (every validator in the core), validators, builders, blocks, bodies, attestations and ePBS messages with random XMSS signatures and VRF proofs. Other forks draw the same random values as before: the hash roots of 17 random builders for Phase0 to Heze are unchanged.
  - Bug fixed: `SchemaDefinitionsPq` handed out Gloas's body builder, which built a Gloas body from the PQ schema. It now gives `BeaconBlockBodyBuilderPq`.
- **PQ fork choice (G):** `BeaconStateUtilPq`, `ForkChoiceUtilPq` and the protoarray's `ForkChoiceModelPq`.
  - A vote weighs the effective balance of its validator if the validator is in the unslashed core of the justified state's current epoch (`get_fork_choice_indices`), and nothing otherwise.
  - Proposer boost and the re-org thresholds come from the unslashed core's stake (`calculate_committee_fraction`), and `is_head_weak` adds the equivocating weight of the core only. Checked against the spec on a crafted state.
  - PTC votes: `PTC_SIZE_PQ` per block, with timeliness and data-availability thresholds of half of it. PQ blocks carry no votes, and a PTC message from the wire is checked with the validator's XMSS key.
  - `should_extend_payload` lets the PTC overrule a proposer that built on the empty payload only by a margin (`has_payload_vote_margin`): votes in favor minus votes against must exceed `PROPOSER_SCORE_BOOST` percent of `PTC_SIZE_PQ`, 3 of 8 on minimal and 12 of 32 on mainnet.
  - PQ attestations reach fork choice through the existing paths: `AttestationUtilPq` verifies their XMSS signatures and gives the indexed attestations of blocks. A `SingleAttestation` from gossip still takes Electra's path, which checks a BLS signature; H1 gives it XMSS.
  - Bug fixed: `AnchorPoint.fromGenesisState` gave the genesis block an empty BLS signature, which the PQ schema refuses, so a PQ node could not start from its genesis state. Genesis and anchor blocks now take the empty signature of their schema's kind.
  - Vectors: 91 of the 93 minimal `fork_choice` cases outside `upgrade` pass. The other two need Gloas's early-equivocation check in `should_apply_proposer_boost`, which Teku lacks on Gloas too (issue 10608):
    - `should_apply_proposer_boost_withheld` is skipped for every fork;
    - `reorg/include_votes_another_empty_chain_with_enough_ffg_votes_previous_epoch` is a known failure. Its Gloas case is excluded for the same reason, and the spec with only that check removed picks Teku's head at the step where Teku differs.
  - The 6 `upgrade` cases wait for phase U. `payload_boost`, PQ's own suite, passes all 9 cases.
  - Every PQ vector Teku runs passes: 8,057 tests, 0 failures. The 1,240 skipped are networking (236), fast confirmation (153), fork (38), the 8 fork choice cases above and transition (7), the 792 `ssz_static` cases of types Teku never runs, and the 6 stateless `attesting_set_update` cases.
- **leanXMSS (`infrastructure/xmss`):**
  - Keys are 36 bytes and signatures 1,894. Messages must be 36 bytes, the spec's padded signing roots.
  - Signing works over a pruned leaf range, and signatures verify at any leaf.
  - Signing-key caches save and reload.
  - Checked against the spec's `xmss_kat.json` and against a pruned key built the way the spec's test helpers build theirs.
- **VRF (`infrastructure/xmss`):**
  - Trees are depth 32 over SHAKE256, with 36-byte nodes and 33-part proofs; tree caches save and reload.
  - lean-pq's tree is the spec's:
    - secrets and low siblings equal `compute_vrf_secret` and `compute_vrf_node`;
    - its proofs pass the spec's `is_valid_vrf_proof`;
    - one full tree's root agrees three ways: the spec's rules, lean-pq natively, and Teku's `VrfTree`. The Teku check is an opt-in test: `TEKU_XMSS_FULL_VRF_TREE=true`, about 16 minutes.
- **SHAKE256:** `Hash.shake256(input, outputLength)` in `infrastructure/crypto`, checked against the spec's `shake256`.
- **ERC-8517:** XMSS and VRF seeds derived from a mnemonic (`infrastructure/bls-keystore/.../pq/`).

**Measured** (lean-pq 0.23.0-beta.3, this machine, 14 cores)

| Operation | Cost |
|---|---|
| XMSS key build | 60,600 leaves/s: 17 s for 2^20 leaves, about 20 h for a full key |
| XMSS sign / verify | about 25 ms / 12 µs |
| XMSS cache of 2^20 leaves | 18 KB, loads in under 1 ms |
| Full VRF tree | about 16 min on one core, 2.4 MB cache |
| VRF proof / verify | about 0.05 ms / 0.006 ms |

**Open decisions** (defaults in plan section 0)

| # | Question | Default |
|---|---|---|
| a | Milestone name | `PQ` |
| b | How the first devnet starts | PQ at genesis; the Heze upgrade later (phase U) |
| c | Heze catch-up (EIP-8015, EIP-8483) | Only for phase U, agreed with the Teku team |
| d | Genesis attesting sets | Agree with the other clients and the genesis tool |
| e | Devnet keys | Seeds from the BLS secret key, as the genesis tool, Prysm and Lighthouse do |
| f | Fast confirmation | Refused on PQ in version 1 |
| g | Beacon API | Read-only PQ JSON only |

**Checked for later steps**

- **State diff engine (D6):** `infrastructure/state-diff` works on any schema, and `ProgressiveContainerDiffPropertyTest` already covers progressive containers with gaps. Nothing outside that module uses it yet, so PQ needs no change.
- **Readers of removed body fields (D8):** the block processors read the eth1 data, deposits and sync aggregate; F replaces them for PQ. Two other readers would throw on a PQ block:
  - `SyncCommitteeMetrics` (`services/beaconchain`) called `getSyncAggregate()`. F7 switched it to `getOptionalSyncAggregate()`.
  - `LightClientUtil` reads the sync aggregate. The light client is off on PQ (M2).
  - `OperationsReOrgManager` and `BlockImporter` read `getVoluntaryExits()`, which is empty on PQ, so they need nothing.
- **Block production (I):** `BlockOperationSelectorFactory` calls builder setters that PQ's body builder refuses (eth1 data, deposits, exits, BLS changes, sync aggregate, payload attestations).
- **PTC thresholds (G2):** `SpecConfigGloas`'s timeliness thresholds are half of `PTC_SIZE`. PQ's thresholds and margin live in `ForkChoiceModelPq`, not in `SpecConfigPq`: that config is also the Gloas milestone's config object, so overriding them there would change pre-upgrade blocks in phase U.
- **Fork choice across the upgrade (G → U):** three PQ fork-choice rules only matter on a network that upgrades from Heze.
  - `validate_on_attestation` refuses targets before `PQ_FORK_EPOCH`. Teku picks the fork choice util by the attestation's slot, so a pre-upgrade attestation would reach the Gloas util: U must refuse it by the store's time.
  - The margin applies to a Heze block's votes too once the store is past the upgrade, measured against that block's `PTC_SIZE` votes (`test_fork_choice_pre_upgrade_payload_vote_margin`). Teku picks the protoarray model by block slot, so a Heze block gets no margin today.
  - `get_checkpoint_state` advances a pre-upgrade checkpoint through the upgrade (U7).
- **Fast confirmation on PQ (G, decision f):** the spec changes the fast confirmation functions too (core-only scores, committees from ancestors). Teku has not changed them; fast confirmation is refused on PQ (M1) until O4.
- **Max effective balance (E2):** Electra's `isPartiallyWithdrawableValidator` hard-codes `MAX_EFFECTIVE_BALANCE_ELECTRA` for compounding credentials. PQ's maximum comes from bytes 1–2 of the credentials, so `PredicatesPq` overrides it as well as `get_max_effective_balance`.
- **What "active" means (E6, plan 5.6):** the plan had `ValidatorStatusFactoryPq` set "active" from the attesting sets. Registry updates read "active" as `is_active_validator` (ejections, the activation queue), so `ValidatorStatus` keeps that meaning and `ValidatorStatusPq` adds the place in the attesting sets. Eligibility, participation and the totals read the place.
- **Progressive totals (E6, G1):** `ProgressiveTotalBalancesAltair` counts every active validator. PQ keeps none, so `calculateBlockCheckpoints` builds the statuses on each call. G1 measures that cost for fork choice.
- **Flag weights (F, H, M):** PQ's weights are 15/26/15 with no sync reward. Epoch rewards and, since F3, the proposer's attestation reward read them from `MiscHelpersPq`. The rewards API's `EpochAttestationRewardsCalculator` (M) and the pool's `RewardBasedAttestationSorter` (H) still read the static Altair weights and base reward; the `attestation` vectors skip the sorter check on PQ until H.
- **Rewards API outside PQ:** `EpochProcessorBellatrix` overrides only the two-argument `getRewardAndPenaltyDeltas`. The rewards API calls the three-argument one, which builds Altair's calculator with Altair's inactivity quotient. PQ overrides both. Not fixed here.
- **Key caches across forks (E7):** the validator index caches are shared by the states of every fork since a common ancestor, and a cache hit only checked the index was in range. PQ's XMSS cache now checks the key at a cached index and scans on a mismatch, since deposits look keys up in consensus. The BLS `ValidatorIndexCache` has the same shape upstream.
- **The switch came early (F1):** F7 was to switch `SpecLogicPq` to the PQ classes. Only PQ tests build a PQ spec, so F1 switched it and the vectors run the classes through the spec. F7 did the rest: no sync committee or light client util, the guarded readers, and whole blocks.
- **Vectors that schedule the fork later (F6):** four `parent_execution_payload` cases set `PQ_FORK_EPOCH: 1` so the parent's bid comes from before the upgrade, while the state is a PQ state at epoch 0. The spec's tests call the test fork's functions whatever the epoch, so the operations harness now takes the test's milestone, not the milestone of the state's slot. The 4,415 minimal and mainnet `operations` cases of phase0 to Gloas still pass.
- **XMSS outside block processing:** gossip's single-attestation check (H) and the block gossip signature check (I) still verify BLS. `isValidIndexedAttestationAsync` verifies XMSS synchronously on PQ, a cost to measure in H.
- **Sync committee callers (F7 → K, L, M2):** with no util on PQ, `Spec.getSyncCommitteeUtilRequired` and `getLightClientUtilRequired` throw at a PQ slot. Their callers must skip PQ or not start on it. `ChainBuilder` builds PQ blocks without a sync aggregate since F8; only its opt-in sync committee helpers throw on PQ. Still to do: `ValidatorApiHandler`, `SyncCommitteeDutyLoader`, `LocalSigner`, `ExternalSigner` (K); `SignedContributionAndProofValidator`, `ValidatableSyncCommitteeMessage`, `SyncCommitteeContributionPool`, `SyncCommitteeMessagePool`, `SyncCommitteeStateUtils` (L); `LightClientServerService`, `KvStoreDatabase` (M2).
- **Sanity vectors without signatures (F7):** `attester_slashings_of_one_validator_at_count_limit` carries stub signatures under `bls_setting: 2`, and the attester slashing check reads the config's verifier, not the one the harness passes. The sanity harness now builds its spec with signatures off for such vectors, as the fork choice harness does. The 1,352 minimal and mainnet `sanity` and `finality` cases of phase0 to Gloas still pass.
- **Devnet keys (F8, J, decision e):** the spec's test keys are XMSS keys pruned to 1,024 leaves around leaf 2^15, and placeholder VRF trees whose proofs cover slots below 2^16. A validator uses one leaf per signature (`get_next_xmss_leaf_index`), so a pruned key lasts about 1,000 attestations. A full VRF tree takes 16 minutes, so a devnet of many validators needs placeholder trees, prebuilt caches or a pruned tree; J settles it with the genesis tool.
- **What PQ test chains cannot do yet (F8):** `ChainBuilder` refuses a wrong-proposer block on PQ, since the test keys sign as the proposer. PQ test blocks carry no deposits, exits or requests. Every test signature uses leaf 2^15; leaf protection (J) will need distinct leaves.
- **Spec type of `CONSOLIDATION_CHURN_LIMIT_QUOTIENT` (E5):** a `uint64` in the spec, an `int` in Teku. The PQ vectors set it to 2^40 to turn churn off, so Gloas's config now reads it as `UInt64`.

**Next**

1. H1: single attestations validated on the one subnet with XMSS, committees from the head state advanced to the target epoch.
2. H2: a PQ pool of single attestations that never aggregates.
3. H3: block attestations packed within the signature budget.

<details>
<summary>Commits on the branch</summary>

| Commit | Plan entry | Subject |
|---|---|---|
| `8ed78f7b7f` | | plan + status |
| `8c7599573d` | A1 | Add the leanXMSS module with its value types (from `4399c7cd46`) |
| `55a6a71183` | A2 | Sign and verify with leanXMSS (from `1fbd8072c4`) |
| `3ffa653bb3` | A3 | Save and reload signing-tree caches (from `ea2a53b04a`) |
| `b6c732cc87` | A4 | Build VRF trees and proofs with lean-pq (from `a9b0ff4b70`) |
| `aa98d3b05b` | A5 | Verify signatures at any leaf (from `a0b659939d`) |
| `ce04bd0d9c` | A6 | Move to lean-pq 0.22.0 (from `ad0c4a4a00`) |
| `38775eaf5c` | A7 | Derive key seeds from a mnemonic, ERC-8517 (from `f5408070d4`) |
| `ca2d76b718` | A8 | Move to lean-pq 0.23.0-beta.3 and pq-orbit's XMSS and VRF sizes |
| `d3582c53f8` | A8 | Add a full VRF tree root to the VRF known answers |
| `228f13f1e9` | A9 | Add SHAKE256 to the crypto hashes |
| `1173e015cc` | | Record phase A results in the PQ fast plan and status |
| `34696a9211` | B1 | PQ Milestone added |
| `041d9bb1fd` | B2, B3 | Add the PQ config, presets and constants |
| `d424b0314b` | B2 | Test the PQ config and presets |
| `7d96ed0f54` | B4 | Create the PQ spec version on Heze logic |
| `b9148ce478` | B5 | Add the PQ fork epoch option |
| `13ac7d19a6` | C1 | Make Validator an interface (from `18a4165c3a`) |
| `062f5df59e` | C2 | Make Builder an interface (port of #11656) |
| `7c61435fcf` | C3 | Let the signed block and header carry an XMSS signature (port of #11659, #11660) |
| `a027a40a90` | C4 | Let the bid, envelope, preferences and PTC message carry an XMSS signature (same) |
| `be30c1454f` | C5 | Run PQ reference vectors from a local directory |
| `bfdf524f4b` | | Record phases B and C in the PQ fast status |
| `b581731807` | D1 | Add the XMSS-keyed PQ validator and builder |
| `6ad7729949` | D2 | Add the PQ preregistrations and their request containers |
| `4fa9a2b27a` | D3 | Add PQ's ExecutionRequests and its request codec |
| `74a2bd320c` | D4 | Add the XMSS-signed PQ attestation family |
| `613aaf0640` | D5 | Add the attesting set and the PQ PTC window |
| `c5c90dd3bd` | D6, D7 | Add the PQ beacon state and its mutable view |
| `4a9d97b66a` | D8 | Add the PQ block body and its builder |
| `2f471e4c8f` | D9 | Switch the PQ schemas on |
| `6d5697d78c` | | Record phase D in the PQ fast status |
| `198a553bcf` | E1, E2 | Add PQ's keys, VRF checks, signing root and balance cap |
| `a75dea3b69` | E3 | Read attesting sets and PQ's totals |
| `adf41305ad` | E4 | Apply PQ's registry changes |
| `f436d15f73` | E5 | Update PQ's attesting sets every epoch |
| `cf44651457` | E6, E7 | Process PQ epochs with core justification, orbit rewards and XMSS deposits |
| `82c30dbadf` | | Record phase E in the PQ fast status |
| `db9b040fe3` | F1–F6 | Process PQ blocks with XMSS signatures, VRF RANDAO and PQ's requests |
| `8d3b3ecc1e` | | Record F1-F6 in the PQ fast status |
| `4d1bb4430d` | F7 | Run whole PQ blocks without sync committees |
| `17248c9761` | | Record F7 in the PQ fast status |
| `c99be8d6e0` | F8 | Build PQ genesis states and chains in tests |
| `62436a8791` | | Record F8 in the PQ fast status |
| `876f56e177` | G1 | Weigh fork-choice votes by the core |
| `ab969652a7` | G2 | Take PTC votes from the wire only, with a margin |
| `ea22975529` | G3, G4 | Run the PQ fork-choice vectors |

A1–A7 are cherry-picks from `zilm/pq-dc-yolo`, each without its hunks to `docs/pqdc/` and its leanVM and `pqdc/crypto` files. That branch's leanVM commits are not taken.

</details>

<details>
<summary>Phases</summary>

| Phase | Entries | State |
|---|---|---|
| A. Crypto foundation | A1–A9 | done |
| B. Milestone skeleton | B1–B5 | done |
| C. Groundwork in shared types | C1–C5 | done |
| D. Containers | D1–D9 | done |
| E. State helpers and epoch processing | E1–E7 | done |
| F. Block processing and switch-over | F1–F8 | done |
| G. Fork choice | G1–G4 | done |
| H. Attestations without aggregation | H1–H3 | not started |
| I. Block production | I1–I3 | not started |
| J. Keys and signing | J1–J5 | not started |
| K. Validator duties | K1–K4 | not started |
| L. Networking | L1–L5 | not started |
| M. One node, then two | M1–M6 | not started |
| U. Live upgrade from Heze | U1–U10 | not started |
| O. Deferred | O1–O7 | not started |

</details>
