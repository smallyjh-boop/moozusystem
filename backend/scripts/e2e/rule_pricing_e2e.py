#!/usr/bin/env python3
"""
房费规则引擎接入验收：发布规则版本（含非法规则、重复版本）、门店绑定、结账按规则计价（分段、低消补足）、
账单存规则版本和计价过程、旧单用旧版本、取消结账冲销、对账平衡。

前提：服务已在 BASE_URL 启动。用法：python3 -I scripts/e2e/rule_pricing_e2e.py
"""
import datetime
import json
import os
import sys
import urllib.error
import uuid
from zoneinfo import ZoneInfo

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from trade_concurrency_e2e import call, raw, check, PASSED, SUFFIX, BASE  # noqa: E402
import urllib.request  # noqa: E402

RULE_INVALID = 1_101_005_000
RULE_VERSION_EXISTS = 1_101_005_001


def key():
    return uuid.uuid4().hex


def rule(version, effective_from, min_charge, free_expr="totalMinutes >= 180 ? 30 : 0"):
    return {
        "ruleId": "room-default", "version": version, "effectiveFrom": effective_from, "kind": "ROOM_PRICING",
        "currency": "CNY", "businessDayCutover": "06:00",
        "timeBands": [{"code": "DAY", "start": "06:00"}, {"code": "NIGHT", "start": "18:00"},
                      {"code": "LATE", "start": "02:00"}],
        "calendar": {"weekendDays": ["SAT", "SUN"], "holidays": [], "makeupWorkdays": []},
        "priceTable": [
            {"roomType": "KTV_VIP", "dayType": "*", "band": "*", "pricePerHour": 29800, "minCharge": min_charge * 2},
            {"roomType": "*", "dayType": "*", "band": "*", "pricePerHour": 9800, "minCharge": min_charge}],
        "expressions": {"freeMinutes": free_expr, "discountBps": "isMember ? 9000 : 10000"}}


def publish(token, tenant, body, expect_code=0):
    req = urllib.request.Request(BASE + "/trade/rule/publish", data=json.dumps(body).encode(), method="POST",
                                 headers={"Content-Type": "application/json", "Authorization": "Bearer " + token,
                                          "tenant-id": str(tenant)})
    with urllib.request.urlopen(req, timeout=30) as resp:
        result = json.loads(resp.read())
    if result["code"] != expect_code:
        raise AssertionError(f"发布规则期望 code={expect_code}，实际 {result}")
    return result.get("data")


def main():
    print(f"== 准备（后缀 {SUFFIX}）")
    platform = call("POST", "/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]
    menus = set(call("GET", "/system/tenant-package/get?id=111", platform, 1)["menuIds"]) | {
        900000, 900001, 900002, 900003, 900010, 900011, 900012, 900013, 900020, 900021, 900022, 900023,
        900030, 900031, 900032, 900100, 900101, 900102, 900103, 900104, 900110, 900111, 900120, 900130, 900131}
    pkg = call("POST", "/system/tenant-package/create", platform, 1, body={"name": f"规则-{SUFFIX}", "status": 0,
                                                                          "menuIds": sorted(menus)})
    tenant = call("POST", "/system/tenant/create", platform, 1, body={
        "name": f"规则测试{SUFFIX}", "contactName": "老板", "contactMobile": "13800000003", "status": 0,
        "packageId": pkg, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
        "username": f"rule{SUFFIX}", "password": "Rule@12345"})
    t = call("POST", "/system/auth/login", tenant=tenant, body={"username": f"rule{SUFFIX}", "password": "Rule@12345"})["accessToken"]
    entity = call("POST", "/store/legal-entity/save", t, tenant, body={"name": "规则测试公司", "entityType": 1})
    store = call("POST", "/store/store/setup", t, tenant, body={
        "legalEntityId": entity, "code": "R01", "name": "规则测试店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 4}, {"roomType": "KTV_VIP", "count": 2}]}]})
    rooms = call("GET", "/store/room/list", t, tenant, store)
    medium = [r["id"] for r in rooms if r["roomType"] == "KTV_MEDIUM"]
    vip = [r["id"] for r in rooms if r["roomType"] == "KTV_VIP"]

    def api(method, path, body=None, expect_code=0):
        return call(method, path, t, tenant, store, body, expect_code)

    print("== 1. 发布规则")
    v1 = publish(t, tenant, rule(1, "2026-01-01T00:00:00+08:00", 20000))
    check("发布 v1", v1["version"] == 1)
    publish(t, tenant, rule(1, "2026-01-01T00:00:00+08:00", 99999), expect_code=RULE_VERSION_EXISTS)
    check("已发布版本不能覆盖", True)
    publish(t, tenant, rule(9, "2026-01-01T00:00:00+08:00", 1, free_expr="'a'.matches('a') ? 1 : 0"),
            expect_code=RULE_INVALID)
    check("非白名单函数的规则发布时被拒", True)
    publish(t, tenant, {"ruleId": "x"}, expect_code=RULE_INVALID)
    check("格式错误的规则被拒", True)
    call("PUT", "/store/store/update", t, tenant, body={"id": store, "name": "规则测试店",
                                                         "roomPricingRuleId": "room-default"})

    def clock(minutes):
        call("POST", f"/trade/debug/clock/advance?minutes={minutes}", platform, 1)

    call("POST", "/trade/debug/clock/reset", platform, 1)
    print("== 2. 旧单（v1 期间开台）：中包 120 分钟后转 VIP 包，再唱 90 分钟")
    old = api("POST", "/trade/session/open", {"roomId": medium[0], "idempotencyKey": key()})
    api("POST", "/trade/bill/add-item", {"sessionId": old, "itemType": "PRODUCT", "name": "啤酒", "quantity": 4,
                                         "unitPrice": 1500, "idempotencyKey": key()})
    clock(120)
    api("POST", "/trade/session/transfer", {"sessionId": old, "toRoomId": vip[0]})
    clock(60)

    print("== 3. 发布 v2（生效时间在旧单开台之后、新单开台之前；低消提高）后开新单，唱 30 分钟")
    eff = (datetime.datetime.now(ZoneInfo("Asia/Shanghai")) + datetime.timedelta(minutes=90)).replace(microsecond=0)
    publish(t, tenant, rule(2, eff.isoformat(), 50000))
    new = api("POST", "/trade/session/open", {"roomId": medium[1], "idempotencyKey": key()})
    clock(30)

    print("== 4. 结账")
    bill_old = api("POST", f"/trade/bill/start-settle?sessionId={old}")
    bill_new = api("POST", f"/trade/bill/start-settle?sessionId={new}")
    d_old = api("GET", f"/trade/session/get?id={old}")
    d_new = api("GET", f"/trade/session/get?id={new}")
    check("旧单用 v1（按开台时间选版本）", d_old["bill"]["pricingRuleVersion"] == 1)
    check("新单用 v2", d_new["bill"]["pricingRuleVersion"] == 2)
    detail = json.loads(d_old["bill"]["pricingDetail"])
    check("计价过程已存档（中包、VIP 两种房型）", {l["roomType"] for l in detail["lines"]} == {"KTV_MEDIUM", "KTV_VIP"},
          str(detail["lines"]))
    check("总时长 210 分钟、赠送 30 分钟从最后一段扣",
          detail["totalMinutes"] == 210 and detail["freeMinutes"] == 30
          and sum(l["chargedMinutes"] for l in detail["lines"] if l["roomType"] == "KTV_VIP") == 60, str(detail))
    check("房费 ≈ 中包 2 小时 19600 + VIP 1 小时 29800", abs(detail["roomFee"] - 49400) <= 2, str(detail["roomFee"]))
    check("超过低消不补足、应收 = 房费 + 商品", detail["minChargeTopUp"] == 0
          and bill_old["amountDue"] == detail["roomFee"] + 6000 == detail["total"], str(bill_old["amountDue"]))
    detail_new = json.loads(d_new["bill"]["pricingDetail"])
    check("新单 30 分钟按 v2 补足低消到 50000", bill_new["amountDue"] == 50000 and detail_new["minChargeTopUp"] > 0,
          str(detail_new))
    types = [i["itemType"] for i in d_new["items"]]
    check("新单明细含房费与低消补足", "ROOM_FEE" in types and types.count("MIN_CHARGE") == 1, str(types))
    for d, b in ((d_old, bill_old), (d_new, bill_new)):
        check("应收 = 明细合计", b["amountDue"] == sum(i["amount"] for i in d["items"]))

    print("== 5. 取消结账再结")
    api("POST", f"/trade/bill/cancel-settle?billId={bill_old['id']}")
    after_cancel = api("GET", f"/trade/session/get?id={old}")
    check("取消结账后系统明细全部冲销（合计回到商品金额）",
          sum(i["amount"] for i in after_cancel["items"]) == 6000)
    due_before = bill_old["amountDue"]
    bill_old = api("POST", f"/trade/bill/start-settle?sessionId={old}")
    check("重结后应收不变", bill_old["amountDue"] == due_before)
    for b in (bill_old, bill_new):
        api("POST", "/trade/bill/pay", {"billId": b["id"], "method": "CASH", "amount": b["amountDue"],
                                        "idempotencyKey": key()})
    print("== 6. 连环并房：A 并入 B，B 再并入 C，三间房同时使用（时段重叠），各房各算再相加")
    group_rooms = [medium[2], medium[3], vip[1]]
    ga, gb, gc = [api("POST", "/trade/session/open", {"roomId": r, "idempotencyKey": key()}) for r in group_rooms]
    api("POST", "/trade/bill/add-item", {"sessionId": ga, "itemType": "PRODUCT", "name": "啤酒", "quantity": 1,
                                         "unitPrice": 3000, "idempotencyKey": key()})
    clock(120)
    api("POST", "/trade/session/merge", {"targetSessionId": gb, "sourceSessionId": ga})
    api("POST", "/trade/session/merge", {"targetSessionId": gc, "sourceSessionId": gb})
    bill_g = api("POST", f"/trade/bill/start-settle?sessionId={gc}")
    dg = json.loads(api("GET", f"/trade/session/get?id={gc}")["bill"]["pricingDetail"])
    fees = sorted(g["roomFee"] for g in dg.get("groups", []))
    check("三间房都计费：中包 2 小时 19600 × 2、VIP 2 小时 59600",
          len(fees) == 3 and all(abs(x - y) <= 2 for x, y in zip(fees, [19600, 19600, 59600])), str(dg))
    check("各 2 小时不能凑成 6 小时拿赠送", dg["freeMinutes"] == 0, str(dg["freeMinutes"]))
    check("第一间房的点单没有漏", dg["goodsAmount"] == 3000, str(dg["goodsAmount"]))
    check("低消相加（50000 × 2 + 100000），整单补足到 200000", dg["minCharge"] == 200000 and bill_g["amountDue"] == 200000,
          str(bill_g["amountDue"]))
    api("POST", "/trade/bill/pay", {"billId": bill_g["id"], "method": "CASH", "amount": bill_g["amountDue"],
                                    "idempotencyKey": key()})
    reopened = [api("POST", "/trade/session/open", {"roomId": r, "idempotencyKey": key()}) for r in group_rooms]
    check("结清后三间房都释放，可以重新开台", len(reopened) == 3)
    call("POST", "/trade/debug/clock/reset", platform, 1)
    rep = api("GET", f"/trade/reconcile/daily?businessDate={d_old['bill']['businessDate']}")
    check("对账平衡", rep["balanced"], str(rep["mismatches"]))
    check("规则版本列表", [r["version"] for r in call("GET", "/trade/rule/list?ruleId=room-default", t, tenant)] == [1, 2])

    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    try:
        main()
    except (AssertionError, urllib.error.URLError) as e:
        print(f"\n✗ {e}")
        sys.exit(1)
