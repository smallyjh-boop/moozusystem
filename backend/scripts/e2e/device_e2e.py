#!/usr/bin/env python3
"""
云端设备通道 + 继电器通电控制 + Go 门店网关 端到端验收（子任务 R）：
  1. 设备注册（网关、继电器、播放盒、打印机；挂在网关下的继电器 / 打印机）、一机一密钥签名、错误签名 / 重放被拒、
     吊销后一切请求被拒、轮换密钥后旧密钥失效
  2. 开台 → 继电器期望通电 → 模拟继电器（Python）轮询拿到期望、上报通电 → 通电区间开；结清关台 → 断电 → 区间关，
     时长正确；开台时长 vs 通电时长核对；误开台取消 → 断电
  3. 设备离线（停止心跳）→ 在线状态变离线 → 期间开台，期望状态积压（不一致、离线积压）→ 上线后轮询拿到并上报 → 收敛；
     收到不执行 → 对账按间隔重发同一版本（send_count 增加）；手动通电保持期内对账不修正
  4. 升级批次：调试时钟拨到门店当地 20:00 派发被拒（晚高峰）；10:00 派发成功；晚高峰期间轮询不下发 firmware；
     设备上报新版本 → 任务完成
  5. Go 门店网关（gateway/ 二进制，指向本实例）：网关持租约、经网关开台 → 云端期望通电 → 网关代管的模拟继电器执行并上报 →
     网关断网 → 云端判定网关及下级离线 → 网关离线结账（本地断电、命令入队、上报缓冲）→ 恢复 → 重放 + 补报 →
     云端会话关闭、断电区间用网关记录的离线时间、影子收敛；打印事件经网关写出 ESC/POS 文件
  6. 多门店在线看板

前提：后端已用 backend/scripts/e2e/start_device_server.sh 启动（48089、库 moozu_r、Redis 13、离线阈值 6 秒、对账 2 秒、
     调试时钟开启、moozu.device.master-key 与 moozu.edge.shared-secret 用 application-local 的开发值）。
用法：BASE_URL=http://localhost:48089 python3 -I backend/scripts/e2e/device_e2e.py
多实例验证（D2）：DEVICE_BASE_URL=设备 / 网关连的另一个实例（管理接口仍走 BASE_URL），
     CLOCK_EXTRA_BASE_URLS=逗号分隔的其他实例（调试时钟是进程内状态，需每个实例都拨）
"""
import datetime
import hashlib
import hmac
import json
import os
import random
import secrets
import signal
import string
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
import uuid

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
BASE_URL = os.environ.get("BASE_URL", "http://localhost:48089")
BASE = BASE_URL + "/admin-api"
DEVICE_BASE_URL = os.environ.get("DEVICE_BASE_URL", BASE_URL)
DEVICE_BASE = DEVICE_BASE_URL + "/admin-api"
CLOCK_BASES = [BASE] + [u.strip() + "/admin-api" for u in os.environ.get("CLOCK_EXTRA_BASE_URLS", "").split(",") if u.strip()]
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []

DEVICE_AUTH_FAILED = 1_131_000_000
DEVICE_REVOKED = 1_131_000_001
UPGRADE_PEAK_HOURS = 1_131_003_001
OFFLINE_AFTER_S = 6

MENUS = {900000, 900001, 900002, 900003, 900010, 900011, 900012, 900013, 900020, 900021, 900022, 900023, 900030,
         900031, 900032, 900100, 900101, 900102, 900103, 900104, 900110, 900111, 900120, 900140, 900141, 900142,
         900143, 900144, 900200, 900201, 900202} | set(range(900800, 900809))


def raw(method, path, token=None, tenant=None, store=None, body=None, headers=None, data=None, base=None):
    h = {"Content-Type": "application/json"}
    if token:
        h["Authorization"] = "Bearer " + token
    if tenant:
        h["tenant-id"] = str(tenant)
    if store:
        h["store-id"] = str(store)
    if headers:
        h.update(headers)
    if data is None and body is not None:
        data = json.dumps(body).encode()
    req = urllib.request.Request((base or BASE) + path, data=data, method=method, headers=h)
    with urllib.request.urlopen(req, timeout=60) as resp:
        result = json.loads(resp.read())
    return result.get("code"), result.get("data"), result.get("msg")


def call(method, path, token=None, tenant=None, store=None, body=None, expect_code=0, base=None):
    code, data, msg = raw(method, path, token, tenant, store, body, base=base)
    if code != expect_code:
        raise AssertionError(f"{method} {path} 期望 code={expect_code}，实际 code={code} msg={msg}")
    return data


def check(name, condition, detail=""):
    if not condition:
        raise AssertionError(f"失败：{name} {detail}")
    PASSED.append(name)
    print(f"  ✓ {name}")


def wait_until(name, fn, timeout=20, interval=0.5):
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        last = fn()
        if last:
            check(name, True)
            return last
        time.sleep(interval)
    check(name, False, f"超时 {timeout}s，最后结果 {last}")


def key():
    return uuid.uuid4().hex


# ==================== 设备签名（与 DeviceCrypto 同一算法） ====================

def device_sign(secret, code, store, ts, nonce, method, uri, body):
    text = "\n".join([code, str(store), str(ts), nonce, method.upper(), uri, hashlib.sha256(body).hexdigest()])
    return hmac.new(secret.encode(), text.encode(), hashlib.sha256).hexdigest()


def test_vector():
    s = hmac.new(b"master-key-for-test", b"moozu-device|101|202|relay-01|1", hashlib.sha256).hexdigest()
    assert s == "5a34bb1836b28c505beb39be4839d44f7acbeeb4545a5645662a09d3e46fca7c"
    assert device_sign(s, "relay-01", 202, 1700000000000, "abcdefghijklmnop", "post",
                       "/admin-api/device/channel/poll", b'{"waitMs":0}') == \
        "158b618b9bc7da8036fa0efd444ef4918e052f7a7ea97e60a169ad3c1061e39f"


class Device:
    """Python 模拟设备（继电器 / 播放盒）：HTTP 长轮询通道"""

    def __init__(self, tenant, store, cred):
        self.tenant, self.store = tenant, store
        self.code, self.secret = cred["deviceCode"], cred["secret"]
        self.known = {}
        self.power = None

    def req(self, path, body, nonce=None, secret=None, tamper=False):
        data = json.dumps(body or {}).encode()
        uri = "/admin-api/device/channel/" + path
        ts = int(time.time() * 1000)
        nonce = nonce or secrets.token_hex(12)
        sign = device_sign(secret or self.secret, self.code, self.store, ts, nonce, "POST", uri, data)
        if tamper:
            data = data.replace(b"}", b',"x":1}') if data != b"{}" else b'{"x":1}'
        return raw("POST", "/device/channel/" + path, tenant=self.tenant, data=data, base=DEVICE_BASE, headers={
            "X-Device-Store": str(self.store), "X-Device-Id": self.code, "X-Device-Ts": str(ts),
            "X-Device-Nonce": nonce, "X-Device-Sign": sign})

    def ok(self, path, body):
        code, data, msg = self.req(path, body)
        if code != 0:
            raise AssertionError(f"设备 {self.code} {path} 失败 code={code} msg={msg}")
        return data

    def poll(self, wait_ms=0):
        r = self.ok("poll", {"waitMs": wait_ms, "known": self.known})
        for s in r["shadows"]:
            self.known[s["deviceCode"]] = max(self.known.get(s["deviceCode"], 0), s["version"])
        return r

    def report(self, reported, applied=None, changed_at_ms=None, code=None):
        item = {"reported": reported}
        if code:
            item["deviceCode"] = code
        if applied is not None:
            item["appliedVersion"] = applied
        if changed_at_ms is not None:
            item["changedAtMs"] = changed_at_ms
        return self.ok("report", {"reports": [item]})["results"][0]

    def sync_power(self, wait_ms=3000):
        """轮询一次并执行期望通电，回报；返回收到的期望"""
        r = self.poll(wait_ms)
        mine = [s for s in r["shadows"] if s["deviceCode"] == self.code]
        if mine and "power" in mine[-1]["desired"]:
            self.power = mine[-1]["desired"]["power"]
            self.report({"power": self.power}, applied=mine[-1]["version"])
        return mine


def main():
    test_vector()
    print(f"== 准备：开通品牌、建门店（后缀 {SUFFIX}）")
    platform = call("POST", "/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]
    base_menus = call("GET", "/system/tenant-package/get?id=111", platform, 1)["menuIds"]
    package_id = call("POST", "/system/tenant-package/create", platform, 1, body={
        "name": f"设备-{SUFFIX}", "status": 0, "menuIds": sorted(set(base_menus) | MENUS)})
    tenant = call("POST", "/system/tenant/create", platform, 1, body={
        "name": f"设备测试{SUFFIX}", "contactName": "老板", "contactMobile": "13800000009", "status": 0,
        "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
        "username": f"boss{SUFFIX}", "password": "Boss@12345"})
    boss = call("POST", "/system/auth/login", tenant=tenant, body={"username": f"boss{SUFFIX}", "password": "Boss@12345"})["accessToken"]
    entity = call("POST", "/store/legal-entity/save", boss, tenant, body={"name": "设备测试公司", "entityType": 1})
    stores = []
    for code in ("D01", "D02"):
        stores.append(call("POST", "/store/store/setup", boss, tenant, body={
            "legalEntityId": entity, "code": code, "name": f"设备测试店{code}", "timezone": "Asia/Shanghai",
            "currency": "CNY", "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 4}]}]}))
    store, store2 = stores
    rooms = [r["id"] for r in call("GET", "/store/room/list", boss, tenant, store)]
    room_a, room_b, room_c = rooms[0], rooms[1], rooms[2]

    def api(method, path, body=None, expect_code=0, store_id=store):
        return call(method, path, boss, tenant, store_id, body, expect_code)

    def clock_reset():
        for b in CLOCK_BASES:
            call("POST", "/trade/debug/clock/reset", platform, 1, base=b)

    def view(dev_id):
        return api("GET", f"/device/get?id={dev_id}")

    clock_reset()

    print("== 1. 设备注册、签名、吊销、轮换密钥")
    gw = api("POST", "/device/register", {"deviceCode": f"gw-{SUFFIX}", "deviceType": "GATEWAY", "name": "前台网关"})
    r1 = api("POST", "/device/register", {"deviceCode": "relay-a", "deviceType": "RELAY", "roomId": room_a})
    r2 = api("POST", "/device/register", {"deviceCode": "relay-b", "deviceType": "RELAY", "roomId": room_b,
                                          "parentDeviceCode": gw["deviceCode"]})
    pr = api("POST", "/device/register", {"deviceCode": "printer-1", "deviceType": "PRINTER",
                                          "parentDeviceCode": gw["deviceCode"]})
    box = api("POST", "/device/register", {"deviceCode": "box-a", "deviceType": "PLAYER_BOX", "roomId": room_a,
                                           "certFingerprint": "sha256:" + "ab" * 32, "certSerial": "01"})
    check("注册返回一次性密钥", all(len(c["secret"]) == 64 for c in (gw, r1, r2, pr, box)))
    api("POST", "/device/register", {"deviceCode": "relay-a", "deviceType": "RELAY"}, expect_code=1_131_001_001)
    check("同店设备编号重复被拒", True)
    api("POST", "/device/register", {"deviceCode": "x", "deviceType": "RELAY", "parentDeviceCode": "relay-a"},
        expect_code=1_131_001_004)
    check("上级必须是网关", True)
    # 另一家门店可以用同样的编号（门店内唯一）
    api("POST", "/device/register", {"deviceCode": "relay-a", "deviceType": "RELAY"}, store_id=store2)
    check("另一门店可用同一编号", True)
    lst = api("GET", "/device/list")
    check("本店设备 5 台、初始均离线", len(lst) == 5 and not any(d["online"] for d in lst), str(len(lst)))

    relay = Device(tenant, store, r1)
    hb = relay.ok("heartbeat", {})
    check("签名正确的心跳成功", hb["deviceCode"] == "relay-a")
    check("心跳后在线", view(r1["id"])["online"])
    code, _, _ = relay.req("heartbeat", {"firmwareVersion": "1.0.0"}, tamper=True)
    check("篡改请求体 → 签名不正确", code == DEVICE_AUTH_FAILED)
    nonce = secrets.token_hex(12)
    relay.req("heartbeat", {}, nonce=nonce)
    code, _, msg = relay.req("heartbeat", {}, nonce=nonce)
    check("同一 nonce 重放被拒", code == DEVICE_AUTH_FAILED and "重放" in msg, msg)
    code, _, _ = Device(tenant, store2, r1).req("heartbeat", {})
    check("同编号换门店（密钥按门店派发）被拒", code == DEVICE_AUTH_FAILED)
    code, _, _ = Device(tenant, store, {**r1, "secret": "0" * 64}).req("heartbeat", {})
    check("错误密钥被拒", code == DEVICE_AUTH_FAILED)

    boxdev = Device(tenant, store, box)
    boxdev.ok("heartbeat", {"firmwareVersion": "1.0.0"})
    revoked = api("POST", "/device/revoke", {"id": box["id"], "reason": "包房播放盒丢失"})
    check("吊销：状态 REVOKED、证书标记吊销", revoked["status"] == "REVOKED" and revoked["certRevoked"])
    for path in ("heartbeat", "poll", "report", "uplink"):
        code, _, _ = boxdev.req(path, {})
        check(f"吊销后 {path} 被拒", code == DEVICE_REVOKED, str(code))
    check("吊销后显示离线", not view(box["id"])["online"])
    api("POST", f"/device/rotate-key?id={box['id']}", expect_code=DEVICE_REVOKED)
    check("吊销后不能轮换密钥（不可恢复）", True)
    rot = api("POST", f"/device/rotate-key?id={pr['id']}")
    check("轮换密钥：版本 +1、密钥变化", rot["secretVersion"] == 2 and rot["secret"] != pr["secret"])
    code, _, _ = Device(tenant, store, pr).req("heartbeat", {})
    check("轮换后旧密钥被拒", code == DEVICE_AUTH_FAILED)
    pr = rot

    print("== 2. 开台 → 通电 → 结账 → 断电，通电区间")
    relay.poll(0)  # 设备启动：取全量（此时没有期望）
    sid = api("POST", "/trade/session/open", {"roomId": room_a, "guestCount": 2, "idempotencyKey": key()})
    v = view(r1["id"])
    check("开台后期望通电（版本 1）", v["desired"].get("power") is True and v["desiredVersion"] == 1, str(v["desired"]))
    check("尚未执行：影子不一致", v["inSync"] is False)
    got = relay.sync_power(3000)
    check("继电器轮询拿到期望并上报通电", got and got[-1]["desired"] == {"power": True}, str(got))
    v = view(r1["id"])
    check("上报后影子收敛", v["inSync"] and v["reported"].get("power") is True and v["reportedVersion"] == 1)
    biz = datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=8)))
    biz_date = (biz - datetime.timedelta(hours=6)).date().isoformat()  # 门店默认营业日切换点 06:00
    ivs = api("GET", f"/device/power/intervals?businessDate={biz_date}&roomId={room_a}")
    check("通电区间已开、关联会话", len(ivs) == 1 and ivs[0]["offAtUtc"] is None and str(ivs[0]["sessionId"]) == str(sid)
          and ivs[0]["onDesired"], str(ivs))
    time.sleep(3)
    bill = api("POST", f"/trade/bill/start-settle?sessionId={sid}")
    if bill["amountDue"] > 0:
        api("POST", "/trade/bill/pay", {"billId": bill["id"], "method": "CASH", "amount": bill["amountDue"],
                                        "idempotencyKey": key()})
    v = view(r1["id"])
    check("结清关台后期望断电（版本 2）", v["desired"].get("power") is False and v["desiredVersion"] == 2)
    relay.sync_power(3000)
    ivs = api("GET", f"/device/power/intervals?businessDate={biz_date}&roomId={room_a}")
    check("断电后区间关闭、时长约 3 秒", ivs[0]["offAtUtc"] is not None and 2 <= ivs[0]["durationSeconds"] <= 8,
          str(ivs[0]))
    chk = api("GET", f"/device/power/session-check?sessionId={sid}")
    check("开台时长 vs 通电时长：差异在 2 秒内、无会话外通电",
          abs(chk["openSeconds"] - chk["poweredSecondsInSession"]) <= 2 and chk["poweredSecondsOutsideSession"] == 0,
          json.dumps({k: chk[k] for k in ("openSeconds", "poweredSecondsInSession", "poweredSecondsOutsideSession")}))
    # 误开台取消 → 断电
    sid2 = api("POST", "/trade/session/open", {"roomId": room_a, "guestCount": 1, "idempotencyKey": key()})
    relay.sync_power(3000)
    check("再次开台 → 通电（版本 3）", relay.power is True and view(r1["id"])["desiredVersion"] == 3)
    api("POST", "/trade/session/cancel", {"sessionId": sid2, "idempotencyKey": key()})
    relay.sync_power(3000)
    check("误开台取消 → 断电（版本 4）", relay.power is False and view(r1["id"])["desiredVersion"] == 4)
    ivs = api("GET", f"/device/power/intervals?businessDate={biz_date}&roomId={room_a}")
    check("两段通电区间都已关闭", len(ivs) == 2 and all(i["offAtUtc"] for i in ivs))
    # 重复上报幂等
    relay.report({"power": False}, applied=4)
    check("重复上报断电不产生新区间", len(api("GET", f"/device/power/intervals?businessDate={biz_date}&roomId={room_a}")) == 2)

    print("== 3. 离线积压 → 上线收敛；对账重发；手动保持")
    wait_until("停止心跳 6 秒后判定离线", lambda: not view(r1["id"])["online"], timeout=15)
    sid3 = api("POST", "/trade/session/open", {"roomId": room_a, "guestCount": 2, "idempotencyKey": key()})
    v = view(r1["id"])
    check("离线期间期望通电已写入（版本 5）、未收敛", v["desiredVersion"] == 5 and v["inSync"] is False)
    rec = api("POST", "/device/reconcile")
    check("对账：记为离线积压、不重发", rec["offlineBacklog"] >= 1 and rec["outOfSync"] >= 1, str(rec))
    summary = api("GET", "/device/summary")
    check("门店汇总：有离线、有不一致", summary["offline"] >= 1 and summary["outOfSync"] >= 1, str(summary))
    got = relay.sync_power(0)
    check("上线后第一次轮询就拿到积压的期望", got and got[-1]["version"] == 5)
    v = view(r1["id"])
    check("上线后收敛、恢复在线", v["inSync"] and v["online"] and v["reported"]["power"] is True)
    # 收到不执行 → 对账重发同一版本
    api("POST", "/trade/bill/start-settle?sessionId=" + str(sid3))
    b3 = api("GET", f"/trade/session/get?id={sid3}")["bill"]
    if b3["amountDue"] > 0:
        api("POST", "/trade/bill/pay", {"billId": b3["id"], "method": "CASH", "amount": b3["amountDue"],
                                        "idempotencyKey": key()})
    r = relay.poll(3000)
    check("收到断电期望（版本 6）但不执行", any(s["version"] == 6 for s in r["shadows"]))
    before = view(r1["id"])["sendCount"]
    resent = wait_until("对账按间隔重发同一版本", lambda: [s for s in relay.poll(1000)["shadows"] if s["version"] == 6],
                        timeout=10)
    check("重发后 send_count 增加", view(r1["id"])["sendCount"] > before, str(view(r1["id"])["sendCount"]))
    relay.report({"power": False}, applied=6)
    check("执行后收敛", view(r1["id"])["inSync"])
    # 手动通电：保持期内对账不按包房占用修正
    api("POST", "/device/shadow/set-desired", {"id": r1["id"], "desired": {"power": True}, "holdMinutes": 5})
    relay.sync_power(3000)
    rec = api("POST", "/device/reconcile")
    v = view(r1["id"])
    check("手动通电保持期内不被修正", v["desired"]["power"] is True and rec["driftRepaired"] == 0, str(rec))
    ivs = api("GET", f"/device/power/intervals?businessDate={biz_date}&roomId={room_a}")
    check("手动通电的区间无会话（进防飞单核对）", ivs[-1]["sessionId"] is None and ivs[-1]["offAtUtc"] is None)
    api("POST", "/device/shadow/set-desired", {"id": r1["id"], "desired": {"power": False}, "holdMinutes": 1})
    relay.sync_power(3000)

    print("== 4. 升级批次：晚高峰禁止、灰度、晚高峰不下发、完成")
    batch = call("POST", "/device/brand/upgrade/batch/create", boss, tenant, None, {
        "deviceType": "RELAY", "targetVersion": "2.0.0", "packageUrl": "https://example.invalid/relay-2.0.0.bin",
        "packageSha256": hashlib.sha256(b"relay-2.0.0").hexdigest(), "grayPercent": 100, "note": "e2e"})

    def clock_to_local(hour):
        clock_reset()
        now = datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=8)))
        target = now.replace(hour=hour, minute=0, second=0, microsecond=0)
        if target <= now:
            target += datetime.timedelta(days=1)
        minutes = int((target - now).total_seconds() // 60) + 1
        for b in CLOCK_BASES:
            call("POST", f"/trade/debug/clock/advance?minutes={minutes}", platform, 1, base=b)

    try:
        clock_to_local(20)
        code, _, msg = raw("POST", f"/device/upgrade/dispatch?batchId={batch['id']}", boss, tenant, store)
        check("门店当地 20:00 派发被拒（晚高峰）", code == UPGRADE_PEAK_HOURS, msg)
        clock_to_local(10)
        res = api("POST", f"/device/upgrade/dispatch?batchId={batch['id']}")
        check("10:00 派发成功（灰度 100%：本店 2 台继电器）", res["dispatched"] == 2 and sorted(res["dispatchedDevices"]) ==
              ["relay-a", "relay-b"], str(res))
        res2 = api("POST", f"/device/upgrade/dispatch?batchId={batch['id']}")
        check("重复派发幂等", res2["dispatched"] == 0)
        clock_to_local(21)
        r = relay.poll(0)
        mine = [s for s in r["shadows"] if s["deviceCode"] == "relay-a"]
        check("晚高峰期间轮询不下发升级（firmware 键被过滤）", r["upgradeBlackout"] and
              all("firmware" not in s["desired"] for s in mine), str(r))
        clock_to_local(10)
        relay.known = {}
        r = relay.poll(0)
        fw = [s["desired"].get("firmware") for s in r["shadows"] if s["deviceCode"] == "relay-a"]
        check("非高峰轮询拿到升级指令", fw and fw[-1]["version"] == "2.0.0" and fw[-1]["sha256"] == batch["packageSha256"])
        relay.report({"firmwareVersion": "2.0.0", "power": False}, applied=view(r1["id"])["desiredVersion"])
        tasks = api("GET", f"/device/upgrade/tasks?batchId={batch['id']}")
        mine = [t for t in tasks if str(t["deviceId"]) == str(r1["id"])]
        check("上报新版本 → 任务完成、设备版本更新", mine and mine[0]["status"] == "SUCCESS"
              and view(r1["id"])["firmwareVersion"] == "2.0.0")
    finally:
        clock_reset()

    print("== 5. Go 门店网关：在线 → 离线 → 恢复")
    if os.environ.get("SKIP_GATEWAY") == "1":
        print("  （SKIP_GATEWAY=1，跳过）")
    else:
        gateway_phase(api, view, tenant, store, boss, gw, r2, pr, room_b, biz_date)

    print("== 5b. 网关身份：设备签名直接访问本店接口，不需要员工令牌")
    gw2 = api("POST", "/device/register", {"deviceCode": f"gw2-{SUFFIX}", "deviceType": "GATEWAY", "name": "备用网关"})

    def as_gateway(method, path, cred=gw2, body=None, header_store=store, sign_body=None, nonce=None, bearer=None, tenant_id=tenant):
        data = json.dumps(body).encode() if body is not None else b""
        ts, n = int(time.time() * 1000), nonce or secrets.token_hex(12)
        uri = "/admin-api" + path.split("?")[0]
        h = {"X-Gateway-Identity": cred["deviceCode"], "X-Device-Store": str(store), "X-Device-Id": cred["deviceCode"], "X-Device-Ts": str(ts), "X-Device-Nonce": n,
             "X-Device-Sign": device_sign(cred["secret"], cred["deviceCode"], store, ts, n, method, uri,
                                          sign_body if sign_body is not None else data)}
        return raw(method, path, bearer, tenant_id, header_store, headers=h, data=data or None)

    check("无签名无令牌：未登录", raw("GET", "/clock/board", tenant=tenant, store=store)[0] == 401)
    check("网关签名读排钟看板", as_gateway("GET", "/clock/board")[0] == 0)
    got = as_gateway("GET", f"/store/store/get?id={store}")
    check("网关签名读本店资料", got[0] == 0 and str(got[1]["id"]) == str(store), str(got))
    opened = as_gateway("POST", "/trade/session/open", body={"roomId": rooms[3], "guestCount": 2, "idempotencyKey": key()})
    check("网关签名开台", opened[0] == 0, str(opened))
    call("POST", "/trade/session/cancel", boss, tenant, store, {"sessionId": opened[1], "reason": "验证网关身份",
                                                                "idempotencyKey": key()})
    for m, path in (("GET", "/member/page?pageNo=1&pageSize=10"), ("GET", "/system/user/page?pageNo=1&pageSize=10"),
                    ("GET", "/device/list"), ("GET", "/clock/board/"), ("GET", "/edge/../member/page")):
        r = as_gateway(m, path)
        check(f"白名单外拒绝：{path}", r[0] != 0, str(r)[:200])
    check("换门店头拒绝", as_gateway("GET", "/clock/board", header_store=store2)[0] != 0)
    check("继电器密钥不能当网关", as_gateway("GET", "/clock/board", cred=r2)[0] != 0)
    check("改请求体拒绝", as_gateway("POST", "/trade/session/open", body={"roomId": rooms[3], "idempotencyKey": key()},
                                 sign_body=b"{}")[0] != 0)
    used = secrets.token_hex(12)
    check("同一 nonce 第一次通过", as_gateway("GET", "/clock/board", nonce=used)[0] == 0)
    check("同一 nonce 重放拒绝", as_gateway("GET", "/clock/board", nonce=used)[0] != 0)
    check("带无效员工令牌不会退回网关身份", as_gateway("GET", "/clock/board", bearer="bad-token")[0] == 401)
    api("POST", "/device/revoke", {"id": gw2["id"], "reason": "验证吊销"})
    check("吊销后立即拒绝", as_gateway("GET", "/clock/board")[0] != 0)

    print("== 6. 多门店在线看板")
    board = call("GET", "/device/brand/online-summary", boss, tenant)
    by_store = {str(s["storeId"]): s for s in board}
    check("看板覆盖两家门店", str(store) in by_store and str(store2) in by_store)
    check("本店吊销 2 台（播放盒、备用网关）", by_store[str(store)]["revoked"] == 2)

    print(f"\n全部通过：{len(PASSED)} 项")


# ==================== Go 网关 ====================

def power_synced(v, power):
    """通电状态已收敛（不看升级：晚高峰时升级暂缓，影子整体可能仍不一致）"""
    return v["desired"].get("power") is power and v["reported"].get("power") is power \
        and v["reportedVersion"] == v["desiredVersion"]


def gateway_phase(api, view, tenant, store, boss, gw, r2, pr, room_b, biz_date):
    gdir = os.path.join(ROOT, "gateway")
    work = tempfile.mkdtemp(prefix="r-gateway-")
    binary = os.path.join(work, "moozu-gateway")
    env = dict(os.environ)
    subprocess.run(["go", "build", "-o", binary, "./cmd/moozu-gateway"], cwd=gdir, env=env, check=True)
    local_port = 48189
    cfg = {
        "cloud": {"baseUrl": DEVICE_BASE_URL, "tenantId": str(tenant), "storeId": str(store),
                  "deviceCode": gw["deviceCode"], "deviceSecret": gw["secret"],
                  "timeoutMs": 10000},
        "lease": {"enabled": True, "heartbeatMs": 3000, "reacquireDelayMs": 4000},
        "channel": {"pollWaitMs": 2000, "heartbeatMs": 2000},
        "relays": [{"deviceCode": "relay-b", "roomId": str(room_b), "driver": "sim"}],
        "printers": [{"deviceCode": pr["deviceCode"], "driver": "sim-file", "path": os.path.join(work, "printer.bin")}],
        "rooms": [{"id": str(room_b), "roomType": "KTV_MEDIUM"}],
        "pricing": {"defaultPerHour": 6000},
        "dataDir": work,
        "listen": f"127.0.0.1:{local_port}",
    }
    cfg_path = os.path.join(work, "gateway.json")
    with open(cfg_path, "w") as f:
        json.dump(cfg, f)
    log = open(os.path.join(work, "gateway.log"), "w")
    proc = subprocess.Popen([binary, "-config", cfg_path], stdout=log, stderr=subprocess.STDOUT)
    local = f"http://127.0.0.1:{local_port}"

    def lget(path):
        with urllib.request.urlopen(local + path, timeout=30) as r:
            return json.loads(r.read())

    def lpost(path, body=None):
        req = urllib.request.Request(local + path, data=json.dumps(body or {}).encode(), method="POST",
                                     headers={"Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                return json.loads(r.read())
        except urllib.error.HTTPError as e:
            raise AssertionError(f"网关 {path} HTTP {e.code}: {e.read().decode()}")

    try:
        wait_until("网关启动并取得租约", lambda: _try(lambda: lget("/status")["lease"]["haveLease"]), timeout=30)
        wait_until("云端看到网关与下级继电器在线", lambda: view(gw["id"])["online"] and view(r2["id"])["online"], timeout=15)
        code, _, _ = raw("POST", "/trade/session/open", boss, tenant, store,
                         {"roomId": room_b, "guestCount": 1, "idempotencyKey": key()})
        check("网关持租约期间直连开台被拒（租约守卫）", code == 1_102_000_000, str(code))
        opened = lpost("/pos/open", {"roomId": room_b, "guestCount": 3})
        check("经网关开台（在线转发）", opened["mode"] == "ONLINE" and opened.get("cloudId"), str(opened))
        wait_until("网关代管的继电器执行通电并上报（云端收敛）",
                   lambda: power_synced(view(r2["id"]), True), timeout=15)
        check("网关本地继电器状态为通电", lget("/status")["relays"]["relay-b"]["power"] is True)
        # 打印事件经网关
        api("POST", "/device/event/send", {"id": pr["id"], "msgId": "print-" + SUFFIX, "type": "printer.print",
                                           "payload": {"title": "结账单", "lines": ["房费 60.00", "啤酒 x2 30.00"]}})
        wait_until("打印事件经网关写出 ESC/POS", lambda: _printed(cfg["printers"][0]["path"], "print-" + SUFFIX), timeout=15)

        wait_until("网关已同步断网计价配置与会话", lambda: "ageMs" in lget("/status")["mirror"], timeout=10)
        lpost("/debug/network", {"up": False})
        wait_until("网关断网后云端判定网关离线", lambda: not view(gw["id"])["online"], timeout=OFFLINE_AFTER_S + 10)
        check("代管的继电器同时显示离线", not view(r2["id"])["online"])
        time.sleep(2)
        added = lpost("/pos/add-item", {"sessionRef": opened["sessionRef"], "itemType": "PRODUCT", "name": "啤酒",
                                        "quantity": 2, "unitPrice": 1500})
        check("网关离线加单", added["mode"] == "OFFLINE")
        settled = lpost("/pos/settle-cash", {"sessionRef": opened["sessionRef"]})
        check("网关离线结账（现金）", settled["settleMode"] == "OFFLINE" and settled["status"] == "CLOSED", str(settled))
        st = lget("/status")
        check("离线结账后网关本地立即断电（本地权威）", st["relays"]["relay-b"]["power"] is False)
        check("离线命令（加单、结账、收款）与上报在本地排队", st["pending"] == 3 and st["channel"]["bufferedReports"] >= 1, str(st))
        off_local_ms = st["relays"]["relay-b"]["changedAtMs"]
        check("云端在离线期间仍认为通电（期望未变）", view(r2["id"])["desired"]["power"] is True)

        lpost("/debug/network", {"up": True})
        wait_until("恢复后离线命令全部重放", lambda: lget("/status")["pending"] == 0, timeout=30)
        wait_until("云端会话已关闭 → 期望断电，影子收敛",
                   lambda: power_synced(view(r2["id"]), False), timeout=20)
        check("网关恢复在线", view(gw["id"])["online"])
        ivs = api("GET", f"/device/power/intervals?businessDate={biz_date}&roomId={room_b}")
        last = ivs[-1]
        off_ms = _utc_ms(last["offAtUtc"])
        check("通电区间以网关记录的离线断电时间关闭", last["offAtUtc"] is not None and abs(off_ms - off_local_ms) < 1500,
              f"{last['offAtUtc']} vs {off_local_ms}")
        st = lget("/status")
        check("网关命令日志哈希链完整", st["hashChainOk"] and st["hashChainLength"] >= 3, str(st["hashChainLength"]))
        check("网关期间继电器没有被旧期望重新合闸", st["relays"]["relay-b"]["power"] is False)
    finally:
        proc.send_signal(signal.SIGTERM)
        try:
            proc.wait(10)
        except subprocess.TimeoutExpired:
            proc.kill()
        log.close()
        print(f"  （网关日志：{os.path.join(work, 'gateway.log')}）")


def _try(fn):
    try:
        return fn()
    except Exception:
        return None


def _printed(path, msg_id):
    try:
        with open(path, "rb") as f:
            data = f.read()
        return b"\x1b@" in data and msg_id.encode() in data
    except FileNotFoundError:
        return False


def _utc_ms(v):
    if isinstance(v, (int, float)):
        return int(v)
    return int(datetime.datetime.fromisoformat(str(v)).replace(tzinfo=datetime.timezone.utc).timestamp() * 1000)


if __name__ == "__main__":
    try:
        main()
    except AssertionError as e:
        print(f"\n✗ {e}\n已通过 {len(PASSED)} 项", file=sys.stderr)
        sys.exit(1)
