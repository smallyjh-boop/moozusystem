#!/usr/bin/env python3
"""
压测期间的 SQL 统计（不依赖 pg_stat_statements：它要改 shared_preload_libraries 并重启整个 PostgreSQL，
本机 PG 由多个并行任务共用，不能重启）。改用"只对压测库生效"的数据库级设置：
  - log_min_duration_statement：超过阈值（默认 100ms）的语句全部记日志；
  - log_min_duration_sample = 0 + log_statement_sample_rate：其余语句按比例抽样记日志（估算频次与耗时分布）；
  - session_preload_libraries = auto_explain：超过阈值（默认 200ms）的语句把执行计划写日志；
  - pg_stat_user_tables / pg_stat_user_indexes：顺序扫描、索引扫描计数（压测前 pg_stat_reset 清零，只清本库）。
子命令（须 root，可 su postgres）：
  enable  <库> [--rate 0.02] [--slow-ms 100] [--explain-ms 200]   打开上述设置并清零统计、记下日志起点；之后要重启后端让连接池重连
  report  <库> [--top 25] [--out 文件]                              解析起点之后的日志 + 表扫描统计，输出报告（Markdown）
  disable <库>                                                     恢复默认
日志：/var/log/postgresql/postgresql-16-main.log（log_line_prefix 含 用户@库，只取本库的行）。
"""
import argparse
import json
import os
import re
import subprocess
import sys

LOG = os.environ.get("PG_LOG", "/var/log/postgresql/postgresql-16-main.log")
MARK_DIR = os.environ.get("PG_STATS_MARK_DIR", "/tmp")


def psql(db, sql):
    out = subprocess.run(["su", "postgres", "-c", f"psql -d {db} -AtF '|' -v ON_ERROR_STOP=1"],
                         input=sql, capture_output=True, text=True, check=True).stdout
    return [line.split("|") for line in out.strip().splitlines() if line]


def mark_file(db):
    return os.path.join(MARK_DIR, f"pg_sql_stats_{db}.offset")


def enable(a):
    psql("postgres", f"""
ALTER DATABASE {a.db} SET log_min_duration_statement = '{a.slow_ms}ms';
ALTER DATABASE {a.db} SET log_min_duration_sample = '0';
ALTER DATABASE {a.db} SET log_statement_sample_rate = {a.rate};
ALTER DATABASE {a.db} SET session_preload_libraries = 'auto_explain';
ALTER DATABASE {a.db} SET auto_explain.log_min_duration = '{a.explain_ms}ms';
ALTER DATABASE {a.db} SET auto_explain.log_format = 'text';
""")
    psql(a.db, "SELECT pg_stat_reset();")
    with open(mark_file(a.db), "w") as f:
        json.dump({"offset": os.path.getsize(LOG), "rate": a.rate, "slow_ms": a.slow_ms}, f)
    print(f"已对 {a.db} 打开抽样日志（{a.rate}）/ 慢语句（>{a.slow_ms}ms）/ auto_explain（>{a.explain_ms}ms），"
          f"统计已清零；请重启后端使新连接生效")


def disable(a):
    psql("postgres", "\n".join(f"ALTER DATABASE {a.db} RESET {k};" for k in (
        "log_min_duration_statement", "log_min_duration_sample", "log_statement_sample_rate",
        "session_preload_libraries", '"auto_explain.log_min_duration"', '"auto_explain.log_format"')))
    print(f"已恢复 {a.db} 的日志设置")


HEAD = re.compile(r"^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d+ \S+ \[\d+\] (\S*)@(\S*) (\w+):\s+(.*)$")
DUR = re.compile(r"^duration: ([\d.]+) ms\s+(?:(execute|statement|parse|bind)[^:]*:\s*(.*)|plan:)?", re.S)


def normalize(sql):
    s = re.sub(r"'(?:[^']|'')*'", "?", sql)
    s = re.sub(r"\$\d+", "?", s)
    s = re.sub(r"\b\d+(\.\d+)?\b", "?", s)
    s = re.sub(r"\s+", " ", s).strip()
    s = re.sub(r"\((\s*\?\s*,)+\s*\?\s*\)", "(?,...)", s)
    return s


def parse_log(db, offset):
    """返回 [(kind, ms, text)]：kind = execute / plan"""
    entries, cur = [], None
    with open(LOG, "rb") as f:
        f.seek(offset)
        for raw in f:
            line = raw.decode("utf-8", "replace").rstrip("\n")
            m = HEAD.match(line)
            if m:
                if cur:
                    entries.append(cur)
                cur = None
                if m.group(2) != db or m.group(3) != "LOG":
                    continue
                d = DUR.match(m.group(4))
                if not d:
                    continue
                if m.group(4).find("plan:") >= 0 and not d.group(2):
                    cur = ["plan", float(d.group(1)), ""]
                elif d.group(2) in ("execute", "statement"):
                    cur = ["execute", float(d.group(1)), d.group(3) or ""]
            elif cur is not None and (line.startswith("\t") or line.startswith(" ")):
                cur[2] += "\n" + line.strip("\t")
        if cur:
            entries.append(cur)
    return entries


def report(a):
    meta = json.load(open(mark_file(a.db)))
    rate, slow = meta["rate"], meta["slow_ms"]
    entries = parse_log(a.db, meta["offset"])
    agg, plans = {}, []
    for kind, ms, text in entries:
        if kind == "plan":
            plans.append((ms, text))
            continue
        k = normalize(text)
        g = agg.setdefault(k, {"n_sampled": 0, "ms_sampled": 0.0, "n_slow": 0, "ms_slow": 0.0, "max": 0.0})
        if ms >= slow:
            g["n_slow"] += 1
            g["ms_slow"] += ms
        else:
            g["n_sampled"] += 1
            g["ms_sampled"] += ms
        g["max"] = max(g["max"], ms)
    for g in agg.values():
        g["est_calls"] = g["n_sampled"] / rate + g["n_slow"]
        g["est_total_ms"] = g["ms_sampled"] / rate + g["ms_slow"]
        g["mean_ms"] = g["est_total_ms"] / g["est_calls"] if g["est_calls"] else 0
    out = [f"# SQL 统计：{a.db}（抽样率 {rate}，慢语句阈值 {slow}ms，日志条目 {len(entries)}）\n"]
    total = sum(g["est_total_ms"] for g in agg.values()) or 1
    calls = sum(g["est_calls"] for g in agg.values())
    rls = sum(g["est_calls"] for k, g in agg.items() if k.startswith("SELECT set_config("))
    out.append(f"估算语句总数 {calls:.0f}（其中行级安全 set_config {rls:.0f}，占 {rls / max(calls, 1):.0%}），"
               f"估算数据库执行总耗时 {total / 1000:.0f}s（不含网络往返）\n")

    def table(title, items):
        out.append(f"\n## {title}\n\n| # | 估算次数 | 估算总耗时 s | 占比 | 平均 ms | 最大 ms | 慢(≥{slow}ms)次数 | SQL |\n|---|---|---|---|---|---|---|---|")
        for i, (k, g) in enumerate(items, 1):
            sql = re.sub(r"^SELECT ((?:[\w.]+, ){3,}[\w.]+) FROM", "SELECT … FROM", k)[:300].replace("|", "\\|")
            out.append(f"| {i} | {g['est_calls']:.0f} | {g['est_total_ms'] / 1000:.1f} | {g['est_total_ms'] / total:.1%} | "
                       f"{g['mean_ms']:.2f} | {g['max']:.0f} | {g['n_slow']} | `{sql}` |")

    table("按估算总耗时", sorted(agg.items(), key=lambda kv: -kv[1]["est_total_ms"])[:a.top])
    table("按估算次数", sorted(agg.items(), key=lambda kv: -kv[1]["est_calls"])[:a.top])
    table("按单次平均耗时（估算次数 ≥ 20）", sorted(((k, g) for k, g in agg.items() if g["est_calls"] >= 20),
                                          key=lambda kv: -kv[1]["mean_ms"])[:a.top])
    rows = psql(a.db, """SELECT relname, seq_scan, seq_tup_read, coalesce(idx_scan,0), n_live_tup,
        CASE WHEN seq_scan > 0 THEN seq_tup_read / seq_scan ELSE 0 END
        FROM pg_stat_user_tables WHERE seq_scan > 0 ORDER BY seq_tup_read DESC LIMIT 30""")
    out.append("\n## 顺序扫描最多的表（按读取行数）\n\n| 表 | 顺序扫描次数 | 顺序读取行数 | 索引扫描次数 | 活跃行数（统计清零后） | 每次顺序扫描平均行数 |\n|---|---|---|---|---|---|")
    out.extend(f"| {r[0]} | {r[1]} | {r[2]} | {r[3]} | {r[4]} | {r[5]} |" for r in rows)
    rows = psql(a.db, """SELECT c.relname, c.reltuples::bigint, pg_size_pretty(pg_total_relation_size(c.oid))
        FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'public' AND c.relkind = 'r' ORDER BY c.reltuples DESC LIMIT 20""")
    out.append("\n## 数据量最大的表\n\n| 表 | 行数（估算） | 含索引大小 |\n|---|---|---|")
    out.extend(f"| {r[0]} | {r[1]} | {r[2]} |" for r in rows)
    out.append(f"\n## 慢语句执行计划（auto_explain，共 {len(plans)} 条，按耗时取前 {min(len(plans), a.top)}）\n")
    for ms, text in sorted(plans, key=lambda p: -p[0])[:a.top]:
        out.append(f"\n### {ms:.0f} ms\n\n```\n{text.strip()[:4000]}\n```")
    doc = "\n".join(out)
    if a.out:
        with open(a.out, "w") as f:
            f.write(doc)
        print(f"报告写入 {a.out}")
    else:
        print(doc)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["enable", "report", "disable"])
    ap.add_argument("db")
    ap.add_argument("--rate", type=float, default=0.02)
    ap.add_argument("--slow-ms", type=int, default=100)
    ap.add_argument("--explain-ms", type=int, default=200)
    ap.add_argument("--top", type=int, default=25)
    ap.add_argument("--out")
    a = ap.parse_args()
    {"enable": enable, "report": report, "disable": disable}[a.cmd](a)


if __name__ == "__main__":
    sys.exit(main())
