#!/usr/bin/env python3
"""
钟房与技师端到端验收（PostgreSQL）：建技师和项目、上班排队、轮钟按队列派钟、技能过滤、点钟、并发派钟不重复、
同一技师重叠时段被数据库排他约束拒绝、加钟未确认不计费 / 确认后计费 / 超时作废、下钟写账单、提成按规则、
点钟保持位置与轮钟策略配置、退钟授权、技师端接口、结账时有未下钟技师被拦、下钟与结账并发、对账平衡。

前提：服务已在 BASE_URL 启动，且开启调试时钟（moozu.debug.clock-enabled=true）。
数据库排他约束一项直接用 psql 写库（绕过应用层检查）：
  CLOCK_E2E_DB（默认 moozu）；本机 root 且没设 PGHOST 时用 su postgres 执行 psql，否则直接 psql（CI 用 PGHOST/PGUSER）。
用法：BASE_URL=http://localhost:48080 CLOCK_E2E_DB=moozu python3 -I scripts/e2e/clock_e2e.py
"""
import datetime
import json
import os
import random
import shlex
import string
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor
from zoneinfo import ZoneInfo

BASE = os.environ.get("BASE_URL", "http://localhost:48080") + "/admin-api"
DB = os.environ.get("CLOCK_E2E_DB", "moozu")
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []

LEVEL_INVALID = 1_103_001_004
NOT_STORE_STAFF = 1_103_001_005
ON_DUTY_ELSEWHERE = 1_103_001_006
TECH_NOT_IDLE = 1_103_001_009
NO_SKILL = 1_103_001_010
NO_IDLE = 1_103_002_000
CLOCK_UNFINISHED = 1_103_002_006
REFUND_NEED_AUTH = 1_103_002_007
REFUND_REASON_REQUIRED = 1_103_002_008
NOT_MY_ORDER = 1_103_002_009
BILL_SETTLING_CANNOT_FINISH = 1_103_002_005
EXT_NOT_EXISTS = 1_103_003_000
EXT_EXPIRED = 1_103_003_001

CLERK_MENUS = [900300, 900320, 900321, 900323, 900100, 900101, 900102, 900103, 900104]
TECH_MENUS = [900300, 900330]
CLOCK_MENUS = {900300, 900301, 900302, 900310, 900311, 900320, 900321, 900322, 900323, 900324, 900330, 900340, 900341}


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


def parallel(n, fn):
    with ThreadPoolExecutor(max_workers=n) as pool:
        return list(pool.map(lambda i: fn(i), range(n)))


def psql(sql):
    """直接写库（超级用户，绕过应用与 RLS），返回 (退出码, 输出)"""
    cmd = ["psql", "-d", DB, "-tA", "-v", "ON_ERROR_STOP=1", "-c", sql]
    if os.geteuid() == 0 and not os.environ.get("PGHOST"):
        cmd = ["su", "postgres", "-c", " ".join(shlex.quote(c) for c in cmd)]
    p = subprocess.run(cmd, capture_output=True, text=True)
    return p.returncode, (p.stdout + p.stderr).strip()


def sid(v):
    return str(v)


def main():
    print(f"== 准备：开通品牌、建门店、发布提成规则、建项目和技师（后缀 {SUFFIX}）")
    platform = call("POST", "/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]

    def clock_advance(minutes):
        call("POST", f"/trade/debug/clock/advance?minutes={minutes}", platform, 1)

    # 调试时钟拨到门店营业日切换（06:00）后 5 分钟，保证整个演练落在同一营业日
    call("POST", "/trade/debug/clock/reset", platform, 1)
    now_local = datetime.datetime.now(ZoneInfo("Asia/Shanghai"))
    target = now_local.replace(hour=6, minute=5, second=0, microsecond=0)
    if target <= now_local:
        target += datetime.timedelta(days=1)
    clock_advance(int((target - now_local).total_seconds() // 60) + 1)
    business_date = (target - datetime.timedelta(hours=6)).date().isoformat()

    base_menus = call("GET", "/system/tenant-package/get?id=111", platform, 1)["menuIds"]
    menus = set(base_menus) | {900000, 900001, 900002, 900003, 900010, 900011, 900012, 900013, 900020, 900021,
                               900022, 900023, 900030, 900031, 900032, 900100, 900101, 900102, 900103, 900104,
                               900110, 900111, 900120, 900130, 900131, 900140, 900141, 900142, 900143,
                               900144} | CLOCK_MENUS
    package_id = call("POST", "/system/tenant-package/create", platform, 1, body={
        "name": f"钟房-{SUFFIX}", "status": 0, "menuIds": sorted(menus)})
    tenant = call("POST", "/system/tenant/create", platform, 1, body={
        "name": f"钟房测试{SUFFIX}", "contactName": "老板", "contactMobile": "13800000003", "status": 0,
        "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
        "username": f"boss{SUFFIX}", "password": "Boss@12345"})

    def login(username, password):
        return call("POST", "/system/auth/login", tenant=tenant, body={"username": username, "password": password})["accessToken"]

    boss = login(f"boss{SUFFIX}", "Boss@12345")
    entity = call("POST", "/store/legal-entity/save", boss, tenant, body={"name": "钟房测试公司", "entityType": 1})
    store = call("POST", "/store/store/setup", boss, tenant, body={
        "legalEntityId": entity, "code": "H01", "name": "钟房测试店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "SPA", "count": 10}]}]})
    store2 = call("POST", "/store/store/setup", boss, tenant, body={
        "legalEntityId": entity, "code": "H02", "name": "钟房测试二店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "SPA", "count": 2}]}]})
    rooms = [r["id"] for r in call("GET", "/store/room/list", boss, tenant, store)]

    def api(method, path, body=None, expect_code=0, token=None, store_id=None):
        return call(method, path, token or boss, tenant, store_id or store, body, expect_code)

    def api_raw(method, path, body=None, token=None):
        return raw(method, path, token or boss, tenant, store, body)

    # 提成规则：提成 = 项目金额 × 等级系数 + 点钟奖励 15 元
    rule = {"ruleId": "clock-commission", "version": 1, "effectiveFrom": "2026-01-01T00:00:00+08:00",
            "kind": "COMMISSION", "currency": "CNY",
            "levelTable": [{"level": "JUNIOR", "coefficientBps": 2000}, {"level": "SENIOR", "coefficientBps": 3000},
                           {"level": "MASTER", "coefficientBps": 4000}],
            "expressions": {"commission": "itemPrice * coefficientBps / 10000 + (requested ? 1500 : 0)"}}
    req = urllib.request.Request(BASE + "/trade/rule/publish", data=json.dumps(rule).encode(), method="POST",
                                 headers={"Content-Type": "application/json", "Authorization": "Bearer " + boss,
                                          "tenant-id": str(tenant)})
    with urllib.request.urlopen(req, timeout=60) as resp:
        assert json.loads(resp.read())["code"] == 0, "发布提成规则失败"

    foot = api("POST", "/clock/item/save", {"code": "FOOT60", "name": "足疗 60 分钟", "category": "FOOT",
                                            "durationMinutes": 60, "price": 19800, "currency": "CNY",
                                            "commissionRuleId": "clock-commission"})
    ear = api("POST", "/clock/item/save", {"code": "EAR30", "name": "采耳 30 分钟", "category": "EAR",
                                           "durationMinutes": 30, "price": 8800, "currency": "CNY"})
    check("服务项目：名称、时长、价格、类别、提成规则", foot["durationMinutes"] == 60 and foot["price"] == 19800
          and foot["commissionRuleId"] == "clock-commission" and ear["commissionRuleId"] is None)

    tech_role = call("POST", "/system/role/create", boss, tenant, body={
        "name": "技师", "code": f"tech_{SUFFIX}", "sort": 2, "status": 0})
    call("POST", "/system/permission/assign-role-menu", boss, tenant, body={"roleId": tech_role, "menuIds": TECH_MENUS})
    levels = {"001": "JUNIOR", "002": "SENIOR", "003": "MASTER", "004": "SENIOR", "005": "JUNIOR", "006": "SENIOR"}
    T = {}       # 工号 → 技师编号
    TOKEN = {}   # 工号 → 技师登录令牌
    for no, level in levels.items():
        uid = call("POST", "/system/user/create", boss, tenant, body={
            "username": f"t{no}{SUFFIX}", "nickname": f"技师{no}", "password": "Tech@12345"})
        call("POST", "/system/permission/assign-user-role", boss, tenant, body={"userId": uid, "roleIds": [tech_role]})
        call("POST", "/store/staff/assign", boss, tenant, body={"storeId": store, "userId": uid, "staffRole": "TECHNICIAN"})
        skills = [foot["id"]] + ([ear["id"]] if no in ("003", "006") else [])
        view = api("POST", "/clock/technician/save", {"userId": uid, "techNo": no, "name": f"{no}号",
                                                      "level": level, "skillItemIds": skills})
        T[no] = view["technician"]["id"]
        TOKEN[no] = login(f"t{no}{SUFFIX}", "Tech@12345")
    NO = {sid(v): k for k, v in T.items()}
    check("6 名技师建档（关联后台用户、工号、等级、技能）", len(T) == 6)
    waiter = call("POST", "/system/user/create", boss, tenant, body={
        "username": f"w{SUFFIX}", "nickname": "服务员兼职", "password": "Tech@12345"})
    call("POST", "/store/staff/assign", boss, tenant, body={"storeId": store, "userId": waiter, "staffRole": "WAITER"})
    api("POST", "/clock/technician/save", {"userId": waiter, "techNo": "099", "name": "x", "level": "LEGEND"},
        expect_code=LEVEL_INVALID)
    check("等级不在品牌配置 clock.technician.levels 中被拒", True)
    w_tech = api("POST", "/clock/technician/save", {"userId": waiter, "techNo": "099", "name": "x", "level": "JUNIOR",
                                                    "skillItemIds": [foot["id"]]})["technician"]["id"]
    api("POST", "/clock/rotation/work-status", {"technicianId": w_tech, "workStatus": "IDLE"}, expect_code=NOT_STORE_STAFF)
    check("门店岗位不是 TECHNICIAN 的员工不能上班排钟", True)

    clerk_role = call("POST", "/system/role/create", boss, tenant, body={
        "name": "服务员", "code": f"clerk_{SUFFIX}", "sort": 3, "status": 0})
    call("POST", "/system/permission/assign-role-menu", boss, tenant, body={"roleId": clerk_role, "menuIds": CLERK_MENUS})
    clerk_id = call("POST", "/system/user/create", boss, tenant, body={
        "username": f"c{SUFFIX}", "nickname": "服务员", "password": "Clerk@12345"})
    call("POST", "/system/permission/assign-user-role", boss, tenant, body={"userId": clerk_id, "roleIds": [clerk_role]})
    call("POST", "/store/staff/assign", boss, tenant, body={"storeId": store, "userId": clerk_id, "staffRole": "WAITER"})
    clerk = login(f"c{SUFFIX}", "Clerk@12345")

    def board():
        return {NO[sid(e["technicianId"])]: e for e in api("GET", "/clock/board") if sid(e["technicianId"]) in NO}

    def queue():
        b = board()
        return [no for no, e in sorted(b.items(), key=lambda kv: kv[1]["queuePosition"] or 99) if e["queuePosition"]]

    sessions = []

    def open_session():
        room = rooms[len(sessions)]
        s = api("POST", "/trade/session/open", {"roomId": room, "guestCount": 2, "idempotencyKey": key()})
        seats = [x["id"] for x in api("GET", f"/clock/session/seats?sessionId={s}")]
        sessions.append(s)
        return s, seats

    def dispatch(session, seat, item, tech_no=None, expect_code=0, token=None, k=None):
        body = {"sessionId": session, "seatId": seat, "itemId": item["id"], "idempotencyKey": k or key()}
        if tech_no:
            body["technicianId"] = T[tech_no]
        return api("POST", "/clock/order/dispatch", body, expect_code, token=token)

    def order_detail(order_id):
        return api("GET", f"/clock/order/get?id={order_id}")

    print("== 1. 上班签到：按签到先后排队")
    for no in levels:
        api("POST", "/clock/rotation/work-status", {"technicianId": T[no], "workStatus": "IDLE"})
        clock_advance(1)
    check("排队顺序 = 签到顺序", queue() == ["001", "002", "003", "004", "005", "006"], str(queue()))
    # 门店岗位按门店算：服务员在二店是技师，可以在二店上班
    call("POST", "/store/staff/assign", boss, tenant, body={"storeId": store2, "userId": waiter, "staffRole": "TECHNICIAN"})
    check("二店的 TECHNICIAN 员工可以在二店上班", api("POST", "/clock/rotation/work-status", {
        "technicianId": w_tech, "workStatus": "IDLE"}, store_id=store2)["workStatus"] == "IDLE")
    # 006 同时是二店技师：在一店上班时不能到二店签到
    uid006 = api("GET", f"/clock/technician/get?id={T['006']}")["technician"]["userId"]
    call("POST", "/store/staff/assign", boss, tenant, body={"storeId": store2, "userId": uid006, "staffRole": "TECHNICIAN"})
    api("POST", "/clock/rotation/work-status", {"technicianId": T["006"], "workStatus": "IDLE"}, store_id=store2,
        expect_code=ON_DUTY_ELSEWHERE)
    check("同一技师同一时刻只能在一家门店上班（数据库部分唯一索引）", True)

    print("== 2. 轮钟按队列派、技能过滤；点钟")
    s1, seats1 = open_session()
    s2, seats2 = open_session()
    o1 = dispatch(s1, seats1[0], foot)
    o2 = dispatch(s1, seats1[1], foot)
    check("轮钟派给排第一的技师（001）、再派给 002", NO[sid(o1["technicianId"])] == "001"
          and NO[sid(o2["technicianId"])] == "002" and o1["dispatchType"] == "ROTATION")
    o3 = dispatch(s2, seats2[0], ear)
    check("采耳轮钟跳过不会的技师，派给会采耳且排最前的 003", NO[sid(o3["technicianId"])] == "003")
    o6 = dispatch(s2, seats2[1], foot, tech_no="006")
    check("点钟派给顾客指定的 006", NO[sid(o6["technicianId"])] == "006" and o6["dispatchType"] == "REQUESTED")
    dispatch(s2, seats2[1], foot, tech_no="001", expect_code=TECH_NOT_IDLE)
    check("点钟上钟中的技师被拒", True)
    dispatch(s2, seats2[1], ear, tech_no="005", expect_code=NO_SKILL)
    check("点钟不会该项目的技师被拒", True)
    api("POST", "/clock/order/dispatch", {"sessionId": s1, "seatId": seats2[0], "itemId": foot["id"],
                                          "idempotencyKey": key()}, expect_code=1_103_002_004)
    check("客位不属于会话当前包房被拒", True)
    check("看板：001/002/003/006 上钟中，队列 004、005", queue() == ["004", "005"]
          and all(board()[n]["workStatus"] == "BUSY" for n in ("001", "002", "003", "006")), str(queue()))
    for o in (o1, o2, o3, o6):
        api("POST", f"/clock/order/start?orderId={o['id']}")
    started = order_detail(o1["id"])["order"]
    check("上钟：计划下钟 = 上钟 + 60 分钟", started["status"] == "IN_SERVICE"
          and started["plannedEndAtUtc"] - started["startedAtUtc"] == 60 * 60 * 1000)

    print("== 3. 并发派钟：12 个轮钟请求同时到达，只有 2 名空闲技师")
    s3, seats3 = open_session()
    s4, seats4 = open_session()
    targets = [(s3, seats3[0]), (s3, seats3[1]), (s4, seats4[0]), (s4, seats4[1])]
    results = parallel(12, lambda i: api_raw("POST", "/clock/order/dispatch", {
        "sessionId": targets[i % 4][0], "seatId": targets[i % 4][1], "itemId": foot["id"], "idempotencyKey": key()}))
    ok = [r[1] for r in results if r[0] == 0]
    check("恰好 2 个成功，且是不同技师（004、005）", len(ok) == 2
          and sorted(NO[sid(o["technicianId"])] for o in ok) == ["004", "005"], str([(r[0], r[2]) for r in results]))
    check("其余全部返回没有空闲技师", all(r[0] == NO_IDLE for r in results if r[0] != 0), str({r[0] for r in results}))
    for o in ok:
        api("POST", "/clock/order/cancel", {"orderId": o["id"]}, token=clerk)
    check("未上钟退钟：技师回到原排队位置（004 仍在 005 前）", queue() == ["004", "005"], str(queue()))

    print("== 4. 并发点钟同一技师 10 次，只能成功 1 次；同一幂等键并发 10 次返回同一钟单")
    results = parallel(10, lambda i: api_raw("POST", "/clock/order/dispatch", {
        "sessionId": targets[i % 4][0], "seatId": targets[i % 4][1], "itemId": foot["id"],
        "technicianId": T["005"], "idempotencyKey": key()}))
    ok = [r[1] for r in results if r[0] == 0]
    check("并发点钟同一技师恰好 1 个成功", len(ok) == 1, str([(r[0], r[2]) for r in results]))
    check("其余返回技师不空闲", all(r[0] == TECH_NOT_IDLE for r in results if r[0] != 0), str({r[0] for r in results}))
    api("POST", "/clock/order/cancel", {"orderId": ok[0]["id"]})
    k = key()
    results = parallel(10, lambda i: api_raw("POST", "/clock/order/dispatch", {
        "sessionId": s3, "seatId": seats3[0], "itemId": foot["id"], "idempotencyKey": k}))
    check("幂等重放：全部成功且是同一钟单", all(r[0] == 0 for r in results) and len({sid(r[1]["id"]) for r in results}) == 1,
          str({(r[0], r[2]) for r in results}))
    api("POST", "/clock/order/cancel", {"orderId": results[0][1]["id"]})
    check("队列恢复为 004、005", queue() == ["004", "005"], str(queue()))

    print("== 5. 数据库排他约束：直接写库插入同一技师的重叠时段")
    probe, out = psql("SELECT 1")
    if probe != 0:
        raise AssertionError(f"psql 不可用（{out}）；设置 CLOCK_E2E_DB / PGHOST 等后重试")
    cols = ("tenant_id, store_id, session_id, room_id, seat_id, technician_id, item_id, item_name, item_price, currency, "
            "duration_minutes, dispatch_type, business_date, dispatched_at_utc")

    def clone(status, start_expr, end_expr, tag):
        return psql(f"INSERT INTO moozu_clock_order (id, {cols}, status, slot_start_utc, slot_end_utc, idempotency_key) "
                    f"SELECT (SELECT max(id) FROM moozu_clock_order) + 1000, {cols}, '{status}', {start_expr}, {end_expr}, "
                    f"'psql-{tag}-{SUFFIX}' FROM moozu_clock_order WHERE id = {o1['id']}")

    rc, out = clone("DISPATCHED", "slot_start_utc + interval '30 minutes'", "NULL", "overlap")
    check("同一技师重叠时段被数据库拒绝（exclusion constraint）", rc != 0 and "ex_moozu_clock_order_technician_slot" in out, out)
    rc, out = clone("FINISHED", "slot_start_utc - interval '2 hours'", "slot_start_utc - interval '1 hour'", "before")
    check("同一技师不重叠的时段可以写入", rc == 0, out)
    rc, out = clone("CANCELLED", "slot_start_utc + interval '10 minutes'", "slot_start_utc + interval '20 minutes'", "cancel")
    check("已退钟的钟不参与排他约束", rc == 0, out)
    rc, out = clone("FINISHED", "slot_start_utc - interval '90 minutes'", "slot_start_utc + interval '1 minute'", "tail")
    check("与进行中的钟首尾重叠 1 分钟也被拒绝", rc != 0 and "ex_moozu_clock_order_technician_slot" in out, out)
    psql(f"DELETE FROM moozu_clock_order WHERE idempotency_key LIKE 'psql-%-{SUFFIX}'")

    print("== 6. 加钟：未确认不计费、超时作废、扫码确认后计费")
    ext = api("POST", "/clock/extension/request", {"orderId": o1["id"], "units": 1, "idempotencyKey": key()}, token=clerk)
    check("发起加钟返回一次性令牌，状态待确认", ext["token"] and ext["extension"]["status"] == "PENDING" and not ext["applied"])
    check("看板显示待确认加钟", board()["001"]["currentClock"]["pendingExtension"] is True)
    api("POST", "/clock/extension/request", {"orderId": o1["id"], "units": 1, "idempotencyKey": key()},
        expect_code=1_103_003_003)
    check("同一个钟同时只能有一个待确认加钟", True)
    clock_advance(11)
    code, _, _ = raw("POST", "/clock/customer/extension/confirm", tenant=tenant, body={"token": ext["token"]})
    check("超过有效期（10 分钟）确认被拒：加钟作废", code == EXT_EXPIRED, str(code))
    code, _, _ = raw("POST", "/clock/customer/extension/confirm", tenant=tenant, body={"token": "not-a-real-token"})
    check("伪造令牌被拒", code == EXT_NOT_EXISTS, str(code))
    check("作废的加钟不计入钟数", order_detail(o1["id"])["order"]["extensionUnits"] == 0)
    ext2 = api("POST", "/clock/tech/request-extension", {"orderId": o1["id"], "units": 1, "idempotencyKey": key()},
               token=TOKEN["001"])
    confirmed = call("POST", "/clock/customer/extension/confirm", tenant=tenant, body={"token": ext2["token"]})
    again = call("POST", "/clock/customer/extension/confirm", tenant=tenant, body={"token": ext2["token"]})
    d1 = order_detail(o1["id"])["order"]
    check("顾客免登录扫码确认：加钟生效，计划下钟延长到 120 分钟", confirmed["status"] == "CONFIRMED"
          and d1["extensionUnits"] == 1 and d1["plannedEndAtUtc"] - d1["startedAtUtc"] == 120 * 60 * 1000, str(d1))
    check("重复扫码幂等，不会加两次", again["status"] == "CONFIRMED" and order_detail(o1["id"])["order"]["extensionUnits"] == 1)
    api("POST", "/clock/tech/request-extension", {"orderId": o2["id"], "units": 1, "idempotencyKey": key()},
        token=TOKEN["001"], expect_code=NOT_MY_ORDER)
    check("技师不能给别人的钟发起加钟", True)
    ext3 = api("POST", "/clock/extension/request", {"orderId": o1["id"], "units": 1, "idempotencyKey": key()})
    check("第三次加钟发起但顾客不确认", ext3["extension"]["status"] == "PENDING")

    print("== 7. 下钟写账单、提成按规则；技师回到队尾")
    clock_advance(110)  # 001 上钟约 121 分钟（已确认 120）；002 约 121 分钟（只有 60）
    # E4 超时转加钟（clock.overtime.offerExtension，默认关）：开启后系统向顾客发起待确认加钟；顾客不确认，下钟仍只收已确认的钟
    check("E4 超时转加钟默认关闭：扫描不发起邀请", api("POST", "/clock/overtime/scan", token=clerk) == [])
    api("POST", "/store/config/set", {"key": "clock.overtime.offerExtension", "level": "STORE", "value": "true"})
    # 定时扫描（每分钟）也可能先发起：以钟单上的邀请为准
    ot = api("POST", "/clock/overtime/scan", token=clerk)
    ot_again = api("POST", "/clock/overtime/scan", token=clerk)

    def overtime_offers(o):
        return [e for e in order_detail(o["id"])["extensions"] if e["idempotencyKey"].startswith("overtime:")]
    check("E4 开启后：002 超时（只有 60 分钟）收到加钟邀请；001 未超过已确认时长 + 容差不邀请",
          len(overtime_offers(o2)) == 1 and overtime_offers(o1) == [], str(ot))
    check("E4 重复扫描不重复邀请", ot_again == [] and len(overtime_offers(o2)) == 1)
    o2_ext = [e for e in order_detail(o2["id"])["extensions"] if e["status"] == "PENDING"]
    check("E4 邀请是待确认的加钟（加 1 个钟、系统发起、幂等键 overtime:钟单:0）", len(o2_ext) == 1 and o2_ext[0]["units"] == 1
          and o2_ext[0]["idempotencyKey"] == f"overtime:{o2['id']}:0" and o2_ext[0]["requestedByUserId"] is None, str(o2_ext))
    call("DELETE", "/store/config/delete?key=clock.overtime.offerExtension&level=STORE", boss, tenant, store)
    f1 = api("POST", f"/clock/tech/report-finish?orderId={o1['id']}", token=TOKEN["001"])
    clock_advance(1)
    api("POST", f"/clock/tech/report-finish?orderId={o2['id']}", token=TOKEN["001"], expect_code=NOT_MY_ORDER)
    check("技师不能报别人的钟", True)
    f2 = api("POST", f"/clock/order/finish?orderId={o2['id']}", token=clerk)
    clock_advance(1)
    f6 = api("POST", f"/clock/order/finish?orderId={o6['id']}")
    clock_advance(1)
    f3 = api("POST", f"/clock/order/finish?orderId={o3['id']}")
    replay = api("POST", f"/clock/order/finish?orderId={o3['id']}")
    check("下钟：计费钟数 = 1 + 已确认加钟（未确认的不算）", f1["billedUnits"] == 2 and f1["billAmount"] == 39600
          and f2["billedUnits"] == 1 and f2["billAmount"] == 19800, f"{f1['billedUnits']} {f2['billedUnits']}")
    check("重复下钟幂等", replay["billItemId"] == f3["billItemId"])
    items1 = api("GET", f"/trade/session/get?id={s1}")["items"]
    items2 = api("GET", f"/trade/session/get?id={s2}")["items"]
    svc1 = sorted(i["amount"] for i in items1 if i["itemType"] == "SERVICE")
    svc2 = sorted(i["amount"] for i in items2 if i["itemType"] == "SERVICE")
    check("账单明细 SERVICE：会话 1 = 39600 + 19800，会话 2 = 8800 + 19800", svc1 == [19800, 39600] and svc2 == [8800, 19800],
          f"{svc1} {svc2}")
    item1 = next(i for i in items1 if sid(i["id"]) == sid(f1["billItemId"]))
    check("明细幂等键 = clock:钟单号，数量 2 × 单价 19800", item1["idempotencyKey"] == f"clock:{o1['id']}"
          and item1["quantity"] == 2 and item1["unitPrice"] == 19800)
    check("明细关联服务项目编号（CLOCK_ITEM + 项目编号，次卡按编号匹配用）", item1["refType"] == "CLOCK_ITEM"
          and sid(item1["refId"]) == sid(order_detail(o1["id"])["order"]["itemId"]), str({k: item1.get(k) for k in ("refType", "refId")}))
    c = {no: order_detail(o["id"])["commission"] for no, o in (("001", o1), ("002", o2), ("006", o6), ("003", o3))}
    check("提成 001（初级 20%，轮钟）= 39600 × 0.2 = 7920", c["001"]["commissionAmount"] == 7920
          and c["001"]["ruleId"] == "clock-commission" and c["001"]["ruleVersion"] == 1 and c["001"]["detail"])
    check("提成 002（高级 30%）= 5940", c["002"]["commissionAmount"] == 5940)
    check("提成 006（高级 30% + 点钟奖励 1500）= 7440", c["006"]["commissionAmount"] == 7440 and c["006"]["requested"])
    check("提成 003（采耳没配提成规则）= 0", c["003"]["commissionAmount"] == 0 and c["003"]["ruleId"] is None)
    exts = order_detail(o1["id"])["extensions"]
    check("未确认的第三次加钟：下钟时作废，不计费", [e["status"] for e in exts] == ["EXPIRED", "CONFIRMED", "EXPIRED"],
          str([e["status"] for e in exts]))
    audits = order_detail(o2["id"])["audits"]
    check("002 超时未确认加钟：写 OVERTIME_UNCONFIRMED 审计且只收 1 个钟",
          any(a["eventType"] == "OVERTIME_UNCONFIRMED" for a in audits))
    check("E4 002 收到超时加钟邀请但顾客没确认：写 OVERTIME_OFFERED 审计，下钟作废邀请、不计费",
          any(a["eventType"] == "OVERTIME_OFFERED" for a in audits)
          and [e["status"] for e in order_detail(o2["id"])["extensions"]] == ["CANCELLED"])
    check("下钟后队列：004、005、001、002、006、003（按下钟先后排到队尾）",
          queue() == ["004", "005", "001", "002", "006", "003"], str(queue()))

    print("== 8. 配置：点钟保持位置、今日钟数少者优先")
    s5, seats5 = open_session()
    api("POST", "/store/config/set", {"key": "clock.rotation.requestedKeepsPosition", "level": "STORE", "value": "true"})
    o = dispatch(s5, seats5[0], foot, tech_no="004")
    api("POST", f"/clock/order/start?orderId={o['id']}")
    clock_advance(60)
    api("POST", f"/clock/order/finish?orderId={o['id']}")
    check("点钟保持位置（requestedKeepsPosition=true）：004 下钟后仍排第一", queue()[0] == "004", str(queue()))
    api("DELETE", "/store/config/delete?key=clock.rotation.requestedKeepsPosition&level=STORE")
    o = dispatch(s5, seats5[0], foot, tech_no="004")
    api("POST", f"/clock/order/start?orderId={o['id']}")
    clock_advance(60)
    api("POST", f"/clock/order/finish?orderId={o['id']}")
    check("默认（false）：点钟下钟后回到队尾", queue()[-1] == "004", str(queue()))
    api("POST", "/store/config/set", {"key": "clock.rotation.strategy", "level": "STORE", "value": "LEAST_CLOCKS_TODAY"})
    q = queue()
    check("LEAST_CLOCKS_TODAY：今日 0 个钟的 005 排第一，2 个钟的 004 排最后", q[0] == "005" and q[-1] == "004", str(q))
    api("DELETE", "/store/config/delete?key=clock.rotation.strategy&level=STORE")

    print("== 9. 有未下钟的技师不能结账、不能误开台取消；退钟授权")
    s6, seats6 = open_session()
    o = dispatch(s6, seats6[0], foot)
    code, _, msg = api_raw("POST", f"/trade/bill/start-settle?sessionId={s6}")
    check("结账被拦：提示有未下钟的技师", code == CLOCK_UNFINISHED and "未下钟" in msg, f"{code} {msg}")
    code, _, msg = api_raw("POST", "/trade/session/cancel", {"sessionId": s6, "reason": "测试", "idempotencyKey": key()})
    check("误开台取消也被拦", code == CLOCK_UNFINISHED, f"{code} {msg}")
    api("POST", f"/clock/order/start?orderId={o['id']}")
    clock_advance(15)
    api("POST", "/clock/order/cancel", {"orderId": o["id"]}, token=clerk, expect_code=REFUND_NEED_AUTH)
    check("上钟超过 10 分钟，服务员退钟需店长授权", True)
    api("POST", "/clock/order/cancel", {"orderId": o["id"]}, expect_code=REFUND_REASON_REQUIRED)
    check("授权退钟必须填原因", True)
    cancelled = api("POST", "/clock/order/cancel", {"orderId": o["id"], "reason": "顾客不满意换技师"})
    check("授权退钟成功，不计费，写授权退钟审计", cancelled["status"] == "CANCELLED"
          and any(a["eventType"] == "ORDER_CANCELLED_OVERRIDE" for a in order_detail(o["id"])["audits"])
          and not any(i["itemType"] == "SERVICE" for i in api("GET", f"/trade/session/get?id={s6}")["items"]))
    check("退钟后可以结账", api("POST", f"/trade/bill/start-settle?sessionId={s6}")["status"] in ("SETTLING", "PAID"))

    print("== 10. 提前下钟审计；技师端接口")
    s7, seats7 = open_session()
    o = dispatch(s7, seats7[0], foot, tech_no="002", token=clerk)
    my = api("GET", "/clock/tech/my", token=TOKEN["002"])
    check("技师端：我的当前钟（已派待上钟）", my["workStatus"] == "BUSY" and sid(my["currentClock"]["orderId"]) == sid(o["id"])
          and my["queuePosition"] is None)
    api("POST", f"/clock/tech/report-start?orderId={o['id']}", token=TOKEN["002"])
    clock_advance(30)
    my = api("GET", "/clock/tech/my", token=TOKEN["002"])
    check("技师端：当前钟剩余约 30 分钟", 29 * 60 <= my["currentClock"]["remainingSeconds"] <= 30 * 60,
          str(my["currentClock"]["remainingSeconds"]))
    early = api("POST", f"/clock/tech/report-finish?orderId={o['id']}", token=TOKEN["002"])
    check("提前 30 分钟下钟：仍按 1 个钟计费，写 EARLY_FINISH 审计", early["billAmount"] == 19800
          and any(a["eventType"] == "EARLY_FINISH" for a in order_detail(o["id"])["audits"]))
    my5 = api("GET", "/clock/tech/my", token=TOKEN["005"])
    check("技师端：我的排队位置", my5["workStatus"] == "IDLE" and my5["queuePosition"] == queue().index("005") + 1,
          str(my5))
    perf = api("GET", "/clock/tech/performance", token=TOKEN["002"])
    today = [x for x in api("GET", f"/clock/commission/list?businessDate={perf['today']['from']}")
             if sid(x["technicianId"]) == sid(T["002"])]
    check("技师端：今日业绩 = 提成存档合计（轮钟 5940 + 点钟 7440）",
          perf["today"]["clocks"] == len(today) == 2 and perf["today"]["commission"] == sum(x["commissionAmount"] for x in today)
          == 5940 + 5940 + 1500 and perf["today"]["requestedClocks"] == 1, str(perf))
    check("技师端：本月业绩包含今日", perf["month"]["commission"] >= perf["today"]["commission"])
    code, _, _ = raw("GET", "/clock/tech/my", clerk, tenant, store)
    check("没有技师档案的账号不能用技师端", code != 0)
    api("POST", "/clock/tech/work-status", {"workStatus": "RESTING"}, token=TOKEN["005"])
    check("技师端：休息后离开队列", "005" not in queue() and board()["005"]["workStatus"] == "RESTING")
    api("POST", "/clock/tech/work-status", {"workStatus": "IDLE"}, token=TOKEN["005"])
    check("休息回来排到队尾", queue()[-1] == "005", str(queue()))

    print("== 11. 下钟与结账并发：结果一致（要么先下钟再结账含钟费，要么结账被拦）")
    race_sessions = []
    for _ in range(3):
        s, seats = open_session()
        o = dispatch(s, seats[0], foot)
        api("POST", f"/clock/order/start?orderId={o['id']}")
        race_sessions.append((s, o))
    clock_advance(60)
    for s, o in race_sessions:
        res = parallel(2, lambda i: api_raw("POST", f"/clock/order/finish?orderId={o['id']}") if i == 0
                       else api_raw("POST", f"/trade/bill/start-settle?sessionId={s}"))
        fin, settle = res
        detail = api("GET", f"/trade/session/get?id={s}")
        has_item = any(i["itemType"] == "SERVICE" for i in detail["items"])
        consistent = fin[0] == 0 and has_item and (
            settle[0] == CLOCK_UNFINISHED or (settle[0] == 0 and detail["bill"]["amountDue"] == sum(i["amount"] for i in detail["items"])))
        check(f"并发下钟/结账一致（结账 code={settle[0]}）", consistent, f"{fin[:1]} {settle} {detail['bill']}")

    print("== 12. 全部结账收款，对账平衡")
    for s in sessions:
        detail = api("GET", f"/trade/session/get?id={s}")
        if detail["bill"]["status"] == "OPEN":
            detail["bill"] = api("POST", f"/trade/bill/start-settle?sessionId={s}")
        bill = detail["bill"]
        if bill["status"] == "SETTLING" and bill["amountDue"] > bill["paidAmount"]:
            api("POST", "/trade/bill/pay", {"billId": bill["id"], "method": "CASH",
                                            "amount": bill["amountDue"] - bill["paidAmount"], "idempotencyKey": key()})
    statuses = {api("GET", f"/trade/session/get?id={s}")["bill"]["status"] for s in sessions}
    check("所有账单已结清", statuses == {"PAID"}, str(statuses))
    dates = {api("GET", f"/trade/session/get?id={s}")["session"]["businessDate"] for s in sessions}
    for bd in dates:
        bd = bd if isinstance(bd, str) else "-".join(f"{x:02d}" for x in bd)
        report = api("GET", f"/trade/reconcile/daily?businessDate={bd}")
        check(f"对账平衡（营业日 {bd}）", report["balanced"] and not report["mismatches"], str(report["mismatches"]))
    audit_types = {a["eventType"] for a in api("GET", f"/clock/audit/list?businessDate={business_date}")}
    check("防飞单审计覆盖：加钟发起/确认/作废、退钟、授权退钟、超时未确认、提前下钟",
          {"EXTENSION_REQUESTED", "EXTENSION_CONFIRMED", "EXTENSION_EXPIRED", "ORDER_CANCELLED",
           "ORDER_CANCELLED_OVERRIDE", "OVERTIME_UNCONFIRMED", "EARLY_FINISH"} <= audit_types, str(audit_types))

    call("POST", "/trade/debug/clock/reset", platform, 1)
    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    try:
        main()
    except (AssertionError, urllib.error.URLError) as e:
        print(f"\n✗ {e}")
        sys.exit(1)
