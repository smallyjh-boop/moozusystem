#!/usr/bin/env python3
"""
包房服务 + 预订 + 企业挂账端到端验收（PostgreSQL）：
  菜单（品牌商品 / 规格、门店上下架 / 售罄 / 门店价）、包房小程序码（短码、换码即失效）、顾客扫码换统一会话令牌 room-token（未开台拒绝、伪造 / 换租户拒绝）、
  顾客下单写入当前账单（幂等、并发同键只一单、并发不同键全部写入）、出品单按档口拆分、员工代下单、只能看自己包房、
  结账后令牌失效；呼叫服务（连按去重、接单 / 完成、超时标记、房态叠加 CALL / CALL_TIMEOUT）；
  存取酒（按手机号 / 会员、脱敏、并发取酒不超取、过期 / 延期 / 处理、台账、门店隔离）；
  预订（同包房重叠被拒、并发抢同一包房只成功一个、数据库排他约束兜底、房型容量、房态"预订将至"、线上定金模拟通道 + 回调验签、
  到店转开台、定金抵扣账单、取消退定金、超时自动释放记爽约并没收定金）；
  企业挂账（额度、签单人、额度不足、并发挂账不超额、同键并发只一笔、月结对账单幂等、还款核销、超还拒绝、逾期暂停挂账）；
  租户隔离（品牌 B 看不到 / 用不了品牌 A 的单位、令牌、二维码、支付回调）；对账平衡。

前提：服务已在 BASE_URL 启动，开启调试时钟（moozu.debug.clock-enabled=true）与模拟支付（moozu.debug.mock-payment-enabled=true，
moozu.service.mock-pay-secret 与 SERVICE_E2E_MOCK_PAY_SECRET 一致，默认开发值）。
排他约束一项直接用 psql 写库：SERVICE_E2E_DB（默认 moozu）；本机 root 且没设 PGHOST 时用 su postgres 执行 psql。
用法：BASE_URL=http://127.0.0.1:48084 SERVICE_E2E_DB=moozu_l python3 -I scripts/e2e/service_e2e.py
"""
import datetime
import hashlib
import hmac
import json
import time
import os
import random
import shlex
import string
import subprocess
import sys
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor
from zoneinfo import ZoneInfo

BASE = os.environ.get("BASE_URL", "http://localhost:48080") + "/admin-api"
DB = os.environ.get("SERVICE_E2E_DB", "moozu")
MOCK_PAY_SECRET = os.environ.get("SERVICE_E2E_MOCK_PAY_SECRET", "dev-only-mock-pay-secret")
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
TZ = ZoneInfo("Asia/Shanghai")
PASSED = []

# 错误码
SKU_UNAVAILABLE = 1_110_000_005
SKU_SOLD_OUT = 1_110_000_006
GUEST_TOKEN_INVALID = 1_110_001_002
# 顾客会话令牌（Q3 起统一由 moozu-module-app 签发：扫包房小程序码 → room-token）
ROOM_TOKEN_INVALID = 1_114_000_001
TOKEN_TENANT_MISMATCH = 1_114_000_005
ROOM_NOT_OPEN = 1_114_000_006
SCENE_REVOKED = 1_114_001_002
GUEST_SESSION_CLOSED = 1_110_001_003
SESSION_NOT_OPEN = 1_110_002_002
CALL_TYPE_INVALID = 1_110_003_000
CALL_STATUS_INVALID = 1_110_003_002
WINE_NOT_EXISTS = 1_110_004_001
WINE_TAKE_FAILED = 1_110_004_002
RESERVATION_NOT_EXISTS = 1_110_005_000
RESERVATION_ROOM_CONFLICT = 1_110_005_002
RESERVATION_TYPE_FULL = 1_110_005_003
RESERVATION_ROOM_REQUIRED = 1_110_005_005
RESERVATION_ROOM_TYPE_MISMATCH = 1_110_005_006
RESERVATION_EXPIRED = 1_110_005_007
DEPOSIT_STATUS_INVALID = 1_110_005_008
DEPOSIT_CALLBACK_INVALID = 1_110_005_010
CORP_NOT_EXISTS = 1_110_006_000
CORP_SIGNER_INVALID = 1_110_006_003
CORP_CREDIT_EXCEEDED = 1_110_006_004
CORP_OVERDUE = 1_110_006_006
CORP_REPAY_EXCEEDED = 1_110_006_007
CORP_LIMIT_BELOW_USED = 1_110_006_011
BILL_OVERPAY = 1_101_001_003
FORBIDDEN = 403

STORE_MENUS = [900000, 900001, 900002, 900003, 900010, 900011, 900012, 900013, 900020, 900021, 900022, 900023,
               900030, 900031, 900032, 900140, 900141, 900142]
TRADE_MENUS = [900100, 900101, 900102, 900103, 900104, 900110, 900111, 900120, 900143, 900144]
MAP_MENUS = [900600, 900601, 900610, 900620, 900621, 900622]
MEMBER_MENUS = list(range(900400, 900408))
# 901013（包房二维码）已在 V3.6.1 下线，改用小程序码（901400–901402）
APP_MENUS = [901400, 901401, 901402]
SERVICE_MENUS = [901000, 901001, 901002, 901003, 901010, 901011, 901012, 901020, 901021, 901030, 901031,
                 901032, 901040, 901041, 901042, 901050, 901051, 901052, 901053, 901054]


def raw(method, path, token=None, tenant=None, store=None, body=None, headers=None):
    h = {"Content-Type": "application/json"}
    if token:
        h["Authorization"] = "Bearer " + token
    if tenant:
        h["tenant-id"] = str(tenant)
    if store:
        h["store-id"] = str(store)
    if headers:
        h.update(headers)
    data = json.dumps(body).encode() if body is not None else None
    url = (BASE[:-len("/admin-api")] + path) if path.startswith("/app-api/") else BASE + path
    req = urllib.request.Request(url, data=data, method=method, headers=h)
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


def sign(ref, amount):
    return hmac.new(MOCK_PAY_SECRET.encode(), f"{ref}|{amount}".encode(), hashlib.sha256).hexdigest()


def main():
    print(f"== 准备：开通两个品牌、建门店、菜单（后缀 {SUFFIX}）")
    platform = call("POST", "/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]

    def clock_advance(minutes):
        call("POST", f"/trade/debug/clock/advance?minutes={minutes}", platform, 1)

    # 调试时钟拨到门店营业日切换（06:00）后 5 分钟，整个演练（除最后的跨日项）落在同一营业日
    call("POST", "/trade/debug/clock/reset", platform, 1)
    now_local = datetime.datetime.now(TZ)
    target = now_local.replace(hour=6, minute=5, second=0, microsecond=0)
    if target <= now_local:
        target += datetime.timedelta(days=1)
    clock_advance(int((target - now_local).total_seconds() // 60) + 1)
    business_date = (target - datetime.timedelta(hours=6)).date()

    base_menus = call("GET", "/system/tenant-package/get?id=111", platform, 1)["menuIds"]
    package_id = call("POST", "/system/tenant-package/create", platform, 1, body={
        "name": f"包房服务-{SUFFIX}", "status": 0,
        "menuIds": sorted(set(base_menus) | set(STORE_MENUS) | set(TRADE_MENUS) | set(MAP_MENUS) | set(MEMBER_MENUS) | set(SERVICE_MENUS) | set(APP_MENUS) | {901700, 901701})})

    def new_brand(tag, mobile):
        t = call("POST", "/system/tenant/create", platform, 1, body={
            "name": f"包房服务{tag}{SUFFIX}", "contactName": "老板", "contactMobile": mobile, "status": 0,
            "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
            "username": f"boss{tag}{SUFFIX}", "password": "Boss@12345"})
        tok = call("POST", "/system/auth/login", tenant=t, body={"username": f"boss{tag}{SUFFIX}", "password": "Boss@12345"})["accessToken"]
        return t, tok

    tenant, boss = new_brand("a", "13800000011")
    tenant_b, boss_b = new_brand("b", "13800000012")
    entity = call("POST", "/store/legal-entity/save", boss, tenant, body={"name": "包房服务测试公司", "entityType": 1})
    store = call("POST", "/store/store/setup", boss, tenant, body={
        "legalEntityId": entity, "code": "L01", "name": "包房服务一店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 12}, {"roomType": "SPA", "count": 2}]}]})
    store2 = call("POST", "/store/store/setup", boss, tenant, body={
        "legalEntityId": entity, "code": "L02", "name": "包房服务二店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 2}]}]})
    entity_b = call("POST", "/store/legal-entity/save", boss_b, tenant_b, body={"name": "品牌B公司", "entityType": 1})
    store_b = call("POST", "/store/store/setup", boss_b, tenant_b, body={
        "legalEntityId": entity_b, "code": "B01", "name": "品牌B店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 2}]}]})

    def api(method, path, body=None, expect_code=0, store_id=None, token=None):
        return call(method, path, token or boss, tenant, store_id or store, body, expect_code)

    def brand(method, path, body=None, expect_code=0):
        return call(method, path, boss, tenant, None, body, expect_code)

    rooms = api("GET", "/store/room/list")
    ktv = [r["id"] for r in rooms if r["roomType"] == "KTV_MEDIUM"]
    spa = [r["id"] for r in rooms if r["roomType"] == "SPA"]
    room_no = {r["id"]: r["roomNo"] for r in rooms}
    rooms2 = [r["id"] for r in api("GET", "/store/room/list", store_id=store2)]

    def open_session(room_id, store_id=None):
        return api("POST", "/trade/session/open", {"roomId": room_id, "guestCount": 4, "idempotencyKey": key()}, store_id=store_id)

    def session_detail(session_id, store_id=None):
        return api("GET", f"/trade/session/get?id={session_id}", store_id=store_id)

    def room_status(room_id):
        data = api("GET", "/store/room-status/list")
        return next(r for r in data["rooms"] if r["roomId"] == room_id), data["serverTime"]

    def server_now_local():
        _, ms = room_status(ktv[0])
        return datetime.datetime.fromtimestamp(ms / 1000, TZ).replace(tzinfo=None)

    # ==================== 1. 菜单 ====================
    print("== 1. 菜单：品牌商品 / 规格，门店上下架、售罄、门店价")
    drinks = brand("POST", "/service/menu/category/save", {"name": "酒水", "sort": 1, "status": 0})
    snacks = brand("POST", "/service/menu/category/save", {"name": "小吃", "sort": 2, "status": 0})
    beer = brand("POST", "/service/menu/product/save", {
        "categoryId": drinks["id"], "code": "BEER", "name": "啤酒", "unit": "瓶", "station": "BAR", "currency": "CNY",
        "specs": [{"specName": "单瓶", "price": 1500}, {"specName": "整打", "price": 15000, "sort": 1}]})
    fruit = brand("POST", "/service/menu/product/save", {
        "categoryId": snacks["id"], "code": "FRUIT", "name": "果盘", "station": "KITCHEN", "currency": "CNY",
        "specs": [{"specName": "标准", "price": 6800}]})
    tissue = brand("POST", "/service/menu/product/save", {
        "categoryId": snacks["id"], "code": "TISSUE", "name": "纸巾", "station": "NONE", "currency": "CNY",
        "specs": [{"specName": "标准", "price": 200}]})
    sku = {"beer1": beer["skus"][0]["id"], "beer12": beer["skus"][1]["id"], "fruit": fruit["skus"][0]["id"],
           "tissue": tissue["skus"][0]["id"]}
    check("品牌菜单：商品带规格与品牌价", len(brand("GET", "/service/menu/product/list")) == 3
          and beer["skus"][1]["price"] == 15000)
    api("POST", "/service/store-menu/set", {"skuId": sku["fruit"], "priceOverride": 5800})
    api("POST", "/service/store-menu/set", {"skuId": sku["tissue"], "onShelf": False})
    api("POST", "/service/store-menu/set", {"skuId": sku["beer12"], "soldOut": True}, store_id=store2)

    def menu_items(store_id=None):
        return {i["skuId"]: i for c in api("GET", "/service/store-menu", store_id=store_id) for i in c["items"]}

    m1, m2 = menu_items(), menu_items(store2)
    check("一店：果盘门店价 58 元覆盖品牌价 68 元", m1[sku["fruit"]]["price"] == 5800 and m1[sku["fruit"]]["brandPrice"] == 6800)
    check("一店：纸巾下架后不在可售菜单", sku["tissue"] not in m1)
    check("二店：整打售罄（显示但标售罄），价格仍是品牌价；一店不受影响",
          m2[sku["beer12"]]["soldOut"] and m2[sku["fruit"]]["price"] == 6800 and not m1[sku["beer12"]]["soldOut"]
          and sku["tissue"] in m2)

    # ==================== 2. 包房码与扫码（统一顾客会话令牌） ====================
    print("== 2. 包房小程序码（短码、换码即失效）与顾客扫码换统一会话令牌 room-token")
    r1, r2 = ktv[0], ktv[1]
    qr1 = api("POST", "/app/scene/room", {"roomId": r1})
    check("包房码 = 32 位以内短码（随机，不含可伪造的签名字段）", len(qr1["scene"]) <= 32 and qr1["roomId"] == r1)

    def scan(scene, tenant_id=None, expect_code=0):
        return call("POST", "/app-api/customer/room/enter", None, tenant_id or tenant, None, {"scene": scene}, expect_code)

    scan(qr1["scene"], expect_code=ROOM_NOT_OPEN)
    check("包房未开台时扫码被拒", True)
    s1 = open_session(r1)
    s2 = open_session(r2)
    g1 = scan(qr1["scene"])
    check("开台后扫码拿到会话令牌（门店名、包房号）", g1["roomToken"].startswith("r.") and g1["room"]["roomNo"] == room_no[r1]
          and g1["room"]["storeName"] == "包房服务一店")
    forged = qr1["scene"][:-4] + ("aaaa" if not qr1["scene"].endswith("aaaa") else "bbbb")
    scan(forged, expect_code=1_114_001_000)
    check("改动过的包房码被拒（库里只存摘要，猜不中）", True)
    scan(qr1["scene"], tenant_id=tenant_b, expect_code=TOKEN_TENANT_MISMATCH)
    check("品牌 A 的包房码在品牌 B 的租户下无效", True)
    g_old = scan(qr1["scene"])
    rotated = api("POST", "/app/scene/room/rotate", {"roomId": r1})
    scan(qr1["scene"], expect_code=SCENE_REVOKED)
    call("GET", "/service/guest/orders", None, tenant, None, None, ROOM_TOKEN_INVALID, {"room-token": g_old["roomToken"]})
    g1 = scan(rotated["scene"])
    check("换码后旧码立即失效、扫旧码拿到的令牌也失效，新码可用", g1["roomToken"] != g_old["roomToken"])
    g2 = scan(api("POST", "/app/scene/room", {"roomId": r2})["scene"])
    T1 = {"room-token": g1["roomToken"]}
    T2 = {"room-token": g2["roomToken"]}

    def guest(method, path, headers, body=None, expect_code=0, tenant_id=None):
        return call(method, "/service/guest" + path, None, tenant_id or tenant, None, body, expect_code, headers)

    # ==================== 3. 扫码点单 ====================
    print("== 3. 顾客下单写入当前账单（幂等、并发）、出品单、员工代下单、只能看自己包房")
    gm = {i["skuId"]: i for c in guest("GET", "/menu", T1) for i in c["items"]}
    check("顾客看到本店可售菜单（门店价、无下架商品）", gm[sku["fruit"]]["price"] == 5800 and sku["tissue"] not in gm)
    k1 = key()[:32]
    o1 = guest("POST", "/order", T1, {"lines": [{"skuId": sku["beer1"], "quantity": 2}, {"skuId": sku["fruit"], "quantity": 1}],
                                      "remark": "少冰", "idempotencyKey": k1})
    items = session_detail(s1)["items"]
    check("下单写入当前账单：2 条明细，啤酒 2×15、果盘 58", o1["totalAmount"] == 8800 and len(items) == 2
          and sorted(i["amount"] for i in items) == [3000, 5800] and all(i["itemType"] == "PRODUCT" for i in items))
    again = guest("POST", "/order", T1, {"lines": [{"skuId": sku["beer1"], "quantity": 2}], "idempotencyKey": k1})
    check("同一幂等键重试返回同一单，不重复写账", again["orderId"] == o1["orderId"] and len(session_detail(s1)["items"]) == 2)
    views = api("GET", f"/service/order/list-by-session?sessionId={s1}")
    tickets = api("GET", "/service/ticket/list")
    mine = [t for t in tickets if str(t["orderId"]) == str(o1["orderId"])]
    check("出品单按档口拆分：吧台（啤酒）一张、厨房（果盘）一张，含包房号与备注",
          sorted(t["station"] for t in mine) == ["BAR", "KITCHEN"]
          and all(room_no[r1] in t["content"] and "少冰" in t["content"] for t in mine) and len(views) == 1)
    same = key()[:32]
    res = parallel(8, lambda i: raw("POST", "/service/guest/order", None, tenant, None,
                                    {"lines": [{"skuId": sku["beer1"], "quantity": 1}], "idempotencyKey": same}, T1))
    ids = {r[1]["orderId"] for r in res if r[0] == 0}
    check("8 个并发请求同一幂等键：全部成功且只产生一张点单、一条账单明细",
          len(ids) == 1 and all(r[0] == 0 for r in res) and len(session_detail(s1)["items"]) == 3, str(res[:2]))
    res = parallel(6, lambda i: raw("POST", "/service/guest/order", None, tenant, None,
                                    {"lines": [{"skuId": sku["beer1"], "quantity": 1}], "idempotencyKey": key()[:32]}, T1))
    check("6 个并发不同幂等键：6 张点单全部写入账单", all(r[0] == 0 for r in res) and len(session_detail(s1)["items"]) == 9)
    api("POST", "/service/store-menu/set", {"skuId": sku["beer1"], "soldOut": True})
    guest("POST", "/order", T1, {"lines": [{"skuId": sku["beer1"], "quantity": 1}], "idempotencyKey": key()[:32]},
          expect_code=SKU_SOLD_OUT)
    api("POST", "/service/store-menu/set", {"skuId": sku["beer1"], "soldOut": False})
    guest("POST", "/order", T1, {"lines": [{"skuId": sku["tissue"], "quantity": 1}], "idempotencyKey": key()[:32]},
          expect_code=SKU_UNAVAILABLE)
    check("售罄、已下架的商品不能点", True)
    staff = api("POST", "/service/order/place", {"sessionId": s1, "lines": [{"skuId": sku["fruit"], "quantity": 1}],
                                                 "idempotencyKey": key()})
    check("员工代下单同一路径（STAFF，写账 + 厨房出品单）", staff["order"]["channel"] == "STAFF"
          and staff["tickets"][0]["station"] == "KITCHEN" and len(session_detail(s1)["items"]) == 10)
    fruit_item = next(i for i in session_detail(s1)["items"] if str(i["id"]) == str(staff["lines"][0]["billItemId"]))
    check("点单写账明细关联商品编号（SVC_PRODUCT + 商品编号，次卡按编号匹配用），金额不变",
          fruit_item["refType"] == "SVC_PRODUCT" and str(fruit_item["refId"]) == str(fruit["product"]["id"])
          and fruit_item["amount"] == 5800, str({k: fruit_item.get(k) for k in ("refType", "refId", "amount")}))
    guest("POST", "/order", T2, {"lines": [{"skuId": sku["beer1"], "quantity": 3}], "idempotencyKey": key()[:32]})
    o_r1 = guest("GET", "/orders", T1)
    o_r2 = guest("GET", "/orders", T2)
    check("令牌只能看自己包房的点单（1 号房 9 单含代下单，2 号房 1 单）", len(o_r1) == 9 and len(o_r2) == 1
          and o_r2[0]["totalAmount"] == 4500)
    guest("GET", "/orders", T1, tenant_id=tenant_b, expect_code=ROOM_TOKEN_INVALID)
    guest("GET", "/orders", {"room-token": "r.1." + "x" * 32}, expect_code=ROOM_TOKEN_INVALID)
    guest("GET", "/orders", {}, expect_code=GUEST_TOKEN_INVALID)
    check("令牌换到品牌 B 的租户下无效；伪造令牌无效；不带令牌被拒", True)
    code, _, _ = raw("POST", "/service/order/place", boss, tenant, store2,
                     {"sessionId": s1, "lines": [{"skuId": sku["beer1"], "quantity": 1}], "idempotencyKey": key()})
    check("二店上下文给一店的会话代下单被拒（会话不在本店）", code == SESSION_NOT_OPEN)

    # ==================== 4. 呼叫服务 ====================
    print("== 4. 呼叫服务：去重、接单 / 完成、超时标记、房态叠加")
    c_water = guest("POST", "/call", T1, {"callType": "WATER", "note": "热水"})
    c_water2 = guest("POST", "/call", T1, {"callType": "WATER"})
    c_bill = guest("POST", "/call", T1, {"callType": "BILL"})
    guest("POST", "/call", T1, {"callType": "DANCE"}, expect_code=CALL_TYPE_INVALID)
    check("连按同类型呼叫返回同一条；不同类型各一条；非法类型被拒",
          c_water["callId"] == c_water2["callId"] and c_bill["callId"] != c_water["callId"])
    res = parallel(6, lambda i: raw("POST", "/service/guest/call", None, tenant, None, {"callType": "WAITER"}, T2))
    check("6 个并发叫服务员只产生一条呼叫（部分唯一索引兜底）", len({r[1]["callId"] for r in res if r[0] == 0}) == 1
          and all(r[0] == 0 for r in res))
    active = api("GET", "/service/call/active")
    st, _ = room_status(r1)
    check("门店呼叫列表有 3 条未完成；房态叠加 CALL", len(active) == 3 and "CALL" in st["overlays"]
          and "CALL_TIMEOUT" not in st["overlays"])
    clock_advance(6)
    active = api("GET", "/service/call/active")
    st, _ = room_status(r1)
    check("超过 5 分钟未接单：打超时标记，房态 CALL_TIMEOUT", all(c["timedOut"] for c in active)
          and "CALL_TIMEOUT" in st["overlays"])
    api("POST", f"/service/call/accept?id={c_water['callId']}")
    done = api("POST", f"/service/call/done?id={c_water['callId']}")
    api("POST", f"/service/call/accept?id={c_water['callId']}", expect_code=CALL_STATUS_INVALID)
    cancelled = guest("POST", f"/call/cancel?callId={c_bill['callId']}", T1)
    st, _ = room_status(r1)
    check("接单 → 完成；已完成不能再接；顾客撤回买单呼叫；1 号房不再显示呼叫",
          done["status"] == "DONE" and cancelled["status"] == "CANCELLED" and "CALL" not in st["overlays"])
    guest("POST", f"/call/cancel?callId={res[0][1]['callId']}", T1, expect_code=1_110_003_001)
    check("不能撤回别的包房的呼叫", True)

    # ==================== 5. 存取酒 ====================
    print("== 5. 存取酒：手机号 / 会员、脱敏、并发取酒、门店隔离")
    w = api("POST", "/service/wine/deposit", {"mobile": "13900001111", "productName": "轩尼诗 VSOP", "unit": "瓶",
                                              "quantity": 3, "photoUrl": "https://oss.example.invalid/w1.jpg",
                                              "idempotencyKey": key()})
    check("按手机号存酒：默认 30 天到期、只返回脱敏手机号、写存入台账", w["mobileMasked"] == "139****1111"
          and w["wine"]["remaining"] == 3 and w["wine"]["expireDate"] == str(business_date + datetime.timedelta(days=30))
          and w["logs"][0]["action"] == "DEPOSIT" and "13900001111" not in json.dumps(w))
    found = api("GET", "/service/wine/search?mobile=13900001111")
    check("按手机号查到存酒", [x["wine"]["id"] for x in found] == [w["wine"]["id"]])
    api("POST", "/service/wine/take", {"wineId": w["wine"]["id"], "quantity": 1, "sessionId": s1, "idempotencyKey": key()})
    res = parallel(5, lambda i: raw("POST", "/service/wine/take", boss, tenant, store,
                                    {"wineId": w["wine"]["id"], "quantity": 1, "idempotencyKey": key()}))
    ok = [r for r in res if r[0] == 0]
    after = api("GET", f"/service/wine/get?id={w['wine']['id']}")
    check("剩 2 瓶时 5 个并发取 1 瓶：恰好成功 2 个，剩余 0、状态已取完、台账 4 条",
          len(ok) == 2 and all(r[0] == WINE_TAKE_FAILED for r in res if r[0] != 0)
          and after["wine"]["remaining"] == 0 and after["wine"]["status"] == "TAKEN" and len(after["logs"]) == 4)
    api("GET", f"/service/wine/get?id={w['wine']['id']}", store_id=store2, expect_code=WINE_NOT_EXISTS)
    check("二店看不到一店的存酒（存哪取哪）", api("GET", "/service/wine/search?mobile=13900001111", store_id=store2) == [])
    member_id = call("POST", "/member/open", boss, tenant, store, {"mobile": "13900002222", "nickname": "存酒会员"})["member"]["id"]
    w2 = api("POST", "/service/wine/deposit", {"memberId": member_id, "productName": "茅台", "quantity": 1,
                                               "expireDate": str(business_date), "idempotencyKey": key()})
    w3 = api("POST", "/service/wine/deposit", {"mobile": "13900002222", "productName": "红酒", "quantity": 2,
                                               "expireDate": str(business_date), "idempotencyKey": key()})
    check("按会员存酒；按手机号存酒时自动关联到本品牌会员", w2["wine"]["memberId"] == member_id
          and w3["wine"]["memberId"] == member_id and w2["mobileMasked"] == "139****2222")

    # ==================== 6. 预订 ====================
    print("== 6. 预订：重叠、并发、排他约束、房型容量、预订将至、定金、到店、抵扣、取消、爽约")
    now = server_now_local()

    def t(minutes):
        return (now + datetime.timedelta(minutes=minutes)).replace(second=0, microsecond=0).isoformat()

    def reserve(room_id=None, room_type=None, start=30, end=150, deposit=0, mobile="13700001111", expect_code=0, k=None):
        body = {"roomId": room_id, "roomType": room_type, "startLocal": t(start), "endLocal": t(end), "guestName": "王先生",
                "guestCount": 6, "mobile": mobile, "depositAmount": deposit, "idempotencyKey": k or key()}
        return api("POST", "/service/reservation/create", body, expect_code)

    r3, r4, r5 = ktv[2], ktv[3], ktv[4]
    rv = reserve(r3, deposit=10000)
    check("预订指定包房：定金待付、保留到开始后 15 分钟、只返回脱敏手机号", rv["reservation"]["status"] == "BOOKED"
          and rv["reservation"]["depositStatus"] == "PENDING" and rv["mobileMasked"] == "137****1111"
          and rv["startLocal"].startswith(t(30)[:16]))
    reserve(r3, start=120, end=200, expect_code=RESERVATION_ROOM_CONFLICT)
    reserve(r3, start=150, end=200)
    check("同一包房时段重叠被拒；首尾相接（[开始, 结束)）可以", True)
    st, _ = room_status(r3)
    check("房态：1 小时内有预订的空闲包房显示预订 + RESERVATION_SOON", st["baseStatus"] == "RESERVED"
          and "RESERVATION_SOON" in st["overlays"])
    res = parallel(8, lambda i: raw("POST", "/service/reservation/create", boss, tenant, store, {
        "roomId": r4, "startLocal": t(60 + i), "endLocal": t(180), "guestName": f"并发{i}", "mobile": "13700002222",
        "idempotencyKey": key()}))
    check("8 个并发预订同一包房重叠时段：只成功 1 个，其余 RESERVATION_ROOM_CONFLICT",
          sum(1 for r in res if r[0] == 0) == 1 and all(r[0] == RESERVATION_ROOM_CONFLICT for r in res if r[0] != 0),
          str([r[0] for r in res]))
    st_utc = (now.replace(tzinfo=TZ) + datetime.timedelta(minutes=40)).astimezone(datetime.timezone.utc).strftime("%Y-%m-%d %H:%M:%S")
    rc, out = psql(f"INSERT INTO moozu_svc_reservation (id, tenant_id, store_id, reservation_no, room_id, room_type, guest_name, "
                   f"business_date, start_utc, end_utc, hold_until_utc, status, currency, deposit_status, idempotency_key) VALUES "
                   f"(9{random.randint(10**15, 10**16 - 1)}, {tenant}, {store}, 'DBX{SUFFIX}', {r3}, 'KTV_MEDIUM', 'x', "
                   f"'{business_date}', '{st_utc}', '{st_utc}'::timestamp + interval '1 hour', '{st_utc}', 'BOOKED', 'CNY', "
                   f"'NONE', 'dbx{SUFFIX}')")
    check("绕过应用直接写库：同包房重叠预订被数据库排他约束拒绝", rc != 0 and ("exclusion" in out.lower() or "ex_moozu_svc_reservation_room_slot" in out), out)
    reserve(room_type="SPA", start=300, end=400)
    reserve(room_type="SPA", start=330, end=420)
    reserve(room_type="SPA", start=350, end=380, expect_code=RESERVATION_TYPE_FULL)
    check("只订房型：SPA 共 2 间，重叠的第 3 个预订被拒（房型已订满）", True)
    type_only = reserve(room_type="KTV_MEDIUM", start=20, end=100, deposit=5000, mobile="13700003333")
    # 线上定金：模拟通道 + 回调验签
    dep = api("POST", "/service/reservation/deposit/collect", {"reservationId": rv["reservation"]["id"], "method": "ONLINE"})
    ref = dep["paymentRef"]
    check("线上收定金：模拟通道返回支付单号与支付链接", ref.startswith("MOCK-") and dep["payUrl"])
    cb = {"paymentRef": ref, "amount": 10000, "sign": "0" * 64}
    call("POST", "/service/debug/mock-pay/callback", None, tenant, None, cb, DEPOSIT_CALLBACK_INVALID)
    cb["sign"] = sign(ref, 10000)
    call("POST", "/service/debug/mock-pay/callback", None, tenant_b, None, cb, DEPOSIT_CALLBACK_INVALID)
    call("POST", "/service/debug/mock-pay/callback", None, tenant, None, {**cb, "amount": 9999, "sign": sign(ref, 9999)},
         DEPOSIT_CALLBACK_INVALID)
    paid = call("POST", "/service/debug/mock-pay/callback", None, tenant, None, cb)
    again = call("POST", "/service/debug/mock-pay/callback", None, tenant, None, cb)
    check("回调：签名错 / 换租户 / 金额不符都被拒；正确回调定金记已收，重复回调幂等",
          paid["depositStatus"] == "PAID" and again["depositStatus"] == "PAID")
    api("POST", "/service/reservation/arrive", {"reservationId": type_only["reservation"]["id"]},
        expect_code=RESERVATION_ROOM_REQUIRED)
    api("POST", "/service/reservation/arrive", {"reservationId": type_only["reservation"]["id"], "roomId": spa[0]},
        expect_code=RESERVATION_ROOM_TYPE_MISMATCH)
    arrived_t = api("POST", "/service/reservation/arrive", {"reservationId": type_only["reservation"]["id"], "roomId": r5})
    check("只订房型的到店须指定同房型包房；到店转开台", arrived_t["reservation"]["status"] == "ARRIVED"
          and arrived_t["reservation"]["roomId"] == r5 and arrived_t["reservation"]["sessionId"])
    arrived = api("POST", "/service/reservation/arrive", {"reservationId": rv["reservation"]["id"]})
    again = api("POST", "/service/reservation/arrive", {"reservationId": rv["reservation"]["id"]})
    rs = arrived["reservation"]["sessionId"]
    st, _ = room_status(r3)
    check("指定包房的预订到店转开台（重试得到同一会话），房态变为使用中",
          again["reservation"]["sessionId"] == rs and st["sessionId"] == rs and st["baseStatus"] == "KTV")
    api("POST", "/trade/bill/add-item", {"sessionId": rs, "itemType": "PRODUCT", "name": "套餐", "quantity": 1,
                                         "unitPrice": 30000, "idempotencyKey": key()})
    bill = api("POST", f"/trade/bill/start-settle?sessionId={rs}")
    applied = api("POST", "/service/reservation/deposit/apply", {"reservationId": rv["reservation"]["id"],
                                                                "billId": bill["id"], "idempotencyKey": key()})
    api("POST", "/service/reservation/deposit/apply", {"reservationId": rv["reservation"]["id"], "billId": bill["id"],
                                                       "idempotencyKey": key()}, expect_code=DEPOSIT_STATUS_INVALID)
    rest = bill["amountDue"] - 10000
    api("POST", "/trade/bill/pay", {"billId": bill["id"], "method": "CASH", "amount": rest, "idempotencyKey": key()})
    d = session_detail(rs)
    check("定金抵扣账单（RSV_DEPOSIT 收款 100 元，只能抵一次），余款现金结清",
          applied["method"] == "RSV_DEPOSIT" and applied["amount"] == 10000 and d["bill"]["status"] == "PAID"
          and api("GET", f"/service/reservation/get?id={rv['reservation']['id']}")["reservation"]["depositStatus"] == "APPLIED")
    rc_cash = reserve(ktv[5], start=200, end=260, deposit=8000, mobile="13700004444")
    api("POST", "/service/reservation/deposit/collect", {"reservationId": rc_cash["reservation"]["id"], "method": "CASH"})
    cancelled = api("POST", "/service/reservation/cancel", {"reservationId": rc_cash["reservation"]["id"], "reason": "改期",
                                                            "refundDeposit": True})
    reserve(ktv[5], start=200, end=260, mobile="13700004444")
    check("取消预订：现金定金退还（REFUNDED），包房时段释放可再订", cancelled["reservation"]["status"] == "CANCELLED"
          and cancelled["reservation"]["depositStatus"] == "REFUNDED")
    ns = reserve(ktv[6], start=5, end=60, deposit=6000, mobile="13700005555")
    api("POST", "/service/reservation/deposit/collect", {"reservationId": ns["reservation"]["id"], "method": "CASH"})
    clock_advance(25)
    st, _ = room_status(ktv[6])
    got = api("GET", f"/service/reservation/get?id={ns['reservation']['id']}")
    api("POST", "/service/reservation/arrive", {"reservationId": ns["reservation"]["id"]}, expect_code=RESERVATION_EXPIRED)
    check("超过保留时间未到店：自动释放记爽约、没收定金，房态不再显示预订，不能再到店",
          got["reservation"]["status"] == "NO_SHOW" and got["reservation"]["depositStatus"] == "FORFEITED"
          and st["baseStatus"] == "IDLE" and "RESERVATION_SOON" not in st["overlays"])
    check("爽约次数按手机号统计", api("GET", "/service/reservation/no-show-count?mobile=13700005555") == 1)
    api("GET", f"/service/reservation/get?id={ns['reservation']['id']}", store_id=store2, expect_code=RESERVATION_NOT_EXISTS)
    check("二店看不到一店的预订", True)

    # C1：并房——被并入会话的"已到店"预订，在主会话结清时一并完成
    now2 = server_now_local()

    def t2(minutes):
        return (now2 + datetime.timedelta(minutes=minutes)).replace(second=0, microsecond=0).isoformat()

    def reserve2(room_id, mobile, store_id=None):
        return api("POST", "/service/reservation/create", {
            "roomId": room_id, "startLocal": t2(5), "endLocal": t2(90), "guestName": "并房客", "guestCount": 4,
            "mobile": mobile, "depositAmount": 0, "idempotencyKey": key()}, store_id=store_id)

    mr = reserve2(ktv[8], "13700006666")
    m_arr = api("POST", "/service/reservation/arrive", {"reservationId": mr["reservation"]["id"]})
    src_session = m_arr["reservation"]["sessionId"]
    main_session = open_session(ktv[9])
    api("POST", "/trade/session/merge", {"targetSessionId": main_session, "sourceSessionId": src_session})
    api("POST", "/trade/bill/add-item", {"sessionId": main_session, "itemType": "PRODUCT", "name": "果盘", "quantity": 1,
                                         "unitPrice": 5000, "idempotencyKey": key()})
    mbill = api("POST", f"/trade/bill/start-settle?sessionId={main_session}")
    api("POST", "/trade/bill/pay", {"billId": mbill["id"], "method": "CASH", "amount": mbill["amountDue"] - mbill["paidAmount"],
                                    "idempotencyKey": key()})
    done = None
    for _ in range(20):
        done = api("GET", f"/service/reservation/get?id={mr['reservation']['id']}")["reservation"]
        if done["status"] == "COMPLETED":
            break
        time.sleep(0.3)
    check("C1：并房后主会话结清，被并入会话的已到店预订也改为 COMPLETED（释放时段）",
          done["status"] == "COMPLETED" and "并房" in (done.get("releaseReason") or ""), str(done))
    again_rsv = reserve2(ktv[8], "13700006666")
    check("C1：并入会话原包房的预订时段已释放，可再订", again_rsv["reservation"]["status"] == "BOOKED")
    api("POST", "/service/reservation/cancel", {"reservationId": again_rsv["reservation"]["id"], "reason": "测试完毕",
                                                "refundDeposit": False})

    # C1：品牌级爽约次数（按全局账号 = 手机号盲索引，统计本品牌所有门店）
    ns2 = reserve2(rooms2[1], "13700005555", store_id=store2)
    api("POST", "/service/reservation/no-show", {"reservationId": ns2["reservation"]["id"], "reason": "电话未接",
                                                 "force": True}, store_id=store2)
    st1 = api("GET", "/service/reservation/no-show-stats?mobile=13700005555")
    st2 = api("GET", "/service/reservation/no-show-stats?mobile=13700005555", store_id=store2)
    check("C1：品牌爽约次数跨门店统计（一店本店 1 / 品牌 2，二店本店 1 / 品牌 2）",
          st1 == {"storeCount": 1, "brandCount": 2} and st2 == {"storeCount": 1, "brandCount": 2}, f"{st1} {st2}")
    stb = call("GET", "/service/reservation/no-show-stats?mobile=13700005555", boss_b, tenant_b, store_b)
    check("C1：别的品牌查同一手机号爽约次数为 0（只统计本品牌）", stb == {"storeCount": 0, "brandCount": 0}, str(stb))
    check("C1：没有预订记录的手机号为 0",
          api("GET", "/service/reservation/no-show-stats?mobile=13799990000") == {"storeCount": 0, "brandCount": 0})

    # ==================== 7. 企业挂账 ====================
    print("== 7. 企业挂账：额度、签单人、并发不超额、月结、还款核销")
    corp = brand("POST", "/service/corp/customer/save", {"code": "ACME", "name": "某某科技有限公司", "creditLimit": 15000,
                                                         "currency": "CNY", "termDays": 30, "contactName": "李经理",
                                                         "contactMobile": "13600001111"})
    cid = corp["customer"]["id"]
    signer = brand("POST", "/service/corp/signer/save", {"customerId": cid, "name": "李经理", "mobile": "13600001111"})
    stopped = brand("POST", "/service/corp/signer/save", {"customerId": cid, "name": "离职员工", "status": 1})
    check("挂账单位：额度 150 元、可用 150、联系人手机号脱敏", corp["available"] == 15000
          and corp["contactMobileMasked"] == "136****1111" and signer["mobileMasked"] == "136****1111")
    # 1 号房（顾客点单的那间）结账：部分挂账 + 现金
    bill1 = api("POST", f"/trade/bill/start-settle?sessionId={s1}")
    guest("POST", "/order", T1, {"lines": [{"skuId": sku["beer1"], "quantity": 1}], "idempotencyKey": key()[:32]},
          expect_code=GUEST_SESSION_CLOSED)
    api("POST", "/service/order/place", {"sessionId": s1, "lines": [{"skuId": sku["beer1"], "quantity": 1}],
                                         "idempotencyKey": key()}, expect_code=SESSION_NOT_OPEN)
    check("进入结账后：顾客令牌下单被拒、员工代下单也被拒", True)

    def charge(bill_id, amount, customer=cid, signer_id=None, expect_code=0, k=None, store_id=None):
        return api("POST", "/service/corp/charge-bill", {"billId": bill_id, "customerId": customer,
                                                         "signerId": signer_id or signer["id"], "amount": amount,
                                                         "idempotencyKey": k or key()}, expect_code, store_id=store_id)

    charge(bill1["id"], 20000, expect_code=CORP_CREDIT_EXCEEDED)
    brand("POST", "/service/corp/customer/save", {"id": cid, "code": "ACME", "name": "某某科技有限公司", "creditLimit": 50000,
                                                  "currency": "CNY", "termDays": 30, "contactName": "李经理"})
    charge(bill1["id"], 1000, signer_id=stopped["id"], expect_code=CORP_SIGNER_INVALID)
    p1 = charge(bill1["id"], 20000)
    api("POST", "/trade/bill/pay", {"billId": bill1["id"], "method": "CASH", "amount": bill1["amountDue"] - 20000,
                                    "idempotencyKey": key()})
    c1 = brand("GET", f"/service/corp/customer/get?id={cid}")
    check("超额度被拒、调高额度到 500 后挂账 200 元 + 现金结清；停用签单人被拒；已用额度 200",
          p1["method"] == "CORPORATE_CREDIT" and c1["customer"]["usedAmount"] == 20000 and c1["available"] == 30000
          and session_detail(s1)["bill"]["status"] == "PAID")
    # 并发：额度 100 元，6 张账单各挂 30 元 → 最多 3 笔成功
    corp2 = brand("POST", "/service/corp/customer/save", {"code": "MINI", "name": "小额单位", "creditLimit": 10000,
                                                          "currency": "CNY", "termDays": 30})
    cid2 = corp2["customer"]["id"]
    signer2 = brand("POST", "/service/corp/signer/save", {"customerId": cid2, "name": "张总"})
    bills = []
    for i in range(6):
        sid_ = open_session(ktv[7 + i % 5] if i < 5 else spa[1])
        api("POST", "/trade/bill/add-item", {"sessionId": sid_, "itemType": "PRODUCT", "name": "酒水", "quantity": 1,
                                             "unitPrice": 5000, "idempotencyKey": key()})
        bills.append(api("POST", f"/trade/bill/start-settle?sessionId={sid_}")["id"])
    res = parallel(6, lambda i: raw("POST", "/service/corp/charge-bill", boss, tenant, store, {
        "billId": bills[i], "customerId": cid2, "signerId": signer2["id"], "amount": 3000, "idempotencyKey": key()}))
    okc = sum(1 for r in res if r[0] == 0)
    c2 = brand("GET", f"/service/corp/customer/get?id={cid2}")
    ch2 = brand("GET", f"/service/corp/charge/list?customerId={cid2}")
    check("6 个并发挂账各 30 元、额度 100 元：恰好 3 笔成功，已用 90 元 = 挂账合计，其余额度不足",
          okc == 3 and c2["customer"]["usedAmount"] == 9000 and sum(c["amount"] for c in ch2) == 9000 and len(ch2) == 3
          and all(r[0] == CORP_CREDIT_EXCEEDED for r in res if r[0] != 0), str([r[0] for r in res]))
    same = key()
    failed_bill = next(bills[i] for i in range(6) if res[i][0] != 0)
    brand("POST", "/service/corp/customer/save", {"id": cid2, "code": "MINI", "name": "小额单位", "creditLimit": 20000,
                                                  "currency": "CNY", "termDays": 30})
    res = parallel(6, lambda i: raw("POST", "/service/corp/charge-bill", boss, tenant, store, {
        "billId": failed_bill, "customerId": cid2, "signerId": signer2["id"], "amount": 2000, "idempotencyKey": same}))
    check("同一幂等键 6 个并发挂账：只记一笔收款、一笔挂账",
          len({r[1]["id"] for r in res if r[0] == 0}) == 1 and all(r[0] == 0 for r in res)
          and len(brand("GET", f"/service/corp/charge/list?customerId={cid2}")) == 4
          and brand("GET", f"/service/corp/customer/get?id={cid2}")["customer"]["usedAmount"] == 11000)
    brand("POST", "/service/corp/customer/save", {"id": cid2, "code": "MINI", "name": "小额单位", "creditLimit": 5000,
                                                  "currency": "CNY", "termDays": 30}, expect_code=CORP_LIMIT_BELOW_USED)
    check("额度不能调到低于已用额度", True)
    # 月结对账单 + 还款核销
    period = business_date.strftime("%Y-%m")
    stmt = brand("POST", f"/service/corp/statement/generate?customerId={cid2}&period={period}")
    stmt2 = brand("POST", f"/service/corp/statement/generate?customerId={cid2}&period={period}")
    check("月结对账单：4 笔 110 元，到期日 = 月末 + 30 天；重复生成幂等",
          stmt["statement"]["chargeCount"] == 4 and stmt["statement"]["chargeAmount"] == 11000
          and stmt2["statement"]["chargeAmount"] == 11000 and len(stmt2["charges"]) == 4
          and stmt["statement"]["status"] == "OPEN")
    rk = key()
    rp = brand("POST", "/service/corp/repay", {"customerId": cid2, "amount": 4500, "method": "TRANSFER",
                                               "reference": "BANK-001", "idempotencyKey": rk})
    rp2 = brand("POST", "/service/corp/repay", {"customerId": cid2, "amount": 4500, "idempotencyKey": rk})
    after = brand("GET", f"/service/corp/statement/get?id={stmt['statement']['id']}")
    check("还款 45 元：按挂账先后核销（30 + 15），释放额度；同键重放不重复",
          [a["amount"] for a in rp["allocations"]] == [3000, 1500] and rp2["repayment"]["id"] == rp["repayment"]["id"]
          and rp["customer"]["customer"]["usedAmount"] == 6500 and after["statement"]["settledAmount"] == 4500)
    brand("POST", "/service/corp/repay", {"customerId": cid2, "amount": 7000, "idempotencyKey": key()},
          expect_code=CORP_REPAY_EXCEEDED)
    brand("POST", "/service/corp/repay", {"customerId": cid2, "amount": 6500, "idempotencyKey": key()})
    after = brand("GET", f"/service/corp/statement/get?id={stmt['statement']['id']}")
    check("超过未还挂账的还款被拒；还清后对账单结清、已用额度 0",
          after["statement"]["status"] == "SETTLED" and after["statement"]["settledAmount"] == 11000
          and brand("GET", f"/service/corp/customer/get?id={cid2}")["customer"]["usedAmount"] == 0)
    # 租户隔离
    call("GET", f"/service/corp/customer/get?id={cid}", boss_b, tenant_b, None, None, CORP_NOT_EXISTS)
    b_room = call("GET", "/store/room/list", boss_b, tenant_b, store_b)[0]["id"]
    b_sess = call("POST", "/trade/session/open", boss_b, tenant_b, store_b, {"roomId": b_room, "idempotencyKey": key()})
    call("POST", "/trade/bill/add-item", boss_b, tenant_b, store_b, {"sessionId": b_sess, "itemType": "PRODUCT", "name": "x",
                                                                     "quantity": 1, "unitPrice": 1000, "idempotencyKey": key()})
    b_bill = call("POST", f"/trade/bill/start-settle?sessionId={b_sess}", boss_b, tenant_b, store_b)
    call("POST", "/service/corp/charge-bill", boss_b, tenant_b, store_b, {"billId": b_bill["id"], "customerId": cid,
                                                                         "signerId": signer["id"], "amount": 500,
                                                                         "idempotencyKey": key()}, CORP_NOT_EXISTS)
    check("品牌 B 看不到、也挂不了品牌 A 的挂账单位", len(call("GET", "/service/corp/customer/list", boss_b, tenant_b)) == 0)
    call("GET", "/service/menu/product/list", boss_b, tenant_b)
    check("品牌 B 看不到品牌 A 的菜单", call("GET", "/service/menu/product/list", boss_b, tenant_b) == [])

    # ==================== 8. 对账 ====================
    report = api("GET", f"/trade/reconcile/daily?businessDate={business_date}")
    check("每日对账平衡（挂账、定金抵扣作为收款方式计入已收）", report["balanced"] if "balanced" in report
          else not report["mismatches"], str(report.get("mismatches")))

    # ==================== 9. 跨日：存酒过期、挂账逾期 ====================
    print("== 9. 跨日：存酒过期 / 延期 / 处理，挂账逾期暂停")
    od = brand("POST", "/service/corp/customer/save", {"code": "LATE", "name": "逾期单位", "creditLimit": 100000,
                                                       "currency": "CNY", "termDays": 0})
    od_signer = brand("POST", "/service/corp/signer/save", {"customerId": od["customer"]["id"], "name": "赵总"})
    s_od = open_session(ktv[0])
    api("POST", "/trade/bill/add-item", {"sessionId": s_od, "itemType": "PRODUCT", "name": "酒水", "quantity": 1,
                                         "unitPrice": 2000, "idempotencyKey": key()})
    b_od = api("POST", f"/trade/bill/start-settle?sessionId={s_od}")
    charge(b_od["id"], 1000, customer=od["customer"]["id"], signer_id=od_signer["id"])
    brand("POST", f"/service/corp/statement/generate?customerId={od['customer']['id']}&period={period}")
    # 拨到下个月 2 日（对账单到期日 = 月末 + 0 天，已逾期）
    nxt = (business_date.replace(day=28) + datetime.timedelta(days=5)).replace(day=2)
    clock_advance(int((datetime.datetime.combine(nxt, datetime.time(10, 0)) - server_now_local()).total_seconds() // 60))
    charge(b_od["id"], 500, customer=od["customer"]["id"], signer_id=od_signer["id"], expect_code=CORP_OVERDUE)
    brand("POST", "/service/corp/repay", {"customerId": od["customer"]["id"], "amount": 1000, "idempotencyKey": key()})
    charge(b_od["id"], 500, customer=od["customer"]["id"], signer_id=od_signer["id"])
    check("有逾期未结清的月结对账单时暂停挂账；还清后恢复", True)
    expired = api("GET", f"/service/wine/search?memberId={member_id}")
    st_map = {x["wine"]["id"]: x["wine"]["status"] for x in expired}
    check("到期日已过的存酒转为过期（查询时收敛，写过期台账）", st_map[w2["wine"]["id"]] == "EXPIRED"
          and st_map[w3["wine"]["id"]] == "EXPIRED")
    api("POST", "/service/wine/take", {"wineId": w3["wine"]["id"], "quantity": 1, "idempotencyKey": key()},
        expect_code=WINE_TAKE_FAILED)
    ext = api("POST", "/service/wine/extend", {"wineId": w3["wine"]["id"], "expireDate": str(nxt + datetime.timedelta(days=30))})
    api("POST", "/service/wine/take", {"wineId": w3["wine"]["id"], "quantity": 1, "idempotencyKey": key()})
    disp = api("POST", "/service/wine/dispose", {"wineId": w2["wine"]["id"], "reason": "过期 30 天未取，报损"})
    logs3 = api("GET", f"/service/wine/get?id={w3['wine']['id']}")["logs"]
    check("过期不能取；延期后可取；过期酒处理（DISPOSED），台账完整：存入 → 过期 → 延期 → 取酒",
          ext["wine"]["status"] == "STORED" and disp["wine"]["status"] == "DISPOSED"
          and [x["action"] for x in logs3] == ["DEPOSIT", "EXPIRE", "EXTEND", "TAKE"])
    ledger = api("GET", f"/service/wine/ledger?businessDate={business_date}")
    check("门店存取酒台账按营业日可查（存入 3、取酒 3）", len(ledger) >= 6)

    # 复位调试时钟（上面拨过一个多月），免得影响在同一实例上接着跑的其他端到端
    call("POST", "/trade/debug/clock/reset", platform, 1)
    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    try:
        main()
    except AssertionError as e:
        print(f"\n✗ {e}\n已通过 {len(PASSED)} 项", file=sys.stderr)
        sys.exit(1)
