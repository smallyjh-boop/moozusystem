#!/usr/bin/env python3
"""
H2 断网员工界面（正式网关 gateway/ + 后端）：

  1. 准备（复用 offline_clock_service_e2e.py）：品牌、门店、技师、菜单、网关设备；另建前台收银员、只会点单的服务员两个账号。
     网关按真实部署配置起：监听 0.0.0.0 + localApiToken，与云端之间隔一个可切断的转发（模拟真断网，不用演练开关）
  2. 在线取员工断网凭证：收银员 / 服务员 / 技师各自按真实权限；停用员工、别的门店、没有权限的人拿不到
  3. 切断网络 → 网关自己判断断网；凭签名：收银员开台、点单、派钟，技师上钟、发起加钟，顾客店内确认，收银员下钟、处理呼叫、收现金结账；
     未签名 / 重放 / 篡改 / 越权 / 顾客凭证冒充全部被拒；顾客在真断网时能经网关点单（不靠演练开关）
  4. 恢复 → 自动重放：云端会话、账单、收款、钟单、点单、呼叫、离线日报的操作人都是实际操作的员工，不是网关配置的老板账号

前提：后端已启动（默认 http://127.0.0.1:48095），例如：
  DRILL_PORT=48095 DRILL_DB=moozu_h2 DRILL_REDIS_DB=9 DRILL_CUSTOMER_FRESH_MS=5000 backend/scripts/e2e/start_offline_drill_server.sh
用法：BASE_URL=http://127.0.0.1:48095 python3 -I backend/scripts/e2e/offline_staff_e2e.py
      STAFF_UI_SMOKE=1 再加跑界面冒烟（Playwright）：后台自动切换与返回 frontend/admin/smoke/offline-switch-smoke.cjs、
      技师端 frontend/miniapp/smoke/offline-tech-smoke.cjs（先 pnpm build:local / build:h5）
"""
import hashlib
import hmac
import importlib.util
import json
import os
import socket
import sqlite3
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid

HERE = os.path.dirname(os.path.abspath(__file__))
os.environ.setdefault("BASE_URL", "http://127.0.0.1:48095")
os.environ.setdefault("GW_PORT", "48195")
spec = importlib.util.spec_from_file_location("offline_clock_service_e2e", os.path.join(HERE, "offline_clock_service_e2e.py"))
base = importlib.util.module_from_spec(spec)
spec.loader.exec_module(base)
check, wait_until, SUFFIX = base.check, base.wait_until, base.SUFFIX

base.STORE_MENUS += [900600, 900601, 900610, 900620]  # 前台：房态、收银台（界面冒烟用）
PROXY_PORT = int(os.environ.get("PROXY_PORT", "48295"))
LOCAL_TOKEN = "e2e-local-token-0123456789"
SECRET_BOX = {}


class CutProxy(threading.Thread):
    """网关 ↔ 云端之间的转发；up=False 时立刻断开所有连接并拒绝新连接（真断网，网关的演练开关不动）"""

    def __init__(self, port, target):
        super().__init__(daemon=True)
        host, p = target.replace("http://", "").split(":")
        self.target, self.up, self.conns = (host, int(p)), True, set()
        self.srv = socket.create_server(("127.0.0.1", port), reuse_port=False)

    def run(self):
        while True:
            c, _ = self.srv.accept()
            if not self.up:
                c.close()
                continue
            try:
                s = socket.create_connection(self.target, 5)
            except OSError:
                c.close()
                continue
            self.conns |= {c, s}
            for a, b in ((c, s), (s, c)):
                threading.Thread(target=self.pump, args=(a, b), daemon=True).start()

    def pump(self, a, b):
        try:
            while True:
                d = a.recv(65536)
                if not d or not self.up:
                    break
                b.sendall(d)
        except OSError:
            pass
        for x in (a, b):
            try:
                x.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            x.close()
            self.conns.discard(x)

    def set(self, up):
        self.up = up
        if not up:
            for x in list(self.conns):
                try:
                    x.shutdown(socket.SHUT_RDWR)
                except OSError:
                    pass


class Staff:
    """员工页的请求签名（与 staffpage/app.js 同一算法）"""

    def __init__(self, issued):
        self.p = issued
        self.skew = 0

    def request(self, method, uri, body=None, tamper=None, sign_key=None, headers=None):
        text = json.dumps(body) if body is not None else ""
        ts, nonce = str(int(time.time() * 1000)), uuid.uuid4().hex
        msg = "\n".join([method, uri, ts, nonce, hashlib.sha256(text.encode()).hexdigest()])
        sign = hmac.new((sign_key or self.p["key"]).encode(), msg.encode(), hashlib.sha256).hexdigest()
        h = headers or {"Content-Type": "application/json", "X-Staff-Pass": self.p["pass"], "X-Staff-Ts": ts,
                        "X-Staff-Nonce": nonce, "X-Staff-Sign": sign}
        self.last = (method, uri, text, h)
        return self.raw(method, uri, tamper if tamper is not None else text, h)

    @staticmethod
    def raw(method, uri, text, h):
        req = urllib.request.Request(base.GW + uri, data=text.encode() if method == "POST" else None, method=method, headers=h)
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                return json.loads(r.read())
        except urllib.error.HTTPError as e:
            return json.loads(e.read())

    def get(self, uri):
        r = self.request("GET", uri)
        assert r["code"] == 0, f"{uri} {r}"
        return r["data"]

    def post(self, uri, body):
        r = self.request("POST", uri, dict({"idempotencyKey": "e2e-" + uuid.uuid4().hex}, **body))
        assert r["code"] == 0, f"{uri} {r}"
        return r["data"]


def run(api, call, tenant, store, boss, T, TOK, foot, rooms, room_a, room_b, seats_a, seats_b, beer_sku, fruit_sku,
        gw_dev, work, printer_path):
    def status():
        req = urllib.request.Request(base.GW + "/status", headers={"Authorization": "Bearer " + LOCAL_TOKEN})
        with urllib.request.urlopen(req, timeout=30) as r:
            return json.loads(r.read())

    # ---------- 账号 ----------
    platform = base.http("POST", base.BASE + "/system/auth/login", {"tenant-id": "1"},
                         {"username": "admin", "password": "admin123"})[1]["accessToken"]
    in_package = set(base.STORE_MENUS + base.TRADE_MENUS + base.CLOCK_MENUS + base.SERVICE_MENUS)
    menus = {m["permission"]: m["id"] for m in call("GET", "/system/menu/list", platform, 1)
             if m.get("permission") and m["id"] in in_package}

    def user(name, nick, perms, extra_menus=()):
        extra_menus = list(extra_menus)
        role = call("POST", "/system/role/create", boss, tenant, body={"name": nick, "code": f"{name}_{SUFFIX}", "sort": 3, "status": 0})
        call("POST", "/system/permission/assign-role-menu", boss, tenant, body={"roleId": role, "menuIds": [menus[p] for p in perms] + extra_menus})
        uid = call("POST", "/system/user/create", boss, tenant, body={"username": f"{name}{SUFFIX}", "nickname": nick, "password": "Staff@12345"})
        call("POST", "/system/permission/assign-user-role", boss, tenant, body={"userId": uid, "roleIds": [role]})
        call("POST", "/store/staff/assign", boss, tenant, body={"storeId": store, "userId": uid, "staffRole": "CASHIER"})
        tok = call("POST", "/system/auth/login", None, tenant, body={"username": f"{name}{SUFFIX}", "password": "Staff@12345"})["accessToken"]
        return uid, tok

    cashier_perms = ["trade:session:operate", "trade:session:query", "trade:bill:settle", "trade:bill:item", "service:order:place",
                     "service:call:query", "service:call:operate", "service:menu:query", "clock:board:query", "clock:order:operate",
                     "clock:extension:request", "clock:rotation:manage", "store:room:query"]
    cashier_id, cashier_tok = user("cash", "收银小王", cashier_perms, [900600, 900601, 900610, 900620])
    waiter_id, waiter_tok = user("wait", "服务员小李", ["service:order:place", "service:menu:query"])
    nobody_id, nobody_tok = user("none", "保洁", ["store:room:query"])

    def issue(tok, origin="https://admin.example.com", expect=0):
        return api("POST", "/device/staff-offline-pass/issue", {"returnOrigin": origin}, token=tok, expect=expect)

    print("== 2. 在线取员工断网凭证")
    wait_until("网关持租约并上报店内地址", lambda: status()["lease"]["haveLease"] and issue(cashier_tok), timeout=40)
    cash = Staff(issue(cashier_tok))
    check("收银员凭证：权限按云端真实角色，带网关私网地址与本人 key", cash.p["perms"] == ["open", "view", "settle", "order", "callq", "call",
          "board", "clock", "ext", "work"] and cash.p["gatewayUrl"] == base.GUEST_URL and len(cash.p["key"]) == 64
          and cash.p["technicianId"] is None and cash.p["name"] == "收银小王", str(cash.p))
    waiter = Staff(issue(waiter_tok))
    check("服务员凭证只有点单权限", waiter.p["perms"] == ["order"], str(waiter.p["perms"]))
    tech = Staff(issue(TOK["001"]))
    tech2 = Staff(issue(TOK["002"]))
    check("技师凭证带本人技师编号，只有本人权限", tech.p["perms"] == ["tech"] and str(tech.p["technicianId"]) == str(T["001"]), str(tech.p))
    check("没有断网可用权限的员工不签发", issue(nobody_tok) is None)
    # 别的门店：没有任职
    entity = call("GET", "/store/legal-entity/list", boss, tenant)[0]["id"]
    other = call("POST", "/store/store/setup", boss, tenant, body={"legalEntityId": entity, "code": "H2B", "name": "另一家店",
        "timezone": "Asia/Shanghai", "currency": "CNY", "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 1}]}]})
    code = call("POST", "/device/staff-offline-pass/issue", cashier_tok, tenant, other, {}, None, None)[0]
    check("没有任职的门店拿不到凭证", code == 403, str(code))
    check("没有网关的门店返回空（后台不启用断网切换）", call("POST", "/device/staff-offline-pass/issue", boss, tenant, other, {}) is None)
    call("PUT", "/system/user/update-status", boss, tenant, body={"id": nobody_id, "status": 1})
    gone_id, gone_tok = user("gone", "离职员工", cashier_perms)
    check("离职前能拿到", issue(gone_tok) is not None)
    call("PUT", "/system/user/update-status", boss, tenant, body={"id": gone_id, "status": 1})
    code, data, _ = issue(gone_tok, expect=None)
    check("停用后（登录令牌还没过期）不再签发", data is None, f"{code} {data}")

    # 顾客在线扫码拿断网点单凭证（稍后用来冒充员工、以及真断网点单）；开台走网关收银接口
    def pos_open(room):
        req = urllib.request.Request(base.GW + "/pos/open", method="POST", data=json.dumps({"roomId": room, "guestCount": 2}).encode(),
                                     headers={"Authorization": "Bearer " + LOCAL_TOKEN, "Content-Type": "application/json"})
        with urllib.request.urlopen(req, timeout=30) as r:
            return json.loads(r.read())

    a = pos_open(room_a)
    scene = api("POST", "/app/scene/room", {"roomId": room_a})["scene"]
    guest = call("POST", "/app-api/customer/room/enter", None, tenant, body={"scene": scene})
    online_call = api("POST", "/service/guest/call", {"callType": "WATER"}, extra={"room-token": guest["roomToken"]})
    wait_until("网关拿到包房名称、菜单、断网前的呼叫", lambda: (lambda s: s["rooms"][0]["name"] and s["store"]["name"] == "离线钟房店"
               and any(str(c["id"]) == str(online_call["callId"]) for c in s["calls"]) and len(s["board"]) == 2)(cash.get("/local/staff/state")), timeout=40)
    if os.environ.get("STAFF_UI_SMOKE"):
        ui_smoke(tenant, store, rooms, T, cash)

    print("== 3. 真断网（切断网关与云端的连接，不用演练开关）")
    proxy.set(False)
    st = wait_until("网关自己判断断网", lambda: (lambda s: s if not s["online"] else None)(cash.get("/local/staff/state")), timeout=30)
    check("员工页：网络中断、看得到包房 / 看板 / 断网前的呼叫", len(st["rooms"]) == 4 and st["calls"] and st["leaseEnabled"], str(st)[:300])
    r = guest_post("/local/guest/order", {"lines": [{"skuId": beer_sku, "quantity": 1}], "idempotencyKey": "real-cut-1"}, guest["offlinePass"])
    check("真断网且网关还没有待同步命令时，顾客也能经网关点单", r["code"] == 0, str(r))

    # 攻击面
    r = cash.request("GET", "/local/staff/state", headers={"X-Staff-Pass": cash.p["pass"]})
    check("只有嗅探到的凭证、没有签名：拒绝", r["code"] == 401, str(r))
    cash.get("/local/staff/state")
    r = Staff.raw(*cash.last)
    check("原样重放：拒绝", r["code"] == 401 and "重复" in r["msg"], str(r))
    body = {"roomId": str(room_b), "guestCount": 2, "idempotencyKey": "tamper-0001"}
    r = cash.request("POST", "/local/staff/open", body, tamper=json.dumps(dict(body, guestCount=9)))
    check("篡改请求体：拒绝", r["code"] == 401, str(r))
    r = Staff({"pass": guest["offlinePass"], "key": cash.p["key"]}).request("GET", "/local/staff/state")
    check("顾客点单凭证冒充员工：拒绝", r["code"] == 401, str(r))
    for who, path in ((waiter, "/local/staff/open"), (waiter, "/local/staff/settle"), (waiter, "/local/staff/clock/dispatch"),
                      (tech, "/local/staff/open"), (tech, "/local/staff/order"), (tech, "/local/staff/settle"), (tech, "/local/staff/call/done")):
        r = who.request("POST", path, body)
        check(f"越权：{who.p['name']} 调 {path} 被拒", r["code"] == 403, str(r))
    r = Staff.raw("GET", "/status", "", {})
    check("网关运维接口仍要本地口令", r["code"] == 401, str(r))

    # 营业
    ob = cash.post("/local/staff/open", {"roomId": str(room_b), "guestCount": 3})
    check("收银员离线开台 B", ob["mode"] == "OFFLINE", str(ob))
    ref = ob["sessionRef"]
    o1 = waiter.post("/local/staff/order", {"sessionRef": ref, "lines": [{"skuId": str(beer_sku), "quantity": 2}]})
    check("服务员离线代客点单", o1["order"]["totalAmount"] == 3000, str(o1))
    body = {"sessionRef": ref, "seatId": str(seats_b[0]), "itemId": str(foot["id"])}
    if os.environ.get("STAFF_UI_SMOKE"):  # 界面冒烟已经派过钟，轮钟顺序变了：点名 001，后面的步骤才接得上
        clk = cash.post("/local/staff/clock/dispatch", dict(body, dispatchType="DESIGNATED", technicianId=str(T["001"])))
        check("收银员派钟（点钟 001）", str(clk["technicianId"]) == str(T["001"]), str(clk))
    else:
        clk = cash.post("/local/staff/clock/dispatch", body)
        check("收银员派钟（轮钟 = 001）", str(clk["technicianId"]) == str(T["001"]) and clk["dispatchType"] == "ROTATION", str(clk))
    r = tech2.request("POST", "/local/staff/clock/start", {"orderId": clk["id"], "idempotencyKey": "other-tech-1"})
    check("002 不能上 001 的钟", r["code"] == 403, str(r))
    tech.post("/local/staff/clock/start", {"orderId": clk["id"]})
    my = tech.get("/local/staff/state")["my"]
    check("技师 001 上钟，我的钟显示包房与剩余时间", my["currentClock"]["status"] == "IN_SERVICE" and my["currentClock"]["roomName"], str(my))
    ext = tech.post("/local/staff/clock/extend", {"orderId": clk["id"], "units": 1})
    check("技师发起加钟：返回店内确认地址与二维码点阵", ext["confirmUrl"].startswith(base.GUEST_URL) and len(ext["qr"]) >= 21, str(ext)[:200])
    r = guest_post("/admin-api/clock/customer/extension/confirm", {"token": ext["token"]}, None)
    check("顾客在店内确认加钟", r["code"] == 0, str(r))
    check("二维码页看到已确认", tech.get("/local/staff/clock/extension?ref=" + ext["extension"]["ref"])["applied"])
    r = cash.request("POST", "/local/staff/settle", {"sessionRef": ref, "atMs": int(time.time() * 1000), "expectedDue": 1, "idempotencyKey": "early-settle"})
    check("有未下钟的钟不能结账", r["code"] == 409, str(r))
    cash.post("/local/staff/clock/finish", {"orderId": clk["id"]})
    cash.post("/local/staff/call/done", {"id": str(online_call["callId"])})
    check("断网前顾客的呼叫在员工页完成", not cash.get("/local/staff/state")["calls"])
    bill = cash.get("/local/staff/bill?ref=" + ref)
    due = bill["due"]["remaining"]
    check("账单：啤酒 2 + 足疗 2 钟 + 房费", due == 3000 + 39600 + bill["due"]["roomFee"], str(bill["due"]))
    pay = {"sessionRef": ref, "atMs": bill["atMs"], "expectedDue": due, "idempotencyKey": "pay-" + uuid.uuid4().hex}
    p1 = cash.post("/local/staff/settle", pay)
    p2 = cash.post("/local/staff/settle", pay)
    check("收现金结清；重复提交返回同一结果", p1["status"] == "CLOSED" and p1["paid"] == due and p1 == p2, str(p1))
    pending = cash.get("/local/staff/state")["pending"]
    # 开台、点单 ×2（顾客 + 服务员）、派钟、上钟、加钟、确认、下钟、呼叫完成、结账、收款
    check("待同步 11 条", pending == 11, str(pending))

    print("== 4. 恢复：自动重放，操作人是实际操作的员工")
    proxy.set(True)
    st = wait_until("自动同步完成", lambda: (lambda s: s if s["online"] and s["pending"] == 0 else None)(cash.get("/local/staff/state")), timeout=40)
    check("没有被云端拒绝的命令", st["rejected"] == 0, str(st["rejected"]))
    con = sqlite3.connect(f"file:{os.path.join(work, 'gateway.db')}?mode=ro", uri=True)
    sid = con.execute("SELECT cloud_id FROM sessions WHERE ref=?", (ref,)).fetchone()[0]
    con.close()
    det = api("GET", f"/trade/session/get?id={sid}")
    pays = det["payments"]
    check("云端账单已结清，金额与员工收的一致", det["bill"]["status"] == "PAID" and det["bill"]["amountDue"] == due and
          [p["amount"] for p in pays] == [due], str(det["bill"]))
    check("云端开台人、收款人 = 收银员（不是网关配置的老板账号）", det["session"]["creator"] == str(cashier_id)
          and pays[0]["creator"] == str(cashier_id), f"{det['session'].get('creator')} {pays[0].get('creator')}")
    orders = api("GET", f"/service/order/list-by-session?sessionId={sid}")
    check("云端点单人 = 服务员", len(orders) == 1 and str(orders[0]["order"]["operatorUserId"]) == str(waiter_id), str(orders)[:300])
    lst = api("GET", f"/clock/order/list?sessionId={sid}")
    clock_order = [x for x in lst if str(x.get("sessionId")) == str(sid)][0]
    check("云端派钟人 = 收银员，加钟计费 2 个钟", str(clock_order["operatorUserId"]) == str(cashier_id) and clock_order["billAmount"] == 39600,
          str(clock_order)[:300])
    rep = api("GET", f"/edge/offline-report?businessDate={base.cloud_biz(api, sid)}")
    who = {c["commandType"]: (str(c["operatorUserId"]), c["operatorName"]) for c in rep["commands"] if c.get("operatorUserId")}
    tech_user = who["CLOCK_START"][0]
    check("离线日报逐条显示操作人", who["OPEN"] == (str(cashier_id), "收银小王") and who["SETTLE"][0] == who["PAY"][0] == str(cashier_id)
          and who["SVC_ORDER"] == (str(waiter_id), "服务员小李") and who["CLOCK_EXTEND"][0] == tech_user
          and tech_user not in (str(cashier_id), str(waiter_id)) and who["SVC_CALL_DONE"][0] == str(cashier_id), str(who))
    calls = [c for c in api("GET", f"/service/call/list?businessDate={base.cloud_biz(api, a['cloudId'])}") if str(c["id"]) == str(online_call["callId"])]
    check("云端呼叫已完成，处理人 = 收银员", calls[0]["status"] == "DONE" and str(calls[0]["doneBy"]) == str(cashier_id), str(calls))

    print("== 5. 联网时在员工页操作：立即重放，仍是本人")
    wait_until("网关重新持有租约", lambda: status()["lease"]["haveLease"], timeout=30)
    oc = cash.post("/local/staff/open", {"roomId": str(rooms[2]), "guestCount": 1})
    st = wait_until("几秒内同步到云端", lambda: (lambda s: s if s["pending"] == 0 else None)(cash.get("/local/staff/state")), timeout=10)
    con = sqlite3.connect(f"file:{os.path.join(work, 'gateway.db')}?mode=ro", uri=True)
    sid = con.execute("SELECT cloud_id FROM sessions WHERE ref=?", (oc["sessionRef"],)).fetchone()[0]
    con.close()
    check("云端开台人 = 收银员", api("GET", f"/trade/session/get?id={sid}")["session"]["creator"] == str(cashier_id))
    check("网关命令哈希链完整", status()["hashChainOk"])


def guest_post(path, body, pass_):
    h = {"Content-Type": "application/json"}
    if pass_:
        h["X-Guest-Pass"] = pass_
    return Staff.raw("POST", path, json.dumps(body), h)


def ui_smoke(tenant, store, rooms, T, cash):
    """界面冒烟：浏览器经一个可切断的站点访问后台 / 技师端，脚本通过控制端口同时切断网关的网络"""
    root = base.ROOT
    env = dict(os.environ, CLOUD=base.CLOUD, GW_URL=base.GUEST_URL, GW_LOCAL=base.GW, TENANT_ID=str(tenant), STORE_ID=str(store),
               TENANT_NAME=f"离线钟房{SUFFIX}", CASHIER=f"cash{SUFFIX}", STAFF_PASSWORD="Staff@12345", TECH=f"t002{SUFFIX}",
               TECH_PASSWORD="Tech@12345", BOSS=f"boss{SUFFIX}", BOSS_PASSWORD="Boss@12345", CONTROL=f"http://127.0.0.1:{CONTROL_PORT}")
    only = os.environ.get("STAFF_UI_ONLY", "")
    for d, script in (("frontend/admin", "smoke/offline-switch-smoke.cjs"), ("frontend/miniapp", "smoke/offline-tech-smoke.cjs")):
        if only and only not in script:
            continue
        print(f"== 界面冒烟 {script}")
        subprocess.run(["node", script], cwd=os.path.join(root, d), env=env, check=True)
        proxy.set(True)
        wait_until("网关恢复在线、全部同步", lambda: (lambda s: s["online"] and s["pending"] == 0)(cash.get("/local/staff/state")), timeout=40)
        check(f"界面冒烟 {script}", True)


CONTROL_PORT = PROXY_PORT + 1


def control_server():
    """界面冒烟用：GET /cut、/restore 切断 / 恢复网关的网络"""
    from http.server import BaseHTTPRequestHandler, HTTPServer

    class H(BaseHTTPRequestHandler):
        def do_GET(self):
            proxy.set(self.path != "/cut")
            self.send_response(200)
            self.end_headers()
            self.wfile.write(b"ok")

        def log_message(self, *a):
            pass

    threading.Thread(target=HTTPServer(("127.0.0.1", CONTROL_PORT), H).serve_forever, daemon=True).start()


def patch(cfg):
    cfg["cloud"]["baseUrl"] = f"http://127.0.0.1:{PROXY_PORT}"
    cfg["cloud"]["timeoutMs"] = 5000
    cfg["listen"] = f"0.0.0.0:{base.GW_PORT}"
    cfg["localApiToken"] = LOCAL_TOKEN


if __name__ == "__main__":
    proxy = CutProxy(PROXY_PORT, base.CLOUD)
    proxy.start()
    control_server()
    try:
        base.main(run, patch)
    except AssertionError as e:
        print(f"\n{e}")
        print(f"已通过 {len(base.PASSED)} 项")
        sys.exit(1)
