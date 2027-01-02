#!/usr/bin/env bash
# Runs the SSZ hash-profile benchmarks on three builds and prints a comparison table:
#
#   legacy           unmodified Teku (LEGACY_DIR), SHA-256 with Bytes32 roots
#   proto-sha256     this worktree, -Dteku.ssz.hash=sha256
#   proto-keccak384  this worktree, -Dteku.ssz.hash=keccak384
#
# MerkleNodeHashBenchmark does not depend on the profile, so it runs once, on this worktree.
#
# Usage: compare-hash-profiles.sh [OUT_DIR] [extra JMH options...]
#   LEGACY_DIR   Teku worktree at the baseline commit (default: ../teku-ssz-legacy next to this one)
#   QUICK=1      one warmup and three measurement iterations of 1 s, for a smoke run
#   COUNTS=a,b   override the list sizes (default: the benchmark's @Param values)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROTO_DIR="$(cd "$SCRIPT_DIR/../../../../.." && pwd)"
LEGACY_DIR="${LEGACY_DIR:-$(dirname "$PROTO_DIR")/teku-ssz-legacy}"
OUT_DIR="$(mkdir -p "${1:-$PROTO_DIR/build/ssz-hash-profile-bench}" && cd "${1:-$PROTO_DIR/build/ssz-hash-profile-bench}" && pwd)"
shift || true

JMH_SRC="infrastructure/ssz/src/jmh/java/tech/pegasys/teku/infrastructure/ssz/benchmarks"
JMH_OPTS=("$@")
if [[ "${QUICK:-0}" == "1" ]]; then
  JMH_OPTS+=(-wi 1 -i 3 -w 1s -r 1s)
fi
if [[ -n "${COUNTS:-}" ]]; then
  JMH_OPTS+=(-p "count=${COUNTS}")
fi

if [[ ! -d "$LEGACY_DIR/infrastructure/ssz" ]]; then
  echo "LEGACY_DIR=$LEGACY_DIR is not a Teku checkout" >&2
  exit 1
fi

# The benchmark source compiles against both trees: copy it into the legacy tree.
mkdir -p "$LEGACY_DIR/$JMH_SRC"
cp "$PROTO_DIR/$JMH_SRC"/*.java "$LEGACY_DIR/$JMH_SRC/"

run_jmh() {
  local dir="$1" name="$2" regex="$3"
  shift 3
  echo "=== $name ($dir)"
  (cd "$dir" && ./gradlew -q :infrastructure:ssz:jmh \
    --args="$regex ${JMH_OPTS[*]:-} $* -rf json -rff $OUT_DIR/$name.json") \
    > "$OUT_DIR/$name.log" 2>&1 || {
    echo "$name failed; see $OUT_DIR/$name.log" >&2
    exit 1
  }
}

run_jmh "$LEGACY_DIR" legacy 'SszHashProfileBenchmark'
run_jmh "$PROTO_DIR" proto-sha256 'SszHashProfileBenchmark' -jvmArgsAppend -Dteku.ssz.hash=sha256
run_jmh "$PROTO_DIR" proto-keccak384 'SszHashProfileBenchmark' -jvmArgsAppend -Dteku.ssz.hash=keccak384
run_jmh "$PROTO_DIR" node-hash 'MerkleNodeHashBenchmark'

python3 -I "$SCRIPT_DIR/compare_hash_profiles.py" "$OUT_DIR" | tee "$OUT_DIR/report.md"
