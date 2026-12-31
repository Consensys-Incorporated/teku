# Izar reference tests

The Izar (post-quantum) vectors ship in the consensus-spec-tests release since
v1.7.2, under fork `izar`, and run with the other forks:

```bash
./gradlew :eth-reference-tests:referenceTest --tests 'tech.pegasys.teku.reference.izar.*'
```

Narrow `--tests` to one suite, such as
`'tech.pegasys.teku.reference.izar.ssz_static*'`.

## Crypto library

The release vectors were generated with py-lean-pq 0.26. Teku uses eth-xmss-vrf,
whose leanXMSS keys and signatures and VRF proofs are byte for byte the same.
Teku's own test keys (`PqTestKeys`) are the vectors' keys: of height 10, over the
leaves 0 to 1023.

Tests whose `meta.yaml` has `bls_setting: 2` were generated with XMSS inactive:
their signatures are the spec's stub (`0x11` bytes) and must not be verified.

## What runs

Every Izar vector runs, with the executors of `PqVectors.TEST_TYPES` or the
common ones. Failures Teku has not fixed are entries of `ReferenceTestFinder`'s
ignore list, as for the other forks, each with its reason:

- three proposer-equivocation cases (issue 10608, as for Gloas and Heze);
- two `get_head` cases, one per preset, with a weak head despite an equivocation in
  the orbit (issue 10608 too);
- two `gossip_beacon_block` cases, one per preset, whose block is not on the
  finalized chain. Teku has already dropped its parent, so it ignores the block
  instead of rejecting it, which the spec allows. The other forks have the same
  entries;
- one `fast_confirmation` case that needs Izar's changes to the fast
  confirmation rule, which Teku has not implemented. Teku refuses the rule on an
  Izar network.

## Mainnet values

Teku's mainnet config and preset have the values of the Orbit measurements: a core
that grows from 4,096 to 19,456 validators and starts again. The release vectors
have the spec's fixed core, so `IzarReleaseConfig` gives the mainnet vectors of Izar
the spec's values back.

orb-devnet-2 follows consensus-specs v1.7.5. Until it is released, `refTestVersion`
is v1.7.4, whose Izar vectors have other rules and fail. Run local vectors
generated from the spec's `master` instead. To run vectors with the measurement
values, let `IzarReleaseConfig.overridesFor` return no values for that run.

## Local vectors

To run vectors generated from a consensus-specs checkout instead, generate them
with `--fork=izar` and point the run at the directory:

```bash
./gradlew :eth-reference-tests:referenceTest -Dteku.ref-test.root-dir=$VECTORS \
  --tests 'tech.pegasys.teku.reference.izar.*'
```

The next run without the property generates the test classes again from the
release archives.
