#!/usr/bin/env python3
"""
B2 接口补全端到端验收：
  1. 账单按营业日列表（/trade/bill/page）：状态、包房筛选、分页；别的门店 / 别的品牌查不到
  2. 支付单 / 退款单 / 团购核销按营业日分页（/pay/order/page、/pay/refund/page、/pay/groupon/page）：筛选；跨店、跨品牌隔离
  3. 可退余额（/pay/refund/refundable、/pay/refund/list-by-bill）：从未退过款的收款直接查也返回全额可退；
     同一笔收款并发部分退款 + 并发查询不超退；退完后可退为 0
  4. 预订手动标记爽约（/service/reservation/no-show）：必填原因；未过保留时间不强制被拒、无强制权限被拒、经理强制成功；
     已过保留时间可直接标记；定金按配置没收 / 退回；写审计（/service/reservation/audit/list）；无权限 403；别的门店看不到审计
  5. 点歌权限（/app-api/karaoke/control-permission）：门店配置 BOUND_MEMBER 时匿名顾客无权、切歌 / 删歌 / 置顶接口被拒，仍可点歌
  6. 平台菜单：芋道基线"支付订单 / 退款订单"（142 / 136）已停用隐藏，moozu 收银页面菜单正常

前提：后端已启动（参照 start_platform_server.sh，B2 用 48087 / 库 moozu_b2 / Redis 11），开启调试时钟
     （moozu.debug.clock-enabled=true）与 application-local 的模拟支付通道 / 团购调试接口。
用法：BASE_URL=http://127.0.0.1:48087 python3 -I backend/scripts/e2e/api_gaps_b2_e2e.py
"""
import datetime
import json
import os
import random
import string
import sys
import urllib.error
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor
from zoneinfo import ZoneInfo

BASE_URL = os.environ.get("BASE_URL", "http://127.0.0.1:48087")
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
TZ = ZoneInfo("Asia/Shanghai")
PASSED = []

REFUND_EXCEEDS = 1_111_003_003
REFUND_NOTHING = 1_111_003_008
RESERVATION_STATUS_INVALID = 1_110_005_004
RESERVATION_NOT_EXISTS = 1_110_005_000
RESERVATION_NO_SHOW_NOT_DUE = 1_110_005_013
RESERVATION_NO_SHOW_REASON_REQUIRED = 1_110_005_014
RESERVATION_NO_SHOW_FORCE_DENIED = 1_110_005_015
KARAOKE_CONTROL_DENIED = 1_114_004_000
BAD_REQUEST = 400
FORBIDDEN = 403

FORFEIT = "service.reservation.forfeitDepositOnNoShow"
KARAOKE = "karaoke.guest.controlPermission"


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
    url = BASE_URL + (path if path.startswith("/app-api/") else "/admin-api" + path)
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
        return list(pool.map(fn, range(n)))


def main():
    print(f"== 准备：两个品牌（A 两家门店、B 一家），套餐含全部 moozu 菜单（后缀 {SUFFIX}）")
    platform = call("POST", "/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]

    def clock_advance(minutes):
        call("POST", f"/trade/debug/clock/advance?minutes={minutes}", platform, 1)

    # 调试时钟拨到门店营业日切换（06:00）后 5 分钟，整个演练落在同一营业日
    call("POST", "/trade/debug/clock/reset", platform, 1)
    now_local = datetime.datetime.now(TZ)
    target = now_local.replace(hour=6, minute=5, second=0, microsecond=0)
    if target <= now_local:
        target += datetime.timedelta(days=1)
    clock_advance(int((target - now_local).total_seconds() // 60) + 1)

    menus = call("GET", "/system/menu/list", platform, 1)
    menu_by_id = {int(m["id"]): m for m in menus}
    print("== 6. 平台菜单")
    check("芋道基线「支付订单 / 退款订单」菜单已停用并隐藏（不删除）",
          all(menu_by_id[i]["status"] == 1 and menu_by_id[i]["visible"] is False for i in (136, 142)),
          str([(menu_by_id[i]["name"], menu_by_id[i]["status"], menu_by_id[i]["visible"]) for i in (136, 142)]))
    check("moozu 收银支付单 / 退款菜单正常（同 component 只剩 moozu 的）",
          menu_by_id[901101]["status"] == 0 and menu_by_id[901120]["status"] == 0
          and [m["id"] for m in menus if m.get("component") == "pay/order/index" and m["status"] == 0] == [menu_by_id[901101]["id"]])
    check("预订标记爽约 / 强制标记爽约按钮权限已登记（901700 / 901701）",
          menu_by_id[901700]["permission"] == "service:reservation:no-show"
          and menu_by_id[901701]["permission"] == "service:reservation:no-show-force")

    base_menus = call("GET", "/system/tenant-package/get?id=111", platform, 1)["menuIds"]
    moozu_menus = [int(m["id"]) for m in menus if int(m["id"]) >= 900000]
    package_id = call("POST", "/system/tenant-package/create", platform, 1, body={
        "name": f"B2-{SUFFIX}", "status": 0, "menuIds": sorted(set(base_menus) | set(moozu_menus))})

    def new_brand(tag, codes):
        t = call("POST", "/system/tenant/create", platform, 1, body={
            "name": f"B2接口{tag}{SUFFIX}", "contactName": "老板", "contactMobile": "13800000011", "status": 0,
            "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
            "username": f"b2boss{tag}{SUFFIX}", "password": "Boss@12345"})
        tok = call("POST", "/system/auth/login", tenant=t, body={"username": f"b2boss{tag}{SUFFIX}", "password": "Boss@12345"})["accessToken"]
        entity = call("POST", "/store/legal-entity/save", tok, t, body={"name": f"B2公司{tag}", "entityType": 1})
        ids = []
        for code in codes:
            ids.append(call("POST", "/store/store/setup", tok, t, body={
                "legalEntityId": entity, "code": code, "name": f"B2测试店{code}", "timezone": "Asia/Shanghai",
                "currency": "CNY", "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 12}]}]}))
        return t, tok, ids

    tenant, boss, (store, store2) = new_brand("A", ("BA1", "BA2"))
    tenant_b, boss_b, (store_b,) = new_brand("B", ("BB1",))

    def api(method, path, body=None, expect_code=0, store_id=None, token=None, headers=None):
        return call(method, path, token or boss, tenant, store_id or store, body, expect_code, headers)

    def brand(method, path, body=None, expect_code=0):
        return call(method, path, boss, tenant, None, body, expect_code)

    def debug(path, body):
        return call("POST", "/pay/debug/mock/" + path, platform, 1, body=body)

    rooms = api("GET", "/store/room/list")
    room_ids = [r["id"] for r in rooms]
    room_no = {r["id"]: r["roomNo"] for r in rooms}
    room_iter = iter(room_ids)
    rooms2 = [r["id"] for r in api("GET", "/store/room/list", store_id=store2)]
    rooms_b = [r["id"] for r in call("GET", "/store/room/list", boss_b, tenant_b, store_b)]

    def open_bill(goods, room_id=None, store_id=None, token=None, tenant_id=None):
        t, tk, s = tenant_id or tenant, token or boss, store_id or store
        sid = call("POST", "/trade/session/open", tk, t, s, {"roomId": room_id or next(room_iter), "guestCount": 2,
                                                            "idempotencyKey": key()})
        call("POST", "/trade/bill/add-item", tk, t, s, {"sessionId": sid, "itemType": "PRODUCT", "name": "果盘",
                                                         "quantity": 1, "unitPrice": goods, "idempotencyKey": key()})
        return call("POST", f"/trade/bill/start-settle?sessionId={sid}", tk, t, s), sid

    def cash(bill, amount):
        return api("POST", "/trade/bill/pay", {"billId": bill["id"], "method": "CASH", "amount": amount, "idempotencyKey": key()})

    # 商户配置（模拟通道）
    wx_mch, mt_poi = f"19{SUFFIX}01", f"mt-{SUFFIX}"
    api("POST", "/pay/merchant/save", {"channel": "WECHAT", "subMchId": wx_mch, "secret": "wx-secret-" + SUFFIX})
    api("POST", "/pay/merchant/save", {"channel": "MEITUAN", "subMchId": mt_poi, "secret": "mt"})

    # ==================== 3. 可退余额 ====================
    print("== 3. 可退余额：从未退过款直接查 + 并发退款不超退")
    b1, s1 = open_bill(10000)
    due1 = b1["amountDue"]
    business_date = b1["businessDate"]
    cash(b1, 1000)
    wx = api("POST", "/pay/order/create", {"billId": b1["id"], "channel": "WECHAT", "payMode": "NATIVE",
                                           "amount": due1 - 1000, "idempotencyKey": key()})
    paid = debug("pay-success", {"tenantId": tenant, "storeId": store, "orderNo": wx["orderNo"], "deliver": True})
    check("现金 10 元 + 微信付清账单", paid["result"] == "APPLIED"
          and api("GET", f"/trade/session/get?id={s1}")["bill"]["status"] == "PAID")
    rf = api("GET", f"/pay/refund/refundable?billId={b1['id']}")
    by_method = {r["method"]: r for r in rf}
    check("未退过款：可退余额按收款即时返回（现金 1000、微信余款，已退 0，余额行还没建）",
          set(by_method) == {"CASH", "WECHAT"} and by_method["CASH"]["paidAmount"] == 1000
          and by_method["WECHAT"]["paidAmount"] == due1 - 1000
          and all(r["refundedAmount"] == 0 and r.get("id") is None for r in rf), json.dumps(rf))
    ov = api("GET", f"/pay/refund/list-by-bill?billId={b1['id']}")
    check("list-by-bill 的可退余额同样有数（不再要等第一次退款）", len(ov["refundable"]) == 2 and ov["refunds"] == [])
    cash_pid = by_method["CASH"]["paymentId"]

    def race(i):
        if i % 2 == 0:
            return ("Q", raw("GET", f"/pay/refund/refundable?billId={b1['id']}", boss, tenant, store))
        return ("R", raw("POST", "/pay/refund/create", boss, tenant, store, {
            "billId": b1["id"], "paymentId": cash_pid, "amount": 300, "reason": "并发部分退款", "idempotencyKey": key()[:32]}))

    results = parallel(16, race)
    ok = [r for t, r in results if t == "R" and r[0] == 0]
    denied = [r for t, r in results if t == "R" and r[0] != 0]
    queries = [r for t, r in results if t == "Q"]
    check("现金 10 元并发 8 笔各退 3 元：只成功 3 笔，其余超退被拒", len(ok) == 3
          and all(r[0] == REFUND_EXCEEDS for r in denied), str([r[0] for t, r in results if t == "R"]))
    seen = [next(x for x in q[1] if x["method"] == "CASH")["refundedAmount"] for q in queries if q[0] == 0]
    check("并发查询看到的已退金额始终在 0–900 且为 300 的倍数", len(seen) == 8 and all(0 <= v <= 900 and v % 300 == 0 for v in seen),
          str(seen))
    rf = {r["method"]: r for r in api("GET", f"/pay/refund/refundable?billId={b1['id']}")}
    check("退款后现金可退余额 = 10 - 9 = 1 元，微信仍全额", rf["CASH"]["refundedAmount"] == 900 and rf["CASH"].get("id")
          and rf["WECHAT"]["refundedAmount"] == 0)
    api("POST", "/pay/refund/create", {"billId": b1["id"], "paymentId": cash_pid, "amount": 200, "reason": "再退",
                                       "idempotencyKey": key()[:32]}, expect_code=REFUND_EXCEEDS)
    whole = api("POST", "/pay/refund/create", {"billId": b1["id"], "reason": "整单退", "idempotencyKey": key()[:20]})
    rf = api("GET", f"/pay/refund/refundable?billId={b1['id']}")
    check("整单退完：每笔收款可退为 0", sum(r["amount"] for r in whole) == due1 - 900
          and all(r["paidAmount"] == r["refundedAmount"] for r in rf), json.dumps(rf))
    api("POST", "/pay/refund/create", {"billId": b1["id"], "reason": "再退", "idempotencyKey": key()[:20]}, expect_code=REFUND_NOTHING)
    check("再整单退：无可退", True)

    # 别的数据：结账中的账单（团购）、消费中账单、另一包房、二店 / 品牌 B 的账单
    print("== 2. 支付单 / 团购 / 退款按营业日分页")
    codes = debug("groupon/issue", {"platform": "MEITUAN", "subMchId": mt_poi, "dealName": "双人足疗", "amount": 5000, "count": 1})
    b2, s2 = open_bill(20000)
    g = api("POST", "/pay/groupon/redeem", {"billId": b2["id"], "platform": "MEITUAN", "code": codes[0], "idempotencyKey": key()})
    wx2 = api("POST", "/pay/order/create", {"billId": b2["id"], "channel": "WECHAT", "payMode": "NATIVE", "amount": 100,
                                            "idempotencyKey": key()})
    open_room = next(room_iter)
    s3 = api("POST", "/trade/session/open", {"roomId": open_room, "guestCount": 2, "idempotencyKey": key()})
    b2_other, _ = open_bill(3000, room_id=rooms2[0], store_id=store2)
    cash_other = api("POST", "/trade/bill/pay", {"billId": b2_other["id"], "method": "CASH", "amount": b2_other["amountDue"],
                                                 "idempotencyKey": key()}, store_id=store2)
    bb, _ = open_bill(4000, room_id=rooms_b[0], store_id=store_b, token=boss_b, tenant_id=tenant_b)

    orders = api("GET", f"/pay/order/page?businessDate={business_date}&pageNo=1&pageSize=10")
    check("支付单按营业日：本店 2 张（新的在前）", orders["total"] == 2 and orders["list"][0]["orderNo"] == wx2["orderNo"], json.dumps(orders))
    paying = api("GET", f"/pay/order/page?businessDate={business_date}&status=PAYING")
    check("支付单按状态筛选：支付中 1 张", paying["total"] == 1 and paying["list"][0]["orderNo"] == wx2["orderNo"])
    check("支付单按通道筛选：支付宝 0 张", api("GET", f"/pay/order/page?businessDate={business_date}&channel=ALIPAY")["total"] == 0)
    page1 = api("GET", f"/pay/order/page?businessDate={business_date}&pageNo=2&pageSize=1")
    check("支付单分页：第 2 页 1 条、总数 2", page1["total"] == 2 and len(page1["list"]) == 1
          and page1["list"][0]["orderNo"] == wx["orderNo"])
    groupons = api("GET", f"/pay/groupon/page?businessDate={business_date}&status=REDEEMED&platform=MEITUAN")
    check("团购核销按营业日 / 状态 / 平台：1 条", groupons["total"] == 1 and groupons["list"][0]["id"] == g["id"])
    check("团购平台筛选：抖音 0 条", api("GET", f"/pay/groupon/page?businessDate={business_date}&platform=DOUYIN")["total"] == 0)
    refunds = api("GET", f"/pay/refund/page?businessDate={business_date}&status=SUCCESS&pageSize=50")
    check("退款单按营业日 / 状态：3 笔部分退 + 整单 2 笔 = 5 笔成功", refunds["total"] == 5, str(refunds["total"]))
    check("退款单按收款方式筛选：现金 4 笔", api("GET", f"/pay/refund/page?businessDate={business_date}&method=CASH")["total"] == 4)
    check("别的营业日没有记录", api("GET", "/pay/refund/page?businessDate=2020-01-01")["total"] == 0
          and api("GET", "/pay/order/page?businessDate=2020-01-01")["total"] == 0)
    for label, s, tok, t in (("二店", store2, boss, tenant), ("品牌 B", store_b, boss_b, tenant_b)):
        o = call("GET", f"/pay/order/page?businessDate={business_date}", tok, t, s)
        gp = call("GET", f"/pay/groupon/page?businessDate={business_date}", tok, t, s)
        rp = call("GET", f"/pay/refund/page?businessDate={business_date}", tok, t, s)
        check(f"{label}看不到一店的支付单 / 团购 / 退款", o["total"] == 0 and gp["total"] == 0 and rp["total"] == 0)
    code, _, _ = raw("GET", f"/pay/refund/refundable?billId={b1['id']}", boss, tenant, store2)
    rf_other = call("GET", f"/pay/refund/refundable?billId={b1['id']}", boss, tenant, store2)
    check("二店查一店账单的可退余额：空", code == 0 and rf_other == [])

    print("== 1. 账单按营业日列表")
    bills = api("GET", f"/trade/bill/page?businessDate={business_date}&pageSize=50")
    ids = {x["id"] for x in bills["list"]}
    check("本店当日 3 张账单（已结清、结账中、消费中），不含二店 / 品牌 B", bills["total"] == 3
          and {b1["id"], b2["id"]} <= ids and b2_other["id"] not in ids and bb["id"] not in ids, json.dumps(bills["list"]))
    row1 = next(x for x in bills["list"] if x["id"] == b1["id"])
    check("列表行带包房号、会话状态、应收 / 已收", row1["roomNo"] and row1["sessionStatus"] == "CLOSED"
          and row1["amountDue"] == due1 and row1["paidAmount"] == due1 and row1["status"] == "PAID", json.dumps(row1))
    check("按状态：结账中 1 张", [x["id"] for x in api("GET", f"/trade/bill/page?businessDate={business_date}&status=SETTLING")["list"]] == [b2["id"]])
    by_room = api("GET", f"/trade/bill/page?businessDate={business_date}&roomId={open_room}")
    check("按包房：只有该包房的消费中账单", by_room["total"] == 1 and by_room["list"][0]["sessionId"] == s3
          and by_room["list"][0]["status"] == "OPEN" and by_room["list"][0]["roomNo"] == room_no[open_room])
    check("别的门店的包房编号筛不到本店账单", api("GET", f"/trade/bill/page?businessDate={business_date}&roomId={rooms2[0]}")["total"] == 0)
    p2 = api("GET", f"/trade/bill/page?businessDate={business_date}&pageNo=1&pageSize=2")
    check("分页：每页 2 条、总数 3", p2["total"] == 3 and len(p2["list"]) == 2)
    other = api("GET", f"/trade/bill/page?businessDate={business_date}", store_id=store2)
    check("二店只看到自己的 1 张账单", [x["id"] for x in other["list"]] == [b2_other["id"]])
    ob = call("GET", f"/trade/bill/page?businessDate={business_date}", boss_b, tenant_b, store_b)
    check("品牌 B 只看到自己的账单", [x["id"] for x in ob["list"]] == [bb["id"]])
    code, _, _ = raw("GET", f"/trade/bill/page?businessDate={business_date}", boss, tenant, store_b)
    check("品牌 A 带品牌 B 的门店头：被拒", code != 0, str(code))
    code, _, _ = raw("GET", f"/trade/bill/page?businessDate={business_date}", boss, tenant, None)
    check("不带门店头：被拒（门店级接口）", code != 0, str(code))

    # ==================== 4. 标记爽约 ====================
    print("== 4. 预订手动标记爽约")

    def server_now_local():
        ms = api("GET", "/store/room-status/list")["serverTime"]
        return datetime.datetime.fromtimestamp(ms / 1000, TZ).replace(tzinfo=None)

    now = server_now_local()

    def t(minutes):
        return (now + datetime.timedelta(minutes=minutes)).replace(second=0, microsecond=0).isoformat()

    rsv_rooms = room_ids[-4:]

    def reserve(room_id, start, end, deposit, mobile):
        return api("POST", "/service/reservation/create", {
            "roomId": room_id, "startLocal": t(start), "endLocal": t(end), "guestName": "爽约测试", "guestCount": 4,
            "mobile": mobile, "depositAmount": deposit, "idempotencyKey": key()})["reservation"]

    # 店员：只有标记爽约权限（无强制）；收银员：没有标记爽约权限
    def make_user(name, menu_ids, staff_role):
        role = brand("POST", "/system/role/create", {"name": name + SUFFIX, "code": f"{name}_{SUFFIX}", "sort": 3, "status": 0})
        brand("POST", "/system/permission/assign-role-menu", {"roleId": role, "menuIds": menu_ids})
        uid = brand("POST", "/system/user/create", {"username": f"{name}{SUFFIX}", "nickname": name, "password": "Pass@123456"})
        brand("POST", "/system/permission/assign-user-role", {"userId": uid, "roleIds": [role]})
        brand("POST", "/store/staff/assign", {"storeId": store, "userId": uid, "staffRole": staff_role})
        return call("POST", "/system/auth/login", tenant=tenant, body={"username": f"{name}{SUFFIX}", "password": "Pass@123456"})["accessToken"]

    clerk = make_user("rsvclerk", [901000, 901040, 901041, 901700], "WAITER")
    cashier = make_user("rsvcash", [901000, 901040, 901041], "CASHIER")

    # (a) 未过保留时间：不强制被拒；店员强制无权限；经理（老板）强制成功；定金配置 = 退回
    api("POST", "/store/config/set", {"key": FORFEIT, "level": "STORE", "value": "false"})
    ra = reserve(rsv_rooms[0], 60, 180, 8000, "13700006661")
    api("POST", "/service/reservation/deposit/collect", {"reservationId": ra["id"], "method": "CASH"})
    api("POST", "/service/reservation/no-show", {"reservationId": ra["id"], "reason": " "}, expect_code=BAD_REQUEST)
    api("POST", "/service/reservation/no-show", {"reservationId": ra["id"], "reason": "电话说不来"},
        expect_code=RESERVATION_NO_SHOW_NOT_DUE)
    check("未过保留时间：原因必填、不强制被拒", True)
    api("POST", "/service/reservation/no-show", {"reservationId": ra["id"], "reason": "电话说不来", "force": True},
        expect_code=RESERVATION_NO_SHOW_FORCE_DENIED, token=clerk)
    check("店员（只有标记爽约权限）强制标记：无强制权限被拒", True)
    api("POST", "/service/reservation/no-show", {"reservationId": ra["id"], "reason": "电话说不来"},
        expect_code=FORBIDDEN, token=cashier)
    check("没有标记爽约权限的收银员：403", True)
    forced = api("POST", "/service/reservation/no-show", {"reservationId": ra["id"], "reason": "电话说不来", "force": True})
    check("经理强制标记爽约：状态爽约，配置不没收 → 现金定金退回（REFUNDED）",
          forced["reservation"]["status"] == "NO_SHOW" and forced["reservation"]["depositStatus"] == "REFUNDED"
          and "经理强制" in forced["reservation"]["releaseReason"], json.dumps(forced["reservation"], ensure_ascii=False))
    api("POST", "/service/reservation/no-show", {"reservationId": ra["id"], "reason": "再来一次", "force": True},
        expect_code=RESERVATION_STATUS_INVALID)
    check("已爽约的不能再标记", True)
    audits = api("GET", f"/service/reservation/audit/list?reservationId={ra['id']}")
    check("写审计：强制、原因、定金 PAID → REFUNDED、操作人", len(audits) == 1 and audits[0]["forced"] is True
          and audits[0]["reason"] == "电话说不来" and audits[0]["depositStatusBefore"] == "PAID"
          and audits[0]["depositStatusAfter"] == "REFUNDED" and audits[0]["operatorUserId"], json.dumps(audits, ensure_ascii=False))

    # (b) 已过保留时间（拨调试时钟，不先查列表 / 房态，避免惰性自动释放）：店员直接标记，定金配置 = 没收；并发只成功一次
    api("POST", "/store/config/set", {"key": FORFEIT, "level": "STORE", "value": "true"})
    rb = reserve(rsv_rooms[1], 5, 60, 6000, "13700006662")
    rc = reserve(rsv_rooms[2], 5, 60, 0, "13700006663")
    api("POST", "/service/reservation/deposit/collect", {"reservationId": rb["id"], "method": "CASH"})
    clock_advance(25)
    res = parallel(6, lambda i: raw("POST", "/service/reservation/no-show", clerk, tenant, store,
                                    {"reservationId": rb["id"], "reason": "超时未到"}))
    oks = [r for r in res if r[0] == 0]
    check("已过保留时间：店员直接标记（不需强制）；6 个并发只成功 1 个", len(oks) == 1
          and all(r[0] == RESERVATION_STATUS_INVALID for r in res if r[0] != 0), str([r[0] for r in res]))
    check("配置没收 → 已收定金没收（FORFEITED）", oks[0][1]["reservation"]["depositStatus"] == "FORFEITED"
          and oks[0][1]["reservation"]["status"] == "NO_SHOW")
    nc = api("POST", "/service/reservation/no-show", {"reservationId": rc["id"], "reason": "超时未到"}, token=clerk)
    check("没收定金的预订：定金状态不变（NONE）", nc["reservation"]["depositStatus"] == "NONE")
    day_audits = api("GET", f"/service/reservation/audit/list?businessDate={rb['businessDate']}")
    check("审计按营业日列出：本店 3 条（强制 1 条）", len(day_audits) == 3 and sum(1 for a in day_audits if a["forced"]) == 1)
    check("二店看不到一店的预订审计", api("GET", f"/service/reservation/audit/list?reservationId={rb['id']}", store_id=store2) == [])
    api("POST", "/service/reservation/no-show", {"reservationId": rb["id"], "reason": "x", "force": True},
        store_id=store2, expect_code=RESERVATION_NOT_EXISTS)
    check("二店标记一店的预订：不存在", True)
    call("POST", "/service/reservation/no-show", boss_b, tenant_b, store_b, {"reservationId": rc["id"], "reason": "x", "force": True},
         expect_code=RESERVATION_NOT_EXISTS)
    check("品牌 B 标记品牌 A 的预订：不存在", True)

    # ==================== 5. 点歌权限 ====================
    print("== 5. 点歌权限（BOUND_MEMBER）")
    kroom = rsv_rooms[3]
    api("POST", "/karaoke/room/bind", {"roomId": kroom, "mode": "A_PLAYER_BOX", "providerCode": "MOCK"})
    scene = api("POST", "/app/scene/room", {"roomId": kroom})["scene"]
    api("POST", "/trade/session/open", {"roomId": kroom, "guestCount": 4, "idempotencyKey": key()})
    anon = {"room-token": call("POST", "/app-api/customer/room/enter", tenant=tenant, body={"scene": scene})["roomToken"]}
    check("默认 ALL：匿名顾客有控制权限", call("GET", "/app-api/karaoke/control-permission", tenant=tenant, headers=anon) is True)
    songs = call("GET", "/app-api/karaoke/song/search?keyword=&pageSize=3", tenant=tenant, headers=anon)["list"]
    e1 = call("POST", "/app-api/karaoke/queue/add", tenant=tenant, headers=anon, body={"songId": songs[0]["songId"], "idempotencyKey": key()})
    call("POST", "/app-api/karaoke/queue/add", tenant=tenant, headers=anon, body={"songId": songs[1]["songId"], "idempotencyKey": key()})
    api("POST", "/store/config/set", {"key": KARAOKE, "level": "STORE", "value": "BOUND_MEMBER"})
    check("门店改 BOUND_MEMBER：匿名顾客无控制权限",
          call("GET", "/app-api/karaoke/control-permission", tenant=tenant, headers=anon) is False)
    for path, body in (("/app-api/karaoke/queue/remove", {"entryId": e1["entryId"]}),
                       ("/app-api/karaoke/queue/top", {"entryId": e1["entryId"]}),
                       ("/app-api/karaoke/queue/control", {"action": "NEXT"}),
                       ("/app-api/karaoke/queue/control", {"action": "PAUSE"})):
        call("POST", path, tenant=tenant, headers=anon, body={**body, "idempotencyKey": key()}, expect_code=KARAOKE_CONTROL_DENIED)
    check("匿名顾客删歌 / 置顶 / 切歌 / 暂停：接口拒绝", True)
    call("POST", "/app-api/karaoke/queue/add", tenant=tenant, headers=anon, body={"songId": songs[2]["songId"], "idempotencyKey": key()})
    check("匿名顾客仍可以点歌", True)
    # 先扫码（未登录）后登录建档、把自己绑到本单：同一个会话令牌立即有控制权限（不用重新扫码）；别的匿名顾客仍没有
    mobile = "139" + str(random.randint(10000000, 99999999))
    mt = call("POST", "/app-api/wx/login", tenant=tenant, body={"code": "u:b2" + SUFFIX})["memberToken"]
    call("POST", "/app-api/wx/phone", tenant=tenant, headers={"member-token": mt}, body={"code": "phone:" + mobile})
    mt = call("POST", "/app-api/wx/login", tenant=tenant, body={"code": "u:b2" + SUFFIX})["memberToken"]
    call("POST", "/app-api/customer/room/bind-member", tenant=tenant, headers={"member-token": mt, **anon})
    other = {"room-token": call("POST", "/app-api/customer/room/enter", tenant=tenant, body={"scene": scene})["roomToken"]}
    check("扫码后再登录并绑定本单：原会话令牌即有控制权限；另一位匿名顾客仍无",
          call("GET", "/app-api/karaoke/control-permission", tenant=tenant, headers=anon) is True
          and call("GET", "/app-api/karaoke/control-permission", tenant=tenant, headers=other) is False)
    call("POST", "/app-api/karaoke/queue/control", tenant=tenant, headers=anon, body={"action": "NEXT", "idempotencyKey": key()})
    check("绑定本单的会员可以切歌", True)
    api("POST", "/store/config/set", {"key": KARAOKE, "level": "STORE", "value": "ALL"})
    check("恢复 ALL：匿名顾客又有控制权限", call("GET", "/app-api/karaoke/control-permission", tenant=tenant, headers=other) is True)

    call("POST", "/trade/debug/clock/reset", platform, 1)
    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    try:
        main()
    except (AssertionError, urllib.error.URLError) as e:
        print("\n" + str(e))
        sys.exit(1)
