#!/usr/bin/env python3
"""
平台运营后台端到端验收（订阅计费、套餐权益、代理商、代登录排障、平台看板）：
  1. 建套餐与权益（功能开关 + 配额 + 价格），开通品牌订阅（试用）
  2. 超门店配额新增门店被拒（品牌自己、代理商实施都一样）；调大门店配额后代理商为名下品牌开店；非名下品牌被拒
  3. 超包房配额：新增包房照常、记超额；新包房开台照常；账号配额同步芋道账号上限
  4. 功能未开通的接口被拒；单独开通后可用
  5. 平台看板与代理商门户：只看名下品牌汇总（门店、包房、在线门店、今日营业额），不含个人数据
  6. 计费：试用期满前出首期账单；并发重复付款只成功一次（续费顺延一次）；分成记录按比例生成、付款后可结算
  7. 中途增加包房按天折算 + 包房超额按天后付，计入下一期账单，金额逐项核对
  8. 到期 → 宽限期（照常营业）→ 宽限期结束但门店营业日未结束（照常开台）→ 营业日切换后只读（写被拒、读正常）
     → 品牌整体只读 → 续费立即恢复
  9. 代登录：申请 → 品牌管理员授权 → 受限令牌（手机号脱敏、开台等资金写接口被拒、不能自我授权）→ 审计对品牌可见、
     对其他品牌不可见 → 限时到期后令牌失效；切换为平台主管审批：品牌不能授权、申请人不能自批、主管批准后可用

前提：服务已在 BASE_URL 启动，调试时钟开启（moozu.debug.clock-enabled=true），本机可 su postgres 执行 psql（模拟网关心跳）。
用法：backend/scripts/e2e/start_platform_server.sh 后，BASE_URL=http://localhost:48088 PG_DB=moozu_p python3 -I backend/scripts/e2e/platform_e2e.py
"""
import json
import os
import random
import string
import subprocess
import sys
import urllib.parse
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone

BASE = os.environ.get("BASE_URL", "http://localhost:48088") + "/admin-api"
PG_DB = os.environ.get("PG_DB", "moozu_p")
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []

FEATURE_NOT_ENABLED = 1_130_000_001
QUOTA_EXCEEDED = 1_130_000_002
SUBSCRIPTION_READONLY = 1_130_000_004
BILL_NOT_UNPAID = 1_130_001_007
AGENT_BRAND_FORBIDDEN = 1_130_002_003
AGENT_STORE_INVALID = 1_131_009_000
FORBIDDEN = 403
IMPERSONATION_APPROVER_INVALID = 1_130_003_002
IMPERSONATION_EXPIRED = 1_130_003_003
IMPERSONATION_DENIED = 1_130_003_004
IMPERSONATION_SELF_APPROVE = 1_130_003_005
USER_COUNT_MAX = 1_002_003_008
MODE_KEY = "moozu.platform.impersonation.approval-mode"
SH = timezone(timedelta(hours=8))

STORE_MENUS = {900000, 900001, 900002, 900003, 900010, 900011, 900012, 900013, 900020, 900021, 900022, 900023,
               900030, 900031, 900032, 900100, 900101, 900102, 900103, 900104, 900110, 900111, 900120}
BRAND_PLATFORM_MENUS = {900770, 900771, 900772}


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


def ms(dt):
    return int(dt.timestamp() * 1000)


def utc(millis):
    return datetime.fromtimestamp(millis / 1000, tz=timezone.utc)


def half_up(num, den):
    """与后端 BigDecimal HALF_UP 一致（非负）"""
    return (2 * num + den) // (2 * den)


def psql(sql):
    subprocess.run(["su", "postgres", "-c", f"psql -v ON_ERROR_STOP=1 -q -d {PG_DB}"], input=sql.encode(),
                   check=True, stdout=subprocess.DEVNULL)


def main():
    print(f"== 准备：平台账号、品牌 A/B/C、代理商与主管账号（后缀 {SUFFIX}）")
    P = call("POST", "/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]

    def plat(method, path, body=None, expect_code=0, token=None):
        return call(method, path, token or P, 1, None, body, expect_code)

    plat("POST", "/platform/debug/clock/reset")
    # 授权方式先恢复为默认（品牌管理员）
    page = plat("GET", "/infra/config/page?pageNo=1&pageSize=10&key=" + urllib.parse.quote(MODE_KEY))
    for c in page["list"]:
        plat("DELETE", f"/infra/config/delete?id={c['id']}")

    base_menus = plat("GET", "/system/tenant-package/get?id=111")["menuIds"]
    package_id = plat("POST", "/system/tenant-package/create", {
        "name": f"平台测试-{SUFFIX}", "status": 0, "menuIds": sorted(set(base_menus) | STORE_MENUS | BRAND_PLATFORM_MENUS)})
    brands = {}
    for b in ("A", "B", "C"):
        tid = plat("POST", "/system/tenant/create", {
            "name": f"平台测试{b}{SUFFIX}", "contactName": "老板", "contactMobile": "13800000002", "status": 0,
            "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
            "username": f"boss{b}{SUFFIX}", "password": "Boss@12345"})
        tok = call("POST", "/system/auth/login", tenant=tid,
                   body={"username": f"boss{b}{SUFFIX}", "password": "Boss@12345"})["accessToken"]
        brands[b] = (tid, tok)
    A, boss = brands["A"]
    B, bossB = brands["B"]

    def a(method, path, body=None, expect_code=0, store=None, token=None):
        return call(method, path, token or boss, A, store, body, expect_code)

    def platform_user(name, menus):
        role = plat("POST", "/system/role/create", {"name": f"{name}{SUFFIX}", "code": f"{name}_{SUFFIX}", "sort": 1, "status": 0})
        plat("POST", "/system/permission/assign-role-menu", {"roleId": role, "menuIds": menus})
        uid = plat("POST", "/system/user/create", {"username": f"{name}{SUFFIX}", "nickname": name,
                                                    "password": "Pass@123456"})
        plat("POST", "/system/permission/assign-user-role", {"userId": uid, "roleIds": [role]})
        return uid, call("POST", "/system/auth/login", tenant=1,
                         body={"username": f"{name}{SUFFIX}", "password": "Pass@123456"})["accessToken"]

    agent_uid, AG = platform_user("agent", [900700, 900760, 900761, 901830, 901831])
    sup_uid, SUP = platform_user("supervisor", [900700, 900740, 900742])

    print("== 1. 套餐权益与订阅开通")
    plan = plat("POST", "/platform/plan/save", {
        "code": f"P{SUFFIX}", "name": "标准版", "features": ["clock", "karaoke"], "quotaStores": 1, "quotaRooms": 4,
        "quotaAccounts": 10, "currency": "CNY", "monthlyBasePrice": 10000, "monthlyStorePrice": 20000,
        "monthlyRoomPrice": 1000, "monthlyRoomOveragePrice": 1500, "yearlyMonthsCharged": 10, "trialDays": 14,
        "graceDays": 7})
    plat("POST", "/platform/plan/save", {"code": f"X{SUFFIX}", "name": "坏套餐", "features": ["teleport"],
                                         "currency": "CNY"}, expect_code=1_130_000_005)
    check("套餐功能键必须登记", True)
    sub = plat("POST", "/platform/subscription/open", {"brandTenantId": A, "planId": plan, "billingCycle": "MONTH"})
    check("开通试用：状态 TRIAL、功能 = 套餐功能、配额取套餐默认",
          sub["status"] == "TRIAL" and sorted(sub["features"]) == ["clock", "karaoke"]
          and sub["storeQuota"] == 1 and sub["roomQuota"] == 4, str(sub))
    T0 = utc(sub["periodStartUtc"])
    P1 = utc(sub["paidUntilUtc"])
    check("试用 14 天", P1 - T0 == timedelta(days=14))
    plat("POST", "/platform/subscription/open", {"brandTenantId": A, "planId": plan}, expect_code=1_130_001_003)
    sub_id = sub["id"]
    plat("POST", "/platform/subscription/open", {"brandTenantId": B, "planId": plan, "billingCycle": "MONTH"})
    my = a("GET", "/platform/brand/subscription")
    check("品牌能看到自己的订阅", my["id"] == sub_id and my["status"] == "TRIAL")

    print("== 2. 门店配额（管理操作，超出阻断）与代理商实施")
    entity = a("POST", "/store/legal-entity/save", {"name": "平台测试公司", "entityType": 1})
    s1 = a("POST", "/store/store/setup", {
        "legalEntityId": entity, "code": "S1", "name": "一店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "contactPhone": "13912345678",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 3}]}]})
    a("POST", "/store/store/setup", {
        "legalEntityId": entity, "code": "S2", "name": "二店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_SMALL", "count": 1}]}]}, expect_code=QUOTA_EXCEEDED)
    check("超门店配额（1）开第二家店被拒", True)

    agent = plat("POST", "/platform/agent/save", {"code": f"AG{SUFFIX}", "name": "华南代理", "defaultCommissionBps": 1000})
    plat("POST", "/platform/agent/bind-brand", {"agentId": agent, "brandTenantId": A, "commissionBps": 1500})
    plat("POST", "/platform/agent/bind-user", {"agentId": agent, "userId": agent_uid})
    setup2 = {"legalEntityId": entity, "code": "S2", "name": "二店", "timezone": "Asia/Shanghai", "currency": "CNY",
              "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_SMALL", "count": 1}]}]}
    call("POST", "/platform/agent-portal/store-setup", AG, 1, None, {"brandTenantId": A, "setup": setup2},
         expect_code=QUOTA_EXCEEDED)
    check("代理商实施同样受品牌门店配额约束", True)
    call("POST", "/platform/agent-portal/store-setup", AG, 1, None, {"brandTenantId": B, "setup": setup2},
         expect_code=AGENT_BRAND_FORBIDDEN)
    check("代理商不能给非名下品牌开店", True)
    ents = call("GET", f"/platform/agent-portal/legal-entities?brandTenantId={A}", AG, 1)
    check("代理商门户：列出名下品牌的经营主体（开店向导选主体，只给编号 / 名称 / 国家 / 状态）",
          [str(e["id"]) for e in ents] == [str(entity)] and set(ents[0]) <= {"id", "name", "countryCode", "status"}, str(ents))
    call("GET", f"/platform/agent-portal/legal-entities?brandTenantId={B}", AG, 1, expect_code=AGENT_BRAND_FORBIDDEN)
    check("代理商不能列非名下品牌的经营主体", True)
    plat("POST", "/platform/subscription/change-quantity", {"subscriptionId": sub_id, "storeQuota": 2})
    s2 = call("POST", "/platform/agent-portal/store-setup", AG, 1, None, {"brandTenantId": A, "setup": setup2})
    check("调大门店配额后代理商为名下品牌开出第二家店", s2 is not None and len(a("GET", "/store/store/my-list")) == 2)

    print("== 2b. 代理商登记设备（E4）：只限名下品牌的门店，复用设备注册（一机一密钥）")

    def ag(method, path, body=None, expect_code=0, token=None):
        return call(method, path, token or AG, 1, None, body, expect_code)

    stores_a = ag("GET", f"/platform/agent-portal/device/stores?brandTenantId={A}")
    check("E4 代理商看到名下品牌 A 的门店列表", {str(x["id"]) for x in stores_a} == {str(s1), str(s2)}, str(stores_a))
    ag("GET", f"/platform/agent-portal/device/stores?brandTenantId={B}", expect_code=AGENT_BRAND_FORBIDDEN)
    check("E4 非名下品牌的门店列表看不到", True)
    rooms_a = ag("GET", f"/platform/agent-portal/device/rooms?brandTenantId={A}&storeId={s1}")
    check("E4 门店包房列表（登记继电器选包房）", len(rooms_a) == 3)
    cred = ag("POST", "/platform/agent-portal/device/register", {
        "brandTenantId": A, "storeId": s1,
        "device": {"deviceCode": f"relay-ag-{SUFFIX}", "deviceType": "RELAY", "name": "代理商装的继电器",
                   "roomId": rooms_a[0]["id"]}})
    check("E4 代理商为名下品牌门店登记继电器：返回一次性密钥，租户 / 门店为该品牌门店",
          cred["secret"] and str(cred["tenantId"]) == str(A) and str(cred["storeId"]) == str(s1)
          and cred["deviceType"] == "RELAY", str({k: v for k, v in cred.items() if k != "secret"}))
    gw = ag("POST", "/platform/agent-portal/device/register", {
        "brandTenantId": A, "storeId": s1, "device": {"deviceType": "GATEWAY"}})
    check("E4 设备编号留空自动生成", gw["deviceCode"].startswith("gateway-"))
    ag("POST", "/platform/agent-portal/device/register", {
        "brandTenantId": A, "storeId": s1, "device": {"deviceCode": f"relay-ag-{SUFFIX}", "deviceType": "RELAY"}},
       expect_code=1_131_001_001)
    check("E4 同店设备编号重复被拒", True)
    devs = ag("GET", f"/platform/agent-portal/device/list?brandTenantId={A}&storeId={s1}")
    check("E4 设备列表：本店两台，只有基本信息（不含影子 / 密钥）", len(devs) == 2
          and all("secret" not in d and "desired" not in d for d in devs)
          and any(d["deviceCode"] == f"relay-ag-{SUFFIX}" and str(d["roomId"]) == str(rooms_a[0]["id"]) for d in devs))
    check("E4 另一家门店没有这些设备", ag("GET", f"/platform/agent-portal/device/list?brandTenantId={A}&storeId={s2}") == [])
    b_entity = call("POST", "/store/legal-entity/save", bossB, B, None, {"name": "B 公司", "entityType": 1})
    sB = call("POST", "/store/store/setup", bossB, B, None, {
        "legalEntityId": b_entity, "code": "B1", "name": "B 一店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_SMALL", "count": 1}]}]})
    ag("POST", "/platform/agent-portal/device/register", {
        "brandTenantId": A, "storeId": sB, "device": {"deviceType": "RELAY"}}, expect_code=AGENT_STORE_INVALID)
    ag("GET", f"/platform/agent-portal/device/list?brandTenantId={A}&storeId={sB}", expect_code=AGENT_STORE_INVALID)
    check("E4 冒用名下品牌 A + 别的品牌的门店编号：门店不属于该品牌，拒绝", True)
    ag("POST", "/platform/agent-portal/device/register", {
        "brandTenantId": B, "storeId": sB, "device": {"deviceType": "RELAY"}}, expect_code=AGENT_BRAND_FORBIDDEN)
    check("E4 不能给非名下品牌登记设备", True)
    ag("GET", f"/platform/agent-portal/device/stores?brandTenantId={A}", token=SUP, expect_code=FORBIDDEN)
    check("E4 没有代理商登记设备菜单权限的平台账号被拒", True)
    call("GET", f"/platform/agent-portal/device/stores?brandTenantId={A}", boss, A, None, None, FORBIDDEN)
    check("E4 品牌账号不能调用代理商门户接口", True)
    plat("POST", "/platform/subscription/change-quantity", {"subscriptionId": sub_id, "storeQuota": 1},
         expect_code=1_130_001_009)
    check("门店配额不能小于已有门店数", True)

    print("== 3. 包房配额（营业相关，超出不阻断、记超额）与账号配额")
    floor = a("GET", "/store/room/floor-list", store=s1)[0]["id"]
    new_room = a("POST", "/store/room/create", {"floorId": floor, "roomNo": "V199", "roomType": "KTV_MEDIUM"}, store=s1)
    check("超包房配额（4）新增第 5 间照常成功", new_room is not None)
    over = a("GET", "/platform/brand/overage/list")
    check("记录包房超额（配额 4、实际 5、发生门店）", any(o["quotaKey"] == "ROOMS" and o["quota"] == 4 and o["actual"] == 5
                                         and o["occurredStoreId"] == s1 for o in over), str(over))
    check("其他品牌看不到该超额记录", call("GET", "/platform/brand/overage/list", bossB, B) == [])
    rooms = [r["id"] for r in a("GET", "/store/room/list", store=s1) if r["id"] != new_room]
    sess = a("POST", "/trade/session/open", {"roomId": new_room, "idempotencyKey": key()}, store=s1)
    check("超额包房开台照常", sess is not None)
    plat("POST", "/platform/subscription/change-quantity", {"subscriptionId": sub_id, "accountQuota": 1})
    a("POST", "/system/user/create", {"username": f"clerk{SUFFIX}", "nickname": "店员", "password": "Pass@123456"},
      expect_code=USER_COUNT_MAX)
    check("账号配额同步芋道账号上限：超出新增账号被拒", True)
    plat("POST", "/platform/subscription/change-quantity", {"subscriptionId": sub_id, "accountQuota": 10})

    print("== 4. 功能开关（接口层）")
    a("GET", "/platform/brand/ai-usage", expect_code=FEATURE_NOT_ENABLED)
    check("未开通 ai-report：接口被拒", True)
    r = plat("POST", "/platform/subscription/set-features", {"subscriptionId": sub_id, "extraFeatures": ["ai-report"],
                                                             "disabledFeatures": ["karaoke"]})
    check("单独开通 ai-report、关闭 karaoke", sorted(r["features"]) == ["ai-report", "clock"], str(r["features"]))
    usage = a("GET", "/platform/brand/ai-usage")
    check("开通后接口可用", usage["used"] == 0)
    plat("POST", f"/platform/debug/usage/consume?brandTenantId={A}&key=AI_CALLS&amount=3")
    check("计量配额累加", a("GET", "/platform/brand/ai-usage")["used"] == 3)

    print("== 5. 平台看板与代理商门户（只汇总）")
    bill_s = a("POST", "/trade/session/open", {"roomId": rooms[0], "idempotencyKey": key()}, store=s1)
    a("POST", "/trade/bill/add-item", {"sessionId": bill_s, "itemType": "PRODUCT", "name": "果盘", "quantity": 1,
                                       "unitPrice": 8800, "idempotencyKey": key()}, store=s1)
    settle = a("POST", f"/trade/bill/start-settle?sessionId={bill_s}", store=s1)
    a("POST", "/trade/bill/pay", {"billId": settle["id"], "method": "CASH", "amount": settle["amountDue"],
                                  "idempotencyKey": key()}, store=s1)
    revenue = settle["amountDue"]
    # 模拟 S1 网关心跳（网关通道由任务 R 实现；看板只读租约表）
    psql(f"UPDATE moozu_edge_store_lease SET last_heartbeat_utc = now() AT TIME ZONE 'utc' "
         f"WHERE tenant_id = {A} AND store_id = {s1};\n"
         f"INSERT INTO moozu_edge_store_lease (id, tenant_id, store_id, holder, epoch, last_heartbeat_utc) "
         f"SELECT {random.randint(10**15, 10**16)}, {A}, {s1}, 'CLOUD', 0, now() AT TIME ZONE 'utc' "
         f"WHERE NOT EXISTS (SELECT 1 FROM moozu_edge_store_lease WHERE tenant_id = {A} AND store_id = {s1});")
    dash = plat("GET", "/platform/dashboard")
    check("看板：品牌数、门店数、在线门店、今日营业额", dash["brandCount"] >= 3 and dash["storeCount"] >= 2
          and dash["onlineStoreCount"] >= 1 and dash["todayRevenue"].get("CNY", 0) >= revenue, str(dash))
    mine = call("GET", "/platform/agent-portal/brands", AG, 1)
    check("代理商只看到名下品牌", [m["brandTenantId"] for m in mine] == [A], str(mine))
    m = mine[0]
    check("名下品牌汇总：2 店、5 间、1 在线、今日营业额", m["storeCount"] == 2 and m["roomCount"] == 5
          and m["onlineStoreCount"] == 1 and m["todayRevenue"] == {"CNY": revenue}, str(m))
    allowed = {"brandTenantId", "brandName", "subscriptionStatus", "paidUntilUtc", "storeCount", "roomCount",
               "onlineStoreCount", "todayRevenue"}
    check("汇总不含个人信息字段", set(m.keys()) <= allowed and "13912345678" not in json.dumps(mine), str(m.keys()))
    call("GET", "/platform/dashboard", AG, 1, expect_code=403)
    check("代理商不能看平台看板", True)
    call("GET", "/platform/dashboard", boss, A, expect_code=403)
    check("品牌不能看平台看板", True)

    print("== 6. 计费：首期账单、并发付款、分成")
    r = plat("POST", "/platform/bill/run-cycle")
    check("试用期还剩 14 天：不出账", plat("GET", f"/platform/bill/list?brandTenantId={A}") == [], str(r))
    plat("POST", f"/platform/debug/clock/set?epochMillis={ms(T0 + timedelta(days=8))}")
    plat("POST", "/platform/bill/run-cycle")
    plat("POST", "/platform/bill/run-cycle")
    bills = plat("GET", f"/platform/bill/list?brandTenantId={A}")
    check("到期前 7 天内出首期账单，重复运行不重复出账", len(bills) == 1, str(bills))
    bill1 = bills[0]
    check("首期账单 = 基础 10000 + 2 店 × 20000 + 4 间 × 1000 = 54000，周期从试用结束起",
          bill1["amount"] == 54000 and utc(bill1["periodStartUtc"]) == P1 and bill1["status"] == "UNPAID", str(bill1))
    com = plat("GET", f"/platform/agent/commission-list?agentId={agent}")
    check("按 15% 生成分成记录（待付）", len(com) == 1 and com[0]["commissionAmount"] == 8100
          and com[0]["status"] == "PENDING", str(com))
    with ThreadPoolExecutor(max_workers=8) as pool:
        results = list(pool.map(lambda i: raw("POST", "/platform/bill/pay", P, 1, None,
                                              {"billId": bill1["id"], "payRef": f"MOCK-{i}"}), range(8)))
    ok = [x for x in results if x[0] == 0]
    check("并发 8 次付同一张账单只成功 1 次", len(ok) == 1 and all(x[0] in (BILL_NOT_UNPAID, 1_130_001_008)
                                                       for x in results if x[0] != 0), str([x[0] for x in results]))
    sub = plat("GET", f"/platform/subscription/get?brandTenantId={A}")
    P2 = utc(sub["paidUntilUtc"])
    check("续费只顺延一次：已付到 = 试用结束 + 1 个月，状态 ACTIVE",
          sub["status"] == "ACTIVE" and not sub["inTrial"] and utc(sub["periodStartUtc"]) == P1
          and (P2 - P1).days in (28, 29, 30, 31), str(sub))
    com = call("GET", "/platform/agent-portal/commissions", AG, 1)
    check("付款后分成可结算（代理商门户可见）", com[0]["status"] == "PAYABLE")
    check("品牌可见自己的账单与明细", len(a("GET", "/platform/brand/bill/list")) == 1
          and len(a("GET", f"/platform/brand/bill/items?billId={bill1['id']}")) == 3)
    call("GET", f"/platform/brand/bill/items?billId={bill1['id']}", bossB, B, expect_code=1_130_001_006)
    check("其他品牌看不到该账单明细", True)

    print("== 7. 中途增加包房按天折算 + 包房超额按天后付")
    change_at = P1 + timedelta(days=10)
    plat("POST", f"/platform/debug/clock/set?epochMillis={ms(change_at)}")
    plat("POST", "/platform/subscription/change-quantity", {"subscriptionId": sub_id, "roomQuota": 6})
    period_days = (P2.date() - P1.date()).days
    remaining = (P2.date() - change_at.date()).days
    expect_proration = half_up(2 * 1000 * remaining, period_days)
    overage_days = (change_at.date() - P1.date()).days  # 付费期开始到调整当天前：5 间 > 配额 4
    expect_overage = half_up(overage_days * 1500, period_days)
    plat("POST", f"/platform/debug/clock/set?epochMillis={ms(P2 - timedelta(days=7) + timedelta(minutes=1))}")
    plat("POST", "/platform/bill/run-cycle")
    bills = plat("GET", f"/platform/bill/list?brandTenantId={A}")
    bill2 = next(b for b in bills if utc(b["periodStartUtc"]) == P2)
    items = plat("GET", f"/platform/bill/items?billId={bill2['id']}")
    by_type = {}
    for it in items:
        by_type.setdefault(it["itemType"], []).append(it)
    check(f"折算：+2 间 × 1000 × {remaining}/{period_days} 天 = {expect_proration}",
          [i["amount"] for i in by_type.get("PRORATION", [])] == [expect_proration], str(items))
    check(f"超额：{overage_days} 间·天 × 1500 / {period_days} = {expect_overage}",
          [(i["quantity"], i["amount"]) for i in by_type.get("ROOM_OVERAGE", [])] == [(overage_days, expect_overage)],
          str(items))
    expect_bill2 = 10000 + 2 * 20000 + 6 * 1000 + expect_proration + expect_overage
    check("第二期账单 = 周期费（6 间）+ 折算 + 超额", bill2["amount"] == expect_bill2,
          f"{bill2['amount']} != {expect_bill2}")
    com = plat("GET", f"/platform/agent/commission-list?agentId={agent}")
    check("第二期分成按 15% 四舍五入", any(c["billId"] == bill2["id"] and c["commissionAmount"] == half_up(bill2["amount"] * 1500, 10000)
                                   for c in com), str(com))

    print("== 8. 到期 → 宽限 → 只读（营业日结束后才生效）→ 续费恢复")
    G = P2 + timedelta(days=7)
    cut_local = (G + timedelta(hours=3)).astimezone(SH)
    cutover = f"{cut_local.hour:02d}:{cut_local.minute:02d}:00"
    a("PUT", "/store/store/update", {"id": s1, "name": "一店", "businessDayCutover": cutover})
    plat("POST", f"/platform/debug/clock/set?epochMillis={ms(P2 + timedelta(minutes=1))}")
    plat("POST", "/platform/bill/run-cycle")
    sub = plat("GET", f"/platform/subscription/get?brandTenantId={A}")
    check("已付到之后进入宽限期 GRACE", sub["status"] == "GRACE" and sub["storedStatus"] == "GRACE", str(sub["status"]))
    dash = plat("GET", "/platform/dashboard")
    check("看板到期提醒包含该品牌", any(e["brandTenantId"] == A and e["status"] == "GRACE" for e in dash["expiring"]))
    check("宽限期内照常开台", a("POST", "/trade/session/open", {"roomId": rooms[1], "idempotencyKey": key()}, store=s1))
    plat("POST", f"/platform/debug/clock/set?epochMillis={ms(G + timedelta(minutes=1))}")
    s_late = a("POST", "/trade/session/open", {"roomId": rooms[2], "idempotencyKey": key()}, store=s1)
    check(f"宽限期已过但门店营业日未结束（切换 {cutover}）：晚高峰照常开台", s_late is not None)
    check("仍是宽限期（不是只读）", plat("GET", f"/platform/subscription/get?brandTenantId={A}")["status"] == "GRACE")
    plat("POST", f"/platform/debug/clock/set?epochMillis={ms(G + timedelta(hours=3, minutes=1))}")
    a("POST", "/trade/session/open", {"roomId": rooms[0], "idempotencyKey": key()}, store=s1,
      expect_code=SUBSCRIPTION_READONLY)
    check("门店营业日切换后：写操作被拒（只读）", True)
    check("只读时读操作正常", len(a("GET", "/store/room/list", store=s1)) == 4)
    plat("POST", f"/platform/debug/clock/set?epochMillis={ms(G + timedelta(hours=25))}")
    plat("POST", "/platform/bill/run-cycle")
    sub = plat("GET", f"/platform/subscription/get?brandTenantId={A}")
    check("全部门店营业日结束后品牌整体 READONLY（定时任务推进）", sub["status"] == "READONLY"
          and sub["storedStatus"] == "READONLY", str(sub["status"]))
    a("POST", "/store/legal-entity/save", {"name": "只读期新主体", "entityType": 1}, expect_code=SUBSCRIPTION_READONLY)
    check("品牌级管理写操作也被拒", True)
    check("只读期间仍可登录", call("POST", "/system/auth/login", tenant=A,
                                   body={"username": f"bossA{SUFFIX}", "password": "Boss@12345"})["accessToken"])
    check("只读期间品牌仍可查看账单（续费入口）", len(a("GET", "/platform/brand/bill/list")) == 2)
    sub = plat("POST", "/platform/bill/pay", {"billId": bill2["id"], "payRef": "MOCK-RENEW"})
    check("续费：立即恢复 ACTIVE", sub["status"] == "ACTIVE" and utc(sub["paidUntilUtc"]) > P2, str(sub["status"]))
    check("续费后开台恢复", a("POST", "/trade/session/open", {"roomId": rooms[0], "idempotencyKey": key()}, store=s1))
    a("POST", "/store/legal-entity/save", {"name": "续费后新主体", "entityType": 1})
    check("续费后品牌级写操作恢复", True)

    print("== 9. 代登录排障")
    check("默认授权方式：品牌管理员", plat("GET", "/platform/impersonation/approval-mode") == "BRAND_ADMIN")
    imp = plat("POST", "/platform/impersonation/request", {"brandTenantId": A, "reason": "门店反馈开台异常"})
    check("申请待授权、默认 30 分钟、默认脱敏", imp["status"] == "PENDING" and imp["durationMinutes"] == 30
          and imp["maskMobile"], str(imp))
    plat("POST", f"/platform/impersonation/start?id={imp['id']}", expect_code=1_130_003_001)
    check("未授权不能开始", True)
    call("POST", "/platform/brand/impersonation/approve", bossB, B, None, {"id": imp["id"], "approve": True},
         expect_code=1_130_003_000)
    check("其他品牌不能授权", True)
    pending = a("GET", "/platform/brand/impersonation/list")
    check("品牌管理员看到针对本品牌的申请", any(x["id"] == imp["id"] for x in pending))
    a("POST", "/platform/brand/impersonation/approve", {"id": imp["id"], "approve": True})
    started = plat("POST", f"/platform/impersonation/start?id={imp['id']}")
    IT = started["accessToken"]
    check("开始代登录：签发受限令牌、限时 30 分钟",
          IT and utc(started["expiresAtUtc"]) - utc(plat("GET", "/platform/debug/clock/now")) <= timedelta(minutes=30))
    store = call("GET", f"/store/store/get?id={s1}", IT, A)
    check("代登录可查看数据，手机号脱敏", store["contactPhone"] == "139****5678", str(store.get("contactPhone")))
    check("非代登录令牌不脱敏", a("GET", f"/store/store/get?id={s1}")["contactPhone"] == "13912345678")
    call("POST", "/trade/session/open", IT, A, s1, {"roomId": new_room, "idempotencyKey": key()},
         expect_code=IMPERSONATION_DENIED)
    check("代登录禁止开台（资金类写接口）", True)
    call("POST", "/platform/brand/impersonation/approve", IT, A, None, {"id": imp["id"], "approve": True},
         expect_code=IMPERSONATION_DENIED)
    check("代登录不能自我授权（平台接口写操作被拒）", True)
    call("POST", "/system/user/create", IT, A, None, {"username": f"x{SUFFIX}", "nickname": "x", "password": "Pass@123456"},
         expect_code=IMPERSONATION_DENIED)
    check("代登录不能新建账号", True)
    audits = a("GET", f"/platform/brand/impersonation/audit-list?impersonationId={imp['id']}")
    denied = [x for x in audits if x["denied"]]
    check("审计对品牌可见：每个请求都有记录（含被拒的），记录实际操作人",
          len(audits) >= 4 and len(denied) == 3 and all(x["operatorUserId"] == 1 for x in audits)
          and any(x["path"].endswith("/store/store/get") and x["resultCode"] == 0 for x in audits), str(audits))
    check("审计记录门店（门店级请求）", any(x["occurredStoreId"] == s1 for x in denied))
    check("其他品牌看不到该审计", call("GET", f"/platform/brand/impersonation/audit-list?impersonationId={imp['id']}",
                                    bossB, B) == [])
    plat("POST", "/platform/debug/clock/advance?minutes=31")
    call("GET", f"/store/store/get?id={s1}", IT, A, expect_code=IMPERSONATION_EXPIRED)
    check("限时到期后令牌失效", plat("GET", f"/platform/impersonation/list?brandTenantId={A}")[0]["status"] == "EXPIRED")

    print("== 9b. 授权方式切换为平台主管审批")
    cfg = plat("POST", "/infra/config/create", {"category": "moozu", "name": "代登录授权方式", "key": MODE_KEY,
                                                "value": "PLATFORM_SUPERVISOR", "visible": True})
    try:
        imp2 = plat("POST", "/platform/impersonation/request", {"brandTenantId": A, "reason": "排查日报", "durationMinutes": 10})
        check("申请记录授权方式 PLATFORM_SUPERVISOR", imp2["approvalMode"] == "PLATFORM_SUPERVISOR")
        a("POST", "/platform/brand/impersonation/approve", {"id": imp2["id"], "approve": True},
          expect_code=IMPERSONATION_APPROVER_INVALID)
        check("该方式下品牌管理员不能授权", True)
        plat("POST", "/platform/impersonation/approve", {"id": imp2["id"], "approve": True},
             expect_code=IMPERSONATION_SELF_APPROVE)
        check("申请人不能审批自己的申请", True)
        call("POST", "/platform/impersonation/approve", AG, 1, None, {"id": imp2["id"], "approve": True}, expect_code=403)
        check("没有主管权限不能审批", True)
        r = call("POST", "/platform/impersonation/approve", SUP, 1, None, {"id": imp2["id"], "approve": True})
        check("平台主管审批通过", r["status"] == "APPROVED" and r["approverUserId"] == sup_uid)
        IT2 = plat("POST", f"/platform/impersonation/start?id={imp2['id']}")["accessToken"]
        check("主管批准后可代登录（只读查看）", call("GET", "/store/store/my-list", IT2, A) is not None)
        plat("POST", f"/platform/impersonation/end?id={imp2['id']}")
        call("GET", "/store/store/my-list", IT2, A, expect_code=IMPERSONATION_EXPIRED)
        check("申请人结束后令牌立即失效", True)
    finally:
        plat("DELETE", f"/infra/config/delete?id={cfg}")
        plat("POST", "/platform/debug/clock/reset")

    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    try:
        main()
    except AssertionError as e:
        print(f"\n✗ {e}")
        print(f"已通过 {len(PASSED)} 项")
        sys.exit(1)
