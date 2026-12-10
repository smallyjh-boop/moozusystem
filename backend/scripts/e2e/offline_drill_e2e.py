#!/usr/bin/env python3
"""
T6 门店离线演练（租约制）：网关断网 + 顾客 4G 直连下单。

  (a) 网关在线持租约，收银经网关转发到云端
  (b) 模拟断网：网关继续本地开台、加单、现金结账
  (c) 同时顾客"4G"直连云端对该店下单 → 被拒（租约在网关且未过期）
  (d) 网关心跳超时，云端收回租约；旧网关带旧令牌上传 / 写入 → 被拒
  (e) 网关恢复：重新获取租约（新令牌）→ 按序重放离线命令 → 交还租约；重复重放验证幂等；
      云端账单与网关本地一致；每日对账平衡
  (f) 离线期间的单据在云端带"离线来源"标记，进离线日报

前提：后端已启动（默认 http://localhost:48082，租约有效期建议 15 秒：--moozu.edge.lease-ttl-ms=15000），
网关原型已编译（GATEWAY_BIN，默认在临时目录用 go build 编译 gateway-poc）。
用法：python3 -I backend/scripts/e2e/offline_drill_e2e.py
"""
import datetime
import hashlib
import hmac
import json
import os
import random
import string
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
import uuid
from zoneinfo import ZoneInfo

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
CLOUD = os.environ.get("BASE_URL", "http://localhost:48082")
BASE = CLOUD + "/admin-api"
GW_LISTEN = os.environ.get("GW_LISTEN", "127.0.0.1:18090")
GW = "http://" + GW_LISTEN
SECRET = os.environ.get("MOOZU_EDGE_SECRET", "dev-only-edge-secret")
GATEWAY_ID = "gw-drill-01"
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []

STORE_LEASE_HELD_BY_GATEWAY = 1_102_000_000
LEASE_TOKEN_STALE = 1_102_000_002
GATEWAY_AUTH_FAILED = 1_102_000_003


def http(method, url, headers=None, body=None):
    h = {"Content-Type": "application/json"}
    h.update(headers or {})
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method, headers=h)
    with urllib.request.urlopen(req, timeout=60) as resp:
        r = json.loads(resp.read())
    return r.get("code"), r.get("data"), r.get("msg")


def check(name, condition, detail=""):
    if not condition:
        raise AssertionError(f"失败：{name} {detail}")
    PASSED.append(name)
    print(f"  ✓ {name}")


def sign_headers(store, token, method, path, gateway_id=GATEWAY_ID, secret=SECRET):
    """与后端 GatewayAuthenticator、Go 网关同一签名算法"""
    ts = int(time.time() * 1000)
    uri = "/admin-api" + path.split("?")[0]
    text = f"{gateway_id}\n{store}\n{token}\n{ts}\n{method.upper()}\n{uri}"
    sig = hmac.new(secret.encode(), text.encode(), hashlib.sha256).hexdigest()
    return {"X-Gateway-Id": gateway_id, "X-Gateway-Ts": str(ts), "X-Lease-Token": str(token), "X-Gateway-Sign": sig}


def wait_until(desc, fn, timeout=60, interval=0.5):
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        last = fn()
        if last:
            return last
        time.sleep(interval)
    raise AssertionError(f"等待超时：{desc}（最后一次：{last}）")


def build_gateway():
    binary = os.environ.get("GATEWAY_BIN")
    if binary:
        return binary
    binary = os.path.join(tempfile.mkdtemp(prefix="gw-drill-"), "gateway-poc")
    subprocess.run(["go", "build", "-o", binary, "."], cwd=os.path.join(ROOT, "gateway-poc"), check=True,
                   env={**os.environ, "GOTOOLCHAIN": "local"})
    return binary


def main():
    print(f"== 准备：开通品牌、建门店（后缀 {SUFFIX}），云端 {CLOUD}")
    platform = http("POST", BASE + "/system/auth/login", {"tenant-id": "1"},
                    {"username": "admin", "password": "admin123"})[1]["accessToken"]

    def admin(method, path, token, tenant, store=None, body=None, extra=None, expect=0):
        h = {"Authorization": "Bearer " + token, "tenant-id": str(tenant)}
        if store:
            h["store-id"] = str(store)
        h.update(extra or {})
        code, data, msg = http(method, BASE + path, h, body)
        if expect is not None and code != expect:
            raise AssertionError(f"{method} {path} 期望 code={expect}，实际 code={code} msg={msg}")
        return code, data, msg

    base_menus = admin("GET", "/system/tenant-package/get?id=111", platform, 1)[1]["menuIds"]
    menus = set(base_menus) | {900000, 900001, 900002, 900003, 900010, 900011, 900012, 900013, 900020, 900021,
                               900022, 900023, 900030, 900031, 900032, 900100, 900101, 900102, 900103, 900104,
                               900110, 900111, 900120, 900200, 900201, 900202}
    package_id = admin("POST", "/system/tenant-package/create", platform, 1, body={
        "name": f"融合店-{SUFFIX}", "status": 0, "menuIds": sorted(menus)})[1]
    tenant = admin("POST", "/system/tenant/create", platform, 1, body={
        "name": f"离线演练{SUFFIX}", "contactName": "老板", "contactMobile": "13800000002", "status": 0,
        "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
        "username": f"boss{SUFFIX}", "password": "Boss@12345"})[1]
    t = http("POST", BASE + "/system/auth/login", {"tenant-id": str(tenant)},
             {"username": f"boss{SUFFIX}", "password": "Boss@12345"})[1]["accessToken"]
    entity = admin("POST", "/store/legal-entity/save", t, tenant, body={"name": "离线演练公司", "entityType": 1})[1]
    store = admin("POST", "/store/store/setup", t, tenant, body={
        "legalEntityId": entity, "code": "D01", "name": "离线演练店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 8}]}]})[1]
    R = [int(r["id"]) for r in admin("GET", "/store/room/list", t, tenant, store)[1]]

    def cloud(method, path, body=None, extra=None, expect=0):
        """收银台 / 顾客 4G 直连云端（非网关来源）"""
        return admin(method, path, t, tenant, store, body, extra, expect)

    def as_gateway(method, path, token, body=None, expect=0, gateway_id=GATEWAY_ID, secret=SECRET):
        return cloud(method, path, body, sign_headers(store, token, method, path, gateway_id, secret), expect)

    def lease():
        return cloud("GET", "/edge/lease/get")[1]

    def gw(method, path, body=None, expect=0):
        code, data, msg = http(method, GW + path, None, body)
        if expect is not None and code != expect:
            raise AssertionError(f"网关 {method} {path} 期望 code={expect}，实际 code={code} msg={msg}")
        return data

    def gw_status():
        return gw("GET", "/gw/status")

    ttl_ms = lease()["ttlMs"]
    print(f"   租约有效期 {ttl_ms} ms")

    gw_db = os.path.join(tempfile.mkdtemp(prefix="gw-drill-db-"), "gateway.db")
    gw_log = open(os.path.join(os.path.dirname(gw_db), "gateway.log"), "w")
    proc = subprocess.Popen([build_gateway(), "-listen", GW_LISTEN, "-cloud", CLOUD, "-tenant", str(tenant),
                             "-store", str(store), "-gateway-id", GATEWAY_ID, "-db", gw_db,
                             "-reacquire-delay", "8s"],
                            env={**os.environ, "MOOZU_GW_ACCESS_TOKEN": t, "MOOZU_EDGE_SECRET": SECRET},
                            stdout=gw_log, stderr=subprocess.STDOUT)
    print(f"   网关进程 pid={proc.pid}，本地库 {gw_db}，日志 {gw_log.name}")
    try:
        run_drill(R, cloud, as_gateway, lease, gw, gw_status, ttl_ms)
    finally:
        proc.terminate()
        proc.wait(timeout=10)
        gw_log.close()
    print(f"\n全部通过：{len(PASSED)} 项")


def run_drill(R, cloud, as_gateway, lease, gw, gw_status, ttl_ms):
    wait_until("网关启动并取得租约", lambda: _safe(lambda: gw_status()["haveLease"]), timeout=30)

    print("== (a) 网关在线持租约")
    l0 = lease()
    check("租约在网关、未过期", l0["holder"] == "GATEWAY" and l0["gatewayId"] == GATEWAY_ID and l0["gatewayActive"],
          str(l0))
    token1 = l0["token"]
    check("网关时钟已用云端时间锚定", gw_status()["clockAnchored"])
    a = gw("POST", "/pos/open", {"roomId": R[0], "guestCount": 4})
    check("在线开台经网关转发到云端", a["mode"] == "ONLINE" and a["cloudId"])
    a_opened = time.time()
    r = gw("POST", "/pos/add-item", {"sessionRef": a["sessionRef"], "itemType": "PRODUCT", "name": "啤酒",
                                    "quantity": 6, "unitPrice": 1500})
    check("在线加单经网关转发", r["mode"] == "ONLINE")
    cs = cloud("GET", f"/trade/session/get?id={a['cloudId']}")[1]
    check("云端会话来源 = GATEWAY（经网关在线转发）", cs["session"]["origin"] == "GATEWAY")
    code = cloud("POST", "/trade/session/open", {"roomId": R[6], "idempotencyKey": uuid.uuid4().hex},
                 expect=None)[0]
    check("网关持租约期间，非网关渠道直连云端写入被拒（需排队或经网关，见 README）",
          code == STORE_LEASE_HELD_BY_GATEWAY, str(code))
    code = as_gateway("POST", "/trade/session/open", token1, {"roomId": R[6], "idempotencyKey": uuid.uuid4().hex},
                      expect=None, secret="wrong-secret")[0]
    check("签名错误的网关请求被拒", code == GATEWAY_AUTH_FAILED, str(code))

    print("== (b) 模拟断网：网关继续本地营业")
    gw("POST", "/gw/network", {"up": False})
    r = gw("POST", "/pos/add-item", {"sessionRef": a["sessionRef"], "itemType": "SERVICE", "name": "技师钟（足疗 60 分钟）",
                                    "quantity": 1, "unitPrice": 19800})
    check("离线加单（在线开的台）本地记账", r["mode"] == "OFFLINE")
    b = gw("POST", "/pos/open", {"roomId": R[1], "guestCount": 2})
    check("离线开台本地记账，单号为 UUIDv7", b["mode"] == "OFFLINE" and b["sessionRef"][14] == "7")
    gw("POST", "/pos/add-item", {"sessionRef": b["sessionRef"], "itemType": "PRODUCT", "name": "果盘",
                                 "quantity": 1, "unitPrice": 3800})
    gw("POST", "/pos/add-item", {"sessionRef": b["sessionRef"], "itemType": "PRODUCT", "name": "洋酒",
                                 "quantity": 1, "unitPrice": 68800})
    sb = gw("POST", "/pos/settle-cash", {"sessionRef": b["sessionRef"]})
    check("离线现金结账：结清", sb["settleMode"] == "OFFLINE" and sb["payMode"] == "OFFLINE"
          and sb["status"] == "CLOSED" and sb["paid"] == 72600, str(sb))
    c = gw("POST", "/pos/open", {"roomId": R[2], "guestCount": 3})
    gw("POST", "/pos/add-item", {"sessionRef": c["sessionRef"], "itemType": "PRODUCT", "name": "小吃拼盘",
                                 "quantity": 2, "unitPrice": 2800})
    code = http("POST", GW + "/pos/add-item", None, {"sessionRef": c["sessionRef"], "itemType": "ADJUST",
                                                     "name": "抹零", "unitPrice": -100})[0]
    check("离线白名单外的操作（调整/折扣）被网关拒绝", code == 400, str(code))
    st = gw_status()
    check("离线命令进入待重放队列", st["pending"] == 8 and st["commandStates"].get("SYNCED") == 2, str(st["commandStates"]))

    print("== (c) 断网期间顾客 4G 直连云端下单")
    code, _, msg = cloud("POST", "/trade/session/open", {"roomId": R[3], "idempotencyKey": uuid.uuid4().hex},
                         expect=None)
    check("4G 开台被拒：门店离线营业中", code == STORE_LEASE_HELD_BY_GATEWAY, f"{code} {msg}")
    code = cloud("POST", "/trade/bill/add-item", {"sessionId": a["cloudId"], "itemType": "PRODUCT", "name": "4G 扫码加单",
                                                  "unitPrice": 1000, "idempotencyKey": uuid.uuid4().hex},
                 expect=None)[0]
    check("4G 对网关托管中的账单加单被拒", code == STORE_LEASE_HELD_BY_GATEWAY, str(code))
    l1 = lease()
    check("云端看到租约仍在网关（未过期）", l1["holder"] == "GATEWAY" and l1["gatewayActive"] and l1["token"] == token1)

    print(f"== (d) 网关心跳超时（{ttl_ms} ms），云端收回租约")
    l2 = wait_until("云端收回租约", lambda: (lambda v: v if v["holder"] == "CLOUD" else None)(lease()),
                    timeout=ttl_ms / 1000 + 20)
    check("租约回到云端，fencing token 递增", l2["token"] == token1 + 1 and l2["reclaimedAtUtc"], str(l2))
    wait_until("网关按单调时钟判断租约已过期", lambda: gw_status()["leaseLocallyExpired"], timeout=15)
    check("网关本地也知道租约已过期（单调时钟）", True)
    stale = {"seq": 1, "type": "OPEN", "idempotencyKey": "stale-" + uuid.uuid4().hex, "sessionRef": "x",
             "offline": True, "occurredAtMs": int(time.time() * 1000), "roomId": R[4]}
    stale["sessionRef"] = stale["idempotencyKey"]
    code = as_gateway("POST", "/edge/sync/upload", token1, {"batchId": "stale", "commands": [stale]}, expect=None)[0]
    check("旧网关带旧令牌上传离线批次 → 被拒", code == LEASE_TOKEN_STALE, str(code))
    code = as_gateway("POST", "/trade/session/open", token1, {"roomId": R[4], "idempotencyKey": uuid.uuid4().hex},
                      expect=None)[0]
    check("旧网关带旧令牌直接写交易接口 → 被拒（防脑裂）", code == LEASE_TOKEN_STALE, str(code))
    code = as_gateway("POST", "/edge/lease/renew", token1, expect=None)[0]
    check("旧令牌续约 → 被拒（只能重新获取）", code == LEASE_TOKEN_STALE, str(code))
    s4g = cloud("POST", "/trade/session/open", {"roomId": R[5], "guestCount": 2, "idempotencyKey": uuid.uuid4().hex})[1]
    cloud("POST", "/trade/bill/add-item", {"sessionId": s4g, "itemType": "PRODUCT", "name": "4G 扫码点单",
                                           "unitPrice": 2500, "idempotencyKey": uuid.uuid4().hex})
    bill4g = cloud("POST", f"/trade/bill/start-settle?sessionId={s4g}")[1]
    cloud("POST", "/trade/bill/pay", {"billId": bill4g["id"], "method": "CASH", "amount": bill4g["amountDue"],
                                      "idempotencyKey": uuid.uuid4().hex})
    check("租约回到云端后，4G 直连下单恢复可用（另一间房）", True)
    wait_s = max(0.0, a_opened + 62 - time.time())
    print(f"   等待 {wait_s:.0f} 秒，让 A 房满 1 分钟（验证离线房费与云端重放一致）……")
    time.sleep(wait_s)
    sa = gw("POST", "/pos/settle-cash", {"sessionRef": a["sessionRef"]})
    check("网关离线继续现金结账（租约已过期的单据也记录，标记 lease_valid=0）",
          sa["settleMode"] == "OFFLINE" and sa["status"] == "CLOSED" and sa["amountDue"] > 9000 + 19800, str(sa))
    log = gw("GET", "/gw/log")
    check("租约过期后的离线单据在本地被标记", any(x["leaseValid"] == 0 for x in log if x["state"] == "PENDING")
          and any(x["leaseValid"] == 1 for x in log if x["state"] == "PENDING"))

    print("== (e) 网关恢复联网：重新获取租约 → 重放 → 交还")
    gw("POST", "/gw/network", {"up": True})
    st = wait_until("重放完成并交还租约",
                    lambda: (lambda s: s if s["pending"] == 0 and s["lastSync"] and s["lastSync"]["released"] else None)(gw_status()),
                    timeout=60)
    sync = st["lastSync"]
    check("重新获取租约得到新令牌（旧令牌 +2：收回 +1、获取 +1）", sync["leaseToken"] == token1 + 2, str(sync["leaseToken"]))
    events = "\n".join(st["events"])
    check("网关先续约被拒、再重新获取", "续约被拒" in events and f"获取租约成功：token {token1 + 2}" in events)
    check("离线命令 10 条全部重放成功、无拒绝、应收一致",
          sync["ok"] == 10 and sync["rejected"] == 0 and sync["notProcessed"] == 0 and sync["amountMismatch"] == 0,
          json.dumps({k: sync[k] for k in ("ok", "rejected", "duplicate", "notProcessed", "amountMismatch")}))
    seqs = [r["seq"] for r in sync["results"]]
    check("按网关序号顺序重放", seqs == sorted(seqs))
    l3 = lease()
    check("同步完成后租约交还云端", l3["holder"] == "CLOUD" and l3["token"] == token1 + 3, str(l3))

    sessions = {"A": a, "B": b, "C": c}
    for name, s in sessions.items():
        local = gw("GET", f"/pos/session?ref={s['sessionRef']}")
        cloud_id = local["session"]["cloudId"]
        detail = cloud("GET", f"/trade/session/get?id={cloud_id}")[1]
        li = sorted((i["itemType"], i["name"], i["amount"]) for i in local["items"])
        ci = sorted((i["itemType"], i["name"], i["amount"]) for i in detail["items"])
        lp = sorted(p["amount"] for p in local["payments"])
        cp = sorted(p["amount"] for p in detail["payments"])
        ls, cb = local["session"], detail["bill"]
        same_status = (ls["status"] == "CLOSED") == (cb["status"] == "PAID") and \
                      (ls["status"] == "OPEN") == (cb["status"] == "OPEN")
        check(f"会话 {name}：云端账单明细、应收、实收、状态与网关本地一致",
              li == ci and lp == cp and same_status and (ls["status"] == "OPEN" or ls["amountDue"] == cb["amountDue"]),
              f"\n 本地 {li} {lp} {ls['status']} {ls['amountDue']}\n 云端 {ci} {cp} {cb['status']} {cb['amountDue']}")
        sessions[name]["detail"] = detail
    fee_a = next(i["amount"] for i in sessions["A"]["detail"]["items"] if i["itemType"] == "ROOM_FEE")
    check("A 房离线结账的房费 > 0 且两边一致（重放用网关记录的业务时间）", fee_a > 0, str(fee_a))

    before = {k: len(v["detail"]["items"]) for k, v in sessions.items()}
    dup = gw("POST", "/gw/resync-all")
    check("重复重放：全部返回 duplicate，云端不重复入账",
          dup["duplicate"] == 10 and dup["ok"] == 0 and dup["rejected"] == 0, json.dumps(
              {k: dup[k] for k in ("ok", "rejected", "duplicate", "notProcessed")}))
    after = {k: len(cloud("GET", f"/trade/session/get?id={gw('GET', '/pos/session?ref=' + v['sessionRef'])['session']['cloudId']}")[1]["items"])
             for k, v in sessions.items()}
    check("重复重放后云端明细条数不变", before == after, f"{before} {after}")

    business_date = (datetime.datetime.now(ZoneInfo("Asia/Shanghai")) - datetime.timedelta(hours=6)).date().isoformat()
    report = cloud("GET", f"/trade/reconcile/daily?businessDate={business_date}")[1]
    check("每日对账平衡（含离线重放的账单）", report["balanced"] and not report["mismatches"], str(report["mismatches"]))
    check("对账覆盖 A、B 与 4G 账单（≥ 3 张已结账单）", report["paidBillsChecked"] >= 3, str(report["paidBillsChecked"]))

    print("== (f) 离线来源标记与离线日报")
    sb_cloud = sessions["B"]["detail"]
    check("离线开台的会话 origin = GATEWAY_OFFLINE", sb_cloud["session"]["origin"] == "GATEWAY_OFFLINE"
          and sessions["C"]["detail"]["session"]["origin"] == "GATEWAY_OFFLINE")
    check("离线明细、离线收款 origin = GATEWAY_OFFLINE",
          all(i["origin"] == "GATEWAY_OFFLINE" for i in sb_cloud["items"])
          and all(p["origin"] == "GATEWAY_OFFLINE" for p in sb_cloud["payments"]))
    a_items = {i["name"]: i["origin"] for i in sessions["A"]["detail"]["items"]}
    check("在线开台、离线加单的混合账单逐行区分来源",
          a_items["啤酒"] == "GATEWAY" and a_items["技师钟（足疗 60 分钟）"] == "GATEWAY_OFFLINE"
          and sessions["A"]["detail"]["session"]["origin"] == "GATEWAY", str(a_items))
    rep = cloud("GET", f"/edge/offline-report?businessDate={business_date}")[1]
    off = rep["originCounts"]["GATEWAY_OFFLINE"]
    check("离线日报：10 条离线命令全部 OK、无应收不一致",
          rep["commandCount"] == 10 and rep["okCount"] == 10 and rep["amountMismatchCount"] == 0, str(
              {k: rep[k] for k in ("commandCount", "okCount", "rejectedCount", "amountMismatchCount")}))
    check("离线日报：离线会话 2、离线收款 2，离线现金合计正确",
          off["sessions"] == 2 and off["payments"] == 2 and rep["offlineCashAmount"] == 72600 + sa["amountDue"],
          f"{off} {rep['offlineCashAmount']}")
    check("离线日报：4G 直连单据来源 = CLOUD", rep["originCounts"]["CLOUD"]["sessions"] >= 1)
    st = gw_status()
    check("网关本地命令日志哈希链完整", st["hashChainOk"] and st["hashChainLength"] == 12, str(st["hashChainLength"]))
    l4 = wait_until("网关回到常态重新持有租约", lambda: (lambda v: v if v["holder"] == "GATEWAY" else None)(lease()),
                    timeout=30)
    check("交还后网关按常态重新获取租约（又一个新令牌）", l4["token"] > token1 + 3, str(l4["token"]))


def _safe(fn):
    try:
        return fn()
    except (urllib.error.URLError, ConnectionError, KeyError, TypeError):
        return None


if __name__ == "__main__":
    try:
        main()
    except (AssertionError, urllib.error.URLError) as e:
        print(f"\n✗ {e}")
        sys.exit(1)
