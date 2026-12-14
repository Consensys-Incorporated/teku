"""Turns the JMH JSON from compare-hash-profiles.sh into Markdown comparison tables."""

import json
import pathlib
import sys

PROFILES = ["legacy", "proto-sha256", "proto-keccak384"]


def load(path):
    if not path.exists():
        return {}
    results = {}
    for entry in json.loads(path.read_text()):
        bench = entry["benchmark"].rsplit(".", 1)[-1]
        params = ",".join(f"{k}={v}" for k, v in sorted((entry.get("params") or {}).items()))
        metric = entry["primaryMetric"]
        results[(bench, params)] = (metric["score"], metric["scoreError"], metric["scoreUnit"])
    return results


def fmt(score):
    return f"{score:,.3f}" if score < 100 else f"{score:,.1f}"


def delta(base, value):
    return f"{(value / base - 1) * 100:+.1f}%"


def main():
    out = pathlib.Path(sys.argv[1])
    runs = {name: load(out / f"{name}.json") for name in PROFILES}
    keys = sorted(set().union(*[r.keys() for r in runs.values()]))

    print("## SSZ workloads\n")
    print("Mean time per operation, ± the 99.9% confidence half-width. Deltas are against legacy.\n")
    print("| Benchmark | Params | Unit | legacy | proto-sha256 | Δ | proto-keccak384 | Δ |")
    print("|---|---|---|---:|---:|---:|---:|---:|")
    for key in keys:
        cells = [runs[name].get(key) for name in PROFILES]
        unit = next(c[2] for c in cells if c)
        row = [key[0], key[1], unit]
        base = cells[0][0] if cells[0] else None
        for i, cell in enumerate(cells):
            row.append(f"{fmt(cell[0])} ± {fmt(cell[1])}" if cell else "—")
            if i > 0:
                row.append(delta(base, cell[0]) if cell and base else "—")
        print("| " + " | ".join(row) + " |")

    node = load(out / "node-hash.json")
    if node:
        print("\n## One Merkle node (two child digests in, one digest out)\n")
        print("| Algorithm | ns/op | vs SHA-256/SUN |")
        print("|---|---:|---:|")
        base = node.get(("parentOfTwoChildren", "algorithm=SHA-256/SUN"))
        for (bench, params), (score, error, _) in sorted(node.items(), key=lambda kv: kv[1][0]):
            ratio = f"{score / base[0]:.2f}x" if base else "—"
            print(f"| {params.split('=', 1)[1]} | {fmt(score)} ± {fmt(error)} | {ratio} |")


if __name__ == "__main__":
    main()
