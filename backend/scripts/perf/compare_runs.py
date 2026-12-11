#!/usr/bin/env python3
"""
对比几轮 peak_load.py run 的结果 JSON，输出 Markdown 表（分阶段合计、按接口全程 / 指定阶段）。
用法：python3 -I backend/scripts/perf/compare_runs.py 基线=a.json 优化后=b.json [--stage S1]
"""
import argparse
import json


def load(spec):
    name, path = spec.split("=", 1)
    with open(path) as f:
        return name, json.load(f)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("runs", nargs="+")
    ap.add_argument("--stage", default="ALL", help="按接口对比用哪个阶段（S1..S4 / ALL）")
    a = ap.parse_args()
    runs = [load(s) for s in a.runs]
    names = [n for n, _ in runs]

    print("### 分阶段合计（吞吐 req/s，延迟 ms）\n")
    print("| 阶段 | 活跃门店 | " + " | ".join(f"{n} 吞吐 | {n} P50 | {n} P95 | {n} P99 | {n} 错误%" for n in names) + " |")
    print("|---|---|" + "---|" * (5 * len(names)))
    stages = [s["name"] for s in runs[0][1]["stages"]] + ["ALL"]
    active = {s["name"]: s["active_stores"] for s in runs[0][1]["stages"]}
    for st in stages:
        cells = []
        for _, r in runs:
            row = next((x for x in r["rows"] if x["stage"] == st and x["label"] == "【合计】"), None)
            cells.append("- | - | - | - | -" if row is None else
                         f"{row['rps']} | {row['p50']:.0f} | {row['p95']:.0f} | {row['p99']:.0f} | {row['error_rate']}")
        print(f"| {st} | {active.get(st, '全程')} | " + " | ".join(cells) + " |")

    print(f"\n### 按接口（阶段 {a.stage}；次数 / P50 / P95 / P99，ms）\n")
    print("| 接口 | " + " | ".join(f"{n} 次数 | {n} P50 | {n} P95 | {n} P99" for n in names) + " |")
    print("|---|" + "---|" * (4 * len(names)))
    labels = sorted({x["label"] for _, r in runs for x in r["rows"] if x["stage"] == a.stage and x["label"] != "【合计】"})
    for lab in labels + ["【合计】"]:
        cells = []
        for _, r in runs:
            row = next((x for x in r["rows"] if x["stage"] == a.stage and x["label"] == lab), None)
            cells.append("- | - | - | -" if row is None else
                         f"{row['count']} | {row['p50']:.0f} | {row['p95']:.0f} | {row['p99']:.0f}")
        print(f"| {lab} | " + " | ".join(cells) + " |")


if __name__ == "__main__":
    main()
