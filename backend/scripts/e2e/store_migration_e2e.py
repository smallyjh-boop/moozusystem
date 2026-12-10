#!/usr/bin/env python3
"""
门店迁移演练：品牌 A 的一家门店（含营业数据和储值）迁到品牌 B，出余额核对报告。

前提：服务已在 BASE_URL 启动。用法：python3 -I scripts/e2e/store_migration_e2e.py
"""
import datetime
import os
import random
import sys
import urllib.error
import uuid
from zoneinfo import ZoneInfo

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from trade_concurrency_e2e import call, raw, check, PASSED, SUFFIX  # noqa: E402

FORBIDDEN = 403


def key():
    return uuid.uuid4().hex


def main():
    print(f"== 准备：平台开通品牌 A、B（后缀 {SUFFIX}）")
    platform = call("POST", "/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]
    menus = set(call("GET", "/system/tenant-package/get?id=111", platform, 1)["menuIds"]) | {
        900000, 900001, 900002, 900003, 900010, 900011, 900012, 900013, 900020, 900021, 900022, 900023,
        900030, 900031, 900032, 900100, 900101, 900102, 900103, 900104, 900110, 900111, 900120}
    pkg = call("POST", "/system/tenant-package/create", platform, 1, body={
        "name": f"迁移演练-{SUFFIX}", "status": 0, "menuIds": sorted(menus)})

    def brand(tag):
        tid = call("POST", "/system/tenant/create", platform, 1, body={
            "name": f"品牌{tag}{SUFFIX}", "contactName": "老板", "contactMobile": "13800000002", "status": 0,
            "packageId": pkg, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
            "username": f"boss{tag.lower()}{SUFFIX}", "password": "Boss@12345"})
        token = call("POST", "/system/auth/login", tenant=tid, body={
            "username": f"boss{tag.lower()}{SUFFIX}", "password": "Boss@12345"})["accessToken"]
        entity = call("POST", "/store/legal-entity/save", token, tid, body={"name": f"{tag}公司", "entityType": 1})
        return tid, token, entity

    ta, a, ea = brand("A")
    tb, b, eb = brand("B")

    def setup(token, tid, entity, code, n):
        return call("POST", "/store/store/setup", token, tid, body={
            "legalEntityId": entity, "code": code, "name": f"门店{code}", "timezone": "Asia/Shanghai",
            "currency": "CNY", "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": n}]}]})

    s1 = setup(a, ta, ea, "S1", 5)
    s2 = setup(a, ta, ea, "S2", 3)
    r1 = [r["id"] for r in call("GET", "/store/room/list", a, ta, s1)]
    r2 = [r["id"] for r in call("GET", "/store/room/list", a, ta, s2)]
    staff = call("POST", "/system/user/create", a, ta, body={"username": f"stf{SUFFIX}", "nickname": "S1店长",
                                                             "password": "Stf@123456"})
    call("POST", "/store/staff/assign", a, ta, body={"storeId": s1, "userId": staff, "staffRole": "STORE_MANAGER"})

    print("== 在 S1、S2 营业：开台、加单、储值（专属会员 M1、共享会员 M2、只在 S2 的 M3）")
    m1, m2, m3 = (random.randint(10_000_000, 99_999_999) for _ in range(3))

    def business(store, room, member=None, sv_amount=0):
        sid = call("POST", "/trade/session/open", a, ta, store, body={"roomId": room, "idempotencyKey": key()})
        call("POST", "/trade/bill/add-item", a, ta, store, body={"sessionId": sid, "itemType": "PRODUCT",
                                                                 "name": "啤酒", "quantity": 6, "unitPrice": 1500,
                                                                 "idempotencyKey": key()})
        bill = call("POST", f"/trade/bill/start-settle?sessionId={sid}", a, ta, store)
        rest = bill["amountDue"]
        if member and sv_amount:
            acc = call("GET", f"/trade/sv/account?memberId={member}", a, ta, store)
            call("POST", "/trade/bill/pay", a, ta, store, body={"billId": bill["id"], "method": "STORED_VALUE",
                                                                "amount": sv_amount, "svAccountId": acc["id"],
                                                                "idempotencyKey": key()})
            rest -= sv_amount
        if rest:
            call("POST", "/trade/bill/pay", a, ta, store, body={"billId": bill["id"], "method": "CASH",
                                                                "amount": rest, "idempotencyKey": key()})
        return sid

    call("POST", "/trade/sv/recharge", a, ta, s1, body={"memberId": m1, "principal": 20000, "bonus": 5000, "idempotencyKey": key()})
    call("POST", "/trade/sv/recharge", a, ta, s1, body={"memberId": m2, "principal": 10000, "bonus": 0, "idempotencyKey": key()})
    call("POST", "/trade/sv/recharge", a, ta, s2, body={"memberId": m3, "principal": 8000, "bonus": 0, "idempotencyKey": key()})
    old_session = business(s1, r1[0], m1, 5000)
    business(s1, r1[1])
    business(s2, r2[0], m2, 3000)
    business(s2, r2[1], m3, 2000)
    open_session = call("POST", "/trade/session/open", a, ta, s1, body={"roomId": r1[2], "idempotencyKey": key()})
    m1_before = call("GET", f"/trade/sv/account?memberId={m1}", a, ta, s1)

    req = {"storeId": s1, "fromTenantId": ta, "toTenantId": tb, "toLegalEntityId": eb, "newStoreCode": "B-S1"}

    print("== 前置校验")
    call("POST", "/store/migration/preview", platform, 1, body=req, expect_code=400)
    check("营业中的门店不能迁移", True)
    call("PUT", "/store/store/update", a, ta, body={"id": s1, "name": "门店S1", "status": 1})
    call("POST", "/store/migration/preview", platform, 1, body=req, expect_code=400)
    check("有消费中会话不能迁移", True)
    bill = call("POST", f"/trade/bill/start-settle?sessionId={open_session}", a, ta, s1)
    if bill["amountDue"]:
        call("POST", "/trade/bill/pay", a, ta, s1, body={"billId": bill["id"], "method": "CASH",
                                                         "amount": bill["amountDue"], "idempotencyKey": key()})
    call("POST", "/store/migration/preview", a, ta, body=req, expect_code=FORBIDDEN)
    check("品牌管理员不能调用平台迁移接口", True)

    print("== 预演（不落库）")
    preview = call("POST", "/store/migration/preview", platform, 1, body=req)
    check("预演识别专属会员 M1", len(preview["exclusiveSvAccountIds"]) == 1, str(preview["exclusiveSvAccountIds"]))
    check("预演识别共享会员 M2", [x["member_id"] for x in preview["sharedSvAccounts"]] == [m2],
          str(preview["sharedSvAccounts"]))
    check("预演将移除 1 个门店员工关系", preview["staffRemoved"] == 1)
    check("预演后门店仍属于 A", s1 in [s["id"] for s in call("GET", "/store/store/my-list", a, ta)])

    print("== 执行迁移")
    report = call("POST", "/store/migration/execute", platform, 1, body=req)
    check("核对一致", report["consistent"] and not report["mismatches"], str(report["mismatches"]))
    before, after = report["before"], report["after"]
    check("各门店级表行数一致", before["rowCounts"] == after["rowCounts"], str(after["rowCounts"]))
    check("账单、明细、支付金额一致",
          (before["billAmountDue"], before["itemAmount"], before["paymentAmount"])
          == (after["billAmountDue"], after["itemAmount"], after["paymentAmount"]) and before["paymentAmount"] > 0)
    check("储值余额随专属会员迁移且等于流水合计",
          after["svPrincipal"] == m1_before["principalBalance"] and after["svBonus"] == m1_before["bonusBalance"]
          and after["svPrincipal"] == after["svLedgerPrincipal"])
    check("迁移记录已存档", report["migrationId"] is not None)

    print("== 迁移后验证")
    check("品牌 A 看不到 S1", s1 not in [s["id"] for s in call("GET", "/store/store/my-list", a, ta)])
    call("GET", "/store/room/list", a, ta, s1, expect_code=FORBIDDEN)
    check("品牌 A 带 S1 的 store-id 被拒", True)
    b_stores = call("GET", "/store/store/my-list", b, tb)
    check("品牌 B 看到 S1 且编码改为 B-S1", any(s["id"] == s1 and s["code"] == "B-S1" for s in b_stores))
    check("品牌 B 看到 S1 的 5 间包房", len(call("GET", "/store/room/list", b, tb, s1)) == 5)
    hist = call("GET", f"/trade/session/get?id={old_session}", b, tb, s1)
    check("品牌 B 能查到 S1 的历史账单", hist["bill"]["status"] == "PAID")
    check("门店员工关系已移除", call("GET", f"/store/staff/list?storeId={s1}", b, tb) == [])
    call("PUT", "/store/store/update", b, tb, body={"id": s1, "name": "门店S1", "status": 0})
    m1_after = call("GET", f"/trade/sv/account?memberId={m1}", b, tb, s1)
    check("M1 储值在品牌 B 可用、余额不变",
          (m1_after["principalBalance"], m1_after["bonusBalance"])
          == (m1_before["principalBalance"], m1_before["bonusBalance"]))
    check("M2（共享会员）留在品牌 A", call("GET", f"/trade/sv/account?memberId={m2}", a, ta, s2) is not None
          and call("GET", f"/trade/sv/account?memberId={m2}", b, tb, s1) is None)
    check("M1 不再出现在品牌 A", call("GET", f"/trade/sv/account?memberId={m1}", a, ta, s2) is None)
    today = (datetime.datetime.now(ZoneInfo("Asia/Shanghai")) - datetime.timedelta(hours=6)).date().isoformat()
    ra = call("GET", f"/trade/reconcile/daily?businessDate={today}", a, ta, s2)
    rb = call("GET", f"/trade/reconcile/daily?businessDate={today}", b, tb, s1)
    check("品牌 A（S2）对账平衡", ra["balanced"], str(ra["mismatches"]))
    check("品牌 B（S1）对账平衡", rb["balanced"] and rb["paidBillsChecked"] == 3, str(rb))
    sid = call("POST", "/trade/session/open", b, tb, s1, body={"roomId": r1[0], "idempotencyKey": key()})
    check("品牌 B 在 S1 正常开台营业", sid is not None)

    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    try:
        main()
    except (AssertionError, urllib.error.URLError) as e:
        print(f"\n✗ {e}")
        sys.exit(1)
