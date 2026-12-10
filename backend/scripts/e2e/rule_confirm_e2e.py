#!/usr/bin/env python3
"""
业务规则配置化 + 规则确认单（R1）端到端验收：
  1. 列出确认单：按分类、带平台默认值、中文名、PRODUCT-DECISIONS 条目编号；平台计费类不在单上
  2. 品牌改几项（退钟宽限、提前下钟计费、积分抵现上限、打折免授权阈值、本人授权）→ 生效值与来源 = 品牌
  3. 门店覆盖一项（一店退钟宽限 20）→ 一店来源 = 门店，二店仍是品牌值
  4. 改完的规则在业务上真的生效：
     - 退钟宽限：品牌 5 分钟时上钟 8 分钟退钟要授权（须填原因）；门店覆盖为 20 后同一个钟免授权直接退
     - 提前下钟计费：HALF_CLOCK 时 60 分钟的钟做 20 分钟按半钟计 99 元（默认仍收整钟 198 元）
     - 积分抵现上限：默认 50%（151 被拒）；品牌改 80% 后可抵 240
     - 打折授权阈值 + 本人授权：阈值改 100 元、不允许本人授权后，老板打 80 元折免授权、打 120 元被要求授权码
     - 多人点歌权限：门店改 BOUND_MEMBER 后，匿名扫码的顾客不能切歌删歌，绑定本单的会员可以
  5. 确认整单（品牌、门店）→ 确认记录快照（生效值、来源、品牌值、门店值）正确；规则改了之后旧摘要不能再确认
  6. 导出可打印 HTML；二店看不到一店的门店确认；其他品牌看不到确认记录、看到的是自己的默认值

前提：服务已在 BASE_URL 启动，开启了调试时钟（moozu.debug.clock-enabled=true）。
用法：BASE_URL=http://localhost:48089 python3 -I backend/scripts/e2e/rule_confirm_e2e.py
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
from zoneinfo import ZoneInfo

ROOT = os.environ.get("BASE_URL", "http://localhost:48089")
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []

REFUND_REASON_REQUIRED = 1_103_002_008
AUTH_REQUIRED = 1_113_000_000
BENEFIT_POINTS_EXCEED = 1_112_050_003
KARAOKE_CONTROL_DENIED = 1_114_004_000
RULE_SHEET_CHANGED = 1_100_016_000
RULE_CONFIRM_NOT_EXISTS = 1_100_016_002

GRACE = "clock.refund.graceMinutes"
EARLY = "clock.finish.earlyChargeMode"
POINTS_CAP = "member.points.maxRedeemBps"
DISCOUNT = "audit.auth.discountFreeLimit"
SELF_GRANT = "audit.auth.selfGrantAllowed"
KARAOKE = "karaoke.guest.controlPermission"


def raw(method, path, token=None, tenant=None, store=None, body=None, headers=None):
    h = {"Content-Type": "application/json"}
    if token:
        h["Authorization"] = "Bearer " + token
    if tenant:
        h["tenant-id"] = str(tenant)
    if store:
        h["store-id"] = str(store)
    h.update(headers or {})
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(ROOT + path, data=data, method=method, headers=h)
    try:
        with urllib.request.urlopen(req, timeout=60) as resp:
            result = json.loads(resp.read())
    except urllib.error.HTTPError as e:
        result = json.loads(e.read() or b"{}")
    return result.get("code"), result.get("data"), result.get("msg")


def call(method, path, token=None, tenant=None, store=None, body=None, expect_code=0, headers=None):
    code, data, msg = raw(method, path, token, tenant, store, body, headers)
    if code != expect_code:
        raise AssertionError(f"{method} {path} 期望 code={expect_code}，实际 code={code} msg={msg}")
    return data


def text(path, token, tenant, store=None):
    h = {"Authorization": "Bearer " + token, "tenant-id": str(tenant)}
    if store:
        h["store-id"] = str(store)
    req = urllib.request.Request(ROOT + path, method="GET", headers=h)
    with urllib.request.urlopen(req, timeout=60) as resp:
        return resp.headers.get("Content-Type", ""), resp.read().decode("utf-8")


def check(name, condition, detail=""):
    if not condition:
        raise AssertionError(f"失败：{name} {detail}")
    PASSED.append(name)
    print(f"  ✓ {name}")


def key():
    return uuid.uuid4().hex[:32]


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
            "currency": "CNY", "levelTable": [{"level": "GOLD", "coefficientBps": 10000}],
            "expressions": {"points": "cashAmount / 100"}}


def main():
    print(f"== 准备：两个品牌（A 两家门店、B 一家），套餐含全部菜单（后缀 {SUFFIX}）")
    platform = call("POST", "/admin-api/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]

    def clock_advance(minutes):
        call("POST", f"/admin-api/trade/debug/clock/advance?minutes={minutes}", platform, 1)

    # 调试时钟拨到门店营业日切换（06:00）后 5 分钟，保证演练落在同一营业日、不在晚高峰
    call("POST", "/admin-api/trade/debug/clock/reset", platform, 1)
    now_local = datetime.datetime.now(ZoneInfo("Asia/Shanghai"))
    target = now_local.replace(hour=6, minute=5, second=0, microsecond=0)
    if target <= now_local:
        target += datetime.timedelta(days=1)
    clock_advance(int((target - now_local).total_seconds() // 60) + 1)

    base_menus = call("GET", "/admin-api/system/tenant-package/get?id=111", platform, 1)["menuIds"]
    all_menus = [m["id"] for m in call("GET", "/admin-api/system/menu/list", platform, 1) if int(m["id"]) >= 900000]
    check("菜单里有规则确认单（901600–901602）", {901600, 901601, 901602} <= {int(m) for m in all_menus})
    package_id = call("POST", "/admin-api/system/tenant-package/create", platform, 1, body={
        "name": f"规则确认-{SUFFIX}", "status": 0, "menuIds": sorted(set(base_menus) | set(all_menus))})

    def new_brand(tag, codes):
        tenant = call("POST", "/admin-api/system/tenant/create", platform, 1, body={
            "name": f"规则确认{tag}{SUFFIX}", "contactName": "老板", "contactMobile": "13800000011", "status": 0,
            "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
            "username": f"rboss{tag}{SUFFIX}", "password": "Boss@12345"})
        boss = call("POST", "/admin-api/system/auth/login", tenant=tenant,
                    body={"username": f"rboss{tag}{SUFFIX}", "password": "Boss@12345"})["accessToken"]
        entity = call("POST", "/admin-api/store/legal-entity/save", boss, tenant, body={"name": f"规则公司{tag}", "entityType": 1})
        ids = []
        for code in codes:
            ids.append(call("POST", "/admin-api/store/store/setup", boss, tenant, body={
                "legalEntityId": entity, "code": code, "name": f"规则测试店{code}", "timezone": "Asia/Shanghai",
                "currency": "CNY", "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_SPA", "count": 12}]}]}))
        return tenant, boss, ids

    ta, boss, (s1, s2) = new_brand("A", ("R01", "R02"))
    tb, boss_b, (sb,) = new_brand("B", ("RB1",))

    def a(method, path, body=None, expect_code=0, store=s1, headers=None):
        return call(method, "/admin-api" + path, boss, ta, store, body, expect_code, headers)

    def a_raw(method, path, body=None, store=s1):
        return raw(method, "/admin-api" + path, boss, ta, store, body)

    rooms = [r["id"] for r in a("GET", "/store/room/list")]
    room_iter = iter(rooms)
    call("POST", "/admin-api/trade/rule/publish", boss, ta, body=zero_room_rule())
    for s in (s1, s2):
        a("PUT", "/store/store/update", {"id": s, "name": f"规则测试店{s}", "roomPricingRuleId": "room-zero"}, store=None)

    def sheet(store=None, token=boss, tenant=ta):
        return call("GET", "/admin-api/store/rule-sheet/get", token, tenant, store)

    def rules_of(sh):
        return {r["key"]: r for c in sh["categories"] for r in c["rules"]}

    def set_rule(k, level, value, store=None):
        return a("POST", "/store/config/set", {"key": k, "level": level, "value": value}, store=store)

    # ==================================================================
    print("== 1. 列出确认单")
    sh = sheet()
    rules = rules_of(sh)
    cats = [c["name"] for c in sh["categories"]]
    check("按分类分组：钟房与技师在前，包含防飞单、会员与营销、顾客端、设备", cats[0] == "钟房与技师"
          and {"防飞单与报表", "会员与营销", "顾客端小程序", "设备与网关", "收银与开台", "包房服务、预订、挂账"} <= set(cats), str(cats))
    check("每条都有中文名和分类（没有未归类的规则）", all(r["name"] != r["key"] for r in rules.values())
          and "其他" not in cats, str([r["key"] for r in rules.values() if r["name"] == r["key"]]))
    check("退钟宽限：平台默认 10、来源平台默认、对应第 6 条", rules[GRACE]["defaultValue"] == "10"
          and rules[GRACE]["source"] == "PLATFORM" and rules[GRACE]["decisionRef"] == "6")
    check("新增配置项已登记（提前下钟计费、本人授权、退款口径、多人点歌、退钟排队、休息回来、客位并发、升级时段、手动通电、默认上架、取消退定金、退订不发券）",
          {EARLY, SELF_GRANT, "report.daily.refundMode", KARAOKE, "clock.refund.queuePosition", "clock.rest.returnPosition",
           "clock.seat.allowConcurrentOrders", "device.upgrade.blackoutStartHour", "device.power.manualHoldMinutes",
           "service.product.defaultOnShelf", "service.reservation.freeCancelMinutes",
           "marketing.unsubscribe.blockCoupon"} <= set(rules), str(sorted(rules)))
    check("行业默认值：提前下钟仍收整钟、本人授权、退款当天冲减、人人可切歌",
          rules[EARLY]["defaultValue"] == "FULL" and rules[SELF_GRANT]["defaultValue"] == "true"
          and rules["report.daily.refundMode"]["defaultValue"] == "REFUND_DAY" and rules[KARAOKE]["defaultValue"] == "ALL")
    check("枚举带中文含义", rules[EARLY]["optionLabels"].get("HALF_CLOCK", "").startswith("按实际时长"))
    check("平台计费类规则不在确认单上", not any(k.startswith("platform.") for k in rules))
    check("还没有确认记录", sh["lastBrandConfirm"] is None and a("GET", "/store/rule-sheet/confirm/list", store=None) == [])

    # ==================================================================
    print("== 2. 品牌改几项")
    set_rule(GRACE, "BRAND", "5")
    set_rule(EARLY, "BRAND", "HALF_CLOCK")
    set_rule(POINTS_CAP, "BRAND", "8000")
    set_rule(DISCOUNT, "BRAND", "10000")
    rules = rules_of(sheet())
    check("品牌层生效：宽限 5、提前下钟按半钟、积分上限 80%、打折阈值 100 元，来源 = 品牌",
          all(rules[k]["source"] == "BRAND" for k in (GRACE, EARLY, POINTS_CAP, DISCOUNT))
          and rules[GRACE]["effectiveValue"] == "5" and rules[EARLY]["effectiveValue"] == "HALF_CLOCK"
          and rules[POINTS_CAP]["effectiveValue"] == "8000" and rules[DISCOUNT]["effectiveValue"] == "10000")
    code, _, _ = raw("POST", "/admin-api/store/config/set", boss, ta, None, {"key": POINTS_CAP, "level": "STORE", "value": "1"})
    check("只允许品牌层的规则（积分上限）不能在门店层改", code != 0)

    # ==================================================================
    print("== 3. 门店覆盖一项")
    set_rule(GRACE, "STORE", "20", store=s1)
    r1 = rules_of(sheet(s1))
    r2 = rules_of(sheet(s2))
    check("一店：宽限 20、来源 = 门店，品牌值仍是 5", r1[GRACE]["effectiveValue"] == "20" and r1[GRACE]["source"] == "STORE"
          and r1[GRACE]["brandValue"] == "5" and r1[GRACE]["storeValue"] == "20")
    check("二店不受影响：宽限 5、来源 = 品牌", r2[GRACE]["effectiveValue"] == "5" and r2[GRACE]["source"] == "BRAND"
          and r2[GRACE]["storeValue"] is None)
    set_rule(GRACE, "STORE", "5", store=s2)
    check("门店设成与品牌相同的值不存覆盖", rules_of(sheet(s2))[GRACE]["source"] == "BRAND")
    set_rule(GRACE, "STORE", "5", store=s1)
    check("先把一店覆盖去掉，演练退钟宽限", rules_of(sheet(s1))[GRACE]["source"] == "BRAND")

    # ==================================================================
    print("== 4. 规则在业务上生效")
    item = a("POST", "/clock/item/save", {"code": "F" + SUFFIX, "name": "足疗 60 分钟", "category": "FOOT",
                                         "durationMinutes": 60, "price": 19800, "currency": "CNY"})
    techs = []
    for i in range(2):
        uid = a("POST", "/system/user/create", {"username": f"rt{i}{SUFFIX}", "nickname": f"技师{i}", "password": "Tech@12345"}, store=None)
        a("POST", "/store/staff/assign", {"storeId": s1, "userId": uid, "staffRole": "TECHNICIAN"}, store=None)
        t = a("POST", "/clock/technician/save", {"userId": uid, "techNo": f"8{i}{random.randint(0, 9)}", "name": f"技师{i}",
                                                "level": "JUNIOR", "skillItemIds": [item["id"]]})["technician"]["id"]
        a("POST", "/clock/rotation/work-status", {"technicianId": t, "workStatus": "IDLE"})
        techs.append(t)

    def open_session(member_id=None):
        body = {"roomId": next(room_iter), "guestCount": 2, "idempotencyKey": key()}
        if member_id:
            body["memberId"] = member_id
        s = a("POST", "/trade/session/open", body)
        return s

    def seats_of(s):
        return [x["id"] for x in a("GET", f"/clock/session/seats?sessionId={s}")]

    def dispatch(s, seat, tech):
        o = a("POST", "/clock/order/dispatch", {"sessionId": s, "seatId": seat, "itemId": item["id"],
                                                "technicianId": tech, "idempotencyKey": key()})
        a("POST", f"/clock/order/start?orderId={o['id']}")
        return o

    # 4.1 退钟宽限
    sess = open_session()
    o = dispatch(sess, seats_of(sess)[0], techs[0])
    clock_advance(8)
    a("POST", "/clock/order/cancel", {"orderId": o["id"]}, expect_code=REFUND_REASON_REQUIRED)
    check("退钟宽限 = 品牌 5 分钟：上钟 8 分钟退钟要授权（须填原因）", True)
    set_rule(GRACE, "STORE", "20", store=s1)
    cancelled = a("POST", "/clock/order/cancel", {"orderId": o["id"]})
    audits = a("GET", f"/clock/order/get?id={o['id']}")["audits"]
    check("一店覆盖为 20 分钟后：同一个钟免授权直接退（普通退钟审计）", cancelled["status"] == "CANCELLED"
          and any(x["eventType"] == "ORDER_CANCELLED" for x in audits)
          and not any(x["eventType"] == "ORDER_CANCELLED_OVERRIDE" for x in audits), str(audits))

    # 4.2 提前下钟计费
    o = dispatch(sess, seats_of(sess)[0], techs[1])
    clock_advance(20)
    a("POST", f"/clock/order/finish?orderId={o['id']}")
    svc = [i for i in a("GET", f"/trade/session/get?id={sess}")["items"] if i["itemType"] == "SERVICE"]
    check("提前下钟 HALF_CLOCK：60 分钟的钟做 20 分钟按半钟计 99 元", len(svc) == 1 and svc[0]["amount"] == 9900, str(svc))
    check("钟单审计写了提前下钟（按实际时长计半钟）", any(x["eventType"] == "EARLY_FINISH" and "半钟" in (x.get("detail") or "")
                                                for x in a("GET", f"/clock/order/get?id={o['id']}")["audits"]))
    a("DELETE", f"/store/config/delete?key={EARLY}&level=BRAND", store=None)
    o = dispatch(sess, seats_of(sess)[0], techs[1])
    clock_advance(20)
    a("POST", f"/clock/order/finish?orderId={o['id']}")
    svc = [i for i in a("GET", f"/trade/session/get?id={sess}")["items"] if i["itemType"] == "SERVICE"]
    check("恢复平台默认 FULL：提前下钟仍收整钟 198 元", len(svc) == 2 and svc[1]["amount"] == 19800, str(svc))
    set_rule(EARLY, "BRAND", "HALF_CLOCK")
    a("POST", f"/trade/bill/start-settle?sessionId={sess}")
    bill = a("GET", f"/trade/session/get?id={sess}")["bill"]
    a("POST", "/trade/bill/pay", {"billId": bill["id"], "method": "CASH", "amount": bill["amountDue"], "idempotencyKey": key()})

    # 4.3 积分抵现上限
    call("POST", "/admin-api/trade/rule/publish", boss, ta, body=points_rule())
    set_rule("member.points.ruleId", "BRAND", "pts")
    mid = a("POST", "/member/open", {"mobile": mobile(), "nickname": "积分会员"})["member"]["id"]

    def bill_session(member_id, amount):
        s = open_session(member_id)
        a("POST", "/trade/bill/add-item", {"sessionId": s, "itemType": "PRODUCT", "name": "洋酒", "quantity": 1,
                                           "unitPrice": amount, "idempotencyKey": key()})
        return s

    s = bill_session(mid, 30000)
    a("POST", f"/trade/bill/start-settle?sessionId={s}")
    b = a("GET", f"/trade/session/get?id={s}")["bill"]
    a("POST", "/trade/bill/pay", {"billId": b["id"], "method": "CASH", "amount": 30000, "idempotencyKey": key()})
    bal = a("GET", f"/member/points/summary?memberId={mid}", store=None)["balance"]
    check("结账得积分 300", bal == 300, str(bal))
    s = bill_session(mid, 300)
    a("POST", f"/trade/bill/start-settle?sessionId={s}")
    a("POST", "/member/benefit/redeem-points", {"sessionId": s, "points": 241, "idempotencyKey": key()},
      expect_code=BENEFIT_POINTS_EXCEED)
    it = a("POST", "/member/benefit/redeem-points", {"sessionId": s, "points": 240, "idempotencyKey": key()})
    check("积分上限 = 品牌 80%：应收 300 最多抵 240（241 被拒）", it["amount"] == -240)
    a("DELETE", f"/store/config/delete?key={POINTS_CAP}&level=BRAND", store=None)
    s = bill_session(mid, 100)
    a("POST", f"/trade/bill/start-settle?sessionId={s}")
    a("POST", "/member/benefit/redeem-points", {"sessionId": s, "points": 51, "idempotencyKey": key()},
      expect_code=BENEFIT_POINTS_EXCEED)
    check("恢复平台默认 50%：应收 100 抵 51 被拒", True)
    set_rule(POINTS_CAP, "BRAND", "8000")

    # 4.4 打折授权阈值 + 本人授权
    set_rule(SELF_GRANT, "BRAND", "false")
    s = bill_session(None, 50000)
    adj = a("POST", "/trade/bill/add-item", {"sessionId": s, "itemType": "ADJUST", "name": "折扣", "quantity": 1,
                                             "unitPrice": -8000, "idempotencyKey": key()})
    check("打折阈值 = 品牌 100 元：打 80 元折扣免授权", adj["amount"] == -8000)
    code, _, msg = a_raw("POST", "/trade/bill/add-item", {"sessionId": s, "itemType": "ADJUST", "name": "折扣",
                                                          "quantity": 1, "unitPrice": -12000, "idempotencyKey": key()})
    check("不允许本人授权：老板自己打 120 元折扣也要授权码", code == AUTH_REQUIRED, f"{code} {msg}")
    set_rule(SELF_GRANT, "BRAND", "true")
    adj = a("POST", "/trade/bill/add-item", {"sessionId": s, "itemType": "ADJUST", "name": "折扣", "quantity": 1,
                                             "unitPrice": -12000, "idempotencyKey": key()})
    check("恢复本人授权（默认）：老板有授权权限，打 120 元折扣直接通过", adj["amount"] == -12000)

    # 4.5 多人点歌权限
    rooms_full = a("GET", "/store/room/list")
    kroom = rooms_full[-1]
    a("POST", "/karaoke/room/bind", {"roomId": kroom["id"], "mode": "A_PLAYER_BOX", "providerCode": "MOCK"})
    scene = a("POST", "/app/scene/room", {"roomId": kroom["id"]})["scene"]
    a("POST", "/trade/session/open", {"roomId": kroom["id"], "guestCount": 4, "idempotencyKey": key()})
    anon = {"room-token": call("POST", "/app-api/customer/room/enter", tenant=ta, body={"scene": scene})["roomToken"]}
    mt = call("POST", "/app-api/wx/login", tenant=ta, body={"code": "u:alice" + SUFFIX})["memberToken"]
    call("POST", "/app-api/wx/phone", tenant=ta, headers={"member-token": mt}, body={"code": "phone:" + mobile()})
    mt = call("POST", "/app-api/wx/login", tenant=ta, body={"code": "u:alice" + SUFFIX})["memberToken"]
    owner = {"room-token": call("POST", "/app-api/customer/room/enter", tenant=ta, headers={"member-token": mt},
                                body={"scene": scene})["roomToken"]}
    call("POST", "/app-api/customer/room/bind-member", tenant=ta, headers={"member-token": mt, **owner})
    check("默认 ALL：匿名扫码的顾客也能切歌删歌",
          call("GET", "/app-api/karaoke/control-permission", tenant=ta, headers=anon) is True)
    songs = call("GET", "/app-api/karaoke/song/search?keyword=&pageSize=3", tenant=ta, headers=anon)["list"]
    e1 = call("POST", "/app-api/karaoke/queue/add", tenant=ta, headers=anon, body={"songId": songs[0]["songId"], "idempotencyKey": key()})
    set_rule(KARAOKE, "STORE", "BOUND_MEMBER", store=s1)
    check("门店改 BOUND_MEMBER：匿名顾客无权、绑定本单的会员有权",
          call("GET", "/app-api/karaoke/control-permission", tenant=ta, headers=anon) is False
          and call("GET", "/app-api/karaoke/control-permission", tenant=ta, headers=owner) is True)
    call("POST", "/app-api/karaoke/queue/remove", tenant=ta, headers=anon, body={"entryId": e1["entryId"], "idempotencyKey": key()},
         expect_code=KARAOKE_CONTROL_DENIED)
    call("POST", "/app-api/karaoke/queue/control", tenant=ta, headers=anon, body={"action": "NEXT", "idempotencyKey": key()},
         expect_code=KARAOKE_CONTROL_DENIED)
    check("匿名顾客删歌、切歌被拒", True)
    call("POST", "/app-api/karaoke/queue/add", tenant=ta, headers=anon, body={"songId": songs[1]["songId"], "idempotencyKey": key()})
    check("匿名顾客仍可以点歌", True)
    call("POST", "/app-api/karaoke/queue/control", tenant=ta, headers=owner, body={"action": "NEXT", "idempotencyKey": key()})
    check("绑定本单的会员可以切歌", True)

    # ==================================================================
    print("== 5. 确认整单与确认记录快照")
    brand_sheet = sheet()
    store_sheet = sheet(s1)
    bc = a("POST", "/store/rule-sheet/confirm", {"level": "BRAND", "digest": brand_sheet["brandDigest"], "remark": "总部确认"}, store=None)
    sc = a("POST", "/store/rule-sheet/confirm", {"level": "STORE", "digest": store_sheet["storeDigest"], "remark": "一店确认"}, store=s1)
    b_items = {i["configKey"]: i for i in a("GET", f"/store/rule-sheet/confirm/get?id={bc['id']}", store=None)["items"]}
    s_items = {i["configKey"]: i for i in a("GET", f"/store/rule-sheet/confirm/get?id={sc['id']}", store=s1)["items"]}
    check("品牌确认快照：宽限 5（品牌）、积分上限 8000（品牌）、点歌权限 ALL（平台默认），不含门店值",
          b_items[GRACE]["effectiveValue"] == "5" and b_items[GRACE]["source"] == "BRAND"
          and b_items[POINTS_CAP]["effectiveValue"] == "8000" and b_items[KARAOKE]["effectiveValue"] == "ALL"
          and b_items[KARAOKE]["source"] == "PLATFORM" and b_items[GRACE]["storeValue"] is None)
    check("门店确认快照：宽限 20（门店，品牌值 5）、点歌权限 BOUND_MEMBER（门店）、提前下钟 HALF_CLOCK（品牌）",
          s_items[GRACE]["effectiveValue"] == "20" and s_items[GRACE]["source"] == "STORE" and s_items[GRACE]["brandValue"] == "5"
          and s_items[KARAOKE]["effectiveValue"] == "BOUND_MEMBER" and s_items[KARAOKE]["source"] == "STORE"
          and s_items[EARLY]["effectiveValue"] == "HALF_CLOCK" and s_items[EARLY]["source"] == "BRAND")
    check("确认记录：确认人、门店名、条数、与默认不同的条数、备注", sc["confirmLevel"] == "STORE" and sc["confirmerName"]
          and sc["scopeStoreName"] == f"规则测试店{s1}" and sc["ruleCount"] == len(s_items) and sc["customizedCount"] >= 5
          and sc["remark"] == "一店确认" and bc["scopeStoreId"] is None,
          json.dumps({k: v for k, v in sc.items() if k != "items"}, ensure_ascii=False))
    after = sheet(s1)
    check("确认后没有改动", not after["storeChangedSinceConfirm"] and not after["brandChangedSinceConfirm"]
          and after["lastStoreConfirm"]["id"] == sc["id"])
    set_rule("service.call.timeoutMinutes", "STORE", "8", store=s1)
    after = sheet(s1)
    check("确认后再改规则：显示确认后有改动", after["storeChangedSinceConfirm"] and not after["brandChangedSinceConfirm"])
    a("POST", "/store/rule-sheet/confirm", {"level": "STORE", "digest": store_sheet["storeDigest"]}, store=s1,
      expect_code=RULE_SHEET_CHANGED)
    check("用改动前的摘要确认被拒（看到的和签的必须是同一张单）", True)
    sc2 = a("POST", "/store/rule-sheet/confirm", {"level": "STORE", "digest": after["storeDigest"]}, store=s1)
    first = {i["configKey"]: i for i in a("GET", f"/store/rule-sheet/confirm/get?id={sc['id']}", store=s1)["items"]}
    check("重新确认生成新记录，旧快照不变（只追加）", sc2["id"] != sc["id"]
          and first["service.call.timeoutMinutes"]["effectiveValue"] == "5"
          and len(a("GET", "/store/rule-sheet/confirm/list", store=s1)) == 3)

    # ==================================================================
    print("== 6. 导出、门店与品牌隔离")
    ctype, html = text(f"/admin-api/store/rule-sheet/export?confirmId={sc['id']}", boss, ta, s1)
    check("导出确认记录为可打印 HTML（含分类、规则名、生效值、确认人）", "text/html" in ctype and "业务规则确认单（已确认）" in html
          and "钟房与技师" in html and "退钟免授权宽限" in html and f"规则测试店{s1}" in html)
    ctype, html = text("/admin-api/store/rule-sheet/export?level=BRAND", boss, ta)
    check("导出当前整张单（待签字）", "业务规则确认单（待确认）" in html and "负责人签字" in html)
    lst2 = a("GET", "/store/rule-sheet/confirm/list", store=s2)
    check("二店只看到品牌确认，看不到一店的门店确认", [x["id"] for x in lst2] == [bc["id"]])
    a("GET", f"/store/rule-sheet/confirm/get?id={sc['id']}", store=s2, expect_code=RULE_CONFIRM_NOT_EXISTS)
    check("二店按编号查一店的门店确认被拒", True)
    check("没选门店只看到品牌确认", [x["id"] for x in a("GET", "/store/rule-sheet/confirm/list", store=None)] == [bc["id"]])
    lst_b = call("GET", "/admin-api/store/rule-sheet/confirm/list", boss_b, tb, sb)
    call("GET", f"/admin-api/store/rule-sheet/confirm/get?id={bc['id']}", boss_b, tb, sb, expect_code=RULE_CONFIRM_NOT_EXISTS)
    rb = rules_of(sheet(sb, boss_b, tb))
    check("其他品牌看不到确认记录，规则是自己的（平台默认）", lst_b == [] and rb[GRACE]["effectiveValue"] == "10"
          and rb[GRACE]["source"] == "PLATFORM" and rb[KARAOKE]["effectiveValue"] == "ALL"
          and sheet(sb, boss_b, tb)["lastBrandConfirm"] is None)
    code, _, _ = raw("GET", "/admin-api/store/rule-sheet/get", boss_b, tb, s1)
    check("其他品牌带上本品牌的门店编号被拒", code != 0)

    call("POST", "/admin-api/trade/debug/clock/reset", platform, 1)
    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    try:
        main()
    except AssertionError as e:
        print(f"\n✗ {e}")
        sys.exit(1)
