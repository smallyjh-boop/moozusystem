#!/usr/bin/env python3
"""
E3 门店网关离线扩展到钟房与点单（正式网关 gateway/ + 后端）：

  1. 准备：品牌、门店（KTV 包房带客位）、提成规则、服务项目、两名技师（上班排队）、菜单、网关设备
  2. 网关取得租约（在线）：员工 / 技师直连云端写钟房、点单 → 被租约守卫拒绝；经网关（与云端同路径）在线转发成功；
     顾客 4G 扫码点单（网关心跳新鲜）照常成功，网关把这条明细镜像到本地
  3. 断网：顾客 4G 扫码点单 → 被拒（门店离线营业中）；网关本地：开台、轮钟派钟（本地队列）、技师端报钟上钟、
     发起加钟（网关本地确认码）→ 顾客在店内网关确认、下钟（含在线派的钟）、员工点单（本地打印出品单）、
     店内扫码点单（凭断网点单凭证 X-Guest-Pass，G1：无凭证 / 别房凭证 / 篡改被拒）、呼叫 / 完成、现金结账；
     G2：顾客 4G 扫码时云端下发网关店内地址（网关随设备通道上报，只给私网地址），用它 + 凭证下单；
     同一幂等键在线已成功的单再经网关下单识别为重复（不重复记账 / 打印）；断网后才开台的 B 房顾客 4G 扫码拿到
     包房级凭证（会话 LOCAL）下单成功；云端已有会话的 A 房用包房级凭证被拒；没开台的 C 房被拒
  G3：出品单不重复打印——在线点单云端出品单经设备通道下发网关打印（D 房 d-online 只打一张）；断网瞬间顾客在线点单
     其实已成功（late-online）、网关还没镜像 → 顾客端同一幂等键转网关下单，网关本地打印，恢复后云端同键出品单到达被识别为
     已打印（网关打印记录 skipped=1），打印机上该键只有一张；顾客断网呼叫经店内网关（凭证、只能本房、连按合并），
     员工经网关呼叫列表看到 → 完成，打印呼叫单提醒
  4. 恢复：网关按序重放 → 云端钟单（技师、派钟类型、上下钟时间、加钟、计费）、提成、点单（出品单不重打、标记网关已打印）、
     呼叫、账单与网关本地一致，命令全部 OK 且无"应收不一致"；同一批命令再上传全部按幂等键去重；网关哈希链完整

顾客确认加钟（离线）：网关生成一次性确认码（只存摘要），确认页在店内网关上（顾客手机连店内 Wi-Fi 扫技师端二维码），
恢复后重放"发起 + 确认"两条命令，云端按网关记录的确认时间确认（渠道 GATEWAY）。

前提：后端已启动（默认 http://127.0.0.1:48096，租约 15 秒、顾客写入新鲜窗口 5 秒），例如：
  DRILL_PORT=48096 DRILL_DB=moozu_g2 DRILL_REDIS_DB=10 DRILL_CUSTOMER_FRESH_MS=5000 backend/scripts/e2e/start_offline_drill_server.sh
用法：BASE_URL=http://127.0.0.1:48096 python3 -I backend/scripts/e2e/offline_clock_service_e2e.py
"""
import base64
import datetime
import hashlib
import hmac
import json
import os
import random
import signal
import sqlite3
import string
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
import uuid

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
CLOUD = os.environ.get("BASE_URL", "http://127.0.0.1:48096")
BASE = CLOUD + "/admin-api"
SECRET = os.environ.get("MOOZU_EDGE_SECRET", "dev-only-edge-secret")
GW_PORT = int(os.environ.get("GW_PORT", "48196"))
GW = f"http://127.0.0.1:{GW_PORT}"
# 网关店内访问地址（G2）：演练机没有私网网卡，配置一个私网地址让网关上报；测试时把它换回本机地址访问
GUEST_HOST = "http://10.77.0.1"
GUEST_URL = f"{GUEST_HOST}:{GW_PORT}"
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []
LOCAL_TOKEN = "e3-local-" + uuid.uuid4().hex

STORE_LEASE_HELD_BY_GATEWAY = 1_102_000_000

STORE_MENUS = [900000, 900001, 900002, 900003, 900010, 900011, 900012, 900013, 900020, 900021, 900022, 900023,
               900030, 900031, 900032, 900140, 900141, 900142]
TRADE_MENUS = [900100, 900101, 900102, 900103, 900104, 900110, 900111, 900120, 900130, 900131, 900143, 900144]
CLOCK_MENUS = [900300, 900301, 900302, 900310, 900311, 900320, 900321, 900322, 900323, 900324, 900330, 900340, 900341]
SERVICE_MENUS = [901000, 901001, 901002, 901003, 901010, 901011, 901012, 901020, 901021, 901030, 901031,
                 901032, 901040, 901041, 901042, 901050, 901051, 901052, 901053, 901054]
APP_MENUS = [901400, 901401, 901402]
DEVICE_MENUS = list(range(900800, 900809))
EDGE_MENUS = [900200, 900201, 900202]
TECH_MENUS = [900300, 900330]


def http(method, url, headers=None, body=None):
    h = {"Content-Type": "application/json"}
    h.update(headers or {})
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method, headers=h)
    try:
        with urllib.request.urlopen(req, timeout=60) as resp:
            r = json.loads(resp.read())
    except urllib.error.HTTPError as e:
        raise AssertionError(f"{method} {url} HTTP {e.code}: {e.read().decode()[:300]}")
    return r.get("code"), r.get("data"), r.get("msg")


def check(name, condition, detail=""):
    if not condition:
        raise AssertionError(f"失败：{name} {detail}")
    PASSED.append(name)
    print(f"  ✓ {name}")


def wait_until(desc, fn, timeout=60, interval=0.5):
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        try:
            last = fn()
        except Exception as e:  # noqa: BLE001
            last = e
        if last and not isinstance(last, Exception):
            return last
        time.sleep(interval)
    raise AssertionError(f"等待超时：{desc}（最后一次：{last}）")


def key():
    return uuid.uuid4().hex


def sign_headers(store, gateway_id, token, method, path):
    ts = int(time.time() * 1000)
    uri = "/admin-api" + path.split("?")[0]
    text = f"{gateway_id}\n{store}\n{token}\n{ts}\n{method.upper()}\n{uri}"
    sig = hmac.new(SECRET.encode(), text.encode(), hashlib.sha256).hexdigest()
    return {"X-Gateway-Id": gateway_id, "X-Gateway-Ts": str(ts), "X-Lease-Token": str(token), "X-Gateway-Sign": sig}


def main(run_fn=None, cfg_patch=None):
    """run_fn / cfg_patch：别的演练（offline_staff_e2e.py）复用同一套准备，换掉断网后的步骤、改网关配置"""
    print(f"== 1. 准备（后缀 {SUFFIX}），云端 {CLOUD}")
    platform = http("POST", BASE + "/system/auth/login", {"tenant-id": "1"},
                    {"username": "admin", "password": "admin123"})[1]["accessToken"]

    def call(method, path, token, tenant, store=None, body=None, extra=None, expect=0):
        h = {"tenant-id": str(tenant)}
        if token:
            h["Authorization"] = "Bearer " + token
        if store:
            h["store-id"] = str(store)
        h.update(extra or {})
        url = (CLOUD + path) if path.startswith("/app-api/") else BASE + path
        code, data, msg = http(method, url, h, body)
        if expect is not None and code != expect:
            raise AssertionError(f"{method} {path} 期望 code={expect}，实际 code={code} msg={msg}")
        return data if expect is not None else (code, data, msg)

    http("POST", BASE + "/trade/debug/clock/reset", {"tenant-id": "1", "Authorization": "Bearer " + platform})
    base_menus = call("GET", "/system/tenant-package/get?id=111", platform, 1)["menuIds"]
    menus = set(base_menus) | set(STORE_MENUS + TRADE_MENUS + CLOCK_MENUS + SERVICE_MENUS + APP_MENUS + DEVICE_MENUS
                                  + EDGE_MENUS) | {901700, 901701}
    package_id = call("POST", "/system/tenant-package/create", platform, 1, body={
        "name": f"离线钟房-{SUFFIX}", "status": 0, "menuIds": sorted(menus)})
    tenant = call("POST", "/system/tenant/create", platform, 1, body={
        "name": f"离线钟房{SUFFIX}", "contactName": "老板", "contactMobile": "13800000031", "status": 0,
        "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
        "username": f"boss{SUFFIX}", "password": "Boss@12345"})

    def login(u, p):
        return call("POST", "/system/auth/login", None, tenant, body={"username": u, "password": p})["accessToken"]

    boss = login(f"boss{SUFFIX}", "Boss@12345")
    entity = call("POST", "/store/legal-entity/save", boss, tenant, body={"name": "离线钟房公司", "entityType": 1})
    store = call("POST", "/store/store/setup", boss, tenant, body={
        "legalEntityId": entity, "code": "E3", "name": "离线钟房店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 4, "seatCount": 2}]}]})
    rooms = [r["id"] for r in call("GET", "/store/room/list", boss, tenant, store)]
    room_a, room_b = rooms[0], rooms[1]
    seats_a = [s["id"] for s in call("GET", f"/store/room/seat-list?roomId={room_a}", boss, tenant, store)]
    seats_b = [s["id"] for s in call("GET", f"/store/room/seat-list?roomId={room_b}", boss, tenant, store)]

    def api(method, path, body=None, token=None, expect=0, extra=None):
        return call(method, path, token or boss, tenant, store, body, extra, expect)

    rule = {"ruleId": "e3-commission", "version": 1, "effectiveFrom": "2026-01-01T00:00:00+08:00",
            "kind": "COMMISSION", "currency": "CNY",
            "levelTable": [{"level": "JUNIOR", "coefficientBps": 2000}, {"level": "SENIOR", "coefficientBps": 3000},
                           {"level": "MASTER", "coefficientBps": 4000}],
            "expressions": {"commission": "itemPrice * coefficientBps / 10000 + (requested ? 1500 : 0)"}}
    call("POST", "/trade/rule/publish", boss, tenant, body=rule)
    foot = api("POST", "/clock/item/save", {"code": "FOOT60", "name": "足疗 60 分钟", "category": "FOOT",
                                            "durationMinutes": 60, "price": 19800, "currency": "CNY",
                                            "commissionRuleId": "e3-commission"})
    tech_role = call("POST", "/system/role/create", boss, tenant, body={"name": "技师", "code": f"tech_{SUFFIX}", "sort": 2, "status": 0})
    call("POST", "/system/permission/assign-role-menu", boss, tenant, body={"roleId": tech_role, "menuIds": TECH_MENUS})
    T, TOK = {}, {}
    for no, level in (("001", "SENIOR"), ("002", "JUNIOR")):
        uid = call("POST", "/system/user/create", boss, tenant, body={
            "username": f"t{no}{SUFFIX}", "nickname": f"技师{no}", "password": "Tech@12345"})
        call("POST", "/system/permission/assign-user-role", boss, tenant, body={"userId": uid, "roleIds": [tech_role]})
        call("POST", "/store/staff/assign", boss, tenant, body={"storeId": store, "userId": uid, "staffRole": "TECHNICIAN"})
        view = api("POST", "/clock/technician/save", {"userId": uid, "techNo": no, "name": f"{no}号", "level": level,
                                                      "skillItemIds": [foot["id"]]})
        T[no] = int(view["technician"]["id"])
        TOK[no] = login(f"t{no}{SUFFIX}", "Tech@12345")
        api("POST", "/clock/rotation/work-status", {"technicianId": T[no], "workStatus": "IDLE"})
        time.sleep(0.05)  # 001 先排队
    cat = call("POST", "/service/menu/category/save", boss, tenant, body={"name": "酒水", "sort": 1, "status": 0})
    beer = call("POST", "/service/menu/product/save", boss, tenant, body={
        "categoryId": cat["id"], "code": "BEER", "name": "啤酒", "unit": "瓶", "station": "BAR", "currency": "CNY",
        "specs": [{"specName": "单瓶", "price": 1500}]})
    fruit = call("POST", "/service/menu/product/save", boss, tenant, body={
        "categoryId": cat["id"], "code": "FRUIT", "name": "果盘", "station": "KITCHEN", "currency": "CNY",
        "specs": [{"specName": "标准", "price": 6800}]})
    beer_sku, fruit_sku = beer["skus"][0]["id"], fruit["skus"][0]["id"]
    gw_dev = api("POST", "/device/register", {"deviceCode": f"gw-{SUFFIX}", "deviceType": "GATEWAY", "name": "前台网关"})
    check("准备：品牌、门店、提成规则、服务项目、2 名技师上班排队、菜单、网关设备", len(T) == 2 and len(seats_b) == 2)

    # ---------- 网关 ----------
    work = tempfile.mkdtemp(prefix="e3-gateway-")
    binary = os.path.join(work, "moozu-gateway")
    subprocess.run(["go", "build", "-o", binary, "./cmd/moozu-gateway"], cwd=os.path.join(ROOT, "gateway"),
                   env=dict(os.environ, GOTOOLCHAIN="local"), check=True)
    printer_path = os.path.join(work, "printer-bar.escpos")
    cfg = {
        "cloud": {"baseUrl": CLOUD, "tenantId": str(tenant), "storeId": str(store), "token": boss,
                  "deviceCode": gw_dev["deviceCode"], "deviceSecret": gw_dev["secret"], "edgeSharedSecret": SECRET,
                  "timeoutMs": 10000},
        "lease": {"enabled": True, "heartbeatMs": 2000, "reacquireDelayMs": 3000},
        "channel": {"pollWaitMs": 2000, "heartbeatMs": 2000},
        "printers": [{"deviceCode": "printer-bar", "driver": "sim-file", "path": printer_path}],
        "rooms": [{"id": str(r), "roomType": "KTV_MEDIUM"} for r in rooms],
        "ops": {"ticketPrinter": "printer-bar", "catalogRefreshMs": 1500, "guestBaseUrl": GUEST_URL},
        "dataDir": work,
        # 与生产一致：监听全部网卡 + 本地口令（回环监听、无口令漏掉过 S16）；演练接口显式打开
        "listen": f"0.0.0.0:{GW_PORT}", "localApiToken": LOCAL_TOKEN, "debugApi": True,
    }
    if cfg_patch:
        cfg_patch(cfg)
    cfg_path = os.path.join(work, "gateway.json")
    with open(cfg_path, "w") as f:
        json.dump(cfg, f)
    log = open(os.path.join(work, "gateway.log"), "w")
    proc = subprocess.Popen([binary, "-config", cfg_path], stdout=log, stderr=subprocess.STDOUT)
    print(f"   网关 pid={proc.pid}，目录 {work}")
    try:
        (run_fn or run)(api, call, tenant, store, boss, T, TOK, foot, rooms, room_a, room_b, seats_a, seats_b, beer_sku, fruit_sku,
            gw_dev, work, printer_path)
    finally:
        proc.send_signal(signal.SIGTERM)
        try:
            proc.wait(10)
        except subprocess.TimeoutExpired:
            proc.kill()
        log.close()
        print(f"   （网关日志：{os.path.join(work, 'gateway.log')}）")
    print(f"\n全部通过：{len(PASSED)} 项")


def run(api, call, tenant, store, boss, T, TOK, foot, rooms, room_a, room_b, seats_a, seats_b, beer_sku, fruit_sku,
        gw_dev, work, printer_path):
    def lget(path):
        req = urllib.request.Request(GW + path, headers={"Authorization": "Bearer " + LOCAL_TOKEN})
        with urllib.request.urlopen(req, timeout=30) as r:
            return json.loads(r.read())

    def lpost(path, body=None, headers=None):
        req = urllib.request.Request(GW + path, data=json.dumps(body or {}).encode(), method="POST",
                                     headers=dict({"Content-Type": "application/json", "Authorization": "Bearer " + LOCAL_TOKEN},
                                                  **(headers or {})))
        with urllib.request.urlopen(req, timeout=30) as r:
            return json.loads(r.read())

    def gw(method, path, body=None, token=None, expect=0):
        """网关上与云端同路径的接口（CommonResult）"""
        h = {"tenant-id": str(tenant), "store-id": str(store)}
        if token:
            h["Authorization"] = "Bearer " + token
        code, data, msg = http(method, GW + path, h, body)
        if expect is not None and code != expect:
            raise AssertionError(f"网关 {method} {path} 期望 code={expect}，实际 code={code} msg={msg}")
        return data if expect is not None else (code, data, msg)

    def via_guest_url(url, path, body=None, headers=None):
        """顾客手机按云端下发的店内地址访问网关（演练机上换成本机地址）"""
        assert url.startswith(GUEST_HOST), url
        target = "http://127.0.0.1" + url[len(GUEST_HOST):] + path
        req = urllib.request.Request(target, data=json.dumps(body or {}).encode() if body is not None else None,
                                     method="POST" if body is not None else "GET",
                                     headers=dict({"Content-Type": "application/json"}, **(headers or {})))
        with urllib.request.urlopen(req, timeout=30) as r:
            return json.loads(r.read())

    def pass_fields(p):
        body = p.split(".")[0]
        return base64.urlsafe_b64decode(body + "=" * (-len(body) % 4)).decode().split("|")

    def order_detail(oid):
        return api("GET", f"/clock/order/get?id={oid}")

    print("== 2. 网关在线持租约：直连写入被拒、经网关转发成功、顾客 4G 照常")
    wait_until("网关启动并取得租约", lambda: lget("/status")["lease"]["haveLease"], timeout=30)
    wait_until("网关拉到目录（服务项目、技师队列、菜单）", lambda: len(lget("/local/ops/sync")) and len(
        gw("GET", "/admin-api/clock/item/list", token=boss)) == 1, timeout=20)
    a = lpost("/pos/open", {"roomId": room_a, "guestCount": 2})
    check("经网关开台 A（在线）", a["mode"] == "ONLINE" and a.get("cloudId"), str(a))
    code = api("POST", "/clock/order/dispatch", {"sessionId": a["cloudId"], "seatId": seats_a[0], "itemId": foot["id"],
                                                 "idempotencyKey": key()}, expect=None)[0]
    check("网关持租约：员工直连云端派钟被拒（钟房写接口进租约守卫）", code == STORE_LEASE_HELD_BY_GATEWAY, str(code))
    code = api("POST", "/service/order/place", {"sessionId": a["cloudId"], "lines": [{"skuId": beer_sku, "quantity": 1}],
                                                "idempotencyKey": key()}, expect=None)[0]
    check("网关持租约：员工直连云端点单被拒", code == STORE_LEASE_HELD_BY_GATEWAY, str(code))
    code = api("POST", "/clock/tech/work-status", {"workStatus": "RESTING"}, token=TOK["001"], expect=None)[0]
    check("网关持租约：技师端直连云端报钟 / 排钟被拒", code == STORE_LEASE_HELD_BY_GATEWAY, str(code))

    oa = gw("POST", "/admin-api/clock/order/dispatch", {"sessionId": a["cloudId"], "seatId": seats_a[0],
                                                        "itemId": foot["id"], "idempotencyKey": "clk-a-" + key()}, token=boss)
    check("经网关派钟（在线转发，轮钟按云端队列派给 001）", str(oa["technicianId"]) == str(T["001"])
          and oa["dispatchType"] == "ROTATION" and oa["status"] == "DISPATCHED", str(oa))
    st = gw("POST", f"/admin-api/clock/tech/report-start?orderId={oa['id']}", token=TOK["001"])
    check("技师 001 经网关报钟上钟（在线，网关记住技师令牌）", st["status"] == "IN_SERVICE")
    my2 = gw("GET", "/admin-api/clock/tech/my", token=TOK["002"])
    check("技师 002 经网关看我的钟（在线，网关记住技师令牌）", str(my2["technicianId"]) == str(T["002"]))
    # 顾客 4G：扫包房码 → room-token → 云端点单（网关心跳新鲜，放行）
    scene = api("POST", "/app/scene/room", {"roomId": room_a})["scene"]
    guest = wait_until("网关上报店内访问地址后扫码进入能拿到", lambda: (lambda g: g if g.get("offlineGatewayUrl") else None)(
        call("POST", "/app-api/customer/room/enter", None, tenant, body={"scene": scene})), timeout=20)
    check("G2：扫包房码进入同时下发签凭证网关的店内地址（私网，网关随设备通道上报）",
          guest["offlineGatewayUrl"] == GUEST_URL and not guest.get("offlineOnly") and not guest.get("offlineRoomPass"),
          json.dumps({k: guest.get(k) for k in ("offlineGatewayUrl", "offlineOnly", "offlineRoomPass")}))
    gt = {"room-token": guest["roomToken"]}
    offline_pass = guest.get("offlinePass") or ""
    parts = offline_pass.split(".")
    check("扫包房码进入：门店登记了网关 → 返回断网点单凭证（base64url，含租户 / 门店 / 网关 / 会话 / 包房 / 过期）",
          len(parts) == 2 and base64.urlsafe_b64decode(parts[0] + "=" * (-len(parts[0]) % 4)).decode().split("|")[:6]
          == ["v1", str(tenant), str(store), gw_dev["deviceCode"], str(a["cloudId"]), str(room_a)], offline_pass)
    go = call("POST", "/service/guest/order", None, tenant, body={"lines": [{"skuId": fruit_sku, "quantity": 1}],
                                                                   "idempotencyKey": "g1"}, extra=gt)
    check("网关在线（心跳新鲜）：顾客 4G 扫码点单照常成功", go["totalAmount"] == 6800)
    # 顾客在线点单其实成功了（顾客端以为超时），稍后断网又用同一幂等键经网关下单：不能重复
    dup = call("POST", "/service/guest/order", None, tenant, body={"lines": [{"skuId": beer_sku, "quantity": 1}],
                                                                    "idempotencyKey": "dup-online"}, extra=gt)
    check("G2：顾客在线点单成功（幂等键 dup-online）", dup["totalAmount"] == 1500)
    lget("/local/ops/sync")
    con = sqlite3.connect(f"file:{os.path.join(work, 'gateway.db')}?mode=ro", uri=True)
    n = con.execute("SELECT COUNT(*) FROM items WHERE session_ref=? AND name LIKE '果盘%'", (a["sessionRef"],)).fetchone()[0]
    check("网关把顾客在云端的点单镜像到本地账单（离线结账应收完整）", n == 1, str(n))
    con.close()

    # G3：D 房（经网关在线开台，不在断网时结账）：顾客在线点单的云端出品单经设备通道下发网关打印
    room_d = rooms[3]
    d = lpost("/pos/open", {"roomId": room_d, "guestCount": 2})
    check("G3：经网关开台 D（在线）", d["mode"] == "ONLINE" and d.get("cloudId"), str(d))
    scene_d = api("POST", "/app/scene/room", {"roomId": room_d})["scene"]
    guest_d = call("POST", "/app-api/customer/room/enter", None, tenant, body={"scene": scene_d})
    gtd, pass_d = {"room-token": guest_d["roomToken"]}, guest_d["offlinePass"]
    call("POST", "/service/guest/order", None, tenant, body={"lines": [{"skuId": beer_sku, "quantity": 1}],
                                                             "idempotencyKey": "d-online"}, extra=gtd)
    mark_d_online = f"#svc-g:{d['cloudId']}:d-online-BAR"
    wait_until("云端出品单经设备通道到网关打印", lambda: printed_count(printer_path, mark_d_online) == 1, timeout=20)
    tk = wait_until("网关回报后云端出品单标记已打印", lambda: (lambda x: x if len(x) == 1 and x[0]["status"] == "PRINTED" else None)(
        [t for t in api("GET", "/service/ticket/list") if str(t["roomId"]) == str(room_d)]), timeout=20)
    check("G3：在线点单的云端出品单经网关打印（网关打印机一张，网关回报后云端出品单标记已打印）",
          printed_count(printer_path, mark_d_online) == 1 and tk[0]["printerRef"].startswith("svct-"), str(tk)[:300])

    print("== 3. 断网：顾客 4G 被拒；网关本地派钟 / 上钟 / 加钟 / 确认 / 下钟 / 点单 / 呼叫 / 结账")
    lpost("/debug/network", {"up": False})
    # G3：断网瞬间（网关心跳还新鲜）顾客在线点单其实成功了，但网关已收不到云端出品单、也没镜像这张单
    late = call("POST", "/service/guest/order", None, tenant, body={"lines": [{"skuId": beer_sku, "quantity": 1}],
                                                                     "idempotencyKey": "late-online"}, extra=gtd)
    check("G3：断网瞬间顾客在线点单云端已成功（顾客端以为超时）", late["totalAmount"] == 1500, str(late))
    time.sleep(6.5)  # 超过顾客写入新鲜窗口（5 秒），但在租约有效期（15 秒）内
    code = call("POST", "/service/guest/order", None, tenant, body={"lines": [{"skuId": beer_sku, "quantity": 1}],
                                                                     "idempotencyKey": "g2"}, extra=gt, expect=None)[0]
    check("网关断网（心跳不新鲜）：顾客 4G 扫码点单被拒（门店离线营业中，请到前台）", code == STORE_LEASE_HELD_BY_GATEWAY, str(code))
    code = call("POST", "/service/guest/call", None, tenant, body={"callType": "WATER"}, extra=gt, expect=None)[0]
    check("网关断网：顾客 4G 呼叫被拒", code == STORE_LEASE_HELD_BY_GATEWAY, str(code))
    code = api("POST", f"/clock/order/finish?orderId={oa['id']}", expect=None)[0]
    check("租约有效期内：云端直连下钟被拒（防止两边各写一份）", code == STORE_LEASE_HELD_BY_GATEWAY, str(code))

    b = lpost("/pos/open", {"roomId": room_b, "guestCount": 2})
    check("离线开台 B", b["mode"] == "OFFLINE")
    ob = gw("POST", "/admin-api/clock/order/dispatch", {"sessionRef": b["sessionRef"], "seatId": seats_b[0],
                                                        "itemId": foot["id"]}, token=boss)
    check("离线轮钟：网关按本地队列派给空闲的 002", ob["mode"] == "OFFLINE" and ob["technicianId"] == T["002"]
          and ob["dispatchType"] == "ROTATION", str(ob))
    code = gw("POST", f"/admin-api/clock/tech/report-start?orderId={ob['ref']}", token=TOK["001"], expect=None)[0]
    check("离线：技师 001 不能报 002 的钟", code == 403, str(code))
    sb = gw("POST", f"/admin-api/clock/tech/report-start?orderId={ob['ref']}", token=TOK["002"])
    check("离线：技师 002 报钟上钟（本地计时，到点时间 = 上钟 + 60 分钟）",
          sb["status"] == "IN_SERVICE" and sb["plannedEndAtUtc"] - sb["startedAtUtc"] == 3600_000)
    ext = gw("POST", "/admin-api/clock/tech/request-extension", {"orderId": ob["ref"], "units": 1,
                                                                 "idempotencyKey": "ext-b-" + key()}, token=TOK["002"])
    check("离线发起加钟：网关本地生成一次性确认码与店内确认页", ext["mode"] == "OFFLINE" and not ext["applied"]
          and len(ext["token"]) == 32 and ext["confirmUrl"].startswith(GUEST_URL + "/local/clock/confirm?token="), str(ext))
    page = urllib.request.urlopen(ext["confirmUrl"].replace(GUEST_HOST, "http://127.0.0.1"), timeout=10).read().decode()
    check("店内确认页可打开（顾客手机连店内 Wi-Fi）", "确认加钟" in page)
    code = gw("POST", "/admin-api/clock/customer/extension/confirm", {"token": "x" * 32}, expect=None)[0]
    check("错误确认码被拒", code == 404, str(code))
    cf = gw("POST", "/admin-api/clock/customer/extension/confirm", {"token": ext["token"]})
    check("顾客在店内网关确认加钟（离线），到点时间顺延", cf["status"] == "CONFIRMED" and cf["units"] == 1
          and cf["plannedEndAtUtc"] - sb["startedAtUtc"] == 7200_000, str(cf))
    fa = gw("POST", f"/admin-api/clock/tech/report-finish?orderId={oa['id']}", token=TOK["001"])
    check("离线：技师 001 下钟（在线派的钟），本地按 1 个钟计费", fa["mode"] == "OFFLINE" and fa["billAmount"] == 19800, str(fa))
    so = gw("POST", "/admin-api/service/order/place", {"sessionRef": b["sessionRef"], "remark": "冰的",
                                                       "lines": [{"skuId": beer_sku, "quantity": 2}]}, token=boss)
    check("离线员工点单：按网关缓存菜单报价", so["mode"] == "OFFLINE" and so["order"]["totalAmount"] == 3000, str(so))
    with open(printer_path, "rb") as f:
        printed = f.read().decode("utf-8", "ignore")
    check("离线出品单在店内打印（ESC/POS）", "出品单 BAR" in printed and "啤酒" in printed and "冰的" in printed)
    guest_line = [{"skuId": fruit_sku, "quantity": 1}]
    r = lpost("/local/guest/order", {"roomId": room_a, "lines": guest_line, "idempotencyKey": "gx-" + key()})
    check("离线店内扫码点单：不带断网点单凭证被拒（G1）", r["code"] == 401 and "凭证" in r["msg"], str(r))
    r = lpost("/local/guest/order", {"roomId": room_b, "lines": guest_line, "idempotencyKey": "gx-" + key()},
              headers={"X-Guest-Pass": offline_pass})
    check("离线店内扫码点单：A 房的凭证给 B 房点单被拒", r["code"] == 403 and "自己的包房" in r["msg"], str(r))
    forged = offline_pass[:-2] + ("AA" if not offline_pass.endswith("AA") else "BB")
    r = lpost("/local/guest/order", {"roomId": room_a, "lines": guest_line, "idempotencyKey": "gx-" + key()},
              headers={"X-Guest-Pass": forged})
    check("离线店内扫码点单：篡改的凭证被拒", r["code"] == 401, str(r))
    gso = lpost("/local/guest/order", {"roomId": room_a, "lines": guest_line, "idempotencyKey": "ga-" + key()},
                headers={"X-Guest-Pass": offline_pass})
    check("离线店内扫码点单（顾客连店内 Wi-Fi，凭本包房断网点单凭证）", gso["code"] == 0
          and gso["data"]["order"]["channel"] == "GUEST", str(gso))
    r = via_guest_url(guest["offlineGatewayUrl"], "/local/guest/order", {"lines": [{"skuId": beer_sku, "quantity": 1}],
                      "idempotencyKey": "dup-online"}, {"X-Guest-Pass": offline_pass})
    check("G2：在线已成功的同一幂等键再经网关下单 → 识别为重复（网关镜像了云端点单的幂等键），不记账",
          r["code"] == 0 and r["data"]["mode"] == "DUPLICATE" and r["data"]["order"]["key"] == f"g:{a['cloudId']}:dup-online", str(r))
    check("G3：dup-online（云端先打印、网关已镜像）在网关打印机上只有一张",
          printed_count(printer_path, f"#svc-g:{a['cloudId']}:dup-online-BAR") == 1)
    mark_late = f"#svc-g:{d['cloudId']}:late-online-BAR"
    r = via_guest_url(guest_d["offlineGatewayUrl"], "/local/guest/order", {"lines": [{"skuId": beer_sku, "quantity": 1}],
                      "idempotencyKey": "late-online"}, {"X-Guest-Pass": pass_d})
    check("G3：顾客端同一幂等键转网关下单（网关没镜像到这张单）→ 网关本地记账并打印出品单一张",
          r["code"] == 0 and r["data"]["mode"] == "OFFLINE" and printed_count(printer_path, mark_late) == 1, str(r))
    # G3：顾客断网呼叫经店内网关
    r = via_guest_url(guest_d["offlineGatewayUrl"], "/local/guest/call", {"callType": "WATER"})
    check("G3：断网呼叫不带凭证被拒", r["code"] == 401, str(r))
    r = via_guest_url(guest_d["offlineGatewayUrl"], "/local/guest/call", {"roomId": room_a, "callType": "WATER"},
                      {"X-Guest-Pass": pass_d})
    check("G3：断网呼叫只能呼叫自己的包房", r["code"] == 403, str(r))
    gcall = via_guest_url(guest_d["offlineGatewayUrl"], "/local/guest/call", {"roomId": room_d, "callType": "WATER",
                          "note": "热水"}, {"X-Guest-Pass": pass_d})
    check("G3：顾客断网呼叫经店内网关登记（OFFLINE）", gcall["code"] == 0 and gcall["data"]["mode"] == "OFFLINE"
          and gcall["data"]["status"] == "PENDING", str(gcall))
    again_call = via_guest_url(guest_d["offlineGatewayUrl"], "/local/guest/call", {"callType": "WATER"},
                               {"X-Guest-Pass": pass_d})
    check("G3：同房同类型连按合并为同一条（DUPLICATE）", again_call["data"]["mode"] == "DUPLICATE"
          and again_call["data"]["ref"] == gcall["data"]["ref"], str(again_call))
    check("G3：呼叫单在店内打印一次（提醒员工）", printed_count(printer_path, "呼叫 加水") == 1)
    active = gw("GET", "/admin-api/service/call/active", token=boss)
    mine = [c for c in active if c["ref"] == gcall["data"]["ref"]]
    check("G3：员工经网关呼叫列表（与云端同路径）看到顾客断网呼叫", len(mine) == 1 and mine[0]["channel"] == "GUEST"
          and str(mine[0]["roomId"]) == str(room_d) and mine[0]["note"] == "热水", str(active))
    done_d = gw("POST", f"/admin-api/service/call/done?id={gcall['data']['ref']}", token=boss)
    check("G3：员工照常完成呼叫", done_d["status"] == "DONE")
    menu_r = via_guest_url(guest["offlineGatewayUrl"], "/local/guest/menu", headers={"X-Guest-Pass": offline_pass})
    check("G2：店内点单页菜单（网关缓存的本店菜单，凭证读取）", menu_r["code"] == 0 and "啤酒" in json.dumps(menu_r, ensure_ascii=False))
    menu_r = via_guest_url(guest["offlineGatewayUrl"], "/local/guest/menu")
    check("G2：店内点单页菜单无凭证被拒", menu_r["code"] == 401, str(menu_r))
    page_html = urllib.request.urlopen(GW + "/guest/", timeout=10).read().decode()
    check("G2：网关店内点单页可打开", "店内点单" in page_html and "X-Guest-Pass" in page_html)

    # 断网后才开台的 B 房：顾客 4G 扫包房码（云端没有 B 的会话、网关已离线）→ 包房级凭证 + 网关地址
    scene_b = api("POST", "/app/scene/room", {"roomId": room_b})["scene"]
    gb = call("POST", "/app-api/customer/room/enter", None, tenant, body={"scene": scene_b})
    fb_pass = pass_fields(gb.get("offlinePass") or "x.")
    check("G2：断网后开台的房扫码 → 只能断网点单（无会话令牌）、包房级凭证（会话字段 LOCAL、带签发时间）、网关地址",
          gb.get("offlineOnly") and not gb.get("roomToken") and gb["offlineGatewayUrl"] == GUEST_URL
          and fb_pass[:6] == ["v1", str(tenant), str(store), gw_dev["deviceCode"], "LOCAL", str(room_b)] and len(fb_pass) == 8,
          json.dumps({k: gb.get(k) for k in ("offlineOnly", "roomToken", "offlineGatewayUrl")}) + str(fb_pass))
    r = via_guest_url(gb["offlineGatewayUrl"], "/local/guest/order", {"lines": [{"skuId": fruit_sku, "quantity": 1}],
                      "idempotencyKey": "room-b-1"}, {"X-Guest-Pass": gb["offlinePass"]})
    check("G2：B 房顾客凭包房级凭证经网关点单成功（本地开台、云端还不知道的会话）", r["code"] == 0
          and r["data"]["order"]["key"] == "g:L:room-b-1" and r["data"]["order"]["channel"] == "GUEST", str(r))
    ga2 = call("POST", "/app-api/customer/room/enter", None, tenant, body={"scene": scene})
    check("G2：网关离线时扫已有云端会话的 A 房 → 会话凭证 + 额外的包房级凭证", ga2.get("offlinePass") and ga2.get("offlineRoomPass")
          and not ga2.get("offlineOnly"), str({k: ga2.get(k) for k in ("offlineOnly",)}))
    r = via_guest_url(ga2["offlineGatewayUrl"], "/local/guest/order", {"lines": guest_line, "idempotencyKey": "room-a-x"},
                      {"X-Guest-Pass": ga2["offlineRoomPass"]})
    check("G2：云端已有会话的 A 房只用包房级凭证被拒（只认带会话号的凭证）", r["code"] == 403, str(r))
    scene_c = api("POST", "/app/scene/room", {"roomId": rooms[2]})["scene"]
    gc = call("POST", "/app-api/customer/room/enter", None, tenant, body={"scene": scene_c})
    r = via_guest_url(gc["offlineGatewayUrl"], "/local/guest/order", {"lines": guest_line, "idempotencyKey": "room-c-1"},
                      {"X-Guest-Pass": gc["offlinePass"]})
    check("G2：没开台的 C 房凭包房级凭证点单被拒（网关本地没有会话）", gc.get("offlineOnly") and r["code"] == 409, str(r))
    r = via_guest_url(gb["offlineGatewayUrl"], "/local/guest/order", {"roomId": room_a, "lines": guest_line,
                      "idempotencyKey": "room-b-2"}, {"X-Guest-Pass": gb["offlinePass"]})
    check("G2：B 房的包房级凭证给 A 房点单被拒", r["code"] == 403, str(r))
    call_b = gw("POST", "/admin-api/service/call/create", {"sessionRef": b["sessionRef"], "callType": "WATER"}, token=boss)
    again = gw("POST", "/admin-api/service/call/create", {"sessionRef": b["sessionRef"], "callType": "WATER"}, token=boss)
    check("离线呼叫：连按返回同一条", call_b["ref"] == again["ref"] and call_b["status"] == "PENDING")
    done = gw("POST", f"/admin-api/service/call/done?id={call_b['ref']}", token=boss)
    check("离线呼叫完成", done["status"] == "DONE")
    fb = gw("POST", f"/admin-api/clock/tech/report-finish?orderId={ob['ref']}", token=TOK["002"])
    check("离线：技师 002 下钟，按 1 + 1 加钟 = 2 个钟计费", fb["billAmount"] == 39600, str(fb))
    my = gw("GET", "/admin-api/clock/tech/my", token=TOK["002"])
    check("离线我的钟：下钟后回到队列", my["mode"] == "OFFLINE" and my["workStatus"] == "IDLE" and not my.get("currentClock"))
    pay_b = lpost("/pos/settle-cash", {"sessionRef": b["sessionRef"]})
    pay_a = lpost("/pos/settle-cash", {"sessionRef": a["sessionRef"]})
    check("离线现金结账 B：应收含房费、2 个钟、员工点单",
          pay_b["settleMode"] == "OFFLINE" and pay_b["status"] == "CLOSED"
          and pay_b["amountDue"] >= 39600 + 3000, str(pay_b))
    check("离线现金结账 A：应收含在线点单镜像、离线店内扫码点单与离线下钟", pay_a["status"] == "CLOSED"
          and pay_a["amountDue"] >= 19800 + 6800 + 6800, str(pay_a))
    st = lget("/status")
    # B：开台、派钟、上钟、加钟、确认、点单、顾客包房级凭证点单、呼叫、呼叫完成、下钟、结账、收款；A：扫码点单、下钟、结账、收款；
    # D（G3）：顾客同键点单、顾客呼叫、呼叫完成
    check("离线命令在本地排队（19 条），哈希链完整", st["pending"] == 19 and st["hashChainOk"], str(st["pending"]))

    print("== 4. 恢复：按序重放，云端与网关一致")
    lpost("/debug/network", {"up": True})
    wait_until("离线命令全部重放", lambda: lget("/status")["pending"] == 0, timeout=60)
    st = lget("/status")
    sync = st["lastSync"]
    check("重放结果全部 OK、无拒绝、无应收 / 金额不一致", sync["rejected"] == 0 and sync["notProcessed"] == 0
          and sync["amountMismatch"] == 0 and sync["ok"] == 19, json.dumps(sync, ensure_ascii=False)[:600])
    check("网关哈希链完整", st["hashChainOk"] and st["hashChainLength"] >= 19 + 3, str(st["hashChainLength"]))
    # G3：恢复后断网瞬间那张单的云端出品单（设备通道积压）到达网关 → 识别为已打印，不再打
    def late_skipped():
        c2 = sqlite3.connect(f"file:{os.path.join(work, 'gateway.db')}?mode=ro", uri=True)
        try:
            return c2.execute("SELECT source, skipped FROM printed_tickets WHERE order_key=? AND station='BAR'",
                              (f"g:{d['cloudId']}:late-online",)).fetchone()
        finally:
            c2.close()
    row = wait_until("云端同键出品单到达网关", lambda: (lambda x: x if x and x[1] >= 1 else None)(late_skipped()), timeout=30)
    check("G3：同一点单键只出一张出品单（网关先打、云端那张到达后跳过；网关打印记录 LOCAL / skipped=1）",
          row == ("LOCAL", 1) and printed_count(printer_path, mark_late) == 1, str(row))
    orders_d = api("GET", f"/service/order/list-by-session?sessionId={d['cloudId']}")
    keys_d = sorted(x["order"]["idempotencyKey"] for x in orders_d)
    check("G3：云端 D 房 late-online 只有一张点单（重放按幂等键去重）",
          keys_d == sorted([f"g:{d['cloudId']}:d-online", f"g:{d['cloudId']}:late-online"]), str(keys_d))
    late_tickets = wait_until("网关回报重复后云端出品单确认", lambda: (lambda x: x if x and x[0]["status"] == "PRINTED" else None)(
        [t for t in api("GET", "/service/ticket/list?includeDone=true") if str(t["orderId"]) == str(late["orderId"])]),
        timeout=20)
    check("G3：late-online 云端只有一张出品单（断网时在途丢失、恢复后网关轮询时重发、网关识别为已打印并回报，云端确认）",
          len(late_tickets) == 1 and late_tickets[0]["printerRef"].startswith("svct-"), str(late_tickets)[:300])
    calls_d = [c for c in api("GET", f"/service/call/list?businessDate={cloud_biz(api, d['cloudId'])}")
               if str(c["sessionId"]) == str(d["cloudId"])]
    check("G3：恢复后云端可见顾客断网呼叫（渠道 GUEST、已完成、不重复）", len(calls_d) == 1 and calls_d[0]["channel"] == "GUEST"
          and calls_d[0]["status"] == "DONE" and calls_d[0]["note"] == "热水", str(calls_d))

    con = sqlite3.connect(f"file:{os.path.join(work, 'gateway.db')}?mode=ro", uri=True)
    local_b = con.execute("SELECT cloud_id, technician_id, dispatch_type, extension_units, started_at_ms, finished_at_ms, bill_amount "
                          "FROM clock_orders WHERE ref=?", (ob["ref"],)).fetchone()
    check("网关回填离线钟单的云端编号", local_b[0] is not None)
    cb = order_detail(local_b[0])
    o = cb["order"]
    check("云端钟单 B：技师、派钟类型、加钟、计费与网关一致",
          str(o["technicianId"]) == str(T["002"]) and o["dispatchType"] == "ROTATION" and o["status"] == "FINISHED"
          and o["extensionUnits"] == 1 and o["billAmount"] == 39600 and o["billedUnits"] == 2, str(o))
    check("云端钟单 B：上钟 / 下钟时间 = 网关记录的离线时间（±1 秒）",
          abs(o["startedAtUtc"] - local_b[4]) <= 1000 and abs(o["finishedAtUtc"] - local_b[5]) <= 1000,
          f"{o['startedAtUtc']} vs {local_b[4]}, {o['finishedAtUtc']} vs {local_b[5]}")
    exts = cb["extensions"]
    check("云端加钟：已确认、渠道 GATEWAY（顾客凭网关确认码）", len(exts) == 1 and exts[0]["status"] == "CONFIRMED"
          and exts[0]["confirmChannel"] == "GATEWAY", str(exts))
    check("云端提成 B：按规则（JUNIOR 20%，轮钟）= 7920", cb["commission"].get("commissionAmount") == 7920, str(cb["commission"]))
    ca = order_detail(oa["id"])
    check("云端钟单 A（在线派、离线下钟）：已下钟、1 个钟、提成 SENIOR 30% = 5940",
          ca["order"]["status"] == "FINISHED" and ca["order"]["billAmount"] == 19800
          and ca["commission"].get("commissionAmount") == 5940, str(ca["order"]["status"]))
    session_b = int(con.execute("SELECT cloud_id FROM sessions WHERE ref=?", (b["sessionRef"],)).fetchone()[0])
    local_due_b = con.execute("SELECT amount_due FROM sessions WHERE ref=?", (b["sessionRef"],)).fetchone()[0]
    local_items_b = sorted(r[0] for r in con.execute("SELECT amount FROM items WHERE session_ref=?", (b["sessionRef"],)))
    con.close()
    sb_cloud = api("GET", f"/trade/session/get?id={session_b}")
    bill = sb_cloud["bill"]
    check("云端账单 B：应收与网关一致、已结清", bill["amountDue"] == local_due_b and bill["status"] == "PAID",
          f"{bill['amountDue']} vs {local_due_b} {bill['status']}")
    cloud_items = sorted(i["amount"] for i in sb_cloud["items"])
    check("云端账单 B 明细与网关本地逐行一致（房费、钟费、点单）", cloud_items == local_items_b, f"{cloud_items} vs {local_items_b}")
    check("云端账单 B 钟费 / 点单明细来源 = GATEWAY_OFFLINE",
          all(i["origin"] == "GATEWAY_OFFLINE" for i in sb_cloud["items"]), str([i["origin"] for i in sb_cloud["items"]]))
    orders = api("GET", f"/service/order/list-by-session?sessionId={session_b}")
    check("云端点单 B：员工代下单一张（STAFF）+ 顾客包房级凭证店内点单一张（GUEST，幂等键 g:L:room-b-1）",
          sorted(x["order"]["channel"] for x in orders) == ["GUEST", "STAFF"]
          and any(x["order"]["idempotencyKey"] == "g:L:room-b-1" for x in orders), str([x["order"]["channel"] for x in orders]))
    orders_a = api("GET", f"/service/order/list-by-session?sessionId={a['cloudId']}")
    keys_a = sorted(x["order"]["idempotencyKey"] for x in orders_a)
    check("云端点单 A：4G 扫码两张（含 dup-online）+ 断网店内扫码（凭证）重放一张，都是 GUEST，dup-online 只有一张",
          sorted(x["order"]["channel"] for x in orders_a) == ["GUEST"] * 3
          and keys_a.count(f"g:{a['cloudId']}:dup-online") == 1, str(keys_a))
    tickets = [t for t in api("GET", "/service/ticket/list?includeDone=true")
               if any(str(t["orderId"]) == str(x["order"]["id"]) for x in orders)]
    check("重放的出品单不重打：已标记由网关打印", tickets and all(t["status"] == "PRINTED" and t["printerRef"] == "gateway-offline"
                                                     for t in tickets), str(tickets)[:300])
    biz = o["businessDate"]
    if isinstance(biz, list):
        biz = "%04d-%02d-%02d" % tuple(biz)
    calls = [c for c in api("GET", f"/service/call/list?businessDate={biz}") if str(c["sessionId"]) == str(session_b)]
    check("云端呼叫 B：已完成", len(calls) == 1 and calls[0]["status"] == "DONE", str(calls))
    rep = api("GET", f"/edge/offline-report?businessDate={biz}")
    types = sorted({c["commandType"] for c in rep["commands"]})
    check("离线日报含钟房 / 点单命令且全部 OK", {"CLOCK_DISPATCH", "CLOCK_START", "CLOCK_EXTEND", "CLOCK_CONFIRM",
                                              "CLOCK_FINISH", "SVC_ORDER", "SVC_CALL", "SVC_CALL_DONE"} <= set(types)
          and rep["rejectedCount"] == 0 and rep["amountMismatchCount"] == 0, str(types))
    board = {str(x["technicianId"]): x for x in api("GET", "/clock/board")}
    check("云端排钟：两名技师都回到空闲队列", board[str(T["001"])]["workStatus"] == "IDLE"
          and board[str(T["002"])]["workStatus"] == "IDLE")

    print("== 5. 幂等：同一批离线命令再上传，全部按幂等键去重（不重复写钟单 / 账单 / 提成）")
    con = sqlite3.connect(f"file:{os.path.join(work, 'gateway.db')}?mode=ro", uri=True)
    cmds = [json.loads(r[0]) for r in con.execute("SELECT payload FROM command_log WHERE offline=1 ORDER BY seq")]
    con.close()
    lease = wait_until("网关重新持有租约", lambda: (lambda l: l if l["holder"] == "GATEWAY" else None)(api("GET", "/edge/lease/get")),
                       timeout=30)
    path = "/edge/sync/upload"
    resp = api("POST", path, {"batchId": "dup-" + key(), "commands": cmds},
               extra=sign_headers(store, lease["gatewayId"], lease["token"], "POST", path), expect=None)
    if resp[0] != 0:  # 网关恰好续约 / 交还导致令牌变化：再取一次
        lease = api("GET", "/edge/lease/get")
        resp = api("POST", path, {"batchId": "dup-" + key(), "commands": cmds},
                   extra=sign_headers(store, lease["gatewayId"], lease["token"], "POST", path), expect=None)
    results = resp[1]["results"]
    check("重复上传 19 条全部 duplicate、结果与首次一致", len(results) == 19 and all(r["duplicate"] and r["status"] == "OK" for r in results),
          str(resp)[:300])
    cb2 = order_detail(local_b[0])
    check("重复上传后云端钟单 / 提成不变", cb2["order"]["billAmount"] == 39600 and cb2["commission"]["commissionAmount"] == 7920)
    check("重复上传后云端账单明细不变", sorted(i["amount"] for i in api("GET", f"/trade/session/get?id={session_b}")["items"]) == cloud_items)
    calls_d = [c for c in api("GET", f"/service/call/list?businessDate={cloud_biz(api, d['cloudId'])}")
               if str(c["sessionId"]) == str(d["cloudId"])]
    check("G3：重复上传后云端呼叫仍只有一条", len(calls_d) == 1, str(calls_d))
    check("G3：重复上传后打印机上 late-online 仍只有一张", printed_count(printer_path, mark_late) == 1)


def printed_count(path, mark):
    """模拟打印机（ESC/POS 字节追加写文件）里某个标记出现的次数（出品单末尾打印 #任务号）"""
    try:
        with open(path, "rb") as f:
            return f.read().decode("utf-8", "ignore").count(mark)
    except FileNotFoundError:
        return 0


def cloud_biz(api, session_id):
    biz = api("GET", f"/trade/session/get?id={session_id}")["bill"]["businessDate"]
    if isinstance(biz, list):
        biz = "%04d-%02d-%02d" % tuple(biz)
    return biz


if __name__ == "__main__":
    try:
        main()
    except AssertionError as e:
        print(f"\n{e}")
        print(f"已通过 {len(PASSED)} 项")
        sys.exit(1)
