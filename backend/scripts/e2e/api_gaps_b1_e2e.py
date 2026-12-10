#!/usr/bin/env python3
"""
B1 补的后端接口端到端验收：
  1. 楼层：新增 / 修改 / 删除（楼层号重复、有包房不能删）；别的门店 / 别的品牌改不到删不到
  2. 包房批量新增：一次事务，房号冲突（与已有或本批内部）整体失败
  3. 客位：列表、新增、改名、删除；修改包房 seatCount 增减客位；有进行中的钟 / 包房正在开台的客位不能删；隔离
  4. 品牌门店列表：按可访问门店过滤（老板看全部、店长只看本店、别的品牌看不到），附主体名称与包房 / 客位统计
  5. 经营主体：有门店在用不能删只能停用、停用后不能开新店、启用、删除空主体；别的品牌改不到
  6. 钟单分页：按营业日 / 技师 / 状态（ACTIVE）筛，只看当前门店，别的品牌带本店 store-id 被拒，非法状态
  7. 券记录分页：全品牌，按模板 / 状态 / 会员筛，别的品牌查不到
  8. 会员昵称模糊查：包含匹配、通配符按普通字符、与手机号取交集、只返回脱敏手机号、别的品牌查不到
  以及没有对应权限的店员调新接口被拒（403）。

前提：服务已在 BASE_URL 启动（例：PLATFORM_PORT=48085 PLATFORM_DB=moozu_b1 PLATFORM_REDIS_DB=9
     backend/scripts/e2e/start_platform_server.sh），本地配置（unsubscribed-policy ALLOW）。
用法：BASE_URL=http://localhost:48085 python3 -I backend/scripts/e2e/api_gaps_b1_e2e.py
"""
import json
import os
import random
import string
import sys
import urllib.error
import urllib.parse
import urllib.request
import uuid

BASE = os.environ.get("BASE_URL", "http://localhost:48080") + "/admin-api"
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []

FORBIDDEN = 403
LEGAL_ENTITY_NOT_EXISTS = 1_100_000_000
FLOOR_NOT_EXISTS = 1_100_002_000
FLOOR_NO_DUPLICATE = 1_100_002_001
ROOM_NOT_EXISTS = 1_100_003_000
ROOM_NO_DUPLICATE = 1_100_003_001
FLOOR_HAS_ROOMS = 1_100_008_000
SEAT_NOT_EXISTS = 1_100_008_001
SEAT_IN_USE = 1_100_008_002
SEAT_COUNT_INVALID = 1_100_008_003
LEGAL_ENTITY_IN_USE = 1_100_008_005
ROOM_IN_USE = 1_100_009_000
LEGAL_ENTITY_DISABLED = 1_100_008_006
CLOCK_STATUS_FILTER_INVALID = 1_103_002_013
COUPON_STATUS_INVALID = 1_112_051_013

STORE_MENUS = [900000, 900001, 900002, 900003, 900010, 900011, 900012, 900013, 900020, 900021, 900022, 900023,
               900030, 900031, 900032]
B1_MENUS = list(range(901650, 901658)) + [901660]
TRADE_MENUS = [900100, 900101, 900102, 900103, 900104, 900110, 900111, 900120, 900130, 900131, 900140, 900141, 900142]
CLOCK_MENUS = [900300, 900301, 900302, 900310, 900311, 900320, 900321, 900322, 900323, 900324, 900330, 900340, 900341]
MEMBER_MENUS = [900400, 900401, 900402, 900403, 900404, 900405, 900406, 900407]
MARKETING_MENUS = [901220, 901221, 901222, 901223, 901224, 901230, 901231, 901240, 901241, 901242, 901250, 901251,
                   901260, 901270]
# 店员：只有门店 / 包房查询（没有楼层、客位、主体删除、钟单、券、会员权限）
CLERK_MENUS = [900000, 900010, 900020]
# 店长：门店查询 + 包房（没有 store:store:all，只能看任职门店）
MANAGER_MENUS = [900000, 900010, 900020, 900021, 900022]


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
        text = resp.read().decode()
    result = json.loads(text)
    return result.get("code"), result.get("data"), result.get("msg"), text


def call(method, path, token=None, tenant=None, store=None, body=None, expect_code=0):
    code, data, msg, _ = raw(method, path, token, tenant, store, body)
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


def main():
    print(f"== 0. 准备：开通两个品牌（后缀 {SUFFIX}）")
    platform = call("POST", "/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]
    base_menus = call("GET", "/system/tenant-package/get?id=111", platform, 1)["menuIds"]
    package_id = call("POST", "/system/tenant-package/create", platform, 1, body={
        "name": f"B1-{SUFFIX}", "status": 0,
        "menuIds": sorted(set(base_menus) | set(STORE_MENUS) | set(B1_MENUS) | set(TRADE_MENUS) | set(CLOCK_MENUS)
                          | set(MEMBER_MENUS) | set(MARKETING_MENUS))})

    def new_brand(tag):
        tenant = call("POST", "/system/tenant/create", platform, 1, body={
            "name": f"B1品牌{tag}{SUFFIX}", "contactName": "老板", "contactMobile": "13800000000", "status": 0,
            "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
            "username": f"boss{tag}{SUFFIX}", "password": "Boss@12345"})
        token = call("POST", "/system/auth/login", tenant=tenant, body={
            "username": f"boss{tag}{SUFFIX}", "password": "Boss@12345"})["accessToken"]
        return tenant, token

    ta, boss = new_brand("a")
    tb, boss_b = new_brand("b")

    def login(tenant, username, password):
        return call("POST", "/system/auth/login", tenant=tenant, body={"username": username, "password": password})["accessToken"]

    entity = call("POST", "/store/legal-entity/save", boss, ta, body={"name": "B1 娱乐有限公司", "entityType": 1})
    s1 = call("POST", "/store/store/setup", boss, ta, body={
        "legalEntityId": entity, "code": "A01", "name": "B1 一店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "SPA", "count": 3, "seatCount": 2}]},
                   {"floorNo": 2, "roomGroups": [{"roomType": "KTV_SMALL", "count": 2}]}]})
    s2 = call("POST", "/store/store/setup", boss, ta, body={
        "legalEntityId": entity, "code": "A02", "name": "B1 二店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "SPA", "count": 1}]}]})
    entity_b = call("POST", "/store/legal-entity/save", boss_b, tb, body={"name": "B 品牌公司", "entityType": 1})
    sb = call("POST", "/store/store/setup", boss_b, tb, body={
        "legalEntityId": entity_b, "code": "A01", "name": "B 品牌店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "SPA", "count": 1}]}]})

    def a(method, path, body=None, expect_code=0, token=None, store=s1, tenant=None):
        return call(method, path, token or boss, tenant or ta, store, body, expect_code)

    def make_user(name, menus, store_id, staff_role="WAITER"):
        role = call("POST", "/system/role/create", boss, ta, body={
            "name": name, "code": f"{name}_{SUFFIX}", "sort": 5, "status": 0})
        call("POST", "/system/permission/assign-role-menu", boss, ta, body={"roleId": role, "menuIds": menus})
        uid = call("POST", "/system/user/create", boss, ta, body={
            "username": f"{name}{SUFFIX}", "nickname": name, "password": "User@12345"})
        call("POST", "/system/permission/assign-user-role", boss, ta, body={"userId": uid, "roleIds": [role]})
        call("POST", "/store/staff/assign", boss, ta, body={"storeId": store_id, "userId": uid, "staffRole": staff_role})
        return login(ta, f"{name}{SUFFIX}", "User@12345")

    clerk = make_user("clerk", CLERK_MENUS, s1)
    manager = make_user("mgr", MANAGER_MENUS, s1, "STORE_MANAGER")
    check("准备：两个品牌、A 品牌两家店、店员与店长账号", True)

    # ======================================================================
    print("== 1. 楼层")
    floors = {f["floorNo"]: f for f in a("GET", "/store/room/floor-list")}
    f3 = a("POST", "/store/room/floor-create", {"floorNo": 3})
    f_b1 = a("POST", "/store/room/floor-create", {"floorNo": -1, "name": "地下停车层"})
    listed = {f["floorNo"]: f for f in a("GET", "/store/room/floor-list")}
    check("新增楼层：名称默认按楼层号（3F），地下层可自定义名称", listed[3]["name"] == "3F"
          and listed[-1]["name"] == "地下停车层" and same(listed[3]["id"], f3))
    a("POST", "/store/room/floor-create", {"floorNo": 1}, expect_code=FLOOR_NO_DUPLICATE)
    check("楼层号门店内重复被拒", True)
    check("别的门店可以有同号楼层", a("POST", "/store/room/floor-create", {"floorNo": 3}, store=s2) is not None)
    a("PUT", "/store/room/floor-update", {"id": f3, "floorNo": 3, "name": "三楼贵宾层", "sort": 9})
    check("修改楼层名称与排序", {f["floorNo"]: f for f in a("GET", "/store/room/floor-list")}[3]["name"] == "三楼贵宾层")
    a("PUT", "/store/room/floor-update", {"id": f3, "floorNo": 2}, expect_code=FLOOR_NO_DUPLICATE)
    check("修改成已有楼层号被拒", True)
    a("DELETE", f"/store/room/floor-delete?id={floors[1]['id']}", expect_code=FLOOR_HAS_ROOMS)
    check("楼层下还有包房不能删", any(f["floorNo"] == 1 for f in a("GET", "/store/room/floor-list")))
    a("DELETE", f"/store/room/floor-delete?id={f3}", store=s2, expect_code=FLOOR_NOT_EXISTS)
    a("PUT", "/store/room/floor-update", {"id": f3, "floorNo": 8}, store=s2, expect_code=FLOOR_NOT_EXISTS)
    check("在二店上下文改 / 删一店的楼层：查不到", True)
    a("DELETE", f"/store/room/floor-delete?id={f3}", token=boss_b, tenant=tb, store=s1, expect_code=FORBIDDEN)
    a("GET", "/store/room/floor-list", token=boss_b, tenant=tb, store=s1, expect_code=FORBIDDEN)
    check("别的品牌带一店 store-id 被拒（403）", True)
    a("POST", "/store/room/floor-create", {"floorNo": 9}, token=clerk, expect_code=FORBIDDEN)
    a("DELETE", f"/store/room/floor-delete?id={f_b1}", token=clerk, expect_code=FORBIDDEN)
    check("没有楼层权限的店员新增 / 删除楼层被拒（403）", True)
    a("DELETE", f"/store/room/floor-delete?id={f_b1}")
    check("空楼层可以删除", not any(f["floorNo"] == -1 for f in a("GET", "/store/room/floor-list")))

    # ======================================================================
    print("== 2. 包房批量新增")
    rooms_before = len(a("GET", "/store/room/list"))
    ids = a("POST", "/store/room/batch-create", {"rooms": [
        {"floorId": f3, "roomNo": f"V30{i}", "roomType": "SPA", "seatCount": 3} for i in range(1, 4)]})
    rooms = a("GET", "/store/room/list")
    check("一次新增 3 间（含客位）", len(ids) == 3 and len(rooms) == rooms_before + 3
          and len(a("GET", f"/store/room/seat-list?roomId={ids[0]}")) == 3)
    a("POST", "/store/room/batch-create", {"rooms": [
        {"floorId": f3, "roomNo": "V309", "roomType": "SPA"},
        {"floorId": f3, "roomNo": "V301", "roomType": "SPA"}]}, expect_code=ROOM_NO_DUPLICATE)
    a("POST", "/store/room/batch-create", {"rooms": [
        {"floorId": f3, "roomNo": "V310", "roomType": "SPA"},
        {"floorId": f3, "roomNo": "V310", "roomType": "SPA"}]}, expect_code=ROOM_NO_DUPLICATE)
    rooms_now = a("GET", "/store/room/list")
    check("房号冲突整体失败（与已有 / 本批内部），一间都没建",
          len(rooms_now) == rooms_before + 3 and not any(r["roomNo"] in ("V309", "V310") for r in rooms_now))
    a("POST", "/store/room/batch-create", {"rooms": [{"floorId": f3, "roomNo": "V399", "roomType": "SPA"}]},
      store=s2, expect_code=FLOOR_NOT_EXISTS)
    check("用别的门店的楼层批量新增被拒", True)
    a("DELETE", f"/store/room/floor-delete?id={f3}", expect_code=FLOOR_HAS_ROOMS)
    check("批量新增后该楼层不能删", True)
    a("POST", "/store/room/batch-create", {"rooms": [{"floorId": f3, "roomNo": "V398", "roomType": "SPA"}]},
      token=clerk, expect_code=FORBIDDEN)
    check("没有新增包房权限的店员批量新增被拒（403）", True)

    # ======================================================================
    print("== 3. 客位")
    room = next(r for r in rooms if r["roomNo"] == "V101")
    seats = a("GET", f"/store/room/seat-list?roomId={room['id']}")
    check("客位列表：SPA 房 2 个客位", [s["seatNo"] for s in seats] == [1, 2])
    upd = {"id": room["id"], "floorId": room["floorId"], "roomNo": room["roomNo"], "roomType": room["roomType"],
           "name": room["name"], "status": 0, "sort": room["sort"], "seatCount": 4}
    a("PUT", "/store/room/update", upd)
    seats = a("GET", f"/store/room/seat-list?roomId={room['id']}")
    check("修改包房 seatCount=4：接着最大号补建客位", [s["seatNo"] for s in seats] == [1, 2, 3, 4]
          and next(r for r in a("GET", "/store/room/list") if same(r["id"], room["id"]))["seatCount"] == 4)
    upd["seatCount"] = 3
    a("PUT", "/store/room/update", upd)
    check("seatCount=3：从最大号删起", [s["seatNo"] for s in a("GET", f"/store/room/seat-list?roomId={room['id']}")] == [1, 2, 3])
    upd["seatCount"] = 21
    a("PUT", "/store/room/update", upd, expect_code=400)
    check("超过 20 个客位被拒（参数校验）", True)
    new_seat = a("POST", "/store/room/seat-create", {"roomId": room["id"], "name": "靠窗床"})
    a("PUT", "/store/room/seat-update", {"id": new_seat, "name": "4号床（靠窗）"})
    seats = a("GET", f"/store/room/seat-list?roomId={room['id']}")
    check("新增客位（号 = 最大号 + 1）并改名", seats[-1]["seatNo"] == 4 and seats[-1]["name"] == "4号床（靠窗）")
    a("DELETE", f"/store/room/seat-delete?id={new_seat}")
    check("删除空闲客位，包房客位数同步", len(a("GET", f"/store/room/seat-list?roomId={room['id']}")) == 3
          and next(r for r in a("GET", "/store/room/list") if same(r["id"], room["id"]))["seatCount"] == 3)
    seat1 = seats[0]["id"]
    a("DELETE", f"/store/room/seat-delete?id={seat1}", store=s2, expect_code=SEAT_NOT_EXISTS)
    a("PUT", "/store/room/seat-update", {"id": seat1, "name": "x"}, store=s2, expect_code=SEAT_NOT_EXISTS)
    a("POST", "/store/room/seat-create", {"roomId": room["id"]}, store=s2, expect_code=ROOM_NOT_EXISTS)
    check("在二店上下文删 / 改一店客位、给一店包房加客位：查不到",
          a("GET", f"/store/room/seat-list?roomId={room['id']}", store=s2) == [])
    a("GET", "/store/room/seat-list", token=boss_b, tenant=tb, store=s1, expect_code=FORBIDDEN)
    check("别的品牌带一店 store-id 查客位被拒（403）", True)
    a("DELETE", f"/store/room/seat-delete?id={seat1}", token=clerk, expect_code=FORBIDDEN)
    a("POST", "/store/room/seat-create", {"roomId": room["id"]}, token=clerk, expect_code=FORBIDDEN)
    check("没有客位权限的店员增删客位被拒（403）", True)

    # ======================================================================
    print("== 4. 钟房：开台、派钟（客位在用）、钟单分页")
    foot = a("POST", "/clock/item/save", {"code": "FOOT60", "name": "足疗 60 分钟", "category": "FOOT",
                                          "durationMinutes": 60, "price": 19800, "currency": "CNY"})
    tech_role = call("POST", "/system/role/create", boss, ta, body={
        "name": "技师", "code": f"tech_{SUFFIX}", "sort": 6, "status": 0})
    call("POST", "/system/permission/assign-role-menu", boss, ta, body={"roleId": tech_role, "menuIds": [900300, 900330]})
    techs = {}
    for no in ("001", "002"):
        uid = call("POST", "/system/user/create", boss, ta, body={
            "username": f"t{no}{SUFFIX}", "nickname": f"技师{no}", "password": "Tech@12345"})
        call("POST", "/system/permission/assign-user-role", boss, ta, body={"userId": uid, "roleIds": [tech_role]})
        call("POST", "/store/staff/assign", boss, ta, body={"storeId": s1, "userId": uid, "staffRole": "TECHNICIAN"})
        view = a("POST", "/clock/technician/save", {"userId": uid, "techNo": no, "name": f"{no}号", "level": "JUNIOR",
                                                   "skillItemIds": [foot["id"]]})
        techs[no] = view["technician"]["id"]
        a("POST", "/clock/rotation/work-status", {"technicianId": techs[no], "workStatus": "IDLE"})
    session = a("POST", "/trade/session/open", {"roomId": room["id"], "guestCount": 2, "idempotencyKey": key()})
    sess_seats = a("GET", f"/clock/session/seats?sessionId={session}")
    o1 = a("POST", "/clock/order/dispatch", {"sessionId": session, "seatId": sess_seats[0]["id"], "itemId": foot["id"],
                                             "technicianId": techs["001"], "idempotencyKey": key()})
    o2 = a("POST", "/clock/order/dispatch", {"sessionId": session, "seatId": sess_seats[1]["id"], "itemId": foot["id"],
                                             "technicianId": techs["002"], "idempotencyKey": key()})
    a("POST", "/clock/order/cancel", {"orderId": o2["id"], "reason": "顾客改主意"})
    check("开台、派两个钟、退掉一个", o1["status"] == "DISPATCHED")

    code, _, msg, _ = raw("DELETE", f"/store/room/seat-delete?id={sess_seats[0]['id']}", boss, ta, s1)
    check("有进行中的钟的客位不能删", code == SEAT_IN_USE and "进行中的钟" in (msg or ""), f"{code} {msg}")
    code, _, msg, _ = raw("DELETE", f"/store/room/seat-delete?id={sess_seats[2]['id']}", boss, ta, s1)
    check("包房正在开台时空闲客位也不能删", code == SEAT_IN_USE and "开台" in (msg or ""), f"{code} {msg}")
    upd["seatCount"] = 1
    a("PUT", "/store/room/update", upd, expect_code=SEAT_IN_USE)
    check("开台中减少客位被拒，客位一个没少", len(a("GET", f"/store/room/seat-list?roomId={room['id']}")) == 3)
    code, _, msg, _ = raw("DELETE", f"/store/room/delete?id={room['id']}", boss, ta, s1)
    check("C1：开台中、有进行中的钟的包房不能删", code == ROOM_IN_USE and ("开台" in (msg or "") or "钟" in (msg or "")),
          f"{code} {msg}")
    check("C1：删除被拒后包房与客位都还在", any(same(r["id"], room["id"]) for r in a("GET", "/store/room/list"))
          and len(a("GET", f"/store/room/seat-list?roomId={room['id']}")) == 3)
    ktv = next(r for r in a("GET", "/store/room/list") if r["roomType"] == "KTV_SMALL")
    s_ktv = a("POST", "/trade/session/open", {"roomId": ktv["id"], "guestCount": 2, "idempotencyKey": key()})
    code, _, msg, _ = raw("DELETE", f"/store/room/delete?id={ktv['id']}", boss, ta, s1)
    check("C1：没有客位的 K 歌房开台中也不能删", code == ROOM_IN_USE and "开台" in (msg or ""), f"{code} {msg}")
    a("POST", "/trade/session/cancel", {"sessionId": s_ktv, "reason": "C1 测试", "idempotencyKey": key()})
    a("DELETE", f"/store/room/delete?id={ktv['id']}")
    check("C1：会话取消后包房可以删除", not any(same(r["id"], ktv["id"]) for r in a("GET", "/store/room/list")))
    a("POST", "/trade/session/open", {"roomId": ktv["id"], "guestCount": 2, "idempotencyKey": key()},
      expect_code=1_101_000_000)
    check("C1：已删除的包房不能再开台", True)

    day = o1["businessDate"]
    day = day if isinstance(day, str) else f"{day[0]:04d}-{day[1]:02d}-{day[2]:02d}"

    def page(params, **kw):
        q = "&".join(f"{k}={v}" for k, v in params.items())
        return a("GET", f"/clock/order/page?pageNo=1&pageSize=20&{q}", **kw)

    p_all = page({"businessDateFrom": day, "businessDateTo": day})
    check("按营业日查到本店 2 个钟（带房号、技师工号）", p_all["total"] == 2
          and all(x["roomNo"] == "V101" for x in p_all["list"])
          and {x["techNo"] for x in p_all["list"]} == {"001", "002"}, str(p_all))
    p_active = page({"businessDateFrom": day, "businessDateTo": day, "status": "ACTIVE"})
    check("状态 ACTIVE = 进行中", p_active["total"] == 1 and same(p_active["list"][0]["id"], o1["id"]))
    p_cancel = page({"status": "CANCELLED"})
    check("状态 CANCELLED", p_cancel["total"] == 1 and p_cancel["list"][0]["cancelReason"] == "顾客改主意")
    check("按技师筛", page({"technicianId": techs["002"]})["total"] == 1)
    check("别的营业日查不到", page({"businessDateFrom": "2000-01-01", "businessDateTo": "2000-01-01"})["total"] == 0)
    check("二店上下文查不到一店的钟", page({}, store=s2)["total"] == 0)
    page({}, token=boss_b, tenant=tb, store=s1, expect_code=FORBIDDEN)
    check("别的品牌带一店 store-id 查钟单被拒（403）", page({}, token=boss_b, tenant=tb, store=sb)["total"] == 0)
    page({"status": "WHATEVER"}, expect_code=CLOCK_STATUS_FILTER_INVALID)
    check("非法状态被拒", True)
    page({}, token=clerk, expect_code=FORBIDDEN)
    check("没有钟房权限的店员查钟单被拒（403）", True)

    # ======================================================================
    print("== 5. 品牌门店列表")
    lst = a("GET", "/store/store/list", store=None)
    by_id = {str(x["id"]): x for x in lst}
    check("老板看到本品牌全部门店（含主体名称、包房 / 客位统计）",
          set(by_id) == {str(s1), str(s2)} and by_id[str(s1)]["legalEntityName"] == "B1 娱乐有限公司"
          and by_id[str(s1)]["roomCount"] == 7 and by_id[str(s2)]["roomCount"] == 1, str(lst))
    check("客位统计 = 各包房客位数之和", by_id[str(s1)]["seatCount"] == sum(
        r["seatCount"] for r in a("GET", "/store/room/list")))
    check("关键字筛选", [x["code"] for x in a("GET", "/store/store/list?keyword=" + urllib.parse.quote("二店"), store=None)] == ["A02"])
    mgr_list = a("GET", "/store/store/list", token=manager, store=None)
    check("店长只看到任职的一店", [str(x["id"]) for x in mgr_list] == [str(s1)], str(mgr_list))
    b_list = a("GET", "/store/store/list", token=boss_b, tenant=tb, store=None)
    check("别的品牌只看到自己的门店", [str(x["id"]) for x in b_list] == [str(sb)])

    # ======================================================================
    print("== 6. 经营主体停用 / 删除")
    a("DELETE", f"/store/legal-entity/delete?id={entity}", store=None, expect_code=LEGAL_ENTITY_IN_USE)
    check("有门店在用的主体不能删", True)
    a("DELETE", f"/store/legal-entity/delete?id={entity}", token=clerk, store=None, expect_code=FORBIDDEN)
    check("没有删除权限被拒（403）", True)
    a("PUT", "/store/legal-entity/update-status", {"id": entity, "status": 1}, store=None)
    ent = next(e for e in a("GET", "/store/legal-entity/list", store=None) if same(e["id"], entity))
    check("停用主体", ent["status"] == 1)
    a("POST", "/store/store/setup", {"legalEntityId": entity, "code": "A03", "name": "B1 三店", "timezone": "Asia/Shanghai",
                                     "currency": "CNY", "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "SPA", "count": 1}]}]},
      store=None, expect_code=LEGAL_ENTITY_DISABLED)
    check("停用的主体不能开新店；已有门店照常可查", len(a("GET", "/store/room/list")) == 7)
    a("PUT", "/store/legal-entity/update-status", {"id": entity, "status": 0}, token=boss_b, tenant=tb, store=None,
      expect_code=LEGAL_ENTITY_NOT_EXISTS)
    a("DELETE", f"/store/legal-entity/delete?id={entity}", token=boss_b, tenant=tb, store=None,
      expect_code=LEGAL_ENTITY_NOT_EXISTS)
    check("别的品牌启用 / 删除本品牌主体：查不到", True)
    a("PUT", "/store/legal-entity/update-status", {"id": entity, "status": 0}, store=None)
    empty_entity = a("POST", "/store/legal-entity/save", {"name": "空壳主体", "entityType": 2}, store=None)
    a("DELETE", f"/store/legal-entity/delete?id={empty_entity}", store=None)
    ents = a("GET", "/store/legal-entity/list", store=None)
    check("启用回来；没有门店的主体可以删", all(not same(e["id"], empty_entity) for e in ents)
          and next(e for e in ents if same(e["id"], entity))["status"] == 0)

    # ======================================================================
    print("== 7. 会员昵称模糊查")
    m1 = a("POST", "/member/open", {"mobile": "13911110001", "nickname": "王小明"})["member"]["id"]
    m2 = a("POST", "/member/open", {"mobile": "13911110002", "nickname": "小明_VIP"})["member"]["id"]
    m3 = a("POST", "/member/open", {"mobile": "13911110003", "nickname": "100%老客"})["member"]["id"]
    mb = a("POST", "/member/open", {"mobile": "13911110001", "nickname": "王小明"}, token=boss_b, tenant=tb, store=sb)["member"]["id"]

    def mpage(params, **kw):
        q = "&".join(f"{k}={urllib.parse.quote(str(v))}" for k, v in params.items())
        return call("GET", f"/member/page?pageNo=1&pageSize=20&{q}", kw.get("token", boss), kw.get("tenant", ta), None)

    r = mpage({"nickname": "小明"})
    check("昵称包含匹配（新会员在前）", [str(x["id"]) for x in r["list"]] == [str(m2), str(m1)], str(r))
    _, _, _, text = raw("GET", "/member/page?pageNo=1&pageSize=20&nickname=" + urllib.parse.quote("小明"), boss, ta)
    check("昵称查询只返回脱敏手机号，不含明文", "13911110001" not in text and "13911110002" not in text
          and all("****" in x["mobileMasked"] for x in r["list"]))
    check("_ 按普通字符匹配", [str(x["id"]) for x in mpage({"nickname": "明_V"})["list"]] == [str(m2)]
          and mpage({"nickname": "王_明"})["total"] == 0)
    check("% 按普通字符匹配", [str(x["id"]) for x in mpage({"nickname": "%"})["list"]] == [str(m3)])
    check("昵称与手机号同时用取交集", [str(x["id"]) for x in mpage({"nickname": "小明", "mobile": "13911110001"})["list"]] == [str(m1)]
          and mpage({"nickname": "老客", "mobile": "13911110001"})["total"] == 0)
    rb = mpage({"nickname": "小明"}, token=boss_b, tenant=tb)
    check("别的品牌只查到自己的同名会员", [str(x["id"]) for x in rb["list"]] == [str(mb)]
          and mpage({"nickname": "VIP"}, token=boss_b, tenant=tb)["total"] == 0)
    code, _, _, _ = raw("GET", "/member/page?pageNo=1&pageSize=20&nickname=x", clerk, ta)
    check("没有会员权限的店员查会员被拒（403）", code == FORBIDDEN)

    # ======================================================================
    print("== 8. 券记录分页（全品牌）")
    t1 = a("POST", "/marketing/coupon-template/save", {"code": "B1A", "name": "满 50 减 10", "couponType": "CASH",
                                                       "faceValue": 1000, "minSpend": 5000, "currency": "CNY",
                                                       "validDays": 7}, store=None)
    t2 = a("POST", "/marketing/coupon-template/save", {"code": "B1B", "name": "立减 5 元", "couponType": "CASH",
                                                       "faceValue": 500, "currency": "CNY", "validDays": 7}, store=None)
    c1 = a("POST", "/marketing/coupon/issue", {"templateId": t1["id"], "memberId": m1, "idempotencyKey": key()}, store=None)
    c2 = a("POST", "/marketing/coupon/issue", {"templateId": t1["id"], "memberId": m2, "idempotencyKey": key()}, store=None)
    c3 = a("POST", "/marketing/coupon/issue", {"templateId": t2["id"], "memberId": m1, "idempotencyKey": key()}, store=None)
    a("POST", "/marketing/coupon/revoke", {"id": c2["id"]}, store=None)
    tb1 = call("POST", "/marketing/coupon-template/save", boss_b, tb, None, {
        "code": "B1A", "name": "B 品牌券", "couponType": "CASH", "faceValue": 1000, "currency": "CNY", "validDays": 7})
    call("POST", "/marketing/coupon/issue", boss_b, tb, None, {"templateId": tb1["id"], "memberId": mb, "idempotencyKey": key()})

    def cpage(params, token=None, tenant=None, expect_code=0):
        q = "&".join(f"{k}={v}" for k, v in params.items())
        return call("GET", f"/marketing/coupon/page?pageNo=1&pageSize=20&{q}", token or boss, tenant or ta, None,
                    expect_code=expect_code)

    allc = cpage({})
    check("全品牌券记录：3 张（带模板名称、会员昵称）", allc["total"] == 3
          and {x["templateName"] for x in allc["list"]} == {"满 50 减 10", "立减 5 元"}
          and {x["memberNickname"] for x in allc["list"]} == {"王小明", "小明_VIP"}, str(allc))
    check("按模板筛", {str(x["id"]) for x in cpage({"templateId": t1["id"]})["list"]} == {str(c1["id"]), str(c2["id"])})
    check("按状态筛（已作废 / 未使用）", [str(x["id"]) for x in cpage({"status": "REVOKED"})["list"]] == [str(c2["id"])]
          and cpage({"status": "UNUSED"})["total"] == 2)
    check("按会员筛", {str(x["id"]) for x in cpage({"memberId": m1})["list"]} == {str(c1["id"]), str(c3["id"])})
    check("别的品牌看不到本品牌的券（用本品牌模板 / 会员编号也查不到）",
          cpage({}, token=boss_b, tenant=tb)["total"] == 1
          and cpage({"templateId": t1["id"]}, token=boss_b, tenant=tb)["total"] == 0
          and cpage({"memberId": m1}, token=boss_b, tenant=tb)["total"] == 0)
    cpage({"status": "BAD"}, expect_code=COUPON_STATUS_INVALID)
    check("非法状态被拒", True)
    cpage({}, token=clerk, expect_code=FORBIDDEN)
    check("没有营销权限的店员查券记录被拒（403）", True)

    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    try:
        main()
    except (AssertionError, urllib.error.URLError) as e:
        print(f"\n✗ {e}")
        sys.exit(1)
