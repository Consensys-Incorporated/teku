# PQ reference tests

The consensus-spec-tests releases have no `pq` vectors. They are generated from
consensus-specs branch `pq-orbit` and run from a local directory.

## The pin

`src/referenceTest/resources/tech/pegasys/teku/reference/pq/pq-spec-commit` holds
the consensus-specs commit the PQ code follows. The vectors must come from that
commit: generation writes it to `<vectors>/consensus-specs-commit`, and every
`pq` test fails while that file is missing or names another commit.

## Generating the vectors

`make test reftests=true` needs `uv`. Without it, use a virtual environment and
call pytest directly. From an archive of the pinned commit:

```bash
COMMIT=$(cat eth-reference-tests/src/referenceTest/resources/tech/pegasys/teku/reference/pq/pq-spec-commit)
SPEC=/tmp/pq-spec
VECTORS=/tmp/pq-vectors
mkdir -p $SPEC $VECTORS
git -C <consensus-specs checkout> archive $COMMIT | tar -x -C $SPEC
python3 -m venv /tmp/pq-venv
/tmp/pq-venv/bin/pip install -e "$SPEC[test]" py-lean-pq==0.25.0
(cd $SPEC && /tmp/pq-venv/bin/python scripts/gen_xmss_pubkeys.py)
(cd $SPEC && /tmp/pq-venv/bin/python -m pysetup.generate_specs --all-forks)
(cd $SPEC && /tmp/pq-venv/bin/pytest -p no:cacheprovider -n logical --dist=worksteal \
  --fork=pq --preset=minimal --reftests --reftests-output=$VECTORS \
  tests/core/pyspec/eth_consensus_specs)
echo $COMMIT > $VECTORS/consensus-specs-commit
```

The pinned commit asks for py-lean-pq 0.24, whose keys put the root first; Teku
uses leanVM 0.25. Install 0.25 and regenerate the spec's test keys
(`xmss_pubkeys.bin`, about a minute) before generating, or every signed vector
fails.

Use `--preset=mainnet` for the mainnet vectors, into the same directory. Most
mainnet suites only repeat the minimal ones, so it is enough to generate
`tests/core/pyspec/eth_consensus_specs/test/phase0/ssz_static` for mainnet: 403
cases in under a minute. The spec skips mainnet `XMSSSignatures` as too slow, so
that type has minimal vectors only.

The vectors carry real leanXMSS signatures, made with test keys pruned to 1,024
leaves from leaf `2**15 - 2**9` on. The minimal vectors take about half an hour
with six workers and 416 MB. Tests whose `meta.yaml` has `bls_setting: 2` were generated with
XMSS inactive: their signatures are the spec's stub (`0x11` bytes) and must not
be verified.

## Running them

```bash
./gradlew :eth-reference-tests:referenceTest -Dteku.ref-test.root-dir=$VECTORS \
  --tests 'tech.pegasys.teku.reference.pq.*'
```

With `-Dteku.ref-test.root-dir`, the test classes are generated from the vectors
directory, one package per suite (`tech.pegasys.teku.reference.pq.ssz_static_validator`,
`...pq.operations_attestation`); narrow `--tests` to run one, such as
`'tech.pegasys.teku.reference.pq.ssz_static*'`. The next run without the property
generates them again from the release archives.

`PqVectors` decides what runs: a suite Teku does not implement yet is ignored, as
are the `ssz_static` types listed as pending (none since every PQ container
exists), and known failures are listed with a reason each. `PqVectorsCoverageTest` fails when a pending entry names no type of
the vectors or one that already has an executor.
