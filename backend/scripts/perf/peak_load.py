#!/usr/bin/env python3
"""
容量压测：模拟 K歌沐足融合店晚高峰（只用 Python 标准库：多进程 + 线程，HTTP 长连接）。

两个子命令：
  setup  造数据：PERF_BRANDS 个品牌 × PERF_STORES 家门店 × PERF_ROOMS 间包房（默认 20 × 5 × 40，K歌 : 足疗 = 3 : 2），
         每店 PERF_TECHS 名技师（默认 4，会登录技师端轮询）、每品牌 30 名会员（一半有储值）、点单菜单、模拟支付子商户、
         K歌包房绑定模拟曲库。结果写进状态文件（--state），run 子命令读它。
  run    晚高峰负载，按阶段逐步放开门店（--stages 0.25,0.5,0.75,1 表示每阶段活跃门店占比），总时长 --minutes。
         每家活跃门店两个线程：
           - 前台操作线程（闭环，平均思考 PERF_THINK 秒）：开台（K歌房顾客扫码进房、部分绑定会员；足疗房派钟 + 上钟）、
             加单、顾客扫码点单、员工代点单、到时结账（下钟 → 开始结账 → 储值 / 模拟微信主扫回调 / 模拟支付宝付款码 / 现金
             多方式收款 → 核对已结清）；占用率目标 PERF_OCCUPANCY（默认 0.55），每单停留 PERF_HOLD_MIN–PERF_HOLD_MAX 秒（压缩时间）。
           - 轮询线程（开环，按间隔调度）：前台房态（PERF_FRONT_DESKS 台 × 每 8 秒）、钟房看板（每 10 秒）、
             技师端"我的钟"（每人每 5 秒）、顾客端点歌队列（在点歌页的手机每 3 秒）、顾客包房首页 / 我的账单（每人每 30 秒）、
             顾客点歌（每人每 45 秒）。
         结束后把所有未结的单结掉（drain，单独统计），输出各接口 P50 / P95 / P99、吞吐、错误率（按阶段 + 全程），
         并写 JSON（--out）。

前提：后端已启动（backend/scripts/perf/start_perf_server.sh：48094、库 moozu_e1、Redis 8、模拟支付开启）。
用法：
  python3 -I backend/scripts/perf/peak_load.py setup --base http://127.0.0.1:48094 --state /tmp/e1-state.json
  python3 -I backend/scripts/perf/peak_load.py run   --base http://127.0.0.1:48094 --state /tmp/e1-state.json \
          --minutes 12 --stages 0.25,0.5,0.75,1 --procs 3 --out /tmp/e1-baseline.json
注意：压测机与被测服务同机时，压测进程本身也吃 CPU（见 docs/perf-report.md）。
"""
import argparse
import heapq
import http.client
import json
import math
import multiprocessing as mp
import os
import random
import string
import sys
import threading
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import urlparse

BRANDS = int(os.environ.get("PERF_BRANDS", "20"))
STORES = int(os.environ.get("PERF_STORES", "5"))
ROOMS = int(os.environ.get("PERF_ROOMS", "40"))
TECHS = int(os.environ.get("PERF_TECHS", "4"))
THINK = float(os.environ.get("PERF_THINK", "2.5"))
OCCUPANCY = float(os.environ.get("PERF_OCCUPANCY", "0.55"))
HOLD_MIN = float(os.environ.get("PERF_HOLD_MIN", "240"))
HOLD_MAX = float(os.environ.get("PERF_HOLD_MAX", "480"))
FRONT_DESKS = int(os.environ.get("PERF_FRONT_DESKS", "2"))
ROOM_STATUS_EVERY = 8.0
BOARD_EVERY = 10.0
TECH_EVERY = 5.0
KARAOKE_EVERY = 3.0
CUSTOMER_PAGE_EVERY = 30.0
SONG_ADD_EVERY = 45.0
SESSION_NOT_ACTIVE = 1_101_000_003
ROOM_TOKEN_ENDED = 1_114_000_002
SUFFIX = "".join(random.SystemRandom().choices(string.ascii_lowercase + string.digits, k=5))


def key():
    return uuid.uuid4().hex


# ---------------------------------------------------------------- HTTP ----

class Metrics:
    """每进程一份：(阶段, 接口标签) → 耗时列表（毫秒）、错误数、错误样例"""

    def __init__(self):
        self.lock = threading.Lock()
        self.lat = {}
        self.err = {}
        self.samples = {}
        self.lag = {}
        self.stage = "setup"

    def record(self, label, ms, ok, detail=None):
        k = (self.stage, label)
        with self.lock:
            self.lat.setdefault(k, []).append(ms)
            if not ok:
                self.err[k] = self.err.get(k, 0) + 1
                s = self.samples.setdefault(label, [])
                if len(s) < 5:
                    s.append(detail)

    def record_lag(self, ms):
        with self.lock:
            self.lag.setdefault(self.stage, []).append(ms)

    def dump(self):
        with self.lock:
            return {"lat": [[s, l, v] for (s, l), v in self.lat.items()],
                    "err": [[s, l, v] for (s, l), v in self.err.items()],
                    "samples": self.samples, "lag": self.lag}


METRICS = Metrics()


class ApiError(Exception):
    pass


class Client:
    """一个线程一个：HTTP/1.1 长连接，断了自动重连"""

    def __init__(self, base):
        u = urlparse(base)
        self.host, self.port = u.hostname, u.port or 80
        self.conn = None

    def _conn(self):
        if self.conn is None:
            self.conn = http.client.HTTPConnection(self.host, self.port, timeout=120)
        return self.conn

    def raw(self, method, path, token=None, tenant=None, store=None, body=None, headers=None):
        h = {"Content-Type": "application/json", "Connection": "keep-alive"}
        if token:
            h["Authorization"] = "Bearer " + token
        if tenant:
            h["tenant-id"] = str(tenant)
        if store:
            h["store-id"] = str(store)
        if headers:
            h.update(headers)
        data = json.dumps(body).encode() if body is not None else None
        for attempt in (0, 1):
            try:
                c = self._conn()
                c.request(method, path, body=data, headers=h)
                resp = c.getresponse()
                payload = resp.read()
                if resp.status != 200:
                    return resp.status, None, f"HTTP {resp.status}"
                r = json.loads(payload)
                return r.get("code"), r.get("data"), r.get("msg")
            except (http.client.HTTPException, OSError) as e:
                try:
                    self.conn.close()
                except Exception:   # noqa: BLE001
                    pass
                self.conn = None
                if attempt == 1:
                    return -1, None, f"{type(e).__name__}: {e}"
        return -1, None, "unreachable"

    def call(self, label, method, path, token=None, tenant=None, store=None, body=None, headers=None,
             expect=(0,), record=True):
        t0 = time.perf_counter()
        code, data, msg = self.raw(method, path, token, tenant, store, body, headers)
        ms = (time.perf_counter() - t0) * 1000
        ok = code in expect
        if record:
            METRICS.record(label, ms, ok, f"{method} {path} code={code} msg={msg}")
        if not ok:
            raise ApiError(f"{label}: code={code} msg={msg}")
        return data


# ---------------------------------------------------------------- setup ----

def setup(args):
    cl = Client(args.base)
    login = lambda tenant, u, p: cl.call("login", "POST", "/admin-api/system/auth/login", tenant=tenant,
                                         body={"username": u, "password": p})["accessToken"]
    platform = login(1, "admin", "admin123")

    def adm(method, path, body=None):
        return cl.call("setup", method, "/admin-api" + path, platform, 1, body=body)

    menus = adm("GET", "/system/menu/list")
    wanted = {m["id"] for m in menus if m["id"] >= 900000 and not (m.get("permission") or "").startswith("platform:")}
    base_menus = adm("GET", "/system/tenant-package/get?id=111")["menuIds"]
    package_id = adm("POST", "/system/tenant-package/create",
                     {"name": f"压测-{SUFFIX}", "status": 0, "menuIds": sorted(set(base_menus) | wanted)})
    print(f"套餐 {package_id}（{len(wanted)} 个 moozu 菜单）；开始造 {BRANDS} 品牌 × {STORES} 店 × {ROOMS} 间")
    t0 = time.time()
    with ThreadPoolExecutor(min(BRANDS, 6)) as pool:
        brands = list(pool.map(lambda b: setup_brand(args.base, platform, package_id, b), range(BRANDS)))
    state = {"base": args.base, "suffix": SUFFIX, "brands": brands}
    with open(args.state, "w") as f:
        json.dump(state, f)
    stores = sum(len(b["stores"]) for b in brands)
    print(f"完成：{len(brands)} 品牌 / {stores} 店 / {stores * ROOMS} 间包房，用时 {time.time() - t0:.0f}s，状态写入 {args.state}")


def setup_brand(base, platform, package_id, b):
    cl = Client(base)
    rng = random.Random(f"{SUFFIX}-{b}")
    tag = f"B{b:02d}"
    boss_user, boss_pwd = f"pf{tag}{SUFFIX}".lower(), "Boss@12345"
    tenant = cl.call("setup", "POST", "/admin-api/system/tenant/create", platform, 1, body={
        "name": f"压测品牌{tag}{SUFFIX}", "contactName": "老板", "contactMobile": "13800000088", "status": 0,
        "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 1000,
        "username": boss_user, "password": boss_pwd})
    boss = cl.call("login", "POST", "/admin-api/system/auth/login", tenant=tenant,
                   body={"username": boss_user, "password": boss_pwd})["accessToken"]

    def api(method, path, body=None, store=None):
        return cl.call("setup", method, "/admin-api" + path, boss, tenant, store, body=body)

    api("POST", "/trade/rule/publish", {
        "ruleId": "room-perf", "version": 1, "effectiveFrom": "2026-01-01T00:00:00+08:00", "kind": "ROOM_PRICING",
        "currency": "CNY", "businessDayCutover": "06:00",
        "timeBands": [{"code": "DAY", "start": "06:00"}, {"code": "NIGHT", "start": "18:00"}],
        "calendar": {"weekendDays": ["SAT", "SUN"], "holidays": [], "makeupWorkdays": []},
        "priceTable": [{"roomType": "KTV_MEDIUM", "dayType": "*", "band": "DAY", "pricePerHour": 6800, "minCharge": 0},
                       {"roomType": "KTV_MEDIUM", "dayType": "*", "band": "NIGHT", "pricePerHour": 12800, "minCharge": 0},
                       {"roomType": "SPA", "dayType": "*", "band": "*", "pricePerHour": 3000, "minCharge": 0}],
        "expressions": {"freeMinutes": "0", "discountBps": "isMember ? 9000 : 10000"}})
    api("POST", "/trade/rule/publish", {
        "ruleId": "clock-perf", "version": 1, "effectiveFrom": "2026-01-01T00:00:00+08:00", "kind": "COMMISSION",
        "currency": "CNY", "levelTable": [{"level": "JUNIOR", "coefficientBps": 2500}],
        "expressions": {"commission": "itemPrice * coefficientBps / 10000 + (requested ? 1000 : 0)"}})
    item = api("POST", "/clock/item/save", {"code": "FOOT60", "name": "足疗 60 分钟", "category": "FOOT",
                                            "durationMinutes": 60, "price": 16800, "currency": "CNY",
                                            "commissionRuleId": "clock-perf"})
    entity = api("POST", "/store/legal-entity/save", {"name": f"压测公司{tag}", "entityType": 1})
    tech_role = api("POST", "/system/role/create", {"name": "技师", "code": f"t{tag}{SUFFIX}", "sort": 2, "status": 0})
    api("POST", "/system/permission/assign-role-menu", {"roleId": tech_role, "menuIds": [900300, 900330]})
    drinks = api("POST", "/service/menu/category/save", {"name": "酒水", "sort": 1, "status": 0})
    skus = []
    for pcode, name, specs in (("BEER", "扎啤", [("单杯", 1800), ("一扎", 6800)]), ("JUICE", "鲜榨果汁", [("标准", 2800)]),
                               ("PLATE", "水果拼盘", [("小份", 4800), ("大份", 8800)])):
        p = api("POST", "/service/menu/product/save", {
            "categoryId": drinks["id"], "code": pcode, "name": name, "station": "BAR", "currency": "CNY",
            "specs": [{"specName": sn, "price": pr, "sort": i} for i, (sn, pr) in enumerate(specs)]})
        skus.extend(x["id"] for x in p["skus"])
    api("POST", "/pay/merchant/save", {"channel": "WECHAT", "subMchId": f"19{SUFFIX}{b:02d}", "secret": "wx-" + key()})
    api("POST", "/pay/merchant/save", {"channel": "ALIPAY", "subMchId": f"20{SUFFIX}{b:02d}", "secret": "ali-" + key()})

    stores = []
    spa = ROOMS * 2 // 5
    for s in range(STORES):
        code = f"{tag}S{s + 1}"
        store_id = api("POST", "/store/store/setup", {
            "legalEntityId": entity, "code": code, "name": f"压测店{code}", "timezone": "Asia/Shanghai",
            "currency": "CNY", "floors": [
                {"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": ROOMS - spa}]},
                {"floorNo": 2, "roomGroups": [{"roomType": "SPA", "count": spa}]}]})
        api("PUT", "/store/store/update", {"id": store_id, "name": f"压测店{code}", "roomPricingRuleId": "room-perf"})
        rooms = {}
        for r in api("GET", "/store/room/list", store=store_id):
            rooms.setdefault(r["roomType"], []).append(r["id"])
        for rid in rooms.get("KTV_MEDIUM", []):
            api("POST", "/karaoke/room/bind", {"roomId": rid, "mode": "A_PLAYER_BOX", "providerCode": "MOCK"}, store=store_id)
        techs = []
        for t in range(TECHS):
            uname = f"t{code}{t}{SUFFIX}".lower()
            uid = api("POST", "/system/user/create", {"username": uname, "nickname": f"技师{t}", "password": "Tech@12345"})
            api("POST", "/system/permission/assign-user-role", {"userId": uid, "roleIds": [tech_role]})
            api("POST", "/store/staff/assign", {"storeId": store_id, "userId": uid, "staffRole": "TECHNICIAN"})
            tid = api("POST", "/clock/technician/save", {"userId": uid, "techNo": f"{code}{t}", "name": f"{t}号",
                                                         "level": "JUNIOR", "skillItemIds": [item["id"]]},
                      store=store_id)["technician"]["id"]
            api("POST", "/clock/rotation/work-status", {"technicianId": tid, "workStatus": "IDLE"}, store=store_id)
            techs.append({"id": tid, "username": uname, "password": "Tech@12345"})
        stores.append({"id": store_id, "code": code, "rooms": rooms, "techs": techs, "item": item["id"]})

    members = []
    for i in range(30):
        mobile = "137" + "".join(rng.choices(string.digits, k=8))
        m = api("POST", "/member/open", {"mobile": mobile, "nickname": f"会员{i}"}, store=stores[0]["id"])["member"]["id"]
        acc = None
        if i % 2 == 0:
            api("POST", "/trade/sv/recharge", {"memberId": m, "principal": 50_000_000, "bonus": 0,
                                               "idempotencyKey": key()}, store=stores[0]["id"])
            acc = api("GET", f"/trade/sv/account?memberId={m}", store=stores[0]["id"])["id"]
        members.append([m, acc])
    print(f"  品牌 {tag}（租户 {tenant}）就绪")
    return {"tag": tag, "tenant": tenant, "boss": boss_user, "boss_pwd": boss_pwd, "skus": skus,
            "members": members, "stores": stores}


# ---------------------------------------------------------------- run ----

class Ctx:
    """一个进程内共享：平台令牌、品牌老板令牌（按需登录、过期重登）"""

    def __init__(self, base):
        self.base = base
        self.lock = threading.Lock()
        self.tokens = {}

    def token(self, tenant, user, pwd, refresh=False):
        k = (tenant, user)
        with self.lock:
            if refresh or k not in self.tokens:
                self.tokens[k] = Client(self.base).call("login", "POST", "/admin-api/system/auth/login", tenant=tenant,
                                                        body={"username": user, "password": pwd})["accessToken"]
            return self.tokens[k]


class StoreSim:
    def __init__(self, ctx, brand, store, rng):
        self.ctx = ctx
        self.brand = brand
        self.store = store
        self.tenant = brand["tenant"]
        self.rng = rng
        self.cl = Client(ctx.base)          # 操作线程
        self.poll_cl = Client(ctx.base)     # 轮询线程
        self.lock = threading.Lock()
        self.free = {t: list(ids) for t, ids in store["rooms"].items()}
        self.total_rooms = sum(len(v) for v in self.free.values())
        self.idle_techs = [t["id"] for t in store["techs"]]
        self.live = []          # dict(session, room, type, until, clocks[], member, sv, token)
        self.scenes = {}
        self.songs = []
        self.tech_tokens = {}

    # -- 调用封装（401 重登一次）--
    def boss(self, refresh=False):
        return self.ctx.token(self.tenant, self.brand["boss"], self.brand["boss_pwd"], refresh)

    def api(self, label, method, path, body=None, cl=None, expect=(0,), headers=None):
        cl = cl or self.cl
        try:
            return cl.call(label, method, "/admin-api" + path, self.boss(), self.tenant, self.store["id"], body,
                           headers, expect)
        except ApiError as e:
            if "code=401" in str(e):
                return cl.call(label, method, "/admin-api" + path, self.boss(True), self.tenant, self.store["id"],
                               body, headers, expect)
            raise

    def guest(self, label, method, path, token, body=None, cl=None):
        # 顾客轮询线程拿到的令牌可能恰好在前台结账（真实场景同样会发生）："会话不在消费中 / 本次消费已结束" 算正常应答
        expect = (0,) if cl is None else (0, SESSION_NOT_ACTIVE, ROOM_TOKEN_ENDED)
        return (cl or self.cl).call(label, method, path, None, self.tenant, None, body, {"room-token": token},
                                    expect=expect)

    # -- 前台操作 --
    def open_session(self):
        rtype = "SPA" if self.rng.random() < 0.4 else "KTV_MEDIUM"
        if not self.free.get(rtype):
            rtype = "KTV_MEDIUM" if rtype == "SPA" else "SPA"
            if not self.free.get(rtype):
                return
        room = self.free[rtype].pop(self.rng.randrange(len(self.free[rtype])))
        try:
            s = self.api("开台 session/open", "POST", "/trade/session/open",
                         {"roomId": room, "guestCount": self.rng.randint(1, 6), "idempotencyKey": key()})
        except ApiError:
            self.free[rtype].append(room)
            return
        live = {"session": s, "room": room, "type": rtype, "clocks": [], "member": None, "sv": None, "token": None,
                "karaoke": False, "until": time.time() + self.rng.uniform(HOLD_MIN, HOLD_MAX)}
        with self.lock:
            self.live.append(live)
        if self.rng.random() < 0.3:
            m, acc = self.rng.choice(self.brand["members"])
            self.api("绑定会员 session/bind-member", "POST", "/trade/session/bind-member", {"sessionId": s, "memberId": m})
            live["member"], live["sv"] = m, acc
        if rtype == "KTV_MEDIUM" and self.rng.random() < 0.7:
            if room not in self.scenes:
                self.scenes[room] = self.api("包房码 app/scene/room", "POST", "/app/scene/room", {"roomId": room})["scene"]
            tok = self.cl.call("顾客扫码进房 customer/room/enter", "POST", "/app-api/customer/room/enter",
                               tenant=self.tenant, body={"scene": self.scenes[room]})["roomToken"]
            with self.lock:
                live["token"] = tok
                live["karaoke"] = self.rng.random() < 0.6
        if rtype == "SPA":
            self.dispatch_clocks(live)

    def dispatch_clocks(self, live):
        seats = [x["id"] for x in self.api("客位 clock/session/seats", "GET", f"/clock/session/seats?sessionId={live['session']}")]
        for seat in seats[:self.rng.randint(1, 2)]:
            if not self.idle_techs:
                return
            tech = self.idle_techs.pop(0)
            try:
                o = self.api("派钟 clock/order/dispatch", "POST", "/clock/order/dispatch", {
                    "sessionId": live["session"], "seatId": seat, "itemId": self.store["item"], "technicianId": tech,
                    "idempotencyKey": key()})
                self.api("上钟 clock/order/start", "POST", f"/clock/order/start?orderId={o['id']}")
                live["clocks"].append((o["id"], tech))
            except ApiError:
                self.idle_techs.append(tech)
                return

    def add_item(self, live):
        self.api("加单 bill/add-item", "POST", "/trade/bill/add-item", {
            "sessionId": live["session"], "itemType": "PRODUCT", "name": self.rng.choice(["啤酒", "果盘", "小吃", "茶水"]),
            "quantity": self.rng.randint(1, 3), "unitPrice": self.rng.choice([1500, 3800, 5800, 2800]),
            "idempotencyKey": key()})

    def guest_order(self, live):
        lines = [{"skuId": sku, "quantity": self.rng.randint(1, 3)}
                 for sku in self.rng.sample(self.brand["skus"], self.rng.randint(1, 2))]
        self.guest("扫码点单 service/guest/order", "POST", "/admin-api/service/guest/order", live["token"],
                   {"lines": lines, "idempotencyKey": key()[:32]})

    def staff_order(self, live):
        self.api("员工代点 service/order/place", "POST", "/service/order/place", {
            "sessionId": live["session"], "idempotencyKey": key(),
            "lines": [{"skuId": self.rng.choice(self.brand["skus"]), "quantity": 1}]})

    def settle(self, live, platform_token):
        with self.lock:
            if live in self.live:
                self.live.remove(live)
        for order, tech in live["clocks"]:
            try:
                self.api("下钟 clock/order/finish", "POST", f"/clock/order/finish?orderId={order}")
            finally:
                self.idle_techs.append(tech)
        live["clocks"] = []
        s = live["session"]
        bill = self.api("开始结账 bill/start-settle", "POST", f"/trade/bill/start-settle?sessionId={s}")
        due = bill["amountDue"] - bill["paidAmount"]
        if due > 0 and live["sv"] and self.rng.random() < 0.6:
            part = due if self.rng.random() < 0.5 else due // 2
            if part > 0:
                self.api("储值收款 bill/pay(SV)", "POST", "/trade/bill/pay", {
                    "billId": bill["id"], "method": "STORED_VALUE", "amount": part, "svAccountId": live["sv"],
                    "idempotencyKey": key()})
                due -= part
        r = self.rng.random()
        if due > 0 and r < 0.3:
            amount = due if self.rng.random() < 0.7 else max(1, due // 2)
            o = self.api("微信主扫下单 pay/order/create(WX)", "POST", "/pay/order/create", {
                "billId": bill["id"], "channel": "WECHAT", "payMode": "NATIVE", "amount": amount, "idempotencyKey": key()})
            # 模拟通道"顾客付款"：调试接口把回调 POST 到本实例回调地址（回调验签 + 入账走真实链路）
            self.cl.call("模拟微信回调 debug/pay-success", "POST", "/admin-api/pay/debug/mock/pay-success", platform_token,
                         1, body={"tenantId": self.tenant, "storeId": self.store["id"], "orderNo": o["orderNo"],
                                  "deliver": True})
            due -= amount
        elif due > 0 and r < 0.45:
            amount = due if self.rng.random() < 0.7 else max(1, due // 2)
            self.api("支付宝付款码 pay/order/create(ALI)", "POST", "/pay/order/create", {
                "billId": bill["id"], "channel": "ALIPAY", "payMode": "MICROPAY", "amount": amount,
                "idempotencyKey": key(), "authCode": "28" + "".join(self.rng.choices(string.digits, k=16))})
            due -= amount
        if due > 0:
            self.api("现金收款 bill/pay(CASH)", "POST", "/trade/bill/pay", {
                "billId": bill["id"], "method": "CASH", "amount": due, "idempotencyKey": key()})
        final = self.api("会话详情 session/get", "GET", f"/trade/session/get?id={s}")["bill"]
        if final["status"] != "PAID":
            METRICS.record("核对：结账后账单已结清", 0, False, f"session={s} bill={final.get('status')}")
        self.free[live["type"]].append(live["room"])

    def ops_step(self, platform_token):
        now = time.time()
        due = [x for x in self.live if x["until"] <= now]
        if due:
            self.settle(due[0], platform_token)
            return
        if len(self.live) < self.total_rooms * OCCUPANCY and self.rng.random() < 0.6:
            self.open_session()
            return
        if not self.live:
            return
        live = self.rng.choice(self.live)
        r = self.rng.random()
        if r < 0.55:
            self.add_item(live)
        elif r < 0.80 and live["token"]:
            self.guest_order(live)
        elif r < 0.90:
            self.staff_order(live)
        elif live["type"] == "SPA" and not live["clocks"] and self.idle_techs:
            self.dispatch_clocks(live)
        else:
            self.add_item(live)

    # -- 轮询（开环调度）--
    def tech_token(self, t, refresh=False):
        if refresh or t["id"] not in self.tech_tokens:
            self.tech_tokens[t["id"]] = self.poll_cl.call("login", "POST", "/admin-api/system/auth/login",
                                                          tenant=self.tenant,
                                                          body={"username": t["username"], "password": t["password"]})["accessToken"]
        return self.tech_tokens[t["id"]]

    def phones(self, karaoke_only):
        with self.lock:
            return [x for x in self.live if x["token"] and (x["karaoke"] or not karaoke_only)]

    def poll_task(self, kind):
        """执行一次轮询，返回下次间隔（秒）"""
        pc = self.poll_cl
        if kind == "room_status":
            self.api("房态轮询 room-status/list", "GET", "/store/room-status/list", cl=pc)
            return ROOM_STATUS_EVERY / FRONT_DESKS
        if kind == "board":
            self.api("钟房看板 clock/board", "GET", "/clock/board", cl=pc)
            return BOARD_EVERY
        if kind == "tech":
            if not self.store["techs"]:
                return 3600
            t = self.rng.choice(self.store["techs"])
            try:
                pc.call("技师端我的钟 clock/tech/my", "GET", "/admin-api/clock/tech/my", self.tech_token(t), self.tenant,
                        self.store["id"])
            except ApiError as e:
                if "code=401" in str(e):
                    self.tech_token(t, True)
                else:
                    raise
            return TECH_EVERY / len(self.store["techs"])
        if kind == "karaoke":
            ph = self.phones(True)
            if not ph:
                return KARAOKE_EVERY
            live = self.rng.choice(ph)
            self.guest("顾客点歌队列 karaoke/queue/get", "GET", "/app-api/karaoke/queue/get", live["token"], cl=pc)
            return KARAOKE_EVERY / len(ph)
        if kind == "song":
            ph = self.phones(True)
            if not ph:
                return SONG_ADD_EVERY
            live = self.rng.choice(ph)
            if not self.songs:
                found = self.guest("顾客搜歌 karaoke/song/search", "GET", "/app-api/karaoke/song/search?keyword=&pageSize=50",
                                   live["token"], cl=pc)
                self.songs = [x["songId"] for x in (found or {}).get("list", [])]
                if not self.songs:
                    return SONG_ADD_EVERY
            self.guest("顾客点歌 karaoke/queue/add", "POST", "/app-api/karaoke/queue/add", live["token"],
                       {"songId": self.rng.choice(self.songs), "idempotencyKey": key()[:32]}, cl=pc)
            return SONG_ADD_EVERY / len(ph)
        if kind == "customer_page":
            ph = self.phones(False)
            if not ph:
                return CUSTOMER_PAGE_EVERY
            live = self.rng.choice(ph)
            if self.rng.random() < 0.5:
                self.guest("顾客包房首页 customer/room/info", "GET", "/app-api/customer/room/info", live["token"], cl=pc)
            else:
                self.guest("顾客我的账单 trade/bill/my", "GET", "/app-api/trade/bill/my", live["token"], cl=pc)
            return CUSTOMER_PAGE_EVERY / len(ph)
        raise ValueError(kind)


def store_threads(sim, ctx, start_at, stop_at, platform_token, threads):
    def ops():
        while time.time() < start_at:
            time.sleep(0.2)
        while time.time() < stop_at:
            try:
                sim.ops_step(platform_token)
            except ApiError:
                pass   # 已记入错误统计
            except Exception as e:   # noqa: BLE001
                METRICS.record("脚本异常(ops)", 0, False, repr(e))
            time.sleep(min(sim.rng.expovariate(1 / THINK), THINK * 5))

    def poll():
        while time.time() < start_at:
            time.sleep(0.2)
        now = time.time()
        heap = [(now + sim.rng.uniform(0, 3), k) for k in ("room_status", "board", "tech", "karaoke", "song", "customer_page")]
        heapq.heapify(heap)
        while True:
            due, kind = heapq.heappop(heap)
            now = time.time()
            if due >= stop_at:
                break
            if due > now:
                time.sleep(due - now)
            else:
                METRICS.record_lag((now - due) * 1000)
            try:
                interval = sim.poll_task(kind)
            except ApiError:
                interval = 1.0
            except Exception as e:   # noqa: BLE001
                METRICS.record("脚本异常(poll)", 0, False, repr(e))
                interval = 1.0
            nxt = due + interval * sim.rng.uniform(0.8, 1.2)
            if nxt < time.time() - 5:   # 落后太多就不追了（记在调度延迟里）
                nxt = time.time()
            heapq.heappush(heap, (nxt, kind))

    for fn in (ops, poll):
        th = threading.Thread(target=fn, daemon=True)
        th.start()
        threads.append(th)


def worker(proc_idx, args, assignments, t_start, stage_len, stages, out_q):
    """assignments: [(brand_idx, store_idx, activate_stage)]"""
    state = json.load(open(args.state))
    ctx = Ctx(args.base)
    platform = Client(args.base).call("login", "POST", "/admin-api/system/auth/login", tenant=1,
                                      body={"username": "admin", "password": "admin123"})["accessToken"]
    stop_at = t_start + stage_len * len(stages)
    sims, threads = [], []
    for bi, si, act in assignments:
        brand = state["brands"][bi]
        sim = StoreSim(ctx, brand, brand["stores"][si], random.Random(f"{args.seed}-{bi}-{si}"))
        sims.append(sim)
        store_threads(sim, ctx, t_start + act * stage_len, stop_at, platform, threads)

    def stage_marker():
        for i in range(len(stages)):
            METRICS.stage = f"S{i + 1}"
            time.sleep(max(0, t_start + (i + 1) * stage_len - time.time()))
    while time.time() < t_start:
        time.sleep(0.1)
    stage_marker()
    for th in threads:
        th.join(timeout=150)
    METRICS.stage = "drain"
    if not args.no_drain:
        with ThreadPoolExecutor(8) as pool:
            list(pool.map(lambda sim: drain_store(sim, platform), sims))
    out_q.put((proc_idx, METRICS.dump()))


def drain_store(sim, platform):
    for live in list(sim.live):
        try:
            sim.settle(live, platform)
        except Exception as e:   # noqa: BLE001
            METRICS.record("脚本异常(drain)", 0, False, repr(e))


def pct(sorted_v, p):
    if not sorted_v:
        return 0.0
    k = (len(sorted_v) - 1) * p / 100
    f, c = math.floor(k), math.ceil(k)
    return sorted_v[f] if f == c else sorted_v[f] + (sorted_v[c] - sorted_v[f]) * (k - f)


def summarize(dumps, stage_len, stages, active_counts):
    lat, err, samples, lag = {}, {}, {}, {}
    for d in dumps:
        for s, l, v in d["lat"]:
            lat.setdefault((s, l), []).extend(v)
        for s, l, v in d["err"]:
            err[(s, l)] = err.get((s, l), 0) + v
        for l, v in d["samples"].items():
            samples.setdefault(l, []).extend(v)
        for s, v in d["lag"].items():
            lag.setdefault(s, []).extend(v)
    stage_names = [f"S{i + 1}" for i in range(len(stages))]
    rows = []
    for s in stage_names + ["drain"]:
        dur = stage_len if s != "drain" else None
        labels = sorted({l for (st, l) in lat if st == s})
        all_v, all_err = [], 0
        for l in labels:
            v = sorted(lat[(s, l)])
            e = err.get((s, l), 0)
            all_v.extend(v)
            all_err += e
            rows.append(row(s, l, v, e, dur))
        if all_v:
            rows.append(row(s, "【合计】", sorted(all_v), all_err, dur))
    # 全程（不含 drain）按接口
    labels = sorted({l for (st, l) in lat if st in stage_names})
    for l in labels:
        v = sorted(x for s in stage_names for x in lat.get((s, l), []))
        e = sum(err.get((s, l), 0) for s in stage_names)
        rows.append(row("ALL", l, v, e, stage_len * len(stages)))
    v = sorted(x for (st, l), vals in lat.items() if st in stage_names for x in vals)
    rows.append(row("ALL", "【合计】", v, sum(e for (st, l), e in err.items() if st in stage_names),
                    stage_len * len(stages)))
    lag_rows = {s: {"p50": round(pct(sorted(v), 50), 1), "p95": round(pct(sorted(v), 95), 1),
                    "p99": round(pct(sorted(v), 99), 1), "n": len(v)} for s, v in lag.items()}
    return {"rows": rows, "samples": samples, "lag": lag_rows,
            "stages": [{"name": n, "active_fraction": f, "active_stores": c}
                       for n, f, c in zip(stage_names, stages, active_counts)]}


def row(stage, label, v, e, dur):
    n = len(v)
    return {"stage": stage, "label": label, "count": n, "rps": round(n / dur, 2) if dur else None,
            "p50": round(pct(v, 50), 1), "p95": round(pct(v, 95), 1), "p99": round(pct(v, 99), 1),
            "max": round(v[-1], 1) if v else 0, "errors": e, "error_rate": round(e / n * 100, 3) if n else 0}


def print_summary(summary):
    for st in summary["stages"]:
        print(f"阶段 {st['name']}：活跃门店 {st['active_stores']}（{st['active_fraction']:.0%}）")
    cur = None
    for r in summary["rows"]:
        if r["stage"] != cur:
            cur = r["stage"]
            print(f"\n== {cur} ==  {'接口':<36}{'次数':>8}{'吞吐/s':>9}{'P50':>8}{'P95':>8}{'P99':>8}{'最大':>9}{'错误%':>8}")
        rps = f"{r['rps']:.1f}" if r["rps"] is not None else "-"
        print(f"   {r['label']:<40}{r['count']:>8}{rps:>9}{r['p50']:>8.0f}{r['p95']:>8.0f}{r['p99']:>8.0f}"
              f"{r['max']:>9.0f}{r['error_rate']:>8.2f}")
    print("\n轮询调度延迟（压测端排队，ms）：", json.dumps(summary["lag"], ensure_ascii=False))
    if summary["samples"]:
        print("错误样例：")
        for l, s in summary["samples"].items():
            print(f"  {l}: {s[:3]}")


def run(args):
    state = json.load(open(args.state))
    stages = [float(x) for x in args.stages.split(",")]
    stores = [(bi, si) for si in range(max(len(b["stores"]) for b in state["brands"]))
              for bi, b in enumerate(state["brands"]) if si < len(b["stores"])]   # 品牌交错排列，逐步放开时各品牌都有
    n = len(stores)
    active_counts = [max(1, round(f * n)) for f in stages]
    act_stage = {}
    for i, st in enumerate(stores):
        act_stage[st] = next(k for k, c in enumerate(active_counts) if i < c) if i < active_counts[-1] else None
    stage_len = args.minutes * 60 / len(stages)
    t_start = time.time() + 15 + 0.02 * n
    buckets = [[] for _ in range(args.procs)]
    for i, st in enumerate(s for s in stores if act_stage[s] is not None):
        buckets[i % args.procs].append((st[0], st[1], act_stage[st]))
    out_q = mp.Queue()
    procs = [mp.Process(target=worker, args=(i, args, buckets[i], t_start, stage_len, stages, out_q))
             for i in range(args.procs)]
    print(f"压测：{n} 家门店，阶段 {stages}（各 {stage_len:.0f}s），{args.procs} 个压测进程，"
          f"{time.strftime('%H:%M:%S', time.localtime(t_start))} 开始")
    for p in procs:
        p.start()
    dumps = [out_q.get()[1] for _ in procs]
    for p in procs:
        p.join()
    summary = summarize(dumps, stage_len, stages, active_counts)
    summary["config"] = {"brands": len(state["brands"]), "stores": n, "minutes": args.minutes, "procs": args.procs,
                         "think": THINK, "occupancy": OCCUPANCY, "hold": [HOLD_MIN, HOLD_MAX],
                         "front_desks": FRONT_DESKS, "started": time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(t_start))}
    print_summary(summary)
    if args.out:
        with open(args.out, "w") as f:
            json.dump(summary, f, ensure_ascii=False, indent=1)
        print(f"结果写入 {args.out}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["setup", "run"])
    ap.add_argument("--base", default=os.environ.get("BASE_URL", "http://127.0.0.1:48094"))
    ap.add_argument("--state", required=True)
    ap.add_argument("--minutes", type=float, default=12)
    ap.add_argument("--stages", default="0.25,0.5,0.75,1")
    ap.add_argument("--procs", type=int, default=3)
    ap.add_argument("--seed", default="perf")
    ap.add_argument("--out")
    ap.add_argument("--no-drain", action="store_true")
    args = ap.parse_args()
    if args.cmd == "setup":
        setup(args)
    else:
        run(args)


if __name__ == "__main__":
    sys.exit(main())
