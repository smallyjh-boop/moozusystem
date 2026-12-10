#!/usr/bin/env python3
"""
全链路自动化仿真（第 5 批 S 的主体，随各批合入逐步加场景）：

  多品牌、每店 30–50 间包房（开店时随机），用调试时钟把一个营业日（12:00 → 次日 02:00）按 15 分钟一档快进；
  每档各门店并发地：顾客到店开台（部分绑定会员）、加单、足疗房派钟 / 上钟 / 下钟、到时结账、
  现金或储值收款（部分请求故意用同一幂等键重放）。营业结束后全部结清，再检查全局不变量：

  1. 储值余额不为负，账户余额 = 流水最后一条的余额 = 流水增量之和
  2. 已结清账单：明细合计 = 应收 = 实收 = 成功收款合计；每笔收款幂等键唯一
  3. 同一包房占用时段不重叠；营业结束后没有占用中的包房、没有未关闭的会话
  4. 同一技师钟单时段不重叠；下钟的钟单都写了账单明细且金额一致
  5. 会员到店次数 = 该会员已结清账单数（每单只计一次）
  6. 每店每个营业日对账平衡
  7. 跨租户探测：B 品牌令牌读不到 A 品牌的会话 / 会员 / 门店；数据库应用角色不带租户上下文查不到任何账单

前提：服务已在 BASE_URL 启动且开启调试时钟；本机可 `su postgres` 执行 psql（只读核对）。
用法：BASE_URL=http://localhost:48080 PG_DB=moozu python3 -I backend/scripts/e2e/simulation_e2e.py
规模：SIM_BRANDS（默认 2）、SIM_STORES（每品牌门店数，默认 2）、SIM_SEED（随机种子）、SIM_TICK（分钟，默认 15）
"""
import concurrent.futures
import datetime
import json
import os
import random
import string
import subprocess
import sys
import threading
import urllib.error
import urllib.request
import uuid
from zoneinfo import ZoneInfo

BASE = os.environ.get("BASE_URL", "http://localhost:48080") + "/admin-api"
PG_DB = os.environ.get("PG_DB", "moozu")
BRANDS = int(os.environ.get("SIM_BRANDS", "2"))
STORES = int(os.environ.get("SIM_STORES", "2"))
TICK = int(os.environ.get("SIM_TICK", "15"))
SEED = int(os.environ.get("SIM_SEED", str(random.randrange(1 << 30))))
RNG = random.Random(SEED)
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []
SV_INSUFFICIENT = 1_101_003_001
STATS = {"open": 0, "member": 0, "item": 0, "clock": 0, "settle": 0, "pay_cash": 0, "pay_sv": 0, "replay": 0,
         "busy_reject": 0, "sv_insufficient": 0}
STAT_LOCK = threading.Lock()

STORE_MENUS = [900000, 900001, 900002, 900003, 900010, 900011, 900012, 900013, 900020, 900021, 900022, 900023,
               900030, 900031, 900032]
TRADE_MENUS = [900100, 900101, 900102, 900103, 900104, 900110, 900111, 900120, 900130, 900131, 900140, 900141,
               900142, 900143, 900144]
MEMBER_MENUS = [900400, 900401, 900402, 900403, 900404, 900405, 900406, 900407]
CLOCK_MENUS = [900300, 900301, 900302, 900310, 900311, 900320, 900321, 900322, 900323, 900324, 900330, 900340, 900341]


def stat(k, n=1):
    with STAT_LOCK:
        STATS[k] += n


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
    try:
        with urllib.request.urlopen(req, timeout=120) as resp:
            result = json.loads(resp.read())
    except urllib.error.HTTPError as e:
        return e.code, None, str(e)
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


def as_date(v):
    return "%04d-%02d-%02d" % tuple(v) if isinstance(v, list) else v


def psql(sql, role=None):
    """以超级用户（或指定角色经本机 trust/peer 无法用时用 SET ROLE）执行只读 SQL，返回行列表"""
    if role:
        sql = f"SET ROLE {role}; {sql}"
    out = subprocess.run(["su", "postgres", "-c", f"psql -d {PG_DB} -AtF '|' -v ON_ERROR_STOP=1"],
                         input=sql, capture_output=True, text=True, check=True).stdout
    return [line.split("|") for line in out.strip().splitlines() if line and line != "SET"]


def scalar(sql, role=None):
    rows = psql(sql, role)
    return rows[-1][0] if rows else None


class Store:
    """一家门店的仿真状态（只由一个线程在一档内操作）"""

    def __init__(self, brand, store_id, rooms, techs, item):
        self.brand = brand
        self.id = store_id
        self.free = {t: list(ids) for t, ids in rooms.items()}   # 房型 → 空闲包房
        self.techs_idle = list(techs)
        self.item = item
        self.live = []   # 进行中的会话：dict(session, room, type, end_at, member, clocks=[(order, tech, end_at)])
        self.closed = []

    def api(self, method, path, body=None, expect_code=0):
        return call(method, path, self.brand.boss, self.brand.tenant, self.id, body, expect_code)

    def api_raw(self, method, path, body=None):
        return raw(method, path, self.brand.boss, self.brand.tenant, self.id, body)


class Brand:
    def __init__(self, tag, tenant, boss):
        self.tag = tag
        self.tenant = tenant
        self.boss = boss
        self.stores = []
        self.members = []    # (member_id, sv_account_id or None)


def main():
    print(f"== 准备（种子 {SEED}，后缀 {SUFFIX}）：{BRANDS} 个品牌 × {STORES} 家门店，每店 30–50 间包房")
    platform = call("POST", "/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]

    def clock_advance(minutes):
        call("POST", f"/trade/debug/clock/advance?minutes={minutes}", platform, 1)

    call("POST", "/trade/debug/clock/reset", platform, 1)
    now_local = datetime.datetime.now(ZoneInfo("Asia/Shanghai"))
    start = now_local.replace(hour=12, minute=0, second=0, microsecond=0)
    if start <= now_local:
        start += datetime.timedelta(days=1)
    clock_advance(int((start - now_local).total_seconds() // 60) + 1)

    base_menus = call("GET", "/system/tenant-package/get?id=111", platform, 1)["menuIds"]
    package_id = call("POST", "/system/tenant-package/create", platform, 1, body={
        "name": f"仿真-{SUFFIX}", "status": 0,
        "menuIds": sorted(set(base_menus) | set(STORE_MENUS) | set(TRADE_MENUS) | set(MEMBER_MENUS) | set(CLOCK_MENUS))})

    brands = []
    for b in range(BRANDS):
        tag = chr(ord("A") + b)
        tenant = call("POST", "/system/tenant/create", platform, 1, body={
            "name": f"仿真品牌{tag}{SUFFIX}", "contactName": "老板", "contactMobile": "13800000088", "status": 0,
            "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 500,
            "username": f"sim{tag}{SUFFIX}", "password": "Boss@12345"})
        boss = call("POST", "/system/auth/login", tenant=tenant,
                    body={"username": f"sim{tag}{SUFFIX}", "password": "Boss@12345"})["accessToken"]
        brand = Brand(tag, tenant, boss)
        brands.append(brand)

        def bapi(method, path, body=None, store=None, expect_code=0):
            return call(method, path, boss, tenant, store, body, expect_code)

        bapi("POST", "/trade/rule/publish", {
            "ruleId": "room-sim", "version": 1, "effectiveFrom": "2026-01-01T00:00:00+08:00", "kind": "ROOM_PRICING",
            "currency": "CNY", "businessDayCutover": "06:00",
            "timeBands": [{"code": "DAY", "start": "06:00"}, {"code": "NIGHT", "start": "18:00"}],
            "calendar": {"weekendDays": ["SAT", "SUN"], "holidays": [], "makeupWorkdays": []},
            "priceTable": [{"roomType": "KTV_MEDIUM", "dayType": "*", "band": "DAY", "pricePerHour": 6800, "minCharge": 0},
                           {"roomType": "KTV_MEDIUM", "dayType": "*", "band": "NIGHT", "pricePerHour": 12800, "minCharge": 0},
                           {"roomType": "SPA", "dayType": "*", "band": "*", "pricePerHour": 3000, "minCharge": 0}],
            "expressions": {"freeMinutes": "0", "discountBps": "isMember ? 9000 : 10000"}})
        bapi("POST", "/trade/rule/publish", {
            "ruleId": "clock-sim", "version": 1, "effectiveFrom": "2026-01-01T00:00:00+08:00", "kind": "COMMISSION",
            "currency": "CNY", "levelTable": [{"level": "JUNIOR", "coefficientBps": 2500}],
            "expressions": {"commission": "itemPrice * coefficientBps / 10000 + (requested ? 1000 : 0)"}})
        item = bapi("POST", "/clock/item/save", {"code": "FOOT60", "name": "足疗 60 分钟", "category": "FOOT",
                                                  "durationMinutes": 60, "price": 16800, "currency": "CNY",
                                                  "commissionRuleId": "clock-sim"})
        entity = bapi("POST", "/store/legal-entity/save", {"name": f"仿真公司{tag}", "entityType": 1})
        tech_role = bapi("POST", "/system/role/create", {"name": "技师", "code": f"t{tag}{SUFFIX}", "sort": 2, "status": 0})
        bapi("POST", "/system/permission/assign-role-menu", {"roleId": tech_role, "menuIds": [900300, 900330]})

        for s in range(STORES):
            total = RNG.randint(30, 50)
            spa = total * 2 // 5
            code = f"{tag}{s + 1:02d}"
            store_id = bapi("POST", "/store/store/setup", {
                "legalEntityId": entity, "code": code, "name": f"仿真店{code}", "timezone": "Asia/Shanghai",
                "currency": "CNY", "floors": [
                    {"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": total - spa}]},
                    {"floorNo": 2, "roomGroups": [{"roomType": "SPA", "count": spa}]}]})
            bapi("PUT", "/store/store/update", {"id": store_id, "name": f"仿真店{code}", "roomPricingRuleId": "room-sim"})
            rooms = {}
            for r in bapi("GET", "/store/room/list", store=store_id):
                rooms.setdefault(r["roomType"], []).append(r["id"])
            techs = []
            for t in range(8):
                uid = bapi("POST", "/system/user/create", {"username": f"t{code}{t}{SUFFIX}".lower(),
                                                            "nickname": f"技师{t}", "password": "Tech@12345"})
                bapi("POST", "/system/permission/assign-user-role", {"userId": uid, "roleIds": [tech_role]})
                bapi("POST", "/store/staff/assign", {"storeId": store_id, "userId": uid, "staffRole": "TECHNICIAN"})
                tid = bapi("POST", "/clock/technician/save", {"userId": uid, "techNo": f"{code}{t}", "name": f"{t}号",
                                                             "level": "JUNIOR", "skillItemIds": [item["id"]]},
                           store=store_id)["technician"]["id"]
                bapi("POST", "/clock/rotation/work-status", {"technicianId": tid, "workStatus": "IDLE"}, store=store_id)
                techs.append(tid)
            brand.stores.append(Store(brand, store_id, rooms, techs, item))

        home = brand.stores[0].id
        for i in range(40):
            mobile = "137" + "".join(RNG.choices(string.digits, k=8))
            m = bapi("POST", "/member/open", {"mobile": mobile, "nickname": f"会员{i}"}, store=home)["member"]["id"]
            acc = None
            if i % 2 == 0:
                bapi("POST", "/trade/sv/recharge", {"memberId": m, "principal": RNG.choice([20000, 50000, 100000]),
                                                    "bonus": RNG.choice([0, 5000]), "idempotencyKey": key()}, store=home)
                acc = bapi("GET", f"/trade/sv/account?memberId={m}", store=home)["id"]
            brand.members.append((m, acc))

    all_stores = [s for b in brands for s in b.stores]
    room_total = sum(len(v) for s in all_stores for v in s.free.values())
    check(f"建好 {len(brands)} 个品牌、{len(all_stores)} 家门店、共 {room_total} 间包房、"
          f"{8 * len(all_stores)} 名技师、{40 * len(brands)} 名会员", room_total >= 30 * len(all_stores))

    # ---------------- 营业日仿真 ----------------
    sim_minute = [0]

    def settle(st, live):
        s = live["session"]
        for (order, tech, _) in live["clocks"]:
            st.api("POST", f"/clock/order/finish?orderId={order}")
            st.techs_idle.append(tech)
        live["clocks"] = []
        bill = st.api("POST", f"/trade/bill/start-settle?sessionId={s}")
        stat("settle")
        due = bill["amountDue"] - bill["paidAmount"]
        acc = live.get("sv")
        if due > 0 and acc and RNG.random() < 0.7:
            balance = st.api("GET", f"/trade/sv/account?memberId={live['member']}")
            avail = balance["principalBalance"] + balance["bonusBalance"]
            part = min(avail, due if RNG.random() < 0.5 else due // 2)
            if part > 0:
                k = key()
                body = {"billId": bill["id"], "method": "STORED_VALUE", "amount": part, "svAccountId": acc,
                        "idempotencyKey": k}
                code, first, msg = st.api_raw("POST", "/trade/bill/pay", body)
                if code == SV_INSUFFICIENT:
                    # 同一会员同时在别的门店扣了储值：前台查到的余额已过时，系统拒绝，改收现金
                    stat("sv_insufficient")
                else:
                    assert code == 0, f"储值收款失败 code={code} msg={msg}"
                    if RNG.random() < 0.3:
                        again = st.api("POST", "/trade/bill/pay", body)
                        assert str(again["id"]) == str(first["id"]), "储值收款重放返回了不同收款"
                        stat("replay")
                    stat("pay_sv")
                    due -= part
        if due > 0:
            k = key()
            body = {"billId": bill["id"], "method": "CASH", "amount": due, "idempotencyKey": k}
            if RNG.random() < 0.2:
                with concurrent.futures.ThreadPoolExecutor(4) as pool:
                    res = list(pool.map(lambda _: st.api_raw("POST", "/trade/bill/pay", body), range(4)))
                assert all(r[0] == 0 for r in res) and len({str(r[1]["id"]) for r in res}) == 1, f"并发重放异常 {res}"
                stat("replay", 3)
            else:
                st.api("POST", "/trade/bill/pay", body)
            stat("pay_cash")
        st.free[live["type"]].append(live["room"])
        st.closed.append(s)

    def run_store_tick(st, closing):
        now = sim_minute[0]
        # 1. 到时的钟下钟
        for live in st.live:
            remain = []
            for (order, tech, end_at) in live["clocks"]:
                if end_at <= now:
                    st.api("POST", f"/clock/order/finish?orderId={order}")
                    st.techs_idle.append(tech)
                else:
                    remain.append((order, tech, end_at))
            live["clocks"] = remain
        # 2. 到时或打烊：结账
        for live in [x for x in st.live if closing or x["end_at"] <= now]:
            settle(st, live)
            st.live.remove(live)
        if closing:
            return
        # 3. 消费中加单
        for live in st.live:
            if RNG.random() < 0.35:
                st.api("POST", "/trade/bill/add-item", {
                    "sessionId": live["session"], "itemType": "PRODUCT", "name": RNG.choice(["啤酒", "果盘", "小吃", "茶水"]),
                    "quantity": RNG.randint(1, 3), "unitPrice": RNG.choice([1500, 3800, 5800, 2800]),
                    "idempotencyKey": key()})
                stat("item")
        # 4. 到店：晚上客流多
        hour = (12 + now // 60) % 24
        rate = 0.10 if 12 <= hour < 18 else 0.22
        arrivals = sum(1 for _ in range(sum(len(v) for v in st.free.values()) + len(st.live)) if RNG.random() < rate / 4)
        for _ in range(arrivals):
            rtype = "SPA" if RNG.random() < 0.4 else "KTV_MEDIUM"
            if not st.free.get(rtype):
                stat("busy_reject")
                continue
            room = st.free[rtype].pop(RNG.randrange(len(st.free[rtype])))
            s = st.api("POST", "/trade/session/open", {"roomId": room, "guestCount": RNG.randint(1, 6),
                                                        "idempotencyKey": key()})
            stat("open")
            live = {"session": s, "room": room, "type": rtype, "end_at": now + RNG.choice([60, 90, 120, 180, 240]),
                    "clocks": [], "member": None, "sv": None}
            if RNG.random() < 0.4:
                m, acc = RNG.choice(st.brand.members)
                st.api("POST", "/trade/session/bind-member", {"sessionId": s, "memberId": m})
                live["member"], live["sv"] = m, acc
                stat("member")
            if rtype == "SPA":
                seats = [x["id"] for x in st.api("GET", f"/clock/session/seats?sessionId={s}")]
                for seat in seats[:RNG.randint(1, 2)]:
                    if not st.techs_idle:
                        break
                    tech = st.techs_idle.pop(0)
                    order = st.api("POST", "/clock/order/dispatch", {"sessionId": s, "seatId": seat,
                                                                      "itemId": st.item["id"], "technicianId": tech,
                                                                      "idempotencyKey": key()})
                    st.api("POST", f"/clock/order/start?orderId={order['id']}")
                    live["clocks"].append((order["id"], tech, now + 60))
                    live["end_at"] = max(live["end_at"], now + 60)
                    stat("clock")
            st.live.append(live)

    ticks = (14 * 60) // TICK
    print(f"== 营业日仿真：12:00 → 次日 02:00，每档 {TICK} 分钟，共 {ticks} 档，各门店并发")
    with concurrent.futures.ThreadPoolExecutor(len(all_stores)) as pool:
        for t in range(ticks + 1):
            closing = t == ticks
            list(pool.map(lambda st: run_store_tick(st, closing), all_stores))
            if not closing:
                clock_advance(TICK)
                sim_minute[0] += TICK
            if t % 8 == 0:
                print(f"   {12 + sim_minute[0] // 60:02d}:{sim_minute[0] % 60:02d} 在店 {sum(len(s.live) for s in all_stores)} 桌，"
                      f"累计开台 {STATS['open']}")
    print("   统计：" + "，".join(f"{k}={v}" for k, v in STATS.items()))
    check("仿真跑完一个营业日且有足够业务量", STATS["open"] >= 20 * len(all_stores) and STATS["clock"] > 0
          and STATS["pay_sv"] > 0, str(STATS))

    # ---------------- 全局不变量 ----------------
    tenants = ",".join(str(b.tenant) for b in brands)
    print("== 不变量核对（直接查库）")
    check("1. 储值余额不为负", scalar(f"SELECT count(*) FROM moozu_sv_account WHERE tenant_id IN ({tenants}) "
                               f"AND (principal_balance < 0 OR bonus_balance < 0)") == "0")
    bad = psql(f"""SELECT a.id FROM moozu_sv_account a
        LEFT JOIN LATERAL (SELECT sum(principal_delta) p, sum(bonus_delta) b FROM moozu_sv_ledger l
                           WHERE l.tenant_id = a.tenant_id AND l.account_id = a.id AND l.deleted = 0) s ON true
        LEFT JOIN LATERAL (SELECT principal_after, bonus_after FROM moozu_sv_ledger l
                           WHERE l.tenant_id = a.tenant_id AND l.account_id = a.id AND l.deleted = 0
                           ORDER BY created_at_utc DESC, id DESC LIMIT 1) last ON true
        WHERE a.tenant_id IN ({tenants}) AND a.deleted = 0
          AND (a.principal_balance <> coalesce(s.p, 0) OR a.bonus_balance <> coalesce(s.b, 0)
               OR a.principal_balance <> last.principal_after OR a.bonus_balance <> last.bonus_after)""")
    check("1b. 储值账户余额 = 流水增量之和 = 最后一条流水余额", not bad, str(bad[:5]))
    bad = psql(f"""SELECT b.id, b.amount_due, b.paid_amount,
          (SELECT coalesce(sum(amount),0) FROM moozu_bill_item i WHERE i.tenant_id=b.tenant_id AND i.bill_id=b.id AND i.deleted=0),
          (SELECT coalesce(sum(amount),0) FROM moozu_bill_payment p WHERE p.tenant_id=b.tenant_id AND p.bill_id=b.id
             AND p.status='SUCCESS' AND p.deleted=0)
        FROM moozu_bill b WHERE b.tenant_id IN ({tenants}) AND b.status='PAID' AND b.deleted=0""")
    bad = [r for r in bad if not (r[1] == r[2] == r[3] == r[4])]
    paid = int(scalar(f"SELECT count(*) FROM moozu_bill WHERE tenant_id IN ({tenants}) AND status='PAID'"))
    check(f"2. {paid} 张已结清账单：明细合计 = 应收 = 实收 = 成功收款合计", paid > 0 and not bad, str(bad[:5]))
    check("2b. 收款幂等键无重复", scalar(f"SELECT count(*) FROM (SELECT tenant_id, idempotency_key FROM moozu_bill_payment "
                                  f"WHERE tenant_id IN ({tenants}) GROUP BY 1,2 HAVING count(*)>1) x") == "0")
    overlap = scalar(f"""SELECT count(*) FROM moozu_room_occupancy a JOIN moozu_room_occupancy b
        ON a.tenant_id=b.tenant_id AND a.room_id=b.room_id AND a.id<b.id AND a.deleted=0 AND b.deleted=0
        AND tsrange(a.start_at_utc, coalesce(a.end_at_utc,'infinity')) && tsrange(b.start_at_utc, coalesce(b.end_at_utc,'infinity'))
        WHERE a.tenant_id IN ({tenants})""")
    check("3. 同一包房占用时段不重叠", overlap == "0", overlap)
    check("3b. 营业结束：没有占用中的包房、没有未关闭的会话",
          scalar(f"SELECT count(*) FROM moozu_room_occupancy WHERE tenant_id IN ({tenants}) AND active_room_id IS NOT NULL") == "0"
          and scalar(f"SELECT count(*) FROM moozu_room_session WHERE tenant_id IN ({tenants}) AND status NOT IN ('CLOSED','CANCELLED','MERGED')") == "0")
    overlap = scalar(f"""SELECT count(*) FROM moozu_clock_order a JOIN moozu_clock_order b
        ON a.tenant_id=b.tenant_id AND a.technician_id=b.technician_id AND a.id<b.id
        AND a.status<>'CANCELLED' AND b.status<>'CANCELLED' AND a.deleted=0 AND b.deleted=0
        AND tsrange(a.slot_start_utc, coalesce(a.slot_end_utc,'infinity')) && tsrange(b.slot_start_utc, coalesce(b.slot_end_utc,'infinity'))
        WHERE a.tenant_id IN ({tenants})""")
    check("4. 同一技师钟单时段不重叠", overlap == "0", overlap)
    bad = psql(f"""SELECT o.id FROM moozu_clock_order o LEFT JOIN moozu_bill_item i
          ON i.tenant_id=o.tenant_id AND i.id=o.bill_item_id
        WHERE o.tenant_id IN ({tenants}) AND o.status='FINISHED' AND (i.id IS NULL OR i.amount <> o.bill_amount)""")
    finished = scalar(f"SELECT count(*) FROM moozu_clock_order WHERE tenant_id IN ({tenants}) AND status='FINISHED'")
    check(f"4b. {finished} 个已下钟钟单都写了账单明细且金额一致", int(finished) > 0 and not bad, str(bad[:5]))
    bad = psql(f"""SELECT m.id, m.visit_count, (SELECT count(*) FROM moozu_bill b JOIN moozu_room_session s
             ON s.tenant_id=b.tenant_id AND s.id=b.session_id
           WHERE b.tenant_id=m.tenant_id AND b.status='PAID' AND s.member_id=m.id)
        FROM moozu_member m WHERE m.tenant_id IN ({tenants}) AND m.deleted=0""")
    bad = [r for r in bad if r[1] != r[2]]
    check("5. 会员到店次数 = 该会员已结清账单数", not bad, str(bad[:5]))

    print("== 对账（接口）")
    for st in all_stores:
        dates = {as_date(d[0]) for d in psql(f"SELECT DISTINCT business_date FROM moozu_bill WHERE tenant_id={st.brand.tenant} "
                                             f"AND store_id={st.id}")}
        for bd in sorted(dates):
            report = st.api("GET", f"/trade/reconcile/daily?businessDate={bd}")
            check(f"6. 门店 {st.id} 营业日 {bd} 对账平衡", report["balanced"] and not report["mismatches"],
                  str(report["mismatches"])[:300])

    print("== 跨租户探测")
    a, b = brands[0], brands[-1]
    if a is not b:
        sa = a.stores[0]
        victim_session = sa.closed[0]
        code, data, _ = raw("GET", f"/trade/session/get?id={victim_session}", b.boss, b.tenant, b.stores[0].id)
        check("7. B 品牌令牌读不到 A 品牌的会话", code != 0 or data is None, f"code={code}")
        code, data, _ = raw("GET", f"/member/get?id={a.members[0][0]}", b.boss, b.tenant)
        check("7b. B 品牌令牌读不到 A 品牌的会员", code != 0 or data is None, f"code={code}")
        code, data, _ = raw("GET", "/store/room/list", b.boss, b.tenant, sa.id)
        check("7c. B 品牌令牌带 A 品牌门店编号被拒", code != 0, f"code={code}")
        code, data, _ = raw("GET", f"/trade/session/get?id={victim_session}", b.boss, a.tenant, sa.id)
        check("7d. B 品牌令牌冒充 A 品牌租户头被拒", code != 0, f"code={code}")
    check("7e. 应用角色不带租户上下文查不到任何账单（行级安全）", scalar("SELECT count(*) FROM moozu_bill", role="moozu_app") == "0")
    one = brands[0].tenant
    n_rls = scalar(f"SET app.tenant_id = '{one}'; SELECT count(DISTINCT tenant_id) FROM moozu_bill", role="moozu_app")
    check("7f. 应用角色设了 A 品牌租户只看得到 A 品牌的账单", n_rls == "1", n_rls)

    call("POST", "/trade/debug/clock/reset", platform, 1)
    print(f"\n全部通过：{len(PASSED)} 项（种子 {SEED}）")


if __name__ == "__main__":
    try:
        main()
    except (AssertionError, urllib.error.URLError, subprocess.CalledProcessError) as e:
        print(f"\n✗ {e}（种子 {SEED}）")
        sys.exit(1)
