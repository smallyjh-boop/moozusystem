#!/usr/bin/env python3
"""
会员补全 + 营销自动化 端到端验收：
  1. 次卡 / 套餐卡：卡种、售卡（现金登记 / 储值扣款，幂等）、结账核销（抵扣对应明细、条件原子扣次数、幂等、同一明细不重复抵扣）、
     抵到应收为 0 自动结清、取消结账归还次数、并发核销不超次、退卡（退回储值）、退卡后不能核销
  2. 积分：POINTS 规则（结账后按账单幂等获得）、抵现上限、抵现、并发抵现不超扣、兑券（失败整体回滚）、调整
  3. 老系统导入：预检报告（格式错误 / 文件内重复 / 已存在）→ 确认 → 分批导入（断点续传）→ 储值期初流水、次卡剩余、积分；
     权限、跨品牌不可见、对账平衡
  4. 优惠券：领取限领、并发发券不超总量、结账核销（门槛、每单张数、他人券、折扣券封顶）、并发核销同一张券只成功一次、取消结账归还
  5. 营销：人群预览（脱敏）、人群发券（模拟短信通道记录内容、批次幂等）、退订只拦消息、频控、生日关怀、沉睡唤醒（定时任务）、
     到店归因与效果统计、充值送（档位、送券、幂等）
  6. 过期任务：券、积分、次卡；跨品牌隔离；每日对账平衡

前提：服务已在 BASE_URL 启动（scripts/e2e/start_marketing_server.sh：48086 / moozu_n / Redis 10），开启调试时钟（application-local 默认）。
用法：BASE_URL=http://localhost:48086 python3 -I backend/scripts/e2e/marketing_e2e.py
"""
import concurrent.futures
import datetime
import json
import os
import random
import string
import urllib.error
import urllib.request
import uuid

BASE = os.environ.get("BASE_URL", "http://localhost:48080") + "/admin-api"
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []

FORBIDDEN = 403
BILL_NOT_SETTLING = 1_101_001_002
MEMBER_NOT_EXISTS = 1_106_000_000
CARD_NOT_EXISTS = 1_112_001_010
CARD_NOT_ACTIVE = 1_112_001_011
CARD_ITEM_NOT_APPLICABLE = 1_112_001_014
CARD_TIMES_NOT_ENOUGH = 1_112_001_015
CARD_REFUND_INVALID = 1_112_001_016
POINTS_NOT_ENOUGH = 1_112_002_000
IMPORT_BATCH_NOT_EXISTS = 1_112_003_001
IMPORT_BATCH_STATUS = 1_112_003_002
BENEFIT_ITEM_DEDUCTED = 1_112_050_002
BENEFIT_POINTS_EXCEED = 1_112_050_003
BENEFIT_NOT_MEMBER_ASSET = 1_112_050_004
SV_ACCOUNT_NOT_MEMBER = 1_112_050_005
COUPON_QUOTA_EXHAUSTED = 1_112_051_003
COUPON_MEMBER_LIMIT = 1_112_051_004
COUPON_NOT_USABLE = 1_112_051_007
COUPON_MIN_SPEND = 1_112_051_008
COUPON_PER_BILL_LIMIT = 1_112_051_010
CAMPAIGN_NOT_EXISTS = 1_112_052_010
CAMPAIGN_STATUS = 1_112_052_012

STORE_MENUS = [900000, 900001, 900002, 900003, 900010, 900011, 900012, 900013, 900020, 900021, 900022, 900023,
               900030, 900031, 900032]
TRADE_MENUS = [900100, 900101, 900102, 900103, 900104, 900110, 900111, 900120, 900130, 900131, 900140, 900141, 900142]
MEMBER_MENUS = [900400, 900401, 900402, 900403, 900404, 900405, 900406, 900407]
BENEFIT_MENUS = list(range(901200, 901212))
# 包房服务菜单（7b 按商品编号核销次卡：建商品、代下单），同 service_e2e.py
SERVICE_MENUS = [901000, 901001, 901002, 901003, 901010, 901011, 901012, 901020, 901021, 901030, 901031,
                 901032, 901040, 901041, 901042, 901050, 901051, 901052, 901053, 901054]
MARKETING_MENUS = [901220, 901221, 901222, 901223, 901224, 901230, 901231, 901240, 901241, 901242, 901250, 901251,
                   901260, 901270]
# 店员：营业 + 会员查询 / 开卡 + 次卡查询与核销，没有导入（901209 / 901210）
CLERK_MENUS = [900000, 900010, 900020, 900100, 900101, 900102, 900103, 900104, 900400, 900401, 900402,
               901202, 901205]


def raw(method, path, token=None, tenant=None, store=None, body=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    if tenant:
        headers["tenant-id"] = str(tenant)
    if store:
        headers["store-id"] = str(store)
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, method=method, headers=headers)
    with urllib.request.urlopen(req, timeout=60) as resp:
        result = json.loads(resp.read())
    return result.get("code"), result.get("data"), result.get("msg")


def call(method, path, token=None, tenant=None, store=None, body=None, expect_code=0):
    code, data, msg = raw(method, path, token, tenant, store, body)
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


def same(a, b):
    return str(a) == str(b)


def as_date(v):
    return "%04d-%02d-%02d" % tuple(v[:3]) if isinstance(v, list) else v


def mobile():
    return "139" + "".join(random.choices(string.digits, k=8))


def zero_room_rule():
    """房费为 0 的计价规则：账单应收只来自明细，金额可精确断言"""
    return {"ruleId": "room-zero", "version": 1, "effectiveFrom": "2026-01-01T00:00:00+08:00", "kind": "ROOM_PRICING",
            "currency": "CNY", "businessDayCutover": "06:00", "timeBands": [{"code": "ALL", "start": "06:00"}],
            "calendar": {"weekendDays": ["SAT", "SUN"], "holidays": [], "makeupWorkdays": []},
            "priceTable": [{"roomType": "*", "dayType": "*", "band": "*", "pricePerHour": 0, "minCharge": 0}],
            "expressions": {"freeMinutes": "0", "discountBps": "10000"}}


def points_rule():
    return {"ruleId": "pts", "version": 1, "effectiveFrom": "2026-01-01T00:00:00+08:00", "kind": "POINTS",
            "currency": "CNY", "levelTable": [{"level": "GOLD", "coefficientBps": 15000}],
            "expressions": {"points": "cashAmount / 100 * coefficientBps / 10000 * (birthdayMonth ? 2 : 1)"}}


def main():
    print(f"== 准备：两个品牌（A 两家门店、B 一家）、店员账号（后缀 {SUFFIX}）")
    platform = call("POST", "/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]
    call("POST", "/trade/debug/clock/reset", platform, 1)
    base_menus = call("GET", "/system/tenant-package/get?id=111", platform, 1)["menuIds"]
    package_id = call("POST", "/system/tenant-package/create", platform, 1, body={
        "name": f"营销-{SUFFIX}", "status": 0,
        "menuIds": sorted(set(base_menus) | set(STORE_MENUS) | set(TRADE_MENUS) | set(MEMBER_MENUS)
                          | set(BENEFIT_MENUS) | set(MARKETING_MENUS) | set(SERVICE_MENUS))})

    def new_brand(tag, stores):
        tenant = call("POST", "/system/tenant/create", platform, 1, body={
            "name": f"营销测试{tag}{SUFFIX}", "contactName": "老板", "contactMobile": "13800000009", "status": 0,
            "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
            "username": f"boss{tag}{SUFFIX}", "password": "Boss@12345"})
        boss = call("POST", "/system/auth/login", tenant=tenant,
                    body={"username": f"boss{tag}{SUFFIX}", "password": "Boss@12345"})["accessToken"]
        entity = call("POST", "/store/legal-entity/save", boss, tenant, body={"name": f"营销测试公司{tag}", "entityType": 1})
        ids = []
        for code in stores:
            ids.append(call("POST", "/store/store/setup", boss, tenant, body={
                "legalEntityId": entity, "code": code, "name": f"营销测试店{code}", "timezone": "Asia/Shanghai",
                "currency": "CNY", "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 40}]}]}))
        return tenant, boss, ids

    ta, boss, (s1, s2) = new_brand("A", ("P01", "P02"))
    tb, boss_b, (sb,) = new_brand("B", ("Q01",))
    rooms = [r["id"] for r in call("GET", "/store/room/list", boss, ta, s1)]
    room_iter = iter(rooms)

    role_id = call("POST", "/system/role/create", boss, ta, body={"name": "前台", "code": f"clerk_{SUFFIX}", "sort": 1, "status": 0})
    call("POST", "/system/permission/assign-role-menu", boss, ta, body={"roleId": role_id, "menuIds": CLERK_MENUS})
    clerk_id = call("POST", "/system/user/create", boss, ta, body={
        "username": f"clerk{SUFFIX}", "nickname": "前台", "password": "Pass@123456"})
    call("POST", "/system/permission/assign-user-role", boss, ta, body={"userId": clerk_id, "roleIds": [role_id]})
    call("POST", "/store/staff/assign", boss, ta, body={"storeId": s1, "userId": clerk_id, "staffRole": "WAITER"})
    clerk = call("POST", "/system/auth/login", tenant=ta, body={"username": f"clerk{SUFFIX}", "password": "Pass@123456"})["accessToken"]

    def a(method, path, body=None, expect_code=0, store=s1, token=None):
        return call(method, path, token or boss, ta, store, body, expect_code)

    def clock(minutes):
        call("POST", f"/trade/debug/clock/advance?minutes={minutes}", platform, 1)

    # 房费为 0 的规则绑定到 A 的两家店
    call("POST", "/trade/rule/publish", boss, ta, body=zero_room_rule())
    for s in (s1, s2):
        a("PUT", "/store/store/update", {"id": s, "name": f"营销测试店{s}", "roomPricingRuleId": "room-zero"}, store=None)
    a("POST", "/member/level/save", {"levelCode": "GOLD", "name": "金卡", "levelRank": 20, "thresholdSpend": 100_000_000,
                                     "currency": "CNY", "discountBps": 10000}, store=None)

    mobiles = {}

    def open_member(nickname, birthday=None):
        body = {"mobile": mobile(), "nickname": nickname}
        if birthday:
            body["birthday"] = birthday
        mid = a("POST", "/member/open", body)["member"]["id"]
        mobiles[mid] = body["mobile"]
        return mid

    def session(member_id, items, store=s1):
        sid = a("POST", "/trade/session/open", {"roomId": next(room_iter), "memberId": member_id, "idempotencyKey": key()},
                store=store)
        ids = []
        for itype, name, qty, price in items:
            ids.append(a("POST", "/trade/bill/add-item", {"sessionId": sid, "itemType": itype, "name": name, "quantity": qty,
                                                          "unitPrice": price, "idempotencyKey": key()}, store=store)["id"])
        return sid, ids

    def settle(sid, store=s1):
        return a("POST", f"/trade/bill/start-settle?sessionId={sid}", store=store)

    def bill_of(sid, store=s1):
        return a("GET", f"/trade/session/get?id={sid}", store=store)

    def pay_cash(bill, amount, store=s1, k=None):
        return a("POST", "/trade/bill/pay", {"billId": bill, "method": "CASH", "amount": amount, "idempotencyKey": k or key()},
                 store=store)

    m1 = open_member("张三")
    m2 = open_member("李四")
    job0 = a("POST", "/marketing/job/run", store=None)
    today = datetime.date.fromisoformat(as_date(job0["brandToday"]))
    check("每日任务可手动执行，返回品牌营业日", today is not None, str(job0))

    # ======================================================================
    print("== 1. 次卡 / 套餐卡：卡种与售卡")
    foot = a("POST", "/member/card-type/save", {"code": "FOOT3", "name": "足疗 3 次卡", "entries": [
        {"items": ["足疗60分钟"], "times": 3}], "validDays": 30, "price": 30000, "currency": "CNY"}, store=None)
    pkg = a("POST", "/member/card-type/save", {"code": "PKG", "name": "欢唱套餐卡", "entries": [
        {"items": ["足疗60分钟"], "times": 2}, {"items": ["啤酒"], "times": 4}], "validDays": 30, "price": 40000,
        "currency": "CNY"}, store=None)
    check("卡种：次卡一个次数池、套餐卡多个次数池", foot["cardKind"] == "COUNT" and pkg["cardKind"] == "PACKAGE", str(pkg))
    a("POST", "/member/card-type/save", {"code": "BAD", "name": "x", "entries": [{"items": [], "times": 1}],
                                         "validDays": 30, "price": 1, "currency": "CNY"}, store=None, expect_code=1_112_001_001)
    sell_key = key()
    c1 = a("POST", "/member/benefit/card/sell", {"memberId": m1, "cardTypeId": foot["id"], "payMethod": "CASH",
                                                 "idempotencyKey": sell_key})
    c1b = a("POST", "/member/benefit/card/sell", {"memberId": m1, "cardTypeId": foot["id"], "payMethod": "CASH",
                                                  "idempotencyKey": sell_key})
    check("现金售卡：ACTIVE、实收 30000、重放返回同一张卡",
          c1["status"] == "ACTIVE" and c1["pricePaid"] == 30000 and c1["payMethod"] == "CASH" and same(c1["id"], c1b["id"]), str(c1))
    a("POST", "/trade/sv/recharge", {"memberId": m1, "principal": 50000, "bonus": 0, "idempotencyKey": key()})
    sv1 = a("GET", f"/trade/sv/account?memberId={m1}")
    sv2_ledger = a("POST", "/trade/sv/recharge", {"memberId": m2, "principal": 100, "bonus": 0, "idempotencyKey": key()})
    sv2 = a("GET", f"/trade/sv/account?memberId={m2}")
    a("POST", "/member/benefit/card/sell", {"memberId": m1, "cardTypeId": pkg["id"], "payMethod": "STORED_VALUE",
                                            "payRef": str(sv2["id"]), "idempotencyKey": key()}, expect_code=SV_ACCOUNT_NOT_MEMBER)
    cp = a("POST", "/member/benefit/card/sell", {"memberId": m1, "cardTypeId": pkg["id"], "payMethod": "STORED_VALUE",
                                                 "payRef": str(sv1["id"]), "idempotencyKey": key()})
    sv1_after = a("GET", f"/trade/sv/account?memberId={m1}")
    check("储值售卡：别人的储值账户被拒；本人账户扣 40000 与售卡同一事务",
          cp["payMethod"] == "STORED_VALUE" and sv1_after["principalBalance"] == 10000, str(sv1_after))
    cards = a("GET", f"/member/card/list?memberId={m1}", store=None)
    check("会员持卡列表：两张卡，套餐卡两个次数池", len(cards) == 2 and
          [d for d in cards if same(d["card"]["id"], cp["id"])][0]["totalTimes"] == 6, str([d["totalTimes"] for d in cards]))

    # ======================================================================
    print("== 2. 结账核销次卡")
    sid, (svc, beer) = session(m1, [("SERVICE", "足疗60分钟", 1, 12800), ("PRODUCT", "啤酒", 2, 1500)])
    a("POST", "/member/benefit/redeem-card", {"sessionId": sid, "cardId": c1["id"], "billItemId": svc,
                                              "idempotencyKey": key()}, expect_code=BILL_NOT_SETTLING)
    check("消费中不能核销（须先开始结账）", True)
    bill = settle(sid)
    check("开始结账：应收 = 12800 + 3000", bill["amountDue"] == 15800, str(bill["amountDue"]))
    rk = key()
    it = a("POST", "/member/benefit/redeem-card", {"sessionId": sid, "cardId": c1["id"], "billItemId": svc,
                                                   "idempotencyKey": rk}, token=clerk)
    it2 = a("POST", "/member/benefit/redeem-card", {"sessionId": sid, "cardId": c1["id"], "billItemId": svc,
                                                    "idempotencyKey": rk}, token=clerk)
    card = a("GET", f"/member/card/get?id={c1['id']}", store=None)
    check("核销次卡：写 CARD 负数明细抵扣该明细金额，次数 3 → 2；重放同一结果",
          it["itemType"] == "CARD" and it["amount"] == -12800 and same(it["refId"], svc) and same(it["id"], it2["id"])
          and card["remainingTimes"] == 2, str(it))
    a("POST", "/member/benefit/redeem-card", {"sessionId": sid, "cardId": cp["id"], "billItemId": svc,
                                              "idempotencyKey": key()}, expect_code=BENEFIT_ITEM_DEDUCTED)
    check("同一明细不能被重复抵扣（换一张卡也不行）", True)
    it3 = a("POST", "/member/benefit/redeem-card", {"sessionId": sid, "cardId": cp["id"], "billItemId": beer,
                                                    "idempotencyKey": key()})
    detail = bill_of(sid)
    pkg_card = a("GET", f"/member/card/get?id={cp['id']}", store=None)
    check("套餐卡抵扣啤酒（数量 2 扣 2 次）→ 应收 0 自动结清、会话关闭",
          it3["amount"] == -3000 and detail["bill"]["status"] == "PAID" and detail["bill"]["amountDue"] == 0
          and detail["session"]["status"] == "CLOSED"
          and [b for b in pkg_card["balances"] if b["entryNo"] == 1][0]["remainingTimes"] == 2, str(detail["bill"]))
    business_dates = {as_date(detail["bill"]["businessDate"])}
    ledger = a("GET", f"/member/card/ledger?cardId={c1['id']}", store=None)
    check("卡次数流水只追加：PURCHASE + REDEEM（记账单、明细、剩余）",
          [l["entryType"] for l in ledger] == ["PURCHASE", "REDEEM"] and ledger[1]["remainingAfter"] == 2
          and same(ledger[1]["billItemId"], svc), str([l["entryType"] for l in ledger]))
    sid_x, (fruit,) = session(m1, [("PRODUCT", "果盘", 1, 3800)])
    settle(sid_x)
    a("POST", "/member/benefit/redeem-card", {"sessionId": sid_x, "cardId": c1["id"], "billItemId": fruit,
                                              "idempotencyKey": key()}, expect_code=CARD_ITEM_NOT_APPLICABLE)
    check("卡不适用的明细被拒", True)
    pay_cash(bill_of(sid_x)["bill"]["id"], 3800)


    print("== 2b. 取消结账归还次数；撤销抵扣")
    sid, (svc, _) = session(m1, [("SERVICE", "足疗60分钟", 1, 12800), ("PRODUCT", "果盘", 1, 1000)])
    b = settle(sid)
    a("POST", "/member/benefit/redeem-card", {"sessionId": sid, "cardId": c1["id"], "billItemId": svc, "idempotencyKey": key()})
    check("核销后剩余 1", a("GET", f"/member/card/get?id={c1['id']}", store=None)["remainingTimes"] == 1)
    a("POST", f"/trade/bill/cancel-settle?billId={b['id']}")
    card = a("GET", f"/member/card/get?id={c1['id']}", store=None)
    items = bill_of(sid)["items"]
    check("取消结账：CARD 明细被冲销、次数归还为 2、流水记 RELEASE",
          card["remainingTimes"] == 2 and any(i["itemType"] == "VOID" and i["amount"] == 12800 for i in items)
          and a("GET", f"/member/card/ledger?cardId={c1['id']}", store=None)[-1]["entryType"] == "RELEASE", str(items))
    b = settle(sid)
    check("重新结账：应收恢复 13800", b["amountDue"] == 13800, str(b["amountDue"]))
    it = a("POST", "/member/benefit/redeem-card", {"sessionId": sid, "cardId": c1["id"], "billItemId": svc, "idempotencyKey": key()})
    a("POST", "/member/benefit/revoke", {"benefitItemId": it["id"]})
    a("POST", "/member/benefit/revoke", {"benefitItemId": it["id"]})
    detail = bill_of(sid)
    check("撤销抵扣（幂等）：应收加回、次数归还", detail["bill"]["amountDue"] == 13800
          and a("GET", f"/member/card/get?id={c1['id']}", store=None)["remainingTimes"] == 2, str(detail["bill"]))
    pay_cash(detail["bill"]["id"], 13800)

    print("== 2c. 并发核销同一张卡不超次")
    c2 = a("POST", "/member/benefit/card/sell", {"memberId": m2, "cardTypeId": foot["id"], "payMethod": "CASH",
                                                 "idempotencyKey": key()})
    sessions = []
    for _ in range(6):
        s_id, (it_id,) = session(m2, [("SERVICE", "足疗60分钟", 1, 12800)])
        settle(s_id)
        sessions.append((s_id, it_id))

    def redeem(pair):
        return raw("POST", "/member/benefit/redeem-card", boss, ta, s1,
                   {"sessionId": pair[0], "cardId": c2["id"], "billItemId": pair[1], "idempotencyKey": key()})[0]

    with concurrent.futures.ThreadPoolExecutor(6) as ex:
        codes = list(ex.map(redeem, sessions))
    card = a("GET", f"/member/card/get?id={c2['id']}", store=None)
    check("6 个账单并发核销 3 次卡：恰好 3 个成功、其余次数不足，剩余 0、卡变 USED_UP",
          codes.count(0) == 3 and codes.count(CARD_TIMES_NOT_ENOUGH) + codes.count(CARD_NOT_ACTIVE) == 3
          and card["remainingTimes"] == 0 and card["card"]["status"] == "USED_UP", str(codes))
    for s_id, _ in sessions:
        d = bill_of(s_id)
        if d["bill"]["status"] == "SETTLING":
            pay_cash(d["bill"]["id"], d["bill"]["amountDue"])

    print("== 2d. 退卡")
    c3 = a("POST", "/member/benefit/card/sell", {"memberId": m1, "cardTypeId": foot["id"], "payMethod": "CASH",
                                                 "idempotencyKey": key()})
    a("POST", "/member/benefit/card/refund", {"cardId": c3["id"], "refundAmount": 30001, "refundMethod": "STORED_VALUE",
                                              "idempotencyKey": key()}, expect_code=CARD_REFUND_INVALID)
    before = a("GET", f"/trade/sv/account?memberId={m1}")["principalBalance"]
    rf_key = key()
    r = a("POST", "/member/benefit/card/refund", {"cardId": c3["id"], "refundAmount": 20000, "refundMethod": "STORED_VALUE",
                                                  "reason": "顾客要求", "idempotencyKey": rf_key})
    a("POST", "/member/benefit/card/refund", {"cardId": c3["id"], "refundAmount": 20000, "refundMethod": "STORED_VALUE",
                                              "reason": "顾客要求", "idempotencyKey": rf_key})
    after = a("GET", f"/trade/sv/account?memberId={m1}")["principalBalance"]
    card = a("GET", f"/member/card/get?id={c3['id']}", store=None)
    check("退卡：REFUNDED、次数清零、退款 20000 退回储值（重放不重复退）",
          r["status"] == "REFUNDED" and card["remainingTimes"] == 0 and after - before == 20000
          and card["card"]["refundAmount"] == 20000, f"{before}->{after}")
    sid, (svc,) = session(m1, [("SERVICE", "足疗60分钟", 1, 12800)])
    settle(sid)
    a("POST", "/member/benefit/redeem-card", {"sessionId": sid, "cardId": c3["id"], "billItemId": svc,
                                              "idempotencyKey": key()}, expect_code=CARD_NOT_ACTIVE)
    check("退卡后不能核销", True)
    pay_cash(bill_of(sid)["bill"]["id"], 12800)

    # ======================================================================
    print("== 3. 积分")
    call("POST", "/trade/rule/publish", boss, ta, body=points_rule())
    a("POST", "/store/config/set", {"key": "member.points.ruleId", "level": "BRAND", "value": "pts"}, store=None)
    a("POST", "/store/config/set", {"key": "member.points.expiryPolicy", "level": "BRAND", "value": "ROLLING_DAYS"}, store=None)
    a("POST", "/store/config/set", {"key": "member.points.expiryDays", "level": "BRAND", "value": "30"}, store=None)
    m3 = open_member("王五")
    sid, _ = session(m3, [("PRODUCT", "洋酒", 1, 20000)])
    b = settle(sid)
    pk = key()
    pay_cash(b["id"], 20000, k=pk)
    pay_cash(b["id"], 20000, k=pk)
    summ = a("GET", f"/member/points/summary?memberId={m3}", store=None)
    led = a("GET", f"/member/points/ledger?memberId={m3}", store=None)
    check("结账后按规则获得积分 200（每 100 分 1 积分），收款重放不重复",
          summ["balance"] == 200 and len(led) == 1 and led[0]["entryType"] == "EARN" and led[0]["ruleId"] == "pts"
          and led[0]["ruleVersion"] == 1 and same(led[0]["bizId"], b["id"]), str(summ))
    check("积分批次带到期日（ROLLING_DAYS 30 天）", summ["nextExpiringOn"] is not None, str(summ))
    # 储值支付部分不计积分（规则用 cashAmount）
    a("POST", "/trade/sv/recharge", {"memberId": m3, "principal": 10000, "bonus": 0, "idempotencyKey": key()})
    acc3 = a("GET", f"/trade/sv/account?memberId={m3}")
    sid, _ = session(m3, [("PRODUCT", "洋酒", 1, 15000)])
    b = settle(sid)
    a("POST", "/trade/bill/pay", {"billId": b["id"], "method": "STORED_VALUE", "amount": 10000, "svAccountId": acc3["id"],
                                  "idempotencyKey": key()})
    pay_cash(b["id"], 5000)
    check("储值支付部分不计积分：15000 中现金 5000 → +50",
          a("GET", f"/member/points/summary?memberId={m3}", store=None)["balance"] == 250)

    sid, _ = session(m3, [("PRODUCT", "洋酒", 1, 300)])
    settle(sid)
    a("POST", "/member/benefit/redeem-points", {"sessionId": sid, "points": 151, "idempotencyKey": key()},
      expect_code=BENEFIT_POINTS_EXCEED)
    p_it = a("POST", "/member/benefit/redeem-points", {"sessionId": sid, "points": 150, "idempotencyKey": key()})
    d = bill_of(sid)
    check("积分抵现：上限为应收 50%（151 被拒），150 积分抵 150，应收 150",
          p_it["itemType"] == "POINTS" and p_it["amount"] == -150 and d["bill"]["amountDue"] == 150
          and a("GET", f"/member/points/summary?memberId={m3}", store=None)["balance"] == 100, str(d["bill"]))
    pay_cash(d["bill"]["id"], 150)
    check("抵现后实付 150 再得 1 积分", a("GET", f"/member/points/summary?memberId={m3}", store=None)["balance"] == 101)

    sids = []
    for _ in range(4):
        s_id, _ = session(m3, [("PRODUCT", "洋酒", 1, 10000)])
        settle(s_id)
        sids.append(s_id)

    def redeem_points(s_id):
        return raw("POST", "/member/benefit/redeem-points", boss, ta, s1,
                   {"sessionId": s_id, "points": 30, "idempotencyKey": key()})[0]

    with concurrent.futures.ThreadPoolExecutor(4) as ex:
        codes = list(ex.map(redeem_points, sids))
    bal = a("GET", f"/member/points/summary?memberId={m3}", store=None)["balance"]
    check("4 单并发各抵 30 积分（余额 101）：恰好 3 个成功，余额 11，不扣成负数",
          codes.count(0) == 3 and codes.count(POINTS_NOT_ENOUGH) == 1 and bal == 11, f"{codes} {bal}")
    for s_id in sids:
        d = bill_of(s_id)
        a("POST", f"/trade/bill/cancel-settle?billId={d['bill']['id']}")
    check("取消结账归还抵现积分：11 + 90 = 101", a("GET", f"/member/points/summary?memberId={m3}", store=None)["balance"] == 101)
    for s_id in sids:
        b = settle(s_id)
        pay_cash(b["id"], b["amountDue"])
    bal = a("GET", f"/member/points/summary?memberId={m3}", store=None)["balance"]
    check("4 单各 10000 现金结清再得 400 积分", bal == 501, str(bal))

    ex_tpl = a("POST", "/marketing/coupon-template/save", {"code": "EX500", "name": "积分兑 5 元券", "couponType": "CASH",
                                                           "faceValue": 500, "currency": "CNY", "validDays": 30,
                                                           "exchangePoints": 300}, store=None)
    ck = key()
    cpn = a("POST", "/member/benefit/points/exchange-coupon", {"memberId": m3, "templateId": ex_tpl["id"], "idempotencyKey": ck})
    cpn2 = a("POST", "/member/benefit/points/exchange-coupon", {"memberId": m3, "templateId": ex_tpl["id"], "idempotencyKey": ck})
    a("POST", "/member/benefit/points/exchange-coupon", {"memberId": m3, "templateId": ex_tpl["id"], "idempotencyKey": key()},
      expect_code=POINTS_NOT_ENOUGH)
    tpl = [t for t in a("GET", "/marketing/coupon-template/list", store=None) if t["code"] == "EX500"][0]
    check("积分兑券：扣 300 积分发券（重放同一张）；积分不足时整体回滚不占配额",
          same(cpn["id"], cpn2["id"]) and cpn["source"] == "POINTS" and tpl["issuedCount"] == 1
          and a("GET", f"/member/points/summary?memberId={m3}", store=None)["balance"] == 201, str(tpl))
    a("POST", "/member/points/adjust", {"memberId": m3, "delta": -1, "reason": "测试扣减", "idempotencyKey": key()}, store=None)
    check("积分调整写 ADJUST 流水", a("GET", f"/member/points/ledger?memberId={m3}", store=None)[0]["entryType"] == "ADJUST")

    # ======================================================================
    print("== 4. 老系统导入")
    mob_a, mob_b, mob_c = mobile(), mobile(), mobile()
    existing_mobile = mobiles[m1]
    csv = "\n".join([
        "手机号,姓名,等级,储值余额,赠送余额,次卡卡种,次卡剩余次数,次卡到期日,积分,备注",
        f"{mob_a},导入甲,GOLD,100.50,20,FOOT3,5,{(today + datetime.timedelta(days=60)).isoformat()},300,老客户",
        f"{mob_b},导入乙,,,,,,,,",
        "12345,格式错,,,,,,,,",
        f"{mobile()},金额错,,1.234,,,,,,",
        f"{mob_a},重复行,,,,,,,,",
        f"{existing_mobile},已存在,,,,,,,,",
        f"{mobile()},等级错,PLATINUM,,,,,,,",
        f"{mobile()},缺次数,,,,FOOT3,,,,",
        f"\"{mob_c}\",\"丙, 带逗号\",,0.01,,,,,,",
    ])
    a("POST", "/member/import/precheck", {"fileName": "old.csv", "csvText": csv}, token=clerk, expect_code=FORBIDDEN)
    check("无导入权限的店员不能预检", True)
    rep = a("POST", "/member/import/precheck", {"fileName": "old.csv", "csvText": csv})
    bt = rep["batch"]
    statuses = {r["rowNo"]: r["status"] for r in rep["problems"]}
    check("预检报告：9 行，有效 3、格式错误 4、文件内重复 1、已存在 1；未知列提示",
          bt["totalRows"] == 9 and bt["validRows"] == 3 and bt["errorRows"] == 4 and bt["duplicateRows"] == 1
          and bt["existingRows"] == 1 and statuses.get(6) == "DUPLICATE" and statuses.get(7) == "EXISTING"
          and rep["unknownHeaders"] == ["备注"], json.dumps(bt, ensure_ascii=False))
    check("预检汇总储值本金 10051、赠送 2000", bt["totalPrincipal"] == 10051 and bt["totalBonus"] == 2000, str(bt))
    check("报告只有脱敏手机号，不返回密文", all("****" in (r["mobileMasked"] or "****") and not r.get("mobileCipher")
                                       for r in rep["problems"]) and existing_mobile not in json.dumps(rep), "")
    check("预检不写会员数据", a("GET", f"/member/find-by-mobile?mobile={mob_a}", store=None) is None)
    call("GET", f"/member/import/get?batchId={bt['id']}", boss_b, tb, expect_code=IMPORT_BATCH_NOT_EXISTS)
    check("品牌 B 看不到品牌 A 的导入批次", True)
    a("POST", "/member/import/run", {"batchId": bt["id"]}, expect_code=IMPORT_BATCH_STATUS)
    a("POST", "/member/import/confirm", {"batchId": bt["id"]}, store=None)
    r1 = a("POST", "/member/import/run", {"batchId": bt["id"], "maxRows": 1})
    check("分批导入：第一批 1 行，批次仍在导入中（可续传）", r1["status"] == "IMPORTING" and r1["importedRows"] == 1, str(r1))
    r2 = a("POST", "/member/import/run", {"batchId": bt["id"], "maxRows": 500})
    check("续传完成：导入 3 行，批次 DONE", r2["status"] == "DONE" and r2["importedRows"] == 3, str(r2))
    a("POST", "/member/import/run", {"batchId": bt["id"]}, expect_code=IMPORT_BATCH_STATUS)
    ma = a("GET", f"/member/find-by-mobile?mobile={mob_a}", store=None)
    check("导入的会员：来源 MIGRATION、等级 GOLD、开卡门店为导入门店",
          ma["source"] == "MIGRATION" and ma["levelCode"] == "GOLD" and same(ma["homeStoreId"], s1), str(ma))
    acc = a("GET", f"/trade/sv/account?memberId={ma['id']}")
    check("储值期初：本金 10050、赠送 2000", acc["principalBalance"] == 10050 and acc["bonusBalance"] == 2000, str(acc))
    cards_a = a("GET", f"/member/card/list?memberId={ma['id']}", store=None)
    check("次卡剩余 5 次、来源 IMPORT、按导入的到期日",
          len(cards_a) == 1 and cards_a[0]["remainingTimes"] == 5 and cards_a[0]["card"]["source"] == "IMPORT", str(cards_a))
    pts_a = a("GET", f"/member/points/summary?memberId={ma['id']}", store=None)
    check("积分 300（IMPORT 流水）", pts_a["balance"] == 300
          and a("GET", f"/member/points/ledger?memberId={ma['id']}", store=None)[0]["entryType"] == "IMPORT")
    mc = a("GET", f"/member/find-by-mobile?mobile={mob_c}", store=None)
    check("带引号与逗号的 CSV 字段正确解析", mc["nickname"] == "丙, 带逗号"
          and a("GET", f"/trade/sv/account?memberId={mc['id']}")["principalBalance"] == 1, str(mc))
    rows = a("GET", f"/member/import/rows?batchId={bt['id']}&status=IMPORTED", store=None)
    check("导入行可审计：3 行 IMPORTED 记会员编号，不返回密文 / 盲索引",
          len(rows) == 3 and all(r["memberId"] and not r.get("mobileCipher") and not r.get("mobileBlind") for r in rows))
    rep2 = a("POST", "/member/import/precheck", {"fileName": "again.csv", "csvText": csv})
    check("同一文件再预检：已导入的行都变成已存在", rep2["batch"]["existingRows"] == 4 and rep2["batch"]["validRows"] == 0,
          str(rep2["batch"]))
    a("POST", "/member/import/cancel", {"batchId": rep2["batch"]["id"]}, store=None)
    check("导入批次列表（审计）含两批", len(a("GET", "/member/import/list", store=None)) == 2)

    # ======================================================================
    print("== 5. 优惠券")
    t10 = a("POST", "/marketing/coupon-template/save", {"code": "CASH10", "name": "满 50 减 10", "couponType": "CASH",
                                                        "faceValue": 1000, "minSpend": 5000, "currency": "CNY",
                                                        "validDays": 7, "perMemberLimit": 1, "claimable": True}, store=None)
    c_m2 = a("POST", "/marketing/coupon/claim", {"templateId": t10["id"], "memberId": m2, "idempotencyKey": key()}, store=None)
    a("POST", "/marketing/coupon/claim", {"templateId": t10["id"], "memberId": m2, "idempotencyKey": key()}, store=None,
      expect_code=COUPON_MEMBER_LIMIT)
    check("领券：每人限领 1 张", c_m2["status"] == "UNUSED" and c_m2["source"] == "CLAIM")
    q5 = a("POST", "/marketing/coupon-template/save", {"code": "Q5", "name": "限量 5 张", "couponType": "CASH",
                                                       "faceValue": 100, "currency": "CNY", "validDays": 7, "totalQuota": 5},
           store=None)

    def issue(_):
        return raw("POST", "/marketing/coupon/issue", boss, ta, None,
                   {"templateId": q5["id"], "memberId": m3, "idempotencyKey": key()})[0]

    with concurrent.futures.ThreadPoolExecutor(8) as ex:
        codes = list(ex.map(issue, range(12)))
    q5 = [t for t in a("GET", "/marketing/coupon-template/list", store=None) if t["code"] == "Q5"][0]
    check("12 个并发发券、总量 5：恰好 5 张成功，已发数量 5", codes.count(0) == 5 and codes.count(COUPON_QUOTA_EXHAUSTED) == 7
          and q5["issuedCount"] == 5, str(codes))

    sid, _ = session(m2, [("PRODUCT", "洋酒", 1, 3000)])
    settle(sid)
    a("POST", "/member/benefit/redeem-coupon", {"sessionId": sid, "couponId": c_m2["id"], "idempotencyKey": key()},
      expect_code=COUPON_MIN_SPEND)
    check("未达门槛不能用券", True)
    pay_cash(bill_of(sid)["bill"]["id"], 3000)
    sid_a, _ = session(m2, [("PRODUCT", "洋酒", 1, 6000)])
    sid_b, _ = session(m2, [("PRODUCT", "洋酒", 1, 6000)])
    settle(sid_a)
    settle(sid_b)

    def redeem_coupon(s_id):
        return raw("POST", "/member/benefit/redeem-coupon", boss, ta, s1,
                   {"sessionId": s_id, "couponId": c_m2["id"], "idempotencyKey": key()})[0]

    with concurrent.futures.ThreadPoolExecutor(2) as ex:
        codes = list(ex.map(redeem_coupon, [sid_a, sid_b]))
    check("同一张券在两张账单上并发核销：只有一个成功", codes.count(0) == 1 and codes.count(COUPON_NOT_USABLE) == 1, str(codes))
    won, lost = (sid_a, sid_b) if codes[0] == 0 else (sid_b, sid_a)
    d = bill_of(won)
    coupons = {c["id"]: c for c in a("GET", f"/marketing/coupon/list?memberId={m2}", store=None)}
    check("核销写 COUPON 折扣明细 -1000，应收 5000，券 USED 记账单",
          d["bill"]["amountDue"] == 5000 and any(i["itemType"] == "COUPON" and i["amount"] == -1000 for i in d["items"])
          and coupons[c_m2["id"]]["status"] == "USED" and same(coupons[c_m2["id"]]["usedBillId"], d["bill"]["id"]), str(d["bill"]))
    a("POST", f"/trade/bill/cancel-settle?billId={d['bill']['id']}")
    coupons = {c["id"]: c for c in a("GET", f"/marketing/coupon/list?memberId={m2}", store=None)}
    check("取消结账：券归还为未使用", coupons[c_m2["id"]]["status"] == "UNUSED" and coupons[c_m2["id"]]["usedBillId"] is None)
    settle(won)
    a("POST", "/member/benefit/redeem-coupon", {"sessionId": won, "couponId": c_m2["id"], "idempotencyKey": key()})
    other = a("POST", "/marketing/coupon/issue", {"templateId": ex_tpl["id"], "memberId": m2,
                                                  "idempotencyKey": key()}, store=None)
    a("POST", "/member/benefit/redeem-coupon", {"sessionId": won, "couponId": other["id"], "idempotencyKey": key()},
      expect_code=COUPON_PER_BILL_LIMIT)
    m3_coupon = [c for c in a("GET", f"/marketing/coupon/list?memberId={m3}", store=None) if c["status"] == "UNUSED"][0]
    a("POST", "/member/benefit/redeem-coupon", {"sessionId": lost, "couponId": m3_coupon["id"], "idempotencyKey": key()},
      expect_code=BENEFIT_NOT_MEMBER_ASSET)
    check("每单最多 1 张券；不能用别人的券", True)
    pay_cash(bill_of(won)["bill"]["id"], 5000)
    disc = a("POST", "/marketing/coupon-template/save", {"code": "D88", "name": "88 折券（最多抵 5 元）", "couponType": "DISCOUNT",
                                                         "faceValue": 8800, "maxDiscount": 500, "currency": "CNY",
                                                         "validDays": 7}, store=None)
    dc = a("POST", "/marketing/coupon/issue", {"templateId": disc["id"], "memberId": m2, "idempotencyKey": key()}, store=None)
    it = a("POST", "/member/benefit/redeem-coupon", {"sessionId": lost, "couponId": dc["id"], "idempotencyKey": key()})
    check("折扣券：6000 × 12% = 720，封顶 500", it["amount"] == -500, str(it))
    pay_cash(bill_of(lost)["bill"]["id"], 5500)
    check("品牌 B 查不到品牌 A 会员的券", call("GET", f"/marketing/coupon/list?memberId={m2}", boss_b, tb) == [])

    # ======================================================================
    print("== 6. 人群与活动")
    a("POST", "/member/tags", {"memberId": m2, "add": ["VIP"]}, store=None)
    prev = a("POST", "/marketing/segment/preview", {"tags": ["VIP"]}, store=None)
    check("人群预览：标签 VIP 1 人，手机号脱敏", prev["count"] == 1 and "****" in prev["sample"][0]["mobileMasked"], str(prev))
    prev2 = a("POST", "/marketing/segment/preview", {"minVisits": 5}, store=None)
    check("按到店次数圈选（≥5 次：李四、王五）", prev2["count"] == 2, str(prev2))
    seg = a("POST", "/marketing/segment/save", {"name": "VIP", "conditions": {"tags": ["VIP"]}}, store=None)
    push_tpl = a("POST", "/marketing/coupon-template/save", {"code": "PUSH20", "name": "回店礼 20 元", "couponType": "CASH",
                                                             "faceValue": 2000, "currency": "CNY", "validDays": 7}, store=None)
    camp = a("POST", "/marketing/campaign/save", {"name": "VIP 发券", "campaignType": "COUPON_PUSH", "segmentId": seg["id"],
                                                  "couponTemplateId": push_tpl["id"], "channel": "SMS",
                                                  "messageTemplate": "{nickname}，送你{couponName}，{expireDate} 前有效，回 TD 退订"},
             store=None)
    a("POST", "/marketing/campaign/execute", {"id": camp["id"]}, store=None, expect_code=CAMPAIGN_STATUS)
    a("POST", "/marketing/campaign/status", {"id": camp["id"], "action": "activate"}, store=None)
    run = a("POST", "/marketing/campaign/execute", {"id": camp["id"]}, store=None)
    run2 = a("POST", "/marketing/campaign/execute", {"id": camp["id"]}, store=None)
    touches = a("GET", f"/marketing/touch/list?campaignId={camp['id']}", store=None)
    msgs = a("GET", "/marketing/mock-channel/messages", store=None)
    check("人群发券：批次 DONE、发送 1 条、发券 1 张；再执行同一批次不重复",
          run["status"] == "DONE" and run["sent"] == 1 and run["couponsIssued"] == 1 and same(run["id"], run2["id"])
          and len(touches) == 1, str(run))
    check("触达记录：SENT、收件人脱敏、内容已渲染；模拟通道记录了发送内容",
          touches[0]["status"] == "SENT" and "****" in touches[0]["recipientMasked"] and "李四" in touches[0]["content"]
          and "回店礼 20 元" in touches[0]["content"] and any(m["content"] == touches[0]["content"] for m in msgs),
          str(touches[0]))

    a("POST", "/marketing/unsubscribe", {"memberId": m2, "channel": "SMS", "reason": "回复 TD"}, store=None)
    camp2 = a("POST", "/marketing/campaign/save", {"name": "VIP 二次", "campaignType": "COUPON_PUSH", "segmentId": seg["id"],
                                                   "couponTemplateId": push_tpl["id"], "channel": "SMS",
                                                   "messageTemplate": "{nickname}，再送一张"}, store=None)
    a("POST", "/marketing/campaign/status", {"id": camp2["id"], "action": "activate"}, store=None)
    a("POST", "/marketing/campaign/execute", {"id": camp2["id"]}, store=None)
    t2 = a("GET", f"/marketing/touch/list?campaignId={camp2['id']}", store=None)
    check("退订后：不发消息（SKIPPED_UNSUB），券仍发到账户", t2[0]["status"] == "SKIPPED_UNSUB" and t2[0]["couponId"], str(t2))
    a("POST", "/marketing/resubscribe", {"memberId": m2, "channel": "SMS"}, store=None)
    a("POST", "/store/config/set", {"key": "marketing.freq.maxTouches", "level": "BRAND", "value": "1"}, store=None)
    camp3 = a("POST", "/marketing/campaign/save", {"name": "VIP 三次", "campaignType": "COUPON_PUSH", "segmentId": seg["id"],
                                                   "channel": "SMS", "messageTemplate": "{nickname}，周末见"}, store=None)
    a("POST", "/marketing/campaign/status", {"id": camp3["id"], "action": "activate"}, store=None)
    a("POST", "/marketing/campaign/execute", {"id": camp3["id"]}, store=None)
    t3 = a("GET", f"/marketing/touch/list?campaignId={camp3['id']}", store=None)
    check("频控：7 天内最多 1 条，超出的 SKIPPED_FREQ", t3[0]["status"] == "SKIPPED_FREQ", str(t3))
    a("POST", "/store/config/set", {"key": "marketing.freq.maxTouches", "level": "BRAND", "value": "0"}, store=None)

    # 归因：李四收到发券短信后到店消费并用券
    push_coupon = [c for c in a("GET", f"/marketing/coupon/list?memberId={m2}", store=None)
                   if same(c["campaignId"], camp["id"])][0]
    sid, _ = session(m2, [("PRODUCT", "洋酒", 1, 8000)])
    settle(sid)
    a("POST", "/member/benefit/redeem-coupon", {"sessionId": sid, "couponId": push_coupon["id"], "idempotencyKey": key()})
    pay_cash(bill_of(sid)["bill"]["id"], 6000)
    stats = a("GET", f"/marketing/campaign/stats?id={camp['id']}", store=None)
    check("效果统计：发送 1、发券 1、核销 1（抵 2000）、到店 1、带来消费 6000",
          stats["sent"] == 1 and stats["couponsIssued"] == 1 and stats["couponsUsed"] == 1 and stats["couponDiscount"] == 2000
          and stats["visits"] == 1 and stats["revenue"] == 6000, json.dumps(stats, ensure_ascii=False)[:300])

    print("== 6b. 生日关怀与沉睡唤醒（定时任务）")
    bday = today + datetime.timedelta(days=2)
    m5 = open_member("赵六", birthday=f"{bday.month:02d}-{bday.day:02d}")
    bcamp = a("POST", "/marketing/campaign/save", {"name": "生日关怀", "campaignType": "BIRTHDAY", "params": {"daysBefore": 3},
                                                   "couponTemplateId": push_tpl["id"], "channel": "SMS",
                                                   "messageTemplate": "{nickname} 生日快乐，送你{couponName}"}, store=None)
    a("POST", "/marketing/campaign/status", {"id": bcamp["id"], "action": "activate"}, store=None)
    a("POST", "/marketing/job/run", store=None)
    a("POST", "/marketing/job/run", store=None)
    bt_touch = a("GET", f"/marketing/touch/list?campaignId={bcamp['id']}", store=None)
    check("生日关怀：两天后生日的会员被触达并发券；任务重复执行不重复发",
          len(bt_touch) == 1 and same(bt_touch[0]["memberId"], m5) and bt_touch[0]["status"] == "SENT"
          and bt_touch[0]["dedupKey"] == f"bday:{bday.year}", str(bt_touch))
    dcamp = a("POST", "/marketing/campaign/save", {"name": "沉睡唤醒", "campaignType": "DORMANT", "params": {"dormantDays": 2},
                                                   "channel": "SMS", "messageTemplate": "{nickname}，好久不见"}, store=None)
    a("POST", "/marketing/campaign/status", {"id": dcamp["id"], "action": "activate"}, store=None)
    a("POST", "/marketing/job/run", store=None)
    check("沉睡唤醒：今天刚到店的会员不触达", a("GET", f"/marketing/touch/list?campaignId={dcamp['id']}", store=None) == [])
    clock(3 * 24 * 60)
    a("POST", "/marketing/job/run", store=None)
    a("POST", "/marketing/job/run", store=None)
    dt = a("GET", f"/marketing/touch/list?campaignId={dcamp['id']}", store=None)
    touched = {str(t["memberId"]) for t in dt}
    check("3 天后：到过店的会员被唤醒（每段沉睡只触达一次），从没到过店的不算",
          {str(m1), str(m2), str(m3)} <= touched and str(m5) not in touched and len(dt) == len(touched), str(touched))

    print("== 6c. 充值送")
    big = a("POST", "/marketing/coupon-template/save", {"code": "RCG", "name": "充值礼券", "couponType": "CASH",
                                                        "faceValue": 3000, "currency": "CNY", "validDays": 30}, store=None)
    rcamp = a("POST", "/marketing/campaign/save", {"name": "充值送", "campaignType": "RECHARGE_BONUS", "params": {"tiers": [
        {"minPrincipal": 10000, "bonus": 1000}, {"minPrincipal": 50000, "bonus": 8000, "couponTemplateId": big["id"]}]}},
             store=None)
    a("POST", "/marketing/campaign/status", {"id": rcamp["id"], "action": "activate"}, store=None)
    before = a("GET", f"/trade/sv/account?memberId={m2}")
    rkey = key()
    rr = a("POST", "/marketing/recharge", {"memberId": m2, "principal": 60000, "idempotencyKey": rkey})
    rr2 = a("POST", "/marketing/recharge", {"memberId": m2, "principal": 60000, "idempotencyKey": rkey})
    after = a("GET", f"/trade/sv/account?memberId={m2}")
    check("充值 600 命中最高档：送赠送金 80 + 礼券；重放不重复",
          rr["grant"]["bonus"] == 8000 and rr["coupon"] and same(rr["campaignId"], rcamp["id"]) and same(rr["grant"]["id"], rr2["grant"]["id"])
          and after["principalBalance"] - before["principalBalance"] == 60000 and after["bonusBalance"] - before["bonusBalance"] == 8000,
          str(rr["grant"]))
    small = a("POST", "/marketing/recharge", {"memberId": m2, "principal": 5000, "idempotencyKey": key()})
    check("未达档位只充值不送", small["grant"]["bonus"] == 0 and small["campaignId"] is None and small["coupon"] is None)
    rs = a("GET", f"/marketing/campaign/stats?id={rcamp['id']}", store=None)
    check("充值送统计：1 笔、本金 60000、赠送 8000、发券 1", rs["recharges"] == 1 and rs["rechargePrincipal"] == 60000
          and rs["rechargeBonus"] == 8000 and rs["couponsIssued"] == 1, str(rs))

    # ======================================================================
    print("== 7. 过期任务")
    clock(31 * 24 * 60)
    res = a("POST", "/marketing/job/run", store=None)
    check("过期任务：券、积分、次卡都有到期处理", res["couponsExpired"] > 0 and res["pointsExpired"] > 0 and res["cardsExpired"] > 0,
          str(res))
    check("次卡到期 → EXPIRED、次数清零", a("GET", f"/member/card/get?id={c1['id']}", store=None)["card"]["status"] == "EXPIRED"
          and a("GET", f"/member/card/get?id={c1['id']}", store=None)["remainingTimes"] == 0)
    s3 = a("GET", f"/member/points/summary?memberId={m3}", store=None)
    check("积分到期清零并写 EXPIRE 流水", s3["balance"] == 0 and s3["totalExpired"] > 0
          and any(l["entryType"] == "EXPIRE" for l in a("GET", f"/member/points/ledger?memberId={m3}", store=None)), str(s3))
    check("券到期 → EXPIRED", any(c["status"] == "EXPIRED" for c in a("GET", f"/marketing/coupon/list?memberId={m2}", store=None)))
    res2 = a("POST", "/marketing/job/run", store=None)
    check("过期任务幂等：再跑一次不再处理", res2["couponsExpired"] == 0 and res2["pointsExpired"] == 0 and res2["cardsExpired"] == 0,
          str(res2))
    call("POST", "/trade/debug/clock/reset", platform, 1)

    print("== 7b. 次卡按商品编号匹配（包房服务点单写账带 SVC_PRODUCT + 商品编号）")
    cat = a("POST", "/service/menu/category/save", {"name": "小吃", "sort": 1, "status": 0}, store=None)
    platter = a("POST", "/service/menu/product/save", {
        "categoryId": cat["id"], "code": "PLATTER", "name": "水果拼盘", "station": "NONE", "currency": "CNY",
        "specs": [{"specName": "大份", "price": 8800}]}, store=None)
    pid = platter["product"]["id"]
    a("POST", "/member/card-type/save", {"code": "BADREF", "name": "x", "entries": [
        {"refs": [{"refType": "ROOM", "refId": "1"}], "times": 1}], "validDays": 30, "price": 1, "currency": "CNY"},
      store=None, expect_code=1_112_001_001)
    check("适用项类型只能是商品 / 服务项目", True)
    by_ref = a("POST", "/member/card-type/save", {"code": "PLATTER2", "name": "拼盘 2 次卡", "entries": [
        {"refs": [{"refType": "SVC_PRODUCT", "refId": str(pid), "code": "PLATTER", "name": "水果拼盘"}], "times": 2}],
        "validDays": 30, "price": 10000, "currency": "CNY"}, store=None)
    entries = json.loads(by_ref["entries"]) if isinstance(by_ref["entries"], str) else by_ref["entries"]
    check("卡种按编号登记（只有 refs 也可以）", entries[0]["refs"][0]["refType"] == "SVC_PRODUCT"
          and same(entries[0]["refs"][0]["refId"], pid), str(entries))
    by_name = a("POST", "/member/card-type/save", {"code": "FRUITNAME", "name": "果盘名称卡", "entries": [
        {"items": ["果盘"], "times": 2}], "validDays": 30, "price": 10000, "currency": "CNY"}, store=None)
    m_ref = open_member("王五")
    cr = a("POST", "/member/benefit/card/sell", {"memberId": m_ref, "cardTypeId": by_ref["id"], "payMethod": "CASH",
                                                 "idempotencyKey": key()})
    cn = a("POST", "/member/benefit/card/sell", {"memberId": m_ref, "cardTypeId": by_name["id"], "payMethod": "CASH",
                                                 "idempotencyKey": key()})
    sid_p, _ = session(m_ref, [])
    order = a("POST", "/service/order/place", {"sessionId": sid_p, "lines": [
        {"skuId": platter["skus"][0]["id"], "quantity": 1}], "idempotencyKey": key()})
    pitem = next(i for i in bill_of(sid_p)["items"] if same(i["id"], order["lines"][0]["billItemId"]))
    check("点单明细带商品编号，名称是“商品（规格）”", pitem["refType"] == "SVC_PRODUCT" and same(pitem["refId"], pid)
          and pitem["name"] == "水果拼盘（大份）", str(pitem))
    settle(sid_p)
    a("POST", "/member/benefit/redeem-card", {"sessionId": sid_p, "cardId": cn["id"], "billItemId": pitem["id"],
                                              "idempotencyKey": key()}, expect_code=CARD_ITEM_NOT_APPLICABLE)
    check("名称不同（果盘 ≠ 水果拼盘）的名称卡不适用", True)
    it_p = a("POST", "/member/benefit/redeem-card", {"sessionId": sid_p, "cardId": cr["id"], "billItemId": pitem["id"],
                                                     "idempotencyKey": key()})
    dp = bill_of(sid_p)
    check("按编号核销：抵扣 8800、次数 2 → 1、应收 0 自动结清", it_p["amount"] == -8800
          and a("GET", f"/member/card/get?id={cr['id']}", store=None)["remainingTimes"] == 1
          and dp["bill"]["status"] == "PAID", str(dp["bill"]))
    business_dates.add(as_date(dp["bill"]["businessDate"]))

    # ======================================================================
    print("== 8. 跨品牌隔离与对账")
    call("GET", f"/member/card/get?id={c1['id']}", boss_b, tb, expect_code=CARD_NOT_EXISTS)
    call("GET", f"/member/points/summary?memberId={m3}", boss_b, tb, expect_code=MEMBER_NOT_EXISTS)
    call("GET", f"/marketing/campaign/stats?id={camp['id']}", boss_b, tb, expect_code=CAMPAIGN_NOT_EXISTS)
    check("品牌 B 查不到品牌 A 的卡、积分、活动", call("GET", "/marketing/campaign/list", boss_b, tb) == []
          and call("GET", "/member/card-type/list", boss_b, tb) == [])
    for bd in sorted(business_dates | {as_date(bill_of(sid)["bill"]["businessDate"])}):
        rep = a("GET", f"/trade/reconcile/daily?businessDate={bd}")
        check(f"{bd} 对账平衡（明细 = 应收 = 收款；储值余额 = 流水，含期初 / 退卡退回 / 充值送）",
              rep["balanced"] and rep["paidBillsChecked"] > 0, str(rep["mismatches"])[:500])

    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    try:
        main()
    except urllib.error.HTTPError as e:
        print("HTTP 错误：", e.code, e.read().decode()[:500])
        raise
