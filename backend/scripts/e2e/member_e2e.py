#!/usr/bin/env python3
"""
会员档案 端到端验收：
  1. 等级表（品牌自定义）、配置项 member.scope 已登记（默认 BRAND）
  2. 前台开卡：新建 / 同手机号再开返回已有；开卡即得门槛为 0 的等级；不返回全局账号编号
  3. 同手机号并发开卡只建一条
  4. 两个品牌同手机号各自独立（互相查不到、改不到）
  5. 脱敏与明文：默认脱敏；无 member:mobile:view 被拒；查看明文必须填原因并写审计；审计按品牌隔离
  6. 改资料、打标签、按手机号 / 标签 / 等级筛选
  7. 会员绑定会话后结账享受等级折扣（发布一条由等级表生成 discountBps 表达式的规则），散客不打折，计价过程记录会员
  8. 到店统计在结账后更新；重复结账、收款重放（含并发重放）不重复计；常用门店
  9. 储值按会员关联：账户不属于会话会员时拒绝，明确代付才允许并记录
 10. 会员通用范围 HOME_STORE：其他门店按散客计价、不能用 / 充储值
 11. 对账平衡

前提：服务已在 BASE_URL 启动，开启调试时钟（application-local 默认开启）。
用法：BASE_URL=http://localhost:48085 python3 -I backend/scripts/e2e/member_e2e.py
"""
import concurrent.futures
import json
import os
import random
import string
import urllib.request
import uuid

BASE = os.environ.get("BASE_URL", "http://localhost:48080") + "/admin-api"
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []

FORBIDDEN = 403
BAD_REQUEST = 400
BILL_NOT_OPEN = 1_101_001_001
BILL_OVERPAY = 1_101_001_003
MEMBER_NOT_EXISTS = 1_106_000_000
MEMBER_SCOPE_DENIED = 1_106_003_000
SV_NOT_SESSION_MEMBER = 1_106_003_001
SCOPE = "member.scope"

STORE_MENUS = [900000, 900001, 900002, 900003, 900010, 900011, 900012, 900013, 900020, 900021, 900022, 900023,
               900030, 900031, 900032]
TRADE_MENUS = [900100, 900101, 900102, 900103, 900104, 900110, 900111, 900120, 900130, 900131, 900140, 900141, 900142]
MEMBER_MENUS = [900400, 900401, 900402, 900403, 900404, 900405, 900406, 900407]
# 店员：营业 + 会员档案查询 / 开卡 / 改资料，没有"查看手机号明文"（900404）和审计（900407）
CLERK_MENUS = [900000, 900010, 900020, 900100, 900101, 900102, 900103, 900104, 900110, 900111,
               900400, 900401, 900402, 900403]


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


def disc(subtotal, bps):
    """与规则引擎一致的四舍五入：subtotal × bps / 10000"""
    return (subtotal * bps + 5000) // 10000


def as_date(v):
    return "%04d-%02d-%02d" % tuple(v) if isinstance(v, list) else v


def mobile():
    return "139" + "".join(random.choices(string.digits, k=8))


def pricing_rule(discount_expr):
    return {
        "ruleId": "room-member", "version": 1, "effectiveFrom": "2026-01-01T00:00:00+08:00", "kind": "ROOM_PRICING",
        "currency": "CNY", "businessDayCutover": "06:00",
        "timeBands": [{"code": "ALL", "start": "06:00"}],
        "calendar": {"weekendDays": ["SAT", "SUN"], "holidays": [], "makeupWorkdays": []},
        "priceTable": [{"roomType": "*", "dayType": "*", "band": "*", "pricePerHour": 9800, "minCharge": 0}],
        "expressions": {"freeMinutes": "0", "discountBps": discount_expr}}


def main():
    print(f"== 准备：两个品牌（A 两家门店、B 一家）、店员账号（后缀 {SUFFIX}）")
    platform = call("POST", "/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]
    base_menus = call("GET", "/system/tenant-package/get?id=111", platform, 1)["menuIds"]
    package_id = call("POST", "/system/tenant-package/create", platform, 1, body={
        "name": f"会员-{SUFFIX}", "status": 0,
        "menuIds": sorted(set(base_menus) | set(STORE_MENUS) | set(TRADE_MENUS) | set(MEMBER_MENUS))})

    def new_brand(tag, stores):
        tenant = call("POST", "/system/tenant/create", platform, 1, body={
            "name": f"会员测试{tag}{SUFFIX}", "contactName": "老板", "contactMobile": "13800000009", "status": 0,
            "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
            "username": f"boss{tag}{SUFFIX}", "password": "Boss@12345"})
        boss = call("POST", "/system/auth/login", tenant=tenant,
                    body={"username": f"boss{tag}{SUFFIX}", "password": "Boss@12345"})["accessToken"]
        entity = call("POST", "/store/legal-entity/save", boss, tenant, body={"name": f"会员测试公司{tag}", "entityType": 1})
        ids = []
        for code in stores:
            ids.append(call("POST", "/store/store/setup", boss, tenant, body={
                "legalEntityId": entity, "code": code, "name": f"会员测试店{code}", "timezone": "Asia/Shanghai",
                "currency": "CNY", "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 8}]}]}))
        return tenant, boss, ids

    ta, boss, (s1, s2) = new_brand("A", ("M01", "M02"))
    tb, boss_b, (sb,) = new_brand("B", ("N01",))
    rooms = {s: [r["id"] for r in call("GET", "/store/room/list", boss, ta, s)] for s in (s1, s2)}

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

    call("POST", "/trade/debug/clock/reset", platform, 1)

    print("== 1. 等级表与配置项")
    items = {i["key"]: i for i in a("GET", "/store/config/list", store=None)}
    check("member.scope 已登记，默认 BRAND，只允许品牌层",
          SCOPE in items and items[SCOPE]["effectiveValue"] == "BRAND" and items[SCOPE]["overridableAt"] == ["BRAND"],
          str(items.get(SCOPE)))
    for code, name, rank, threshold, bps in (("SILVER", "银卡", 10, 0, 9500), ("GOLD", "金卡", 20, 30000, 8800)):
        a("POST", "/member/level/save", {"levelCode": code, "name": name, "levelRank": rank,
                                         "thresholdSpend": threshold, "currency": "CNY", "discountBps": bps}, store=None)
    a("POST", "/member/level/save", {"levelCode": "bad code", "name": "x", "levelRank": 1, "thresholdSpend": 0,
                                     "currency": "CNY", "discountBps": 10000}, expect_code=1_106_001_001, store=None)
    levels = a("GET", "/member/level/list", store=None)
    check("等级表两级（按高低排序），非法编码被拒", [l["levelCode"] for l in levels] == ["SILVER", "GOLD"])
    expr = a("GET", "/member/level/discount-expression", store=None)
    check("按等级表生成折扣表达式", "memberLevel == 'GOLD' ? 8800" in expr and "memberLevel == 'SILVER' ? 9500" in expr, expr)
    check("品牌 B 看不到品牌 A 的等级", call("GET", "/member/level/list", boss_b, tb) == [])

    print("== 2. 前台开卡")
    m1_mobile = mobile()
    r = a("POST", "/member/open", {"mobile": m1_mobile, "nickname": "张三", "gender": 1, "birthday": "08-15"}, token=clerk)
    m1 = r["member"]["id"]
    check("新开卡 created=true，开卡门店为当前门店，来源前台",
          r["created"] and same(r["member"]["homeStoreId"], s1) and r["member"]["source"] == "FRONT_DESK", str(r))
    check("手机号脱敏显示", r["member"]["mobileMasked"] == m1_mobile[:3] + "****" + m1_mobile[-4:], r["member"]["mobileMasked"])
    check("开卡即得门槛为 0 的等级（银卡）", r["member"]["levelCode"] == "SILVER" and r["member"]["levelName"] == "银卡")
    check("不返回全局账号编号", "accountId" not in r["member"] and "accountId" not in json.dumps(r))
    r2 = a("POST", "/member/open", {"mobile": m1_mobile, "nickname": "改名"}, token=clerk)
    check("同手机号再开卡返回已有档案", not r2["created"] and same(r2["member"]["id"], m1) and r2["member"]["nickname"] == "张三")
    a("POST", "/member/open", {"mobile": "12"}, expect_code=1_100_005_000)
    check("手机号格式不正确被拒", True)
    a("POST", "/member/open", {"mobile": mobile(), "birthday": "13-40"}, expect_code=1_106_000_002)
    check("生日格式不正确被拒", True)
    call("POST", "/member/open", boss, ta, None, {"mobile": mobile()}, expect_code=BAD_REQUEST)
    check("开卡必须带门店（记开卡门店）", True)

    print("== 3. 同手机号并发开卡只建一条")
    m2_mobile = mobile()
    with concurrent.futures.ThreadPoolExecutor(12) as pool:
        results = list(pool.map(lambda i: a("POST", "/member/open", {"mobile": m2_mobile, "nickname": f"并发{i}"}),
                                range(12)))
    ids = {str(x["member"]["id"]) for x in results}
    check("12 个并发开卡请求返回同一会员", len(ids) == 1, str(ids))
    check("只有一个请求真正新建", sum(1 for x in results if x["created"]) == 1)
    page = a("GET", f"/member/page?pageNo=1&pageSize=10&mobile={m2_mobile}", store=None)
    check("按手机号（盲索引）只查到一条", page["total"] == 1)
    m2 = results[0]["member"]["id"]

    print("== 4. 两个品牌同手机号各自独立")
    rb = call("POST", "/member/open", boss_b, tb, sb, {"mobile": m1_mobile, "nickname": "B的张三"})
    mb = rb["member"]["id"]
    check("品牌 B 同手机号新建自己的档案", rb["created"] and not same(mb, m1))
    check("品牌 B 的会员没有品牌 A 的等级与资料", rb["member"]["levelCode"] is None and rb["member"]["nickname"] == "B的张三")
    check("品牌 A 按手机号查到的是自己的", same(a("GET", f"/member/find-by-mobile?mobile={m1_mobile}", store=None)["id"], m1))
    check("品牌 B 按手机号查到的是自己的", same(call("GET", f"/member/find-by-mobile?mobile={m1_mobile}", boss_b, tb)["id"], mb))
    call("GET", f"/member/get?id={mb}", boss, ta, expect_code=MEMBER_NOT_EXISTS)
    call("POST", "/member/update", boss, ta, body={"id": mb, "nickname": "越权改"}, expect_code=MEMBER_NOT_EXISTS)
    call("POST", "/member/tags", boss, ta, body={"memberId": mb, "add": ["越权"]}, expect_code=MEMBER_NOT_EXISTS)
    call("POST", "/member/mobile/view", boss, ta, body={"id": mb, "reason": "越权"}, expect_code=MEMBER_NOT_EXISTS)
    check("品牌 A 查不到、改不到、标不到、看不到品牌 B 的会员", True)
    check("品牌 B 的资料未被改动", call("GET", f"/member/get?id={mb}", boss_b, tb)["nickname"] == "B的张三")
    lone = mobile()
    a("POST", "/member/open", {"mobile": lone})
    check("只在品牌 A 开卡的手机号，品牌 B 查不到（不透露其他品牌）",
          call("GET", f"/member/find-by-mobile?mobile={lone}", boss_b, tb) is None)
    check("品牌 A 列表不含品牌 B 会员", all(not same(x["id"], mb) for x in
                                         a("GET", "/member/page?pageNo=1&pageSize=100", store=None)["list"]))

    print("== 5. 脱敏与明文权限")
    detail = a("GET", f"/member/get?id={m1}", token=clerk, store=None)
    check("详情默认脱敏，不含明文", detail["mobileMasked"].count("*") == 4 and m1_mobile not in json.dumps(detail))
    call("POST", "/member/mobile/view", clerk, ta, body={"id": m1, "reason": "回访"}, expect_code=FORBIDDEN)
    check("没有 member:mobile:view 不能看明文", True)
    call("GET", f"/member/mobile-audit/list?memberId={m1}", clerk, ta, expect_code=FORBIDDEN)
    check("没有审计权限不能看审计", True)
    call("POST", "/member/mobile/view", boss, ta, body={"id": m1}, expect_code=BAD_REQUEST)
    check("查看明文必须填原因", True)
    plain = call("POST", "/member/mobile/view", boss, ta, body={"id": m1, "reason": "顾客来电核对"})
    check("有权限查看明文", plain["mobile"] == m1_mobile and plain["countryCallingCode"] == "86", str(plain))
    audits = call("GET", f"/member/mobile-audit/list?memberId={m1}", boss, ta)
    check("查看明文写审计（动作、原因、操作人）", len(audits) == 1 and audits[0]["action"] == "VIEW_MOBILE"
          and audits[0]["reason"] == "顾客来电核对" and audits[0]["operatorUserId"] is not None, str(audits))
    check("审计按品牌隔离", call("GET", "/member/mobile-audit/list", boss_b, tb) == [])

    print("== 6. 改资料、标签、筛选")
    up = a("POST", "/member/update", {"id": m1, "nickname": "张三丰", "birthday": "02-29", "levelCode": "GOLD"}, store=None)
    check("改昵称、生日、手工调等级", up["nickname"] == "张三丰" and up["birthday"] == "02-29" and up["levelCode"] == "GOLD")
    a("POST", "/member/update", {"id": m1, "levelCode": "NOPE"}, expect_code=1_106_001_000, store=None)
    check("不存在的等级被拒", True)
    tags = a("POST", "/member/tags", {"memberId": m1, "add": ["VIP", "夜场常客", "VIP"]}, store=None)
    check("打标签（去重、幂等）", sorted(tags) == sorted(["VIP", "夜场常客"]), str(tags))
    tags = a("POST", "/member/tags", {"memberId": m1, "add": ["生日月"], "remove": ["夜场常客"]}, store=None)
    check("去标签", sorted(tags) == sorted(["VIP", "生日月"]), str(tags))
    a("POST", "/member/tags", {"memberId": m2, "add": ["生日月"]}, store=None)
    by_tag = a("GET", "/member/page?pageNo=1&pageSize=10&tag=VIP", store=None)
    check("按标签筛", by_tag["total"] == 1 and same(by_tag["list"][0]["id"], m1))
    by_level = a("GET", "/member/page?pageNo=1&pageSize=10&levelCode=GOLD", store=None)
    check("按等级筛", by_level["total"] == 1 and same(by_level["list"][0]["id"], m1))
    check("标签人数统计", a("GET", "/member/tag/list", store=None) == {"VIP": 1, "生日月": 2})
    check("品牌 B 筛 VIP 为空", call("GET", "/member/page?pageNo=1&pageSize=10&tag=VIP", boss_b, tb)["total"] == 0)

    print("== 7. 会员绑定会话，结账享受等级折扣")
    call("POST", "/trade/rule/publish", boss, ta, body=pricing_rule(expr))
    for s in (s1, s2):
        a("PUT", "/store/store/update", {"id": s, "name": f"会员测试店{s}", "roomPricingRuleId": "room-member"}, store=None)
    sess_gold = a("POST", "/trade/session/open", {"roomId": rooms[s1][0], "memberId": m1, "idempotencyKey": key()})
    sess_walkin = a("POST", "/trade/session/open", {"roomId": rooms[s1][1], "idempotencyKey": key()})
    sess_silver = a("POST", "/trade/session/open", {"roomId": rooms[s1][2], "idempotencyKey": key()})
    a("POST", "/trade/session/bind-member", {"sessionId": sess_silver, "memberId": mb}, expect_code=MEMBER_NOT_EXISTS)
    check("不能绑定其他品牌的会员", True)
    a("POST", "/trade/session/bind-member", {"sessionId": sess_silver, "memberId": m2})
    check("开台后绑定会员", same(a("GET", f"/trade/session/get?id={sess_silver}")["session"]["memberId"], m2))
    for sid in (sess_gold, sess_walkin, sess_silver):
        a("POST", "/trade/bill/add-item", {"sessionId": sid, "itemType": "PRODUCT", "name": "果盘", "quantity": 1,
                                           "unitPrice": 10000, "idempotencyKey": key()})
    clock(60)
    bill_gold = a("POST", f"/trade/bill/start-settle?sessionId={sess_gold}")
    bill_walkin = a("POST", f"/trade/bill/start-settle?sessionId={sess_walkin}")
    bill_silver = a("POST", f"/trade/bill/start-settle?sessionId={sess_silver}")
    a("POST", "/trade/session/bind-member", {"sessionId": sess_gold, "memberId": m2}, expect_code=1_101_000_003)
    check("结账中不能再改绑会员", True)
    d_gold = json.loads(a("GET", f"/trade/session/get?id={sess_gold}")["bill"]["pricingDetail"])
    d_walkin = json.loads(a("GET", f"/trade/session/get?id={sess_walkin}")["bill"]["pricingDetail"])
    d_silver = json.loads(a("GET", f"/trade/session/get?id={sess_silver}")["bill"]["pricingDetail"])
    check("约 1 小时房费 ≈ 9800", all(abs(d["roomFee"] - 9800) <= 330 for d in (d_gold, d_walkin, d_silver)))
    check("散客不打折：应收 = 房费 + 商品 10000", bill_walkin["amountDue"] == d_walkin["roomFee"] + 10000
          and d_walkin["discountBps"] == 10000 and not d_walkin["member"]["isMember"], str(d_walkin))
    check("金卡 88 折（等级表 → 规则表达式）", d_gold["discountBps"] == 8800
          and bill_gold["amountDue"] == disc(d_gold["roomFee"] + 10000, 8800), str(bill_gold["amountDue"]))
    check("银卡 95 折", d_silver["discountBps"] == 9500
          and bill_silver["amountDue"] == disc(d_silver["roomFee"] + 10000, 9500), str(bill_silver["amountDue"]))
    due_gold, due_silver = bill_gold["amountDue"], bill_silver["amountDue"]
    check("计价过程记录会员身份", d_gold["member"]["isMember"] and d_gold["member"]["level"] == "GOLD"
          and same(d_gold["member"]["memberId"], m1), str(d_gold.get("member")))
    business_date = as_date(a("GET", f"/trade/session/get?id={sess_gold}")["session"]["businessDate"])

    print("== 8. 储值按会员关联、代付")
    a("POST", "/trade/sv/recharge", {"memberId": m1, "principal": 100000, "bonus": 0, "idempotencyKey": key()})
    acc1 = a("GET", f"/trade/sv/account?memberId={m1}")
    a("POST", "/trade/bill/pay", {"billId": bill_silver["id"], "method": "STORED_VALUE", "amount": 1000,
                                  "svAccountId": acc1["id"], "idempotencyKey": key()}, expect_code=SV_NOT_SESSION_MEMBER)
    check("储值账户不属于会话会员时拒绝", True)
    proxy = a("POST", "/trade/bill/pay", {"billId": bill_silver["id"], "method": "STORED_VALUE", "amount": 1000,
                                          "svAccountId": acc1["id"], "proxyPay": True, "idempotencyKey": key()})
    check("明确代付允许并记录（代付标记、储值所属会员）", proxy["proxyPay"] is True and same(proxy["svMemberId"], m1), str(proxy))
    pay_key = key()
    own = a("POST", "/trade/bill/pay", {"billId": bill_gold["id"], "method": "STORED_VALUE", "amount": due_gold,
                                        "svAccountId": acc1["id"], "idempotencyKey": pay_key})
    check("本人储值支付不算代付", own["proxyPay"] is False and same(own["svMemberId"], m1))
    check("储值余额扣减", a("GET", f"/trade/sv/account?memberId={m1}")["principalBalance"] == 100000 - 1000 - due_gold)

    print("== 9. 到店统计：结账后更新，重复结账 / 重放不重复计")
    g = a("GET", f"/member/get?id={m1}", store=None)
    check("结清后到店次数 1、累计消费 = 账单应收、常用门店为开卡门店",
          g["visitCount"] == 1 and g["totalSpend"] == due_gold and g["spendCurrency"] == "CNY"
          and same(g["favoriteStoreId"], s1), str(g))
    check("最近到店营业日 = 账单营业日", as_date(g["lastVisitDate"]) == business_date,
          f"{g['lastVisitDate']} vs {business_date}")
    replay = a("POST", "/trade/bill/pay", {"billId": bill_gold["id"], "method": "STORED_VALUE", "amount": due_gold,
                                           "svAccountId": acc1["id"], "idempotencyKey": pay_key})
    check("收款重放返回同一笔", same(replay["id"], own["id"]))
    a("POST", f"/trade/bill/start-settle?sessionId={sess_gold}", expect_code=BILL_NOT_OPEN)
    check("已结清不能再结账", True)
    check("重放 / 重复结账后到店次数仍为 1", a("GET", f"/member/get?id={m1}", store=None)["visitCount"] == 1)
    a("POST", "/trade/bill/pay", {"billId": bill_silver["id"], "method": "CASH", "amount": due_silver - 1000, "idempotencyKey": key()})
    a("POST", "/trade/bill/pay", {"billId": bill_walkin["id"], "method": "CASH", "amount": bill_walkin["amountDue"],
                                  "idempotencyKey": key()})
    g2 = a("GET", f"/member/get?id={m2}", store=None)
    check("代付的账单计入会话会员（银卡）的到店", g2["visitCount"] == 1 and g2["totalSpend"] == due_silver, str(g2))
    check("代付人（金卡）到店次数不变", a("GET", f"/member/get?id={m1}", store=None)["visitCount"] == 1)

    # 并发：同一账单 AA 两笔 + 每笔并发重放
    sess = a("POST", "/trade/session/open", {"roomId": rooms[s2][0], "memberId": m1, "idempotencyKey": key()}, store=s2)
    clock(60)
    bill = a("POST", f"/trade/bill/start-settle?sessionId={sess}", store=s2)
    due = bill["amountDue"]
    d = json.loads(a("GET", f"/trade/session/get?id={sess}", store=s2)["bill"]["pricingDetail"])
    check("其他门店（全品牌通用）也享受金卡折扣", d["member"]["isMember"] and due == disc(d["roomFee"], 8800), str(due))
    keys = [key(), key()]
    halves = [due // 2, due - due // 2]
    with concurrent.futures.ThreadPoolExecutor(10) as pool:
        futures = [pool.submit(raw, "POST", "/trade/bill/pay", boss, ta, s2,
                               {"billId": bill["id"], "method": "CASH", "amount": halves[i % 2], "idempotencyKey": keys[i % 2]})
                   for i in range(10)]
        results = [f.result() for f in futures]
    codes = [r[0] for r in results]
    # 同一幂等键的并发重放：先到的入账；与之并发、在其提交前进入的请求可能因"已付满"返回 BILL_OVERPAY（不会重复入账）
    check("AA 两笔并发重放只入账两笔、无其他错误", set(codes) <= {0, BILL_OVERPAY}
          and len({str(r[1]["id"]) for r in results if r[0] == 0}) == 2, str(codes))
    paid = a("GET", f"/trade/session/get?id={sess}", store=s2)
    check("账单结清且实收 = 应收", paid["bill"]["status"] == "PAID" and paid["bill"]["paidAmount"] == due
          and len(paid["payments"]) == 2, str(paid["bill"]))
    g = a("GET", f"/member/get?id={m1}", store=None)
    check("并发收款与重放只计一次到店（共 2 次），累计消费为两单之和",
          g["visitCount"] == 2 and g["totalSpend"] == due_gold + due, str(g))
    check("分店统计两家门店各 1 次", sorted((str(x["storeId"]), x["visitCount"]) for x in g["storeStats"])
          == sorted(((str(s1), 1), (str(s2), 1))), str(g["storeStats"]))

    print("== 10. 会员通用范围：仅开卡门店")
    a("POST", "/store/config/set", {"key": SCOPE, "level": "BRAND", "value": "HOME_STORE"}, store=None)
    a("POST", "/store/config/set", {"key": SCOPE, "level": "STORE", "value": "BRAND"}, store=s2,
      expect_code=1_100_006_001)
    check("member.scope 只能在品牌层设置", True)
    sess2 = a("POST", "/trade/session/open", {"roomId": rooms[s2][1], "memberId": m1, "idempotencyKey": key()}, store=s2)
    clock(60)
    bill2 = a("POST", f"/trade/bill/start-settle?sessionId={sess2}", store=s2)
    d2 = json.loads(a("GET", f"/trade/session/get?id={sess2}", store=s2)["bill"]["pricingDetail"])
    check("非开卡门店按散客计价（不打折），计价过程注明 OUT_OF_SCOPE",
          bill2["amountDue"] == d2["roomFee"] and d2["discountBps"] == 10000 and not d2["member"]["isMember"] and d2["member"]["note"] == "OUT_OF_SCOPE", str(d2.get("member")))
    a("POST", "/trade/bill/pay", {"billId": bill2["id"], "method": "STORED_VALUE", "amount": bill2["amountDue"],
                                  "svAccountId": acc1["id"], "idempotencyKey": key()}, store=s2, expect_code=MEMBER_SCOPE_DENIED)
    check("非开卡门店不能用该会员储值", True)
    a("POST", "/trade/sv/recharge", {"memberId": m1, "principal": 1000, "bonus": 0, "idempotencyKey": key()},
      store=s2, expect_code=MEMBER_SCOPE_DENIED)
    check("非开卡门店不能给该会员充值", True)
    a("POST", "/trade/bill/pay", {"billId": bill2["id"], "method": "CASH", "amount": bill2["amountDue"], "idempotencyKey": key()}, store=s2)
    g = a("GET", f"/member/get?id={m1}", store=None)
    check("范围外门店消费仍计到店（3 次），常用门店变为第二家", g["visitCount"] == 3 and same(g["favoriteStoreId"], s2), str(g))
    sess3 = a("POST", "/trade/session/open", {"roomId": rooms[s1][3], "memberId": m1, "idempotencyKey": key()})
    clock(60)
    bill3 = a("POST", f"/trade/bill/start-settle?sessionId={sess3}")
    d3 = json.loads(a("GET", f"/trade/session/get?id={sess3}")["bill"]["pricingDetail"])
    check("开卡门店仍享受折扣", d3["member"]["isMember"] and bill3["amountDue"] == disc(d3["roomFee"], 8800),
          str(bill3["amountDue"]))
    a("POST", "/trade/bill/pay", {"billId": bill3["id"], "method": "STORED_VALUE", "amount": bill3["amountDue"],
                                  "svAccountId": acc1["id"], "idempotencyKey": key()})
    check("开卡门店可用储值", True)
    a("DELETE", f"/store/config/delete?key={SCOPE}&level=BRAND", store=None)
    check("删除品牌配置后回落默认 BRAND", {i["key"]: i for i in a("GET", "/store/config/list", store=None)}[SCOPE]
          ["effectiveValue"] == "BRAND")

    print("== 11. 自动升级与对账")
    g = a("GET", f"/member/get?id={m2}", store=None)
    check("银卡累计未达金卡门槛 30000，仍为银卡", g["totalSpend"] < 30000 and g["levelCode"] == "SILVER", str(g))
    sess4 = a("POST", "/trade/session/open", {"roomId": rooms[s1][4], "memberId": m2, "idempotencyKey": key()})
    a("POST", "/trade/bill/add-item", {"sessionId": sess4, "itemType": "PRODUCT", "name": "洋酒", "quantity": 1,
                                       "unitPrice": 20000, "idempotencyKey": key()})
    clock(30)
    bill4 = a("POST", f"/trade/bill/start-settle?sessionId={sess4}")
    a("POST", "/trade/bill/pay", {"billId": bill4["id"], "method": "CASH", "amount": bill4["amountDue"], "idempotencyKey": key()})
    g = a("GET", f"/member/get?id={m2}", store=None)
    check("累计消费达到门槛自动升金卡", g["levelCode"] == "GOLD" and g["totalSpend"] >= 30000, str(g))
    for s in (s1, s2):
        report = a("GET", f"/trade/reconcile/daily?businessDate={business_date}", store=s)
        check(f"对账平衡（门店 {s}）", report["balanced"] and not report["mismatches"] and report["paidBillsChecked"] >= 1,
              str(report))

    call("POST", "/trade/debug/clock/reset", platform, 1)
    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    main()
