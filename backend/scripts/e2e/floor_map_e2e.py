#!/usr/bin/env python3
"""
楼层地图 + 房态聚合 端到端验收：
  1. 开店向导生成方格地图草稿（按楼层与包房排布，首层有前台）；已有草稿不覆盖时报错
  2. 编辑草稿（移动包房、加员工通道、写员工备注、改文字指引），修订号乐观锁
  3. 发布校验：不存在的包房 / 其他门店的包房 / 其他楼层的包房 / 同一包房重复 → 拒绝，且不产生版本
  4. 发布：版本号 +1；员工版与顾客版差异（顾客版无员工通道、员工备注、房型、客位数，不含任何包房状态）；定位码写进两版
  5. 扫定位码返回顾客版地图；别的门店看不到本店地图
  6. 房态聚合：空闲 / 维修停用 / K歌中 / 足疗中 / K歌+足疗；会话编号、开台时长、应收预估随加单和时间变化；
     超时未结、结账中、结账超时、并房叠加标记；结账收款后回到空闲；误开台取消后回到空闲

前提：服务已在 BASE_URL 启动，且开启了调试时钟（moozu.debug.clock-enabled=true，application-local 默认开启）。
用法：BASE_URL=http://localhost:48087 python3 -I backend/scripts/e2e/floor_map_e2e.py
"""
import copy
import json
import subprocess
import os
import random
import string
import urllib.request
import uuid

BASE = os.environ.get("BASE_URL", "http://localhost:48080") + "/admin-api"
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []

FLOOR_MAP_ROOM_INVALID = 1_100_007_002
FLOOR_MAP_ROOM_DUPLICATE = 1_100_007_003
FLOOR_MAP_ROOM_FLOOR_MISMATCH = 1_100_007_004
FLOOR_MAP_DRAFT_EXISTS = 1_100_007_005
FLOOR_MAP_NOT_PUBLISHED = 1_100_007_007
FLOOR_MAP_DRAFT_STALE = 1_100_007_008
FLOOR_NOT_EXISTS = 1_100_002_000
OVERTIME = "store.roomStatus.overtimeMinutes"
SETTLE_STALE = "store.roomStatus.settleStaleMinutes"

STORE_MENUS = [900000, 900001, 900002, 900003, 900010, 900011, 900012, 900013, 900020, 900021, 900022, 900023,
               900030, 900031, 900032, 900140, 900141, 900142]
TRADE_MENUS = [900100, 900101, 900102, 900103, 900104, 900110, 900111, 900120, 900143, 900144]
MAP_MENUS = [900600, 900601, 900610, 900620, 900621, 900622]
# B1 楼层增删（C1 用例：删除楼层时清理地图）
B1_MENUS = list(range(901650, 901658)) + [901660]


PG_DB = os.environ.get("FLOOR_MAP_E2E_DB")  # 设了才核对库里的行（需本机 su postgres）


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
    print(f"== 准备：开通品牌、建两家门店（后缀 {SUFFIX}）")
    platform = call("POST", "/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]
    base_menus = call("GET", "/system/tenant-package/get?id=111", platform, 1)["menuIds"]
    package_id = call("POST", "/system/tenant-package/create", platform, 1, body={
        "name": f"地图-{SUFFIX}", "status": 0,
        "menuIds": sorted(set(base_menus) | set(STORE_MENUS) | set(TRADE_MENUS) | set(MAP_MENUS) | set(B1_MENUS))})
    tenant = call("POST", "/system/tenant/create", platform, 1, body={
        "name": f"地图测试{SUFFIX}", "contactName": "老板", "contactMobile": "13800000003", "status": 0,
        "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
        "username": f"boss{SUFFIX}", "password": "Boss@12345"})
    boss = call("POST", "/system/auth/login", tenant=tenant,
                body={"username": f"boss{SUFFIX}", "password": "Boss@12345"})["accessToken"]
    entity = call("POST", "/store/legal-entity/save", boss, tenant, body={"name": "地图测试公司", "entityType": 1})
    store = call("POST", "/store/store/setup", boss, tenant, body={
        "legalEntityId": entity, "code": "M01", "name": "地图测试店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [
            {"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 3}, {"roomType": "SPA", "count": 1}]},
            {"floorNo": 3, "roomGroups": [{"roomType": "KTV_VIP", "count": 2}, {"roomType": "KTV_SPA", "count": 2}]}]})
    store2 = call("POST", "/store/store/setup", boss, tenant, body={
        "legalEntityId": entity, "code": "M02", "name": "地图测试二店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_SMALL", "count": 1}]}]})

    def as_(method, path, body=None, expect_code=0, store_id=store):
        return call(method, path, boss, tenant, store_id, body, expect_code)

    def clock_advance(minutes):
        call("POST", f"/trade/debug/clock/advance?minutes={minutes}", platform, 1)

    clock_reset = lambda: call("POST", "/trade/debug/clock/reset", platform, 1)
    clock_reset()

    floors = {f["floorNo"]: f for f in as_("GET", "/store/room/floor-list")}
    rooms = as_("GET", "/store/room/list")
    by_no = {r["roomNo"]: r for r in rooms}
    f1, f3 = str(floors[1]["id"]), str(floors[3]["id"])
    other_store_room = str(as_("GET", "/store/room/list", store_id=store2)[0]["id"])

    print("== 1. 方格草稿")
    summary = {s["floorNo"]: s for s in as_("GET", "/store/floor-map/floor-list")}
    check("两层都没有草稿和发布", not summary[1]["hasDraft"] and summary[3]["publishedVersion"] is None)
    generated = as_("POST", "/store/floor-map/generate-draft", {})
    check("生成两层草稿", sorted(map(str, generated)) == sorted([f1, f3]), str(generated))
    draft3 = as_("GET", f"/store/floor-map/draft?floorId={f3}")
    room_els = [e for e in draft3["elements"] if e["type"] == "ROOM"]
    check("3F 草稿有 4 个包房元素且都关联本层包房",
          sorted(str(e["roomId"]) for e in room_els) == sorted(str(r["id"]) for r in rooms if str(r["floorId"]) == f3))
    check("每间包房都有文字指引草稿", all(e.get("guide") for e in room_els), str([e.get("guide") for e in room_els]))
    types1 = {e["type"] for e in as_("GET", f"/store/floor-map/draft?floorId={f1}")["elements"]}
    check("首层有前台、电梯、楼梯、走廊", {"FRONT_DESK", "ELEVATOR", "STAIRS", "CORRIDOR"} <= types1, str(types1))
    check("3F 没有前台", "FRONT_DESK" not in {e["type"] for e in draft3["elements"]})
    as_("POST", "/store/floor-map/generate-draft", {"floorId": f3}, expect_code=FLOOR_MAP_DRAFT_EXISTS)
    check("已有草稿不覆盖时拒绝", True)
    check("草稿修订号从 1 开始", draft3["revision"] == 1 and draft3["version"] == 0)

    print("== 2. 编辑草稿 + 乐观锁")
    elements = copy.deepcopy(draft3["elements"])
    target = next(e for e in elements if e["type"] == "ROOM")
    target_room_no = target["label"]
    target["x"] += 10
    target["staffNote"] = "麦克风电池在吧台"
    target["guide"] = "出 3 楼电梯右转第 1 间"
    elements.append({"id": "staff-passage", "type": "CORRIDOR", "shape": "RECT", "x": 5, "y": 5, "width": 20,
                     "height": 200, "label": "员工通道", "staffOnly": True})
    elements.append({"id": "bar-1", "type": "BAR", "shape": "POLYGON", "x": 30, "y": 30,
                     "points": [0, 0, 40, 0, 40, 20, 0, 20], "label": "吧台"})

    def save(els, revision):
        return as_("PUT", "/store/floor-map/save-draft", {
            "floorId": f3, "revision": revision, "canvasWidth": draft3["canvasWidth"],
            "canvasHeight": draft3["canvasHeight"], "elements": els})

    rev = save(elements, 1)
    check("保存后修订号 +1", rev == 2)
    code, _, _ = raw("PUT", "/store/floor-map/save-draft", boss, tenant, store, {
        "floorId": f3, "revision": 1, "canvasWidth": draft3["canvasWidth"], "canvasHeight": draft3["canvasHeight"],
        "elements": elements})
    check("旧修订号保存被拒（乐观锁）", code == FLOOR_MAP_DRAFT_STALE, str(code))
    code, _, _ = raw("PUT", "/store/floor-map/save-draft", boss, tenant, store2, {
        "floorId": f3, "canvasWidth": 800, "canvasHeight": 600, "elements": []})
    check("其他门店不能写本店楼层的草稿", code == FLOOR_NOT_EXISTS, str(code))
    saved = as_("GET", f"/store/floor-map/draft?floorId={f3}")
    moved = next(e for e in saved["elements"] if e["id"] == target["id"])
    check("草稿保存了移动、备注、指引", moved["x"] == target["x"] and moved["staffNote"] == "麦克风电池在吧台"
          and moved["guide"] == "出 3 楼电梯右转第 1 间")

    print("== 3. 发布校验")
    rev = saved["revision"]

    def try_publish(mutate, expect, name):
        nonlocal rev
        bad = copy.deepcopy(saved["elements"])
        mutate(bad)
        rev = save(bad, rev)
        code, _, msg = raw("POST", f"/store/floor-map/publish?floorId={f3}", boss, tenant, store)
        check(name, code == expect, f"code={code} msg={msg}")

    first_room = lambda els: next(e for e in els if e["id"] == target["id"])
    try_publish(lambda els: first_room(els).update(roomId="123456789012345678"), FLOOR_MAP_ROOM_INVALID,
                "不存在的包房被拒")
    try_publish(lambda els: first_room(els).update(roomId=other_store_room), FLOOR_MAP_ROOM_INVALID,
                "其他门店的包房被拒")
    try_publish(lambda els: first_room(els).update(roomId=str(by_no["V101"]["id"])), FLOOR_MAP_ROOM_FLOOR_MISMATCH,
                "其他楼层的包房被拒")
    other3 = next(e for e in saved["elements"] if e["type"] == "ROOM" and e["id"] != target["id"])
    try_publish(lambda els: first_room(els).update(roomId=other3["roomId"]), FLOOR_MAP_ROOM_DUPLICATE,
                "同一包房重复出现被拒")
    code, _, _ = raw("GET", f"/store/floor-map/published?floorId={f3}", boss, tenant, store)
    check("校验失败不产生发布版本", code == FLOOR_MAP_NOT_PUBLISHED, str(code))
    rev = save(saved["elements"], rev)

    print("== 4. 发布、员工版与顾客版")
    as_("POST", "/store/floor-map/locator/save", {"code": f"L3-{SUFFIX}", "name": "3F 电梯口", "floorId": f3,
                                                  "x": 60, "y": 60, "headingDeg": 90})
    pub = as_("POST", f"/store/floor-map/publish?floorId={f3}")
    check("发布版本号为 1、无提示", pub["version"] == 1 and pub["warnings"] == [], str(pub))
    staff = as_("GET", f"/store/floor-map/published?floorId={f3}&audience=STAFF")
    customer = as_("GET", f"/store/floor-map/published?floorId={f3}&audience=CUSTOMER")
    check("两版版本号、画布一致", staff["version"] == customer["version"] == 1 and staff["canvas"] == customer["canvas"])
    check("员工版有员工通道、顾客版没有",
          any(e["id"] == "staff-passage" for e in staff["elements"])
          and not any(e["id"] == "staff-passage" for e in customer["elements"]))
    s_room = next(e for e in staff["elements"] if e["id"] == target["id"])
    c_room = next(e for e in customer["elements"] if e["id"] == target["id"])
    check("员工版有员工备注、房型、客位数", s_room.get("staffNote") == "麦克风电池在吧台" and s_room.get("roomType")
          and s_room.get("seatCount") is not None)
    check("顾客版无员工备注、房型、客位数", "staffNote" not in c_room and "roomType" not in c_room and "seatCount" not in c_room)
    check("两版都有包房号与文字指引", c_room["roomNo"] == target_room_no and c_room["guide"] == "出 3 楼电梯右转第 1 间"
          and s_room["guide"] == c_room["guide"])
    flat = json.dumps(customer, ensure_ascii=False)
    check("顾客版不含任何包房状态字段", "status" not in flat.lower() and "session" not in flat.lower())
    check("两版都带定位码", [l["code"] for l in staff["locators"]] == [l["code"] for l in customer["locators"]]
          == [f"L3-{SUFFIX}"])
    check("多边形元素保留顶点", next(e for e in customer["elements"] if e["id"] == "bar-1")["points"] == [0, 0, 40, 0, 40, 20, 0, 20])
    pub2 = as_("POST", f"/store/floor-map/publish?floorId={f3}")
    check("再次发布版本号 +1", pub2["version"] == 2)
    summary = {s["floorNo"]: s for s in as_("GET", "/store/floor-map/floor-list")}
    check("楼层概况：3F 已发布 v2、草稿基于 v2；1F 未发布",
          summary[3]["publishedVersion"] == 2 and summary[3]["draftBaseVersion"] == 2 and summary[1]["publishedVersion"] is None)
    pub1 = as_("POST", f"/store/floor-map/publish?floorId={f1}")
    check("1F 发布 v1", pub1["version"] == 1)
    check("已发布列表两层", len(as_("GET", "/store/floor-map/published-list?audience=STAFF")) == 2)

    print("== 5. 定位码与门店隔离")
    resolved = as_("GET", f"/store/floor-map/locator/resolve?code=L3-{SUFFIX}")
    check("扫码返回顾客版地图 v2 + 朝向", resolved["map"]["audience"] == "CUSTOMER" and resolved["map"]["version"] == 2
          and resolved["locator"]["headingDeg"] == 90)
    code, _, _ = raw("GET", f"/store/floor-map/published?floorId={f3}", boss, tenant, store2)
    check("其他门店取不到本店地图", code == FLOOR_MAP_NOT_PUBLISHED, str(code))
    check("其他门店的已发布列表为空", as_("GET", "/store/floor-map/published-list", store_id=store2) == [])

    print("== 6. 房态聚合")

    def status():
        data = as_("GET", "/store/room-status/list")
        return data, {r["roomNo"]: r for r in data["rooms"]}

    data, st = status()
    check("返回本店全部 8 间包房", len(data["rooms"]) == 8 and set(st) == set(by_no))
    check("初始全部空闲", data["summary"]["IDLE"] == 8 and all(r["baseStatus"] == "IDLE" for r in st.values()))
    check("带楼层号与默认阈值", st["V101"]["floorNo"] == 1 and data["overtimeMinutes"] == 360 and data["settleStaleMinutes"] == 15)

    v103 = by_no["V103"]
    as_("PUT", "/store/room/update", {**{k: v103[k] for k in ("id", "floorId", "roomNo", "name", "roomType", "seatCount", "sort")},
                                      "status": 1})
    data, st = status()
    check("维修停用", st["V103"]["baseStatus"] == "MAINTENANCE" and data["summary"]["MAINTENANCE"] == 1)

    # 1F：V101、V102、V103 为 K歌中包，V104 为足疗；3F：V301、V302 豪华包，V303、V304 为 K歌+足疗
    s101 = as_("POST", "/trade/session/open", {"roomId": by_no["V101"]["id"], "guestCount": 4, "idempotencyKey": key()})
    s104 = as_("POST", "/trade/session/open", {"roomId": by_no["V104"]["id"], "guestCount": 2, "idempotencyKey": key()})
    s303 = as_("POST", "/trade/session/open", {"roomId": by_no["V303"]["id"], "guestCount": 2, "idempotencyKey": key()})
    data, st = status()
    check("开台后 K歌中 / 足疗中 / K歌+足疗", st["V101"]["baseStatus"] == "KTV" and st["V104"]["baseStatus"] == "SPA"
          and st["V303"]["baseStatus"] == "KTV_SPA", str({k: st[k]["baseStatus"] for k in ("V101", "V104", "V303")}))
    check("会话编号、人数、开台时长", str(st["V101"]["sessionId"]) == str(s101) and st["V101"]["guestCount"] == 4
          and st["V101"]["openMinutes"] == 0 and st["V101"]["sessionStatus"] == "OPEN")
    check("统计：空闲 4、使用中 3", data["summary"]["IDLE"] == 4 and data["summary"]["KTV"] == 1
          and data["summary"]["SPA"] == 1 and data["summary"]["KTV_SPA"] == 1, str(data["summary"]))
    due0 = st["V101"]["estimatedDue"]
    as_("POST", "/trade/bill/add-item", {"sessionId": s101, "itemType": "PRODUCT", "name": "啤酒", "quantity": 2,
                                         "unitPrice": 2500, "idempotencyKey": key()})
    _, st = status()
    check("加单后应收预估 +5000", st["V101"]["estimatedDue"] == due0 + 5000, f"{due0} → {st['V101']['estimatedDue']}")
    clock_advance(60)
    _, st = status()
    check("1 小时后开台时长 60 分钟、应收预估含房费", st["V101"]["openMinutes"] == 60
          and st["V101"]["estimatedDue"] > due0 + 5000, str(st["V101"]))
    check("未到超时阈值无叠加标记", st["V101"]["overlays"] == [])
    as_("POST", "/store/config/set", {"key": OVERTIME, "level": "STORE", "value": "30"})
    data, st = status()
    check("门店把超时阈值调到 30 分钟后叠加 超时未结", data["overtimeMinutes"] == 30
          and st["V101"]["overlays"] == ["OVERTIME"] and st["V104"]["overlays"] == ["OVERTIME"])

    # 并房：V302 并入 V301
    s301 = as_("POST", "/trade/session/open", {"roomId": by_no["V301"]["id"], "guestCount": 3, "idempotencyKey": key()})
    s302 = as_("POST", "/trade/session/open", {"roomId": by_no["V302"]["id"], "guestCount": 3, "idempotencyKey": key()})
    as_("POST", "/trade/session/merge", {"targetSessionId": s301, "sourceSessionId": s302})
    _, st = status()
    check("并房：被并入的包房仍占用、标记并房、结账会话为目标会话",
          st["V302"]["baseStatus"] == "KTV" and "MERGED" in st["V302"]["overlays"]
          and str(st["V302"]["sessionId"]) == str(s301) and str(st["V302"]["occupyingSessionId"]) == str(s302))

    # 结账中 → 结账超时 → 取消结账 → 再结账收款
    bill = as_("POST", f"/trade/bill/start-settle?sessionId={s101}")
    _, st = status()
    check("结账中：叠加标记、应收为冻结金额", st["V101"]["overlays"] == ["SETTLING"]
          and st["V101"]["sessionStatus"] == "SETTLING" and st["V101"]["estimatedDue"] == bill["amountDue"])
    clock_advance(20)
    _, st = status()
    check("结账超过 15 分钟未收齐：结账超时", st["V101"]["overlays"] == ["SETTLING", "SETTLE_STALE"])
    as_("POST", f"/trade/bill/cancel-settle?billId={bill['id']}")
    _, st = status()
    check("取消结账后回到消费中", st["V101"]["sessionStatus"] == "OPEN" and "SETTLING" not in st["V101"]["overlays"])
    bill = as_("POST", f"/trade/bill/start-settle?sessionId={s101}")
    as_("POST", "/trade/bill/pay", {"billId": bill["id"], "method": "CASH", "amount": bill["amountDue"] - 1000,
                                    "idempotencyKey": key()})
    _, st = status()
    check("部分收款后仍占用、已收金额更新", st["V101"]["baseStatus"] == "KTV"
          and st["V101"]["paidAmount"] == bill["amountDue"] - 1000)
    as_("POST", "/trade/bill/pay", {"billId": bill["id"], "method": "CASH", "amount": 1000, "idempotencyKey": key()})
    data, st = status()
    check("结清后回到空闲、无会话信息", st["V101"]["baseStatus"] == "IDLE" and st["V101"].get("sessionId") is None
          and st["V101"]["overlays"] == [])

    # 并房结账：两间都释放
    bill301 = as_("POST", f"/trade/bill/start-settle?sessionId={s301}")
    as_("POST", "/trade/bill/pay", {"billId": bill301["id"], "method": "CASH", "amount": bill301["amountDue"],
                                    "idempotencyKey": key()})
    _, st = status()
    check("并房结清后两间包房都空闲", st["V301"]["baseStatus"] == "IDLE" and st["V302"]["baseStatus"] == "IDLE")

    # 误开台取消
    clock_reset()
    s102 = as_("POST", "/trade/session/open", {"roomId": by_no["V102"]["id"], "guestCount": 1, "idempotencyKey": key()})
    _, st = status()
    check("误开台：开台后占用", st["V102"]["baseStatus"] == "KTV" and str(st["V102"]["sessionId"]) == str(s102))
    as_("POST", "/trade/session/cancel", {"sessionId": s102, "idempotencyKey": key()})
    data, st = status()
    check("误开台取消后回到空闲", st["V102"]["baseStatus"] == "IDLE")
    check("最终统计：空闲 5、维修 1、足疗 1、K歌+足疗 1", data["summary"]["IDLE"] == 5 and data["summary"]["MAINTENANCE"] == 1
          and data["summary"]["SPA"] == 1 and data["summary"]["KTV_SPA"] == 1, str(data["summary"]))
    data2 = as_("GET", "/store/room-status/list", store_id=store2)
    check("其他门店房态只有自己的 1 间", len(data2["rooms"]) == 1 and data2["rooms"][0]["baseStatus"] == "IDLE")
    code, _, _ = raw("GET", "/store/room-status/list", boss, tenant, None)
    check("房态接口必须带 store-id", code != 0, str(code))

    print("== 7. 删除楼层清理地图（C1）")
    f9 = str(as_("POST", "/store/room/floor-create", {"floorNo": 9, "name": "9F 天台"}))
    as_("PUT", "/store/floor-map/save-draft", {"floorId": f9, "canvasWidth": 400, "canvasHeight": 300, "elements": [
        {"id": "lm-1", "type": "LANDMARK", "shape": "RECT", "x": 10, "y": 10, "width": 30, "height": 30, "label": "天台花园"}]})
    as_("POST", "/store/floor-map/locator/save", {"code": f"L9-{SUFFIX}", "name": "9F 电梯口", "floorId": f9,
                                                  "x": 20, "y": 20, "headingDeg": 0})
    pub9 = as_("POST", f"/store/floor-map/publish?floorId={f9}")
    check("C1：空楼层也能发布地图", pub9["version"] == 1, str(pub9))
    check("C1：删除前已发布列表含 9F", len(as_("GET", "/store/floor-map/published-list?audience=CUSTOMER")) == 3)
    as_("DELETE", f"/store/room/floor-delete?id={f9}")
    code, _, _ = raw("GET", f"/store/floor-map/published?floorId={f9}&audience=CUSTOMER", boss, tenant, store)
    check("C1：删除楼层后已发布地图不再对外提供", code == FLOOR_MAP_NOT_PUBLISHED, str(code))
    check("C1：已发布列表回到 2 层", len(as_("GET", "/store/floor-map/published-list?audience=CUSTOMER")) == 2)
    check("C1：楼层地图概览里没有 9F", all(x["floorNo"] != 9 for x in as_("GET", "/store/floor-map/floor-list")))
    code, _, _ = raw("GET", f"/store/floor-map/locator/resolve?code=L9-{SUFFIX}", boss, tenant, store)
    check("C1：该楼层定位码失效", code != 0, str(code))
    code, _, _ = raw("PUT", "/store/floor-map/save-draft", boss, tenant, store, {
        "floorId": f9, "canvasWidth": 400, "canvasHeight": 300, "elements": []})
    check("C1：已删除楼层不能再写草稿", code == FLOOR_NOT_EXISTS, str(code))
    if PG_DB:
        rows = subprocess.run(["su", "postgres", "-c", "psql -d " + PG_DB + " -tAc \"SELECT status || ':' || deleted || ':' || "
                               "(retired_at_utc IS NOT NULL) FROM moozu_floor_map WHERE floor_id = " + f9 + " ORDER BY status\""],
                              capture_output=True, text=True, check=True).stdout.split()
        check("C1：库里草稿已逻辑删除、已发布版本保留并标记失效", rows == ["DRAFT:1:false", "PUBLISHED:0:true"], str(rows))

    clock_reset()
    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    main()
