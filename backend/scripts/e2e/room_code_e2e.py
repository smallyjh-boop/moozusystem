#!/usr/bin/env python3
"""
I2 包房二维码打印页（正式网关 gateway/ + 后端），主要操作都用"店长"账号（不是老板）：

  1. 店长：概况 → 填 Wi-Fi → 取全部包房贴纸；重复取是同一个码；断网码与网关本机导出（/local/guest/stickers）逐间一致
  2. 印的包房码真的能进房（/app-api/customer/room/enter）
  3. 权限与隔离：没有权限的员工、别的门店的员工、别的包房编号、别的品牌一律拿不到；访问日志、服务日志里没有码和 Wi-Fi 密码
  4. 没有网关 / 网关没上报地址 / 网关吊销：不给断网码并说明原因
  5. 断网：手机只连店内 Wi-Fi 扫断网码 → 网关换到凭证 → 点单成功；错误的密钥、没开台的包房被拒
  6. 换码：旧码、扫旧码拿到的顾客令牌立即失效，新码可用，只影响这一间；提示重打
  7. 网关密钥轮换：断网码变了，自动提示需要重新打印；重打后提示消失

前提：后端按离线演练方式启动，例如：
  DRILL_PORT=48095 DRILL_DB=moozu_i2 DRILL_REDIS_DB=9 DRILL_CUSTOMER_FRESH_MS=5000 backend/scripts/e2e/start_offline_drill_server.sh
用法：BASE_URL=http://127.0.0.1:48095 ROOM_CODE_E2E_DB=moozu_i2 ROOM_CODE_E2E_LOG=<server.log> python3 -I backend/scripts/e2e/room_code_e2e.py
（后两个可选：核对数据库里的访问日志 / 密文，需本机 su postgres，且实例要开访问日志：起实例时 YUDAO_ACCESSLOG_ENABLE=true；核对服务日志）
"""
import importlib.util
import json
import os
import subprocess
import sys
import time
import urllib.parse
import uuid

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("clock_e2e_base", os.path.join(HERE, "offline_clock_service_e2e.py"))
base = importlib.util.module_from_spec(spec)
spec.loader.exec_module(base)
check, http, SUFFIX, LOCAL_TOKEN = base.check, base.http, base.SUFFIX, base.LOCAL_TOKEN

ROOM_CODE_MENUS = [901980, 901981, 901982]
base.APP_MENUS += ROOM_CODE_MENUS
DB = os.environ.get("ROOM_CODE_E2E_DB")
LOG = os.environ.get("ROOM_CODE_E2E_LOG")
FORBIDDEN = 403
SCENE_REVOKED, TENANT_MISMATCH = 1_114_001_002, 1_114_000_005
ROOM_TOKEN_INVALID, ROOMS_INVALID, WIFI_PWD = 1_114_000_001, 1_114_006_000, 1_114_006_002
SSID, PASSWORD = f"MOOZU;{SUFFIX}", f'pw:{uuid.uuid4().hex[:10]}"x'


def psql(sql):
    return subprocess.run(["su", "postgres", "-c", f"psql -At -d {DB}"], input=sql, text=True, capture_output=True,
                          check=True).stdout.strip()


def scene_of(url):
    return urllib.parse.parse_qs(url.split("?", 1)[1])["scene"][0]


def run(api, call, tenant, store, boss, T, TOK, foot, rooms, room_a, room_b, seats_a, seats_b, beer_sku, fruit_sku,
        gw_dev, work, printer_path):
    def local(method, path, body=None, headers=None, auth=True):
        h = dict(headers or {})
        if auth:
            h["Authorization"] = "Bearer " + LOCAL_TOKEN
        code, data, msg = http(method, base.GW + path, h, body)
        return code, data, msg

    def lpost(path, body):
        import urllib.request
        req = urllib.request.Request(base.GW + path, data=json.dumps(body).encode(), method="POST",
                                     headers={"Content-Type": "application/json", "Authorization": "Bearer " + LOCAL_TOKEN})
        with urllib.request.urlopen(req, timeout=30) as r:
            return json.loads(r.read())

    def user(name, nick, menus, staff_role, at):
        role = call("POST", "/system/role/create", boss, tenant, body={"name": nick, "code": f"{name}_{SUFFIX}", "sort": 3, "status": 0})
        call("POST", "/system/permission/assign-role-menu", boss, tenant, body={"roleId": role, "menuIds": menus})
        uid = call("POST", "/system/user/create", boss, tenant, body={"username": f"{name}{SUFFIX}", "nickname": nick, "password": "Staff@12345"})
        call("POST", "/system/permission/assign-user-role", boss, tenant, body={"userId": uid, "roleIds": [role]})
        call("POST", "/store/staff/assign", boss, tenant, body={"storeId": at, "userId": uid, "staffRole": staff_role})
        return call("POST", "/system/auth/login", None, tenant, body={"username": f"{name}{SUFFIX}", "password": "Staff@12345"})["accessToken"]

    print("== 2. 店长取贴纸")
    manager_menus = [900000, 900020, 900022] + ROOM_CODE_MENUS
    mgr = user("mgr", "店长", manager_menus, "STORE_MANAGER", store)
    viewer = user("view", "领班", [900000, 901980], "WAITER", store)
    waiter = user("wait", "服务员", [900000, 900020], "WAITER", store)

    def m(method, path, body=None, expect=0, tok=None, st=store):
        return call(method, "/app/room-code" + path, tok or mgr, tenant, st, body, None, expect)

    o = base.wait_until("网关上报店内地址", lambda: (lambda x: x if x["offlineState"] == "READY" else None)(m("GET", "/overview")), timeout=30)
    check("概况：网页码（小程序未接通）、断网码可印、4 间都没打印过、本机 H5 地址标为顾客打不开",
          o["codeType"] == "H5" and o["h5Unreachable"] and o["gatewayCode"] == gw_dev["deviceCode"] and len(o["rooms"]) == 4
          and all(r["reasons"] == ["NEVER_PRINTED"] for r in o["rooms"]) and o["storeName"] == "离线钟房店", json.dumps(o, ensure_ascii=False)[:400])
    check("概况里没有任何码", "scene=" not in json.dumps(o) and "k=" not in json.dumps(o))
    w = m("POST", "/wifi", {"ssid": SSID, "security": "WPA", "password": PASSWORD, "hidden": False})
    check("保存 Wi-Fi：返回不带密码", w["ssid"] == SSID and w["hasPassword"] and PASSWORD not in json.dumps(w))
    m("POST", "/wifi", {"ssid": SSID, "security": "WPA", "password": "short", "hidden": False}, expect=WIFI_PWD)
    all_ids = [str(r) for r in rooms]
    s = m("POST", "/sheet", {"roomIds": all_ids})
    st = {str(x["roomId"]): x for x in s["stickers"]}
    escaped = PASSWORD.replace(":", "\\:").replace('"', '\\"')
    check("贴纸内容：4 间、各自的包房码、Wi-Fi 名称密码与扫码内容（转义正确）", len(st) == 4 and len({x["text"] for x in st.values()}) == 4
          and s["wifiPassword"] == PASSWORD and s["wifiText"] == f"WIFI:T:WPA;S:MOOZU\\;{SUFFIX};P:{escaped};;", s.get("wifiText"))
    s2 = {str(x["roomId"]): x["text"] for x in m("POST", "/sheet", {"roomIds": all_ids})["stickers"]}
    check("重复取：同一个码（重打不影响已贴的）", all(st[i]["text"] == s2[i] for i in all_ids))
    exported = {x["roomId"]: x["url"] for x in local("GET", "/local/guest/stickers")[1]}
    check("云端算出的断网码与网关本机导出逐间一致", len(exported) == 4 and all(st[i]["offlineText"] == exported[i] for i in all_ids),
          str(st[all_ids[0]]["offlineText"]))

    print("== 3. 包房码能进房")
    a = lpost("/pos/open", {"roomId": room_a, "guestCount": 2})
    b = lpost("/pos/open", {"roomId": room_b, "guestCount": 2})
    scene_a, scene_b = scene_of(st[str(room_a)]["text"]), scene_of(st[str(room_b)]["text"])

    def enter(scene, expect=0):
        return call("POST", "/app-api/customer/room/enter", None, tenant, body={"scene": scene}, expect=expect)

    ea, eb = enter(scene_a), enter(scene_b)
    check("扫贴纸上的包房码进房：包房、会话正确", str(ea["room"]["sessionId"]) == str(a["cloudId"])
          and str(eb["room"]["sessionId"]) == str(b["cloudId"]) and ea["roomToken"].startswith("r."))
    check("顾客接口不带店内 Wi-Fi", PASSWORD not in json.dumps(ea) and SSID not in json.dumps(ea))

    print("== 4. 权限与隔离")
    for path, body in (("/sheet", {"roomIds": all_ids}), ("/printed", {"versions": [st[all_ids[0]]["version"]]}),
                       ("/rotate", {"roomId": all_ids[0]}), ("/wifi", {"ssid": "x"})):
        for who, tok in (("只能看的领班", viewer), ("服务员", waiter)):
            code = m("POST", path, body, expect=None, tok=tok)[0]
            check(f"{who}调 {path} 被拒", code == FORBIDDEN, str(code))
    check("领班能看概况、服务员不能", m("GET", "/overview", tok=viewer)["codeType"] == "H5"
          and m("GET", "/overview", expect=None, tok=waiter)[0] == FORBIDDEN)
    entity = call("POST", "/store/legal-entity/save", boss, tenant, body={"name": "二店公司", "entityType": 1})
    store2 = call("POST", "/store/store/setup", boss, tenant, body={
        "legalEntityId": entity, "code": "I2B", "name": "二店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 1}]}]})
    mgr2 = user("mgrb", "二店店长", manager_menus, "STORE_MANAGER", store2)
    code = m("POST", "/sheet", {"roomIds": all_ids}, expect=None, tok=mgr2)[0]
    check("二店店长带一店编号取码被拒（不是本店员工）", code not in (0, None), str(code))
    code = m("POST", "/sheet", {"roomIds": all_ids}, expect=None, tok=mgr2, st=store2)[0]
    check("二店店长在自己门店传一店包房编号被拒", code == ROOMS_INVALID, str(code))
    code = m("POST", "/rotate", {"roomId": all_ids[0]}, expect=None, tok=mgr2, st=store2)[0]
    check("二店店长换不了一店包房的码", code not in (0, None) and enter(scene_a)["roomToken"], str(code))
    platform = http("POST", base.BASE + "/system/auth/login", {"tenant-id": "1"},
                    {"username": "admin", "password": "admin123"})[1]["accessToken"]
    code = call("POST", "/app/room-code/sheet", platform, 1, store, {"roomIds": all_ids}, None, None)[0]
    check("别的品牌（租户 1 超管）取不到本品牌包房的码", code not in (0, None), str(code))
    enter_other = call("POST", "/app-api/customer/room/enter", None, 1, body={"scene": scene_a}, expect=None)[0]
    check("包房码换品牌使用被拒", enter_other == TENANT_MISMATCH, str(enter_other))

    print("== 5. 没有网关 / 没上报地址 / 已吊销")
    r2 = [str(r["id"]) for r in call("GET", "/store/room/list", boss, tenant, store2)]

    def second():
        ov = m("GET", "/overview", tok=mgr2, st=store2)
        sh = m("POST", "/sheet", {"roomIds": r2}, tok=mgr2, st=store2)
        return ov["offlineState"], sh["stickers"][0].get("offlineText"), sh.get("wifiSsid")

    check("没登记网关：不印断网码；Wi-Fi 是一店的、二店看不到", second() == ("NO_GATEWAY", None, None), str(second()))
    dev2 = call("POST", "/device/register", boss, tenant, store2, {"deviceCode": f"gw2-{SUFFIX}", "deviceType": "GATEWAY", "name": "二店网关"})
    check("网关没上线过、没上报店内地址：不印断网码", second() == ("NO_ADDRESS", None, None), str(second()))
    call("POST", "/device/revoke", boss, tenant, store2, {"id": dev2["id"], "reason": "测试"})
    check("网关已吊销：不印断网码", second() == ("REVOKED", None, None), str(second()))

    print("== 6. 记录打印；断网扫断网码")
    m("POST", "/printed", {"versions": [x["version"] for x in st.values()]})
    check("确认打印后：没有要重打的", all(not r["reasons"] and r["printedAtUtc"] for r in m("GET", "/overview")["rooms"]))
    base.wait_until("网关拉到目录（菜单与服务项目一起拉）", lambda: len(http(
        "GET", base.GW + "/admin-api/clock/item/list",
        {"Authorization": "Bearer " + boss, "tenant-id": str(tenant), "store-id": str(store)})[1]) == 1, timeout=20)

    def scan_offline(room):
        """手机扫断网码：地址 http://<网关>/guest/#room=..&k=..，页面用片段里的参数换凭证（免本地口令）"""
        url = st[str(room)]["offlineText"]
        host, frag = url.split("/guest/#")
        assert host == base.GUEST_URL, url
        q = dict(kv.split("=") for kv in frag.split("&"))
        return q

    qa = scan_offline(room_a)
    code, _, msg = local("POST", "/local/guest/pass", {"roomId": qa["room"], "k": qa["k"]}, auth=False)
    check("网络正常时扫断网码：提示扫包房码在线点单，不给凭证", code != 0, f"{code} {msg}")
    lpost("/debug/network", {"up": False})
    code, p, msg = local("POST", "/local/guest/pass", {"roomId": qa["room"], "k": qa["k"]}, auth=False)
    check("断网：云端打印的断网码在正式网关换到凭证", code == 0 and p["pass"], f"{code} {msg}")
    code, od, msg = local("POST", "/local/guest/order", {"lines": [{"skuId": beer_sku, "quantity": 1}], "idempotencyKey": "i2-" + uuid.uuid4().hex},
                          {"X-Guest-Pass": p["pass"]}, auth=False)
    check("断网：凭换到的凭证点单成功", code == 0 and od["order"]["totalAmount"] == 1500, f"{code} {msg}")
    qb = scan_offline(room_b)
    code = local("POST", "/local/guest/pass", {"roomId": qb["room"], "k": qa["k"]}, auth=False)[0]
    check("断网：A 房的密钥换不到 B 房的凭证", code not in (0, None), str(code))
    qc = scan_offline(rooms[2])
    code = local("POST", "/local/guest/pass", {"roomId": qc["room"], "k": qc["k"]}, auth=False)[0]
    check("断网：没开台的包房换不到凭证", code == 409, str(code))
    lpost("/debug/network", {"up": True})

    print("== 7. 换码")
    ta = {"room-token": ea["roomToken"]}
    check("换码前旧令牌可用", call("GET", "/app-api/customer/room/info", None, tenant, extra=ta)["roomNo"])
    m("POST", "/rotate", {"roomId": str(room_a)})
    enter(scene_a, expect=SCENE_REVOKED)
    call("GET", "/app-api/customer/room/info", None, tenant, extra=ta, expect=ROOM_TOKEN_INVALID)
    check("换码后：旧码作废、扫旧码拿到的顾客令牌立即失效", True)
    check("换码不影响别的包房", enter(scene_b)["roomToken"].startswith("r."))
    reasons = {str(r["roomId"]): r["reasons"] for r in m("GET", "/overview")["rooms"]}
    check("只有这一间提示重打（包房码换过）", reasons[str(room_a)] == ["ROOM_CODE_CHANGED"]
          and all(not v for k, v in reasons.items() if k != str(room_a)), str(reasons))
    na = m("POST", "/sheet", {"roomIds": [str(room_a)]})["stickers"][0]
    check("新码能进房，断网码不变", scene_of(na["text"]) != scene_a and enter(scene_of(na["text"]))["roomToken"]
          and na["offlineText"] == st[str(room_a)]["offlineText"])
    m("POST", "/printed", {"versions": [st[str(room_a)]["version"]]})
    check("确认的是换码前打的旧贴纸：仍提示重打", {str(r["roomId"]): r["reasons"] for r in m("GET", "/overview")["rooms"]}[str(room_a)]
          == ["ROOM_CODE_CHANGED"])

    print("== 8. 网关密钥轮换、吊销")
    m("POST", "/printed", {"versions": [na["version"]]})
    api("POST", f"/device/rotate-key?id={gw_dev['id']}")
    ov = m("GET", "/overview")
    check("轮换网关密钥：全部包房自动提示重打（网关密钥换过）", all(r["reasons"] == ["GATEWAY_KEY_CHANGED"] for r in ov["rooms"]), str(ov["rooms"][0]))
    ns = m("POST", "/sheet", {"roomIds": all_ids})["stickers"]
    check("新断网码与旧的不同，包房码不变", all(x["offlineText"] != st[str(x["roomId"])]["offlineText"] for x in ns)
          and scene_of([x for x in ns if str(x["roomId"]) == str(room_b)][0]["text"]) == scene_b)
    m("POST", "/printed", {"versions": [x["version"] for x in ns]})
    check("重打后提示消失", all(not r["reasons"] for r in m("GET", "/overview")["rooms"]))
    api("POST", "/device/revoke", {"id": gw_dev["id"], "reason": "测试"})
    ov = m("GET", "/overview")
    check("吊销网关：提示贴纸上的断网码已失效，且不再给断网码", ov["offlineState"] == "REVOKED"
          and all(r["reasons"] == ["GATEWAY_REVOKED"] for r in ov["rooms"])
          and not any(x.get("offlineText") for x in m("POST", "/sheet", {"roomIds": all_ids})["stickers"]))

    print("== 9. 日志与入库")
    secrets_ = {"Wi-Fi 密码": PASSWORD, "Wi-Fi 密码（JSON 转义）": PASSWORD.replace('"', '\\"'), "Wi-Fi 名称": SSID,
                "断网码密钥": qb["k"], "新断网码密钥": ns[0]["offlineText"].split("&k=")[1]}
    if DB:
        time.sleep(2)  # 访问日志异步写入
        n = psql("SELECT count(*) FROM infra_api_access_log WHERE request_url LIKE '%/app/room-code/%' AND create_time > now() - interval '10 minutes'")
        check("访问日志有记录这些操作", int(n) > 20, n)
        for name, v in secrets_.items():
            q = v.replace("'", "''")
            hit = psql(f"SELECT (SELECT count(*) FROM infra_api_access_log WHERE position('{q}' in coalesce(request_params,'')||coalesce(response_body,'')) > 0)"
                       f" + (SELECT count(*) FROM infra_api_error_log WHERE position('{q}' in coalesce(request_params,'')||coalesce(exception_message,'')) > 0)"
                       f" + (SELECT count(*) FROM moozu_app_guest_wifi WHERE position('{q}' in coalesce(password_cipher,'')) > 0)")
            check(f"访问日志 / 错误日志 / 密文列里没有{name}", hit == "0", hit)
        hit = psql(f"SELECT count(*) FROM infra_api_access_log WHERE request_url LIKE '%/admin-api/app/%' AND position('{scene_b}' in coalesce(request_params,'')||coalesce(response_body,'')) > 0")
        check("后台访问日志里没有包房码", hit == "0", hit)
    if LOG:
        text = open(LOG, encoding="utf-8", errors="replace").read()
        for name, v in secrets_.items():
            check(f"服务日志里没有{name}", v not in text)


if __name__ == "__main__":
    try:
        base.main(run)
    except AssertionError as e:
        print(f"\n{e}")
        print(f"已通过 {len(base.PASSED)} 项")
        sys.exit(1)
