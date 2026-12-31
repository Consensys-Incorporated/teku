# Plan: PQ fast path, post-quantum signatures with an attesting set (consensus-specs `pq-orbit`)

> **Archived.** This is the work plan of December 2026, kept for its reasoning: the spec digest, the design decisions and the commit entries. It is not updated. [../README.md](../README.md) says what is true now, and [../log.md](../log.md) what was done.
>
> - **Done:** phases A to M and S, the upgrade from Heze (phase U, as V4 to V7), phase V, and O1, O5 and O8. **Not done:** O2, O3, O4, O6 and O7.
> - **Names:** the fork it calls PQ is Izar since 2026-12-22. `PQ_FORK_EPOCH` is `IZAR_FORK_EPOCH`, `--Xnetwork-pq-fork-epoch` is `--Xnetwork-izar-fork-epoch` and `SpecMilestone.PQ` is `SpecMilestone.IZAR`. Java classes keep `Pq`.
> - **Sizes and rules** are those of `pq-orbit` at `eda0e51e`. Izar has changed many since (the log lists them), so read the spec, not section 4.
> - **References:** code comments such as "plan M3" mean the entries of section 7. "The status page" is now the log.

A new fork after Heze, built on master. It moves validators and builders from BLS to leanXMSS and keeps everything else of Heze, including Casper FFG and the Gloas fork choice.
Written 2026-12-11. Revised 2026-12-14: the crypto moves to 160-bit leanXMSS (4.10, phase S), and `pq-fast-yolo`, an unreviewed prototype of B2–M6, found what 3.6 lists. Revised 2026-12-15: orb-devnet-0, the first `pq-orbit` devnet (3.7), pins the spec at `eda0e51e` with 160-bit leanXMSS (lean-pq 0.24.0-beta.1). The pin moves there, phase S runs after B5 (decision 4), and 4.10 and 4.11 say what changed. Revised 2026-12-16: B5, S1 and S2 are done, and S1 measured the 160-bit scheme (5.9). `pq-fast-yolo` runs Teku in orb-devnet-0, and what that took moves FOCIL's removal (U3) and ERC-8519 keystores (O1) before M (3.6, 3.7). Telemetry is a new entry, O8. The status page says what is done on `pq-fast`.

> **Crypto library: `eth-xmss-vrf`, not leanVM's `lean-pq` (since 2026-12-29, decision 5, V14).** All consensus clients are asked to move to [`ethereum/eth-xmss-vrf`](https://github.com/ethereum/eth-xmss-vrf), unless they have their own implementation. Teku uses `org.ethereum:eth-xmss-vrf` 0.3.0 for leanXMSS and the VRF.
>
> - **Nothing to regenerate:** keys, caches, signatures and VRF proofs are byte for byte those of leanVM 0.25 (orb-devnet-1) and 0.26 (the spec's vectors).
> - **Leaves:** a key is always over the leaves `0` to `2^n − 1`, so `--xmss-leaves=16:65535` is refused.
> - **Leaf reuse is still Teku's job:** the library signs at whatever leaf it is given. A key without a leaf counter starts past every leaf it can have used (V15).
>
> Where the sections below say `lean-pq`, they record what was used at the time.

- **Markers:** statements are read from the spec or the code unless marked **[inferred]** (my reasoning, not checked in code) or **[verify]** (check when the commit starts).
- **Sizes** are estimates of added lines, main plus tests. They exist to keep every commit under about 1,000 lines, not as commitments.
- **Sibling project:** `zilm13/pq-dc-yolo` (EIP-8453, paused 2026-12-09) has its plan and status in `docs/pqdc/`. This plan follows its format, reuses its verified commits (3.2), and differs from it wherever the spec differs (4.1).

---

## 0. How to use this plan

Each entry in [section 7](#7-commit-plan) is one commit. Work them in order within a phase; the phase table says which phases can overlap.

**Rules for every commit**

1. Under about 1,000 added lines (`git diff --cached --shortstat`), tests included. If it grows past that, split at the seam the entry names. Test vectors, generated JSON and SSZ fixtures are data and do not count.
2. It contains the tests for what it adds. No commit lands logic with tests "to follow".
3. The branch compiles and the touched modules' tests pass after it. New logic is built standalone and switched on late (5.3), so every other milestone keeps working between commits.
4. `./gradlew spotlessApply` before calling it done, then the module tests.
5. Repository conventions apply: `final` parameters and locals, imports instead of qualified names, `SafeFuture` composition with no `.join()`/`.get()`, no `synchronized`, terse one-line comments, imperative commit subjects, no co-author trailer.
6. No `git add`, `git commit` or `git push`: a finished step is left unstaged, and the user commits it as one commit (since 2026-12-14; steps were staged before).
7. **Cherry-picks from `zilm/pq-dc-yolo`** are verified work. They keep their subject, name their source hash in the body, and are reviewed only for what the pick changed (conflict resolution, dropped hunks). Its later re-pin commit (A8) is reviewed in full.
8. **Ports from `origin/pq-devnet-2`, `-wap`, `-waggle` (and `-1`)** are not verified. A port takes the file at the branch tip, names its source (file and PR), and is re-read against the spec at the pinned commit before it is staged. Nothing is cherry-picked or merged from those branches.
9. **Steps from `pq-fast-yolo`** (3.6). Each entry from B2 to M6 has a commit there, on top of this branch's B1. A step may start from it, taken in order, but nobody reviewed it: the whole diff is read against the spec at the pin, as a port is (rule 8), and changed where 3.6 or phase S says so.

**Decisions taken (2026-12-11)**

| # | Decision |
|---|---|
| 1 | **Start on master** (`dab62cc901`), branch `pq-fast`. `zilm/pq-dc-yolo` may be cherry-picked (rule 7); the `pq-devnet-*` branches are port sources only (rule 8). |
| 2 | **The spec is `pq-orbit`**: `specs/_features/pq` on consensus-specs branch `pq-orbit` (section 1). Not upstream `pq`, not `dc-pq-yolo`/EIP-8453. |
| 3 | **160-bit leanXMSS** (2026-12-14). The crypto moves from 144-bit leanXMSS (18-byte hashes) to 160-bit (20-byte hashes) when the spec and lean-pq do: phase S. Both did on 2026-12-15 (decision 4). |
| 4 | **Pin `pq-orbit` at `eda0e51e`** (2026-12-15), orb-devnet-0's spec (3.7), with `lean-pq` 0.24.0-beta.1. Phase S runs after B5 and before C: S1 and S2 move the crypto to 160 bits, S3 moves B2's and B3's values to the new pin. Every entry from C on is written at 160 bits and at this pin (4.10, 4.11). The devnet page calls the pin tentative; a later pin is a re-pin as risk 1 says. |
| 5 | **leanXMSS and the VRF come from `eth-xmss-vrf`** (2026-12-29), the library shared by the consensus clients, in place of leanVM's `lean-pq`. Izar uses no leanVM aggregates, so Teku no longer depends on leanVM (V14). |

**Still open** (each has a default in section 5; say so if you want another):

| # | Question | Default |
|---|---|---|
| a | Milestone name | `SpecMilestone.PQ`, class suffix `Pq`, packages `versions/pq`: the spec's own name and config keys (`PQ_FORK_VERSION`, `PQ_FORK_EPOCH`). The `pq-devnet-*` branches use the same names for another layout, so a port must be re-read anyway (rule 8). (5.1) |
| b | How the first devnet starts | **PQ at genesis** (every fork epoch 0): the shortest path to a running chain, and the only start Prysm's branches support (3.4). orb-devnet-0 starts this way: Gloas, Heze and PQ at epoch 0 (3.7). The live Heze→PQ upgrade is phase U, after the genesis path works. If the devnet coordinators want the upgrade first, phase U moves before phase M. (2, 5.13) |
| c | Heze | Master's Heze for the genesis path, without FOCIL. FOCIL (EIP-7805) is declined for Hegotá, so the devnets' configs carry none of its keys, and master's Heze will not load a config without them once Heze is scheduled, which PQ forces: U3 runs before M (3.7). The upgrade needs the spec's Heze (EIP-8015, EIP-8483), which master does not have; that catch-up is U1–U4, ideally done on master with the Teku team since every Heze network needs it. (3.1, 5.15) |
| d | Genesis input | A PQ state written by the genesis tool, loaded as SSZ. The spec settled the attesting sets at `eda0e51e`: `initialize_attesting_sets` serves genesis, and the pyspec genesis helper calls it (5.13). Which tool writes the devnets' genesis, and whether Prysm fills the sets the same way, is checked before M1 **[verify]**. Teku does not change a loaded genesis state. (5.13) |
| e | Validator keys for devnets | **ERC-8517 seeds from a mnemonic** (A7), over XMSS and VRF ranges set per network. orb-devnet-0's key tool, `eth2-val-tools` `pq-keys` (PR #4), derives both seeds that way (chain ID, role, account index) and signs the proof of possession at the first leaf of the key's range. The seeds from the BLS secret key that the upstream-`pq` devnets used (port #11702) stay for interop keys at most. Devnets hand the keys to clients as that tool's ERC-8519 keystores, and orb-devnet-0's genesis registers the keys of `m/5326/3600/<chain id>/0/<account>` over XMSS leaves 0:65535 and VRF slots 0:1048575 (ethPandaOps, 2026-12-16). So ERC-8519 keystores come before M (O1), through `--validator-keys`. (5.10) |
| f | Fast confirmation rule | Refused on a PQ network in version 1 (M1). The PQ changes to it are O4. (5.7) |
| g | Beacon API | Read-only JSON for PQ blocks, states and events (M5), enough for Kurtosis tooling. No remote validator client. (2) |
| h | Teku on an orb devnet before `pq-fast` reaches M | Through `pq-fast-yolo`, unreviewed. It moved to `eda0e51e` and 160 bits on 2026-12-15 and is on `origin` as `orb-devnet-0` (image `ethpandaops/teku:orb-devnet-0`). `pq-fast` joins after M; what the devnet needed from yolo comes to `pq-fast` as reviewed steps. (3.6, 3.7, risk 14) |

---

## 1. Sources and pins

| What | Where |
|---|---|
| Spec checkout | consensus-specs branch `pq-orbit` at **`eda0e51e`** (2026-12-15, the branch head that day), orb-devnet-0's tentative pin (decision 4, 3.7). It is 240 commits after the first pin, `60cdd0746` (2026-12-11), 117 of them merges; 4.10 and 4.11 say what changed. The user's checkout `/Users/work/projects/consensus-specs` stays on `dc-pq-yolo` with `origin/pq-orbit` at `60cdd0746`, and is neither switched nor fetched: the pin is read from a clone of `pq-orbit` in scratch space that borrows the checkout's objects (`git clone --reference`), and the executable spec is built from an archive of the pin in its own virtual environment (9.1). |
| Rules | `specs/_features/pq/{beacon-chain,fork,fork-choice,p2p-interface,validator,builder,weak-subjectivity}.md` (6,036 lines at `eda0e51e`). They state changes on top of `specs/heze/`. The branch also changes `specs/heze/beacon-chain.md` (EIP-8483 registrations with a `slot` in both the validator's and the builder's, `pq_data` of 80 and 40 bytes) and `specs/heze/validator.md` (the registration deadline), and adds `get_checkpoint_state` to `specs/phase0/fork-choice.md`, `specs/gloas/fork-choice.md` and `specs/phase0/fast-confirmation.md`. |
| Also part of the spec | `configs/{mainnet,minimal}.yaml` (PQ keys), `presets/{mainnet,minimal}/pq.yaml`, `tests/core/pyspec/eth_consensus_specs/utils/xmss.py`, `utils/xmss_kat.json`, the PQ test helpers (`test/helpers/pq/*`, `keys.py`, `genesis.py`, `xmss_pubkeys.bin`). New at `eda0e51e`: a general `xmss/verify` vector suite (`test/pq/xmss/test_verify.py`, format in `tests/formats/xmss/`), signatures at the test keys' first, middle and last leaves and invalid cases, as `bls` has. |
| EIPs | EIP-8205 (withdrawal-credential preregistration), EIP-8390 (remove the sync committee), EIP-8530 (PQ consensus signatures), EIP-8531 (EL-triggered voluntary exits), EIP-8558 (PQ consensus without aggregation: the attesting set, attestations as signature lists, the new weights; EIPs PR-12904, open), each at the commit the spec links. Since `eda0e51e` every change carries an EIP tag; nothing is tagged plain `PQ`. EIP-8483 (PQ registrations) is Heze's. |
| Spec lineage | `GLOAS → HEZE → PQ` (`pysetup/md_doc_paths.py`). The spec's Heze is EIP-8015 (no eth1 fields), EIP-8365 (no new `0x00` validators) and EIP-8483 (PQ registrations). It is **not** master's Heze (3.1). |
| Reference tests | `pq` is in `TESTGEN_FORKS` on this branch, so `make test reftests=true fork=pq` writes consensus-spec-tests vectors for PQ. Teku runs a local directory of vectors with `-Dteku.ref-test.root-dir` (section 6). |
| Upstream `pq` | `origin/pq` at `ba67f6b06`, on the same master commit. `pq-orbit` "follows upstream pq's key model" but differs from it by +2,186 / −1,600 lines in `specs/_features/pq` (at `60cdd0746`: no leanVM aggregation, no aggregation committees, attesting sets, other key sizes). Upstream `pq` is not a source for this plan. |
| Crypto | **Since V14: Java `org.ethereum:eth-xmss-vrf`** (0.3.0, and 0.7.0 on `orb-devnet-2`), from its own Maven repository (`https://ethereum.github.io/eth-xmss-vrf/maven`; it is not on Maven Central). Before: `py-lean-pq==0.24.0b1` in the spec at the pin; Java `io.github.crate-crypto:lean-pq:0.24.0-beta.1` (on Maven Central since 2026-12-15), the bindings of leanVM `bindings-v0.24.0-beta.1` (`bf2fbc09`, a pre-release; the final release is pending). Its public API (`LeanPq`, `XmssSecretKey`, `VrfKey`, the same ten classes) is 0.23's, signature for signature, compared with `javap` on 2026-12-15; only the sizes change. The scheme is 160-bit leanXMSS: Keccak-256 truncated to 20 bytes, `PROTOCOL_VERSION` 9, not interoperable with 0.23, so every key is made again. Sizes: public key 40 bytes, signature 2,264 (the 4-byte little-endian leaf index, then 2,260), seed 32, message 40; VRF root and values 40, a VRF proof 1,320 (33 × 40). Teku moved to it from 0.23.0-beta.3 (144-bit: key 36, signature 1,894, message 36, VRF nodes 36) in S1 and S2 (`9393a48267`); B3's `PqConstants` keep the 144-bit sizes until S3. |
| 160-bit scheme | `ethereum/lean-xmss` (leanXMSS) and `ethereum/lean-sphincs` (leanSPHINCS), each a Lean 4 specification with a security proof and an EVM verifier, both under audit (read 2026-12-14). leanXMSS is the validators' scheme: Keccak-256 truncated to 20 bytes, secrets from SHAKE256, one tree of height 32 over WOTS+C keys (80 chains of 4 positions, target sum 160), 159-bit SUF-CMA (4.10 says what that bound covers). Public key 40 bytes (root ‖ P), signature 2,260 (randomizer, 80 chain values, 32 path nodes) plus the leaf index, message 40, seed 32. leanSPHINCS is stateless, for signing transactions on the execution layer, not for the consensus layer: 6,772-byte signatures, 40-byte keys. leanVM 0.24 implements both, and the spec adopted it at `eda0e51e` (4.10). |
| Teku base | `master` at `dab62cc901` (reference tests `v1.7.0-beta.6`). |
| Cherry-pick source | `zilm/pq-dc-yolo` at `0427f1c10c`, on master `bda22420b4` (53 commits behind the base). Its plan and status are `docs/pqdc/` on that branch. |
| Port sources | `origin/pq-devnet-2` `3468672538`, `origin/pq-devnet-2-wap` `8365d74f95`, `origin/pq-devnet-2-waggle` `45d89c3ed8`, `origin/pq-devnet-1` `6d014e7a88` (3.3). Their plan is `docs/pq/` on those branches. |
| Other clients | Prysm (`OffchainLabs/prysm`): `orb-devnet-0` at `d87cd43a37` (2026-12-15), which follows `pq-orbit` at `03107a1c5` (the leanVM 0.24 sizes) with the 7,168 and 1,024 sizes, and orders PQ after Heze; its `pq-orbit` is at `a2477ef084`, and `pq-fast-path` (`8a2a327b8`) has not moved (3.4). Lighthouse: `pq-fast` at `52478e1581` (2026-12-15), which follows `pq-orbit` up to `ff59f2288`, before the 160-bit sizes. Lodestar: an `orb-devnet-0` branch, on 2026-12-15 the same commit as its `unstable` (`7ac829ef8f`) with no PQ code, and `nflaig/orb-devnet-0-impl` (PR 11176, `0f2b0bd796`, 2026-12-15 afternoon, work in progress), which implements `pq-orbit` at `03107a1c5` as the fork `izar` and reads `PQ_FORK_VERSION` and `PQ_FORK_EPOCH` as aliases. Its older PQ branches (`pq-devnet-2`, `pq-gasper`) follow upstream `pq`, with aggregation and no attesting sets. Checked 2026-12-15. How `pq-fast-yolo` fared with each: 3.7. |
| Devnet | [orb-devnet-0](https://notes.ethereum.org/@ethpandaops/orb-devnet-0), ethPandaOps' spec page, a draft (read 2026-12-15): 3.7. |
| Prototype | `pq-fast-yolo` at `20abf3f027`, on `origin` as `orb-devnet-0`. It holds B2–M6 in 67 commits on top of this branch's B1 (`34696a9211`), up to `8e1025c831`. It then moved to `eda0e51e` and 160 bits, and added telemetry, ERC-8519 keystores and FOCIL's removal for orb-devnet-0 (3.6). A runbook, an interop script and a Kurtosis patch are in its `docs/pq-fast/`. Not reviewed (rule 9, 3.6). |
| Background | The team's draft introduction to the fast path (private, not linked here). Not read for this plan. |

---

## 2. Scope

**In version 1**

- A network that starts at genesis with PQ active. Every earlier fork epoch is 0.
- Beacon node and validator client in one process.
- Real leanXMSS signatures and real VRF proofs. No aggregation of any kind: the spec has none.
- The whole PQ state transition, execution request processing included, since the reference tests cover it.
- The Gloas fork choice with PQ's changes (core-only weights, PTC votes from the wire only).
- Networking with one attestation subnet and no aggregate topic.
- A read-only Beacon API for PQ blocks, states and events (M5).
- Execution layer through the engine API as for Heze, stubbed in tests (`unsafe-test-stub`). Which EL fork a devnet's EL runs is agreed with the devnet **[verify]**.
- What a devnet built by ethPandaOps' tools needs (3.7): ERC-8519 keystores through `--validator-keys` (O1), and a Heze without FOCIL, whose keys their configs leave out (U3).

**Not in version 1**

- The live upgrade from Heze (phase U), and with it the rest of the Heze catch-up to the spec (U1, U2, U4), the fork-choice and gossip rules that only matter across the upgrade (`get_checkpoint_state` advancing a pre-upgrade checkpoint, `get_head_state`, the pre-upgrade guards), and dual BLS/XMSS keys in the validator client.
- Remote validator client, external signer (Web3Signer has no XMSS), keymanager API, the key-generation command, telemetry (phase O).
- Fast confirmation (O4), checkpoint sync and weak subjectivity checks (O5), external builders and the Builder API (O6).
- Sync committees, light client, `BLSToExecutionChange`, voluntary exit messages, aggregation and aggregator selection: the fork removes them.

**Refuse loudly rather than misbehave.** Each of these fails at startup with a clear message (M1): `PQ_FORK_EPOCH` other than 0 or far-future (until phase U); a checkpoint-sync start on a PQ network; a remote validator client or external signer for PQ keys; fast confirmation enabled on a PQ network.

---

## 3. Starting point

### 3.1 Master today

- **Milestones** `PHASE0 … FULU, GLOAS, HEZE`. Master's Heze is EIP-7805 inclusion lists (schemas, `SignedInclusionList`) and EIP-8365's deposit rule (`EpochProcessorHeze`), with a `HezeStateUpgrade` that sets the fork version. It has no EIP-8015 (the eth1 fields are still in the state and body) and no EIP-8483 (no PQ registrations). Heze reference tests are not run: `TestFork` stops at Gloas. A genesis-start PQ network never runs Heze; the live upgrade does (U1–U4).
- **Progressive containers.** Gloas's state, body, attestations and execution requests are already progressive (`ProgressiveSchemaUtils`), so PQ's layouts are a matter of gaps and changed field types. There is no `Bytes40` type.
- `Validator` is one packed `Container8` with a BLS key; `Builder` one concrete class. `AttestationData` is the shared five-field container, **unchanged in PQ**. Signed containers hold a `BLSSignature`.
- **Active validators.** `BeaconStateAccessors.getActiveValidatorIndices` is cached per epoch in `TransitionCaches`, and `getTotalActiveBalance` derives from it; churn limits (Electra, Gloas), weak subjectivity, the base reward and the builder payment quorum read `getTotalActiveBalance`. Epoch processing does not: it reads `ValidatorStatuses` and their `TotalBalances` (`ValidatorStatusFactoryAltair`, `AbstractEpochProcessor`). Both paths must see the attesting set in PQ (5.6).
- **Fork choice.** `ForkChoice` over protoarray. Vote weights come from `BeaconStateUtil.getEffectiveActiveUnslashedBalances(justifiedState)`; proposer boost and the late-block re-org thresholds from `BeaconStateAccessors.calculateCommitteeFraction` over `getTotalActiveUnslashedBalance`. Fast confirmation lives in `statetransition/forkchoice/fastconfirmation`. All three are the seams PQ needs (5.7). No new fork choice is needed, unlike `pq-dc-yolo`.
- **Attestations.** `SingleAttestation` arrives through `SingleAttestationTopicHandler` and `AttestationValidator`, is converted to an `Attestation`, and lands in `AggregatingAttestationPoolV2`, which aggregates BLS signatures. `AttestationManager` feeds fork choice. Signature checks are batched BLS (`AsyncBLSSignatureVerifier`).
- **Validator client.** `AttestationDutyScheduler` with `AggregationDuty`, `SyncCommitteeScheduler`, `PayloadTimelinessCommitteeDutyScheduler`, `ProposerPreferencesPublisher`, `BlockDutyScheduler`. Signing goes through `Signer` (BLS). Validators are found by BLS key (`ValidatorIndexProvider`, `ValidatorIndexCache`). Slashing protection is keyed by BLS key.
- **Networking.** `MetaData` versions phase0, altair, fulu; PQ needs a fourth without `syncnets`.
- **Reference tests.** `build/refTests/v1.7.0-beta.6`; `-Dteku.ref-test.root-dir` runs a directory of locally generated vectors, which is how `pq-devnet-2` ran its PQ vectors (3.3).
- **Storage.** The schema-aware state diff engine (#11866) is new on master; it must accept the PQ state schema **[verify]** in D6.
- 40 test classes run on "all milestones" and about 20 more take their milestones from the enum (counted on master 2026-12-11); B1 stops them at Heze, as `pq-dc-yolo`'s B1 did.

### 3.2 What `zilm/pq-dc-yolo` offers (verified)

Its phases A and B and its C1 are done and reviewed. `pq-orbit` needs leanXMSS, the VRF, ERC-8517 and the milestone skeleton, but not leanVM.

| Commit | Its entry | Use here |
|---|---|---|
| `4399c7cd46` | A1 leanXMSS module and value types | Cherry-pick (A1) |
| `1fbd8072c4` | A2 sign and verify | Cherry-pick (A2) |
| `ea2a53b04a` | A3 signing-key caches | Cherry-pick (A3) |
| `2caadb9f76` | A4 leanVM prove, merge, verify | **Not used**: `pq-orbit` has no aggregation |
| `2372514f17` | A5 proof backend in the spec module | **Not used** |
| `a9b0ff4b70` | A6 VRF trees with lean-pq | Cherry-pick (A4); the VRF changed, A8 re-pins it |
| `a0b659939d` | A9 verify at any leaf | Cherry-pick the `infrastructure/xmss` part (A5); drop the `pqdc/crypto` hunks |
| `ad0c4a4a00` | A10 lean-pq 0.22.0 | Cherry-pick without the leanVM and `pqdc/crypto` hunks (A6) |
| `f5408070d4` | A8 ERC-8517 seeds | Cherry-pick as is (A7) |
| `525ed97de3` | B1 milestone sweep | Template for B1: the same 109 files (299 added, 132 removed) with `PQDC` → `PQ` |
| `f381238e7a`, `e365f20eec`, `4dce41054d` | B2, B3, B3b config, presets, constants | Templates: the structure (`SpecConfigPqdc`, `PqdcBuilder`, `DelegatingSpecConfigHeze`, `KEYS_TO_IGNORE`, fork-epoch pull-in) carries over; the keys are PQ's (B2, B3) |
| `9a3d5f056e` | B4 spec version on Gloas logic | Template for B4 |
| `0e6633e370` | B5 fork epoch option | Template for B5 |
| `18a4165c3a` | C1 `Validator` as an interface | Cherry-pick (C1) |

**Checked on 2026-12-11** with `git merge-tree` against master, one commit at a time on its own parent: A1 and C1 apply cleanly (C1 conflicts only in `docs/pqdc/pqdc-plan.md`, which is not taken). The others conflict only because their predecessor is missing or because of the plan file. Picked in order on the branch, they should apply with small fixes **[verify]**. Master's new `infrastructure/state-diff` module confuses git's directory-rename detection when `infrastructure/xmss` does not exist yet, so A1 must come first.

The `pq-dc-yolo` milestone and config commits cannot be picked: they carry EIP-8453's 26 keys. Writing B1 to B5 again from them is mechanical.

### 3.3 What `origin/pq-devnet-2` and its siblings offer (port only)

All four branches follow **upstream** `pq`, not `pq-orbit`: `pq-devnet-1` about `pq@4c296784`, the three `pq-devnet-2*` about `pq@66f143ec` **[inferred from their PR notes]**. Their milestones are `GLOAS, EIP8483, PQ, HEZE`, with Heze rebuilt on PQ, so their PQ upgrades from EIP-8483, not from Heze. Their keys are 32 bytes, their VRF is Keccak, and their attestations go into leanVM proofs with aggregation committees. Most of their PQ logic is therefore of another protocol; what transfers is plumbing.

| Branch | Base | Size over its base | What it is |
|---|---|---|---|
| `pq-devnet-1` | master `7f945e8fc9` | 85 commits, +66,449 | upstream `pq` devnet 1; wholly contained in `pq-devnet-2` |
| `pq-devnet-2` | master `a14720cbee` (master merged in up to 2026-12-07) | 109 commits + 9 merges, +70,032 | devnet 2: lean-pq 0.19.2, ERC-8517 and ERC-8519 keys |
| `pq-devnet-2-waggle` | from `pq-devnet-2` at #11916 | +41 commits, +12,019 | STARK proofs cut into chunks and sent over Waggle (libp2p/specs#732, EIP-8529), on a JitPack build of jvm-libp2p |
| `pq-devnet-2-wap` | `-waggle` plus one commit | | "announce and pull": push phase and request delay set to 0 |

Waggle and wap move aggregate proofs, which `pq-orbit` does not have. Neither is a port source.

| Area | Source on `pq-devnet-2` | PRs | Main / test | Use |
|---|---|---|---|---|
| `Builder` as an interface | `Builder`, `BuilderGloas` | #11656 | part of 5.8k / 1.4k | Port (C2) |
| XMSS-signed wrappers | `SszXmssSignature`, signed block, header, bid, envelope, preferences, `PayloadAttestationMessagePq` | #11659, #11660 | about 500 / 250 | Port with 2,264-byte signatures (C3, C4) |
| XMSS-keyed `Validator`, `Builder` | `ValidatorPq`, `BuilderPq` with packed views | #11656, #11757 | | Port with 40-byte keys (D1) |
| Preregistrations and request containers | `ValidatorPreregistration(Request)`, `BuilderPreregistration(Request)`, `VoluntaryExitRequest`, `ExecutionRequestsPq` | #11656, #11657, #11852 | | Port with 40-byte keys and `[8:]` lookups (D2, D3) |
| EIP-8483 request containers | `Validator/BuilderPqRegistration(Request)` | #11649 | | Port the request containers for PQ's `ExecutionRequests` (D3); the rest of EIP-8483 for U2 |
| PQ helpers | `MiscHelpersPq`, `PredicatesPq`, parts of `BeaconStateAccessorsPq`, `BeaconStateMutatorsPq` | #11664, #11667 | about 740 | Port the legacy-key, deposit and VRF-check parts with SHAKE256 (E1, E4); the committee parts do not apply |
| Block processing | `BlockProcessorPq` (369), `OperationSignatureVerifierPq`, `AttestationUtilPq`, `AttesterSlashingValidatorPq` | #11667, #11669, #11910 | | Port the signature, RANDAO, bid and envelope parts (F1, F2); attestations are new (F3) |
| Request processing | `ExecutionRequestsProcessorPq` (341) | #11657, #11665, #11852 | 0.4k / 0.6k | Port with `pq-orbit`'s rules (F4, F5). The unmerged fixes on `tcoratger/fix/*` (3.3 note) are read against `pq-orbit`, not taken. |
| Fork upgrade | `PqStateUpgrade` (381), `Eip8483StateUpgrade` | #11668 | 0.4k / 0.3k | Port its shape for U5; `pq-orbit`'s upgrade adds finalized-only registrations (validators' and builders') and attesting sets |
| Parent requests across the fork | `BlockProcessorPq.computeParentExecutionRequestsRoot`, `ParentExecutionRequestsRootTest` | #11855 | | Reference for U8; `pq-orbit` defines it as `compute_pre_fork_execution_requests_root` |
| Attestation state across the fork | `AttestationStateSelector` | #11892 | | Reference for U7 (and the unmerged follow-up on `tcoratger/fix/pq-attestation-state-across-fork`) |
| XMSS in gossip checks | block, proposer slashing, bid, preferences, PTC message validators | #11677, #11679, #11853 | about 200 / 270 | Port (L3) |
| Block production | `ValidatorApiHandler`, `BlockOperationSelectorFactory`, `BeaconBlockBodyBuilderPq` | #11674, #11690, #11691, #11890 | 0.4k / 0.7k | Port the VRF-reveal and XMSS parts (I1, K2) |
| Validators found by XMSS key | `ValidatorKeyLookup`, VC duties | #11694, #11916 | | Port (J5) |
| Signers and leaf protection | `LocalXmssSigner`, `XmssLeafRecord`, `LocalXmssLeafProtector`, `SlashingProtectedXmssSigner` | #11673, #11895, #11937 | 2.3k / 1.8k | Rewritten for a leaf counter (J1, J2); read for the file handling |
| Devnet keys from the BLS key | `PqKeyStoreSecrets`: `sha256("leanxmss-seed" ‖ sk)`, `sha256("vrf-seed" ‖ sk)`, the upstream-`pq` genesis tool's derivation | #11702 | | Only for interop keys, if at all: orb-devnet-0 uses ERC-8517 seeds (decision e, J3) |
| Devnet keys from a mnemonic | `PqValidatorKeyLoader` (673), its config and options | #11848 | 191 / 214 for the mnemonic part | Port the loader's structure (J3) |
| Key caches served by the devnet | `DevnetXmssCacheSource` (512): full keys' bottom trees fetched by range from a URL; `XmssTreeCacheFile` | #11710, #11719, #11721, #11854 | | Port if the `pq-orbit` devnet serves caches (J4). Its leaf layout (attestations at `2^15 + epoch`) is upstream `pq`'s, not a counter |
| ERC-8519 keystores, key generation | `Erc8519KeyStore`, `GeneratePqKeysCommand` | #11873, #11675 | 1.1k / 0.9k, 0.8k / 0.6k | O1 (before M; `pq-fast-yolo`'s `4c5df5172a` follows `eth2-val-tools` instead, 5.10), O2 deferred |
| REST and remote VC | handlers, json types, `validator/remote` | #11682–#11685, #11739, #11740, #11874, #11886, #11887, #11914 | 1.7k / 5.0k | JSON types only, for M5 |
| Reference-test runner | `Eth2ReferenceTestCase` (`PQ_KNOWN_FAILURES`), executors | #11671, #11687, #11859 | 0 / 0.5k | Port the wiring (C5) |
| Generic fixes only on these branches | | #11720, #11725, #11735, #11916, #11940 | | Read each; take a fix to master on its own if it applies there |
| **Not ported** | the EIP8483 milestone and Heze-on-PQ ordering, STARK and leanVM (#11704–#11707, #11732, #11904, #11911), aggregation committees, `AggregatingAttestationPoolPq` (1,841) and aggregate gossip, 16 subnets (#11681), the Keccak VRF, Waggle | | | |
| Telemetry | `cl`, `cl-ptc`, `cl-attestation` profiles (about 7k / 4.3k) | | | O8: orb-devnet-0 asks for them (3.7); `pq-fast-yolo` ported them |

Their `docs/pq/state-transition-plan.md` reports 8,604 minimal PQ reference tests passing on vectors generated locally with XMSS inactive (about 15 minutes and 283 MB at `2f43bc0f9`), with fork-choice, fast-confirmation and gossip vectors ignored. That is the approach of section 6.

### 3.4 What Prysm has

Surveyed on 2026-12-11 from a read-only clone. Nothing was built or run. Checked again on 2026-12-14: neither branch had moved.

**Update 2026-12-15:** Prysm moved. Its new `orb-devnet-0` branch (`d87cd43a37`, 16 commits on `develop`) is `pq-orbit` (below) plus three commits:
- "Align with consensus-specs pq-orbit 03107a1c5d and leanVM 0.24";
- "Set core size to 7168 and orbit size to 1024";
- "Order the PQ fork after Heze".

`03107a1c5` differs from this plan's pin only in the two sizes and in `MAX_ORBIT_ATTESTATION_SIGNATURES_PER_BLOCK` (256 there, 128 at `eda0e51e`; 32 and 16 in minimal). The table and the list below describe the branches as they were on 2026-12-14. Whether `orb-devnet-0` still ranks genesis cores per epoch is **[verify]** before M4.

**Update 2026-12-16:** Prysm has been updated for orb-devnet-0 since. `pq-fast-yolo` at `20abf3f027` was tested and is fully compliant (3.7).

| Branch | Base | Size | What it is |
|---|---|---|---|
| `pq-fast-path` | `develop` `6272efe84` (2026-12-05) | 3 commits, 307 files, +33,004 / −3,694 (generated code included) | A squash of Prysm's upstream-`pq` devnet work without aggregation: XMSS signatures listed per attester in blocks, one attestation subnet, VRF RANDAO, the PQ containers, a validator client with leaf protection. The two later commits order signatures by validator index, count attester slashings in the block cap, and set the mainnet PTC to 32. |
| `pq-orbit` | `pq-fast-path` | 7 commits on 2026-12-10, 59 files, +4,671 | Adds attesting sets (`beacon-chain/core/pq/attesting_set.go`), orbit-scaled rewards, fork-choice weights from `get_fork_choice_indices` (whether core only, as the spec says now, is **[verify]**), committees cached by dependent root, attestations ignored when the target is two epochs behind the head. |

**Where it stands against `pq-orbit`:**

- Both branches pin consensus-specs `a4d16c5be5` (2026-11-18, upstream `pq`), with reference tests at `v1.7.0-beta.4` and only PQ `ssz_static`, on vectors generated locally.
- Their sizes and crypto are upstream `pq`'s: 32-byte keys, 2,404-byte signatures, a Keccak VRF of depth 31 whose mix uses only the secret, `PQ_FORK_VERSION` `0xe0000000`, `MAX_ATTESTATIONS_PQ` 8, signatures concatenated into one byte list (the spec made them a list on 2026-12-11, `f66bfa8c9`). The library is the Go binding `leanvm.org/go` v0.19.0.
- **PQ starts at genesis only.** There is no upgrade from Heze, and Prysm orders its PQ before its Heze, on a Gloas-shaped state.
- **Genesis attesting sets.** When the loaded genesis state has no core, Prysm fills the sets in (`SetGenesisAttestingSets`), ranking each of the two epochs' cores separately. The spec's `initialize_attesting_sets` ranks one core for both, and the pyspec genesis helper uses index order. **[inferred]** All three give different genesis state roots (5.13).
- **Keys** come from the BLS secret key (`sha256("leanxmss-seed" ‖ sk)`, `sha256("vrf-seed" ‖ sk)`), which matches the ethPandaOps genesis tool (`eth-beacon-genesis`, `pq` branch) and Lighthouse. Tree caches are fetched from the devnet (`--xmss-cache-url`, `--vrf-state-url`). Leaf protection is a per-key watermark file with a fixed leaf map: `[0, 2^15)` reserved, attestations at `2^15 + target epoch`, bids from `2^30`, slot messages at `slot * 8 + offset`. It is not the spec's counter.
- **Execution requests** of types `0x07`–`0x09` are rejected outright, because the devnet runs an unmodified execution client.
- **Beacon API:** PQ JSON types on the standard paths, with the encoding "following Lighthouse".
- **Still on the branch from upstream `pq`:** `aggregation_committee_window` in the state, never rotated. The sync committee and light client topics are not removed **[inferred]**.

**What this means for the plan:**

- Genesis start first (decision b) matches the only start Prysm has.
- Interop (M4) targets Prysm's `orb-devnet-0`, which is at nearly this plan's pin (update above). On 2026-12-14 no PQ object of one client decoded in the other.
- The genesis attesting sets follow the spec's `initialize_attesting_sets` (decision d, 5.13).
- Devnet keys follow the devnet's key tool, ERC-8517 (decision e).
- Teku implements execution requests `0x07`–`0x09` anyway, since the reference tests cover them, but an unmodified EL will never send them.
- M5's JSON follows what Prysm and Lighthouse serve **[verify]**.

### 3.5 What nobody has in Teku yet

Everything specific to `pq-orbit`: attesting sets (core, orbit, core entry churn by quorum drift), attestations carrying a list of XMSS signatures and the block-level signature limits (the orbit's included), the single attestation subnet with no aggregation, core-only fork-choice weights, the SHAKE256 VRF with 40-byte nodes, deposit keys bound to withdrawal credentials, and `upgrade_to_pq` from Heze with finalized registrations.

### 3.6 What `pq-fast-yolo` found

`pq-fast-yolo` went through B2–M6 on 2026-12-13 and 2026-12-14, on top of this branch's B1, without review (rule 9). At the first pin, `60cdd0746`, every PQ vector Teku runs passes on it (8,281 tests, 0 failures), and two Teku nodes on it finalize, alone and under Kurtosis. Its status page says what each step did. This section keeps what changes the plan for `pq-fast`.

Until 2026-12-15 it was at `60cdd0746` and 144 bits. Then `dc25b7cae1` moved it to `eda0e51e` and 160 bits (`lean-pq` 0.24.0-beta.1), with:
- the sizes of 4.10 and the rules of 4.11;
- the orbit signature cap in block packing;
- the leaf counter starting past the proof of possession.

There every PQ vector Teku runs passes on it: 9,009 tests, 0 failures, 948 skipped. Its commits for the entries below are still the `60cdd0746` ones. A step taken from it from C on also takes `dc25b7cae1`'s changes to the files it touches; 4.10 and 4.11 list the entries each change touches.

**Its commits since M6**, for orb-devnet-0:

| Commit | What | Plan |
|---|---|---|
| `dc25b7cae1` | the move to `eda0e51e` and 160 bits; ERC-8517 interop keys from a mnemonic (`--Xinterop-pq-mnemonic-file`, `teku genesis mock --Xpq-mnemonic-file`), and the genesis bid from a real execution genesis (`--Xexecution-block-hash`, `--Xexecution-gas-limit`) | S, 4.11, 5.10, M4 |
| `771df6b629`, `815f388b45`, `1a6fa96f47` | telemetry: `cl`, `cl-ptc` and `cl-attestation` ported from `pq-devnet-2` (5,749 lines), fixes to the client revision and subnet snapshots, and the new `orbit` profile (2,754) | O8 |
| `4c5df5172a` | ERC-8519 keystores through `--validator-keys` (1,130 lines) | O1 |
| `38566d512b`, then `b22ee6a064` | FOCIL's three missing keys defaulted, then FOCIL removed (+53 / −714) | U3 |
| `27132492bc`, `99b9120252`, `20abf3f027` | the status page, the runbook and `interop/run.sh` (`PEER=prysm\|lodestar`, `SLOT_MS`) | M4, M6 |

**Its commit for each entry.** The "Record … in the PQ fast status" commits between them touch only its status page. Five are over rule 1's size and are split along their entries when taken: `041d9bb1fd` (1,169 lines), `cf44651457` (1,193), `db9b040fe3` (1,633), `abb7f2384e` (1,446) and `ddde2d6290` (1,720, most of it OpenAPI fixtures).

| Entries | Commits |
|---|---|
| B2–B5 | `041d9bb1fd` (B2, B3), `d424b0314b` (B2's tests), `7d96ed0f54` (B4), `b9148ce478` (B5) |
| C1–C5 | `13ac7d19a6`, `062f5df59e`, `7c61435fcf`, `a027a40a90`, `be30c1454f` |
| D1–D9 | `b581731807`, `6ad7729949`, `4fa9a2b27a`, `74a2bd320c`, `613aaf0640`, `c5c90dd3bd` (D6, D7), `4a9d97b66a`, `2f471e4c8f` |
| E1–E7 | `198a553bcf` (E1, E2), `a75dea3b69`, `adf41305ad`, `f436d15f73`, `cf44651457` (E6, E7) |
| F1–F8 | `db9b040fe3` (F1–F6), `4d1bb4430d` (F7), `c99be8d6e0` (F8) |
| G1–G4 | `876f56e177`, `ab969652a7`, `ea22975529` (G3, G4) |
| H1–H3 | `3d4cdb6e1f`, `abb7f2384e` (H2, H3) |
| I1–I3 | `51c6f348ae` (I1, I3), `aa68eb0f14` (I2) |
| J1–J5 | `97096dfc2d`, `39e3761e90`, `52a39d4988` (J3, J4), `b17ddbc0a0` |
| K1–K4 | `a9e1b9e071`, `f622af2ec6`, `b949168a65`, `1b8112eac6` |
| L1–L5 | `2391a8bb5c`, `0638eab5e0`, `3e9eb2d886`, `6bfbf48e4c`, `357304ad99` and `a283f18b8b` (L5), `96c068fe53` (L1's scoring) |
| M1–M6 | `6dd13723ac`, `27b50a3798`, `96cbd0f3b2`, `d6456f2d0c`, `3f3ad9aa77` with `ddde2d6290` and `aef5c32e89` (M5), `8e1025c831` (M6) |

**Where this plan was wrong** (read before the entry):

- **J1, 5.11:** slashing protection stays keyed by the BLS key, not the XMSS key. The EIP-3076 export and the repair tool read every file name in the slashing protection directory as a BLS key, and a devnet XMSS key comes from exactly one BLS key. The leaf counter is the one keyed by XMSS key (`<key>.xmss-leaf-counter`).
- **E6, 5.6:** `ValidatorStatus` keeps "active" as `is_active_validator`, since registry updates read it (ejections, the activation queue). `ValidatorStatusPq` adds the place in the attesting sets, which eligibility, participation and the totals read.
- **H2, 5.8:** the pool keeps no inclusion record, as the block's state holds each attester's flags. The verified-signature cache was not built: a verification takes about 12 µs.
- **F1, F7:** `SpecLogicPq` switches to the PQ classes at F1, since only PQ tests build a PQ spec. F7 keeps the rest: no sync committee or light client util, and the readers that must skip PQ.
- **G2:** PQ's PTC thresholds and margin live in `ForkChoiceModelPq`, not in `SpecConfigPq`, which is also the Gloas milestone's config object and would change pre-upgrade blocks in phase U.
- **I1 (with H3):** block production picks attester slashings first and passes them to the pool, which fills what they leave of the signature budget. The body builder says which fields its fork has.
- **J3, J4:** devnet keys are pruned and derived from the BLS key: XMSS leaves [0, 2^16) and VRF slots [0, 2^20). Teku writes the devnet's genesis with the same ranges, so there are no devnet caches to fetch, and J4 is part of J3.
- **M1, M2:** M1 also refuses an initial state other than genesis, checkpoint sync, fast confirmation, a validator client outside the beacon node, and external signers (K4). M2 turns off the light client server, the sync committee pools and eth1 deposit tracking, and disables the exit and BLS change pools. Running one node found it: the light client server and the deposit provider threw at the first finalized checkpoint.
- **M3, M4:** two nodes cannot start in one JVM (Prometheus's global registry), so the tests start each node as a process.
- **M5:** the PQ envelope, blinded envelope and envelope contents need names of their own (`…Pq`), or the OpenAPI document breaks, and the OpenAPI snapshots gain 27 PQ types. Block rewards, sync committee rewards, the payload attestation pool, the bid, PTC message and preferences events, and attestation rewards each needed a PQ case, found by probing a live pair of nodes.
- **Harnesses (C5, F6, F7, E5):** the operations harness takes the test's milestone, not the state's (four `parent_execution_payload` cases set `PQ_FORK_EPOCH: 1`); the sanity harness turns signatures off for `bls_setting: 2` vectors; Gloas's config reads `CONSOLIDATION_CHURN_LIMIT_QUOTIENT` as `UInt64`, and since `eda0e51e` `CHURN_LIMIT_QUOTIENT_GLOAS` too, since the vectors set them to 2^40.
- **U3 → before M:** the devnets' configs come from `eth-beacon-genesis` (egg), which writes no FOCIL keys, as FOCIL is declined for Hegotá. Master's Heze requires `MAX_REQUEST_INCLUSION_LIST`, `MAX_TRANSACTIONS_BYTES_PER_INCLUSION_LIST` and `INCLUSION_LIST_DUE_BPS` whenever Heze is scheduled, so Teku refuses the config ("missing or invalid values for constants"). Teku fills in a missing value only for an unscheduled fork, or from the bundled config when `CONFIG_NAME` names a built-in network, and egg's is `testnet`. Prysm refuses unknown keys, so the tools will not add them.
- **O1 → before M:** a genesis from `eth-beacon-genesis` registers ERC-8517 keys from the mnemonic, so a validator has no BLS key to derive PQ keys from. The devnet ships ERC-8519 keystores (5.10).
- **Interop keys (5.10):** Prysm and Lodestar take interop keys from an ERC-8517 mnemonic, not from the spec's test keys, so M4 needs Teku's interop validators and genesis from a mnemonic too.

**Bugs it found, which a step taken from it keeps fixed:**

- `AnchorPoint.fromGenesisState` gave the genesis block an empty BLS signature, which a PQ schema refuses (G).
- `SchemaDefinitionsPq` handed out Gloas's body builder (F8).
- The proposer slashing topic decoded with phase0's schema (I2).
- Fork choice checked a vote against the head state's committee, not the target checkpoint state's, while a PQ committee depends on its branch's attesting set (L5; `fork_choice/get_head/filtered_block_tree` caught it).
- Lookups and checks that read BLS keys threw on a PQ state: validator indices, duties, the gossip signature checks, a bid's builder exit (J5, K1, L3).
- The validator index caches, shared by the states of every fork, trusted a cached index; PQ's cache checks the key (E7).

**Known failures at `60cdd0746`:** two `fork_choice` cases and one `gossip_execution_payload_bid` case need checks Teku lacks on Gloas too (issue 10608); the partial column sidecar cases are skipped for every fork (issue 10578); fast confirmation, `fork` and `transition` wait for O4 and phase U.

**At `eda0e51e`** the same hold.
- The 948 skipped are fast confirmation (194), fork (39), fork choice (9), networking (9), `ssz_static` types Teku never runs (664) and transition (33).
- The new `xmss/verify` (8, general) and `random` (16) suites run.
- The spec no longer ships `ssz_static` `XMSSSignatures` and `Deposits`.
- Generating the minimal vectors, 2 phase0 fast confirmation spec tests fail and write none.

### 3.7 orb-devnet-0, the first `pq-orbit` devnet

[orb-devnet-0](https://notes.ethereum.org/@ethpandaops/orb-devnet-0) is ethPandaOps' spec page for it, marked draft: "Nothing below is pinned yet; commits marked tentative are current heads, not final pins". Read on 2026-12-15.

- **When:** launch targeted for Wednesday 2026-12-16, with three consensus clients, not yet named. Commit hashes for every item are due Tuesday 2026-12-15, end of day; a missing item moves the launch to Friday or drops the item.
- **Scope:** Orbit consensus at genesis with 160-bit leanXMSS, the updated EIP-8483 registration contract (mass consolidations and sweep thresholds), and Electra's 2,048 ETH maximum effective balance for now.

| Component | Target |
|---|---|
| leanVM | `bindings-v0.24.0-beta.1` (`bf2fbc09`), a pre-release; the final release is pending |
| Consensus spec | `pq-orbit` at `eda0e51e`, tentative: leanVM 0.24 sizes (consensus-specs PR 6005), `CORE_SIZE` 7,168, `ORBIT_SIZE` 1,024 |
| Orbit EIP | EIP-8558, EIPs PR 12904 (open) |
| PQ registration contract | `ethereum/sys-asm` PR 62 (EIP-8483, devnet-1), `31048c87`, tentative |
| Maximum effective balance | 2,048 ETH, as in `pq-orbit` since `c49bb00df`; EIP-8558's 8,192 ETH is deferred |
| Execution layer | not decided |

**Still open on the page.** In consensus-specs these drafts are not in the pin:
- 5989, registration consolidations;
- 5991, only core attestations after the minimum inclusion delay;
- 5992, no penalty for orbit validators whose inclusion slot is empty;
- 5993, late core attestations packed before late orbit ones;
- 5994, a reward for orbit validators whose inclusion slot is empty.

EIP-8483 changes are drafts too: EIPs PR 12927 (80-byte PQ data, consolidations without PQ material) and `execution-specs` PR 4183. The page's checklist still waits for:
- a final leanVM release;
- the pinned spec and contract commits;
- the three clients and their images;
- genesis tooling at 0.24 (`ethereum-genesis-generator`, `eth-beacon-genesis`, and `eth2-val-tools` PR #4 for the keys);
- a local Kurtosis interop run.

**Genesis.** Gloas, Heze and PQ all at epoch 0. There are 24,000 validators, all with `0x02` credentials, in chunks of 25 (one high, two low) so that every node's key range holds both:

| Group | Validators | Balance each | Stake |
|---|---|---|---|
| High | 8,000 | 1,000–2,000 ETH (average 1,486) | 11.89M ETH |
| Low | 16,000 | 32–100 ETH (average 66) | 1.06M ETH |

The core at genesis is all high-balance validators, with a cut-off of about 1,100 ETH. The other 832 high and all 16,000 low validators make up the orbit's candidates.

**Where the clients are** (2026-12-15; section 1): Prysm's `orb-devnet-0` follows `pq-orbit` at nearly this pin, Lighthouse's `pq-fast` follows it up to just before the 160-bit sizes, and Lodestar's `nflaig/orb-devnet-0-impl` implements it, in progress, as the fork `izar`. Teku's way in is `pq-fast-yolo`, on `origin` as `orb-devnet-0` (decision h).

**Interop.** `pq-fast-yolo` at `20abf3f027` was tested on 2026-12-16 and is fully compliant. Before that, its own runs on one machine (2026-12-15; its runbook and `interop/run.sh`):
- **Lodestar** (`0f2b0bd796`, built locally): both read the genesis to the same block, state and body roots, and their validators find their keys.
  - Over 130 slots on the mainnet preset, Teku proposed 55 blocks and Lodestar 77, with none missed. Each imported the other's blocks, with valid payloads.
  - Both finalized epoch 2 on the same root. Neither holds two thirds of the stake, so finality needs the other's XMSS attestations.
  - After FOCIL's removal, with a config without its keys and 4-second slots, they finalized epoch 2 together 8 minutes 40 seconds after genesis, with no errors logged.
  - At `0f2b0bd796` Lodestar does not compile (`packages/era/src/era/reader.ts`, TS2322 at lines 87 and 122) until two return values are cast.
- **Timing:** with 12-second slots the first finality (epoch 2) comes about 26 minutes after genesis; `SLOT_DURATION_MS` 4,000, a config value both clients read, makes it about 9. The minimal preset is not an option with Lodestar: its minimal `MAX_ORBIT_ATTESTATION_SIGNATURES_PER_BLOCK` is 32, not the spec's 16, so its block roots would differ.

**Feedback from orb-devnet-0** (ethPandaOps, 2026-12-16, on networks that `ethereum-package`'s `pq-orb` branch builds with egg and `eth-beacon-genesis`):
- `ethpandaops/teku:orb-devnet-0` derived each validator's PQ keys from its BLS secret key. The genesis registers ERC-8517 keys from the mnemonic (`m/5326/3600/<chain id>/0/<account>`, XMSS leaves 0:65535, VRF slots 0:1048575), which Prysm and Lodestar load. So Teku's validators held keys the genesis does not know. Lighthouse's validator client had the same problem; its beacon node followed head and finality.
  - Asked: ERC-8519 keystores from `eth2-val-tools` `pq-keys` with password files, or a mnemonic and account range, for normal validators without interop mode.
  - Done on yolo in `4c5df5172a` (O1, 5.10).
- Then the beacon node refused egg's config for FOCIL's three missing keys (3.6). Done on yolo in `b22ee6a064` (U3).
- egg's config adds `PQ_FORK_VERSION`, `PQ_FORK_EPOCH`, `UNREGISTERED_VALIDATOR_WITHDRAWABILITY_DELAY`, `CORE_SIZE`, `ORBIT_SIZE`, `ATTESTATION_SUBNET_COUNT_PQ` and `SUBNETS_PER_NODE_PQ` to a `CONFIG_NAME: testnet` config. B2 reads them all.
- The package's `--Xpq-leanvm-sidecar-binary` flag is upstream `pq`'s, and the package will drop it.

**Telemetry.** orb-devnet-0 asks every client for `--telemetry-events=cl,orbit,cl-attestation`, as pq-measurement-spec defines them at `fbd0188` (registry 0.19.0, `eth.telemetry/0.6`), exported as OTLP logs (O8).

**What it means for `pq-fast`:**
- `pq-fast` cannot join orb-devnet-0's launch; `pq-fast-yolo` does, unreviewed (decision h, risk 14). This plan aims at a later orb devnet on this pin.
- A Teku that joins needs everything below.
  - **Crypto and spec:** 160-bit crypto and the `eda0e51e` rules (phase S, 4.10, 4.11).
  - **Genesis:** the genesis that `initialize_attesting_sets` gives (5.13), written by `eth-beacon-genesis`.
  - **Config:** egg's, with no FOCIL keys (U3).
  - **Keys:** ERC-8519 keystores of ERC-8517 account seeds from the devnet's key tool, over XMSS leaves 0:65535 and VRF slots 0:1048575, through `--validator-keys`. Validators have no BLS keys (decision e, J3, O1).
  - **Scale:** 24,000 validators, 7,168 of them in the core and 1,024 drawn into the orbit each epoch. The page does not name the preset **[verify]**. The interop runs used mainnet's.
  - **Telemetry** (O8).
- The registration contract and the EIP-8483 drafts matter only before a live upgrade. A chain that starts at PQ keeps Heze's two registration lists in `ExecutionRequests`, empty and unprocessed (4.3), so they are phase U's (U2).

---

## 4. Spec digest

Enough to plan and review against. The spec text wins wherever this summary is thinner.

### 4.1 The protocol in one page

PQ is "a consensus-layer upgrade containing a number of features" (`beacon-chain.md`, Introduction, at `eda0e51e`): EIP-8205, EIP-8390, EIP-8530, EIP-8531 and EIP-8558 (section 1). Until `eda0e51e` the introduction called it "the smallest change on top of Heze" that moves signatures to leanXMSS.

- **Signatures.** leanXMSS is stateful and hash-based. A key has 2^32 one-time leaves, and signing two messages at one leaf breaks the key. A signature carries its leaf; a verifier accepts any leaf. Everything is signed over a 40-byte message: the usual signing root padded with eight zero bytes.
- **No aggregation.** An attestation carries one XMSS signature per attester, in validator-index order. There are no aggregators, no `beacon_aggregate_and_proof` topic and no selection proofs. Every node subscribes to the one attestation subnet and the proposer builds its block's attestations from `SingleAttestation`s. A block carries at most `MAX_ATTESTATION_SIGNATURES_PER_BLOCK` signatures (1,024), attester slashings included, and at most `MAX_ORBIT_ATTESTATION_SIGNATURES_PER_BLOCK` (128) of orbit attesters, so that after missed slots the rest goes to the core.
- **Attesting set.** Only an epoch's attesting set attests: a **core** of up to `CORE_SIZE` (7,168) validators with the largest effective balances, and an **orbit** of up to `ORBIT_SIZE` (1,024) others drawn uniformly each epoch, whose rewards and penalties are scaled by candidates over orbit size. Only core target votes justify, against the core's stake; fork choice counts the core only. Core validators stay while active; entrants come in under a budget counted in quorum drift. Sets are fixed two epochs ahead and the state keeps three of them.
- **Balances.** Electra's maximum, 2,048 ETH for compounding validators. `MAX_EFFECTIVE_BALANCE_PQ` (8,192 ETH, chosen in the withdrawal credentials) was in the spec until `c49bb00df`; EIP-8558 still lists it, deferred (3.7).
- **RANDAO** is a VRF: each validator commits to a Merkle tree of per-slot secrets (SHAKE256, depth 32, 40-byte nodes) whose root is in its record, and a block reveals the slot's secret with its branch. The mix is `sha256(prev_mix ‖ secret ‖ DOMAIN_RANDAO)`.
- **Removed:** sync committees and the light client (EIP-8390), `BLSToExecutionChange`, voluntary exit messages (exits become EL requests, EIP-8531), payload attestations in blocks (the PTC still votes on the wire).
- **Keys at the upgrade.** Heze lets validators and builders register PQ material through EL requests (EIP-8483). The upgrade puts each **finalized** registration's XMSS key and VRF root (a builder's: its key) in place of the BLS key, and gives every unregistered validator or builder a key derived from its BLS key, which no one can sign with, and exits it without churn.
- **New validators after the upgrade** preregister their key with withdrawal credentials and VRF root through an EL request (EIP-8205), then deposit with `XMSS_DEPOSIT_PREFIX ‖ pubkey` as the key and the VRF root in the signature field. A deposit request that names a BLS key is ignored and its amount is not credited. Only deposits already pending at the upgrade can name one; each creates a validator that is exited at once.

Unchanged from Gloas/Heze: Casper FFG, participation flags and rewards apart from the weights and the orbit scaling, inactivity leak, committees and shuffling (over the attesting set), ePBS with bids, envelopes and the PTC, the fork choice apart from 4.6, Status and sync.

### 4.2 Types, constants, presets, configs

At the pin, `eda0e51e`: the 160-bit sizes. 4.10 lists what they replaced.

**Types**

| Type | Definition |
|---|---|
| `XMSSPubkey` | `Bytes40` |
| `XMSSSignature` | `ByteVector[2264]`; the first 4 bytes are the leaf index, little-endian |
| `XMSSSignatures` | `ProgressiveList[XMSSSignature]`, limit `MAX_VALIDATORS_PER_COMMITTEE * MAX_COMMITTEES_PER_SLOT` |
| `VRFRoot` | `Bytes40` |
| `VRFProof` | `Vector[Bytes40, VRF_TREE_DEPTH + 1]` (33, 1,320 bytes): the secret, then the branch from the leaf up |
| `AttestingSetIndices` | `ProgressiveList[ValidatorIndex]`, limit `ATTESTING_SET_LIMIT` |
| `AttestingSets` | `Vector[AttestingSet, ATTESTING_SET_EPOCHS]` |
| `Attestations`, `AttesterSlashings` | progressive lists, limits `MAX_ATTESTATIONS_PQ`, `MAX_ATTESTER_SLASHINGS_PQ` |
| `ValidatorPreregistrationRequests`, `BuilderPreregistrationRequests`, `VoluntaryExitRequests` | progressive lists, limits per payload |
| `ValidatorPreregistrations`, `BuilderPreregistrations` | progressive lists, no limit in the type (`PREREGISTRATIONS_LIMIT` is enforced by processing) |
| `PayloadTimelinessCommittee` | `Vector[ValidatorIndex, PTC_SIZE_PQ]` |

**Constants** (Java constants, not config)

| Name | Value |
|---|---|
| `XMSS_SIGNATURE_SIZE` | 2,264 |
| `DOMAIN_ORBIT` | `0x12000000` |
| `TIMELY_SOURCE_WEIGHT_PQ`, `TIMELY_HEAD_WEIGHT_PQ` | 15, 15. With Altair's `TIMELY_TARGET_WEIGHT` 26 and `PROPOSER_WEIGHT` 8 they fill `WEIGHT_DENOMINATOR` 64: sync committees are removed and their 2 moves to source and head (Altair's are 14, 26, 14, 2, 8) |
| `PARTICIPATION_FLAG_WEIGHTS_PQ` | `[TIMELY_SOURCE_WEIGHT_PQ, TIMELY_TARGET_WEIGHT, TIMELY_HEAD_WEIGHT_PQ]`, read by `process_attestation` and `get_flag_index_deltas` |
| `VRF_TREE_DEPTH`, `VRF_LEAF_DOMAIN` | 32, `"VRF_LEAF"` |
| `XMSS_DEPOSIT_PREFIX` | 8 zero bytes |
| `LEGACY_XMSS_PUBKEY_DOMAIN`, `LEGACY_VRF_ROOT_DOMAIN`, `LEGACY_DEPOSIT_PUBKEY_DOMAIN` | `0x00`, `0x01`, `0x02` |
| Request types | `0x07` validator preregistration, `0x08` builder preregistration, `0x09` voluntary exit (Heze's `0x05`, `0x06` stay). In Teku each is the `REQUEST_TYPE` of its container class, added with the container (D2, D3) |
| Validator guide | `VRF_SECRET_DOMAIN` `"VRF_SECRET"`, `VRF_SECRET_BATCH_SIZE` 1,024, `XMSS_KEY_LEAVES` 2^32 |

**Presets** (`presets/*/pq.yaml`)

| Name | mainnet | minimal |
|---|---|---|
| `PTC_SIZE_PQ` | 32 | 8 |
| `ATTESTING_SET_EPOCHS` | 3 | 3 |
| `ATTESTING_SET_LIMIT` | 16,384 | 16,384 |
| `MAX_ATTESTATIONS_PQ` | 16 | 16 |
| `MAX_ATTESTATION_SIGNATURES_PER_BLOCK` | 1,024 | 128 |
| `MAX_ATTESTER_SLASHING_SIGNATURES_PER_BLOCK` | 128 | 64 |
| `MAX_ORBIT_ATTESTATION_SIGNATURES_PER_BLOCK` | 128 | 16 |
| `MAX_ATTESTER_SLASHINGS_PQ` | 64 | 32 |
| `MAX_VALIDATOR_PREREGISTRATION_REQUESTS_PER_PAYLOAD` | 64 | 64 |
| `MAX_BUILDER_PREREGISTRATION_REQUESTS_PER_PAYLOAD` | 4 | 4 |
| `PREREGISTRATIONS_LIMIT` | 524,288 | 64 |
| `PREREGISTRATION_EXPIRY_EPOCHS` | 8,192 | 8 |
| `MAX_VOLUNTARY_EXIT_REQUESTS_PER_PAYLOAD` | 16 | 16 |

`MAX_EFFECTIVE_BALANCE_PQ` left the presets at `c49bb00df` (4.11). `MAX_ORBIT_ATTESTATION_SIGNATURES_PER_BLOCK` is the same multiple of the orbit's signatures in a slot (`ORBIT_SIZE // SLOTS_PER_EPOCH`) as `MAX_ATTESTATION_SIGNATURES_PER_BLOCK` is of all signatures in a slot: 4 × 32 on mainnet, 1/8 × 128 on minimal. It is a preset, so a config that changes `ORBIT_SIZE` does not move it.

Heze's presets in use: `MAX_VALIDATOR_PQ_REGISTRATION_REQUESTS_PER_PAYLOAD` and `MAX_BUILDER_PQ_REGISTRATION_REQUESTS_PER_PAYLOAD`, 1,024 each in both presets (the two lists PQ keeps in `ExecutionRequests`).

**Configs** (`configs/*.yaml`)

| Name | mainnet | minimal |
|---|---|---|
| `PQ_FORK_VERSION` | `0xef000000` | `0xef000001` |
| `PQ_FORK_EPOCH` | far future | far future |
| `UNREGISTERED_VALIDATOR_WITHDRAWABILITY_DELAY` | 16,384 epochs | 16,384 epochs |
| `CORE_SIZE` | 7,168 | 7,168 |
| `ORBIT_SIZE` | 1,024 | 1,024 |
| `ATTESTATION_SUBNET_COUNT_PQ` | 1 | 1 |
| `SUBNETS_PER_NODE_PQ` | 1 | 1 |

`CORE_SIZE` and `ORBIT_SIZE` are configs, the same in minimal: a minimal test network of 64 validators has them all in the core and an empty orbit.

Invariants: `CORE_SIZE + ORBIT_SIZE <= ATTESTING_SET_LIMIT` (spec test); `PTC_SIZE_PQ <= PTC_SIZE` (assumed by the upgrade). The note that `MAX_ATTESTATION_SIGNATURES_PER_BLOCK` exceeds the slashing share by `2 * (CORE_SIZE + ORBIT_SIZE) // SLOTS_PER_EPOCH` does not hold in minimal (128 against 64 + 2,048), so it is not checked at load.

The upgrade's `initialize_attesting_sets` needs at least `SLOTS_PER_EPOCH` active, unslashed candidates in each of its two epochs, so that each slot's committees can draw a PTC (`fork.md` at `eda0e51e`).

### 4.3 Containers in their final shape

| Container | Kind | Fields |
|---|---|---|
| `Validator` | Container | `pubkey: XMSSPubkey`, `vrf_root: VRFRoot`, then Phase0's seven (nine fields) |
| `Builder` | Container | `pubkey: XMSSPubkey`, then Gloas's five |
| `Attestation` | Progressive, width 4 | `aggregation_bits`, `data`, `signature: XMSSSignatures`, `committee_bits` |
| `IndexedAttestation` | Progressive, width 3 | `attesting_indices`, `data`, `signature: XMSSSignatures` (one per index, same order) |
| `SingleAttestation` | Container | `committee_index`, `attester_index`, `data`, `signature: XMSSSignature` |
| `AttesterSlashing` | Container | two PQ `IndexedAttestation`s (unchanged shape) |
| `PayloadAttestationMessage`, `SignedBeaconBlock`, `SignedBeaconBlockHeader`, `SignedExecutionPayloadBid`, `SignedExecutionPayloadEnvelope`, `SignedProposerPreferences` | Container | `signature: XMSSSignature` |
| `ExecutionRequests` | Progressive, width 10, no gaps | 0–4 as Gloas; 5 `validator_pq_registrations`, 6 `builder_pq_registrations` (Heze's, still parsed and bounded, never processed); 7 `validator_preregistrations`, 8 `builder_preregistrations`, 9 `voluntary_exits` |
| `DepositRequest`, `PendingDeposit`, `BuilderDepositRequest`, `BuilderExitRequest`, `WithdrawalRequest`, `ConsolidationRequest` | Container | key and signature fields as raw `Bytes48` and `Bytes96`; same bytes as before |
| `ValidatorPreregistrationRequest` | Container | `pubkey`, `withdrawal_credentials`, `vrf_root` |
| `ValidatorPreregistration` | Container | the same plus `expiry_epoch` |
| `BuilderPreregistrationRequest` | Container | `pubkey`, `withdrawal_credentials` |
| `BuilderPreregistration` | Container | the same plus `expiry_epoch` |
| `VoluntaryExitRequest` | Container | `pubkey: XMSSPubkey` |
| `AttestingSet` | Container | `epoch`, `core` (core rank order, best first), `orbit` (index order), `orbit_candidate_count` |
| Heze's `ValidatorPQRegistrationRequest` | Container | `source_address`, `validator_pubkey: BLSPubkey`, `pq_data: Bytes80` (148 bytes: a 40-byte key, then a 40-byte VRF root) |
| Heze's `BuilderPQRegistrationRequest` | Container | `source_address`, `builder_pubkey: BLSPubkey`, `pq_data: Bytes40` (108 bytes) |

The containers' layouts are those of `60cdd0746`; only the sizes of the key, signature and VRF types changed (4.10). Heze's stored `BuilderPQRegistration` gained a `slot`, as `ValidatorPQRegistration` had (U2).

**`BeaconBlockBody`**: progressive, width 13, gaps 1, 6, 7, 8, 9, 11. 0 `randao_reveal: VRFProof`, 2 `graffiti`, 3 `proposer_slashings`, 4 `attester_slashings`, 5 `attestations`, 10 `signed_execution_payload_bid`, 12 `parent_execution_requests`. The gaps are `eth1_data` and `deposits` (Heze, EIP-8015), `voluntary_exits`, `sync_aggregate`, `bls_to_execution_changes`, `payload_attestations` (PQ).

**`BeaconState`**: progressive, width 53, gaps 8, 9, 10, 22, 23, 28, 46, 47, 50. 44 fields.

| Index | Field |
|---|---|
| 0–7 | as Gloas |
| 8, 9, 10 | gaps: `eth1_data`, `eth1_data_votes`, `eth1_deposit_index` (Heze, EIP-8015) |
| 11 | `validators`, of PQ `Validator` |
| 12–21 | as Gloas (`balances` … `inactivity_scores`, Casper FFG included) |
| 22, 23 | gaps: sync committees |
| 24–27 | `latest_block_hash` … `historical_summaries` |
| 28 | gap: `deposit_requests_start_index` (Heze, EIP-8015) |
| 29–37 | as Gloas (`deposit_balance_to_consume` … `proposer_lookahead`) |
| 38 | `builders`, of PQ `Builder` |
| 39–45 | as Gloas (`next_withdrawal_builder_index` … `ptc_window`), `ptc_window` of `PTC_SIZE_PQ` members |
| 46, 47 | gaps: Heze's `validator_pq_registrations`, `builder_pq_registrations` |
| 48, 49 | `validator_preregistrations`, `builder_preregistrations` |
| 50 | gap (upstream `pq`'s aggregation committee window) **[inferred]** |
| 51 | `attesting_sets` |
| 52 | `core_entry_balance` |

Gloas's indices 38 to 45 match master's `BeaconStateSchemaGloas` (`BUILDERS_FIELD_INDEX` 38 … `PTC_WINDOW_INDEX` 45).

### 4.4 State transition

Order of calls; steps that differ from Gloas/Heze are in bold.

- `process_epoch`: justification and finalization (**core target votes against the current core's stake**, `get_core_target_balance`), inactivity updates (**eligible = previous attesting set plus slashed and not withdrawable**), rewards and penalties (**`PARTICIPATION_FLAG_WEIGHTS_PQ` 15/26/15, denominator the previous attesting set's stake, orbit scaled**), registry updates, slashings, **pending deposits (keys from `compute_validator_deposit_pubkey`, legacy keys exited)**, pending consolidations, builder pending payments, effective balance updates, slashings reset, randao mixes reset, historical summaries, participation flag updates, proposer lookahead (**proposers from all active unslashed validators**), **`process_attesting_set_update`**, PTC window, **`process_preregistration_expiry`**. Removed: sync committee updates (and with Heze the eth1 data reset).
- `process_block`: parent execution payload (**PQ requests; a pre-upgrade full parent checked against the Heze type**), header, withdrawals, bid (**XMSS, self-build signature all zero**), **randao (VRF proof)**, **operations**. No sync aggregate, no eth1 data.
- `process_operations`: **`has_valid_signature_counts(body)` first**, proposer slashings (XMSS), attester slashings (signature lists), attestations (signature lists, **orbit-scaled proposer reward**), then **at most `MAX_ORBIT_ATTESTATION_SIGNATURES_PER_BLOCK` orbit signatures** (`get_orbit_attestation_signature_count`, against each attestation's target-epoch orbit). No exits, BLS changes or payload attestations.
- `apply_parent_execution_payload` processes deposits (**a BLS key is ignored; preregistration-checked**), withdrawals, consolidations, builder deposits (**preregistration-checked, legacy keys exited**), builder exits, **validator and builder preregistrations, voluntary exits**. Heze's PQ registration requests are no longer processed.

| Spec functions | Teku class (new classes in `ethereum/spec/.../logic/versions/pq/`) |
|---|---|
| `shake256` | `infrastructure/crypto` beside `Hash.sha256` (A9) |
| `xmss_sign`, `xmss_verify` | `infrastructure/xmss`: `Xmss`, `XmssSignatureVerifier` |
| `compute_signing_root` (40 bytes) | `helpers/MiscHelpersPq`, and the signer's signing roots (J2) |
| `compute_ptc`, `compute_vrf_leaf`, `compute_legacy_xmss_pubkey`, `compute_legacy_vrf_root`, `compute_deposit_pubkey` (builders), `compute_validator_deposit_pubkey`, `compute_deposit_vrf_root`, `compute_pre_fork_execution_requests_root` | `helpers/MiscHelpersPq` |
| `is_legacy_pubkey`, `is_valid_vrf_proof`, `is_pending_validator`, `is_valid_indexed_attestation` | `helpers/PredicatesPq`, `util/AttestationUtilPq` |
| `get_attesting_set`, `get_active_validator_indices`, `get_eligible_validator_indices`, `get_attesting_candidates`, `get_total_active_stake`, `get_total_core_balance`, `get_core_target_balance`, `get_beacon_proposer_indices`, `get_core_entry_churn_limit`, `get_core_rank`, the four signature counts (`get_orbit_attestation_signature_count` reads the state), `get_base_reward_per_increment`, `get_attester_base_reward`, `get_validator_preregistration`, `get_builder_preregistration` | `helpers/BeaconStateAccessorsPq`, with per-epoch caches |
| `queue_excess_active_balance`, `initiate_validator_exit`, `initiate_validator_consolidation`, `initiate_builder_exit`, `remove_*_preregistration`, `add_validator_to_registry`, `get_validator_from_deposit`, `add_builder_to_registry` | `helpers/BeaconStateMutatorsPq` |
| `compute_core_indices_and_update_churn`, `compute_orbit_indices`, `process_attesting_set_update` | `statetransition/epoch/AttestingSets` |
| `process_epoch`, `process_justification_and_finalization`, `get_flag_index_deltas`, `apply_pending_deposit`, `process_pending_deposits`, `process_preregistration_expiry` | `statetransition/epoch/EpochProcessorPq`, `ValidatorStatusFactoryPq`, `RewardsAndPenaltiesCalculatorPq` |
| `verify_block_signature`, `process_block`, `process_randao`, `process_execution_payload_bid`, `verify_execution_payload_bid_signature`, `process_operations`, `process_proposer_slashing`, `process_attestation`, `process_parent_execution_payload`, `apply_parent_execution_payload` | `block/BlockProcessorPq`, `operations/OperationSignatureVerifierPq` |
| `verify_execution_payload_envelope_signature` | `execution/ExecutionPayloadVerifierPq` |
| `get_execution_requests_list`, the deposit, withdrawal, consolidation, builder deposit and exit, preregistration and voluntary exit request processors | `execution/ExecutionRequestsProcessorPq`, `ExecutionRequestsDataCodec` |
| `compute_weak_subjectivity_period` | `weaksubjectivity/WeakSubjectivityCalculatorPq` |
| `upgrade_to_pq` and the fork helpers | `forktransition/PqStateUpgrade` (phase U) |

### 4.5 The upgrade (`fork.md`, phase U)

`upgrade_to_pq(pre)` at the first slot of `PQ_FORK_EPOCH`, on a Heze state:

At `eda0e51e`; 4.11 says what changed since `60cdd0746`.

1. `remove_unfinalized_pq_registrations`: keep only the validator **and builder** registrations with `slot <= compute_start_slot_at_epoch(finalized_checkpoint.epoch)`. One rewritten after that counts as unregistered. Heze's validator guide turns this into a deadline: the last write by the first slot of epoch `PQ_FORK_EPOCH - 2`, earlier if finality lags.
2. `compute_validators`: a registered validator gets `pq_data[:40]` as its key and `pq_data[40:]` as its VRF root; registrations of a key derived from some validator's BLS key are ignored. Everyone else gets `shake256(bls_pubkey ‖ 0x00)` and `shake256(bls_pubkey ‖ 0x01)`, `exit_epoch = min(exit_epoch, epoch)`, and (unless slashed) `withdrawable_epoch = min(withdrawable_epoch, epoch + UNREGISTERED_VALIDATOR_WITHDRAWABILITY_DELAY)`.
3. `compute_builders` likewise; an unregistered builder is withdrawable at once. Pending payments of unregistered builders are cleared, or moved to pending withdrawals if they reached the quorum.
4. `compute_pending_deposits`: a deposit for an existing validator gets `XMSS_DEPOSIT_PREFIX ‖ new key`; one for a validator that does not exist keeps its BLS key and is refunded by an immediate exit after the upgrade (if the sweep pays its credentials); one that names an XMSS key is removed, since it is not valid before the upgrade.
5. The new state: sync committees, Heze's registration lists and eth1 fields gone; preregistrations empty; `core_entry_balance` 0.
6. `initialize_attesting_sets`: the epoch before gets an empty set; the upgrade epoch and the next share one core, the top `CORE_SIZE` non-exiting candidates by core rank with no entry budget, and each draws its own orbit. Each needs at least `SLOTS_PER_EPOCH` candidates.
7. The proposer lookahead and the `ptc_window` entries of the upgrade epoch and the next are drawn again from the upgraded state; the previous epoch's PTC entries are cut to their first `PTC_SIZE_PQ` members.

Gone since `60cdd0746`: `merge_consolidation_registrations` and its helpers (registrations with `PQ_CONSOLIDATION_PREFIX` naming a target BLS key, merged without churn, with an 8,192 ETH cap written into the credentials). The consolidation prefix left Heze too. consensus-specs PR 5989 (draft) proposes registration consolidations again.

### 4.6 Fork choice (`fork-choice.md`)

The Gloas fork choice with these changes:

| Change | Where in Teku |
|---|---|
| `get_attestation_score`, `calculate_committee_fraction`, `is_head_weak`, `get_node_support_between_slots`, `compute_committee_weight_between_slots`, `get_equivocation_score`, `get_current_target_score`: count only `get_fork_choice_indices(state)`, the core of the state's current epoch | vote weights (`getEffectiveActiveUnslashedBalances`), proposer boost and re-org thresholds (`calculateCommitteeFraction`); the FCR functions are O4 |
| `compute_honest_ffg_support_for_current_target`, `will_*_be_justified`: total is the core's stake | FCR (O4) |
| `on_block`: PTC vote arrays of `PTC_SIZE_PQ`; no `notify_ptc_messages` (blocks carry no payload attestations) | `ForkChoice`, the PTC vote tracking |
| `on_payload_attestation_message`: wire only, current slot only, XMSS signature | PTC message handling |
| `should_extend_payload`: the PTC overrules the proposer only by a margin, `has_payload_vote_margin` (votes for minus votes against over `PROPOSER_SCORE_BOOST` % of the committee) | `ForkChoiceUtilGloas` equivalent for PQ |
| `validate_on_attestation`: targets before `PQ_FORK_EPOCH` are not considered | attestation validation for fork choice |
| `get_slot_committee`: committees read from the head's ancestor at the slot, processed to the slot's epoch | FCR (O4) |
| `get_checkpoint_state`: a checkpoint before `PQ_FORK_EPOCH` is advanced through the upgrade and cached at `(PQ_FORK_EPOCH, root)` | phase U (U7) |

Engine API, Casper FFG checkpoints in the store, protoarray, proposer boost, late-block re-org: unchanged.

### 4.7 Networking (`p2p-interface.md`)

| Topic | Message | PQ rules |
|---|---|---|
| `beacon_block` | `SignedBeaconBlock` | reject on `has_valid_signature_counts` after decode, before any state is read; XMSS proposer signature against `get_head_state` |
| `beacon_attestation_0` | `SingleAttestation` | the only attestation subnet; ignore a target before `PQ_FORK_EPOCH`; ignore a target more than one epoch before the head state's epoch; committees from the head state processed to the target epoch; XMSS signature |
| `attester_slashing` | `AttesterSlashing` | reject over `MAX_ATTESTER_SLASHING_SIGNATURES_PER_BLOCK` signatures; each side non-empty, sorted, unique, one signature per index; XMSS |
| `proposer_slashing`, `payload_attestation_message`, `execution_payload_bid`, `proposer_preferences` | XMSS-signed | Gloas rules with XMSS; the PTC message rejects a pre-upgrade slot; preferences for the upgrade epoch are ignored unless it is genesis; a bid is ignored when the parent's payload exits the builder, matched by `request.pubkey[8:]` |
| gone | `beacon_aggregate_and_proof`, `sync_committee_*`, `bls_to_execution_change`, `voluntary_exit`, light client topics | |

- `ATTESTATION_SUBNET_COUNT_PQ` 1 and `SUBNETS_PER_NODE_PQ` 1: every node subscribes to subnet 0. `Attnets` keeps 64 bits; only bit 0 is set.
- `MetaData` is `(seq_number, attnets, custody_group_count)`, served by `GetMetaData` v4 (`/eth2/beacon_chain/req/metadata/4/`). The ENR has no `syncnets` after the upgrade.
- `ExecutionPayloadEnvelopesByRange`: a backfilled envelope from before the upgrade is not verified (its BLS key is gone); after it, XMSS.
- A node validates PQ gossip once its store reaches `PQ_FORK_EPOCH` and may queue earlier messages.

### 4.8 Validator (`validator.md`, `builder.md`)

- **Keys.** A 32-byte XMSS seed and a 32-byte VRF seed, generated independently. The XMSS key is hot. The VRF root is `compute_vrf_root(vrf_seed)`; a reveal is `compute_vrf_proof(vrf_seed, slot)`.
- **Leaves.** Each message at a new leaf from a per-key counter (`XMSSLeafCounter`, `get_next_xmss_leaf_index`), recorded as used before the signature is released, across restarts, crashes, concurrent requests and client migrations. A registered key's counter starts past every leaf used for an EIP-8483 proof of possession; the registration contract takes the leaf index big-endian in its calldata, while consensus signatures keep it little-endian. (Until `eda0e51e` the guide put that proof at leaf 0 and the counter at 1. orb-devnet-0's key tool signs it at the first leaf of the key's range.) A key must never be used by both a validator and a builder.
- **Assignments.** A validator attests only in epochs whose attesting set (core or orbit) holds it; committees come from the attesting set through the usual `get_beacon_committee`. Proposers come from all active unslashed validators, so a validator outside the set still proposes. No aggregation and no sync committee duties.
- **Attestation.** Broadcast as `SingleAttestation` on subnet 0, XMSS-signed.
- **Block.** RANDAO reveal is the VRF proof for the slot; attester slashings first (each split to at most `MAX_ATTESTER_SLASHING_SIGNATURES_PER_BLOCK // 2` shared indices, at most `MAX_ATTESTER_SLASHINGS_PQ` and `MAX_ATTESTER_SLASHING_SIGNATURES_PER_BLOCK` signatures in all); attestations from received `SingleAttestation`s with `compute_block_attestations` within the signatures left, of which at most `MAX_ORBIT_ATTESTATION_SIGNATURES_PER_BLOCK` from the orbit (`group_single_attestations` skips orbit attesters once that many are in), ordered: only those earning a new flag; the previous slot's first, then those still timely for source, then the rest (previous-epoch targets first); within a slot, data with more attesters first. A self-build bid carries the all-zero signature and value 0. `compute_new_state_root` uses the all-zero signature.
- **PTC** messages and **proposer preferences** are XMSS-signed; no preferences for the upgrade epoch.
- **Deposits after the upgrade**: preregister (signed at a new leaf, submitted to the system contract), then deposit with the prefixed key as the public key and the VRF root as the signature's first 40 bytes, followed by 56 zero bytes, with `0x01` or `0x02` credentials; exits through the EIP-8531 contract.

### 4.9 Easy to get wrong

From the spec text:

1. **`get_active_validator_indices` returns the attesting set** (core and orbit, sorted). Everything inherited that calls it now sees the attesting set: committees and shuffling, `get_total_active_balance` and through it the churn limits, `process_slashings`, the builder payment quorum, and the PTC (drawn from committees). `is_active_validator` is unchanged, and proposers, withdrawals, exits and request processing still use it.
2. `get_total_active_stake` (all active validators) is used only by `get_base_reward_per_increment`.
3. Justification compares core target balance with **`get_total_core_balance`, the core of the current epoch**, for both the previous and the current epoch's targets.
4. `get_flag_index_deltas` divides by the **previous attesting set's** stake. Orbit rewards **and** penalties are multiplied by `orbit_candidate_count` and divided by the orbit size after the loop; inactivity penalties are not scaled.
5. `process_attestation` pays the proposer with `get_attester_base_reward`, scaled for orbit attesters by the target epoch's attesting set.
6. `get_eligible_validator_indices` is the previous attesting set plus slashed validators not yet withdrawable. Inactivity scores change only for them.
7. `process_attesting_set_update` computes epoch `current + 2`, after effective balance updates and **before** `process_ptc_window`, which reads that epoch's committees. The ring holds previous, current and next; `get_attesting_set` asserts the epoch, so any read outside the ring is a bug or an ignore (gossip).
8. Core rank is `(MAX_EFFECTIVE_BALANCE_ELECTRA − effective_balance, uint64 of sha256(seed ‖ index)[0:8], index)`, lowest first, with `seed = get_seed(state, epoch, DOMAIN_ORBIT)` of the target epoch. The core is stored in rank order, the orbit in index order.
9. **Core entry** (`compute_core_indices_and_update_churn`): the previous core keeps every member still active (`is_active_validator`, so a slashed one stays until its exit epoch); a departure frees a seat but adds no budget. The budget is `core_entry_balance + get_core_entry_churn_limit` (the exit churn limit). Target validators outside the core enter in rank order: an entrant costs its effective balance, plus twice the balance of the lowest-ranked core validator it displaces when the core is full; the first that does not fit stops entry. The leftover is kept only while an entrant waits, else reset to 0. During an inactivity leak no one enters a non-empty core, which keeps its order, and the budget is left alone.
10. The orbit is drawn with `compute_shuffled_index(i, total, seed)` for `i < min(ORBIT_SIZE, total)`; `orbit_candidate_count` is the full number of candidates outside the core.
11. The maximum effective balance is Electra's: no PQ rule reads the withdrawal credentials' bytes 1 and 2, and `get_max_effective_balance` and `compute_balance_weighted_selection` are inherited unchanged (both were modified until `c49bb00df`).
12. **The orbit cap** is checked after all attestations are processed, counting each attester in its attestation's target-epoch orbit; a block over `MAX_ORBIT_ATTESTATION_SIGNATURES_PER_BLOCK` is invalid, not trimmed. The proposer skips orbit attesters past the cap when packing (4.8).
13. **The signing root is 40 bytes**, the 32-byte root and eight zero bytes. Everything signed with XMSS uses it.
14. **XMSS signatures are not unique.** A cache of verified signatures keys on the signature bytes, not only on key and message.
15. `Attestation.signature` is ordered by validator index across all its committees, not by committee position. `get_indexed_attestation` keeps it as is next to the sorted indices.
16. `has_valid_signature_counts` is the first check of `process_operations` and of `beacon_block` gossip.
17. The RANDAO mix is `sha256(prev_mix ‖ secret ‖ DOMAIN_RANDAO)`, not an XOR.
18. VRF: `leaf = shake256("VRF_LEAF" ‖ secret ‖ uint64_le(index))`; at each height the slot's bit puts the sibling left (1) or right (0); 32 levels; nodes are 40 bytes. Secrets come in batches of 1,024 from one SHAKE256 stream.
19. A deposit's key field is 8 zero bytes and the XMSS key; anything else is a legacy BLS key. **A validator deposit request with a legacy key is ignored and its amount is lost**; only deposits pending at the upgrade can carry one, and each makes an exited validator (exit at once, no churn). A builder deposit with a legacy key makes an exiting builder. Withdrawal and consolidation requests with a legacy key are ignored. **A builder exit request strips 8 bytes without checking the prefix.**
20. **A validator deposit's key is bound to its withdrawal credentials**: `compute_validator_deposit_pubkey(pubkey, withdrawal_credentials)` gives `shake256(bls_pubkey ‖ withdrawal_credentials ‖ 0x02)` for a legacy key, so an earlier deposit with other credentials cannot take the key. Every validator-deposit path reads it (`is_pending_validator`, `apply_pending_deposit`, `process_pending_deposits`, `process_deposit_request`); builder deposits keep `compute_deposit_pubkey`.
21. A deposit with BLS (`0x00`) credentials for a new key creates nothing (EIP-8365, inherited).
22. Preregistration expiry is measured against the epoch of `latest_execution_payload_bid.slot`, not the state's epoch.
23. The self-build bid's signature is 2,264 zero bytes; a self-built envelope is verified against `latest_block_header.proposer_index`'s key.
24. PTC votes arrive only from the wire, for the current slot only; blocks carry none.
25. Fork choice weighs only the core of the justified checkpoint state's epoch.
26. **Leaves.** The spec's test keys are pruned to the 1,024 leaves from `2^15 − 2^9` (`TEST_KEY_FIRST_LEAF`), "which hold the last reserved leaves and the first ones above them". The reservation of `[0, 2^15)` comes from the upstream-`pq` devnets' fixed leaf map (Prysm's leaf protection, `pq-devnet-2`'s cache layout, 3.4). `pq-orbit` consensus accepts any leaf, and its guide uses a counter that starts past the registration's proof of possession (4.8). **[inferred]** The range is kept only so that the test keys stay valid. A pruned key's counter must start inside its range.
27. `XMSSSignatures` has a type limit far above what a block may hold; only `has_valid_signature_counts` bounds a block, so the gossip size limit and the decoder must cope with a large valid list.

Teku-specific:

28. Teku's epoch processing does not call `get_active_validator_indices`; it builds `ValidatorStatuses`. "Active in an epoch" there must mean "in that epoch's attesting set", or justification, rewards, inactivity and slashings silently use every active validator.
29. Caches keyed by BLS key (`ValidatorIndexCache`, the public-key caches, builder index cache, slashing protection, the VC's key lookups) have no PQ meaning; PQ lookups go by the 40-byte key.
30. Global caches keyed by epoch or seed (committee assignments, duties, shufflings) must not serve an attesting set computed elsewhere; within one state the `TransitionCaches` are safe **[verify]** for every global cache in U6.
31. The participation weights are read per milestone since B3 (`MiscHelpersAltair.getParticipationFlagWeights()`, Altair's list made private). `MiscHelpersPq` overrides it with `PARTICIPATION_FLAG_WEIGHTS_PQ` (E1); `MiscHelpersAltairTest` already expects 15/26/15 on PQ, and runs it once tests on every milestone include PQ.

### 4.10 What 160-bit leanXMSS changed

Decision 3. The spec adopted leanVM 0.24 at `eda0e51e` ("Adopt 160-bit leanXMSS and 40-byte VRF values for PQ Orbit", consensus-specs PR 6005), and `lean-pq` 0.24.0-beta.1 implements it. This section is read from the spec at the pin; it was **[inferred]** from `ethereum/lean-xmss` before.

| | 144-bit (`60cdd0746`, lean-pq 0.23) | 160-bit (`eda0e51e`, lean-pq 0.24) |
|---|---|---|
| Hash values, `P`, randomizer | 18 bytes, Keccak-256 truncated | 20 bytes, Keccak-256 truncated |
| One-time keys (WOTS+C) | 72 chains of 4 positions, target sum 147 | 80 chains of 4 positions, target sum 160 |
| Tree | height 32 | height 32 |
| Public key, `XMSSPubkey` | `Bytes36` | `Bytes40` |
| Signature, `XMSS_SIGNATURE_SIZE` | 1,894: leaf index 4, randomizer 18, 72 chain values, 32 path nodes | 2,264: the leaf index (4 bytes, little-endian), then 2,260 |
| Message, the signing root | 36: the 32-byte root and 4 zero bytes | 40: the root and 8 zero bytes |
| `shake256` output | 36 bytes | 40 bytes |
| VRF: `VRFRoot`, `compute_vrf_leaf`, secrets, nodes | 36 bytes | 40 bytes |
| `VRFProof` | 33 × 36 = 1,188 bytes | 33 × 40 = 1,320 bytes |
| `XMSS_DEPOSIT_PREFIX`, and request keys read as | 12 zero bytes, `[12:]` | 8 zero bytes, `[8:]` |
| `compute_deposit_vrf_root` | `signature[:36]` | `signature[:40]` |
| Heze `pq_data`: validator, builder | 72 (key ‖ root, or the consolidation prefix ‖ a BLS key), 36 | 80 (key ‖ root), 40 |
| Heze request records: validator, builder | 140, 104 bytes | 148, 108 bytes |

What stays: 2^32 leaves (`XMSS_KEY_LEAVES`), depth 32, `VRF_SECRET_BATCH_SIZE`, one signature per leaf and the leaf counter, the 32-byte seed and its derivations (ERC-8517; the upstream-`pq` devnets' `sha256("leanxmss-seed" ‖ sk)`), Keccak-256 and SHAKE256. The spec's test keys keep their range (`TEST_KEY_FIRST_LEAF` = 2^15 − 2^9, 1,024 leaves), so `xmss_kat.json`, `xmss_pubkeys.bin` and the VRF known answers change only in their bytes.

Size: each attester's signature grows by 370 bytes, about a fifth. A full mainnet block's 1,024 signatures grow from about 1.9 MB to about 2.3 MB (risk 7).

**Security.** "160-bit" names the hash length, 20 bytes. What `ethereum/lean-xmss` proves (its README and `formal/`, read 2026-12-16):
- **The bound:** 159-bit SUF-CMA in the random permutation model, over Keccak-f[1600]. A forgery succeeds with probability at most `(q + 126) / 2^159`, where `q` counts the adversary's permutation calls. Bit security is as Kudinov, Wagner and Wambsgans define it ("The Exact Bit Security of Hash-Based Signatures", eprint 2026/2626, Definition 5).
- **Its conditions:** the bound holds for a classical adversary and for one signature per leaf, which J1's counter keeps.
- **Quantum:** lean-xmss states no level against a quantum adversary. Grover's generic search on 20-byte values would leave about 80 bits **[inferred]**.
- **Status:** it is under audit and "may change for security reasons" (risk 2).

Since S1 and S2 (`9393a48267`), `XmssConstants` (40, 2,264, 40) and `Vrf.NODE_SIZE` (40) are the 160-bit sizes. B3's `PqConstants` (`XMSS_SIGNATURE_SIZE` 1,894, `XMSS_PUBKEY_SIZE` 36, `VRF_NODE_SIZE` 36, a 12-byte prefix) keep the 144-bit ones until S3, so the two disagree until then. Only `PqConstantsTest` reads `PqConstants`' sizes yet.

### 4.11 What else changed from `60cdd0746` to `eda0e51e`

Read from `git diff 60cdd0746 eda0e51e -- specs/_features/pq specs/heze configs presets` and the test helpers. Most of the 240 commits are merges, wording and EIP tags. The rule changes, and the entries they touch:

| Change | Spec | Entries |
|---|---|---|
| `CORE_SIZE` 6,144 → 7,168, `ORBIT_SIZE` 2,048 → 1,024 (configs) | `fb56b74f1` | S3 (B2's values) |
| `MAX_EFFECTIVE_BALANCE_PQ` removed: no PQ `get_max_effective_balance`, `compute_balance_weighted_selection` or `bytes_to_uint16`; core rank uses `MAX_EFFECTIVE_BALANCE_ELECTRA` | `c49bb00df` | S3 (B2's preset key), E2, E3, E4 |
| `MAX_ORBIT_ATTESTATION_SIGNATURES_PER_BLOCK` (preset 128, minimal 16), checked after the attestations; `get_orbit_attestation_signature_count`; the proposer stops packing orbit signatures at the cap | `4a0a75c40`, `eda0e51e` | S3, E3, F4, H3 |
| Flag weights renamed `TIMELY_SOURCE_WEIGHT_PQ`, `TIMELY_HEAD_WEIGHT_PQ`, `PARTICIPATION_FLAG_WEIGHTS_PQ`; same values; `SYNC_REWARD_WEIGHT` is no longer restated | `b4a00e5ab` | S3 (B3's names) |
| `compute_validator_deposit_pubkey`: a legacy validator deposit's key is `shake256(pubkey ‖ withdrawal_credentials ‖ LEGACY_DEPOSIT_PUBKEY_DOMAIN)`, `LEGACY_DEPOSIT_PUBKEY_DOMAIN` = `0x02` | `5cf7defb1` | S3, E1, E7, F5 |
| A deposit request naming a BLS key is ignored, its amount not credited | `9b46ad6ce` | F5 |
| Core entry by quorum drift: core members stay while active; a departure adds no budget; the churn limit is the exit churn limit; a displaced validator costs twice its balance; during a leak the budget is left alone (it stays below `3 * MAX_EFFECTIVE_BALANCE_ELECTRA`) | `5f07d0fe8` | E3, E5 |
| `get_core_target_balance` factored out of justification (same result) | `152c7cdd0` | E3, E6 |
| Weak subjectivity: exit churn weighted 2/3, core entry churn 1/3 | `5f07d0fe8` | O5 |
| The upgrade: no consolidation merge; builder registrations also need finality (`remove_unfinalized_pq_registrations`); pending deposits naming an XMSS key removed, legacy ones refunded only to credentials the sweep pays; the PTC of the upgrade epoch and the next redrawn | `dcf80de99`, `ab9d310cc`, `c9ff9d9a8`, `10da2bfc6`, `59201b2e6`, `196f71028` | U5, U6 |
| Heze: `PQ_CONSOLIDATION_PREFIX` removed; builder registrations get a `slot`; `pq_data` 80 and 40; a registration deadline in Heze's guide | `dcf80de99`, `cc381baf1`, `e956b70f8` | U2 |
| Genesis: the pyspec helper calls `initialize_attesting_sets` (a core of at most `CORE_SIZE` by rank and a drawn orbit) instead of putting every validator in the core in index order | `f57febd8c`, `3aa8c09c6` | F8, 5.13 |
| Validator guide: the leaf counter starts past the registration's proof-of-possession leaves (not at 1); the registration contract takes the leaf index big-endian | `e956b70f8` | J1 |
| New PQ test modules: `xmss/verify` (a general suite), `random`, `sanity/slots`, `transition/stake_totals`, unit tests (6.3). Removed: PQ's own `withdrawals` and `effective_balance_updates` modules (both tested the 8,192 ETH cap) and `fork/test_pq_fork_merge`. The `ssz_static` vectors no longer cover `XMSSSignatures` and `Deposits`. The vectors' config sets `CHURN_LIMIT_QUOTIENT_GLOAS` to 2^40 (3.6) | `c49bb00df`, `dcf80de99`, others | S1, C5, F7, U5 |

Fork choice and p2p changed only in EIP tags and the `[8:]` builder-exit match (4.7). The state, block body and request containers keep their layouts (4.3).

---

## 5. Design decisions

Each is the default this plan assumes. Alternatives are listed where the choice is not obvious.

### 5.1 One milestone

- `SpecMilestone`: `…, GLOAS, HEZE, PQ`.
- **Config:** `SpecConfigPq extends SpecConfigHeze`, following `pq-dc-yolo`'s `SpecConfigPqdc` (B2): `SpecConfigPqImpl`, `PqBuilder`, `NetworkingSpecConfigPq`, `DelegatingSpecConfigHeze`. Keys keep the spec's names. Unknown keys of other features in the spec's config files go on the ignore list. When PQ is scheduled at genesis, earlier forks left in the far future are pulled to its epoch.
- **Presets:** one `pq.yaml` per preset (mainnet, minimal, gnosis, swift); gnosis and swift follow mainnet **[inferred]**.
- **Schemas:** `SchemaDefinitionsPq extends SchemaDefinitionsHeze`, so `toVersionGloas()` and `toVersionHeze()` callers keep working; master's Heze adds only the inclusion-list schemas.
- **Logic:** every class extends its Gloas counterpart; the epoch processor extends `EpochProcessorHeze`, whose EIP-8365 rule PQ's `apply_pending_deposit` keeps.
- **Heze is not changed for the genesis path.** The upgrade path changes it (U1–U4).

### 5.2 Reuse

Three kinds, each with its own review:

| Kind | Source | Review |
|---|---|---|
| Cherry-pick | `zilm/pq-dc-yolo`, the commits of 3.2 | Only the pick's changes; the source hash is in the body |
| Template | `zilm/pq-dc-yolo` B1–B5 | Full review, diffed against the template (`git diff <template> HEAD -- <files>`) |
| Port | `origin/pq-devnet-2` and siblings | Full review against the spec; the source file is named; `git diff --no-index <(git show origin/pq-devnet-2:<old path>) <new path>` |

A port is renamed only where the source is fork-specific and changed to 40-byte keys, 2,264-byte signatures and SHAKE256. Everything that depends on the EIP8483 milestone, leanVM, aggregation committees or 16 subnets is left out.

### 5.3 Build standalone, switch late

Until D9, `SchemaDefinitionsPq` is Heze's; until F7, `SpecLogicPq` is Heze's logic. New containers and logic classes are constructed directly in their tests. D9 switches the schemas, which the `ssz_static` vectors gate; F7 switches the logic, which the operations, epoch and sanity vectors gate. Between them a PQ spec has PQ containers and Heze logic and only PQ-named tests use it.

Tests on every milestone stop at Heze unless they name PQ (B1), so neither switch touches them.

### 5.4 Types shared with older forks

| Type today | For PQ | Why |
|---|---|---|
| `Validator` | Interface (C1, cherry-picked): `ValidatorPhase0` and `ValidatorPq` (nine fields). `getPublicKey()` throws on a PQ validator; `getXmssPublicKey()` and `getVrfRoot()` are added. | `BeaconState.getValidators()` needs one element type |
| `Builder` | Interface, with `BuilderGloas` and `BuilderPq` (C2) | same |
| Signed block, header, bid, envelope, preferences, PTC message | One class each; the schema decides BLS or XMSS. `getSignature()` throws on XMSS; `getXmssSignature()` is added (C3, C4). | A generic signature type would touch about 180 files |
| `Attestation`, `IndexedAttestation`, `SingleAttestation`, `AttesterSlashing` | PQ classes that **implement** Teku's interfaces: `AttestationData`, bits and committee bits are unchanged. `getAggregateSignature()` and `getSignature()` throw; `getXmssSignatures()` / `getXmssSignature()` are added. | Most attestation code (committee bits, data, indices, fork choice votes) works as is; only signature handling and aggregation need PQ branches |
| `BeaconBlockBody` getters | `getRandaoReveal()` throws; `getVrfRandaoReveal()` is added. Exits, BLS changes, payload attestations and the sync aggregate report none; `getEth1Data()` and deposits throw **[verify]** in D8 that only replaced code reads them. | Generic code that walks a block sees no such operations, which is true |

`pq-dc-yolo` kept attestations out of the interface because EIP-8453 changed `AttestationData`; `pq-orbit` does not, so the cheaper choice is right here. The cost is that aggregation code must be unreachable on PQ (H1, H2), and a test proves it.

### 5.5 State accessors

`BeaconStatePq extends BeaconStateGloas`. Sync committees, the eth1 fields and `deposit_requests_start_index` throw `UnsupportedOperationException`. The Casper FFG fields are unchanged, so no checkpoint adapter is needed, unlike `pq-dc-yolo`. New: `getAttestingSets()`, `getCoreEntryBalance()`, the two preregistration lists.

### 5.6 The attesting set inside Teku

- `BeaconStateAccessorsPq.getActiveValidatorIndices(state, epoch)` reads the attesting set, cached per epoch in `TransitionCaches` as today. `getTotalActiveBalance` then follows by itself, and so do committees, churn limits and the PTC (4.9, 1).
- `getAttestingCandidates` replaces it where the spec uses `is_active_validator` over the registry: proposers (`get_beacon_proposer_indices`, the Fulu proposer lookahead), the core update, `get_total_active_stake`.
- **Epoch processing:** `ValidatorStatusFactoryPq` sets "active in the previous/current epoch" from the attesting sets and adds core membership (3.6: "active" keeps its meaning, and the place in the sets is added beside it). `TotalBalances` gains the core totals. Justification, rewards (with orbit scaling in `RewardsAndPenaltiesCalculatorPq`), inactivity and slashings then read the right sets without forking `AbstractEpochProcessor`. **[verify]** in E6 that no other caller of the statuses assumes "active" means `is_active_validator`.
- **Key lookups:** a PQ pubkey-to-index cache keyed by the 40-byte key, used by deposits, requests, preregistrations and the validator client.

### 5.7 Fork choice

Protoarray and `ForkChoice` stay. PQ changes three inputs:

- **Vote weights:** `BeaconStateUtil.getEffectiveActiveUnslashedBalances` for PQ gives zero to everyone outside the core of the justified state's current epoch.
- **Committee fraction:** `calculateCommitteeFraction` for PQ sums the unslashed core, which changes proposer boost and the re-org thresholds in the store.
- **PTC:** vote arrays of `PTC_SIZE_PQ`, votes only from the wire for the current slot, `should_extend_payload` with the margin.

Fast confirmation is refused on PQ in version 1 (M1); its PQ changes (core-only scores, committees from ancestors) are O4.

### 5.8 Attestations without aggregation

- **Gossip:** `SingleAttestation` on subnet 0, validated with XMSS and committees from the head state advanced to the target epoch (L4).
- **Pool:** `SingleAttestationPoolPq` keeps verified single attestations grouped by data root, as long as they can still be included (current and previous epoch targets), with the inclusion record needed for the guide's "earns a new flag" rule (3.6: the block's state serves instead). It never aggregates. `AggregatingAttestationPoolV2` is not started on PQ.
- **Verified-signature cache:** keyed by `(pubkey, signing root, signature bytes)`, so block import does not verify again what gossip verified (4.9, 14).
- **Block attestations:** `compute_block_attestations` with the guide's ordering and the signature budget (H3).
- **Fork choice** gets single attestations from gossip and indexed attestations from blocks as today, through `AttestationManager`, with XMSS checks in place of the BLS batch.

### 5.9 Crypto

- **No process-wide crypto switch** (as `pq-dc-yolo` 5.11). Whoever checks a signature is given an `XmssSignatureVerifier` (`LEAN_XMSS` or `NOOP`, from A2), the way `BLSSignatureVerifier` is passed. `SpecLogicPq` is given its verifier when the `Spec` is built; `SpecFactory` always passes the real one; tests name theirs.
- **Reference tests** set the verifier from the vector's signature setting **[verify]** how `pq` vectors mark real and stub XMSS signatures (the spec's `xmss_active`, `STUB_SIGNATURE` of `0x11` bytes).
- **Batching:** XMSS has none. A block carries up to 1,024 signatures (minimal 128). Verification runs on the existing signature-verification executor, in parallel, behind the verified-signature cache (5.8). Measured in S1 on lean-pq 0.24.0-beta.1 (this machine, one thread): a verification takes about 14 µs, so a full block's 1,152 take about 16 ms on one core; a signature takes about 27 ms to make. On 0.23.0-beta.3 (A8) they were 12 µs and 25 ms.
- On a PQ network the node calls `LeanPq.setup` at startup and logs `LeanPq.protocolVersion()`. (Not since V14: `eth-xmss-vrf` has neither.)
- The devnet's key tool measured leanVM 0.24 on an Apple M5 Max (`eth2-val-tools` PR #4, README):
  - leanXMSS on one core: 1.25 s for 2^16 leaves and 4.9 s for 2^18. A full key would take about 22 h, extrapolated.
  - On the GPU (Metal): a full leanXMSS key in about 17 min, extrapolated. A full VRF tree in 8.4 s, or 1.9 min on 18 CPU threads.
  - One 160-bit one-time key costs 266 Keccak permutations, against 237 at 144 bits.

**What 160 bits costs.** S1 measured it through Teku's `xmss` module on one thread, with a scratch benchmark that is not in the tree. A8's figures on 0.23.0-beta.3 are in brackets.

| Operation | lean-pq 0.24.0-beta.1 (0.23.0-beta.3) |
|---|---|
| XMSS key build | 49,000 leaves/s (60,600): 2^16 leaves in 1.35 s, 2^18 in 5.35 s, 2^20 in 21.4 s (17 s); a full key about 24 h (20 h) |
| XMSS cache of 2^20 leaves | 20,488 bytes (18 KB), loads in 1.6 ms (under 1 ms) |
| XMSS sign / verify | 26.7 ms (25) / 14.3 µs (12) |
| VRF proof / verify | 0.28 ms from a tree pruned to 2^20 slots / 0.0072 ms (0.006). A8's 0.05 ms proof was not measured the same way, so the two do not compare |
| Full VRF tree | 1,040 s in the opt-in full-tree test, about 17 min (16 min) |

### 5.10 Keys

- **Devnet keys:** orb-devnet-0's convention (decision e). `eth2-val-tools` (PR #4, leanVM 0.24) derives ERC-8517 seeds from the validators' mnemonic: an account seed from the chain ID, the role and the account index, then the leanXMSS and VRF seeds from it (`pq-seeds`, `pq-keys`). That is A7's derivation **[verify]** against the tool's `pq-seeds` output before J3. The tool writes, per account:
  - `<name>.bin`: 80-byte records, the 40-byte key then the 40-byte VRF root;
  - `<name>.xmss`: the leanXMSS tree cache, as `XmssSecretKey.CacheBytes`;
  - `<name>.vrf`: the VRF root, then `VrfKey.CacheBytes`;
  - `<name>.json`: the ranges and the leanVM release.

  A client loads a key from its seed, public key and cache instead of building it (J4). The upstream-`pq` devnets derived both seeds from the BLS secret key (`sha256("leanxmss-seed" ‖ sk)`, `sha256("vrf-seed" ‖ sk)`; Prysm, Lighthouse, `pq-devnet-2` #11702), and `pq-fast-yolo` J3 did too. That is now for interop keys at most.
- **ERC-8519 keystores (O1).** This is how a devnet hands its keys to the clients.
  - **The package.** `ethereum-package`'s `pq-orb` branch (`cc31fe7`) runs `pq-keys --xmss-leaves 0:65535 --vrf=false --xmss-cache=false`, so it ships keystores and no caches. It gives Teku `--validator-keys=<pq-keys/teku-keys>:<pq-keys/teku-secrets>`, which hold `0x<XMSS key>.json` and `0x<XMSS key>.txt`. Lodestar gets `--pq.keystoresDir`, `--pq.xmssLeaves=0:65535` and `--pq.vrfSlots=0:1048575`.
  - **The format** until orb-devnet-2, which has a newer one (status page), as `eth2-val-tools` (`internal/pq/erc8519`) and Lodestar (`signers/erc8519.ts`) implement it:
    - version 5 and scheme `leanxmss`. `pubkey` is the 40-byte XMSS key in hex without `0x`, and `path` is `m/5326/3600/<chain id>/0/<account>`;
    - scrypt or PBKDF2 (HMAC-SHA256), with `dklen` 64;
    - `aes-256-ctr`, with key `dk[0:32]` and a 16-byte IV. The message is the 32-byte ERC-8517 account seed, which A7's derivation expands into the XMSS and VRF seeds;
    - the password normalized as in EIP-2335.
  - **The checksum** is `sha256(dk[32:64] ‖ cipher message)`, as the tool and Lodestar (which follows the ERC at `c3874cb5`) compute it. The ERC's current text also hashes a 36-byte public key, and its checksums differ; which one the ERC settles on is **[verify]**.
  - **Vectors:** `eth2-val-tools`' `erc8519_test.go` has one scrypt and one PBKDF2 keystore, and the ERC gives the leanXMSS seed of their account seed.
  - **No BLS key.** Such a validator has none, and Teku's validator client keys validators by BLS key. `pq-fast-yolo` (`4c5df5172a`) does three things:
    - it keeps the validator under a placeholder BLS key, `sha256("teku-erc8519-placeholder-bls-key" ‖ XMSS key)` with the top two bits cleared, whose signer refuses every BLS signature;
    - it finds the validator in the state by its XMSS key (J5);
    - it refuses to start if the key built over 0:65535 is not the keystore's `pubkey`.

    The key manager API, the slashing protection export and the key cache's file name show the placeholder.
- **XMSS key range.** A full key (2^32 leaves) takes about 20 hours to build on one core (60,600 leaves a second on lean-pq 0.23.0-beta.3; a pruned key of 2^20 leaves takes 17 s and caches in 18 KB; 5.9 for 0.24). A pruned key has a different public key from the full key of its seed, so the range is part of the key. The devnet's key tool takes the ranges as parameters of the network (`--xmss-leaves`, `--vrf-slots`, `first:last` or `full`), records them in `<name>.json`, and signs the registration's proof of possession at the first leaf of the range. orb-devnet-0's genesis uses XMSS leaves 0:65535 and VRF slots 0:1048575 (ethPandaOps, 2026-12-16; also `ethereum-package`'s defaults). These are the ranges `pq-fast-yolo`'s devnet keys already use. The spec's test keys use `[2^15 − 2^9, 2^15 + 2^9)`. Since leanVM 0.26 and `eth-xmss-vrf` a key is only ever over the leaves `0` to `2^n − 1`, and the spec's test keys over `0` to `1023` (V14).
- **VRF tree.** Depth 32, SHAKE256. A full tree takes about 16 minutes on one core (lean-pq 0.23.0-beta.3; about 17 on 0.24, 5.9) and caches in 2.4 MB; a proof from it takes about 0.05 ms. A8 checked that lean-pq's tree is the spec's. A pruned VRF tree has another root, so the tree is pruned exactly as the network's key tool prunes it (`--vrf-slots`), and not otherwise.
- **Interop keys:** the spec's test-key scheme (seed from the index, pruned range above), so Teku's tests can build the genesis states and blocks the spec builds (F8). Prysm and Lodestar take interop keys from an ERC-8517 mnemonic instead. For M4, `pq-fast-yolo` gives interop validator i account i's seeds (`--Xinterop-pq-mnemonic-file`), and `teku genesis mock --Xpq-mnemonic-file` writes their genesis.
- **Caches:** the XMSS key cache (A3) and the VRF tree cache (A4), saved next to the key on first build.
- **At 160 bits** (phase S) the seeds and their derivations stay; the public keys, and so every genesis and key cache, change. The key tool refuses 0.23 key directories.

### 5.11 Validator client, in process

The existing validator client is reused with these changes:

| Area | Change |
|---|---|
| Signing | `XmssSigner` beside `Signer`, for blocks, attestations, PTC messages, proposer preferences and self-built envelopes, over 40-byte signing roots (J2). A validator holds an XMSS signer, a VRF tree and its leaf counter. |
| Leaf protection | A counter file per key, synced before a signature is released; signing stops at the end of the key's range (J1). Teku's slashing protection still guards double blocks and attestations, keyed by XMSS key (J1; 3.6: it stays keyed by BLS key). |
| Duties | Attestation duties through the usual committee assignments (the attesting set makes them sparse); no aggregation, no sync committee; RANDAO reveal from the VRF tree; PTC and preferences signed with XMSS (K1–K4). |
| `ValidatorApiChannel` | Validator indices by XMSS key; block production takes a `VRFProof` as the reveal; attestations sent as PQ `SingleAttestation`s. `default` methods that throw unless `ValidatorApiHandler` overrides them; the remote handler is not touched. |

### 5.12 Persistence and restart

| Data | Kept | Where |
|---|---|---|
| Blocks, states, payloads | yes | existing database (state diff engine **[verify]** D6) |
| Leaf counter per key | yes | one small file per key, written and synced before a signature is released |
| Slashing protection | yes | existing slashing-protection files, named by XMSS key |
| XMSS key and VRF tree caches | yes | next to the key, rebuilt if missing |
| Single attestation pool | no | rebuilt from gossip |

### 5.13 Genesis

- **Version 1:** PQ at epoch 0. The node loads a PQ genesis state (SSZ) as it loads any genesis state; nothing in Teku builds one apart from interop and tests.
- **Who writes it:** ethPandaOps' genesis tooling: `ethereum-genesis-generator` and `eth-beacon-genesis`, each with a `pq` branch, which orb-devnet-0's checklist still has to move to leanVM 0.24 (3.7). The spec has no PQ genesis function.
- **The attesting sets** come from `initialize_attesting_sets`, which the spec names for genesis since `3aa8c09c6`. It gives epochs 0 and 1 one core, the top `CORE_SIZE` non-exiting candidates by core rank, with no entry budget, and draws each epoch's orbit; the epoch before gets an empty set. The pyspec genesis helper calls it since `f57febd8c`, and orb-devnet-0's page describes its result: the 7,168 largest of 24,000 validators in the core.
- **Ways that are now wrong:**
  - the pyspec helper before `f57febd8c` put every genesis validator in the core in index order, with an empty orbit (`pq-fast-yolo` F8 builds genesis this way);
  - Prysm's `SetGenesisAttestingSets` (3.4) ranked each epoch's core separately on a loaded state that has no core, and whether its `orb-devnet-0` still does is **[verify]**.

  Teku never changes a loaded genesis state.
- **Interop/tests:** Teku's interop genesis calls the same `initialize_attesting_sets` with the spec's test keys, so Teku's genesis equals the reference tests' genesis (F8).

### 5.14 What a PQ node does not start

Sync committee services and gossip, light client (gossip and RPC), aggregate gossip and the aggregating pool, the voluntary exit and BLS-change pools and topics, eth1 data voting, fast confirmation. `BeaconChainController` decides by the milestone (M2).

### 5.15 The live upgrade (phase U)

The upgrade needs a Heze that follows the spec: EIP-8015 (no eth1 fields and deposits), EIP-8483 (registrations with their `slot`, request types `0x05` and `0x06`, consolidation entries, removal on exit), and no inclusion lists. That is a change to master's Heze for every Heze network, so U1–U4 are planned as master-sized commits to be agreed with the Teku team. `pq-devnet-2`'s EIP8483 milestone (#11649, #11855, #11859) is the port source; the spec's Heze reference vectors (`v1.7.0-beta.6`, `TestFork` gaining Heze) are the gate. Then the upgrade itself (U5), the caches and duties around it (U6), fork choice and gossip across it (U7, U8, U10), and dual keys in the validator client (U9).

---

## 6. Checking against the executable spec

`pq` is a test-generator fork on `pq-orbit`, so this plan checks against real consensus-spec-tests vectors, generated locally.

### 6.1 Generating the vectors

- **Checkout:** an archive of the spec at the pinned commit in the session's scratch space, so the existing checkout stays on `dc-pq-yolo`, with its own virtual environment (9.1). `make pyspec` needs `uv`, which this machine does not have: the package is installed with `pip install -e '.[test]'` and the spec built with `python -m pysetup.generate_specs --all-forks`. Generating vectors (`make test reftests=true fork=pq preset=minimal`, and `preset=mainnet` for the gates that need it) needs `uv` in that environment **[verify]** at C5. `pq-devnet-2` measured about 15 minutes and 283 MB for minimal at upstream `pq@2f43bc0f9` **[verify]** for `pq-orbit`.
- **Pin:** `eth-reference-tests` gains a small resource recording the spec commit the PQ vectors must come from; a PQ test fails when the vectors' directory names another commit **[verify]** where the generator records it, or record it ourselves next to the directory.
- **Running:** `./gradlew :eth-reference-tests:referenceTest -Dteku.ref-test.root-dir=<spec archive>/reftests --tests 'tech.pegasys.teku.reference.pq.*'`. CI does not run them; every PQ commit that names a suite runs it locally and says so.
- **Heze vectors** (phase U): the `heze` suites of the same generation, or of the `v1.7.0-beta.6` release.

### 6.2 Suites and gates

| Suite | Gate for |
|---|---|
| `xmss/verify` (general, new at `eda0e51e`) | S1 (through the `xmss` module's tests until C5 wires the runner) |
| `ssz_static` (pq) | D9 |
| `epoch_processing` (`attesting_set_update`, `justification_and_finalization`, `rewards_and_penalties`, `pending_deposits`, `preregistration_expiry`, `effective_balance_updates`, `proposer_lookahead`, `slashings`, the rest) | E5, E6 |
| `operations` (`attestation`, `attester_slashing`, `proposer_slashing`, `randao`, `execution_payload_bid`, `parent_execution_payload`, `withdrawals`, the request processors) | F2–F6 |
| `sanity` (`blocks`, `slots`), `finality`, `rewards`, `random` | F7 |
| `fork_choice` (pq, without `post_fork`) | G4 |
| `networking` / gossip | L5 |
| `fork`, `transition`, `fork_choice` with `post_fork` | U5, U7 |
| `fast_confirmation` | O4 |

Known failures go in one list with a reason each, as `pq-devnet-2`'s `PQ_KNOWN_FAILURES`; the list must be empty at each gate.

### 6.3 Other checks

- **Spec unit tests with no vectors** (`test/pq/unittests/*` at `eda0e51e`): attester slashing gossip, attesting set, block attestations, config invariants, exited builder withdrawals, finalized registrations on a chain, fork-choice indices, fork choice across the upgrade, genesis attesting sets, the gossip head state's signer, legacy keys and upgrade gossip, payload vote counts, payload vote margin, PTC fork threshold, validator preregistration requests, voluntary exit requests, VRF proof, weak subjectivity, leaf counter. The max effective balance test is gone. Each becomes a Teku unit test in the commit that implements its function, read from the spec test.
- **Known answers:** `xmss_kat.json` from the spec, `xmss_pruned_kat.json` and `vrf_kat.json` written by the generator scripts of `pq-dc-yolo` at the pin (A8, then S1 and S2 at `eda0e51e`).
- **Interop:** genesis root, then blocks, against Prysm's `orb-devnet-0` (and Lighthouse's `pq-fast` once it is at 160 bits) on a local network before any shared devnet (M4).
- **End to end:** one node with its validators in process on minimal, then two (M3, M4).

### 6.4 What vectors do not cover

The validator client, leaf protection, the attestation pool and block packing, gossip timing and queueing, persistence and the Beacon API are tested by unit tests written from the spec text. Treat every such test as needing a second read against the spec at review.

---

## 7. Commit plan

Version 1 (phases A to M) is 73 commits, roughly 45,000 lines, of which about 2,700 are cherry-picks. Phase S (160 bits) adds 3, phase U about 10 and phase O 8. Two of those, U3 and O1, run before M (3.7).

| Phase | Commits | Ends when | Can overlap with |
|---|---|---|---|
| A. Crypto foundation | A1–A9 | leanXMSS and VRF known answers pass at lean-pq 0.23.0-beta.3 | B, C |
| B. Milestone skeleton | B1–B5 | PQ at genesis runs as Heze | A, C |
| C. Groundwork in shared types | C1–C5 | no behaviour change; the PQ vector runner reads a directory | A, B |
| D. Containers | D1–D9 | `ssz_static` passes for PQ | |
| E. State helpers and epoch processing | E1–E7 | `epoch_processing` passes | |
| F. Block processing and switch-over | F1–F8 | `operations`, `sanity`, `finality`, `rewards`, `random` pass | G |
| G. Fork choice | G1–G4 | `fork_choice` passes | F, J |
| H. Attestations without aggregation | H1–H3 | the node keeps single attestations and packs blocks within the limits | J |
| I. Block production | I1–I3 | the node produces valid PQ blocks and self-built payloads | J |
| J. Keys and signing | J1–J5 | a validator signs every PQ message with real XMSS, with leaf protection | G, H, I |
| K. Validator duties | K1–K4 | duties run in process | |
| L. Networking | L1–L5 | gossip, metadata and subnet rules implemented; gossip vectors pass | K |
| M. One node, then two | M1–M6 | one node finalizes with real crypto; two Teku nodes stay in consensus; Prysm interop | |
| S. 160-bit leanXMSS and the devnet pin | S1–S3 | the crypto, constants, config and presets are those of `eda0e51e` | after B5, before C (decision 4) |
| U. Live upgrade from Heze | U1–U10 | `fork` and `transition` vectors pass; a Heze→PQ local network upgrades | after M (or before it, decision b) |
| O. Deferred | O1–O8 | | any time after F; O1 after J3, before M |

Earliest end-to-end result: after M3.

Order on `pq-fast`: A, B1–B5, S1–S3, then C onward, with U3 and O1 before M. A and B1–B4 were written at `60cdd0746` and 144 bits, and S moves them. From C on, the entries name the 160-bit sizes of the pin (40, 2,264, 8, 80; 4.10) and its rules (4.11). Every entry still takes sizes from the constants (`XmssConstants`, `Vrf.NODE_SIZE`, `PqConstants`, the spec config), never a literal.

### Phase A. Crypto foundation

Fork-independent. A1 to A7 are cherry-picks from `zilm/pq-dc-yolo` in its order; A8 moves them to `pq-orbit`'s library and sizes. leanVM (its A4, A5) is not taken.

**A1 · Add the leanXMSS module with its value types** (cherry-pick `4399c7cd46`, 450)
- Its plan entry A1. Must be first (3.2, directory renames).

**A2 · Sign and verify with leanXMSS** (cherry-pick `1fbd8072c4`, 845 plus vectors)
- Drop the hunk to `docs/pqdc/pqdc-plan.md`.

**A3 · Save and reload signing-tree caches** (cherry-pick `ea2a53b04a`, 297)

**A4 · Build VRF trees and proofs with lean-pq** (cherry-pick `a9b0ff4b70`, 498)

**A5 · Verify signatures at any leaf** (cherry-pick of `a0b659939d` without its `pqdc/crypto` hunks)
- The `StarkBackend` files it touches do not exist here; their hunks are dropped, and so is the plan.

**A6 · Move to lean-pq 0.22.0** (cherry-pick of `ad0c4a4a00` without `LeanVmAggregatorTest`, `StarkBackendCryptoTest` and the plan)
- What remains: the library pin, pruned key ranges, the cache as one blob, the EthLib vectors removed.

**A7 · Derive key seeds from a mnemonic, ERC-8517** (cherry-pick `f5408070d4`, 669)

**A8 · Move to lean-pq 0.23.0-beta.3 and `pq-orbit`'s sizes** (~600 plus regenerated vectors; S1 does the same for 160 bits)
- Spec: `utils/xmss.py` and `xmss_kat.json` at the pin; `validator.md`'s VRF functions; `beacon-chain.md`'s `XMSSPubkey`, `XMSSSignature`, `VRFRoot`, `VRFProof`, `is_valid_vrf_proof`.
- Change: `lean-pq:0.23.0-beta.3`; `PUBLIC_KEY_SIZE` 36, `SIGNATURE_SIZE` 1,894, `MESSAGE_SIZE` 36 (checked on sign and verify); `XmssPublicKey` of 36 bytes; `VrfTree` and `Vrf` over 36-byte nodes, depth 32, proofs of 33 nodes; a pruned VRF tree's range now ends at an inclusive last slot, as lean-pq 0.23 takes it.
- Known answers: `xmss_kat.json` copied from the spec at the pin; `xmss_pruned_kat.json` (the spec's test range, leaves 32,256 to 33,279) and `vrf_kat.json` written by `gen_xmss_pruned_kat.py` and `gen_vrf_kat.py` from the executable spec. `vrf_kat.json` also holds one full tree's root, computed with the spec's rules (follow-up commit `d3582c53f8`).
- **Checked:** lean-pq's `VrfKey` is the spec's tree. Its secrets and low siblings equal `compute_vrf_secret` and `compute_vrf_node` at both ends of the tree; its proofs pass the spec's `is_valid_vrf_proof`; the spec helpers' proofs pass lean-pq; and one full tree's root is the same computed three ways: the spec's rules, lean-pq natively, and Teku's `VrfTree` (`fullTreeHasTheRootTheSpecComputes`, opt-in with `TEKU_XMSS_FULL_VRF_TREE=true`, about 16 minutes).
- Measured: 5.9 and 5.10.
- Tests: the spec's known answer verifies; the pruned known answer's public key and signature; a key signs at both ends of its range and refuses outside it; messages of other sizes are refused; VRF proofs open only their slot; nodes of other sizes are refused; caches refuse another seed, range or root.

**A9 · Add SHAKE256 to the crypto hashes** (126)
- Spec: `shake256`.
- Change: `Hash.shake256(input, outputLength)` in `infrastructure/crypto`, over BouncyCastle's `SHAKEDigest`. The spec's 36 bytes are the caller's (E1).
- Tests: 36-byte known answers from the spec's `shake256`, one of them `compute_legacy_xmss_pubkey`; NIST's empty-input value; inputs and outputs longer than one block.

### Phase B. Milestone skeleton

Templates from `pq-dc-yolo` B1–B5 (3.2), with PQ's keys.

**B1 · Add the PQ milestone** (~300 changed lines in about 109 files; done, `34696a9211`)
- Template: `525ed97de3`, `PQDC` → `PQ`.
- Change: `SpecMilestone.PQ` after `HEZE`, every exhaustive switch, the REST version enum and its JSON fixtures, tests on every milestone stopping at Heze with a TODO each.
- Tests: as the template's.

**B2 · Add the PQ config and presets** (~900; done, `b267b14d13`, at `60cdd0746`'s values: S3 moves them)
- Spec: 4.2.
- Change: `SpecConfigPq`, `SpecConfigPqImpl`, `NetworkingSpecConfigPq`, `PqBuilder`, `DelegatingSpecConfigHeze`, `SpecConfig.toVersionPq()`, the reader and loader wiring; `PQ_FORK_VERSION`, `PQ_FORK_EPOCH`; the 13 presets and Heze's two request limits PQ needs; the configs `UNREGISTERED_VALIDATOR_WITHDRAWABILITY_DELAY`, `CORE_SIZE`, `ORBIT_SIZE`, and on the networking config `ATTESTATION_SUBNET_COUNT_PQ`, `SUBNETS_PER_NODE_PQ`; `pq.yaml` for four presets; the keys in Teku's `mainnet.yaml` and `minimal.yaml`; earlier unscheduled forks pulled to PQ's epoch; `MiscHelpers.computeForkVersion`; invariants checked when PQ is scheduled (4.2).
- Tests: both presets and configs against the spec's files; scheduling at 0; invariants; the REST config fixture.

**B3 · Add the PQ constants** (~300; done, `79eb7f70e8`, at `60cdd0746`'s values and names: S3 moves them)
- Change: `PqConstants` (signature, key and VRF node sizes, deposit prefix, legacy domains, VRF depth and domains, `XMSS_KEY_LEAVES`, `VRF_SECRET_BATCH_SIZE`, the PQ weights), `DOMAIN_ORBIT` in `Domain`. The participation weights were a static list read in five places; B3 made Altair's private behind `MiscHelpersAltair.getParticipationFlagWeights()`, which PQ's helpers override (E1). Request types `0x07`–`0x09` are not in `PqConstants`: Teku keeps a request type on its container class (`DepositRequest.REQUEST_TYPE`), so they come with the containers (D2, D3).
- Tests: values against the spec; weights sum to 64; the proposer denominator is still 448.

**B4 · Create the PQ spec version on Heze logic** (~700; done, `92ca229f7a`)
- Template: `9a3d5f056e`.
- Change: `SpecVersion.createPq`, `SpecFactory`, `SchemaDefinitionsPq` (Heze's), `SpecLogicPq` (Heze's wiring), an interim `PqStateUpgrade` that sets the fork version, `TestSpecFactory.createMinimalPq()` and friends.
- Tests: as the template's.

**B5 · Add the PQ fork epoch option** (~80; done, `eafad169f2`)
- Template: `0e6633e370`. `--Xnetwork-pq-fork-epoch`.

### Phase C. Groundwork in shared types

No behaviour change for existing forks.

**C1 · Make `Validator` an interface** (cherry-pick `18a4165c3a`, ~490 added, ~380 removed)
- Drop the plan hunk.

**C2 · Make `Builder` an interface** (~350)
- Port: #11656 `Builder`, `BuilderGloas` from `origin/pq-devnet-2`, the same split as C1.
- Tests: existing builder tests on `BuilderGloas`.

**C3 · Let the signed block and header carry an XMSS signature** (~600)
- Port: #11659, #11660: `SszXmssSignature`, `SszXmssSignatureSchema`; the signature field of `SignedBeaconBlock` and `SignedBeaconBlockHeader` (and so `ProposerSlashing`), decided by the schema.
- Change: 2,264-byte signatures (`PqConstants.XMSS_SIGNATURE_SIZE`); `getSignature()` throws on XMSS, `getXmssSignature()` added; `BeaconBlockInvariants` finds the message behind 4 + 2,264 bytes.
- Tests: round trips of both kinds; BLS-signed objects serialize as before; the slot read from raw bytes.

**C4 · Let the bid, envelope, preferences and PTC message carry an XMSS signature** (~600)
- Port: the rest of #11659, #11660, `PayloadAttestationMessagePq`.
- Change: as C3; a self-built bid can hold the all-zero signature of either kind; `ExecutionPayloadEnvelopeInvariants`.
- Tests: as C3.

**C5 · Run PQ reference vectors from a local directory** (~350)
- Port: the wiring of #11671 and #11687 (`TestFork.PQ`, `Eth2ReferenceTestCase`'s PQ test types and a known-failures list).
- Change: the PQ suites run only when `teku.ref-test.root-dir` names a directory; the spec pin resource (6.1); a README in `eth-reference-tests` with the generation commands; the general `xmss/verify` suite (new at `eda0e51e`), run against `infrastructure/xmss` as `bls` is against BLS. No other suite is wired yet.
- Tests: the runner finds the `pq` fork in a directory with one generated case; the `xmss/verify` vectors pass.

### Phase D. Containers

Standalone until D9; each checked against the `ssz_static` vectors as it lands (run by hand with its schema until D9 wires them).

**D1 · Add `Bytes40` and XMSS-keyed `Validator` and `Builder`** (~800)
- Port: `ValidatorPq`, `BuilderPq` with their packed views (#11656, #11757), keys of 40 bytes.
- Change: `SszBytes40` (or a 40-byte `SszByteVector` schema, sized from the constants) for `XMSSPubkey` and `VRFRoot`; key accessors return `XmssPublicKey`.
- Tests: nine fields with `vrf_root` second; `getPublicKey()` throws; vectors.

**D2 · Add preregistrations and the new request containers** (~600)
- Port: the five containers (#11656, #11657, #11852), keys of 40 bytes, `expiry_epoch`; `REQUEST_TYPE` `0x07`, `0x08`, `0x09` on the request containers (B3).
- Tests: vectors.

**D3 · Add PQ `ExecutionRequests` and the request codec** (~750)
- Port: `ExecutionRequestsPq` and its schema and builder; Heze's two PQ registration request containers from #11649, with `pq_data` of 80 and 40 bytes (148- and 108-byte records); `get_execution_requests` and `get_execution_requests_list` for types `0x00`–`0x09`.
- Tests: vectors; encode and decode of each type; ascending-order and empty-data rejections.

**D4 · Add the PQ attestation family** (~900; seam: attester slashing)
- Change: `AttestationPq` (progressive, width 4, `XMSSSignatures`), `IndexedAttestationPq` (width 3), `SingleAttestationPq`, `AttesterSlashingPq`, implementing Teku's interfaces (5.4).
- Tests: vectors; the interface's signature getters throw; the signature list limit.

**D5 · Add `AttestingSet` and the PQ PTC window** (~300)
- Change: `AttestingSet`, `AttestingSets`, `PayloadTimelinessCommittee` of `PTC_SIZE_PQ`.
- Tests: vectors.

**D6 · Add the PQ beacon state schema and read view** (~900)
- Port: the structure of `BeaconStateSchemaPq`, with 4.3's indices and gaps.
- Change: `BeaconStateSchemaPq`, `BeaconStatePq(Impl)`, new `BeaconStateFields`, typed getters, the throwing accessors (5.5). Check the state diff engine with a PQ state **[verify]**.
- Tests: indices and gaps; vectors; round trip.

**D7 · Add the mutable PQ state** (~600)
- Change: `MutableBeaconStatePq(Impl)`, setters, `toVersionPq()`, `toMutableVersionPq()`.
- Tests: each setter; each removed accessor throws.

**D8 · Add the PQ block body and block schemas** (~900)
- Port: the structure of `BeaconBlockBodySchemaPq` and `BeaconBlockBodyBuilderPq`.
- Change: 4.3's body with its builder, block and signed-block schemas; the legacy getters of 5.4.
- Tests: vectors; legacy getters; the empty body.

**D9 · Switch the PQ schemas and run `ssz_static`** (~400)
- Change: `SchemaDefinitionsPq` returns the new schemas; the `ssz_static` executor learns the PQ types.
- Tests: `ssz_static` for PQ, minimal and mainnet. **Gate for phase D.**

### Phase E. State helpers and epoch processing

Every class is constructed directly in its tests, on PQ states.

**E1 · Compute PQ keys, VRF checks and the signing root** (~600)
- Spec: `compute_signing_root`, `compute_vrf_leaf`, `compute_legacy_xmss_pubkey`, `compute_legacy_vrf_root`, `compute_deposit_pubkey` (builders), `compute_validator_deposit_pubkey`, `compute_deposit_vrf_root`, `is_legacy_pubkey`, `is_valid_vrf_proof`, `is_pending_validator`.
- Port: those parts of `MiscHelpersPq` and `PredicatesPq`, Keccak replaced by SHAKE256, 32 by 40 bytes.
- Change: `MiscHelpersPq` (also `getParticipationFlagWeights()` returning `PARTICIPATION_FLAG_WEIGHTS_PQ`, 4.9, 31), `PredicatesPq`. `is_valid_vrf_proof` walks the branch as the spec writes it, and the test compares it with lean-pq's `vrfVerify`.
- Tests: the spec's `test_vrf_proof`; legacy keys against the spec, a legacy validator deposit's key changing with its withdrawal credentials; the padded signing root.

**E2 · Draw the PQ PTC** (~200; was "Compute balances with the PQ maximum" until `c49bb00df` removed it, 4.11)
- Spec: `compute_ptc` (`PTC_SIZE_PQ` members); `get_max_effective_balance` and `compute_balance_weighted_selection` are inherited unchanged.
- Tests: the PTC against a table from the executable spec; a test that PQ's maximum effective balance is Electra's for compounding credentials whatever bytes 1 and 2 hold.

**E3 · Read attesting sets and the PQ totals** (~800)
- Spec: the accessors of 4.4 from `get_attesting_set` to `get_attester_base_reward` (with `get_core_target_balance` and `get_orbit_attestation_signature_count`), and the preregistration getters.
- Change: `BeaconStateAccessorsPq` with per-epoch caches; the proposer lookahead from candidates; the XMSS key-to-index cache; core rank against `MAX_EFFECTIVE_BALANCE_ELECTRA`; the core entry churn limit as the exit churn limit.
- Tests: active indices are the attesting set; totals; core rank ties; signature counts, the orbit's against each target epoch's orbit.

**E4 · Apply PQ registry changes** (~500)
- Spec: the mutators of 4.4.
- Tests: the queued excess deposit carries the prefixed key and a zero signature; exits leave preregistrations alone.

**E5 · Update the attesting sets every epoch** (~700)
- Spec: `compute_core_indices_and_update_churn`, `compute_orbit_indices`, `process_attesting_set_update`.
- Change: `AttestingSets`, called from the epoch processor after effective balance updates and before the PTC window.
- Tests: `epoch_processing/attesting_set_update` vectors; core members stay while active and a departure adds no budget; a displacement costs twice the displaced balance; the leak rule; budget carry and reset; ties rotate by the per-epoch hash.

**E6 · Process epochs with core justification and orbit rewards** (~900; seam: deposits and expiry to E7)
- Spec: `process_epoch`, `process_justification_and_finalization` (through `get_core_target_balance`), `get_flag_index_deltas` (`PARTICIPATION_FLAG_WEIGHTS_PQ`), `get_eligible_validator_indices`.
- Change: `ValidatorStatusFactoryPq`, `TotalBalances` with core totals, `RewardsAndPenaltiesCalculatorPq`, `EpochProcessorPq` without sync committee updates (5.6).
- Tests: `justification_and_finalization`, `rewards_and_penalties`, `inactivity_updates`, `slashings` vectors; an orbit validator's scaled reward and penalty.

**E7 · Process PQ deposits and preregistration expiry** (~600)
- Spec: `apply_pending_deposit`, `process_pending_deposits`, `process_preregistration_expiry`.
- Port: those parts of `EpochProcessorPq` and `BeaconStateMutatorsPq`, adapted; keys from `compute_validator_deposit_pubkey`.
- Tests: `pending_deposits`, `preregistration_expiry` and every remaining `epoch_processing` vector. **Gate for phase E.**

### Phase F. Block processing and switch-over

**F1 · Verify block, slashing, bid and envelope signatures with XMSS** (~800)
- Spec: `verify_block_signature`, `process_proposer_slashing`, `process_execution_payload_bid`, `verify_execution_payload_bid_signature`, `verify_execution_payload_envelope_signature`.
- Port: those parts of `BlockProcessorPq`, `ExecutionPayloadVerifierPq`, `OperationSignatureVerifierPq`.
- Change: `SpecLogicPq` is built with its `XmssSignatureVerifier` (5.9); block replay and production, which pass `BLSSignatureVerifier.NOOP` today, skip XMSS too **[verify]**.
- Tests: `proposer_slashing` and `execution_payload_bid` vectors; the self-build zero signature; the envelope's signer.

**F2 · Reveal RANDAO with a VRF proof** (~300)
- Spec: `process_randao`.
- Tests: `randao` vectors.

**F3 · Process attestations and attester slashings with signature lists** (~800)
- Spec: `is_valid_indexed_attestation`, `get_indexed_attestation`, `process_attestation`, attester slashing.
- Change: `AttestationUtilPq`, `BlockProcessorPq`.
- Tests: `attestation` and `attester_slashing` vectors; signatures in index order across two committees; the orbit-scaled proposer reward.

**F4 · Process operations in PQ's order** (~400)
- Spec: `process_operations`, `has_valid_signature_counts`, `get_orbit_attestation_signature_count`, `process_block`.
- Tests: the signature limits, attester slashings counted twice; a block over `MAX_ORBIT_ATTESTATION_SIGNATURES_PER_BLOCK` orbit signatures fails after its attestations; no exits, BLS changes, payload attestations or sync aggregate.

**F5 · Process deposit, withdrawal and consolidation requests with XMSS keys** (~800)
- Spec: `process_deposit_request`, `process_withdrawal_request`, `is_valid_switch_to_compounding_request`, `process_consolidation_request`, `get_validator_from_deposit`, `add_validator_to_registry`.
- Port: those parts of `ExecutionRequestsProcessorPq`, with `[8:]` and preregistration checks; a deposit request with a legacy key is dropped (4.9, 19); keys from `compute_validator_deposit_pubkey`.
- Tests: the request vectors.

**F6 · Process builder requests, preregistrations and exit requests** (~800)
- Spec: `add_builder_to_registry`, `process_builder_deposit_request`, `process_builder_exit_request`, `process_validator_preregistration_request`, `process_builder_preregistration_request`, `process_voluntary_exit_request`, `apply_parent_execution_payload`, `process_parent_execution_payload`, `compute_pre_fork_execution_requests_root`.
- Tests: the request and `parent_execution_payload` vectors.

**F7 · Switch the milestone to its own logic** (~600)
- Change: `SpecLogicPq` wires phases E and F; no sync committee or light client util; generic readers of removed fields guarded (as `pq-dc-yolo`'s F8); the interim upgrade fails with "PQ starts at genesis only" until U5.
- Tests: `sanity`, `finality`, `rewards`, `random` vectors. **Gate for the state transition.**

**F8 · Build PQ genesis states and chains in tests** (~900)
- Change: the spec's test keys (5.10) in `PqTestKeys`; `DataStructureUtil` for PQ objects; interop genesis through `initialize_attesting_sets`, as the pyspec helper does since `f57febd8c` (5.13; `pq-fast-yolo`'s puts everyone in the core); `ChainBuilder` and `BlockProposalTestUtil` with VRF reveals and XMSS signatures (real or stub).
- Tests: Teku's 64-validator genesis equals the spec helper's state root; a chain with every validator attesting justifies and finalizes.

### Phase G. Fork choice

**G1 · Weigh fork-choice votes by the core** (~400)
- Spec: `get_fork_choice_indices`, `get_attestation_score`, `calculate_committee_fraction`, `is_head_weak`.
- Change: `BeaconStateUtil`'s balances and `calculateCommitteeFraction` for PQ (5.7).
- Tests: a non-core vote has no weight; proposer boost and re-org thresholds from the core.

**G2 · Take PTC votes from the wire only, with a margin** (~500)
- Spec: `on_block`, `on_payload_attestation_message`, `has_payload_vote_margin`, `should_extend_payload`.
- Tests: the spec's `test_payload_vote_margin` and `test_ptc_fork_threshold`; current-slot only.

**G3 · Feed fork choice with PQ attestations** (~600)
- Spec: `validate_on_attestation`; `on_attestation` and `on_attester_slashing` with XMSS.
- Change: `AttestationManager`'s PQ path; XMSS in place of the BLS batch for fork choice.
- Tests: indexed attestations from blocks; equivocations from attester slashings.

**G4 · Run the `fork_choice` vectors** (~300)
- Tests: `fork_choice` for PQ, without `post_fork`. **Gate for phase G.**

### Phase H. Attestations without aggregation

**H1 · Validate single attestations on the one subnet** (~700)
- Spec: `beacon_attestation_{subnet_id}`.
- Change: `AttestationValidator`'s PQ path; committees from the head state advanced to the target epoch; the verified-signature cache (5.8).
- Tests: each rule; a target two epochs back is ignored; the cache keys on signature bytes.

**H2 · Keep single attestations in a PQ pool** (~800)
- Change: `SingleAttestationPoolPq` (5.8); the aggregating pool is not built on PQ, and a test proves nothing aggregates.
- Tests: grouping, pruning, the inclusion record.

**H3 · Pack block attestations within the signature budget** (~800)
- Spec: `is_valid_single_attestation_for_block`, `group_single_attestations`, `compute_attestation_from_group`, `compute_block_attestations`, the priority rules.
- Tests: the spec's `test_block_attestations`; ordering; budget after attester slashings; at most `MAX_ORBIT_ATTESTATION_SIGNATURES_PER_BLOCK` orbit signatures; at most `MAX_ATTESTATIONS_PQ`.

### Phase I. Block production

**I1 · Build PQ block bodies** (~700)
- Port: the body parts of #11690, #11891.
- Change: VRF reveal in, attester slashings first and split, attestations from H3, no exits, BLS changes, payload attestations or sync aggregate; `compute_new_state_root` with the zero signature.
- Tests: a produced block passes the state transition and the signature limits.

**I2 · Keep PQ slashings in the operation pools** (~500)
- Change: attester and proposer slashing pools with XMSS validation and the size limits; exit and BLS-change pools not built on PQ.
- Tests: the spec's attester slashing gossip unit test; the split rule.

**I3 · Self-build payloads with the zero bid signature** (~300)
- Spec: the self-build bid and envelope rules.
- Tests: bid and envelope pass F1.

### Phase J. Keys and signing

**J1 · Protect leaves with a counter per key** (~600)
- Spec: `XMSSLeafCounter`, `get_next_xmss_leaf_index`, Protection best practices.
- Change: a counter file per key, synced before release, refusing at the end of the range; slashing protection keyed by BLS key (3.6). A new counter starts past the leaves the key's EIP-8483 proof of possession used: orb-devnet-0's key tool signs it at the first leaf of the range, so a devnet key's counter starts at the range's second leaf **[verify]** with the tool; a genesis-only key that never registered may start at the first (4.8, 4.9, 26).
- Not covered: moving a counter between clients. Prysm keeps a fixed leaf map instead (3.4).
- Tests: the spec's `test_xmss_leaf_counter`; restart never reuses a leaf; a failed write releases no signature.

**J2 · Sign PQ messages with XMSS** (~700)
- Spec: `get_block_signature`, `get_attestation_signature`, `get_payload_attestation_message_signature`, `get_signed_proposer_preferences`, `get_execution_payload_envelope_signature`.
- Change: `XmssSigner` and `LocalXmssSigner` with 40-byte signing roots and the right domains.
- Tests: each signature verifies with E1's checks; each takes a new leaf.

**J3 · Load devnet PQ keys alongside the BLS keys** (~600)
- Port: the structure of #11848's loader, its config and option. Seeds come from A7's ERC-8517 derivation, as orb-devnet-0's key tool makes them (decision e, 5.10); #11702's seeds from the BLS secret key only if interop keys need them.
- Change: XMSS key over the network's range and VRF tree over its slots, both cached (5.10). On a devnet the seeds come from ERC-8519 keystores, which O1 reads right after J3.
- Tests: seeds against the key tool's `pq-seeds` output; known validators' public keys and VRF roots against its `<name>.bin` **[verify]**. `pq-fast-yolo` checks that the tool's test account seed gives the XMSS key `a7bf79c6…` over leaves 0:15.

**J4 · Cache keys and VRF trees, on disk or from the devnet** (~500)
- Port: the file handling of #11710 and #11719, on A3 and A4's caches. Read the key tool's `<name>.xmss` and `<name>.vrf` records (leanVM's `CacheBytes`) if the devnet ships them, so a node need not build 24,000 keys. If the devnet serves caches, also `DevnetXmssCacheSource` (#11721, #11854), with its leaf layout replaced by the counter's range.
- Tests: reload equals build; a cache of another key is refused.

**J5 · Find validators by XMSS key** (~400)
- Port: #11694.
- Tests: indices by XMSS key from the head state.

### Phase K. Validator duties, in process

**K1 · Attest as a `SingleAttestation` with XMSS** (~600)
- Change: attestation duty for attesting-set members, sent on subnet 0; no aggregation duty on PQ.
- Tests: duties only in epochs where the validator is in the set.

**K2 · Propose with a VRF reveal and an XMSS signature** (~600)
- Port: the duty parts of #11690, #11697, #11703.
- Tests: the produced block's reveal and signature verify.

**K3 · Sign PTC messages and proposer preferences with XMSS** (~400)
- Tests: each duty's message verifies.

**K4 · Turn off the duties PQ removes** (~300)
- Change: no sync committee, aggregation or exit duties on PQ; the validator client refuses an external signer for PQ keys.

### Phase L. Networking

**L1 · Subscribe to PQ's topics** (~700)
- Change: `GossipForkSubscriptionsPq`: no aggregate, sync committee, BLS change, voluntary exit or light client topics; one attestation subnet that every node joins.
- Tests: the topic set for PQ.

**L2 · Serve `MetaData` v4 and drop `syncnets` from the ENR** (~500)
- Tests: v4 encoding; only `attnets` bit 0.

**L3 · Check XMSS signatures in gossip** (~800)
- Spec: `beacon_block`, `proposer_slashing`, `payload_attestation_message`, `execution_payload_bid`, `proposer_preferences`.
- Port: #11677, #11679, #11853, adapted.
- Tests: each rule from the spec text.

**L4 · Validate attester slashings and backfilled envelopes for PQ** (~500)
- Spec: `attester_slashing`, `verify_backfilled_execution_payload_envelope_signature`.
- Tests: each rule.

**L5 · Run the gossip vectors** (~300)
- Tests: networking vectors for PQ. **Gate for phase L.**

### Phase M. One node, then two

**M1 · Refuse what a PQ network does not support** (~300)
- Change: the startup checks of section 2.
- Tests: each refusal.

**M2 · Start only PQ's services** (~500)
- Change: `BeaconChainController` per 5.14.
- Tests: a PQ node starts without them.

**M3 · Finalize with one node** (~300)
- Change: an acceptance or integration test: one node, 64 validators in process, minimal preset, real XMSS.
- Tests: it justifies and finalizes; restart keeps the leaf counters.

**M4 · Keep two nodes in consensus** (~300)
- Tests: two Teku nodes. Then Prysm's `orb-devnet-0` on a local network, genesis root first (3.4), Lodestar's `nflaig/orb-devnet-0-impl`, and Lighthouse's `pq-fast` once it is at 160 bits.
- The other clients take interop keys from an ERC-8517 mnemonic (5.10). Run on the mainnet preset with 4-second slots: Lodestar's minimal preset differs from the spec's (3.7). `pq-fast-yolo`'s `interop/run.sh` is the template.

**M5 · Serve PQ blocks and states over the Beacon API** (~800)
- Port: the JSON types of #11682–#11685.
- Change: read-only endpoints and events for PQ types, with JSON matching what Prysm and Lighthouse serve **[verify]**; validator endpoints refuse PQ.

**M6 · Document running a PQ devnet** (~300)
- Change: a runbook in `docs/pq-fast/` and the status brought up to date. Template: `pq-fast-yolo`'s runbook, `interop/run.sh` and `kurtosis/` patches.

### Phase S. 160-bit leanXMSS and the devnet pin

Decisions 3 and 4, 4.10 and 4.11. The spec (`eda0e51e`, `py-lean-pq==0.24.0b1`) and `lean-pq` 0.24.0-beta.1 have the 160-bit scheme since 2026-12-15, so phase S runs after B5 and before C. It moves what A and B1–B4 wrote at `60cdd0746`; everything after it is written at the new pin. `pq-fast-yolo` keeps its 144-bit sizes in constants (its literal 36s are in comments, checked 2026-12-14), so a step taken from it moves with the constants.

S1 and S2 were done as one commit, `9393a48267` (204 lines added, vectors included).

**S1 · Move to the 160-bit lean-pq** (~400 plus regenerated vectors; done, `9393a48267`)
- Spec: `utils/xmss.py`, `xmss_kat.json`, `xmss_pubkeys.bin` and the XMSS sizes at `eda0e51e`; the `xmss/verify` vectors.
- Change: `lean-pq:0.24.0-beta.1` (its Java API is 0.23's, 4.10). `XmssConstants`: `PUBLIC_KEY_SIZE` 40, `SIGNATURE_SIZE` 2,264, `MESSAGE_SIZE` 40. `XmssPublicKey` of 40 bytes. `xmss_kat.json` copied from the spec, and `xmss_pruned_kat.json` written again by `gen_xmss_pruned_kat.py` at the pin. ERC-8517 and the seed derivations stay.
- Measured again: 5.9.
- Tests:
  - as A8's;
  - the spec's `xmss/verify` cases (valid at the test keys' first, middle and last leaves; wrong key, message, leaf and length), copied into the module's resources until C5 runs them from the vectors (`XmssVerifySpecTest`, 8 cases);
  - `LeanPq.protocolVersion()` is 9.

**S2 · Move the VRF and SHAKE256 lengths to 40 bytes** (~200 plus regenerated vectors; done, in `9393a48267`)
- Spec: `validator.md`'s `compute_vrf_secret` and `compute_vrf_node`; `beacon-chain.md`'s `shake256`, `VRFRoot`, `VRFProof`, `compute_vrf_leaf`; `keys.py`'s placeholder VRF trees.
- Change: `Vrf.NODE_SIZE` 40, `VrfTree` and proofs of 33 × 40 bytes; `vrf_kat.json` and the full tree's root written again by `gen_vrf_kat.py` (opt-in test, about 16 minutes); A9's SHAKE256 known answers at 40 bytes.
- Tests: as A8's VRF tests; secrets and low siblings equal the spec's at both ends of the tree.

**S3 · Move the PQ constants, config and presets to `eda0e51e`** (~300)
- Spec: 4.2 at the pin.
- Change:
  - `PqConstants`:
    - `XMSS_SIGNATURE_SIZE` 2,264;
    - `XMSS_PUBKEY_SIZE` and `VRF_NODE_SIZE` 40, checked against `XmssConstants` and `Vrf` now that `ethereum/spec` reads `infrastructure:xmss` (C3), or here if S3 adds the dependency;
    - `XMSS_DEPOSIT_PREFIX` of 8 bytes and the new `LEGACY_DEPOSIT_PUBKEY_DOMAIN` `0x02`;
    - the weights as `TIMELY_SOURCE_WEIGHT_PQ`, `TIMELY_HEAD_WEIGHT_PQ` and `PARTICIPATION_FLAG_WEIGHTS_PQ`, with no `SYNC_REWARD_WEIGHT`.
  - Configs: `CORE_SIZE` 7,168 and `ORBIT_SIZE` 1,024 in Teku's `mainnet.yaml` and `minimal.yaml`.
  - Presets (four): `MAX_EFFECTIVE_BALANCE_PQ` removed from `pq.yaml` and from `SpecConfigPq`, `PqBuilder` and the REST config fixture; `MAX_ORBIT_ATTESTATION_SIGNATURES_PER_BLOCK` added (128, minimal 16; gnosis and swift follow mainnet); `MAX_VOLUNTARY_EXIT_REQUESTS_PER_PAYLOAD` moved to the spec's place in the file.
- Tests: `SpecConfigPqTest` and `PqConstantsTest` against the spec's files at the pin; the prefix and a key fill 48 bytes; the invariants.

A devnet needs the other clients, the genesis tool and the key tool at the same sizes (3.7, risk 2).

### Phase U. Live upgrade from Heze

Ordered after M by default (decision b), but U3, which version 1 needs (3.7), runs before M. U1–U4 change master's Heze (5.15) and need the Teku team's agreement.

**U1 · Remove eth1 data and deposits from Heze (EIP-8015)** (~900)
- Spec: Heze's `BeaconState` (gaps 8, 9, 10, 28), `BeaconBlockBody` (gaps 1, 6), `process_block`, `process_epoch`.

**U2 · Add PQ registrations to Heze (EIP-8483)** (~900)
- Spec: Heze's registration containers with `slot` (validators' and builders'), `pq_data` of 80 and 40 bytes, request types `0x05` and `0x06`, `process_*_pq_registration_request` (the first 40 bytes unique; no consolidation prefix since `dcf80de99`), removal on exit, consolidation and builder exit. The EIP-8483 drafts of 3.7 (EIPs PR 12927, consensus-specs PR 5989) may change it again.
- Port: #11649, #11855, #11859, re-read against the spec's Heze.

**U3 · Take inclusion lists out of Heze** (~770 changed lines, most of them removed; before M)
- Why before M: FOCIL is declined for Hegotá, and the devnets' configs carry none of its keys, which master's Heze requires (3.6, 3.7).
- `pq-fast-yolo`'s `b22ee6a064` (+53 / −714) removes FOCIL from Teku:
  - the inclusion list containers, schemas and schema ids;
  - Heze's config values and its four `heze.yaml` presets, leaving `HezeBuilder` with no fields;
  - `DOMAIN_INCLUSION_LIST_COMMITTEE`;
  - the keys in Teku's bundled configs.
- The config reader ignores FOCIL's keys (`EIP7805_FORK_*` and the five list keys), so a config that still has them loads.
- The earlier `38566d512b` defaulted the three missing keys instead.
- Agree with the Teku team whether this goes to master: it changes Heze for every network.

**U4 · Run the Heze vectors** (~300)
- Change: `TestFork` gains Heze. **Gate for Heze.**

**U5 · Upgrade the state to PQ** (~700; seam: the pending-deposit and builder-payment helpers)
- Spec: `fork.md` (4.5): finalized validator and builder registrations, no consolidation merge, pending deposits naming an XMSS key removed, the PTC of the upgrade epoch and the next redrawn.
- Port: the shape of `PqStateUpgrade` (#11668).
- Tests: `fork` and `transition` vectors.

**U6 · Recompute duties and caches at the upgrade** (~600)
- Spec: `validator.md`, Validator assignments.
- Change: no committee, shuffling, proposer or BLS-keyed cache carried through the upgrade (4.9, 30); the PTC of the upgrade epoch and the next from the upgraded state (4.5).

**U7 · Advance pre-upgrade checkpoints through the upgrade** (~700)
- Spec: `get_checkpoint_state`, `get_head_state`.
- Reference: `AttestationStateSelector` (#11892) and its unmerged follow-up.
- Tests: `fork_choice` vectors with `post_fork`.

**U8 · Build on a pre-upgrade full parent** (~400)
- Spec: `compute_pre_fork_execution_requests_root`; the guide's parent request conversion.

**U9 · Sign with BLS before the upgrade and XMSS after it** (~700)
- Change: a validator holds both keys; the signer switches by the slot's milestone.

**U10 · Guard gossip at the upgrade** (~400)
- Spec: the pre-upgrade rejects and ignores of 4.7; queueing until the store reaches `PQ_FORK_EPOCH`.

### Phase V. orb-devnet-1

orb-devnet-1 starts with every fork at genesis, Izar (PQ with orbit, consensus-specs PR 6044) included. Until 2026-12-24 it started at Gloas and upgraded to Heze at epoch 1 and to Izar at epoch 10; that upgrade moves to a later devnet, and V4–V7 stay for it. The pin was `pq-orbit` `9954c20c` until V10 moved it to consensus-specs v1.7.2 and V13 to v1.7.3, with leanVM 0.25. Branch `orb-devnet-1`, one commit per entry.

**V1 · Rename the PQ milestone to Izar.** Done, `9405ee48d3`.
**V2 · leanVM 0.25.** Done, `5e8a53c885`.
**V3 · Izar's rules from `eda0e51e` to `9954c20c`.** Done: EIP-8148's validator, sweep thresholds, deposit keys bound to their credentials, and `MAX_EFFECTIVE_BALANCE_IZAR`.
**V4 · Heze.** Done, `efd8f51a71` and `c3693af32d`: U1, U2 and U4, with orb-devnet-1's EIP-8365 deposits.
**V5 · `upgrade_to_izar`.** Done, `cd5cef6e39`: U5 per PR 6044, with `UNREGISTERED_VALIDATOR_WITHDRAWABILITY_DELAY`. It removes the genesis-only refusal.
**V6 · Through the upgrade.** Done, `fda10f2a20` to `f2f8c27dc8` (seven commits): U6–U10, with the validator client's BLS and ERC-8519 keystores loaded as separate validators. The gaps left are in the status page.
**V7 · A fast Gloas → Heze → Izar integration test.** Done, `867f726cb8`: `PqUpgradeNodeTest`, about 2 minutes 15 seconds.
**V8 · Interop.** Done on 2026-12-22, locally without Kurtosis: Teku and Lodestar's `ethpandaops/lodestar:orb-devnet-1` finalize together through both upgrades, each with a mock execution layer (status page). It found `0a5f8fc801`, `c6ce3c6f2f` and `dd48c43078`. With geth's `hegota-devnet-1`, orb-devnet-1's Bogota, and registrations sent from `eth2-val-tools`, one Teku node finalizes past Izar too (status page).
**V9 · The Heze and Izar vectors at the pin.** Done on 2026-12-22 after V7: all pass (status page).
**V10 · consensus-specs v1.7.2.** Done on 2026-12-23: master's v1.7.0 and v1.7.1 with EIP-8560, Heze registrations kept on exit and consolidation, no preregistrations, the revised `upgrade_to_izar` (#6050), unscaled flag deltas for slashed orbit validators, and the release's `izar` vectors (status page).
**V11 · Interop with pq-silver.** Done on 2026-12-23, locally without Kurtosis: silver's `orb-devnet-1` follows Teku through Heze and Izar and both finalize epoch 7 on the same checkpoint (status page). It found `c870e804ed`.
**V12 · Izar at genesis.** Done on 2026-12-24: the genesis cases checked, and runs from the devnet's genesis tools with silver, geth and Lodestar (status page). `interop/run.sh` runs it in Docker. It found `e2485482cc`.
**V13 · consensus-specs v1.7.3.** Done on 2026-12-24: the configurable EIP-8560 epoch, no voluntary exit or sweep threshold requests (U8's conversion goes with them), Izar's signature-count check on gossip blocks and the attestation data checks before packing. Every Fulu, Gloas, Heze and Izar vector passes, and Teku finalizes with silver, Nimbus, Lodestar and Prysm at v1.7.3 (status page).
**V14 · Switch from `lean-pq` to `eth-xmss-vrf`.** Done on 2026-12-29 (decision 5). `lean-pq` 0.25.0 goes, and `infrastructure/xmss` wraps `eth-xmss-vrf` 0.3.0.
- **Same bytes.** Public keys, tree caches, signatures, VRF roots and proofs equal `lean-pq` 0.25.0's for every size tried (1 to 2^16 leaves, seven slot ranges), and each library verifies the other's, on macOS arm64 and Linux arm64 and x86_64. Tests pin a cache of each kind that 0.25 wrote.
- **Leaves.** `--xmss-leaves` refuses a range that is not `0` to `2^n − 1`. VRF slots can still be any range.
- **Key building.** A build now uses every core, so `PqKeyFactory` builds one key at a time (keys still load from caches in parallel). It takes about 1.7 times the CPU: 37 s for 2^20 leaves, which is 2.8 s on 14 cores (21 s on one core before).
- **Test keys.** `PqTestKeys` are now the spec's own, so the genesis known answers are plain v1.7.3 pyspec's, without swapping in 0.25 keys.
- **Speed**, one thread, Apple M-series: signing 38 ms (27 before), verifying 0.019 ms (0.014), a VRF proof 0.25 ms (0.41), verifying one 0.009 ms (the same). A full block's 1,152 signatures take about 22 ms on one core (16). eth-xmss-vrf PR 73 should make building and signing faster.

**V15 · Never reuse a leaf when a counter is lost or shared.** Done on 2026-12-29. J1's counter let a key use its leaves again in two cases.
- **A lost counter** started the key again at its first leaves. Now a key without one starts past every leaf it can have used by then, at most `64 + slots since the first PQ slot`, and no key ever signs past that limit. Before the first PQ slot this is leaf 1. Nimbus also skips a leaf per slot. A validator that proposes about a third of all slots or more reaches the limit and misses duties. Prysm, Lodestar and Silver have a flag for new keys instead, but launch commands are set once, so it stays on and protects nothing.
- **Two nodes sharing a validator directory** each kept the counters in memory and signed at the same leaves. Now the second refuses to start: the directory is locked by the operating system until the first ends.
- **Slashing protection export** crashed on any directory with a leaf counter. It now reads only the `.yml` records.
- **A key that runs out of leaves** can't be replaced in Izar: its validator exits, and a new one is deposited (runbook). Teku warns once less than a tenth of a key's leaves are left, and says so when they are used up.
- **Not covered:** an older copy of a validator directory restored, a copy run on another machine, or a clock set far back. On a devnet with pruned keys, a key without a counter is refused once the limit passes its range (about 145 days for 2^20 leaves). Moving a counter between clients (EIP-8559) is still by hand.

### Phase O. Deferred

O1 runs before M, right after J3 (3.7). The others are deferred.

**O1 · ERC-8519 keystores through `--validator-keys`.** Devnets ship their keys this way (5.10). `pq-fast-yolo`'s `4c5df5172a` (1,130 lines) is split at its seam: first the keystore (`Erc8519Keystore` in `infrastructure/bls-keystore`, with `eth2-val-tools`' vectors), then the loader (a validator with no BLS key, the placeholder key, the check of the built key against the keystore's). It follows `eth2-val-tools` and Lodestar where #11873 follows its own ERC draft (as `pq-dc-yolo` O4).
**O2 · Key generation command.** Port #11675, writing ERC-8519 keystores.
**O3 · Remote validator client and REST validator endpoints for PQ.**
**O4 · Fast confirmation with PQ's changes** (4.6), with the `fast_confirmation` vectors.
**O5 · Checkpoint sync and weak subjectivity** (`compute_weak_subjectivity_period` on the core, with exit churn weighted 2/3 and core entry churn 1/3 at `eda0e51e`). Done on `pq-fast-yolo` on 2026-12-21 for orb-devnet-0 (issue #12058): `WeakSubjectivityCalculatorPq`, M1's two refusals removed, a checkpoint-synced third node in `PqTwoNodesTest`.
**O6 · External builders**: XMSS-signed bids from the Builder API.
**O7 · Benchmarks**: XMSS verification per block, gossip load, key and tree build times.
**O8 · Telemetry.** orb-devnet-0 asks for `--telemetry-events=cl,orbit,cl-attestation` (3.7). `pq-fast-yolo` ported `cl`, `cl-ptc` and `cl-attestation` from `pq-devnet-2` (`771df6b629`, 5,749 lines), fixed their client revision and subnet snapshots (`815f388b45`), and added `orbit` (`1a6fa96f47`, 2,754). It checked them live against pq-measurement-spec's schemas and `validate_orbit`. Each must be split to rule 1's size.

---

## 8. Risks and open questions

1. **Spec churn.** `pq-orbit` took 74 commits in its first two days, and 240 more (117 merges) from `60cdd0746` to `eda0e51e` in four. Every vector run names its commit, so a re-pin shows up as failing vectors. Re-read `git diff <old> <new> -- specs/_features/pq specs/heze configs presets` before each re-pin, and update 4 first. The orb-devnet-0 page calls `eda0e51e` tentative, and five consensus-specs drafts on attestation inclusion and orbit rewards (5991–5994) and one on registration consolidations (5989) are waiting (3.7).
2. **A young crypto library.** `eth-xmss-vrf` was started on 2026-12-23, and 0.2.0 broke 0.1.0's API. A release with other bytes would change every key, so a bump must pass the known answers and the pinned leanVM 0.25 caches (V14). leanXMSS itself is under audit. The risk before V14: **160 bits on a beta.** The spec and `lean-pq` moved on 2026-12-15 (phase S), but on leanVM's pre-release `bindings-v0.24.0-beta.1`; the final release is on the devnet's checklist. A final release with other bytes would change every key, signature and known answer again. The sizes are pinned by tests and kept in constants. leanXMSS itself is under audit and "may change for security reasons" (4.10).
3. **Genesis agreement.** Settled in the spec: `initialize_attesting_sets` (5.13). What is left is that the genesis tool and Prysm compute it the same way, checked by genesis roots before M1.
4. **Other clients move fast.** Prysm's `orb-devnet-0`, Lodestar's `nflaig/orb-devnet-0-impl` and Lighthouse's `pq-fast` follow `pq-orbit` (3.4, 3.7), each at its own commit. M4's interop needs them and Teku at one pin. Their presets can differ from the spec's: Lodestar's minimal orbit cap is 32, not 16.
5. **Key ranges.** Pruned XMSS keys and any pruned VRF tree change the public values; the key tool, the genesis tool and the validator client must use the same ranges. orb-devnet-0's are XMSS leaves 0:65535 and VRF slots 0:1048575, which ethPandaOps gave on 2026-12-16 but its page does not state (5.10).
6. **"Active" means two things.** The attesting set for committees and totals, `is_active_validator` for everything else (4.9, 1 and 28). A wrong choice passes unit tests and fails only in vectors; run the epoch and sanity vectors on every commit that touches accessors.
7. **Block size and verification.** A full mainnet block carries about 2.3 MB of signatures (1,024 of 2,264 bytes) and up to 1,152 XMSS checks, about 16 ms on one core at 160 bits (14 ms at 144; 5.9). Signing is the slower side: about 27 ms a signature, which bounds how many keys one validator client can sign for in a slot. O7 measures under load.
8. **Gossip load.** Every node receives every single attestation (about 256 a slot on mainnet sizes, about 2.4 KB each). Fine for a devnet.
9. **Heze catch-up** (U1–U4) touches master for every Heze network. If the team does it on master first, phase U shrinks to U5–U10.
10. **Port drift.** The port sources follow upstream `pq` at an older commit and another protocol (3.3). A port that compiles is not thereby correct.
11. **No CI for PQ vectors.** They are generated locally; a regression shows only when someone runs them. Every commit that names a suite runs it.
12. **No Beacon API beyond M5.** Tooling that needs validator endpoints or a remote validator client will not follow a PQ chain in version 1.
13. **The maximum effective balance may return.** EIP-8558 still lists `MAX_EFFECTIVE_BALANCE_PQ` at 8,192 ETH with a per-validator cap in the credentials; the spec dropped it at `c49bb00df` "for now" (3.7). If it comes back, E2 and E3 grow by what `60cdd0746` had (4.11).
14. **Teku is in orb-devnet-0 through unreviewed work.** `pq-fast-yolo`, on `origin` as `orb-devnet-0`, was tested on 2026-12-16 and is fully compliant, but nobody reviewed it (rule 9). `pq-fast` aims at a later orb devnet. What the devnet needed from yolo (ERC-8519 keystores, FOCIL's removal, telemetry) comes to `pq-fast` as reviewed steps (U3, O1, O8). Until then a fix lands on yolo first.
15. **The devnet's tools decide what a client must accept.** The configs come from egg and `eth-beacon-genesis`, the keys from `pq-keys`, and Prysm refuses config keys it does not know. A client that requires a key the tools leave out, as master's Heze did with FOCIL's, does not start (3.7).

---

## 9. Appendix

### 9.1 Commands

```bash
# A clone of pq-orbit in scratch space that borrows the checkout's objects,
# leaving the main checkout on dc-pq-yolo, unfetched
git clone --reference /Users/work/projects/consensus-specs --no-checkout --single-branch \
  -b pq-orbit https://github.com/ethereum/consensus-specs.git <scratch>/cs-orbit

# The spec at the pin, in scratch space
SPEC=<scratch>/orbit-eda0e51e
mkdir -p $SPEC && git -C <scratch>/cs-orbit archive eda0e51e | tar -x -C $SPEC

# Its own environment, then the executable spec (make pyspec needs uv)
python3 -m venv <scratch>/venv-orbit
<scratch>/venv-orbit/bin/pip install -e "${SPEC}[test]"
(cd $SPEC && <scratch>/venv-orbit/bin/python -m pysetup.generate_specs --all-forks)

# Regenerate the xmss module's known answers (--full-tree: minutes on every core)
<scratch>/venv-orbit/bin/python -I infrastructure/xmss/src/test/resources/tech/pegasys/teku/xmss/gen_xmss_pruned_kat.py <spec commit>
<scratch>/venv-orbit/bin/python -I infrastructure/xmss/src/test/resources/tech/pegasys/teku/xmss/gen_vrf_kat.py <spec commit> --full-tree

# The VRF full-tree check through Teku (about 16 minutes)
TEKU_XMSS_FULL_VRF_TREE=true ./gradlew :infrastructure:xmss:test --tests '*VrfTreeTest' --rerun

# Generate the PQ vectors (needs uv in the environment)
(cd $SPEC && make test reftests=true fork=pq preset=minimal)

# Run them in Teku
cd /Users/work/projects/teku-review
./gradlew :eth-reference-tests:referenceTest \
  -Dteku.ref-test.root-dir=$SPEC/reftests \
  --tests 'tech.pegasys.teku.reference.pq.*'

# What changed in the spec since the pin
git -C <scratch>/cs-orbit fetch origin pq-orbit
git -C <scratch>/cs-orbit diff eda0e51e origin/pq-orbit -- \
  specs/_features/pq specs/heze configs presets pyproject.toml

# The eth-xmss-vrf versions published, and a version's API against the one in use
curl -s https://ethereum.github.io/eth-xmss-vrf/maven/org/ethereum/eth-xmss-vrf/maven-metadata.xml
javap -cp eth-xmss-vrf-<version>.jar -public org.ethereum.ethxmssvrf.EthXmssVrf org.ethereum.ethxmssvrf.XmssSecretKey org.ethereum.ethxmssvrf.VrfSecretKey

# Cherry-pick from pq-dc-yolo, then drop a file the pick should not bring
git cherry-pick -x 4399c7cd46
git rm --cached docs/pqdc/pqdc-plan.md   # only when a pick brings it

# Read a port source, or list what a PR changed
git show origin/pq-devnet-2:<path>
git log --oneline --grep '#11656' origin/pq-devnet-2

# Review a port against its source
git diff --no-index <(git show origin/pq-devnet-2:<old path>) <new path>

# Size of the commit being prepared
git diff --cached --shortstat

# Format, then test the modules a commit touched
./gradlew spotlessApply
./gradlew :infrastructure:xmss:test :ethereum:spec:test :ethereum:statetransition:test
```

### 9.2 Where each source goes

| Source | Content | Plan commits |
|---|---|---|
| `pq-dc-yolo` `4399c7cd46`, `1fbd8072c4`, `ea2a53b04a`, `a9b0ff4b70`, `a0b659939d`, `ad0c4a4a00`, `f5408070d4` | leanXMSS, caches, VRF, lean-pq 0.22.0, ERC-8517 | A1–A7 |
| `pq-dc-yolo` `525ed97de3`, `f381238e7a`, `e365f20eec`, `4dce41054d`, `9a3d5f056e`, `0e6633e370` | milestone skeleton (templates) | B1–B5 |
| `pq-dc-yolo` `18a4165c3a` | `Validator` interface | C1 |
| #11656, #11757 | `Builder` interface; XMSS `Validator`, `Builder` | C2, D1 |
| #11659, #11660 | XMSS signatures on signed containers, PTC message | C3, C4 |
| #11671, #11687, #11859 | PQ reference-test runner | C5 |
| #11656, #11657, #11852, #11649 | preregistrations, request containers, `ExecutionRequests` | D2, D3 |
| #11664, #11667 | PQ helpers | E1, E4 |
| #11666, #11852 | epoch processing (deposits, expiry) | E7 |
| #11667, #11669, #11910 | block processing signatures | F1, F2 |
| #11657, #11665, #11852 | request processing | F5, F6 |
| #11677, #11679, #11853 | XMSS in gossip | L3 |
| #11674, #11690, #11691, #11697, #11703, #11890 | block production and its duty | I1, K2 |
| #11694 | validators by XMSS key | J5 |
| #11702, #11848 | devnet keys from the BLS key; the loader | J3 |
| #11710, #11719, #11721, #11854 | key caches on disk and from the devnet | J4 |
| #11682–#11685 | JSON types | M5 |
| #11649, #11855, #11859 | EIP-8483 in Heze | U2 |
| #11668 | upgrade | U5 |
| #11892 | attestation state across the fork | U7 |
| #11873, #11675 | keystores, key generation | O1, O2 |
| `pq-fast-yolo` since M6 (3.6) | the move to `eda0e51e`, telemetry, ERC-8519 keystores, FOCIL's removal, the interop script | S, O8, O1, U3, M4, M6 (rule 9) |
| ethPandaOps' orb-devnet-0 feedback, `ethereum-package` `pq-orb`, egg | key ranges, keystores, the config | 3.7, 5.10, O1, U3 |
| `pq-fast-yolo` (3.6) | B2–M6, unreviewed | B2–M6 (rule 9) |
| `lean-pq` 0.24.0-beta.1 (leanVM `bindings-v0.24.0-beta.1`), `pq-orbit` `eda0e51e` | the 160-bit scheme and the devnet pin | S1–S3 |
| orb-devnet-0's page, `eth2-val-tools` PR #4 | devnet scope, genesis, key derivation and key files | 3.7, 5.10, 5.13, J3, J4 |
| not used | leanVM and STARK, aggregation committees, the aggregating PQ pool and aggregate gossip, 16 subnets, the Keccak VRF, the EIP8483 milestone ordering, Waggle and wap | |

### 9.3 Names used in this plan

| Name | Meaning |
|---|---|
| PQ | the fork: consensus-specs `specs/_features/pq` on branch `pq-orbit` |
| upstream `pq` | consensus-specs branch `pq`, the protocol the `pq-devnet-*` branches follow |
| 144-bit, 160-bit leanXMSS | the scheme with 18-byte hashes (36-byte keys, lean-pq 0.23, the first pin `60cdd0746`) and the one with 20-byte hashes (40-byte keys, lean-pq 0.24, the pin `eda0e51e`, phase S) |
| orb-devnet-0 | the first `pq-orbit` devnet (3.7) |
| attesting set | the validators that attest in an epoch: core and orbit |
| core | up to `CORE_SIZE` validators by core rank; only their target votes justify and only their votes weigh in fork choice |
| orbit | up to `ORBIT_SIZE` other candidates drawn each epoch; rewards scaled by candidates over orbit size |
| candidates | active, unslashed validators (`get_attesting_candidates`) |
| core rank | `(MAX_EFFECTIVE_BALANCE_ELECTRA − effective balance, per-epoch hash, index)`, lowest first |
| legacy key | an XMSS key or VRF root derived from a BLS key, which no one can sign with |
| leaf | one of an XMSS key's 2^32 one-time signing positions |
| cherry-pick, template, port | the three kinds of reuse (5.2) |
