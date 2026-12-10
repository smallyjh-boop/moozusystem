#!/usr/bin/env python3
"""
防飞单 + 报表 + AI 日报端到端验收（子任务 O，PostgreSQL）。用调试时钟跑一个营业日：
  1. 经理授权：超阈值打折无授权被拒 → 经理授权码通过 → 同一授权码再用被拒；同一授权码 8 个并发冲销只成功 1 个；
     赠送无授权被拒 → 远程审批（申请 → 经理批准 → 申请人重试）通过 → 审批单再用被拒；店长本人直接操作（本人授权）；
     阈值内冲销无需授权；误开台超时取消（店员无越权权限）凭授权码通过、授权人记为经理；超时退钟凭授权码通过；
     库里只存授权码摘要；敏感操作审计（放行 + 被拒）
  2. 制造异常：包房通电无会话（模拟继电器上报通电 40 分钟）、开台时长 vs 通电时长不符（装继电器的包房开台 60 分钟无通电）、
     钟单未入账（下钟后服务明细被冲销）、有点歌无有效开台（点歌后误开台取消）
  3. 日终：调试时钟拨过营业日 → 定时任务自动生成营业日报（汇总表）与 AI 日报并推送（模拟通道）→ 逐项核对数字
     （营收、收款方式、品类、包房、利用率、技师、会员、折扣、冲销、赠送、异常、授权）→ 手工重跑幂等（数字不变、不重复推送）
     → 异常处理状态重跑不丢 → 多门店汇总只含可访问门店
前提：后端用 backend/scripts/e2e/start_audit_server.sh 启动（48087、库 moozu_o、Redis 11、日终扫描 3 秒、调试时钟开启）。
数据库核对一项直接用 psql 读库：AUDIT_E2E_DB（默认 moozu_o）；本机 root 且没设 PGHOST 时用 su postgres。
用法：BASE_URL=http://localhost:48087 python3 -I backend/scripts/e2e/audit_report_e2e.py
"""
import datetime
import hashlib
import hmac
import json
import os
import random
import secrets
import shlex
import string
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor
from zoneinfo import ZoneInfo

BASE_URL = os.environ.get("BASE_URL", "http://localhost:48087")
BASE = BASE_URL + "/admin-api"
DB = os.environ.get("AUDIT_E2E_DB", "moozu_o")
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []

AUTH_REQUIRED = 1_113_000_000
AUTH_CODE_USED = 1_113_000_002
AUTH_GRANT_NOT_APPROVED = 1_113_000_011
SESSION_CANCEL_NEED_AUTH = 1_101_000_005
REFUND_NEED_AUTH = 1_103_002_007
HEADER_CODE = "X-Moozu-Auth-Code"
HEADER_GRANT = "X-Moozu-Auth-Grant"

CLERK_PERMS = ["trade:session:operate", "trade:session:query", "trade:bill:item", "trade:bill:settle",
               "clock:order:operate", "clock:board:query", "karaoke:queue:operate", "karaoke:queue:query",
               "audit:auth:request"]
MANAGER_PERMS = CLERK_PERMS + ["audit:auth:grant", "audit:auth:query", "audit:op-log:query", "audit:anomaly:query",
                               "audit:anomaly:handle", "audit:anomaly:run", "report:daily:query", "report:daily:generate",
                               "report:brand:query", "report:ai:query", "report:ai:generate", "clock:item:query",
                               "trade:sv:recharge", "trade:sv:query"]


def raw(method, path, token=None, tenant=None, store=None, body=None, headers=None, data=None):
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
    req = urllib.request.Request(BASE + path, data=data, method=method, headers=h)
    with urllib.request.urlopen(req, timeout=60) as resp:
        result = json.loads(resp.read())
    return result.get("code"), result.get("data"), result.get("msg")


def call(method, path, token=None, tenant=None, store=None, body=None, expect_code=0, headers=None):
    code, data, msg = raw(method, path, token, tenant, store, body, headers)
    if code != expect_code:
        raise AssertionError(f"{method} {path} 期望 code={expect_code}，实际 code={code} msg={msg}")
    return data


def check(name, condition, detail=""):
    if not condition:
        raise AssertionError(f"失败：{name} {detail}")
    PASSED.append(name)
    print(f"  ✓ {name}")


def key():
    return uuid.uuid4().hex


def parallel(n, fn):
    with ThreadPoolExecutor(max_workers=n) as pool:
        return list(pool.map(lambda i: fn(i), range(n)))


def psql(sql):
    cmd = ["psql", "-d", DB, "-tA", "-v", "ON_ERROR_STOP=1", "-c", sql]
    if os.geteuid() == 0 and not os.environ.get("PGHOST"):
        cmd = ["su", "postgres", "-c", " ".join(shlex.quote(c) for c in cmd)]
    p = subprocess.run(cmd, capture_output=True, text=True)
    return p.returncode, (p.stdout + p.stderr).strip()


def same(a, b):
    return str(a) == str(b)


# ==================== 模拟继电器（设备签名与 DeviceCrypto 同一算法，见 device_e2e.py） ====================

def device_sign(secret, code, store, ts, nonce, method, uri, body):
    text = "\n".join([code, str(store), str(ts), nonce, method.upper(), uri, hashlib.sha256(body).hexdigest()])
    return hmac.new(secret.encode(), text.encode(), hashlib.sha256).hexdigest()


class Relay:
    def __init__(self, tenant, store, cred):
        self.tenant, self.store = tenant, store
        self.code, self.secret = cred["deviceCode"], cred["secret"]

    def report_power(self, on):
        data = json.dumps({"reports": [{"reported": {"power": on}}]}).encode()
        uri = "/admin-api/device/channel/report"
        ts = int(time.time() * 1000)
        nonce = secrets.token_hex(12)
        sign = device_sign(self.secret, self.code, self.store, ts, nonce, "POST", uri, data)
        code, d, msg = raw("POST", "/device/channel/report", tenant=self.tenant, data=data, headers={
            "X-Device-Store": str(self.store), "X-Device-Id": self.code, "X-Device-Ts": str(ts),
            "X-Device-Nonce": nonce, "X-Device-Sign": sign})
        if code != 0:
            raise AssertionError(f"继电器 {self.code} 上报失败 code={code} msg={msg}")
        return d


def main():
    print(f"== 准备：开通品牌、两家门店、店员 / 店长、技师、提成规则、会员、继电器（后缀 {SUFFIX}）")
    platform = call("POST", "/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]

    def clock_advance(minutes):
        return call("POST", f"/trade/debug/clock/advance?minutes={minutes}", platform, 1)

    # 调试时钟拨到门店营业日切换（06:00）后 5 分钟，整个营业在同一营业日内
    call("POST", "/trade/debug/clock/reset", platform, 1)
    now_local = datetime.datetime.now(ZoneInfo("Asia/Shanghai"))
    target = now_local.replace(hour=6, minute=5, second=0, microsecond=0)
    if target <= now_local:
        target += datetime.timedelta(days=1)
    elapsed = int((target - now_local).total_seconds() // 60) + 1
    clock_advance(elapsed)
    biz = (target - datetime.timedelta(hours=6)).date().isoformat()

    menus = call("GET", "/system/menu/list", platform, 1)
    perm_id = {m["permission"]: m["id"] for m in menus if m.get("permission")}
    moozu_menus = {m["id"] for m in menus if m["id"] >= 900000}
    check("菜单 901300–901331 已由 Flyway 写入", {901300, 901301, 901302, 901310, 901320, 901322, 901330} <= moozu_menus)
    base_menus = call("GET", "/system/tenant-package/get?id=111", platform, 1)["menuIds"]
    package_id = call("POST", "/system/tenant-package/create", platform, 1, body={
        "name": f"防飞单-{SUFFIX}", "status": 0, "menuIds": sorted(set(base_menus) | moozu_menus)})
    tenant = call("POST", "/system/tenant/create", platform, 1, body={
        "name": f"防飞单测试{SUFFIX}", "contactName": "老板", "contactMobile": "13800000005", "status": 0,
        "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
        "username": f"boss{SUFFIX}", "password": "Boss@12345"})

    def login(username, password):
        return call("POST", "/system/auth/login", tenant=tenant, body={"username": username, "password": password})["accessToken"]

    boss = login(f"boss{SUFFIX}", "Boss@12345")
    entity = call("POST", "/store/legal-entity/save", boss, tenant, body={"name": "防飞单测试公司", "entityType": 1})
    store = call("POST", "/store/store/setup", boss, tenant, body={
        "legalEntityId": entity, "code": "O01", "name": "防飞单一店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "SPA", "count": 8}]}]})
    store2 = call("POST", "/store/store/setup", boss, tenant, body={
        "legalEntityId": entity, "code": "O02", "name": "防飞单二店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "SPA", "count": 2}]}]})
    R = [r["id"] for r in call("GET", "/store/room/list", boss, tenant, store)]

    def make_user(name, perms, staff_role):
        role = call("POST", "/system/role/create", boss, tenant, body={
            "name": name, "code": f"{name}_{SUFFIX}", "sort": 3, "status": 0})
        call("POST", "/system/permission/assign-role-menu", boss, tenant, body={
            "roleId": role, "menuIds": sorted({perm_id[p] for p in perms})})
        uid = call("POST", "/system/user/create", boss, tenant, body={
            "username": f"{name}{SUFFIX}", "nickname": name, "password": "Pass@123456"})
        call("POST", "/system/permission/assign-user-role", boss, tenant, body={"userId": uid, "roleIds": [role]})
        call("POST", "/store/staff/assign", boss, tenant, body={"storeId": store, "userId": uid, "staffRole": staff_role})
        return uid, login(f"{name}{SUFFIX}", "Pass@123456")

    clerk_id, clerk = make_user("clerk", CLERK_PERMS, "WAITER")
    mgr_id, mgr = make_user("mgr", MANAGER_PERMS, "STORE_MANAGER")

    def api(method, path, body=None, expect_code=0, token=None, store_id=None, headers=None):
        return call(method, path, token or boss, tenant, store_id or store, body, expect_code, headers)

    def api_raw(method, path, body=None, token=None, headers=None):
        return raw(method, path, token or boss, tenant, store, body, headers)

    def detail(sid):
        return api("GET", f"/trade/session/get?id={sid}")

    def open_room(room, guests, token=None, member=None):
        body = {"roomId": room, "guestCount": guests, "idempotencyKey": key()}
        if member:
            body["memberId"] = member
        return api("POST", "/trade/session/open", body, token=token or clerk)

    def add_item(sid, item_type, name, price, token=None, qty=1, headers=None, expect_code=0):
        return api("POST", "/trade/bill/add-item", {"sessionId": sid, "itemType": item_type, "name": name,
                                                    "quantity": qty, "unitPrice": price, "idempotencyKey": key()},
                   expect_code, token=token or clerk, headers=headers)

    def gen_code(ops, max_amount, **kw):
        body = {"opTypes": ops, "maxAmount": max_amount}
        body.update(kw)
        return api("POST", "/audit/auth/code/generate", body, token=mgr)

    # 技师与提成规则（提成 = 项目金额 × 等级系数 + 点钟 15 元）
    rule = {"ruleId": "o-commission", "version": 1, "effectiveFrom": "2026-01-01T00:00:00+08:00",
            "kind": "COMMISSION", "currency": "CNY",
            "levelTable": [{"level": "JUNIOR", "coefficientBps": 2000}, {"level": "SENIOR", "coefficientBps": 3000},
                           {"level": "MASTER", "coefficientBps": 4000}],
            "expressions": {"commission": "itemPrice * coefficientBps / 10000 + (requested ? 1500 : 0)"}}
    call("POST", "/trade/rule/publish", boss, tenant, body=rule)
    foot = api("POST", "/clock/item/save", {"code": "FOOT60", "name": "足疗 60 分钟", "category": "FOOT",
                                            "durationMinutes": 60, "price": 19800, "currency": "CNY",
                                            "commissionRuleId": "o-commission"})
    techs = {}
    for no, level in (("101", "SENIOR"), ("102", "JUNIOR")):
        uid = call("POST", "/system/user/create", boss, tenant, body={
            "username": f"t{no}{SUFFIX}", "nickname": f"技师{no}", "password": "Tech@12345"})
        call("POST", "/store/staff/assign", boss, tenant, body={"storeId": store, "userId": uid, "staffRole": "TECHNICIAN"})
        view = api("POST", "/clock/technician/save", {"userId": uid, "techNo": no, "name": f"{no}号", "level": level,
                                                      "skillItemIds": [foot["id"]]})
        techs[no] = view["technician"]["id"]
        api("POST", "/clock/rotation/work-status", {"technicianId": techs[no], "workStatus": "IDLE"})
    member = api("POST", "/member/open", {"mobile": "139" + str(random.randint(10_000_000, 99_999_999)),
                                          "nickname": "会员甲"})["member"]["id"]
    relay_r3 = Relay(tenant, store, api("POST", "/device/register", {"deviceCode": f"relay-r3-{SUFFIX}",
                                                                      "deviceType": "RELAY", "roomId": R[3]}))
    api("POST", "/device/register", {"deviceCode": f"relay-r4-{SUFFIX}", "deviceType": "RELAY", "roomId": R[4]})
    api("POST", "/karaoke/room/bind", {"roomId": R[1], "mode": "A_PLAYER_BOX", "providerCode": "MOCK"})
    check("准备完成：两家门店、店员（无授权权限）、店长（audit:auth:grant）、2 名技师、会员、2 个继电器", len(R) == 8)

    print("== 1. 折扣：超阈值无授权被拒 → 经理授权码通过 → 授权码只能用一次")
    s1 = open_room(R[0], 4)
    add_item(s1, "PRODUCT", "洋酒", 68800)
    add_item(s1, "ADJUST", "打折", -8000, expect_code=AUTH_REQUIRED)
    check("超阈值打折（80 元 > 50 元）无授权被拒", len(detail(s1)["items"]) == 1)
    add_item(s1, "ADJUST", "抹零", -500)
    check("阈值内折扣（5 元）无需授权", len(detail(s1)["items"]) == 2)
    code1 = gen_code(["DISCOUNT"], 10000, note="打八折")
    check("经理生成 8 位授权码（返回明文一次、绑定类型与上限）", len(code1["code"]) == 8 and code1["opTypes"] == "DISCOUNT"
          and code1["maxAmount"] == 10000, str(code1))
    add_item(s1, "ADJUST", "打折", -8000, headers={HEADER_CODE: code1["code"]})
    check("带经理授权码打折通过", any(i["amount"] == -8000 for i in detail(s1)["items"]))
    add_item(s1, "ADJUST", "再打折", -6000, headers={HEADER_CODE: code1["code"]}, expect_code=AUTH_CODE_USED)
    check("同一授权码再用被拒（只能用一次）", True)
    rc, out = psql(f"SELECT code_digest, status, used_by_user_id, used_amount FROM moozu_audit_auth_grant WHERE id = {code1['grantId']}")
    digest = out.split("|")[0] if rc == 0 else ""
    check("库里只存授权码摘要（64 位十六进制，不等于明文），已用、记使用人与金额",
          rc == 0 and len(digest) == 64 and code1["code"] not in out and out.endswith(f"|USED|{clerk_id}|8000"), out)
    grants = api("GET", f"/audit/auth/grant/list?businessDate={biz}", token=mgr)
    check("授权单列表不返回摘要和明文", grants and "codeDigest" not in json.dumps(grants) and code1["code"] not in json.dumps(grants))

    print("== 2. 冲销：同一授权码 8 个并发只成功 1 个；阈值内冲销无需授权")
    wines = [add_item(s1, "PRODUCT", f"红酒{i}", 6000) for i in range(8)]
    code2 = gen_code(["VOID_ITEM"], 100000)
    results = parallel(8, lambda i: api_raw("POST", "/trade/bill/void-item", {
        "itemId": wines[i]["id"], "idempotencyKey": key()}, token=clerk, headers={HEADER_CODE: code2["code"]}))
    ok = [r for r in results if r[0] == 0]
    check("8 个并发冲销用同一授权码：恰好 1 个成功，其余授权码已使用", len(ok) == 1
          and all(r[0] == AUTH_CODE_USED for r in results if r[0] != 0), str([(r[0], r[2]) for r in results]))
    small = add_item(s1, "PRODUCT", "小吃", 3000)
    api("POST", "/trade/bill/void-item", {"itemId": small["id"], "idempotencyKey": key()}, token=clerk)
    check("阈值内冲销（30 元）无需授权", True)

    print("== 3. 赠送：无授权被拒 → 远程审批 → 申请人重试通过 → 审批单只能用一次")
    add_item(s1, "PRODUCT", "赠送果盘", 0, expect_code=AUTH_REQUIRED)
    req = api("POST", "/audit/auth/remote/request", {"opType": "GIFT", "amount": 0, "refType": "SESSION", "refId": s1,
                                                     "reason": "老客生日送果盘"}, token=clerk)
    pending = api("GET", "/audit/auth/remote/pending", token=mgr)
    check("经理手机端看到待审批申请", any(same(p["id"], req["id"]) for p in pending))
    api("POST", "/audit/auth/remote/decide", {"id": req["id"], "approve": True, "note": "同意"}, token=mgr)
    check("申请人轮询到已批准", api("GET", f"/audit/auth/grant/get?id={req['id']}", token=clerk)["status"] == "APPROVED")
    add_item(s1, "PRODUCT", "赠送果盘", 0, headers={HEADER_GRANT: str(req["id"])})
    add_item(s1, "PRODUCT", "赠送果盘", 0, headers={HEADER_GRANT: str(req["id"])}, expect_code=AUTH_GRANT_NOT_APPROVED)
    check("凭远程审批赠送通过，审批单再用被拒", api("GET", f"/audit/auth/grant/get?id={req['id']}", token=mgr)["status"] == "USED")
    add_item(s1, "ADJUST", "店长折扣", -9000, token=mgr)
    check("店长本人（有 audit:auth:grant）直接打折，记本人授权", True)

    print("== 4. 误开台超时取消（有明细）：店员无越权权限，凭授权码取消，授权人记为经理；点歌后取消")
    s2 = open_room(R[1], 2)
    song = api("GET", f"/karaoke/song/search?roomId={R[1]}&pageSize=5")["list"][0]["songId"]
    api("POST", "/karaoke/queue/add", {"sessionId": s2, "songId": song, "idempotencyKey": key()}, token=clerk)
    add_item(s2, "PRODUCT", "啤酒", 3800)
    api("POST", "/trade/session/cancel", {"sessionId": s2, "reason": "客人走错房", "idempotencyKey": key()},
        token=clerk, expect_code=SESSION_CANCEL_NEED_AUTH)
    code3 = gen_code(["SESSION_CANCEL"], 10000, refType="SESSION", refId=s2)
    audit = api("POST", "/trade/session/cancel", {"sessionId": s2, "reason": "客人走错房", "idempotencyKey": key()},
                token=clerk, headers={HEADER_CODE: code3["code"]})
    check("凭授权码取消成功：标记越权、授权人为经理", audit["overridden"] and same(audit["authorizerUserId"], mgr_id), str(audit))

    print("== 5. 钟房：超时退钟凭授权码；下钟后服务明细被冲销（钟单未入账）")
    s3 = open_room(R[2], 2)
    seats = [x["id"] for x in api("GET", f"/clock/session/seats?sessionId={s3}")]
    o1 = api("POST", "/clock/order/dispatch", {"sessionId": s3, "seatId": seats[0], "itemId": foot["id"],
                                               "technicianId": techs["101"], "idempotencyKey": key()}, token=clerk)
    o2 = api("POST", "/clock/order/dispatch", {"sessionId": s3, "seatId": seats[1], "itemId": foot["id"],
                                               "technicianId": techs["102"], "idempotencyKey": key()}, token=clerk)
    api("POST", f"/clock/order/start?orderId={o1['id']}", token=clerk)
    api("POST", f"/clock/order/start?orderId={o2['id']}", token=clerk)
    clock_advance(15)
    api("POST", "/clock/order/cancel", {"orderId": o2["id"], "reason": "顾客不满意"}, token=clerk, expect_code=REFUND_NEED_AUTH)
    code4 = gen_code(["CLOCK_REFUND"], 50000)
    api("POST", "/clock/order/cancel", {"orderId": o2["id"], "reason": "顾客不满意"}, token=clerk,
        headers={HEADER_CODE: code4["code"]})
    check("上钟 15 分钟后退钟：无授权被拒，凭授权码通过", api("GET", f"/clock/order/get?id={o2['id']}")["order"]["status"] == "CANCELLED")
    clock_advance(45)
    api("POST", f"/clock/order/finish?orderId={o1['id']}", token=clerk)
    svc = [i for i in detail(s3)["items"] if i["itemType"] == "SERVICE"]
    check("下钟写账单服务明细 198 元", len(svc) == 1 and svc[0]["amount"] == 19800, str(svc))
    api("POST", "/trade/bill/void-item", {"itemId": svc[0]["id"], "idempotencyKey": key()}, token=mgr)
    commission = api("GET", f"/clock/order/get?id={o1['id']}")["commission"]["commissionAmount"]
    check("提成按规则（198 × 30% + 点钟 15 = 74.40）", commission == 7440, str(commission))

    print("== 6. 继电器：包房通电无会话 40 分钟；装继电器的包房开台 60 分钟没通电")
    relay_r3.report_power(True)
    clock_advance(40)
    relay_r3.report_power(False)
    ivs = api("GET", f"/device/power/intervals?businessDate={biz}&roomId={R[3]}")
    check("通电区间记录（无会话，约 40 分钟）", len(ivs) == 1 and ivs[0]["sessionId"] is None
          and 2390 <= ivs[0]["durationSeconds"] <= 2410, str(ivs))
    s4 = open_room(R[4], 3)
    add_item(s4, "PRODUCT", "茶水", 2000)
    clock_advance(60)

    print("== 7. 会员储值消费、结账；一间房营业日结束时仍未结清")
    s5 = open_room(R[5], 2, member=member)
    add_item(s5, "PRODUCT", "套餐", 20000)
    api("POST", "/trade/sv/recharge", {"memberId": member, "principal": 200000, "bonus": 0, "idempotencyKey": key()}, token=mgr)
    account = api("GET", f"/trade/sv/account?memberId={member}", token=mgr)

    def settle(sid, method="CASH", sv=None):
        bill = api("POST", f"/trade/bill/start-settle?sessionId={sid}", token=clerk)
        if bill["amountDue"] > 0:
            body = {"billId": bill["id"], "method": method, "amount": bill["amountDue"], "idempotencyKey": key()}
            if sv:
                body["svAccountId"] = sv
            api("POST", "/trade/bill/pay", body, token=clerk)
        return detail(sid)

    d5 = settle(s5, "STORED_VALUE", account["id"])
    d1 = settle(s1)
    d3 = settle(s3)
    d4 = settle(s4)
    s6 = open_room(R[6], 5)
    add_item(s6, "PRODUCT", "啤酒", 1500)
    check("4 张账单结清、1 间仍在消费", all(d["bill"]["status"] == "PAID" for d in (d1, d3, d4, d5)))

    print("== 8. 日终：调试时钟拨过营业日结束 + 60 分钟 → 定时任务自动生成日报与 AI 日报")
    virtual_now = datetime.datetime.now(ZoneInfo("Asia/Shanghai")) + datetime.timedelta(milliseconds=clock_advance(0))
    day_end_local = datetime.datetime.fromisoformat(biz).replace(tzinfo=ZoneInfo("Asia/Shanghai")) \
        + datetime.timedelta(days=1, hours=7, minutes=10)
    clock_advance(int((day_end_local - virtual_now).total_seconds() // 60) + 1)
    # 芋道租户列表缓存 1 分钟（新开的品牌最多约 2 分钟后进入定时任务的扫描范围）
    report = None
    for _ in range(180):
        view = api("GET", f"/report/daily/get?businessDate={biz}", token=mgr)
        if view["report"] is not None:
            report = view
            break
        time.sleep(1)
    check("定时任务在营业日结束后自动生成营业日报（第 1 次生成）", report is not None and report["report"]["generation"] == 1)
    ai = None
    for _ in range(20):
        ai = api("GET", f"/report/ai/get?businessDate={biz}", token=mgr)
        if ai is not None:
            break
        time.sleep(1)
    r = report["report"]
    dims = report["dims"]

    def dim(t, c):
        return next((d for d in dims if d["dimType"] == t and str(d["dimCode"]) == str(c)), None)

    print("== 9. 核对数字（按交易 / 钟房 / 会员接口逐项重算）")
    paid = [d1, d3, d4, d5]
    revenue = sum(d["bill"]["amountDue"] for d in paid)
    check("营收 = 4 张结清账单应收合计", r["revenue"] == revenue and r["paidBillCount"] == 4, f"{r['revenue']} vs {revenue}")
    check("客单价、客人数", r["avgBill"] == revenue // 4 and r["guestCount"] == 4 + 2 + 3 + 2, str(r["guestCount"]))
    check("开台 5（不含取消）、取消 1（授权取消 1）、未结清 1",
          r["sessionCount"] == 5 and r["cancelledSessionCount"] == 1 and r["cancelOverrideCount"] == 1
          and r["unpaidBillCount"] == 1, json.dumps({k: r[k] for k in ("sessionCount", "cancelledSessionCount", "unpaidBillCount")}))
    pays = {}
    for d in paid:
        for p in d["payments"]:
            pays[p["method"]] = pays.get(p["method"], 0) + p["amount"]
    check("收款方式：现金、储值分别合计", dim("PAY_METHOD", "CASH")["amount"] == pays["CASH"]
          and dim("PAY_METHOD", "STORED_VALUE")["amount"] == pays["STORED_VALUE"] == d5["bill"]["amountDue"], str(pays))
    cats, discount, voided, gifts = {}, 0, 0, 0
    for d in paid:
        by_id = {i["id"]: i for i in d["items"]}
        rev = {i["reversesItemId"] for i in d["items"] if i.get("reversesItemId")}
        for i in d["items"]:
            cat = i["itemType"]
            if cat == "VOID":
                orig = by_id[i["reversesItemId"]]
                cat = orig["itemType"]
                if cat in ("PRODUCT", "SERVICE", "ADJUST"):
                    voided += abs(i["amount"])
            elif cat == "DISCOUNT" or (cat == "ADJUST" and i["amount"] < 0):
                discount -= i["amount"]
            if i["itemType"] in ("PRODUCT", "SERVICE") and i["unitPrice"] == 0 and i["id"] not in rev:
                gifts += i["quantity"]
            cats[cat] = cats.get(cat, 0) + i["amount"]
    check("品类（冲销计入原品类）：商品、服务、房费、调整", all(dim("CATEGORY", c)["amount"] == v for c, v in cats.items())
          and dim("CATEGORY", "SERVICE")["amount"] == 0, str(cats))
    check("折扣 = 5 + 80 + 90 元；冲销 = 60 + 30 + 198 元；赠送 1",
          r["discountAmount"] == discount == 500 + 8000 + 9000 and r["voidAmount"] == voided == 6000 + 3000 + 19800
          and r["giftCount"] == gifts == 1, json.dumps({k: r[k] for k in ("discountAmount", "voidAmount", "giftCount")}))
    rooms_rev = {}
    for d in paid:
        last = max(d["occupancies"], key=lambda o: o["startAtUtc"])
        rooms_rev[last["roomId"]] = rooms_rev.get(last["roomId"], 0) + d["bill"]["amountDue"]
    check("包房营收归属", all(dim("ROOM", rid)["amount"] == v for rid, v in rooms_rev.items()), str(rooms_rev))
    start, end = r["dayStartUtc"], r["dayEndUtc"]
    occupied = {}
    for sid in (s1, s2, s3, s4, s5, s6):
        for o in detail(sid)["occupancies"]:
            a, b = max(o["startAtUtc"], start), min(o["endAtUtc"] or end, end)
            if b > a:
                occupied[o["roomId"]] = occupied.get(o["roomId"], 0) + (b - a) // 1000
    total_min = sum(v // 60 for v in occupied.values())
    check("包房占用分钟与利用率（8 间 × 1440 分钟）", r["roomCount"] == 8 and r["roomOccupiedMinutes"] == total_min
          and r["roomUtilizationBps"] == total_min * 10000 // (8 * 1440)
          and all(dim("ROOM", rid)["minutes"] == sec // 60 for rid, sec in occupied.items()),
          f"{r['roomOccupiedMinutes']} vs {total_min}")
    tech = dim("TECHNICIAN", techs["101"])
    check("技师业绩：101 号 1 个钟、写账 198、提成 74.40、60 分钟；退钟不计",
          tech and tech["qty"] == 1 and tech["amount"] == 19800 and tech["extraAmount"] == 7440 and tech["minutes"] == 60
          and r["clockCount"] == 1 and r["clockRevenue"] == 19800 and r["commissionAmount"] == 7440
          and dim("TECHNICIAN", techs["102"]) is None, str(tech))
    check("会员消费：1 单、1 位会员", r["memberBillCount"] == 1 and r["memberCount"] == 1
          and r["memberRevenue"] == d5["bill"]["amountDue"])
    check("点歌 1 首", r["songCount"] == 1)

    anomalies = api("GET", f"/audit/anomaly/list?businessDate={biz}", token=mgr)
    by_type = {a["anomalyType"]: a for a in anomalies}
    check("账实核对 4 类异常各 1 条", sorted(by_type) == ["CLOCK_NOT_BILLED", "POWER_NO_SESSION", "SESSION_POWER_MISMATCH",
                                                 "SONG_NO_SESSION"] and len(anomalies) == 4, str(sorted(by_type)))
    p = by_type["POWER_NO_SESSION"]
    check("通电无会话：高等级、包房、40 分钟、证据含区间", p["level"] == "HIGH" and same(p["roomId"], R[3]) and p["minutes"] == 40
          and json.loads(p["evidence"])["intervalId"] is not None and p["status"] == "OPEN", str(p))
    m = by_type["SESSION_POWER_MISMATCH"]
    ev = json.loads(m["evidence"])
    check("开台时长 vs 通电时长：60 分钟会话内未通电（中等级）", m["level"] == "MEDIUM" and same(m["sessionId"], s4)
          and ev["poweredSecondsInSession"] == 0 and ev["openSeconds"] >= 3600, str(ev))
    c = by_type["CLOCK_NOT_BILLED"]
    check("钟单未入账：高等级、金额 198、证据有冲销行", c["level"] == "HIGH" and c["amount"] == 19800 and same(c["refId"], o1["id"])
          and json.loads(c["evidence"])["reversalItemId"] is not None, str(c))
    sn = by_type["SONG_NO_SESSION"]
    check("有点歌无有效开台：会话已取消", same(sn["sessionId"], s2) and json.loads(sn["evidence"])["songCount"] == 1)
    check("日报异常统计：4 条、高等级 2 条、按类型分维度", r["anomalyCount"] == 4 and r["anomalyHighCount"] == 2
          and all(dim("ANOMALY_TYPE", t)["qty"] == 1 for t in by_type))

    ops = api("GET", f"/audit/auth/op-log/list?businessDate={biz}", token=mgr)
    allowed = [o for o in ops if o["result"] == "ALLOWED"]
    denied = [o for o in ops if o["result"] == "DENIED"]
    methods = sorted(o["authMethod"] + ":" + o["opType"] for o in allowed)
    check("敏感操作审计（放行）：授权码 4（折扣、冲销、取消、退钟）、远程审批 1（赠送）、本人 2（店长折扣、冲销服务）",
          methods == sorted(["CODE:DISCOUNT", "CODE:VOID_ITEM", "CODE:SESSION_CANCEL", "CODE:CLOCK_REFUND", "REMOTE:GIFT",
                             "SELF:DISCOUNT", "SELF:VOID_ITEM"]), str(methods))
    check("敏感操作审计（被拒）：无授权折扣、授权码重用、并发 7 个、无授权赠送、审批单重用、无授权取消",
          len(denied) == 12 and sum(1 for o in denied if o["denyCode"] == AUTH_CODE_USED) == 8
          and all(o["operatorUserId"] is not None for o in denied), str([(o["opType"], o["denyCode"]) for o in denied]))
    check("取消授权的审计：授权人为经理、带原因", any(o["opType"] == "SESSION_CANCEL" and same(o["authorizerUserId"], mgr_id)
                                         and o["reason"] == "客人走错房" for o in allowed))
    check("日报授权统计与审计一致", r["authCount"] == len(allowed) and r["authDeniedCount"] == len(denied))

    print("== 10. AI 日报：数字来自日报、模板拼亮点 / 异常 / 建议、推送到模拟通道")
    check("AI 日报已生成（规则模板）并推送（模拟通道，对象为店长）", ai is not None and ai["generator"] == "TEMPLATE"
          and ai["pushStatus"] == "SENT" and ai["pushChannel"] == "MOCK" and ai["pushCount"] == 1
          and str(mgr_id) in ai["pushTarget"], str({k: ai.get(k) for k in ("generator", "pushStatus", "pushTarget")} if ai else None))
    highlights = json.loads(ai["highlights"])
    money = f"{revenue // 100}.{revenue % 100:02d}"
    check("亮点含营收与单数（与日报一致）", f"营收 {money} CNY" in highlights[0] and "结清 4 单" in highlights[0], highlights[0])
    check("亮点含最高业绩技师", any("101 101号" in h and "1 个钟" in h for h in highlights), str(highlights))
    anomaly_lines = json.loads(ai["anomalies"])
    check("异常含高等级异常与被拒次数", any(l.startswith("[高]") for l in anomaly_lines)
          and any(f"{len(denied)} 次敏感操作" in l for l in anomaly_lines), str(anomaly_lines))
    suggestions = json.loads(ai["suggestions"])
    check("建议：核查高等级异常、检查继电器、核对钟单、关注取消后点歌、跟进未结清",
          any("2 条高等级异常" in s for s in suggestions) and any("继电器" in s for s in suggestions)
          and any("钟单" in s for s in suggestions) and any("点歌" in s for s in suggestions)
          and any("1 张账单未结清" in s for s in suggestions), str(suggestions))
    # 生成方式 / 回退原因 / 用量落库（D4）：服务端可用 moozu.audit.ai-generator=claude 且不配密钥 → 回退模板并记原因
    mode = ai.get("generationMode")
    uses = api("GET", f"/report/ai/usage-list?businessDate={biz}", token=mgr)
    if mode == "LLM_FALLBACK":
        check("启用大模型但无密钥：存档记“大模型回退规则模板”、回退原因、用量 0",
              "API 密钥" in (ai.get("fallbackReason") or "") and ai["inputTokens"] == 0 and ai["outputTokens"] == 0
              and not ai.get("aiModel"), str({k: ai.get(k) for k in ("generationMode", "fallbackReason", "inputTokens")}))
        check("用量逐次记录：没真正调用（不计费）、带回退原因",
              len(uses) >= 1 and all(u["apiCalled"] == 0 and u["generationMode"] == "LLM_FALLBACK"
                                     and "API 密钥" in u["fallbackReason"] for u in uses), str(uses)[:300])
    else:
        check("未启用大模型：生成方式 = 规则模板、无回退原因、无用量记录",
              mode == "TEMPLATE" and not ai.get("fallbackReason") and uses == [], str(mode))

    print("== 11. 处理异常 + 手工重跑：幂等（数字不变、处理状态保留、AI 日报不重复推送）")
    api("POST", "/audit/anomaly/handle", {"id": c["id"], "status": "CONFIRMED", "note": "已追回钟费"}, token=mgr)
    rerun = api("POST", f"/report/daily/day-end/run?businessDate={biz}", token=mgr)
    r2 = rerun["report"]
    same_numbers = all(r2[k] == r[k] for k in ("revenue", "paidBillCount", "discountAmount", "voidAmount", "roomOccupiedMinutes",
                                               "clockRevenue", "commissionAmount", "anomalyCount", "authCount", "authDeniedCount"))
    check("重跑：生成次数 +1，数字不变", r2["generation"] == r["generation"] + 1 and same_numbers)
    after = {a["anomalyType"]: a for a in api("GET", f"/audit/anomaly/list?businessDate={biz}", token=mgr)}
    check("重跑不新增异常、已处理状态保留", len(after) == 4 and after["CLOCK_NOT_BILLED"]["status"] == "CONFIRMED"
          and after["CLOCK_NOT_BILLED"]["handleNote"] == "已追回钟费")
    ai2 = api("GET", f"/report/ai/get?businessDate={biz}", token=mgr)
    check("AI 日报内容不变时不重复推送", ai2["pushCount"] == 1 and ai2["contentHash"] == ai["contentHash"])
    dims2 = api("GET", f"/report/daily/get?businessDate={biz}", token=mgr)["dims"]
    check("维度行整日重建、无重复", len(dims2) == len(dims))
    api("POST", f"/report/ai/push?businessDate={biz}", token=mgr)
    check("手工重新推送：次数 +1", api("GET", f"/report/ai/get?businessDate={biz}", token=mgr)["pushCount"] == 2)
    api("POST", f"/report/daily/generate?businessDate={(datetime.date.fromisoformat(biz) + datetime.timedelta(days=1)).isoformat()}",
        token=mgr, expect_code=1_113_002_000)
    check("营业日未结束不能生成日报", True)

    print("== 12. 多门店汇总：只含可访问门店；店员无报表权限")
    s_boss = call("GET", f"/report/brand/summary?from={biz}&to={biz}", boss, tenant)
    stores_seen = {str(x["storeId"]): x for x in s_boss["stores"]}
    check("老板（全部门店）看到两家门店（二店空日报也由定时任务生成）", set(stores_seen) == {str(store), str(store2)}
          and stores_seen[str(store)]["revenue"] == revenue and stores_seen[str(store2)]["revenue"] == 0, str(list(stores_seen)))
    check("按币种合计", len(s_boss["totals"]) == 1 and s_boss["totals"][0]["currency"] == "CNY"
          and s_boss["totals"][0]["revenue"] == revenue and s_boss["totals"][0]["storeCount"] == 2)
    s_mgr = call("GET", f"/report/brand/summary?from={biz}&to={biz}&storeIds={store}&storeIds={store2}", mgr, tenant)
    check("店长（只在一店任职）即使指定二店也只看到一店", [str(x["storeId"]) for x in s_mgr["stores"]] == [str(store)]
          and all(str(d["storeId"]) == str(store) for d in s_mgr["daily"]))
    u_boss = call("GET", f"/report/ai-usage/summary?from={biz}&to={biz}", boss, tenant)
    u_mgr = call("GET", f"/report/ai-usage/summary?from={biz}&to={biz}&storeIds={store}&storeIds={store2}", mgr, tenant)
    check("AI 用量（品牌级）：店长指定二店也只看到一店", all(str(d["storeId"]) == str(store) for d in u_mgr["days"])
          and all(str(d["storeId"]) == str(store) for d in u_mgr["stores"]), str(u_mgr)[:300])
    if mode == "LLM_FALLBACK":
        boss_stores = {str(x["storeId"]) for x in u_boss["stores"]}
        mine = [d for d in u_mgr["days"] if str(d["storeId"]) == str(store)]
        check("AI 用量：老板看到两家门店；一店次数含日终与重跑、全部回退、0 计费调用",
              boss_stores == {str(store), str(store2)} and len(mine) == 1 and mine[0]["attempts"] >= len(uses) + 1
              and mine[0]["fallbackCount"] == mine[0]["attempts"] and mine[0]["apiCalls"] == 0
              and "API 密钥" in mine[0]["lastFallbackReason"] and u_boss["total"]["attempts"] >= mine[0]["attempts"],
              str(u_boss)[:400])
    else:
        check("AI 用量：未启用大模型时为空", u_boss["days"] == [] and u_boss["total"]["attempts"] == 0)
    code, _, _ = raw("GET", f"/report/ai-usage/summary?from={biz}&to={biz}", clerk, tenant)
    check("店员没有 AI 日报权限查不了用量", code != 0, str(code))
    code, _, _ = raw("GET", f"/report/daily/get?businessDate={biz}", clerk, tenant, store)
    check("店员没有报表权限被拒", code != 0, str(code))
    code, _, _ = raw("GET", f"/report/daily/get?businessDate={biz}", mgr, tenant, store2)
    check("店长不能查未任职门店的日报", code != 0, str(code))

    call("POST", "/trade/debug/clock/reset", platform, 1)
    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    try:
        main()
    except (AssertionError, urllib.error.URLError) as e:
        print(f"\n✗ {e}")
        try:
            raw("POST", "/trade/debug/clock/reset", call("POST", "/system/auth/login", tenant=1, body={
                "username": "admin", "password": "admin123"})["accessToken"], 1)
        except Exception:
            pass
        sys.exit(1)
