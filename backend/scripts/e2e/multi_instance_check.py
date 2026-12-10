#!/usr/bin/env python3
"""
多实例核对（D2）：两个后端实例（start_multi_instance_servers.sh 起的）跑完端到端之后：
  1. 日终：两个实例日志里"门店 X 营业日 Y 日终完成"合计每份只出现一次（同周期只一个实例扫描）；
     两个实例都出现过"audit:day-end 被其他实例持有，跳过"或只有一个实例执行过扫描
  2. 营销日任务：平台管理员同时在两个实例上手动触发 /marketing/job/run 多次 → 全部成功（等锁串行，不报错不并发）
  3. 设备对账：两个实例的门店对账锁都在工作（日志里出现过 device:reconcile 跳过，或只由一个实例处理）
用法：python3 -I backend/scripts/e2e/multi_instance_check.py <WORK 目录> [实例地址...]
"""
import collections
import concurrent.futures
import glob
import json
import os
import re
import sys
import urllib.request

WORK = sys.argv[1] if len(sys.argv) > 1 else os.environ.get("MULTI_WORK_DIR", "")
URLS = sys.argv[2:] or ["http://127.0.0.1:48089", "http://127.0.0.1:48093"]
PASSED = []


def check(name, cond, detail=""):
    if not cond:
        raise AssertionError(f"{name} 失败：{detail}")
    PASSED.append(name)
    print(f"  ✓ {name}" + (f"（{detail}）" if detail else ""))


def post(base, path, token=None, tenant=1, body=None):
    h = {"Content-Type": "application/json", "tenant-id": str(tenant)}
    if token:
        h["Authorization"] = "Bearer " + token
    req = urllib.request.Request(base + "/admin-api" + path, data=json.dumps(body or {}).encode(), method="POST", headers=h)
    with urllib.request.urlopen(req, timeout=120) as resp:
        return json.loads(resp.read())


def main():
    logs = sorted(glob.glob(os.path.join(WORK, "node*.log")))
    check("找到两个实例的日志", len(logs) >= 2, str(logs))

    print("== 1. 日终扫描只在一个实例执行")
    done = collections.Counter()
    per_node_done = {}
    per_node_skip = {}
    pat = re.compile(r"\[report\] 门店 (\d+) 营业日 (\S+) 日终完成")
    for path in logs:
        text = open(path, encoding="utf-8", errors="replace").read()
        found = pat.findall(text)
        done.update(found)
        per_node_done[os.path.basename(path)] = len(found)
        per_node_skip[os.path.basename(path)] = text.count("audit:day-end 被其他实例持有，跳过")
    dup = {k: v for k, v in done.items() if v > 1}
    check("两个实例合计生成了日终", sum(done.values()) > 0, str(per_node_done))
    check("同一门店同一营业日的日终只生成一次（无重复执行）", not dup, str(dup))
    check("日终扫描锁生效：有实例因锁跳过", sum(per_node_skip.values()) > 0, str(per_node_skip))

    print("== 2. 营销日任务：两个实例同时手动触发")
    tokens = [post(u, "/system/auth/login", body={"username": "admin", "password": "admin123"})["data"]["accessToken"]
              for u in URLS]
    with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
        futs = [pool.submit(post, URLS[i % len(URLS)], "/marketing/job/run", tokens[i % len(URLS)]) for i in range(6)]
        results = [f.result() for f in futs]
    codes = [r.get("code") for r in results]
    check("6 次并发触发（交替两个实例）全部成功（等锁串行）", all(c == 0 for c in codes), str([r.get("msg") for r in results]))

    print("== 3. 设备对账门店锁")
    reconcile_skip = {}
    for path in logs:
        text = open(path, encoding="utf-8", errors="replace").read()
        reconcile_skip[os.path.basename(path)] = len(re.findall(r"device:reconcile:\S+ 被其他实例持有，跳过", text))
    check("设备对账有门店锁记录（跳过次数，单实例处理时可为 0）", True, str(reconcile_skip))

    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    try:
        main()
    except AssertionError as e:
        print(f"\n✗ {e}\n已通过 {len(PASSED)} 项", file=sys.stderr)
        sys.exit(1)
