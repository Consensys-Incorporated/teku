# PQ fast path status (2026-12-31)

The plan is [pq-fast-plan.md](pq-fast-plan.md); this page says how far it got.

**Where it stands**

- Branch `pq-fast-yolo` on master `2e9ff22110`, moved to orb-devnet-0's spec on 2026-12-15 (below). Phases A–L are done: a PQ spec has every PQ container, and its own state helpers, epoch processing and block processing pass every PQ `epoch_processing`, `operations`, `sanity`, `finality` and `rewards` vector. Tests build the spec's PQ genesis and chains of XMSS-signed blocks that finalize. PQ's fork choice passes the PQ `fork_choice` vectors but two that need a check Teku lacks on Gloas too. Single attestations pass the PQ `gossip_beacon_attestation` vectors, and a PQ node keeps them unaggregated and packs blocks by the validator guide. Block production builds PQ bodies with a VRF reveal, split attester slashings and a self-built bid. A validator client on a PQ network derives XMSS keys and VRF trees from its BLS keys, finds its validators by XMSS key, and attests, proposes and votes in the PTC with XMSS, each signature at a new leaf. A PQ node gossips only PQ's topics, with every attestation on one subnet, serves `MetaData` v4, checks XMSS signatures on gossip and in backfill, and passes the PQ networking vectors. One PQ node finalizes and restarts on its stored leaf counters, two nodes with half the validators each finalize together, and the Beacon API serves PQ's validators, headers, slashings, attestations, rewards and events. Two Teku nodes under Kurtosis, from a genesis Teku writes, finalize too. [pq-devnet-runbook.md](pq-devnet-runbook.md) says how to run them.
- 73 of 73 version-1 plan entries are done (A1–A9, B1–B5, C1–C5, D1–D9, E1–E7, F1–F8, G1–G4, H1–H3, I1–I3, J1–J5, K1–K4, L1–L5, M1–M6). For orb-devnet-0 it has also done U3 (FOCIL out of Heze), O1 (ERC-8519 keystores), O5 (checkpoint sync) and O8 (telemetry) of the plan's later entries; phase U (live upgrade) has 9 more and phase O (deferred) 5. This page counted 5 too many from phase D until F8.
- Spec pin: consensus-specs `pq-orbit` at `eda0e51e` (orb-devnet-0's tentative pin), `lean-pq` 0.24.0-beta.1 (160-bit leanXMSS). Until 2026-12-15 it was `60cdd0746` with `lean-pq` 0.23.0-beta.3.
- Other clients: Lodestar's `nflaig/orb-devnet-0-impl` implements `pq-orbit` at `03107a1c5`, which differs from this pin only in the orbit signature cap (256, not 128) and docs, and Teku and Lodestar finalize together. Prysm's `orb-devnet-0` has been updated since 2026-12-15. This branch at `20abf3f027` was tested on 2026-12-16 and is fully compliant ("Interop" below).
- Telemetry: `--telemetry-events` exports pq-measurement-spec's `cl`, `cl-ptc`, `cl-attestation` and `orbit` profiles, checked live with the spec's own validators ("Telemetry" below).

**orb-devnet-2 (branch `orb-devnet-2`, from 2026-12-30)**

- Network ([its page](https://notes.ethereum.org/@ethpandaops/orb-devnet-2)): every fork at genesis, 200 nodes (50 each of Prysm, Lighthouse, Teku and Lodestar, all with geth), 45,216 validators, and `ATTESTER_SLASHINGS_DISABLED_EPOCH: 0`. Ten Lodestar nodes with 5% of the stake publish their blocks 2 seconds late.
- Pins: consensus-specs `3da78e0f` (v1.7.5 with the Orbit measurements on top), ERC-8517 at `7bfb4399`, ERC-8519 at `6604c3ba`, `eth-xmss-vrf` 0.7.0. Telemetry is `fbd01887`, which orb-devnet-1's Teku already follows.
- v1.7.4:
  - The core is stored sorted by validator index (#6116), which changes every Izar state root.
  - The legacy XMSS key is the first 40 bytes of the BLS key, and the legacy VRF root is zero (#6109, #6111).
  - Heze skips a new deposit with 0x00 credentials only if it was made in Heze or later (#6107). Master needs this too.
- v1.7.5:
  - Deposits come from the EIP-8394 contract (#6117), as request types 0x07 (validators) and 0x08 (builders), and wait in `pending_validator_deposits`. Deposits of the old contracts (0x00, 0x03) are refunded as withdrawals to the address in their credentials (#6128), under the validator index 2^41 - 1 that no validator has. The state has no `pending_deposits`, so `GET /eth/v1/beacon/states/{state_id}/pending_deposits` answers 400 for an Izar state.
  - Builder withdrawals, refunds included, take at most half of a payload's withdrawals. The sweep of an exited builder leaves enough for all of its pending payments.
  - The core has 5,120 validators, and a block carries at most 576 attestation signatures, 96 of them from the orbit (#6137). Signatures of attester slashings have no limit of their own any more and don't count towards this one (#6135).
  - The PTC has 64 members (#6136). A consolidation may exceed the target's maximum effective balance, and the sweep withdraws the excess (#6131).
  - `ATTESTER_SLASHINGS_DISABLED_EPOCH` applies in Izar too (#6135). A network that does not set it never disables them.
  - Validators that did not register a key become withdrawable 2,048 epochs after the upgrade (#6138).
  - A validator has the version 3 if it has a registered XMSS key, otherwise the one of its old credentials: 0, 1 or 2 (#6141).
  - The limits on how much stake may enter, exit or consolidate per epoch are shares of the core's stake, not of the whole attesting set's (#6134), and entries to the core have their own config value `CORE_ENTRY_CHURN_LIMIT_QUOTIENT` (#6133). The limit for new deposits has no fixed maximum any more and its own config value `ACTIVATION_CHURN_LIMIT_QUOTIENT_IZAR`, required when Izar is scheduled. An epoch applies up to 128 pending deposits (before: 16).
  - A Gloas data column from a finalized slot is ignored on gossip (#6122). Master needs this too.
- Orbit measurements: the core grows from 4,096 to 19,456 validators in 16 sizes and starts again. Each size is kept for 2 epochs, so a cycle takes 32. The first epoch of a size ranks the validators anew, without the entry churn, and the second copies that core. Every epoch draws its own orbit. `CORE_SIZE_MAX`, `CORE_SIZE_CYCLE_EPOCHS` and `CORE_SIZE_HOLD_EPOCHS` are network config values, required when Izar is scheduled. Teku's mainnet config and preset have the measurement values, with up to 1,600 attestation signatures in a block.
- Keys, all of them new since orb-devnet-1:
  - ERC-8517 seed paths end with the key's generation, 0 for a first key. Keys from a mnemonic differ from orb-devnet-1's.
  - ERC-8519 keystores have a new checksum, which covers the public fields too, and name the key's leaves and slots, its VRF root and the chain. Teku refuses the old format. It accepts pruned keys, as the devnet has, except on public networks, which it knows by chain ID. No flag is needed.
  - A key's caches are read from the files next to its keystore first (`.xmsscache`, `.vrfcache`), then from Teku's own, then from `--xmss-cache-url`, whose files now have ERC-8519's header. XMSS caches are of level 13 (8,192 leaves a node) with `eth-xmss-vrf` 0.7.0. Older ones, of level 10, are refused and built again.
- Reference tests: `refTestVersion` is v1.7.4. Its Izar vectors have the older rules and fail until v1.7.5 is released and the version is raised. `IzarReleaseConfig` gives the mainnet vectors the spec's core size instead of the measurements' (`eth-reference-tests/PQ.md`). New entries of the ignore list: `gossip_beacon_block`, `gossip_blob_sidecar` and `gossip_data_column_sidecar` cases whose block is not on the finalized chain (Teku has dropped its parent and ignores instead of rejecting, which the spec allows), Izar's `head_weak_despite_orbit_equivocations` (issue 10608), and two more minimal `fast_confirmation` cases, new in v1.7.5, that need Izar's fast confirmation (O4), which Teku refuses on PQ networks.
- Checks (2026-12-31):
  - v1.7.5's own vectors, from its release workflow, before the release itself: Izar on both presets, 9,596 tests, where the only 2 failures are the `fast_confirmation` cases now on the ignore list; Heze on both presets and Gloas on minimal, 23,156 tests, 0 failed. Mainnet Gloas was not ready.
  - Vectors with the measurement values, from the Orbit measurements put on top of `c837e9f46`: 172 of the spec's own Izar tests on mainnet, 0 failed. Before #6134, 1,397 tests with these values, 0 failed. Two spec tests set a core size that does not fit the size cycle and have no vectors.
  - v1.7.4's release vectors for every fork before Izar, before #6134, which changes Izar only: the only failures are the ignored cases above.
  - Unit tests: 46,738, only the 16 `RustKZGTest` ones fail (no native library on the Mac used). Integration tests: 6,234, 0 failed once port 5051 was free for `VoluntaryExitCommandTest`. `PeerStatusIntegrationTest` was run alone, because the `networking:eth2` suite runs out of memory on that Mac, on orb-devnet-1 too. They include Izar networks of one and two nodes, and the upgrade from Heze.
  - Not tested: an execution client with the EIP-8394 contract, and a live network with a core above 6,000.
- Interop (2026-12-31, `docs/pq-fast/interop/run.sh`): Teku with one other client at a time, 3,000 validators each, the devnet's config values, 4-second slots. No client has published images yet, so these are local builds of their branches (the runbook says how). In each run both clients finalized on the same roots, through a growth of the core from 4,096 to 5,120.
  - Prysm at `a4b9c6946`, with both clients on pruned ERC-8519 keystores and caches written from the ERCs' texts (`keystores.py`). Teku read all 3,000 keys from the caches next to the keystores. The first 128 slots all have a block.
  - Lighthouse at `d7f18bc32`, from the same kind of keystores. 22 of the first 128 slots are empty, all Lighthouse's: it produced or published those blocks too late, most of them while this Mac was also running tests. With the Mac idle, slots 150 to 190 all have a block.
  - Lodestar at `312d8e171`, which still has orb-devnet-1's key paths and keystore format. It was tested from a mnemonic with Teku at `5c244c506a`, before the new keys, and has to be updated before the devnet. One of Teku's blocks was late because of builds on the same Mac.

**orb-devnet-1 (branch `orb-devnet-1`, from 2026-12-22)**

- Network: every fork at genesis, Izar included, since 2026-12-24 (before: Gloas at genesis, Heze at epoch 1, Izar at epoch 10). The upgrade from Heze moves to a later devnet, and its code stays. Izar is PQ with orbit: consensus-specs PR 6044 folds orbit (EIP-8558) into Izar. Pin consensus-specs v1.7.3 since 2026-12-24 (v1.7.2 from 2026-12-23, before that `pq-orbit` at `9954c20c`), leanVM 0.25 (`lean-pq` 0.25.0). One Teku node runs from Gloas through Heze to Izar and finalizes the upgrade epoch (`PqUpgradeNodeTest`). Teku and Lodestar's `ethpandaops/lodestar:orb-devnet-1` finalize together through both upgrades (V8, below). At v1.7.2, pq-silver follows Teku through both upgrades and finalizes with it (V11, below).
- consensus-specs v1.7.2 (2026-12-23), orb-devnet-1's release. Everything PQ is in `specs/izar`, and the release vectors have it under fork `izar`. One commit each:
  - `086697c697`, `899a270c41`, `6b7dccfa35`, `974e55e4b0`, `05f799387c`: master's moves to v1.7.0 and v1.7.1, with #11996, which v1.7.0 needs, and EIP-8560 (#6043): blocks with attester slashings are invalid from Gloas until Izar, with its clock-disparity fix.
  - `c8320af32a`: Heze keeps PQ registrations on exit and consolidation (#6050). The commit also deletes preregistration files, which the next commit completes.
  - `97e7c0ecff`: no EIP-8205 preregistrations (#6056). Izar has 9 execution request types, with voluntary exits at 0x07 and sweep thresholds at 0x08, and its state drops the preregistration lists.
  - `3cd52678dd`: the revised `upgrade_to_izar` (#6050). Validators start with legacy keys and take their final registration. Pending consolidations, then the finalized registrations that name another validator, consolidate into registered targets. Legacy validators exit at the upgrade, and their pending partial withdrawals are dropped. Effective balances are capped at each validator's maximum, and only builders that are not exiting keep their registration.
  - `4e2076d39c`: a slashed orbit validator's flag deltas are not scaled.
  - `e0a9fb473b`: the reference tests run the release's `izar` vectors, with no pin file or fork-version overrides, and specrefs are at v1.7.2.
- Checks at v1.7.2: Gloas, Heze and Izar release vectors, 34,305 tests. The one failure was the mainnet copy of a known Izar failure, now listed for both presets. Izar's `fast_confirmation` (196) is not run: Izar changes four of its functions, which Teku has not implemented, and Teku refuses the rule on PQ networks.
- Izar's skips are entries of `ReferenceTestFinder`'s ignore list, as for the other forks: the three proposer-equivocation failures of issue 10608 and the one `fast_confirmation` case that needs Izar's changes. The other 195 `fast_confirmation` cases run and pass. `PqVectors` no longer aborts tests at run time, and the Heze entry for `ignore_far_future_slot` (passes at v1.7.2) and the guard for Heze's FOCIL fixtures (none at v1.7.2) are gone.
- Interop with pq-silver (2026-12-23), run locally because silver's orb-devnet-1 Kurtosis flow needs Kurtosis 1.22.2 or later:
  - Setup: Teku at `e0a9fb473b` and silver's `orb-devnet-1` at `ce612381` (v1.7.2), built from its Dockerfile's `kurtosis` target and run with `--unsafe-no-el`. Mainnet preset, as silver is built, 6-second slots, Heze at epoch 1 and Izar at epoch 5. `teku genesis mock` writes the Gloas genesis with 64 interop validators, all run by Teku with the stub execution layer's `pq-registrations`. Silver runs no validators and peers with Teku over QUIC, its only transport.
  - Silver follows Teku's chain through both upgrades: 279 samples of the two heads at the same slot all have the same root. After Izar both have all 64 validators active with XMSS keys, and both finalize epoch 7 on the same checkpoint. Since Izar, Teku logged no warning.
  - Found and fixed: `c870e804ed`. Izar's topics, subscribed two epochs before the fork, took Heze's duty subnets (1–31, 49, 50), and silver flagged each as an invalid topic. Izar has subnet 0 only.
  - Seen, not Teku's: silver warns for each topic Teku leaves two epochs after a fork, as the spec says to. The `kurtosis` image binds silver's API to loopback, since only its other targets set `SILVER_BEACON_API_BIND`. Silver cannot persist checkpoints on a macOS bind mount (os error 95).
- Izar at genesis (V12, 2026-12-24). The page now starts validators at their final XMSS keys, VRF roots and balances. PQ registrations, the mass consolidation and the upgrade move to a later devnet. The pins stay v1.7.2 and leanVM 0.25.
  - Checks: Izar's presets, `CORE_SIZE` and `ORBIT_SIZE` match v1.7.2. Teku handles the spec's genesis cases: proposer preferences for epoch 0 are not ignored, the genesis attesting sets, attester slashings allowed, `MetaData` v4. `PqSingleNodeTest`, `PqTwoNodesTest` and the genesis builder tests pass. v1.7.2 has no Izar genesis vectors.
  - The devnet's genesis tools: eth-beacon-genesis PR 133 (`f25a66cd68`) writes the Izar state from `eth2-val-tools` keystores, 64 validators with 0x02 credentials in three sweep threshold tiers, and Teku loads it. With the stub execution layer and silver following, both finalize epoch 3 on the same root, with a block every slot, the orbit drawn each epoch and balances swept to their thresholds. With geth `hegota-devnet-1` on an `ethereum-genesis-generator` 6.2.15 EL genesis, Bogota at genesis, Teku finalizes epoch 3 too.
  - Teku with validators 0–31 and Lodestar's `orb-devnet-1` (v2.0.0, `9699927`) with 32–63, both on mock execution layers, and silver following: the three agree on the genesis and every block, and finalize epoch 2 on the same root by slot 143.
  - Found and fixed: `e2485482cc`. Teku's identify listed only ping and gossipsub. Silver sends column and by-root requests only to peers whose identify lists them, so it never asked Teku and stalled on the first Lodestar blob block it missed on gossip.
  - `interop/run.sh` now runs this network in Docker: an `ethereum-genesis-generator` 6.2.15 EL genesis with Bogota at genesis, two geth `hegota-devnet-1` nodes, `teku genesis mock` with 64 validators from one mnemonic, Teku with 0–31 and Lodestar with 32–63. With 6-second slots, both agree on every block, both geth nodes import a payload every slot, and both finalize epoch 2 on the same root by slot 136.
- consensus-specs v1.7.3 (V13, 2026-12-24). v1.7.2 and v1.7.3 clients do not interoperate. One commit each:
  - `0aa1693552`: master's EIP-8560 change (#6072). Attester slashings are disabled from `ATTESTER_SLASHINGS_DISABLED_EPOCH`, a network config value (501248 on mainnet), until Izar. It has no effect on orb-devnet-1, which starts at Izar.
  - `b14a475520`: no voluntary exit (0x07) or sweep threshold (0x08) requests (#6069). Izar takes Heze's seven-list `ExecutionRequests`, so a full Heze parent's requests go into the first Izar block unchanged and `f2f8c27dc8`'s conversion is gone. Validators exit with a full exit withdrawal request. The Beacon API's Izar block body and envelope reference `ExecutionRequestsHeze`. The genesis known answers are recomputed with v1.7.3's pyspec and Teku's leanVM 0.25 test keys: only the bid's requests root changes.
  - `a4cb052cd2`: Izar's `beacon_block` topic rejects a block with an attestation whose signature count differs from its set bits, or an attester slashing whose indexed attestation's signature count differs from its indices (#6076).
  - `8926a72ee1`: `is_valid_single_attestation_for_block` applies attestation processing's data checks (#6077). A block leaves out single attestations of its own slot, from before the previous epoch, or with another source. Teku already packed on the block's slot state.
- Checks at v1.7.3: Fulu, Gloas, Heze and Izar release vectors, 43,927 tests, 0 failures. Before these commits, v1.7.2's code failed 1,951 of them. The 3,143 skipped are master's runner skips (SSZ types Teku does not have, light client, partial columns, `ignore_payload_pending_el_validation`, `should_apply_proposer_boost_withheld`); this branch adds none. `ReferenceTestFinder`'s 14 ignores, run with the list lifted, still fail: 13 are issue 10608's proposer equivocation, and one is Izar's fast confirmation weights. specrefs are at v1.7.3; Izar's entries are all still exceptions.
- Interop at v1.7.3 (2026-12-24), with `interop/run.sh`. Teku at `b9d974afcf` runs validators 0–31 and the other client 32–63. Setup: 6-second slots, geth `hegota-devnet-1` on both sides, a `teku genesis mock` Izar genesis, key ranges `0:1023`. Each pair agrees on every block from genesis, fills every slot, keeps both geth nodes level and finalizes epoch 3 on the same root. The rare differing samples are reads that straddle a slot start.
  - Silver `orb-devnet-1` (image `c665a97`): Teku proposed 74 of the first 132 slots and silver 58.
  - Nimbus `orb-devnet-1` (`3b71cd7f`), built locally because ethpandaops has no image yet: Teku 75 and Nimbus 85 of the first 160.
  - Lodestar `orb-devnet-1` (v2.0.0, `fbc5044`): Teku 73 and Lodestar 87 of the first 160.
  - Prysm `orb-devnet-1` (v7.5.0-rc.2, `e02e645`): Teku 93 and Prysm 67 of the first 160.
  - `run.sh` takes `PEER=silver` and `PEER=nimbus` too.
  - Seen, not Teku's: Lodestar logs `pubkeyCache: index N not found` from `prepareForNextSlot` before each of its proposals, and still proposes on time.
  - Not checked: a genesis from the devnet's genesis tools (eth-beacon-genesis PR 133, ethereum-genesis-generator PR 369), which are still v1.7.2. A v1.7.2 Izar genesis has another requests root in its bid.
- jvm-libp2p 1.4.2 (`aad274dae4`, master #12053), before launch. With 1.4.1, Teku reopened its gossip stream up to 12,000 times a second after every Silver restart, and about 1,000 times a second to Grandine all the time. 1.4.2's fix (jvm-libp2p#572) stops both. The p2p and eth2 networking tests and `PqTwoNodesTest` pass.
- Netty 4.2.22 (`d6edd4b332`, Netty only from master #12049), before launch, for issue 12079. Netty up to 4.2.21 bundles quiche up to 0.30.0, which can drop Teku's FIN of an empty QUIC response when the requester's FIN comes in a later packet. Lodestar then waited out its 10 s timeout on 4–11% of `beacon_blocks_by_root` requests for unknown roots. 4.2.22 bundles quiche 0.30.1, and its QUIC handshake also offers X25519MLKEM768. The networking unit and integration tests and `PqTwoNodesTest` pass. With silver (QUIC only, `348fa319`), Teku agrees on every block, finalizes epoch 3 on the same root and reconnects quietly after a silver restart.
- Beacon API attester slashings (issue 12069). `POST /eth/v2/beacon/pool/attester_slashings` listed only Phase0's and Electra's types. An Izar slashing therefore failed with 500 ("Schema determined for parsing request body is not listed in requestBodyTypes"), and so did Gloas and Heze slashings, which share their own type. Master has the same failure for Gloas and Heze. `GET` of the pool wrote Izar slashings with Electra's type, so their XMSS signature lists came out wrong. Both endpoints now take every milestone's type. The deprecated v1 `GET` still writes every slashing with Phase0's type.
- Fee recipients in the Izar upgrade epoch (issue 12068). No proposer preferences are broadcast for the upgrade epoch, and from Gloas on Teku also stopped sending and accepting `prepare_beacon_proposer`. Its proposals therefore paid the beacon node's default fee recipient, or the zero address. The validator client now sends `prepare_beacon_proposer` again in the epoch before the upgrade epoch and in the upgrade epoch itself, and the beacon node uses it for that epoch's proposals. orb-devnet-1 starts with Izar at genesis, so it is only affected where Izar comes later.
- BLS proposer slashings at the upgrade (issue 12071). A proposer slashing from before Izar that was still in the pool when Izar started made block production throw ("Signed with BLS: there is no leanXMSS signature"). The pool kept it, so every later proposal failed too until a restart. No Izar block can carry a BLS-signed slashing, so its signature check now fails instead, and the pool drops it. Its signer is not slashed for it. Networks with Izar at genesis are not affected.
- SSZ data column sidecars from the debug API (issue 12077). `GET /eth/v1/debug/beacon/data_column_sidecars/{block_id}` with `Accept: application/octet-stream` failed with 500 (`ClassCastException`), and its serializer wrote the sidecars back to back, without the offsets an SSZ list of variable size elements needs. It now writes the spec's `List[DataColumnSidecar, NUMBER_OF_COLUMNS]`. JSON was not affected. Master has the same bug.
- Izar duties and validator ids (issue 12078). Attester, proposer and PTC duties named every Izar validator by the all-zero key, so a validator client that matches duties by pubkey found none of its own. They now name the validator's XMSS key in 48 bytes: 8 zero bytes (`XMSS_DEPOSIT_PREFIX`) and the key, as deposits and requests do. Validator ids in the state endpoints take this form as well as the 40-byte key. `POST /eth/v1/beacon/states/{state_id}/validator_identities` failed with 500 ("An Izar validator has no BLS public key") and now names each validator the same way. Teku's validator client finds its validators by index, as before. beacon-APIs PR 684, which would let these fields hold the XMSS key itself, is still open.
- Master merged in (2026-12-25, up to `c5a63d191a`: 58 commits since `2e9ff22110`), by merge, not rebase. It brings master's fork choice, networking, data column and storage fixes, the rest of #12049's library updates, and the state diff storage, which is off by default. 67 files conflicted:
  - Heze's EIP-8483 registrations, EIP-8015, FOCIL's removal and v1.7.3 came from both sides. Master's reviewed versions are kept, with this branch's Izar additions on top.
  - Backfill (master #12062) checked every backfilled envelope's signature with BLS, so a PQ node failed to backfill after checkpoint sync ("An Izar validator has no BLS public key"). XMSS-signed envelopes are now checked with the signer's XMSS key, as blocks are (`HistoricalBatchFetcherPqTest`).
  - Both sides had added the same methods and tests, which git merged without a conflict; the compiler found them and one copy of each is kept. `NetworkingSpecConfigPq` now extends `NetworkingSpecConfigGloas`, since master removed `NetworkingSpecConfigHeze`.
  - Tests: 46,514 unit tests. Their 32 failures come from this machine: RustKZG's native library does not load (as before the merge), and ephemery.dev is unreachable. Fulu, Gloas, Heze and Izar release vectors: 43,927 pass and 3,143 are skipped, as before. With `ReferenceTestFinder`'s list lifted, all 14 of its ignores still fail. Master already ignored the three Heze reorg cases, so this branch's second copy of them is gone. 6,246 integration tests pass, `PqSingleNodeTest`, `PqTwoNodesTest` and `PqUpgradeNodeTest` among them. Interop as on 2026-12-24, with silver, lodestar, prysm and nimbus: each pair agrees on every block from genesis, fills every slot, keeps both geth nodes level and finalizes epoch 3 on the same root. Teku logs no errors.
- Builder circuit breaker (issue 12081). After a builder withheld its payload, Teku produced no block, not even a self-built one, for as long as that slot stayed in the breaker's 32-slot window. The breaker told a reused builder index apart by the builder's BLS key, which an Izar builder does not have ("A PQ builder has no BLS public key"), and block production called it directly. The breaker now uses the builder's BLS key or, in Izar, its XMSS key in 48 bytes (`XMSS_DEPOSIT_PREFIX` and the key), so it bans Izar builders as it does Gloas ones. If the breaker fails, the block is self-built. `getBuilderPubKey` gives no key for an Izar builder instead of throwing.
- **leanXMSS and the VRF from `eth-xmss-vrf` 0.3.0 (V14, 2026-12-29)**, the library all consensus clients are asked to use, in place of leanVM's `lean-pq` 0.25.0. Its keys, caches, signatures and proofs are byte for byte those of 0.25, which made orb-devnet-1's keys, so nodes keep their key files and the published caches still load. Building a key uses every core, so the validator client builds one at a time. `--xmss-leaves` only takes `0` to `2^n − 1`. The release vectors come from py-lean-pq 0.26, whose bytes are the same too. Tests: the unit tests of the modules it touches, `PqSingleNodeTest`, `PqTwoNodesTest` and `PqUpgradeNodeTest` pass, and of the 9,320 Izar release vectors 8,635 pass, 681 are skipped by the runners' existing ignore lists (664 of them SSZ types) and 4 are ignored, as `eth-reference-tests/PQ.md` lists. Key loading was also run on real nodes (2026-12-29) with keystores over 2^20 leaves: built, from a published file, from one over HTTP, from the local caches, upgrading from the `lean-pq` build and going back to it; the cache files are the same bytes each way. A running chain of 64 validators upgraded with every leaf counter carrying on. 256 records of ethPandaOps' public leanVM 0.25 key set load, match its key list and sign. Not yet run on orb-devnet-1 or against other clients.
- **No leaf is reused when a counter is lost or shared (V15, 2026-12-29).** A lost counter file started its key again at leaf 1, and two nodes on one validator directory signed at the same leaves. Now a key without a counter starts past every leaf it can have used by then (`XmssLeafLimit`: `64 + slots since the first PQ slot`), no key signs past that limit, and a second node on the same directory refuses to start. No flag is needed: new networks, running nodes and nodes that lost their data keep the same command (runbook, "Leaf counters"). Teku warns once less than a tenth of a key's leaves are left, and its error for a used-up key says to exit the validator and deposit a new one, as Izar can't change a validator's key. `teku slashing-protection export`, which crashed on a directory with leaf counters, works. Tests: a key that signs as fast as it may and loses its counter 100 times, often twice in a slot; two nodes on one directory at the same time, which handed out up to 46 of 50 leaves twice before. `PqSingleNodeTest` also starts a second node on the first one's validator directory, and deletes half of the counters before the restart. A running chain of 64 validators moved from orb-devnet-1's build (`8551e7c305`) to this one, where all 64 counters moved on without skipping, then lost its validator directory: every key went on past its old leaves (at 116 or later, from at most 25) and the chain justified on. In the three slots after that restart, 2 envelopes, 1 attestation, 6 payload attestations and 1 proposer preference were not signed, as a key without a counter gets one leaf a slot.
- Done, one commit each:
  - `9405ee48d3`: the milestone, fork keys, presets and flags take Izar's names. Java classes keep their `Pq` names.
  - `5e8a53c885`: leanVM 0.25. A public key is the parameter then the root, the reverse of 0.24, and a signature's leaf index is big-endian.
  - Izar's rules from `eda0e51e` to `9954c20c`:
    - The `Validator` is an 11-field progressive container. It has a `version`, an `execution_address` and a `max_effective_balance` (EIP-8148), and no `withdrawal_credentials`.
    - A deposit's credentials give the address and, in bytes 1–2, the sweep threshold.
    - Withdrawals pay the execution address and sweep the balance above `max_effective_balance`.
    - Execution requests: a 0x0a `SetSweepThresholdRequest`, and 150-byte registrations with a `sweep_threshold`.
    - Consolidations: no switch to compounding, and a target can hold at most one increment above its maximum.
    - Builder exits refuse legacy keys. Legacy deposit keys are bound to their credentials by keccak256 (`compute_deposit_pubkey`).
    - `MAX_EFFECTIVE_BALANCE_IZAR` (8,192 ETH) is the cap in core ranks and in balance-weighted selection.
    - The Beacon API's validator has the new fields and no `withdrawal_credentials`.
  - `efd8f51a71`: Heze without the eth1 fields and deposits (EIP-8015), picked from hegota-devnet-0 (#11926).
  - `c3693af32d`: Heze at `9954c20c`, from `hegota-devnet-1`: the validator and builder registration requests (0x05, 0x06, EIP-8483) and their state lists, a pre-Heze parent bid hashed as Gloas's requests type, and registrations removed on exit and consolidation. Izar takes Heze's request types and limits.
  - `cd5cef6e39`: `upgrade_to_izar` with the attesting sets, as PR 6044 folds them in. The Heze state is read with Heze's helpers, since Izar's take the active validators from the attesting sets. A network may now schedule Izar after genesis.
- Through the upgrade (V6, U6–U10), one commit each:
  - `fda10f2a20`: a node with Izar scheduled keeps a BLS pool before it and Izar's single-attestation pool from it, routed by slot, and leaves the subnets Izar does not have.
  - `c99e2d0bf3`: duties for the upgrade epoch come from the head processed through the upgrade, so their dependent root is the one before the epoch, as for Gloas's first epoch. Sync committee duties stop at the epoch before Izar.
  - `4ce4a7da46`: while the head is before Izar, Izar gossip is checked against it processed to the upgrade (`get_head_state`), cached as the checkpoint state `(IZAR_FORK_EPOCH, head)`. No proposer preferences for the upgrade epoch: none is published and gossip ignores them.
  - `fb1f5d4068`: a checkpoint before Izar is advanced to `(IZAR_FORK_EPOCH, root)` once the store is in Izar (`get_checkpoint_state`), for the justified state and the head.
  - `441494cbb3`: before Izar, the beacon node finds a validator's index by the XMSS key its latest Heze self-registration names. The validator client loads BLS keystores and ERC-8519 keystores as separate validators, as Lodestar does: the first signs until Izar, the second from it. Izar duties go to the validator that holds the XMSS key registered at the index.
  - `b06ffd6a3b`: Izar gossip ignores single attestations whose target is before the upgrade and rejects payload attestations whose slot is.
  - `f2f8c27dc8`: the first Izar block on a full Heze parent converts the parent's requests to Izar's type, in the block, the bid and the payload attributes' withdrawals, where `ExecutionRequestsPq.required` refused Heze's.
- `867f726cb8` (V7): `PqUpgradeNodeTest`, one node with 64 interop validators, Heze at epoch 1 and Izar at epoch 5, finalizes epoch 5 with every validator active, in about 2 minutes 15 seconds. Interop validators of a network that upgrades to Izar get execution credentials, and the stub execution layer's `pq-registrations` option has Heze payloads register the keys Teku derives from their BLS keys.
- Found by V7: fork choice advances the justified checkpoint through the upgrade, and in that state only the registrations final in its own view survive. With Izar at epoch 4, the justified checkpoint was block 24, whose state had finalized nothing. The upgraded state had no validators, and fork choice failed on the spec's assertion in `compute_balance_weighted_selection`. Duties for the upgrade epoch computed early in the epoch before it fail the same way, logged each slot. A network needs registrations that are final in the justified checkpoint's state at the upgrade.
- Interop with Lodestar (V8, 2026-12-22), run locally since no orb-devnet-1 execution client exists yet and Kurtosis here is 1.20 (`ethereum-package`'s PQ branches need 1.23 and take PQ at genesis only):
  - Setup: Teku at `cb6cbac70a` and Lodestar's `ethpandaops/lodestar:orb-devnet-1` (`7fe0159`), minimal preset, 6-second slots, Heze at epoch 1 and Izar at epoch 6. `teku genesis mock` writes the Gloas genesis with 64 interop validators. Teku runs 0–31 with the stub execution layer's `pq-registrations`, over Lodestar's interop ranges (`--xmss-leaves=0:32767 --vrf-slots=0:16383`), so its Heze payloads register Lodestar's keys too. Lodestar runs 32–63 with `--pq.insecureInteropKeys --pq.initLeafRecords` and `--execution.engineMock`.
  - Both read the genesis to the same roots and agree on every block for 72 slots: Teku proposed 30, Lodestar 41, one slot empty. Both hold all 64 registrations by slot 15, upgrade at epoch 6 with all 64 validators active, justify epoch 6 and finalize epoch 7 on the same root. Neither holds two thirds of the stake, so Izar's finality takes each other's XMSS attestations. In Izar Lodestar logged no error on anything from Teku.
  - Found and fixed:
    - `0a5f8fc801`: sync committee subnet subscriptions run to the end of the period, past Izar, and the beacon node subscribed to none. Lodestar's sync committee messages found no Teku peer.
    - `c6ce3c6f2f`: after the upgrade the validator client asks again for the duties of the epoch before Izar, and the beacon node read them from an Izar state, failing on every retry.
    - `dd48c43078`: the light client server threw on the first checkpoint finalized in Izar.
  - A second run at `dd48c43078` goes the same way, with the same proposals and finality. Lodestar's sync committee messages now reach Teku, and Teku's only error is the attestation performance gap below.
  - A third run, with Lodestar at `05b63d2` (its Izar upgrade-epoch duty fixes), goes the same way for 80 slots, to epoch 8 finalized: in Izar, Teku proposed 14 and Lodestar 19, none missed. The errors are the second run's.
  - Seen, not Teku's: Lodestar's mock engine returns no withdrawals (`mock.ts`). With execution credentials, which registrations need, balances above 32 ETH are swept from slot 4, and Lodestar refuses its own envelopes (`WITHDRAWALS_MISMATCH`): its blocks build on empty payloads.
- Execution layer and keys (2026-12-22):
  - The orb-devnet-1 page names no execution client ("Bogota … branch TBD"). hegota-devnet-1 is that Bogota: `sys-asm@38c6ece0`, leanXMSS 0.25 and 80-byte `pq_data`, with `ethpandaops/{geth,nethermind,besu,reth,ethrex,nimbus-eth1}:hegota-devnet-1` images.
  - Heze and Izar call Gloas's Engine API methods (`newPayloadV5`, `getPayloadV6`, `forkchoiceUpdatedV4`), as Teku's `hegota-devnet-1` does for Heze. The Heze registration code is that branch's (#12043).
  - The keys are ethpandaops' `eth2-val-tools` (`qu0b/hegota-devnet-1`, `d5b5a12`): ERC-8517 seeds from the mnemonic, ERC-8519 keystores, leanXMSS tree caches and the registration calldata. From the same mnemonic and ranges, Teku derives the tool's XMSS keys and VRF roots and loads its tree caches.
  - Run with geth (`ethpandaops/geth:hegota-devnet-1`, `6ccdeda`), locally: one Teku node at `dd48c43078` with the 64 validators of a mnemonic, as BLS keystores and the tool's ERC-8519 keystores over `0:8191`. `ethereum-genesis-generator` 6.2.15 writes the Gloas genesis, Bogota at Heze (epoch 1) and the EIP-8483 contracts. The 64 registrations from the tool's `pq-registration` are sent to the contract before genesis, 753,809 gas each; one paying less than the 0.0005 ETH fee reverts.
  - Result: all 64 registrations are in the Heze state by slot 9, each with the tool's `pq_data` for its validator. At Izar (epoch 6) all 64 stay active and sign with the ERC-8519 keys. Epoch 8 is finalized at slot 80, with no slot missed, no invalid payload and no Teku error but the attestation performance gap.
  - The generator's config has no Izar values (`CORE_SIZE`, `ORBIT_SIZE`, `UNREGISTERED_VALIDATOR_WITHDRAWABILITY_DELAY`, `ATTESTATION_SUBNET_COUNT_IZAR`, `SUBNETS_PER_NODE_IZAR`), and Teku refuses to start without them. They were added from Teku's minimal config.
  - A first try sent the registrations with a 1 wei tip, below geth's minimum, so none was included. The upgrade then had no active validator, and the chain stopped at slot 47, the last before Izar: the spec's outcome with no registration, which the planned registration cutoff and Izar auto-cancel address.
- Vectors after V6 and V7 (V9, 2026-12-22): every PQ vector Teku runs at `9954c20c` passes, 8,680 tests, 0 failures, 839 skipped (the `fork` and `transition` suites now run). Every Heze vector at `9954c20c` passes, 10,740 tests, 0 failures, 637 skipped.
- Known gaps at the upgrade, none blocking:
  - Gossip scoring takes the attestation subnet count from genesis, so Izar's one subnet is weighted as one of 64.
  - Sync committee subnets are subscribed by the genesis milestone, so the ENR still advertises syncnets after Izar.
  - The Beacon API's proposer slashing schema is genesis's, so it is BLS only after Izar.
  - `MetaData` v4 is registered whenever Izar is scheduled.
  - Doppelganger detection looks validators up by BLS key only.
  - Builder ids given as a key in `/eth/v1/beacon/states/{state_id}/builders` fail with 500 once an Izar state has a builder: the lookup reads each builder's BLS key.
  - A BLS keystore validator still derives XMSS keys and a VRF tree it never uses, which costs start-up time.
  - Fast confirmation is still refused on PQ.
  - Backfill across the upgrade fails: blocks and envelopes from before Izar are checked against BLS keys, which an Izar state no longer holds. Izar's `verify_backfilled_execution_payload_envelope_signature` skips such envelopes; Teku does not yet, nor has a rule for such blocks.
  - Attestation performance for the epoch before Izar is not reported: the tracker reads it from an Izar state, which has no attesting set for it.
  - The stub execution layer derives every registration's keys at the first Heze payload. Over Lodestar's interop ranges that took about 5 seconds, so V8's slot-8 block came late and was orphaned.
- Checks for the Izar rules: every PQ vector Teku runs at `9954c20c`: 8,680 tests, 0 failures, 910 skipped. The module tests that touch PQ pass, including `PqSingleNodeTest` and `PqTwoNodesTest`. No vector covers sweep thresholds or the consolidation cap, so `ExecutionRequestsProcessorPqTest` does.
- Skipped at `9954c20c`, done with v1.7.2 (above): `pq-orbit` `10d58b56` (no flag deltas multiplied for slashed orbit validators) and master's EIP-8560 (#6043).
- Found on the way:
  - At `9954c20c`, PQ is a feature fork after Izar. Its vectors and test genesis have the fork (Izar, PQ `0xef000001`). Teku's Izar is that fork with (Heze, Izar), so `GenesisStateBuilderPqTest` keeps the spec's root with Teku's fork, and the reference tests give Izar the vectors' `PQ_FORK_VERSION` and `PQ_FORK_EPOCH`.
  - A registration's `sweep_threshold` is a `Uint16`, a number in YAML and JSON. Teku had no such SSZ type, so it is two little-endian bytes with a decimal JSON form.
  - The pin's test keys (`xmss_pubkeys.bin`) are in leanVM 0.24's layout. Generated with 0.25, every signed vector fails until they are regenerated (`eth-reference-tests/PQ.md`).
  - Super nodes cannot pack a progressive container: their template counts the active-fields leaf as SSZ bytes. Izar's validator list has none, or a stored state fails to load.
  - The scratch definition diff missed functions that the pyspec wraps with `cache_this`. That hid `compute_balance_weighted_selection`'s new cap.
- Checks for the upgrade: the `pq` `fork` (39) and `transition` (32) vectors at `9954c20c` pass. They upgrade to their Izar and then to PQ, so the post state's previous version is Izar's; the executors give Teku's state that version. Every Heze vector at `9954c20c` (minimal, generated with `--fork=heze`) passes: 10,740 tests, 0 failures, 637 skipped (the `ssz_static` types and partial-column gossip that Teku skips for Gloas too). The release archives' Heze vectors (`v1.7.0-beta.6`) predate the 150-byte registrations, and two of their transitions fail to decode.
- Left out of the Heze step: specrefs (hegota's are pinned to `v1.7.0`, this branch to `v1.7.0-beta.6`) and master's uint64 block-hash tests, which need master #11996.
- Next:
  - A run from the devnet's genesis tools once they move to v1.7.3.
  - Several clients, each with an execution client, under Kurtosis once `ethereum-package` writes an Izar genesis (eth-beacon-genesis PR 133).
  - The registration cutoff and Izar auto-cancel, once specified.

**Moved to orb-devnet-0's spec (2026-12-15)**

- Sizes: 40-byte XMSS keys, messages and VRF nodes, 2,264-byte signatures, the signing root padded with 8 zero bytes, `lean-pq` 0.24.0-beta.1. Known answers for XMSS, VRF and genesis are regenerated from the spec's py-lean-pq 0.24.0b1.
- Rules from `60cdd0746` to `eda0e51e`:
  - `MAX_ORBIT_ATTESTATION_SIGNATURES_PER_BLOCK` (128, minimal 16): a block whose attestations carry more orbit signatures is invalid, and `group_single_attestations` skips orbit singles once the cap is reached (`OrbitAttestationLimitPqTest` ports `stop_at_orbit_limit` and `invalid_block_over_orbit_limit`).
  - `compute_validator_deposit_pubkey`, `LEGACY_DEPOSIT_PUBKEY_DOMAIN` `0x02`, core entry by quorum drift, `initialize_attesting_sets` at genesis (the core in rank order), MaxEB back to Electra's, `CORE_SIZE` 7,168 and `ORBIT_SIZE` 1,024.
  - Leaf counters start past the first leaf of a key's range, which signs the EIP-8483 proof of possession.
  - `CHURN_LIMIT_QUOTIENT_GLOAS` is read as a `UInt64`, since the vectors set it to 2^40.
- Vectors: the new `xmss/verify` (8, general preset) and `random` (16) suites run. The spec no longer ships `ssz_static` `XMSSSignatures` and `Deposits`.
- Devnet keys from a mnemonic (ERC-8517), as Prysm and Lodestar take them: `--Xinterop-pq-mnemonic-file` gives interop validator i the seeds of account i, and `teku genesis mock --Xpq-mnemonic-file` writes the genesis with them. `--Xexecution-block-hash` and `--Xexecution-gas-limit` set the genesis bid from a real execution genesis.
- ERC-8519 keystores (eth2-val-tools `pq-keys`) load through `--validator-keys` as PQ validators with no BLS key, for genesis built by eth-beacon-genesis (orb-devnet-0 feedback). See the runbook's "ERC-8519 keystores". FOCIL (EIP-7805), declined for Hegotá, is removed: Heze has no configuration of its own, and Teku ignores FOCIL's keys.
- Checks: PQ spec unit tests 224, other modules' PQ tests 10,775 (before the last rule changes; targeted reruns after them pass), and every PQ vector Teku runs at `eda0e51e`: 9,009 tests, 0 failures, 948 skipped (fast confirmation 194, fork 39, fork choice 9, networking 9, `ssz_static` types Teku never runs 664, transition 33). Generating the minimal vectors, 2 phase0 fast confirmation spec tests fail and write none.

**Interop**

- This branch at `20abf3f027`, on `origin` as `orb-devnet-0`, was tested on 2026-12-16 and is fully compliant.
- Teku + Lodestar (`nflaig/orb-devnet-0-impl`, PR 11176 at `0f2b0bd796`, built locally), the same setup: both read the genesis to the same block, state and body roots, and their validators find their keys. Over 130 slots, with no slot missed, Teku proposed 55 blocks and Lodestar 77, each imported by the other with valid payloads; both justified epoch 3 and finalized epoch 2 on the same root (`0xf557f0ea…`). Neither holds two thirds of the stake, so finality needs the other's XMSS attestations. Lodestar's only errors came at genesis, its proposer preferences and first attestations sent before Teku subscribed to gossip. At `0f2b0bd796` Lodestar does not compile (`packages/era/src/era/reader.ts`, TS2322 at lines 87 and 122); the run cast the two return values.

**Key loading on orb-devnet-0 (2026-12-16 to 17)**

- On 2026-12-16 orb-devnet-0's keys moved to XMSS leaves 0:1048575 (ethereum-package `pq-orb` at `7a4b4050`). Teku built every key over a fixed 0:65535, refused the keystores and exited at startup (#12004). `79b7e5ced9` added `--xmss-leaves` and `--vrf-slots`. ethereum-package passed Teku no PQ flags then; since ethpandaops/ethereum-package#1571 (merged 2026-12-17) it passes `--xmss-leaves`, `--vrf-slots` and, when `xmss_cache_url` is set, `--xmss-cache-url`, both to validators in the beacon node and to a separate validator client.
- Then the nodes started, but slowly. A key over 2^20 leaves takes about 21 s to build and the validator client builds 4 at a time, so the Teku nodes with 1,000 to 1,217 validators spent 1 to 3 hours loading keys after the deploy, and did no duties until every key had loaded. The cost of one key was known when `79b7e5ced9` was written. Multiplied out at the devnet's validator counts, it was 1,000 × 21 s ÷ 4 ≈ 1.5 hours, but nobody did that sum.
- Paul Harris fixed it:
  - #12006, `797cb1e570`, loads each key from the network's published caches (`--xmss-cache-url`, 20,488 bytes per account, one range request per 64 accounts). That takes about 25 s for 1,087 keys instead of about 1 h 50 min.
  - #12007, `070af925c0`, keeps each VRF tree in `pq-keys/<BLS key>.vrf-cache`, which saves about a minute at each restart of a node with 1,000 validators.
- `ethpandaops/teku:orb-devnet-0` was rebuilt on 2026-12-17 at 03:53 UTC, after both had merged. Teku exits on an option it does not know, so an image from before #12006 fails on the `--xmss-cache-url` that ethereum-package now passes.
- For later changes:
  - Give startup costs at the devnet's validator counts (about 1,000 a node), not per key.
  - A flag the devnet needs does nothing until ethereum-package's Teku launchers pass it, so check them when adding one.
  - Validators did no duties until every key had loaded. Since 2026-12-28 they start after at most a minute with the keys loaded so far (#12102, runbook).

**Checkpoint sync (2026-12-21, O5)**

- Issue #12058: on orb-devnet-0, Teku nodes resynced from genesis (45 to 60 minutes, with their validators offline) while other clients checkpoint synced. M1 refused checkpoint sync and any initial state other than genesis because they were untested, not because the spec stops them. `get_forkchoice_store` takes any anchor.
- `WeakSubjectivityCalculatorPq` computes the spec's period: the core's stake, over exit churn at 2/3, activation churn at 1/3, consolidation churn and core entry churn at 1/3. Its test ports both cases of the spec's `test_weak_subjectivity.py`. M1's two refusals are gone (`TekuConfiguration`, `WeakSubjectivityInitializer`).
- `PqTwoNodesTest`, once its two nodes finalize, starts a third node with no validators from node A's finalized state (`--checkpoint-sync-url` at A's Beacon API). The third node syncs past its anchor and backfills down to the first block, which adds about 10 seconds to the test. A separate test first did this with its own chain. It took 5 minutes, nearly all of it waiting for finality, and it was folded into `PqTwoNodesTest`. Before it was folded in, its node B also ran 8 validators and they signed. Its first run found two bugs:
  - Gossip scoring counted active validators at the head state's `MAX_SEED_LOOKAHEAD`, capped at the current epoch. A PQ state holds the attesting sets of the previous, current and next epochs only, so with the head two or more epochs behind the clock it threw at every update. That is the case right after checkpoint sync, and for a node started from genesis whose head falls two epochs behind. `BeaconStateAccessorsPq.getMaxLookaheadEpoch` is now the next epoch.
  - Teku's execution layer stub answered `engine_getPayloadBodiesByHash` with an empty list. A stub node could not unblind its finalized envelopes and failed every envelopes-by-range request, which stalled a peer's backfill. The stub now keeps the bodies of the last 7,200 payloads passed to `newPayload`, and answers with one entry per hash. A real execution layer, such as geth on orb-devnet-0, was not affected.

**Telemetry (2026-12-15)**

orb-devnet-0 asks every client for `--telemetry-events=cl,orbit,cl-attestation`, by pq-measurement-spec at `fbd0188` (registry 0.19.0, `eth.telemetry/0.6`). [pq-devnet-runbook.md](pq-devnet-runbook.md) says what each profile reports.

- `cl`, `cl-ptc` and `cl-attestation` are `pq-devnet-2`'s, ported in `771df6b629`. Two fixes since: `client_revision` read `teku/teku/v…`, and leaving or rejoining every attestation subnet (out of sync and back, shutdown) was reported as a snapshot that differs from the history it continues, which the spec rejects; each subnet is now its own `unsubscribe` or `subscribe`.
- `orbit` is new: proposer duties from the validator client in the node's process, each block the node builds with its attestation packing (`AttestationUtilPq` counts eligible and selected signatures by core and orbit), and the attestation signature phase of each PQ block it imports (`AttestationSignaturePhase` observes `BlockProcessorPq` while recording). It starts at the first PQ slot and publishes a new context when the fork digest changes.
- Checked live, two Teku nodes with 32 validators each, minimal preset, 6-second slots, both exporting to a local OTLP receiver: over 67 slots, with one node restarted, 2,373 records. The spec's schemas and `validate_orbit`, and `cl`'s sequence checks, found no problem but the subscription snapshot, now fixed. Each of the 66 slots proposed has one duty on its proposer's node, one built attempt with its packing, a `valid` verification on both nodes and a `published` duty joined to its CL publication. The restarted node's open duties close with no record (counted as lost); the new process schedules its duties again.
- Not reported: `missed_deadline` (Teku has no proposal deadline); attester slashings' reserved signatures are `not_applicable`.

**What works today**

- **PQ milestone (B):** `SpecMilestone.PQ` after Heze, its config and presets (minimal, mainnet), `--Xnetwork-pq-fork-epoch`. `SpecLogicPq` builds PQ's own helpers, epoch processor and block processor, and no sync committee or light client util.
- **PQ containers (D):** `SchemaDefinitionsPq` gives PQ's schemas since D9.
  - `ValidatorPq` and `BuilderPq` (40-byte XMSS keys, `vrf_root`; 36 bytes until 2026-12-15), the preregistrations and the new request containers, PQ's `ExecutionRequests` with request types `0x00`–`0x09`.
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
    - Validators at or above `MIN_ACTIVATION_BALANCE` are active and form the core of epochs 0 and 1 in rank order (`initialize_attesting_sets`), with an empty orbit.
    - The bid names the execution genesis block hash, and 8 builders have 2 × `MIN_DEPOSIT_AMOUNT` each.
    - Execution payloads are all available, and the PTC window and proposer lookahead are filled.
  - `PqTestKeys` holds the spec's test keys: XMSS seeds from the index, pruned to leaves 2^15 ± 2^9 and signing at 2^15; builders use the XMSS key of validator 512 + i. `PqTestGenesis` adds the spec's withdrawal credentials and builder addresses.
  - A 64-validator minimal genesis equals the spec helper's state: state root `0x58768f43…ba48` at `eda0e51e` (`0xf15882db…3d05` at `60cdd0746`), keys, VRF roots, credentials, builders, body root, attesting sets and proposer lookahead.
  - `ChainBuilder` starts PQ chains from that genesis. `BlockProposalTestUtil` reveals the proposer's placeholder VRF proof and signs blocks with XMSS; bids are self-built with the zero signature, envelopes are signed by the proposer, and parent requests are empty. `AttestationGenerator` gives one attestation per slot, with every committee and one signature per attester.
  - A chain of 64 validators justifies and finalizes in about 10 seconds. Replayed with every signature checked, it reaches the same state roots; a block signed with another key fails.
  - `DataStructureUtil` builds random PQ states (every validator in the core), validators, builders, blocks, bodies, attestations and ePBS messages with random XMSS signatures and VRF proofs. Other forks draw the same random values as before: the hash roots of 17 random builders for Phase0 to Heze are unchanged.
  - Bug fixed: `SchemaDefinitionsPq` handed out Gloas's body builder, which built a Gloas body from the PQ schema. It now gives `BeaconBlockBodyBuilderPq`.
- **PQ fork choice (G):** `BeaconStateUtilPq`, `ForkChoiceUtilPq` and the protoarray's `ForkChoiceModelPq`.
  - A vote weighs the effective balance of its validator if the validator is in the unslashed core of the justified state's current epoch (`get_fork_choice_indices`), and nothing otherwise.
  - Proposer boost and the re-org thresholds come from the unslashed core's stake (`calculate_committee_fraction`), and `is_head_weak` adds the equivocating weight of the core only. Checked against the spec on a crafted state.
  - PTC votes: `PTC_SIZE_PQ` per block, with timeliness and data-availability thresholds of half of it. PQ blocks carry no votes, and a PTC message from the wire is checked with the validator's XMSS key.
  - `should_extend_payload` lets the PTC overrule a proposer that built on the empty payload only by a margin (`has_payload_vote_margin`): votes in favor minus votes against must exceed `PROPOSER_SCORE_BOOST` percent of `PTC_SIZE_PQ`, 3 of 8 on minimal and 12 of 32 on mainnet.
  - PQ attestations reach fork choice through the existing paths: `AttestationUtilPq` verifies their XMSS signatures and gives the indexed attestations of blocks. Until H1, a `SingleAttestation` from gossip took Electra's path, which checks a BLS signature.
  - Bug fixed: `AnchorPoint.fromGenesisState` gave the genesis block an empty BLS signature, which the PQ schema refuses, so a PQ node could not start from its genesis state. Genesis and anchor blocks now take the empty signature of their schema's kind.
  - Vectors: 91 of the 93 minimal `fork_choice` cases outside `upgrade` pass. The other two need Gloas's early-equivocation check in `should_apply_proposer_boost`, which Teku lacks on Gloas too (issue 10608):
    - `should_apply_proposer_boost_withheld` is skipped for every fork;
    - `reorg/include_votes_another_empty_chain_with_enough_ffg_votes_previous_epoch` is a known failure. Its Gloas case is excluded for the same reason, and the spec with only that check removed picks Teku's head at the step where Teku differs.
  - The 6 `upgrade` cases wait for phase U. `payload_boost`, PQ's own suite, passes all 9 cases.
  - After G4, every PQ vector Teku runs passed: 8,057 tests, 0 failures. The 1,240 skipped were networking (236), fast confirmation (153), fork (38), the 8 fork choice cases above and transition (7), the 792 `ssz_static` cases of types Teku never runs, and the 6 stateless `attesting_set_update` cases.
- **Attestations without aggregation (H):** `AttestationUtilPq`, `BeaconStateUtilPq`, `AttestationStateSelector` and `SingleAttestationPoolPq`.
  - Gossip: every single attestation goes to the one subnet (`ATTESTATION_SUBNET_COUNT_PQ`). Its committee comes from the attested block's chain, processed to the target epoch (the rule of spec v1.7.4; before, it came from the head state), and a target before the attested block's previous epoch is ignored. The attester must be in the committee, and its XMSS signature must verify; the attestation then takes the form of an attestation of one attester, with its one signature.
  - The pool keeps the first single attestation of each attester for each data, grouped by data in order of first arrival, while the target is the current or previous epoch. An attestation from a re-orged block goes back in as the singles of its attesters. It never aggregates: `createAggregateFor` gives nothing, and a PQ-genesis node builds it instead of `AggregatingAttestationPoolV2`. It holds at most 4 × `ATTESTING_SET_LIMIT` singles, about 124 MB of signatures on mainnet.
  - Blocks get `compute_block_attestations` (with `is_valid_single_attestation_for_block`, `group_single_attestations` and `compute_attestation_from_group`) from the singles that earn their attester a flag it lacks, in the block's state or from an attestation placed earlier in the block. The previous slot comes first, then the slots still timely for the source flag, then the rest, previous-epoch targets first; within a slot, data with more attesters first. Each single's committee and signature are checked again against the block's state, so a single from another branch is left out.
  - Tests: the spec's five `test_block_attestations` cases, with lower limits where the spec uses 1,024 validators; the pool's grouping, pruning, size cap, flag rule, priority order and re-org split; each gossip rule that ships no vectors.
  - Vectors: 28 of the 32 `gossip_beacon_attestation` cases pass. 3 ship no data (they check the spec's own functions, and unit tests check the same rules) and `ignore_payload_pending_el_validation` is skipped for every fork (issue 11153).
  - After H3, every PQ vector Teku runs passed: 8,085 tests, 0 failures, with 1,212 skipped (networking 208).
- **Block production (I):** `BlockOperationSelectorFactory`, `AttestationUtilPq.splitAttesterSlashing`, `AttesterSlashingValidator`.
  - A PQ body takes the slot's VRF proof as its RANDAO reveal, from the block production context; the validator API carries it in K2. The body builder says which fields its fork has, so a PQ body gets no eth1 data, deposits, exits, BLS changes, payload attestations or sync aggregate.
  - Attester slashings come first. Each pooled slashing keeps the shared indices that are still slashable and not slashed earlier in the block, split into slashings of at most half `MAX_ATTESTER_SLASHING_SIGNATURES_PER_BLOCK` indices: each index carries its own signature, so any subset is a valid slashing. Attestations fill what the slashings leave of the block's signature budget.
  - A self-built bid carries the empty signature of its kind (`SignedExecutionPayloadBidSchema.createSelfBuilt`, `hasSelfBuildSignature`): all-zero XMSS on PQ, the BLS point at infinity before.
  - The pool leaves out, for the block of its own slot, a vote with a non-zero data index, which Gloas's flag rule refuses, instead of failing the block.
  - Gossip: the attester slashing topic rejects a slashing whose attestations hold more indices together than `MAX_ATTESTER_SLASHING_SIGNATURES_PER_BLOCK`, before the check for indices already seen. Proposer slashings decode with the fork's schema (`SchemaDefinitions.getProposerSlashingSchema`). Bug fixed: the topic decoded with phase0's schema of BLS-signed headers, so a PQ node could not read a proposer slashing from gossip.
  - Tests: a produced block within lowered limits holds a split slashing and the attestations that fit, and passes the state transition; the spec's attester slashing gossip cases, with real keys; the split rule.
  - Vectors: all 12 `gossip_attester_slashing` and 9 `gossip_proposer_slashing` cases pass.
  - Every PQ vector Teku runs passes: 8,106 tests, 0 failures. The 1,191 skipped are networking (187), fast confirmation (153), fork (38), the 8 fork choice cases above and transition (7), the 792 `ssz_static` cases of types Teku never runs, and the 6 stateless `attesting_set_update` cases.
- **Keys and signing (J):** `XmssLeafCounter`, `LocalXmssLeafCounters`, `LocalXmssSigner`, `SlashingProtectedXmssSigner`, `PqDerivedKeys`, `PqKeyFactory`.
  - Leaves: one counter per XMSS key, in `<key>.xmss-leaf-counter` beside the slashing protection files, holding `next_leaf_index: N`. A new counter starts one past the first leaf of the key's range, which signs the EIP-8483 proof of possession (leaf 1 for a full key), or further once the key can have signed (V15). The file is written and synced before the signature is made: a failed write gives no leaf. Signing stops past the range's last leaf, and at 2^32.
  - Signing: blocks, attestations, PTC messages, proposer preferences and envelopes, each over the 40-byte padded signing root with the spec's domain, at a new leaf. Blocks and attestations pass Teku's slashing protection first.
  - Slashing protection stays keyed by the validator's BLS key, not by the XMSS key as plan 5.11 had it: the EIP-3076 export and the repair tool read every file name in the slashing protection directory as a BLS key, and a devnet XMSS key comes from exactly one BLS key.
  - Devnet keys (decision e): the XMSS seed is `sha256("leanxmss-seed" ‖ sk)` and the VRF seed `sha256("vrf-seed" ‖ sk)`, checked against #11702's vector. Teku's devnet keys cover XMSS leaves [0, 2^16), about 1 s to build, and VRF slots [0, 2^20), 0.25 s (`PqDerivedKeys`). A pruned key's public key and a pruned tree's root depend on the range, so the genesis Teku writes for M must use the same ranges.
  - Loading: on a network with PQ, the validator client derives the PQ seeds of each local or interop key, loads its XMSS key from a cache under the validator data directory's `pq-keys` (rebuilt when it holds another key or range; on a first start, an ERC-8519 keystore's key comes from the network's published caches if `--xmss-cache-url` is set), and loads its VRF tree from a cache beside it (`<BLS key>.vrf-cache`, derived again when it holds another seed or slots). Keys added through the key manager API get no PQ keys yet.
  - Indices: validators the BLS lookup does not find are looked up by XMSS key (`getValidatorIndicesByXmssKey`), from the head state. Bug fixed: a lookup by BLS key threw on a PQ state, whose validators have no BLS key; it now finds nothing. The remote validator API does not serve the XMSS lookup.
  - J4: the XMSS cache reloads and refuses another key's cache. A devnet whose genesis eth-beacon-genesis writes publishes a cache of every key, which Teku loads with `--xmss-cache-url` (#12006). For a genesis Teku writes there are none to fetch.
  - Risk: two pruned keys of one seed share the one-time keys of the leaves both cover. A validator only signs once its XMSS key is found in the state, so a key built over another range never signs.
  - Tests: the spec's `test_xmss_leaf_counter` cases; a restart never reuses a leaf; a failed write gives no leaf; 200 concurrent takes are distinct; each signed message verifies with the spec's checks (the block passes the state transition). After J5: spec 2,977 tests, validator client 821, beacon validator 411, 0 failures.
- **Validator duties (K):** `DutyPublicKeys`, `PqDutyKeys`, `AttestationProductionDuty`, `BlockProductionDuty`, `BlockContainerSignerPq`, `ExecutionPayloadDuty`, `PayloadAttestationProductionDuty`, `ProposerPreferencesPublisher`.
  - Duties: a PQ state holds no BLS keys, so the beacon node's attester, proposer and PTC duties of a PQ validator name its XMSS key in 48 bytes, `XMSS_DEPOSIT_PREFIX` and the key (an all-zero key until issue 12078), and the validator client finds its own PQ validators by the duty's index. Bug fixed: the duty builders read each validator's BLS key from the state, which threw on a PQ state. Attester duties come from the epoch's attesting set, so a validator outside it has none.
  - Attesting: a `SingleAttestation` signed with XMSS. No aggregation duty, selection proof or committee subscription.
  - Proposing: the validator client computes the slot's VRF proof from its VRF tree and asks for a block with `createUnsignedPqBlock`, which only the in-process beacon node serves. It signs the block, and the envelope of a self-built payload, with XMSS. A slot outside the VRF tree's range fails the duty.
  - PTC messages and proposer preferences are signed with XMSS.
  - Off on PQ: sync committee duties (PQ has no sync committee util), aggregation, signed voluntary exits (the key manager API refuses them: a PQ validator exits with an execution layer request), and external signers (the validator client fails at startup).
  - Tests: attester duties only for each epoch's attesting set, on committees the spec computes; proposer and PTC duties by index; duties renamed only for owned PQ validators; each duty's message carries the XMSS signature its signer gave, and the BLS signer is never asked; the VRF proof sent verifies against the tree's root. After K4: spec 2,977 tests, beacon validator 416, validator client 839, remote 320, 0 failures.
- **Networking (L):** `GossipForkSubscriptionsPq`, `MetadataMessagePq`, `GossipValidationHelper`, `BlockGossipValidator`, `HistoricalBatchFetcher`, `AttestationStateSelector`.
  - Topics: `beacon_block`, `beacon_attestation_0`, `proposer_slashing`, `attester_slashing`, `data_column_sidecar`, `execution_payload`, `payload_attestation_message`, `execution_payload_bid` and `proposer_preferences`, plus the execution proof topic when it is on. No aggregate, sync committee, BLS change, voluntary exit or light client topics: publishing to them does nothing. A PQ-genesis node subscribes to its one attestation subnet for good, and `MiscHelpersPq` gives subnet 0 to the node-based subscriber too. Gossip scoring gives that subnet the whole attestation weight and rate, not 1/64 of it.
  - `MetaData` v4 (`seq_number`, `attnets` with bit 0 only, `custody_group_count`) at `/eth2/beacon_chain/req/metadata/4/`. No sync committee subnet goes into the ENR, so it has no `syncnets`.
  - XMSS on gossip: the block's proposer, envelope, bid and proposer preferences signatures. A block over the signature limits is rejected (`has_valid_signature_counts`) before its parent is looked up. Bugs fixed: these checks read BLS keys, which throw on a PQ state, so a node could not publish its own PQ blocks; a bid's builder exit check read the BLS key of a PQ builder and Gloas's execution requests. It now matches the exit request's XMSS key (`request.pubkey[12:]`).
  - Backfill checks each PQ block's XMSS signature at once, about 12 µs each, instead of batching BLS. Teku does not check backfilled envelope signatures on Gloas either, so `verify_backfilled_execution_payload_envelope_signature` needs nothing.
  - Bug fixed (since H1): fork choice took its attestation state from the gossip rule, the head state processed to the target epoch. A PQ committee depends on its branch's attesting set, so a vote on another branch was checked against the head branch's committee. Fork choice now reads the target checkpoint's state, as `validate_on_attestation` does. `fork_choice/get_head/filtered_block_tree` caught it; this page said every PQ vector passed after H3 and I, but that case had failed since H1.
  - Vectors: all 12 networking suites run. Pass: 32 `gossip_beacon_block`, 29 `gossip_execution_payload_envelope`, 13 `gossip_payload_attestation_message`, 25 `gossip_proposer_preferences`, 12 `gossip_data_column_sidecar`, 11 `get_custody_groups`, 5 `compute_columns_for_custody_group`, and the 49 attestation and slashing cases of H and I. 48 of 49 `gossip_execution_payload_bid` pass: `valid_on_head_parent_proposer_equivocation` is a known failure, since Teku's `is_bid_compatible_with_head` lacks the proposer-equivocation case on Gloas too (issue 10608). The 7 `gossip_partial_data_column_sidecar` cases are skipped for every fork (issue 10578).
  - Every PQ vector Teku runs passes: 8,281 tests, 0 failures. The 1,016 skipped are fast confirmation (153), fork (38), the 8 fork choice cases above, networking (12: the 4 attestation cases of H, the bid case and the 7 partial column cases), transition (7), the 792 `ssz_static` cases of types Teku never runs, and the 6 stateless `attesting_set_update` cases. The Gloas `fork_choice` and networking release vectors still pass (774 tests).
  - Tests: the topic set and what is not published; subnet 0 for every node; `MetaData` v4's encoding and protocol; each XMSS gossip check, with real keys; the signature limits; a backfilled block signed with another key fails its batch; fork choice's state for a vote on another branch. After L5: spec 2,982 tests, statetransition 3,490, networking 1,168, sync 471, beacon chain 98, p2p 384, 0 failures.
- **One node, then two (M):** `TekuConfiguration`, `WeakSubjectivityInitializer`, `ValidatorClientService`, `BeaconChainController`, `GenesisStateBuilder`, the Beacon API.
  - M1 refuses at startup what a PQ network does not support: `PQ_FORK_EPOCH` other than 0 (the upgrade is phase U), fast confirmation, and a validator client outside the beacon node's process. It refused checkpoint sync and an initial state other than genesis too, until O5 (below).
  - M2 starts only PQ's services. A PQ node serves no light clients, even with the light client server on (the default); does not run the sync committee pools on slots; does not follow eth1 deposits; and refuses voluntary exits and BLS changes from its pools (`DisabledOperationPool`), over the Beacon API too. Found by running one node to finality: the light client server and the deposit provider threw on the first finalized checkpoint.
  - Interop and `teku genesis mock` build a PQ genesis (`GenesisStateBuilderPq`) when the genesis milestone is PQ. Each validator gets the XMSS key and VRF root Teku's validator client derives from its interop BLS secret key, or since 2026-12-15 from an ERC-8517 mnemonic, over the devnet's ranges, so an interop node signs for the validators the genesis holds.
  - M3: `PqSingleNodeTest` runs one node with 64 validators, real XMSS, minimal preset: it finalizes epoch 2 by epoch 4, and after a restart every validator signs on from its stored leaf counter and the chain justifies again. A node runs as a process of its own (`PqNodeProcess`): two nodes cannot start in one JVM, as each registers the JVM metrics in Prometheus's global registry.
  - M4: `PqTwoNodesTest` runs two nodes with 32 validators each. Neither can justify alone, so finality on the same root shows they take each other's blocks, payloads and XMSS-signed attestations over gossip. Both tests took about 6 minutes, side by side, at minimal's 6-second slots and with keys over the network's ranges. Since 2026-12-21 their nodes run 2-second slots (a minimal config with `SLOT_DURATION_MS: 2000`) and build their keys over XMSS leaves 0:1023 and VRF slots 0:4095, which the interop genesis registers. Their genesis delays drop to 20 s, since the keys build in under a second. `PqSingleNodeTest` takes 122 s (from 338) and `PqTwoNodesTest` 100 s (from 258), 2m11s side by side.
  - M5: the Beacon API's validator JSON (`StateValidator`) carries a PQ validator's XMSS `pubkey` and its `vrf_root`, as the spec's container does, and validator ids take XMSS keys. On a PQ network, block headers carry the XMSS signature, proposer slashings are of XMSS-signed headers, and a block's attestations carry their XMSS signatures. The validator client finds its PQ validators' status by XMSS key, so its "no index" warnings stop once they are in the state.
  - OpenAPI: the PQ envelope, blinded envelope and envelope contents took Gloas's names with other fields, which broke the swagger document; they are now `...Pq`. The OpenAPI snapshots gain the 27 PQ types, missing since D9.
  - Probing a live two-node network's Beacon API found five more, now fixed: block rewards threw on a block without a sync aggregate; sync committee rewards threw instead of a 400; the payload attestation pool tried to aggregate XMSS-signed PTC messages (PQ blocks carry none, so it gives none); the bid, PTC message and preferences events named Gloas whatever the fork (Heze's too); attestation rewards read Altair's weights and divisor and named validators by BLS key. Blocks, headers, states, validators, committees, duties, pools and events serve PQ JSON; block production over REST answers 400, as only the in-process validator client gives a VRF proof.
  - M6: [pq-devnet-runbook.md](pq-devnet-runbook.md) says how to run one node, two nodes, and nodes from a genesis Teku writes (`teku genesis mock` with a config file whose forks are all at epoch 0).
  - Kurtosis: two Teku nodes with 32 validators each finalize under Kurtosis, from `ethpandaops/ethereum-package`'s `pq` branch with a patch kept here, in [kurtosis/](kurtosis/), and not upstream. A Teku image writes the `pq-orbit` genesis in place of the package's, which is upstream `pq`'s. The nodes have no execution client: each runs Teku's execution layer stub. Two runs finalized epoch 2 about 3 minutes after genesis, the nodes having found each other by discovery.
- **leanXMSS (`infrastructure/xmss`):**
  - Keys are 40 bytes and signatures 2,264 (36 and 1,894 before 0.24). Messages must be 40 bytes, the spec's padded signing roots.
  - Signing works over a pruned leaf range, `0` to `2^n − 1`, and signatures verify at any leaf.
  - Signing-key caches save and reload.
  - Checked against the spec's `xmss_kat.json` and against a pruned key built the way the spec's test helpers build theirs.
- **VRF (`infrastructure/xmss`):**
  - Trees are depth 32 over SHAKE256, with 40-byte nodes and 33-part proofs; tree caches save and reload.
  - The library's tree is the spec's (checked with lean-pq, whose trees eth-xmss-vrf's equal):
    - secrets and low siblings equal `compute_vrf_secret` and `compute_vrf_node`;
    - its proofs pass the spec's `is_valid_vrf_proof`;
    - one full tree's root agrees three ways: the spec's rules, lean-pq natively, and Teku's `VrfTree`. The Teku check is an opt-in test: `TEKU_XMSS_FULL_VRF_TREE=true`, about 16 minutes.
- **SHAKE256:** `Hash.shake256(input, outputLength)` in `infrastructure/crypto`, checked against the spec's `shake256`.
- **ERC-8517:** XMSS and VRF seeds derived from a mnemonic (`infrastructure/bls-keystore/.../pq/`).

**Measured** (lean-pq 0.24.0-beta.1, this machine, one thread, measured on `pq-fast` in S1; 0.23.0-beta.3's figures in brackets)

| Operation | Cost |
|---|---|
| XMSS key build | 49,000 leaves/s (60,600): 21.4 s for 2^20 leaves (17 s), about 24 h for a full key (20 h) |
| XMSS sign / verify | 26.7 ms (25) / 14.3 µs (12) |
| XMSS cache of 2^20 leaves | 20,488 bytes (18 KB), loads in 1.6 ms (under 1 ms) |
| Full VRF tree | 1,040 s, about 17 min (16 min) |
| VRF proof / verify | 0.28 ms from a tree pruned to 2^20 slots / 0.0072 ms (0.006) |

**Open decisions** (defaults in plan section 0)

| # | Question | Default |
|---|---|---|
| a | Milestone name | `PQ` |
| b | How the first devnet starts | PQ at genesis; the Heze upgrade later (phase U) |
| c | Heze catch-up (EIP-8015, EIP-8483) | Only for phase U, agreed with the Teku team. FOCIL is out of Heze here already (U3) |
| d | Genesis attesting sets | Agree with the other clients and the genesis tool |
| e | Devnet keys | ERC-8517 seeds over the network's XMSS leaves and VRF slots (`--xmss-leaves`, `--vrf-slots`; by default 0:65535 and 0:1048575, orb-devnet-0 now 0:1048575 and 0:1048575): from ERC-8519 keystores (`--validator-keys`), or from a mnemonic for interop validators (`--Xinterop-pq-mnemonic-file`). Other local keys still derive them from the BLS secret key |
| f | Fast confirmation | Refused on PQ in version 1 |
| g | Beacon API | Read-only PQ JSON only |

**Checked for later steps**

- **State diff engine (D6):** `infrastructure/state-diff` works on any schema, and `ProgressiveContainerDiffPropertyTest` already covers progressive containers with gaps. Nothing outside that module uses it yet, so PQ needs no change.
- **Readers of removed body fields (D8):** the block processors read the eth1 data, deposits and sync aggregate; F replaces them for PQ. Two other readers would throw on a PQ block:
  - `SyncCommitteeMetrics` (`services/beaconchain`) called `getSyncAggregate()`. F7 switched it to `getOptionalSyncAggregate()`.
  - `LightClientUtil` reads the sync aggregate. The light client is off on PQ (M2).
  - `OperationsReOrgManager` and `BlockImporter` read `getVoluntaryExits()`, which is empty on PQ, so they need nothing.
- **Block production (I):** `BlockOperationSelectorFactory` called builder setters that PQ's body builder refuses (eth1 data, deposits, exits, BLS changes, sync aggregate, payload attestations). I1 asks the builder which fields its fork has (`supportsVrfRandaoReveal`, `supportsEth1DataAndDeposits`, `supportsVoluntaryExits`).
- **PTC thresholds (G2):** `SpecConfigGloas`'s timeliness thresholds are half of `PTC_SIZE`. PQ's thresholds and margin live in `ForkChoiceModelPq`, not in `SpecConfigPq`: that config is also the Gloas milestone's config object, so overriding them there would change pre-upgrade blocks in phase U.
- **Fork choice across the upgrade (G → U):** three PQ fork-choice rules only matter on a network that upgrades from Heze.
  - `validate_on_attestation` refuses targets before `PQ_FORK_EPOCH`. Teku picks the fork choice util by the attestation's slot, so a pre-upgrade attestation would reach the Gloas util: U must refuse it by the store's time.
  - The margin applies to a Heze block's votes too once the store is past the upgrade, measured against that block's `PTC_SIZE` votes (`test_fork_choice_pre_upgrade_payload_vote_margin`). Teku picks the protoarray model by block slot, so a Heze block gets no margin today.
  - `get_checkpoint_state` advances a pre-upgrade checkpoint through the upgrade (U7).
- **Fast confirmation on PQ (G, decision f):** the spec changes the fast confirmation functions too (core-only scores, committees from ancestors). Teku has not changed them; fast confirmation is refused on PQ (M1) until O4.
- **Max effective balance (E2):** Electra's `isPartiallyWithdrawableValidator` hard-codes `MAX_EFFECTIVE_BALANCE_ELECTRA` for compounding credentials. PQ's maximum comes from bytes 1–2 of the credentials, so `PredicatesPq` overrides it as well as `get_max_effective_balance`.
- **What "active" means (E6, plan 5.6):** the plan had `ValidatorStatusFactoryPq` set "active" from the attesting sets. Registry updates read "active" as `is_active_validator` (ejections, the activation queue), so `ValidatorStatus` keeps that meaning and `ValidatorStatusPq` adds the place in the attesting sets. Eligibility, participation and the totals read the place.
- **Progressive totals (E6, G1):** `ProgressiveTotalBalancesAltair` counts every active validator. PQ keeps none, so `calculateBlockCheckpoints` builds the statuses on each call. G1 measures that cost for fork choice.
- **Flag weights (F, H, M):** PQ's weights are 15/26/15 with no sync reward. Epoch rewards and, since F3, the proposer's attestation reward read them from `MiscHelpersPq`. Since M5 the rewards API's `EpochAttestationRewardsCalculator` reads them too, with PQ's divisor (the previous epoch's attesting balance) and base reward; its ideal rewards are a core validator's, as an orbit validator's are scaled. PQ's pool orders by the flags a single earns, not by `RewardBasedAttestationSorter`, so the `attestation` vectors keep skipping the sorter check on PQ.
- **Rewards API outside PQ:** `EpochProcessorBellatrix` overrides only the two-argument `getRewardAndPenaltyDeltas`. The rewards API calls the three-argument one, which builds Altair's calculator with Altair's inactivity quotient. PQ overrides both. Not fixed here.
- **Key caches across forks (E7):** the validator index caches are shared by the states of every fork since a common ancestor, and a cache hit only checked the index was in range. PQ's XMSS cache now checks the key at a cached index and scans on a mismatch, since deposits look keys up in consensus. The BLS `ValidatorIndexCache` has the same shape upstream.
- **The switch came early (F1):** F7 was to switch `SpecLogicPq` to the PQ classes. Only PQ tests build a PQ spec, so F1 switched it and the vectors run the classes through the spec. F7 did the rest: no sync committee or light client util, the guarded readers, and whole blocks.
- **Vectors that schedule the fork later (F6):** four `parent_execution_payload` cases set `PQ_FORK_EPOCH: 1` so the parent's bid comes from before the upgrade, while the state is a PQ state at epoch 0. The spec's tests call the test fork's functions whatever the epoch, so the operations harness now takes the test's milestone, not the milestone of the state's slot. The 4,415 minimal and mainnet `operations` cases of phase0 to Gloas still pass.
- **XMSS outside block processing:** gossip verifies XMSS for single attestations since H1 and for blocks, envelopes, bids and proposer preferences since L3. `isValidIndexedAttestationAsync` verifies XMSS synchronously on PQ, about 12 µs for each attester.
- **Verified-signature cache (H1, plan 5.8):** not built. A verification takes about 12 µs, so a full mainnet block's 1,152 signatures take about 14 ms on one core, and block production checks the singles it packs once more. Worth building if M shows import or production time matters.
- **Inclusion record (H2, plan 5.8):** the plan had the pool keep a record of inclusion for the "earns a new flag" rule. The block's state already holds each attester's flags, so the pool reads those and keeps none; a single stays until its target is too old. The guide does not order the slots within its second and third groups; the pool takes the oldest first, as it is the first to lose the source flag.
- **Block production with attester slashings (H3 → I1):** `BlockOperationSelectorFactory` picked attestations before attester slashings and called the pool without them. Since I1 it picks the slashings first and passes them (`AggregatingAttestationPool.getAttestationsForBlock(state, forkChecker, attesterSlashings)`), which only the PQ pool uses.
- **Remote validator clients (K → M1):** `createUnsignedPqBlock` and the lookup by XMSS key are served in process only, and duties name XMSS keys in 48 bytes over REST. M1 refuses a remote validator client on a PQ network.
- **Attestations across the upgrade (H → U):** the gossip rule that ignores a target before `PQ_FORK_EPOCH` is not implemented, and a node picks its pool by its genesis milestone, so a network that upgrades to PQ keeps the aggregating pool. Neither matters for a PQ-genesis network.
- **Sync committee callers (F7 → K, L, M2):** with no util on PQ, `Spec.getSyncCommitteeUtilRequired` and `getLightClientUtilRequired` throw at a PQ slot. Their callers must skip PQ or not start on it. `ChainBuilder` builds PQ blocks without a sync aggregate since F8; only its opt-in sync committee helpers throw on PQ. Still to do: `ValidatorApiHandler`, `SyncCommitteeDutyLoader`, `LocalSigner`, `ExternalSigner` (K); `SignedContributionAndProofValidator`, `ValidatableSyncCommitteeMessage`, `SyncCommitteeContributionPool`, `SyncCommitteeMessagePool`, `SyncCommitteeStateUtils` (L). M2 keeps the light client server off on PQ, which also keeps `KvStoreDatabase`'s light client paths unreached.
- **Sanity vectors without signatures (F7):** `attester_slashings_of_one_validator_at_count_limit` carries stub signatures under `bls_setting: 2`, and the attester slashing check reads the config's verifier, not the one the harness passes. The sanity harness now builds its spec with signatures off for such vectors, as the fork choice harness does. The 1,352 minimal and mainnet `sanity` and `finality` cases of phase0 to Gloas still pass.
- **Devnet keys (F8, J, decision e):** the spec's test keys are XMSS keys pruned to 1,024 leaves around leaf 2^15, and placeholder VRF trees whose proofs cover slots below 2^16. A validator uses one leaf per signature (`get_next_xmss_leaf_index`), so a pruned key lasts about 1,000 attestations. A full VRF tree takes 16 minutes. J3 settles devnet keys on pruned keys and trees derived from the BLS key, with Teku's ranges (see J above).
- **What PQ test chains cannot do yet (F8):** `ChainBuilder` refuses a wrong-proposer block on PQ, since the test keys sign as the proposer. PQ test blocks carry no deposits, exits or requests. Test chains still sign every message at leaf 2^15; the J signer takes its leaves from a counter.
- **Spec type of `CONSOLIDATION_CHURN_LIMIT_QUOTIENT` (E5):** a `uint64` in the spec, an `int` in Teku. The PQ vectors set it to 2^40 to turn churn off, so Gloas's config now reads it as `UInt64`.

**Next**

1. Follow orb-devnet-0: what it needs lands here first, then reaches `pq-fast` as reviewed steps.
2. Review the yolo move to `eda0e51e`, U3, O1 and O8 into `pq-fast` steps (its plan, 3.6).
3. Phase U, the upgrade from Heze.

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
| `0154226fdc` | | Record phase G in the PQ fast status |
| `3d4cdb6e1f` | H1 | Validate single attestations on the one subnet |
| `abb7f2384e` | H2, H3 | Keep single attestations and pack PQ block attestations |
| `287dbfb2db` | | Record phase H in the PQ fast status |
| `51c6f348ae` | I1, I3 | Build PQ block bodies with self-built bids |
| `aa68eb0f14` | I2 | Bound PQ attester slashings on gossip and decode PQ proposer slashings |
| `f4d6f92350` | | Record phase I in the PQ fast status |
| `97096dfc2d` | J1 | Count XMSS leaves per key in synced files |
| `39e3761e90` | J2 | Sign PQ messages with XMSS at a new leaf each |
| `52a39d4988` | J3, J4 | Derive PQ validator keys from the BLS keys on PQ networks |
| `b17ddbc0a0` | J5 | Find PQ validators by their XMSS keys |
| `97ccfc2ad9` | | Record phase J in the PQ fast status |
| `a9e1b9e071` | K1 | Attest with XMSS on PQ and find PQ validators' duties by index |
| `f622af2ec6` | K2 | Propose PQ blocks with the VRF reveal and sign them with XMSS |
| `b949168a65` | K3 | Sign PQ payload attestations and proposer preferences with XMSS |
| `1b8112eac6` | K4 | Refuse PQ voluntary exits and external signers on PQ networks |
| `cc67dd0d04` | | Record phase K in the PQ fast status |
| `2391a8bb5c` | L1 | Gossip the PQ topics on one attestation subnet |
| `0638eab5e0` | L2 | Serve MetaData v4 without syncnets on PQ |
| `3e9eb2d886` | L3 | Check XMSS signatures of PQ blocks, envelopes, bids and preferences on gossip |
| `6bfbf48e4c` | L4 | Verify XMSS block signatures when backfilling PQ blocks |
| `357304ad99` | L5 | Validate PQ attestations in fork choice against the target checkpoint state |
| `a283f18b8b` | L5 | Run the PQ networking vectors |
| `96c068fe53` | L1 | Score PQ's one attestation subnet with the whole attestation weight |
| `72df8782a8` | | Record phase L in the PQ fast status |
| `6dd13723ac` | M1 | Refuse at startup what a PQ network does not support |
| `27b50a3798` | M2 | Start only PQ's services on a PQ network |
| `96cbd0f3b2` | M3 | Finalize with one PQ node from an interop genesis |
| `d6456f2d0c` | M4 | Keep two PQ nodes in consensus |
| `3f3ad9aa77` | M5 | Find PQ validators' status by XMSS key |
| `ddde2d6290` | M5 | Serve PQ validators, headers, slashings and attestations over the Beacon API |
| `aef5c32e89` | M5 | Answer the Beacon API's rewards, payload attestations and events on PQ |
| `8e1025c831` | M6 | Document running a PQ network, under Kurtosis too |
| `f5b8e13326` | | Merge branch 'master' into pq-fast-yolo (master `2e9ff22110`) |
| `dc25b7cae1` | S | Move pq-fast-yolo to pq-orbit eda0e51e and 160-bit leanXMSS |
| `27132492bc` | | Record the orb-devnet-0 move and the Prysm interop run |
| `99b9120252` | M4 | Record Teku and Lodestar finalizing together on orb-devnet-0 |
| `771df6b629` | O8 | Port the cl, cl-ptc and cl-attestation telemetry profiles from pq-devnet-2 |
| `815f388b45` | O8 | Fix the ported CL telemetry's client revision and subnet snapshots |
| `1a6fa96f47` | O8 | Add the orbit telemetry profile |
| `4c5df5172a` | O1 | Load ERC-8519 PQ keystores through --validator-keys |
| `38566d512b` | U3 | Default the FOCIL config values that eth-beacon-genesis leaves out |
| `b22ee6a064` | U3 | Remove FOCIL, which is declined for Hegota |
| `20abf3f027` | M4 | Shorten the interop run's slots on request, and record its run without FOCIL |
| `71bad0616a` | | Bring the plan copy up to pq-fast's and record the tested orb-devnet-0 branch |
| `79b7e5ced9` | O1 | Take the PQ key ranges from --xmss-leaves and --vrf-slots (#12004) |
| `797cb1e570` | J4 | Load PQ keys from the network's published caches (#12006, Paul Harris) |
| `070af925c0` | J4 | Cache each validator's VRF tree locally (#12007, Paul Harris) |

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
| H. Attestations without aggregation | H1–H3 | done |
| I. Block production | I1–I3 | done |
| J. Keys and signing | J1–J5 | done |
| K. Validator duties | K1–K4 | done |
| L. Networking | L1–L5 | done |
| M. One node, then two | M1–M6 | done |
| U. Live upgrade from Heze | U1–U10 | U3 done (FOCIL removed); the rest not started |
| O. Deferred | O1–O8 | O1 (ERC-8519 keystores), O5 (checkpoint sync) and O8 (telemetry) done; the rest not started |

</details>
