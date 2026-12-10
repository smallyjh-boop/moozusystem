#!/usr/bin/env python3
"""
配置注册表 + 误开台取消 + 储值拆分策略 端到端验收：
  1. 配置读写：默认值 → 品牌值 → 门店覆盖（另一门店不受影响）、门店只存差异、删除覆盖回落、层级与取值校验、层级权限
  2. 误开台取消：宽限期内无明细店员直接取消（会话/账单 CANCELLED、包房释放可再开台、不计费）
  3. 有明细需店长授权：店员被拒、店长不填原因被拒、店长填原因可以；明细全部冲销视为无明细
  4. 调试时钟前拨超过宽限后需授权；门店把宽限调大后同样时长店员可直接取消
  5. 结账中的会话不能取消；幂等重放返回同一审计记录
  6. 审计记录按营业日可查（操作人、授权人、原因、开台时长、是否越权）
  7. 储值拆分策略切换（PROPORTIONAL → PRINCIPAL_FIRST → BONUS_FIRST）后扣款符合策略
  8. 对账平衡（含已取消账单无收款）

前提：服务已在 BASE_URL 启动，且开启了调试时钟（moozu.debug.clock-enabled=true，application-local 默认开启）。
用法：BASE_URL=http://localhost:48083 python3 -I backend/scripts/e2e/config_cancel_e2e.py
"""
import json
import os
import random
import string
import sys
import urllib.error
import urllib.request
import uuid

BASE = os.environ.get("BASE_URL", "http://localhost:48080") + "/admin-api"
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []

FORBIDDEN = 403
CONFIG_LEVEL_NOT_ALLOWED = 1_100_006_001
CONFIG_VALUE_INVALID = 1_100_006_002
SESSION_NOT_OPEN = 1_101_000_003
SESSION_CANCEL_NEED_AUTH = 1_101_000_005
SESSION_CANCEL_REASON_REQUIRED = 1_101_000_006
GRACE = "trade.session.cancelGraceMinutes"
SPLIT = "trade.sv.splitStrategy"

# 菜单：门店管理 900000/900010；营业 900100..900104、储值 900110/900111、对账 900120；
# 本次新增：配置项 900140、改品牌配置 900141、改门店配置 900142、授权取消 900143、取消审计 900144
CLERK_MENUS = [900000, 900010, 900020, 900100, 900101, 900102, 900103, 900104, 900140]
MANAGER_MENUS = CLERK_MENUS + [900142, 900143, 900144, 900120]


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


def main():
    print(f"== 准备：开通品牌、建两家门店、店员与店长账号（后缀 {SUFFIX}）")
    platform = call("POST", "/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]
    base_menus = call("GET", "/system/tenant-package/get?id=111", platform, 1)["menuIds"]
    menus = set(base_menus) | {900000, 900001, 900002, 900003, 900010, 900011, 900012, 900013, 900020, 900021,
                               900022, 900023, 900030, 900031, 900032, 900100, 900101, 900102, 900103, 900104,
                               900110, 900111, 900120, 900140, 900141, 900142, 900143, 900144}
    package_id = call("POST", "/system/tenant-package/create", platform, 1, body={
        "name": f"配置取消-{SUFFIX}", "status": 0, "menuIds": sorted(menus)})
    tenant = call("POST", "/system/tenant/create", platform, 1, body={
        "name": f"配置取消测试{SUFFIX}", "contactName": "老板", "contactMobile": "13800000002", "status": 0,
        "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
        "username": f"boss{SUFFIX}", "password": "Boss@12345"})

    def login(username, password):
        return call("POST", "/system/auth/login", tenant=tenant, body={"username": username, "password": password})["accessToken"]

    boss = login(f"boss{SUFFIX}", "Boss@12345")
    entity = call("POST", "/store/legal-entity/save", boss, tenant, body={"name": "配置测试公司", "entityType": 1})
    stores = []
    for code in ("C01", "C02"):
        stores.append(call("POST", "/store/store/setup", boss, tenant, body={
            "legalEntityId": entity, "code": code, "name": f"配置测试店{code}", "timezone": "Asia/Shanghai",
            "currency": "CNY", "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 8}]}]}))
    store, store2 = stores
    R = [r["id"] for r in call("GET", "/store/room/list", boss, tenant, store)]

    users = {}
    for name, role_menus, staff_role in (("clerk", CLERK_MENUS, "WAITER"), ("mgr", MANAGER_MENUS, "STORE_MANAGER")):
        role_id = call("POST", "/system/role/create", boss, tenant, body={
            "name": name, "code": f"{name}_{SUFFIX}", "sort": 1, "status": 0})
        call("POST", "/system/permission/assign-role-menu", boss, tenant, body={"roleId": role_id, "menuIds": role_menus})
        uid = call("POST", "/system/user/create", boss, tenant, body={
            "username": f"{name}{SUFFIX}", "nickname": name, "password": "Pass@123456"})
        call("POST", "/system/permission/assign-user-role", boss, tenant, body={"userId": uid, "roleIds": [role_id]})
        call("POST", "/store/staff/assign", boss, tenant, body={"storeId": store, "userId": uid, "staffRole": staff_role})
        users[name] = (uid, login(f"{name}{SUFFIX}", "Pass@123456"))
    clerk_id, clerk = users["clerk"]
    mgr_id, mgr = users["mgr"]

    def as_(token, method, path, body=None, expect_code=0, store_id=store):
        return call(method, path, token, tenant, store_id, body, expect_code)

    def items_by_key(token, store_id):
        return {i["key"]: i for i in as_(token, "GET", "/store/config/list", store_id=store_id)}

    def clock_advance(minutes):
        call("POST", f"/trade/debug/clock/advance?minutes={minutes}", platform, 1)

    def clock_reset():
        call("POST", "/trade/debug/clock/reset", platform, 1)

    clock_reset()

    print("== 1. 配置注册表：默认 → 品牌 → 门店覆盖")
    items = items_by_key(boss, None)
    check("登记了两个配置项", GRACE in items and SPLIT in items, str(list(items)))
    check("宽限默认 5、来源平台默认", items[GRACE]["effectiveValue"] == "5" and items[GRACE]["source"] == "PLATFORM")
    check("拆分策略默认 PROPORTIONAL，只允许品牌层",
          items[SPLIT]["effectiveValue"] == "PROPORTIONAL" and items[SPLIT]["overridableAt"] == ["BRAND"])
    as_(boss, "POST", "/store/config/set", {"key": GRACE, "level": "BRAND", "value": "10"}, store_id=None)
    check("品牌设 10 后生效且来源品牌", items_by_key(boss, store)[GRACE]["source"] == "BRAND"
          and items_by_key(boss, store)[GRACE]["effectiveValue"] == "10")
    r = as_(mgr, "POST", "/store/config/set", {"key": GRACE, "level": "STORE", "value": "3"})
    check("店长设门店覆盖 3", r["value"] == "3" and r["source"] == "STORE", str(r))
    it = items_by_key(boss, store)[GRACE]
    check("门店列表显示品牌值、门店值、生效值", it["brandValue"] == "10" and it["storeValue"] == "3"
          and it["effectiveValue"] == "3", str(it))
    check("另一门店不受影响（仍为品牌值 10）", items_by_key(boss, store2)[GRACE]["effectiveValue"] == "10")
    r = as_(mgr, "POST", "/store/config/set", {"key": GRACE, "level": "STORE", "value": "10"})
    check("门店设为与品牌相同的值：不存差异，来源回到品牌",
          r["source"] == "BRAND" and items_by_key(boss, store)[GRACE]["storeValue"] is None, str(r))
    as_(mgr, "POST", "/store/config/set", {"key": GRACE, "level": "STORE", "value": "7"})
    as_(boss, "DELETE", f"/store/config/delete?key={GRACE}&level=BRAND", store_id=None)
    it = items_by_key(boss, store)[GRACE]
    check("删除品牌值后门店覆盖仍生效", it["effectiveValue"] == "7" and it["brandValue"] is None, str(it))
    as_(mgr, "DELETE", f"/store/config/delete?key={GRACE}&level=STORE")
    check("删除门店覆盖后回落平台默认 5", items_by_key(boss, store)[GRACE]["source"] == "PLATFORM")
    as_(mgr, "POST", "/store/config/set", {"key": GRACE, "level": "BRAND", "value": "9"}, store_id=None,
        expect_code=FORBIDDEN)
    check("店长不能改品牌级配置", True)
    as_(clerk, "POST", "/store/config/set", {"key": GRACE, "level": "STORE", "value": "9"}, expect_code=FORBIDDEN)
    check("店员不能改配置", True)
    as_(boss, "POST", "/store/config/set", {"key": SPLIT, "level": "STORE", "value": "BONUS_FIRST"},
        expect_code=CONFIG_LEVEL_NOT_ALLOWED)
    check("储值拆分策略不允许门店层覆盖", True)
    as_(boss, "POST", "/store/config/set", {"key": GRACE, "level": "BRAND", "value": "abc"}, store_id=None,
        expect_code=CONFIG_VALUE_INVALID)
    as_(boss, "POST", "/store/config/set", {"key": SPLIT, "level": "BRAND", "value": "RANDOM"}, store_id=None,
        expect_code=CONFIG_VALUE_INVALID)
    check("非法取值被拒（整数、枚举）", True)

    def open_room(token, room):
        return as_(token, "POST", "/trade/session/open", {"roomId": room, "idempotencyKey": key()})

    def detail(sid):
        return as_(boss, "GET", f"/trade/session/get?id={sid}")

    def cancel(token, sid, reason=None, k=None, expect_code=0):
        return as_(token, "POST", "/trade/session/cancel",
                   {"sessionId": sid, "reason": reason, "idempotencyKey": k or key()}, expect_code=expect_code)

    print("== 2. 宽限期内无明细：店员直接取消")
    s1 = open_room(clerk, R[0])
    a1 = cancel(clerk, s1)
    d = detail(s1)
    check("会话 CANCELLED、账单 CANCELLED、应收 0", d["session"]["status"] == "CANCELLED"
          and d["bill"]["status"] == "CANCELLED" and d["bill"]["amountDue"] == 0, str(d["bill"]))
    check("无任何明细（不计费）", d["items"] == [])
    check("审计：未越权、无明细、无授权人", not a1["overridden"] and not a1["hadItems"] and a1["authorizerUserId"] is None
          and a1["operatorUserId"] == clerk_id and a1["graceMinutes"] == 5, str(a1))
    s1b = open_room(clerk, R[0])
    check("取消后包房可再开台", s1b is not None and s1b != s1)
    cancel(clerk, s1b)

    print("== 3. 有明细需店长授权")
    s2 = open_room(clerk, R[1])
    as_(clerk, "POST", "/trade/bill/add-item", {"sessionId": s2, "itemType": "PRODUCT", "name": "啤酒",
                                                "unitPrice": 1500, "idempotencyKey": key()})
    cancel(clerk, s2, "误开", expect_code=SESSION_CANCEL_NEED_AUTH)
    check("有明细：店员取消被拒", detail(s2)["session"]["status"] == "OPEN")
    cancel(mgr, s2, "  ", expect_code=SESSION_CANCEL_REASON_REQUIRED)
    check("店长授权取消必须填原因", True)
    a2 = cancel(mgr, s2, "客人走错房，酒未开")
    check("店长授权取消成功，标记越权、有明细、授权人为店长",
          a2["overridden"] and a2["hadItems"] and a2["authorizerUserId"] == mgr_id and a2["reason"] == "客人走错房，酒未开",
          str(a2))
    check("授权取消后包房释放", open_room(clerk, R[1]) is not None)

    s3 = open_room(clerk, R[2])
    beer = as_(clerk, "POST", "/trade/bill/add-item", {"sessionId": s3, "itemType": "PRODUCT", "name": "果盘",
                                                       "unitPrice": 3800, "idempotencyKey": key()})
    as_(clerk, "POST", "/trade/bill/void-item", {"itemId": beer["id"], "idempotencyKey": key()})
    a3 = cancel(clerk, s3)
    check("明细全部冲销视为无明细，店员可直接取消", not a3["overridden"] and not a3["hadItems"], str(a3))
    as_(clerk, "POST", "/trade/bill/add-item", {"sessionId": s3, "itemType": "PRODUCT", "name": "取消后加单",
                                                "unitPrice": 100, "idempotencyKey": key()}, expect_code=1_101_001_001)
    check("已取消的账单不能再加单", True)

    print("== 4. 调试时钟前拨：超过宽限需授权；门店调大宽限后店员可直接取消")
    s4 = open_room(clerk, R[3])
    s5 = open_room(clerk, R[4])
    clock_advance(6)
    try:
        cancel(clerk, s4, "超时", expect_code=SESSION_CANCEL_NEED_AUTH)
        check("开台 6 分钟（> 5）店员取消被拒", True)
        a4 = cancel(mgr, s4, "开错房号")
        check("店长授权取消（超时、无明细）", a4["overridden"] and not a4["hadItems"] and a4["openSeconds"] >= 360,
              str(a4))
        as_(mgr, "POST", "/store/config/set", {"key": GRACE, "level": "STORE", "value": "10"})
        a5 = cancel(clerk, s5)
        check("门店宽限调为 10 分钟后，6 分钟的会话店员可直接取消", not a5["overridden"] and a5["graceMinutes"] == 10,
              str(a5))
        as_(mgr, "DELETE", f"/store/config/delete?key={GRACE}&level=STORE")
    finally:
        clock_reset()

    print("== 5. 结账中不能取消；幂等重放")
    s6 = open_room(clerk, R[5])
    as_(clerk, "POST", "/trade/bill/add-item", {"sessionId": s6, "itemType": "PRODUCT", "name": "矿泉水",
                                                "unitPrice": 800, "idempotencyKey": key()})
    as_(clerk, "POST", f"/trade/bill/start-settle?sessionId={s6}")
    check("加单后结账，账单进入结账中", detail(s6)["bill"]["status"] == "SETTLING")
    cancel(mgr, s6, "想取消", expect_code=SESSION_NOT_OPEN)
    check("结账中的会话不能取消", True)
    bill6 = detail(s6)["bill"]
    if bill6["status"] == "SETTLING" and bill6["amountDue"] > 0:
        as_(clerk, "POST", "/trade/bill/pay", {"billId": bill6["id"], "method": "CASH", "amount": bill6["amountDue"],
                                               "idempotencyKey": key()})
    cancel(mgr, s6, "已结想取消", expect_code=SESSION_NOT_OPEN)
    check("已结的会话不能取消", detail(s6)["session"]["status"] == "CLOSED")
    s7 = open_room(clerk, R[6])
    k = key()
    first = cancel(clerk, s7, k=k)
    again = cancel(clerk, s7, k=k)
    check("同一幂等键重放返回同一审计记录", first["id"] == again["id"])
    cancel(clerk, s7, expect_code=SESSION_NOT_OPEN)
    check("已取消的会话不能再次取消", True)

    print("== 6. 审计按营业日查询")
    bd = detail(s1)["session"]["businessDate"]
    audits = as_(mgr, "GET", f"/trade/session/cancel-audit/list?businessDate={bd}")
    by_session = {a["sessionId"]: a for a in audits}
    expected = {s1, s1b, s2, s3, s4, s5, s7}
    check("营业日内 7 条取消记录全部可查", expected <= set(by_session), f"{len(audits)} 条")
    check("越权取消 2 条（有明细、超时）", sum(1 for s in expected if by_session[s]["overridden"]) == 2)
    check("审计带包房、开台时间、营业日", all(by_session[s]["roomId"] and by_session[s]["openedAtUtc"]
                                       and by_session[s]["businessDate"] == bd for s in expected))
    as_(clerk, "GET", f"/trade/session/cancel-audit/list?businessDate={bd}", expect_code=FORBIDDEN)
    check("店员无权查看审计", True)

    print("== 7. 储值拆分策略")
    member = random.randint(10_000_000, 99_999_999)
    as_(boss, "POST", "/trade/sv/recharge", {"memberId": member, "principal": 10000, "bonus": 2000, "idempotencyKey": key()})
    account = as_(boss, "GET", f"/trade/sv/account?memberId={member}")
    s8 = open_room(clerk, R[7])
    as_(clerk, "POST", "/trade/bill/add-item", {"sessionId": s8, "itemType": "PRODUCT", "name": "洋酒",
                                                "unitPrice": 20000, "idempotencyKey": key()})
    bill8 = as_(clerk, "POST", f"/trade/bill/start-settle?sessionId={s8}")

    def sv_pay(amount):
        as_(clerk, "POST", "/trade/bill/pay", {"billId": bill8["id"], "method": "STORED_VALUE", "amount": amount,
                                               "svAccountId": account["id"], "idempotencyKey": key()})
        a = as_(boss, "GET", f"/trade/sv/account?memberId={member}")
        return a["principalBalance"], a["bonusBalance"]

    check("默认按比例：扣 6000 → 本金 5000、赠送 1000", sv_pay(6000) == (5000, 1000))
    as_(boss, "POST", "/store/config/set", {"key": SPLIT, "level": "BRAND", "value": "PRINCIPAL_FIRST"}, store_id=None)
    check("改为先扣本金：扣 1000 → 本金 4000、赠送 1000", sv_pay(1000) == (4000, 1000))
    as_(boss, "POST", "/store/config/set", {"key": SPLIT, "level": "BRAND", "value": "BONUS_FIRST"}, store_id=None)
    check("改为先扣赠送：扣 1500 → 本金 3500、赠送 0", sv_pay(1500) == (3500, 0))
    as_(boss, "DELETE", f"/store/config/delete?key={SPLIT}&level=BRAND", store_id=None)
    paid = detail(s8)["bill"]
    as_(clerk, "POST", "/trade/bill/pay", {"billId": bill8["id"], "method": "CASH",
                                           "amount": paid["amountDue"] - paid["paidAmount"], "idempotencyKey": key()})
    check("储值 + 现金结清", detail(s8)["bill"]["status"] == "PAID")

    print("== 8. 对账")
    report = as_(mgr, "GET", f"/trade/reconcile/daily?businessDate={bd}")
    check("对账平衡", report["balanced"] and not report["mismatches"], str(report["mismatches"]))
    check("已取消账单已核对（≥ 7）且无收款", report["cancelledBillsChecked"] >= 7, str(report))

    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    try:
        main()
    except (AssertionError, urllib.error.URLError) as e:
        print(f"\n✗ {e}")
        sys.exit(1)
