#!/usr/bin/env python3
"""
H1 断网收银：云端后台开的台，断网后在网关上结账收现金，恢复后云端应收与网关一致。

网关按生产方式跑：监听 0.0.0.0、配置 localApiToken、不开演练接口；断网用网关与云端之间的代理真实切断
（拒绝连接 / 处理完请求再断线），不用网关自带的模拟开关。

  1. 准备：门店绑定房费规则（时段价、低消、满时折扣、会员折扣）、会员、预订定金、菜单、技师
  2. 网关在线（心跳新鲜，员工照常在云端后台操作：moozu.edge.staff-write-fresh-ms）：云端开台、点单、转房、预订到店、绑会员、并房
     → 网关镜像全部未结会话；云端结清 / 转房同步到本地
  3. 断网：直连云端写入被拒；网关预估应收 = 结账应收；镜像会话加单、点单、派钟、上下钟、呼叫；现金结账；
     定金自动抵扣；重复 / 并发结账不重复收款；断网后新开台照常
  4. 断网瞬间：收款请求云端已成功、回应丢失 → 网关转离线再记一次，恢复后只有一笔收款
  5. 恢复：重放全部 OK，每张账单云端应收 = 明细合计 = 实收 = 网关应收，无差异、对账平
  6. 异常：断网期间云端账单已在别处结清 → 店内现金原样入账、差额明细，登记异常事件与对账差异；重复上传不变
  7. 安全：无口令 / 错口令 / 空令牌一律 401；快照接口须网关签名 + 当前租约令牌

前提：后端已启动，例如：
  DRILL_PORT=48096 DRILL_DB=moozu_h1 DRILL_REDIS_DB=10 DRILL_CUSTOMER_FRESH_MS=5000 DRILL_STAFF_FRESH_MS=5000 \\
    backend/scripts/e2e/start_offline_drill_server.sh
用法：BASE_URL=http://127.0.0.1:48096 E2E_DB=moozu_h1 python3 -I backend/scripts/e2e/offline_cashier_e2e.py（需本机 su postgres：把开台时间往前拨）
"""
import concurrent.futures
import hashlib
import hmac
import http.client
import http.server
import json
import os
import random
import signal
import sqlite3
import string
import subprocess
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
CLOUD = os.environ.get("BASE_URL", "http://127.0.0.1:48096")
DB = os.environ.get("E2E_DB", "moozu_h1")
SECRET = os.environ.get("MOOZU_EDGE_SECRET", "dev-only-edge-secret")
GW_PORT = int(os.environ.get("GW_PORT", "48197"))
PROXY_PORT = int(os.environ.get("PROXY_PORT", "48198"))
GW = f"http://127.0.0.1:{GW_PORT}"
LOCAL_TOKEN = "h1-local-" + uuid.uuid4().hex
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
STORE_LEASE_HELD_BY_GATEWAY = 1_102_000_000
GATEWAY_AUTH_FAILED = 1_102_000_003
LEASE_TOKEN_STALE = 1_102_000_002
PASSED = []


def key():
    return uuid.uuid4().hex


def check(name, cond, detail=""):
    if not cond:
        raise AssertionError(f"失败：{name} {detail}")
    PASSED.append(name)
    print(f"  ✓ {name}")


def wait_until(desc, fn, timeout=60, interval=0.5):
    deadline, last = time.time() + timeout, None
    while time.time() < deadline:
        try:
            last = fn()
        except Exception as e:  # noqa: BLE001
            last = e
        if last and not isinstance(last, Exception):
            return last
        time.sleep(interval)
    raise AssertionError(f"等待超时：{desc}（最后一次：{last}）")


def http_json(method, url, headers=None, body=None):
    req = urllib.request.Request(url, method=method, headers=dict({"Content-Type": "application/json"}, **(headers or {})),
                                 data=json.dumps(body).encode() if body is not None else None)
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            return r.status, json.loads(r.read())
    except urllib.error.HTTPError as e:
        raw = e.read()
        try:
            return e.code, json.loads(raw)
        except ValueError:
            return e.code, {"raw": raw.decode(errors="replace")}


class Net:
    """网关与云端之间的网线"""
    up = True
    drop_paths = set()  # 请求照常到云端、回应丢失，然后断网
    dropped = []


class Proxy(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def forward(self):
        if not Net.up:
            self.connection.close()
            self.close_connection = True
            return
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        host = urllib.parse.urlparse(CLOUD)
        c = http.client.HTTPConnection(host.hostname, host.port, timeout=60)
        c.request(self.command, self.path, body, {k: v for k, v in self.headers.items() if k.lower() not in ("host", "connection")})
        r = c.getresponse()
        data = r.read()
        path = self.path.split("?")[0]
        if path in Net.drop_paths:
            Net.drop_paths.discard(path)
            Net.dropped.append((path, json.loads(data)))
            Net.up = False
        if not Net.up:
            self.connection.close()
            self.close_connection = True
            return
        self.send_response(r.status)
        self.send_header("Content-Type", r.getheader("Content-Type") or "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    do_GET = do_POST = forward


def sql(q):
    r = subprocess.run(["su", "postgres", "-c", f"psql -v ON_ERROR_STOP=1 -tA -d {DB}"], input=q, text=True, capture_output=True)
    if r.returncode:
        raise AssertionError(r.stderr)
    return r.stdout.strip()


def backdate(session, minutes):
    """把会话往前拨（开台时间与全部占用段）：不用等真实时间过去"""
    sql(f"UPDATE moozu_room_session SET opened_at_utc = opened_at_utc - interval '{minutes} minutes' WHERE id = {int(session)};"
        f"UPDATE moozu_room_occupancy SET start_at_utc = start_at_utc - interval '{minutes} minutes', "
        f"end_at_utc = end_at_utc - interval '{minutes} minutes' WHERE session_id = {int(session)};")


def main():
    print(f"== 1. 准备（{SUFFIX}），云端 {CLOUD}")
    _, r = http_json("POST", CLOUD + "/admin-api/system/auth/login", {"tenant-id": "1"}, {"username": "admin", "password": "admin123"})
    platform = r["data"]["accessToken"]

    def call(method, path, token, tenant, store=None, body=None, expect=0, extra=None):
        h = {"tenant-id": str(tenant)}
        if token:
            h["Authorization"] = "Bearer " + token
        if store:
            h["store-id"] = str(store)
        h.update(extra or {})
        _, r = http_json(method, CLOUD + "/admin-api" + path, h, body)
        if expect is None:
            return r["code"], r.get("data")
        assert r["code"] == expect, f"{method} {path} 期望 {expect}，实际 {r}"
        return r["data"]

    call("POST", "/trade/debug/clock/reset", platform, 1)
    base = call("GET", "/system/tenant-package/get?id=111", platform, 1)["menuIds"]
    moozu = [int(x) for x in sql("SELECT id FROM system_menu WHERE id >= 900000 AND deleted = 0").split()]
    pkg = call("POST", "/system/tenant-package/create", platform, 1, body={"name": f"断网收银-{SUFFIX}", "status": 0,
                                                                          "menuIds": sorted(set(base) | set(moozu))})
    tenant = call("POST", "/system/tenant/create", platform, 1, body={
        "name": f"断网收银{SUFFIX}", "contactName": "老板", "contactMobile": "13800000041", "status": 0, "packageId": pkg,
        "expireTime": "2099-12-31T00:00:00", "accountCount": 100, "username": f"boss{SUFFIX}", "password": "Boss@12345"})
    boss = call("POST", "/system/auth/login", None, tenant, body={"username": f"boss{SUFFIX}", "password": "Boss@12345"})["accessToken"]
    entity = call("POST", "/store/legal-entity/save", boss, tenant, body={"name": "断网收银公司", "entityType": 1})
    store = call("POST", "/store/store/setup", boss, tenant, body={
        "legalEntityId": entity, "code": "H1", "name": "断网收银店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 7, "seatCount": 2},
                                                 {"roomType": "KTV_VIP", "count": 2, "seatCount": 2}]}]})

    def api(method, path, body=None, expect=0, extra=None):
        return call(method, path, boss, tenant, store, body, expect, extra)

    rooms = api("GET", "/store/room/list")
    med = [r["id"] for r in rooms if r["roomType"] == "KTV_MEDIUM"]
    vip = [r["id"] for r in rooms if r["roomType"] == "KTV_VIP"]
    # 时段每 2 小时一档、价格各不相同：任何时刻跑都会跨时段；VIP 单价与低消更高；满 200 分钟 95 折、会员 9 折
    bands = [{"code": f"B{h:02d}", "start": f"{h:02d}:00"} for h in [6, 8, 10, 12, 14, 16, 18, 20, 22, 0, 2, 4]]
    table = []
    for i, b in enumerate(bands):
        table.append({"roomType": "KTV_VIP", "dayType": "*", "band": b["code"], "pricePerHour": 21100 + 700 * i, "minCharge": 60000})
        table.append({"roomType": "*", "dayType": "*", "band": b["code"], "pricePerHour": 8300 + 370 * i, "minCharge": 20000})
    call("POST", "/trade/rule/publish", boss, tenant, body={
        "ruleId": "h1-room", "version": 1, "effectiveFrom": "2026-01-01T00:00:00+08:00", "kind": "ROOM_PRICING", "currency": "CNY",
        "businessDayCutover": "06:00", "timeBands": bands,
        "calendar": {"weekendDays": ["SAT", "SUN"], "holidays": ["2026-12-25"], "makeupWorkdays": []}, "priceTable": table,
        "expressions": {"freeMinutes": "totalMinutes >= 180 ? 15 : 0",
                        "discountBps": "isMember && memberLevel == 'GOLD' ? 9000 : (totalMinutes >= 200 ? 9500 : 10000)"}})
    call("PUT", "/store/store/update", boss, tenant, body={"id": store, "name": "断网收银店", "roomPricingRuleId": "h1-room"})
    call("POST", "/trade/rule/publish", boss, tenant, body={
        "ruleId": "h1-comm", "version": 1, "effectiveFrom": "2026-01-01T00:00:00+08:00", "kind": "COMMISSION", "currency": "CNY",
        "levelTable": [{"level": x, "coefficientBps": 3000} for x in ("JUNIOR", "SENIOR", "MASTER")],
        "expressions": {"commission": "itemPrice * coefficientBps / 10000"}})
    foot = api("POST", "/clock/item/save", {"code": "FOOT60", "name": "足疗", "category": "FOOT", "durationMinutes": 60,
                                            "price": 19800, "currency": "CNY", "commissionRuleId": "h1-comm"})
    uid = call("POST", "/system/user/create", boss, tenant, body={"username": f"t1{SUFFIX}", "nickname": "技师", "password": "Tech@12345"})
    call("POST", "/store/staff/assign", boss, tenant, body={"storeId": store, "userId": uid, "staffRole": "TECHNICIAN"})
    tech = api("POST", "/clock/technician/save", {"userId": uid, "techNo": "001", "name": "1号", "level": "SENIOR",
                                                  "skillItemIds": [foot["id"]]})["technician"]["id"]
    api("POST", "/clock/rotation/work-status", {"technicianId": tech, "workStatus": "IDLE"})
    cat = call("POST", "/service/menu/category/save", boss, tenant, body={"name": "酒水", "sort": 1, "status": 0})
    sku = call("POST", "/service/menu/product/save", boss, tenant, body={
        "categoryId": cat["id"], "code": "BEER", "name": "啤酒", "unit": "瓶", "station": "BAR", "currency": "CNY",
        "specs": [{"specName": "单瓶", "price": 1500}]})["skus"][0]["id"]
    call("POST", "/member/level/save", boss, tenant, body={"levelCode": "GOLD", "name": "金卡", "levelRank": 9,
                                                           "thresholdSpend": 0, "currency": "CNY", "discountBps": 9000})
    member = api("POST", "/member/open", {"mobile": "137" + "".join(random.choices(string.digits, k=8)), "nickname": "金卡客"})["member"]["id"]
    gw_dev = api("POST", "/device/register", {"deviceCode": f"gw-{SUFFIX}", "deviceType": "GATEWAY", "name": "前台网关"})
    check("准备：门店、时段价 / 低消 / 折扣规则、会员、技师、菜单、网关设备", len(med) == 7 and len(vip) == 2)

    # ---------- 网关（生产方式：0.0.0.0 + 口令，不开演练接口） ----------
    proxy = http.server.ThreadingHTTPServer(("127.0.0.1", PROXY_PORT), Proxy)
    proxy.daemon_threads = True
    threading.Thread(target=proxy.serve_forever, daemon=True).start()
    work = tempfile.mkdtemp(prefix="h1-gateway-")
    binary = os.path.join(work, "moozu-gateway")
    subprocess.run(["go", "build", "-o", binary, "./cmd/moozu-gateway"], cwd=os.path.join(ROOT, "gateway"),
                   env=dict(os.environ, GOTOOLCHAIN="local"), check=True)
    cfg = {
        "cloud": {"baseUrl": f"http://127.0.0.1:{PROXY_PORT}", "tenantId": str(tenant), "storeId": str(store), "token": boss,
                  "deviceCode": gw_dev["deviceCode"], "deviceSecret": gw_dev["secret"], "edgeSharedSecret": SECRET, "timeoutMs": 10000},
        "lease": {"enabled": True, "heartbeatMs": 1500, "reacquireDelayMs": 2000},
        "channel": {"pollWaitMs": 2000, "heartbeatMs": 2000},
        "printers": [{"deviceCode": "printer-bar", "driver": "sim-file"}],
        "relays": [{"deviceCode": f"relay-{r}", "roomId": str(r), "driver": "sim"} for r in med + vip],
        "rooms": [], "ops": {"ticketPrinter": "printer-bar", "catalogRefreshMs": 1500},
        "dataDir": work, "listen": f"0.0.0.0:{GW_PORT}", "localApiToken": LOCAL_TOKEN,
    }
    cfg_path = os.path.join(work, "gateway.json")
    with open(cfg_path, "w") as f:
        json.dump(cfg, f)
    log = open(os.path.join(work, "gateway.log"), "w")
    proc = subprocess.Popen([binary, "-config", cfg_path], stdout=log, stderr=subprocess.STDOUT)
    print(f"   网关 pid={proc.pid}，目录 {work}")
    try:
        run(api, call, platform, tenant, store, boss, med, vip, foot, tech, sku, member, gw_dev, work)
    finally:
        proc.send_signal(signal.SIGTERM)
        try:
            proc.wait(10)
        except subprocess.TimeoutExpired:
            proc.kill()
        proxy.shutdown()
        log.close()
        print(f"   （网关日志：{os.path.join(work, 'gateway.log')}）")
    print(f"\n全部通过：{len(PASSED)} 项")


def run(api, call, platform, tenant, store, boss, med, vip, foot, tech, sku, member, gw_dev, work):
    auth = {"Authorization": "Bearer " + LOCAL_TOKEN}

    def gw(method, path, body=None, headers=None):
        return http_json(method, GW + path, headers if headers is not None else auth, body)

    def ok(method, path, body=None):
        st, r = gw(method, path, body)
        assert st == 200 and (not path.startswith("/admin-api") or r["code"] == 0), f"{path}: {st} {r}"
        return r["data"] if path.startswith("/admin-api") else r

    def local(q, *a):
        c = sqlite3.connect(f"file:{os.path.join(work, 'gateway.db')}?mode=ro", uri=True)
        try:
            return c.execute(q, a).fetchall()
        finally:
            c.close()

    def cloud_open(room, **kw):
        return int(api("POST", "/trade/session/open", dict({"roomId": room, "guestCount": 2, "idempotencyKey": key()}, **kw)))

    def add(session, amount, qty=1):
        api("POST", "/trade/bill/add-item", {"sessionId": session, "itemType": "PRODUCT", "name": "酒水", "quantity": qty,
                                             "unitPrice": amount, "idempotencyKey": key()})

    def detail(session):
        return api("GET", f"/trade/session/get?id={session}")

    def lease_token():
        return ok("GET", "/status")["lease"]["token"]

    def snapshot(token, secret=SECRET):
        ts = int(time.time() * 1000)
        text = f"{gw_dev['deviceCode']}\n{store}\n{token}\n{ts}\nGET\n/admin-api/edge/sync/snapshot"
        return api("GET", "/edge/sync/snapshot", expect=None, extra={
            "X-Gateway-Id": gw_dev["deviceCode"], "X-Gateway-Ts": str(ts), "X-Lease-Token": str(token),
            "X-Gateway-Sign": hmac.new(secret.encode(), text.encode(), hashlib.sha256).hexdigest()})

    print("== 2. 网关在线：员工在云端后台开台，网关镜像全部未结会话")
    wait_until("网关取得租约", lambda: ok("GET", "/status")["lease"]["haveLease"], 30)
    time.sleep(1)
    # A：开台点单 → 中包转 VIP；B：短时（低消补足）+ 预订定金；C：会员；D：稍后在云端结清；E：并房主单；G：断网瞬间收款；X：断网期间别处结清
    A = cloud_open(med[0])
    add(A, 6600)
    backdate(A, 130)
    api("POST", "/trade/session/transfer", {"sessionId": A, "toRoomId": vip[0]})
    backdate(A, 95)
    now = time.time() + 8 * 3600
    fmt = lambda s: time.strftime("%Y-%m-%dT%H:%M:%S", time.gmtime(s))  # noqa: E731
    rsv = api("POST", "/service/reservation/create", {
        "roomId": med[1], "startLocal": fmt(now + 300), "endLocal": fmt(now + 7500), "guestName": "李四", "mobile": "13700005555",
        "guestCount": 2, "depositAmount": 5000, "idempotencyKey": key()})["reservation"]
    api("POST", "/service/reservation/deposit/collect", {"reservationId": rsv["id"], "method": "CASH"})
    B = int(api("POST", "/service/reservation/arrive", {"reservationId": rsv["id"]})["reservation"]["sessionId"])
    backdate(B, 20)
    C = cloud_open(med[2], memberId=member)
    add(C, 8800, 2)
    backdate(C, 187)
    D = cloud_open(med[3])
    backdate(D, 30)
    G = cloud_open(med[4])
    backdate(G, 143)
    X = cloud_open(med[5])
    backdate(X, 121)
    add(X, 1000)
    all_ids = {A, B, C, D, G, X}
    wait_until("网关镜像全部云端会话", lambda: {r[0] for r in local("SELECT cloud_id FROM sessions WHERE status='OPEN'")} == all_ids, 20)
    refs = dict(local("SELECT cloud_id, ref FROM sessions"))
    check("云端后台开的台全部镜像到网关，引用为 c<云端会话编号>", all(refs[i] == f"c{i}" for i in all_ids), str(refs))
    check("转房后的会话：两段占用、当前在 VIP 房", local("SELECT room_id FROM sessions WHERE cloud_id=?", A)[0][0] == int(vip[0])
          and len(local("SELECT 1 FROM session_segments WHERE session_ref=?", f"c{A}")) == 2)
    bill = api("POST", f"/trade/bill/start-settle?sessionId={D}")
    api("POST", "/trade/bill/pay", {"billId": bill["id"], "method": "CASH", "amount": bill["amountDue"], "idempotencyKey": key()})
    wait_until("云端结清的会话在网关本地关闭",
               lambda: local("SELECT status FROM sessions WHERE cloud_id=?", D)[0][0] == "CLOSED", 15)
    H = cloud_open(med[3])
    backdate(H, 60)
    wait_until("云端再开台的包房重新镜像", lambda: local("SELECT 1 FROM sessions WHERE cloud_id=? AND status='OPEN'", H), 15)
    st = ok("GET", "/pos/estimate?ref=" + str(H))
    online = ok("POST", "/pos/settle-cash", {"sessionRef": f"c{H}"})
    dh = detail(H)
    check("在线：云端开的台经网关结账，预估 = 云端应收，云端已结清", online["settleMode"] == "ONLINE" and online["status"] == "CLOSED"
          and st["due"] == dh["bill"]["amountDue"] == dh["bill"]["paidAmount"] and dh["bill"]["status"] == "PAID", f"{st} {dh['bill']}")

    print("== 7.（穿插）安全")
    codes = [gw("POST", "/pos/settle-cash", {"sessionRef": f"c{A}"}, h)[0] for h in ({}, {"Authorization": "Bearer "}, {"Authorization": "Bearer wrong"})]
    codes += [gw("GET", f"/pos/estimate?ref=c{A}", None, {})[0], gw("POST", "/debug/network", {"up": False}, {})[0]]
    codes += [gw("POST", "/admin-api/service/order/place", {"sessionId": A, "lines": [{"skuId": sku, "quantity": 1}]}, h)[0]
              for h in ({}, {"Authorization": "Bearer "}, {"Authorization": "Bearer nope"})]
    check("监听 0.0.0.0：无口令 / 空令牌 / 错口令 都进不来，演练接口不开放", codes == [401, 401, 401, 401, 404, 401, 401, 401], str(codes))
    check("快照接口：签名错误、旧租约令牌被拒，正确才返回", snapshot(lease_token(), "bad")[0] == GATEWAY_AUTH_FAILED
          and snapshot(lease_token() - 1)[0] == LEASE_TOKEN_STALE and snapshot(lease_token())[0] == 0)
    code, snap = snapshot(lease_token())
    check("快照不含密钥与手机号", "13700005555" not in json.dumps(snap) and gw_dev["secret"] not in json.dumps(snap))

    print("== 3. 断网：在网关上照常营业")
    time.sleep(2)  # 等最后一次镜像
    Net.up = False
    time.sleep(6)  # 心跳超过新鲜窗口（5 秒），云端判定门店断网
    code = api("POST", "/trade/session/transfer", {"sessionId": A, "toRoomId": vip[1]}, expect=None)[0]
    check("断网后员工直连云端写入被拒（租约守卫）", code == STORE_LEASE_HELD_BY_GATEWAY, str(code))
    t0 = time.time()
    v = ok("GET", f"/pos/estimate?ref=c{A}")
    check("断网预估：转房会话含两种房型的房费与折扣、无估算标记", v["roomFee"] > 0 and v["items"] == 6600 and v["discount"] > 0
          and not v["estimated"], str(v))
    seats = api("GET", f"/store/room/seat-list?roomId={vip[0]}")
    d = ok("POST", "/admin-api/clock/order/dispatch", {"sessionId": str(A), "seatId": seats[0]["id"], "itemId": foot["id"]})
    ok("POST", f"/admin-api/clock/order/start?orderId={d['ref']}")
    st, r = gw("POST", "/pos/settle-cash", {"sessionRef": f"c{A}"})
    check("镜像会话断网派钟上钟；有钟没下时不能结账", st == 409 and "下钟" in r["msg"], str(r))
    ok("POST", f"/admin-api/clock/order/finish?orderId={d['ref']}")
    ok("POST", "/admin-api/service/order/place", {"sessionId": str(A), "lines": [{"skuId": sku, "quantity": 3}], "idempotencyKey": key()})
    ok("POST", "/pos/add-item", {"sessionRef": f"c{A}", "itemType": "PRODUCT", "name": "纸巾", "quantity": 2, "unitPrice": 300})
    c = ok("POST", "/admin-api/service/call/create", {"sessionId": str(A), "callType": "BILL"})
    ok("POST", f"/admin-api/service/call/done?id={c['id']}")
    v = ok("GET", f"/pos/estimate?ref=c{A}")
    check("镜像会话断网点单、加单、呼叫：明细全部计入应收", v["items"] == 6600 + 19800 + 4500 + 600, str(v))
    due = {}

    def settle(s):
        o = ok("POST", "/pos/settle-cash", {"sessionRef": f"c{s}"})
        due[s] = o["amountDue"]
        return o

    o = settle(A)
    check("A 断网现金结账：应收 = 预估，结清", o["settleMode"] == "OFFLINE" and o["status"] == "CLOSED" and o["amountDue"] == v["due"]
          and o["cash"] == v["remaining"] and not o["estimated"], f"{o} {v}")
    check("断网后操作不逐个等超时", time.time() - t0 < 5, str(time.time() - t0))
    vb = ok("GET", f"/pos/estimate?ref=c{B}")
    o = settle(B)
    check("B 低消补足 + 定金：定金自动抵扣，只收差额现金", vb["minSpendTopUp"] > 0 and vb["due"] == 20000 and vb["deposit"] == 5000
          and o["deposit"] == 5000 and o["cash"] == 15000 and o["status"] == "CLOSED", f"{vb} {o}")
    with concurrent.futures.ThreadPoolExecutor(8) as pool:
        rs = list(pool.map(lambda _: ok("POST", "/pos/settle-cash", {"sessionRef": f"c{C}"}), range(8)))
    due[C] = rs[0]["amountDue"]
    paid = [r for r in rs if "cash" in r]
    check("C 会员 9 折；并发点 8 次结账只收一次现金", len(paid) == 1 and paid[0]["cash"] == due[C]
          and local("SELECT COUNT(*) FROM payments WHERE session_ref=?", f"c{C}")[0][0] == 1
          and local("SELECT COUNT(*) FROM items WHERE session_ref=? AND item_type='DISCOUNT'", f"c{C}")[0][0] == 1, str(rs))
    check("C 绑了会员：如实标记估算与原因", paid[0]["estimated"] and "会员" in paid[0]["reasons"][0], str(paid[0]))
    o = ok("POST", "/pos/open", {"roomId": med[2], "guestCount": 1})
    F = o["sessionRef"]
    ok("POST", "/pos/add-item", {"sessionRef": F, "itemType": "PRODUCT", "name": "水", "quantity": 1, "unitPrice": 2500})
    of = ok("POST", "/pos/settle-cash", {"sessionRef": F})
    check("结清的包房断网可再开台并结账", o["mode"] == "OFFLINE" and of["amountDue"] >= 2500 and of["status"] == "CLOSED", str(of))
    ox = settle(X)
    check("X 断网结账", ox["status"] == "CLOSED")

    print("== 4. 断网期间 X 在云端被别处结清（租约过期后店长用 4G）")
    wait_until("租约过期，云端收回", lambda: api("GET", "/edge/lease/get")["gatewayActive"] is False, 40, 1)
    bx = api("POST", f"/trade/bill/start-settle?sessionId={X}")
    api("POST", "/trade/bill/pay", {"billId": bx["id"], "method": "CASH", "amount": bx["amountDue"], "idempotencyKey": key()})

    print("== 5. 恢复：重放，云端与网关一致")
    pending = ok("GET", "/status")["pending"]
    Net.up = True
    st = wait_until("重放完成", lambda: (lambda s: s if s["pending"] == 0 and s.get("lastSync") else None)(ok("GET", "/status")), 60, 1)
    sync = st["lastSync"]
    check(f"离线命令 {pending} 条全部入账（无拒绝），只有 X 标记差异", sync["ok"] == pending and sync["rejected"] == 0
          and {r["idempotencyKey"] for r in sync["results"] if r["amountMismatch"]}
          <= {x[0] for x in local("SELECT idem_key FROM command_log WHERE session_ref=?", f"c{X}")}, json.dumps(sync, ensure_ascii=False)[:900])
    for name, s in (("A 转房 + 折扣", A), ("B 低消 + 定金", B), ("C 会员", C)):
        x = detail(s)
        b, items, pays = x["bill"], x["items"], x["payments"]
        check(f"{name}：云端应收 {b['amountDue']} = 网关应收 = 明细合计 = 实收，已结清、无差额明细",
              b["status"] == "PAID" and b["amountDue"] == due[s] == sum(i["amount"] for i in items) == b["paidAmount"]
              == sum(p["amount"] for p in pays) and not [i for i in items if i["itemType"] == "ADJUST"], f"{due[s]} {b}")
    pays = detail(B)["payments"]
    check("B 收款：定金 5000 + 现金 15000", sorted((p["method"], p["amount"]) for p in pays) == [("CASH", 15000), ("RSV_DEPOSIT", 5000)], str(pays))
    f_id = int(sql(f"SELECT id FROM moozu_room_session WHERE idempotency_key = '{F}'"))
    check("断网新开的台：云端应收一致", detail(f_id)["bill"]["amountDue"] == of["amountDue"] == detail(f_id)["bill"]["paidAmount"])

    print("== 6. 店内现金与云端重复收款：原样入账 + 差额明细 + 异常")
    x = detail(X)
    extra = [i for i in x["items"] if i["itemType"] == "ADJUST"]
    check("X：两笔现金都在账上，多收部分写差额明细，应收 = 明细 = 实收", x["bill"]["paidAmount"] == bx["amountDue"] + ox["cash"]
          == x["bill"]["amountDue"] == sum(i["amount"] for i in x["items"]) and len(extra) == 1, str(x["bill"]))
    day = x["bill"]["businessDate"]
    an = [a for a in api("GET", f"/audit/anomaly/list?businessDate={day}") if a["anomalyType"].startswith("OFFLINE_")]
    check("重放后立即登记异常事件（高等级、指向 X），只有 X", an and {str(a["sessionId"]) for a in an} == {str(X)}
          and all(a["level"] == "HIGH" and a["anomalyType"] == "OFFLINE_MISMATCH" for a in an), str(an))
    rec = api("GET", f"/trade/reconcile/daily?businessDate={day}")
    check("每日对账列出 X 的差异", rec["mismatches"] and all(str(X) in m for m in rec["mismatches"]), str(rec["mismatches"]))
    cmds = [json.loads(r[0]) for r in local("SELECT payload FROM command_log WHERE offline=1 ORDER BY seq")]
    wait_until("网关重新取得租约", lambda: ok("GET", "/status")["lease"]["haveLease"], 20)

    def upload(_):
        tok = lease_token()
        ts = int(time.time() * 1000)
        text = f"{gw_dev['deviceCode']}\n{store}\n{tok}\n{ts}\nPOST\n/admin-api/edge/sync/upload"
        return api("POST", "/edge/sync/upload", {"batchId": key(), "commands": cmds}, extra={
            "X-Gateway-Id": gw_dev["deviceCode"], "X-Gateway-Ts": str(ts), "X-Lease-Token": str(tok),
            "X-Gateway-Sign": hmac.new(SECRET.encode(), text.encode(), hashlib.sha256).hexdigest()})

    before = {s: detail(s)["bill"] for s in (A, B, C, X)}
    with concurrent.futures.ThreadPoolExecutor(4) as pool:
        ups = list(pool.map(upload, range(4)))
    check("同一批命令并发重复上传 4 次：全部识别为重复，账单不变", all(r["duplicate"] for u in ups for r in u["results"])
          and before == {s: detail(s)["bill"] for s in (A, B, C, X)})

    print("== 4b. 断网瞬间：在线收款其实已成功、回应丢失")
    time.sleep(3)
    Net.drop_paths.add("/admin-api/trade/bill/pay")
    o = settle(G)
    check("在线结账成功、收款回应丢失 → 转离线记一笔，网关已结清", o["settleMode"] == "ONLINE" and o["payMode"] == "OFFLINE"
          and o["status"] == "CLOSED" and Net.dropped and Net.dropped[0][1]["code"] == 0, f"{o} {Net.dropped}")
    o2 = ok("POST", "/pos/settle-cash", {"sessionRef": f"c{G}"})
    check("再点结账：返回已结清，不再收款", o2.get("duplicate") and "cash" not in o2, str(o2))
    J = ok("POST", "/pos/open", {"roomId": med[4], "guestCount": 1})["sessionRef"]
    ok("POST", "/pos/settle-cash", {"sessionRef": J})
    Net.up = True
    wait_until("重放完成", lambda: ok("GET", "/status")["pending"] == 0, 60, 1)
    x = detail(G)
    check("恢复后云端只有一笔收款，应收 = 实收", len(x["payments"]) == 1 and x["bill"]["paidAmount"] == x["bill"]["amountDue"] == due[G], str(x["payments"]))

    print("== 4c. 断网瞬间：在线结账（冻结应收）已成功、回应丢失")
    K = cloud_open(med[6])
    backdate(K, 100)
    wait_until("镜像 K", lambda: local("SELECT 1 FROM sessions WHERE cloud_id=?", K), 20)
    time.sleep(2.5)
    Net.drop_paths.add("/admin-api/trade/bill/start-settle")
    o = settle(K)
    Net.up = True
    wait_until("重放完成", lambda: ok("GET", "/status")["pending"] == 0, 60, 1)
    x = detail(K)
    check("云端没有重复结账 / 重复收款，应收 = 实收", o["settleMode"] == "OFFLINE" and len(x["payments"]) == 1
          and x["bill"]["status"] == "PAID" and x["bill"]["paidAmount"] == x["bill"]["amountDue"] == o["cash"]
          and len([i for i in x["items"] if i["itemType"] == "MIN_CHARGE"]) <= 1, f"{o} {x['bill']}")
    st = ok("GET", "/status")
    check("命令日志哈希链完整", st["hashChainOk"])


if __name__ == "__main__":
    main()
