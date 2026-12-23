# Izar reference tests

The Izar (post-quantum) vectors ship in the consensus-spec-tests release since
v1.7.2, under fork `izar`, and run with the other forks:

```bash
./gradlew :eth-reference-tests:referenceTest --tests 'tech.pegasys.teku.reference.izar.*'
```

Narrow `--tests` to one suite, such as
`'tech.pegasys.teku.reference.izar.ssz_static*'`.

## leanVM

The release vectors were generated with py-lean-pq 0.26 (leanVM protocol 13).
Teku and orb-devnet-1 use leanVM 0.25 (protocol 12). XMSS signatures and VRF
proofs verify across the two versions, and Izar uses no leanVM aggregates, so
every signed vector passes. Only the test keys differ: the vectors' keys are
0.26 keys of height 10, and Teku's own test keys (`PqTestKeys`) are 0.25 keys.

Tests whose `meta.yaml` has `bls_setting: 2` were generated with XMSS inactive:
their signatures are the spec's stub (`0x11` bytes) and must not be verified.

## What runs

Every Izar vector runs, with the executors of `PqVectors.TEST_TYPES` or the
common ones. Failures Teku has not fixed are entries of `ReferenceTestFinder`'s
ignore list, as for the other forks, each with its reason:

- three proposer-equivocation cases (issue 10608, as for Gloas and Heze);
- one `fast_confirmation` case that needs Izar's changes to the fast
  confirmation rule, which Teku has not implemented. Teku refuses the rule on an
  Izar network.

## Local vectors

To run vectors generated from a consensus-specs checkout instead, generate them
with `--fork=izar` and point the run at the directory:

```bash
./gradlew :eth-reference-tests:referenceTest -Dteku.ref-test.root-dir=$VECTORS \
  --tests 'tech.pegasys.teku.reference.izar.*'
```

The next run without the property generates the test classes again from the
release archives.
