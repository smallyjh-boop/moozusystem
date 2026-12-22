#!/usr/bin/env python3
"""
顾客侧 app-api（moozu-module-app）端到端验收：微信小程序登录 / 手机号授权（模拟）、小程序码短码、扫码进包房的顾客会话令牌、
顾客版地图与定位码、点歌、我的权益（券 / 积分 / 次卡 / 储值 / 存酒）、绑定会员、只读账单、加钟确认码与预览、
超时转加钟与顾客自助结账（E4，需调试时钟 moozu.debug.clock-enabled=true）、
订阅消息（经营销触达通道 MINI_APP，模拟通道）、用券、小程序支付（收银模块统一支付通道 JSAPI → 模拟回调 → 入账；
账单已被现金结清时原路自动退款）、越权与隔离。

前提：服务已在 BASE_URL 启动，本地配置（moozu.app.wechat.mode=MOCK、moozu.pay.mock-channels-enabled=true、
moozu.debug.app-pay-enabled=true、moozu.debug.pay-mock-enabled=true、moozu.marketing.mock-channel.enabled 默认开）。
用法：BASE_URL=http://localhost:48088 python3 -I backend/scripts/e2e/app_e2e.py
"""
import base64
import hashlib
import hmac
import json
import os
import secrets
import time
import random
import string
import sys
import urllib.error
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor

ROOT = os.environ.get("BASE_URL", "http://localhost:48080")
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []

ROOM_TOKEN_MISSING = 1_114_000_000
ROOM_TOKEN_INVALID = 1_114_000_001
ROOM_TOKEN_SESSION_ENDED = 1_114_000_002
MEMBER_TOKEN_MISSING = 1_114_000_003
MEMBER_TOKEN_INVALID = 1_114_000_004
TOKEN_TENANT_MISMATCH = 1_114_000_005
ROOM_NOT_OPEN = 1_114_000_006
SCENE_INVALID = 1_114_001_000
SCENE_REVOKED = 1_114_001_002
SCENE_TYPE_MISMATCH = 1_114_001_003
SCENE_EXTENSION_INVALID = 1_114_001_005
MEMBER_NOT_REGISTERED = 1_114_002_005
PAY_BILL_NOT_SETTLING = 1_114_003_000
PAY_ORDER_NOT_EXISTS = 1_114_003_002
PAY_NOTHING_DUE = 1_114_003_001
NOT_MY_SESSION = 1_114_000_007
SESSION_MEMBER_TAKEN = 1_114_000_008
EXT_NOT_EXISTS = 1_103_003_000
BILL_NOT_OPEN = 1_101_001_001
SELF_CHECKOUT_DISABLED = 1_114_005_000
SELF_CHECKOUT_CLOCK_ACTIVE = 1_114_005_001
SELF_CHECKOUT_EXTENSION_PENDING = 1_114_005_002
SELF_CHECKOUT_ORDER_UNDELIVERED = 1_114_005_003

TECH_MENUS = [900300, 900330]
BASE_MENUS_EXTRA = {900000, 900001, 900002, 900003, 900010, 900011, 900012, 900013, 900020, 900021, 900022, 900023,
                    900030, 900031, 900032, 900100, 900101, 900102, 900103, 900104, 900110, 900111, 900120, 900130,
                    900131, 900140, 900141, 900142, 900143, 900144, 900300, 900301, 900302, 900310, 900311, 900320,
                    900321, 900322, 900323, 900324, 900330, 900340, 900341, 900500, 900501, 900502, 900510, 900511,
                    900512, 900520, 900600, 900601, 900610, 900620, 900621, 900622,
                    901400, 901401, 901402, 901410, 901411}


def raw(method, path, token=None, tenant=None, store=None, body=None, headers=None):
    h = {"Content-Type": "application/json"}
    if token:
        h["Authorization"] = "Bearer " + token
    if tenant:
        h["tenant-id"] = str(tenant)
    if store:
        h["store-id"] = str(store)
    h.update(headers or {})
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(ROOT + path, data=data, method=method, headers=h)
    try:
        with urllib.request.urlopen(req, timeout=60) as resp:
            result = json.loads(resp.read())
    except urllib.error.HTTPError as e:
        result = json.loads(e.read() or b"{}")
    return result.get("code"), result.get("data"), result.get("msg")


def call(method, path, token=None, tenant=None, store=None, body=None, expect_code=0, headers=None):
    code, data, msg = raw(method, path, token, tenant, store, body, headers)
    if code != expect_code:
        raise AssertionError(f"{method} {path} 期望 code={expect_code}，实际 code={code} msg={msg}")
    return data


def check(name, condition, detail=""):
    if not condition:
        raise AssertionError(f"失败：{name} {detail}")
    PASSED.append(name)
    print(f"  ✓ {name}")


def key():
    return uuid.uuid4().hex[:32]


def parallel(n, fn):
    with ThreadPoolExecutor(max_workers=n) as pool:
        return list(pool.map(lambda i: fn(i), range(n)))


def main():
    print(f"== 准备（后缀 {SUFFIX}）")
    admin = call("POST", "/admin-api/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]
    T = 1

    def adm(method, path, body=None, store=None, expect_code=0, token=None):
        return call(method, "/admin-api" + path, token or admin, T, store, body, expect_code)

    entity = adm("POST", "/store/legal-entity/save", {"name": "小程序验收公司" + SUFFIX, "entityType": 1})
    store = adm("POST", "/store/store/setup", {
        "legalEntityId": entity, "code": "APP" + SUFFIX, "name": "小程序验收店" + SUFFIX, "timezone": "Asia/Shanghai",
        "currency": "CNY", "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_SPA", "count": 3}]},
                                      {"floorNo": 2, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 1}]}]})
    rooms = adm("GET", "/store/room/list", store=store)
    r1, r2, r3 = [r for r in rooms if r["roomType"] == "KTV_SPA"][:3]
    floors = adm("POST", "/store/floor-map/generate-draft", {}, store=store)
    adm("POST", "/store/floor-map/locator/save", {"code": "L" + SUFFIX, "name": "电梯口", "floorId": r1["floorId"],
                                                 "x": 100, "y": 100, "headingDeg": 90}, store=store)
    for f in floors:
        adm("POST", f"/store/floor-map/publish?floorId={f}", store=store)
    adm("POST", "/karaoke/room/bind", {"roomId": r1["id"], "mode": "A_PLAYER_BOX", "providerCode": "MOCK"}, store=store)
    adm("POST", "/karaoke/room/bind", {"roomId": r2["id"], "mode": "A_PLAYER_BOX", "providerCode": "MOCK"}, store=store)
    item = adm("POST", "/clock/item/save", {"code": "F" + SUFFIX, "name": "足疗 60 分钟", "category": "FOOT",
                                            "durationMinutes": 60, "price": 19800, "currency": "CNY"}, store=store)
    role = adm("POST", "/system/role/create", {"name": "技师" + SUFFIX, "code": "apptech_" + SUFFIX, "sort": 9, "status": 0})
    adm("POST", "/system/permission/assign-role-menu", {"roleId": role, "menuIds": TECH_MENUS})
    uid = adm("POST", "/system/user/create", {"username": "apptech" + SUFFIX, "nickname": "技师", "password": "Tech@12345"})
    adm("POST", "/system/permission/assign-user-role", {"userId": uid, "roleIds": [role]})
    adm("POST", "/store/staff/assign", {"storeId": store, "userId": uid, "staffRole": "TECHNICIAN"})
    tech_no = str(random.randint(100, 899))
    tech = adm("POST", "/clock/technician/save", {"userId": uid, "techNo": tech_no, "name": "x", "level": "JUNIOR",
                                                  "skillItemIds": [item["id"]]}, store=store)["technician"]["id"]
    tech_token = call("POST", "/admin-api/system/auth/login", tenant=T,
                      body={"username": "apptech" + SUFFIX, "password": "Tech@12345"})["accessToken"]
    print(f"  门店 {store}，包房 {r1['roomNo']} / {r2['roomNo']} / {r3['roomNo']}，技师 {tech_no}")

    # ---------- 第二个品牌（越权用） ----------
    base_menus = adm("GET", "/system/tenant-package/get?id=111")["menuIds"]
    pkg = adm("POST", "/system/tenant-package/create", {"name": "app-" + SUFFIX, "status": 0,
                                                        "menuIds": sorted(set(base_menus) | BASE_MENUS_EXTRA)})
    t2 = adm("POST", "/system/tenant/create", {"name": "小程序验收二" + SUFFIX, "contactName": "老板", "contactMobile": "13800000009",
                                              "status": 0, "packageId": pkg, "expireTime": "2099-12-31T00:00:00",
                                              "accountCount": 20, "username": "app2boss" + SUFFIX, "password": "Boss@12345"})
    boss2 = call("POST", "/admin-api/system/auth/login", tenant=t2, body={"username": "app2boss" + SUFFIX, "password": "Boss@12345"})["accessToken"]
    e2 = call("POST", "/admin-api/store/legal-entity/save", boss2, t2, body={"name": "二号公司", "entityType": 1})
    store2 = call("POST", "/admin-api/store/store/setup", boss2, t2, body={
        "legalEntityId": e2, "code": "B" + SUFFIX, "name": "二号店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_SPA", "count": 1}]}]})
    t2room = call("GET", "/admin-api/store/room/list", boss2, t2, store2)[0]
    t2scene = call("POST", "/admin-api/app/scene/room", boss2, t2, store2, {"roomId": t2room["id"]})["scene"]
    call("POST", "/admin-api/trade/session/open", boss2, t2, store2, {"roomId": t2room["id"], "guestCount": 1, "idempotencyKey": key()})

    # ==================== 小程序码 ====================
    print("== 小程序码短码")
    cfg = call("GET", "/app-api/wx/config", tenant=T)
    check("小程序配置：模拟微信接口 + 收银模块模拟支付通道 + 订阅模板（含营销通知）",
          cfg["wechatChannel"] == "MOCK" and cfg["payGateway"] == "MOCK"
          and set(cfg["templates"]) == {"CLOCK_EXTENSION_PENDING", "BILL_DUE", "RESERVATION_REMIND", "MARKETING_NOTICE",
                                       "RESERVATION_SUCCESS", "RESERVATION_CANCELLED"})
    # 小程序付款走收银模块的微信通道：本店配置微信子商户（模拟通道）
    adm("POST", "/pay/merchant/save", {"channel": "WECHAT", "scopeStoreId": store, "subMchId": "wxapp" + SUFFIX,
                                       "secret": "s" * 12 + SUFFIX}, store=store)
    s1 = adm("POST", "/app/scene/room", {"roomId": r1["id"], "remark": "桌贴"}, store=store)
    s2 = adm("POST", "/app/scene/room", {"roomId": r2["id"]}, store=store)
    s3 = adm("POST", "/app/scene/room", {"roomId": r3["id"]}, store=store)
    check("包房码 scene ≤ 32 字符、只含 0-9a-zA-Z.", all(len(s["scene"]) <= 32 and all(c.isalnum() or c == "." for c in s["scene"])
                                                     for s in (s1, s2, s3)))
    check("包房码附带小程序码图片（模拟为 PNG 占位）与 H5 链接", s1["wxacodeBase64"].startswith("iVBOR") and "scene=" + s1["scene"] in (s1["h5Url"] or ""))
    listed = adm("GET", "/app/scene/list?sceneType=ROOM", store=store)
    check("小程序码列表不返回 scene 明文", len(listed) == 3 and all(x.get("scene") is None for x in listed))
    r = call("GET", f"/app-api/customer/scene/resolve?scene={s1['scene']}", tenant=T)
    check("扫码解析：包房码类型", r["sceneType"] == "ROOM")
    bad = s1["scene"][:-3] + ("aaa" if not s1["scene"].endswith("aaa") else "bbb")
    call("GET", f"/app-api/customer/scene/resolve?scene={bad}", tenant=T, expect_code=SCENE_INVALID)
    check("篡改随机部分的 scene 无效", True)
    call("GET", f"/app-api/customer/scene/resolve?scene={s1['scene']}", tenant=t2, expect_code=TOKEN_TENANT_MISMATCH)
    call("GET", f"/app-api/customer/scene/resolve?scene={t2scene}", tenant=T, expect_code=TOKEN_TENANT_MISMATCH)
    check("别的品牌的 scene / 换租户头解析被拒", True)
    call("POST", "/app-api/customer/room/enter", tenant=T, body={"scene": s1["scene"]}, expect_code=ROOM_NOT_OPEN)
    check("包房未开台：不签发会话令牌", True)

    # ==================== 微信登录 ====================
    print("== 微信登录 / 手机号授权（模拟 code2Session / getPhoneNumber）")
    mobile = "139" + str(random.randint(10_000_000, 99_999_999))
    login = call("POST", "/app-api/wx/login", tenant=T, body={"code": "u:alice" + SUFFIX})
    check("新用户登录：签发登录令牌，needPhone，未建档", login["memberToken"].startswith("m.") and login["needPhone"]
          and not login["registered"])
    mt = login["memberToken"]
    call("GET", "/app-api/wx/member/me", tenant=T, headers={"member-token": mt}, expect_code=MEMBER_NOT_REGISTERED)
    call("GET", "/app-api/wx/member/me", tenant=T, expect_code=MEMBER_TOKEN_MISSING)
    call("GET", "/app-api/wx/member/me", tenant=t2, headers={"member-token": mt}, expect_code=MEMBER_TOKEN_INVALID)
    check("未建档查会员报错；不带令牌 / 换品牌用令牌被拒", True)
    bound = call("POST", "/app-api/wx/phone", tenant=T, headers={"member-token": mt}, body={"code": "phone:" + mobile})
    check("手机号授权：自动建档（app.member.autoRegister 默认 true），手机号脱敏",
          bound["registered"] and bound["member"]["mobileMasked"] == mobile[:3] + "****" + mobile[-4:])
    me = call("GET", "/app-api/wx/member/me", tenant=T, headers={"member-token": mt})
    member_id = me["id"]
    found = adm("GET", f"/member/find-by-mobile?mobile={mobile}")
    check("前台按手机号能查到同一会员（同一全局账号）", found is not None and str(found.get("id")) == str(member_id))
    again = call("POST", "/app-api/wx/login", tenant=T, body={"code": "u:alice" + SUFFIX})
    check("同一微信再次登录：按 openid 认出会员，不再要手机号", not again["needPhone"] and again["registered"]
          and str(again["member"]["id"]) == str(member_id))
    other_brand = call("POST", "/app-api/wx/login", tenant=t2, body={"code": "u:alice" + SUFFIX})
    check("同一微信在另一个品牌：认出全局账号并按配置在该品牌独立建档", not other_brand["needPhone"] and other_brand["registered"]
          and str(other_brand["member"]["id"]) != str(member_id))
    mt = again["memberToken"]
    acc = call("POST", "/app-api/wx/subscribe/accept", tenant=T, headers={"member-token": mt},
               body={"templateKeys": ["CLOCK_EXTENSION_PENDING", "BILL_DUE"]})
    check("订阅消息授权：额度 +1", acc == {"CLOCK_EXTENSION_PENDING": 1, "BILL_DUE": 1})

    # ==================== 进包房 ====================
    print("== 扫码进包房（顾客会话令牌）")
    sess1 = adm("POST", "/trade/session/open", {"roomId": r1["id"], "guestCount": 2, "idempotencyKey": key()}, store=store)
    sess2 = adm("POST", "/trade/session/open", {"roomId": r2["id"], "guestCount": 2, "idempotencyKey": key()}, store=store)
    e1 = call("POST", "/app-api/customer/room/enter", tenant=T, headers={"member-token": mt}, body={"scene": s1["scene"]})
    rt1 = e1["roomToken"]
    check("扫包房码进入：签发会话令牌，包房 / 会话 / 楼层 / 门店正确，关联了会员",
          rt1.startswith("r.") and e1["room"]["roomNo"] == r1["roomNo"] and str(e1["room"]["sessionId"]) == str(sess1)
          and e1["room"]["member"] and e1["room"]["storeName"].startswith("小程序验收店"))
    check("门店没有登记网关：不返回断网点单凭证（G1）", not e1.get("offlinePass"), str(e1.get("offlinePass")))
    # G2：网关随设备通道轮询上报店内访问地址，扫包房码时只下发签凭证那台网关的私网地址
    def gw_poll(dev, url):
        body = {"waitMs": 0, "guestBaseUrl": url}
        data = json.dumps(body).encode()
        ts, nonce = int(time.time() * 1000), secrets.token_hex(12)
        text = "\n".join([dev["deviceCode"], str(store), str(ts), nonce, "POST", "/admin-api/device/channel/poll",
                          hashlib.sha256(data).hexdigest()])
        sign = hmac.new(dev["secret"].encode(), text.encode(), hashlib.sha256).hexdigest()
        return call("POST", "/admin-api/device/channel/poll", tenant=T, body=body, headers={
            "X-Device-Store": str(store), "X-Device-Id": dev["deviceCode"], "X-Device-Ts": str(ts),
            "X-Device-Nonce": nonce, "X-Device-Sign": sign})

    def pass_gateway(p):
        b = p.split(".")[0]
        return base64.urlsafe_b64decode(b + "=" * (-len(b) % 4)).decode().split("|")[3]

    gw1 = adm("POST", "/device/register", {"deviceCode": "gwa-" + SUFFIX, "deviceType": "GATEWAY", "name": "网关 1"}, store=store)
    eg = call("POST", "/app-api/customer/room/enter", tenant=T, body={"scene": s1["scene"]})
    check("G2：登记了网关但网关还没上报店内地址：返回凭证、不返回网关地址", eg.get("offlinePass") and not eg.get("offlineGatewayUrl")
          and not eg.get("offlineOnly"), str(eg.get("offlineGatewayUrl")))
    gw_poll(gw1, "http://203.0.113.9:8090")
    eg = call("POST", "/app-api/customer/room/enter", tenant=T, body={"scene": s1["scene"]})
    check("G2：网关上报公网地址：不下发", not eg.get("offlineGatewayUrl"), str(eg.get("offlineGatewayUrl")))
    gw_poll(gw1, "http://192.168.10.2:8090/")
    eg = call("POST", "/app-api/customer/room/enter", tenant=T, body={"scene": s1["scene"]})
    check("G2：网关上报私网地址：随凭证下发（规范化）", eg.get("offlineGatewayUrl") == "http://192.168.10.2:8090"
          and pass_gateway(eg["offlinePass"]) == gw1["deviceCode"], str(eg.get("offlineGatewayUrl")))
    gw2 = adm("POST", "/device/register", {"deviceCode": "gwb-" + SUFFIX, "deviceType": "GATEWAY", "name": "网关 2"}, store=store)
    time.sleep(1.1)
    gw_poll(gw2, "")
    eg = call("POST", "/app-api/customer/room/enter", tenant=T, body={"scene": s1["scene"]})
    check("G2：一店两台网关：凭证由最近在线的网关 2 签，它没有店内地址 → 不拿网关 1 的地址顶替",
          pass_gateway(eg["offlinePass"]) == gw2["deviceCode"] and not eg.get("offlineGatewayUrl"), str(eg.get("offlineGatewayUrl")))
    gw_poll(gw2, "http://10.9.8.7:8090")
    eg = call("POST", "/app-api/customer/room/enter", tenant=T, body={"scene": s1["scene"]})
    check("G2：网关 2 上报私网地址后下发它的地址", pass_gateway(eg["offlinePass"]) == gw2["deviceCode"]
          and eg.get("offlineGatewayUrl") == "http://10.9.8.7:8090", str(eg.get("offlineGatewayUrl")))
    r4 = [r for r in rooms if r["roomType"] == "KTV_MEDIUM"][0]
    s4 = adm("POST", "/app/scene/room", {"roomId": r4["id"]}, store=store)
    call("POST", "/app-api/customer/room/enter", tenant=T, body={"scene": s4["scene"]}, expect_code=ROOM_NOT_OPEN)
    check("G2：网关没持门店租约（不算离线）时未开台的包房照常提示未开台，不签包房级凭证", True)
    rt2 = call("POST", "/app-api/customer/room/enter", tenant=T, body={"scene": s2["scene"]})["roomToken"]
    H1 = {"room-token": rt1}
    H2 = {"room-token": rt2}
    info = call("GET", "/app-api/customer/room/info", tenant=T, headers=H1)
    check("包房信息", info["roomNo"] == r1["roomNo"] and info["floorNo"] == 1)
    call("GET", "/app-api/customer/room/info", tenant=T, expect_code=ROOM_TOKEN_MISSING)
    call("GET", "/app-api/customer/room/info", tenant=T, headers={"room-token": "r.zz.short"}, expect_code=ROOM_TOKEN_INVALID)
    call("GET", "/app-api/customer/room/info", tenant=t2, headers=H1, expect_code=ROOM_TOKEN_INVALID)
    parts = rt1.split(".")
    call("GET", "/app-api/customer/room/info", tenant=T, headers={"room-token": parts[0] + ".1." + parts[2]},
         expect_code=ROOM_TOKEN_INVALID)
    check("不带令牌 / 格式错 / 换品牌 / 伪造门店编号 一律拒绝", True)
    call("POST", "/app-api/customer/room/enter", tenant=T, body={"scene": t2scene}, expect_code=TOKEN_TENANT_MISMATCH)
    check("别的品牌的包房码不能在本品牌进入", True)

    # ==================== 地图 ====================
    print("== 顾客版地图 / 定位码")
    maps = call("GET", "/app-api/customer/floor-map/list", tenant=T, headers=H1)
    els = [e for m in maps for e in m["elements"]]
    check("顾客版地图：两层，不含员工字段", len(maps) == 2 and all(m["audience"] == "CUSTOMER" for m in maps)
          and not any("staffOnly" in e or "roomType" in e or "staffNote" in e for e in els))
    loc = call("GET", f"/app-api/customer/floor-map/locator/resolve?code=L{SUFFIX}", tenant=T, headers=H1)
    check("定位码：位置、朝向、所在楼层顾客版地图", loc["x"] == 100 and loc["headingDeg"] == 90 and loc["map"]["audience"] == "CUSTOMER")
    # C1：删除楼层后，该楼层已发布的顾客版地图不再提供给顾客
    f5 = adm("POST", "/store/room/floor-create", {"floorNo": 5, "name": "5F 临时层"}, store=store)
    adm("PUT", "/store/floor-map/save-draft", {"floorId": f5, "canvasWidth": 400, "canvasHeight": 300, "elements": [
        {"id": "lm-5", "type": "LANDMARK", "shape": "RECT", "x": 10, "y": 10, "width": 30, "height": 30, "label": "观景台"}]},
        store=store)
    adm("POST", f"/store/floor-map/publish?floorId={f5}", store=store)
    check("C1：新楼层发布后顾客看到三层", len(call("GET", "/app-api/customer/floor-map/list", tenant=T, headers=H1)) == 3)
    adm("DELETE", f"/store/room/floor-delete?id={f5}", store=store)
    after = call("GET", "/app-api/customer/floor-map/list", tenant=T, headers=H1)
    check("C1：删除楼层后顾客版地图回到两层、不含已删楼层", len(after) == 2
          and all(e.get("label") != "观景台" for m in after for e in m["elements"]))

    # ==================== 点歌 ====================
    print("== 点歌（会话取自令牌）")
    caps = call("GET", "/app-api/karaoke/capabilities", tenant=T, headers=H1)
    check("点歌能力", "QUEUE_ADD" in caps["capabilities"] and caps["providerCode"] == "MOCK")
    songs = call("GET", "/app-api/karaoke/song/search?keyword=&pageSize=5", tenant=T, headers=H1)["list"]
    k = key()
    a1 = call("POST", "/app-api/karaoke/queue/add", tenant=T, headers=H1, body={"songId": songs[0]["songId"], "idempotencyKey": k})
    a1b = call("POST", "/app-api/karaoke/queue/add", tenant=T, headers=H1, body={"songId": songs[0]["songId"], "idempotencyKey": k})
    check("点歌幂等：同一幂等键重放返回同一指令", a1["commandId"] == a1b["commandId"])
    a2 = call("POST", "/app-api/karaoke/queue/add", tenant=T, headers=H1, body={"songId": songs[1]["songId"], "idempotencyKey": key()})
    a3 = call("POST", "/app-api/karaoke/queue/add", tenant=T, headers=H1, body={"songId": songs[2]["songId"], "idempotencyKey": key()})
    q = call("GET", "/app-api/karaoke/queue/get", tenant=T, headers=H1)
    check("已点队列属于本会话", str(q["sessionId"]) == str(sess1) and len(q["state"]["items"]) + (1 if q["state"]["nowPlaying"] else 0) == 3)
    call("POST", "/app-api/karaoke/queue/top", tenant=T, headers=H1, body={"entryId": a3["entryId"], "idempotencyKey": key()})
    call("POST", "/app-api/karaoke/queue/control", tenant=T, headers=H1, body={"action": "NEXT", "idempotencyKey": key()})
    q = call("GET", "/app-api/karaoke/queue/get", tenant=T, headers=H1)
    check("置顶 + 切歌：置顶的歌被切到正在播放", q["state"]["nowPlaying"] and q["state"]["nowPlaying"]["entryId"] == a3["entryId"])
    q2 = call("GET", "/app-api/karaoke/queue/get", tenant=T, headers=H2)
    check("另一包房的令牌只看到自己会话的队列（空）", str(q2["sessionId"]) == str(sess2) and not (q2["state"] or {}).get("items"))

    # ==================== 加钟确认码 ====================
    print("== 加钟确认码 + 预览 + 订阅消息")
    adm("POST", "/clock/rotation/work-status", {"technicianId": tech, "workStatus": "IDLE"}, store=store)
    seats = adm("GET", f"/clock/session/seats?sessionId={sess1}", store=store)
    order = adm("POST", "/clock/order/dispatch", {"sessionId": sess1, "seatId": seats[0]["id"], "itemId": item["id"],
                                                  "technicianId": tech, "idempotencyKey": key()}, store=store)
    call("POST", f"/admin-api/clock/tech/report-start?orderId={order['id']}", tech_token, T, store)
    my = call("GET", "/admin-api/clock/tech/my", tech_token, T, store)
    check("技师端当前钟带包房号 / 包房名", my["currentClock"]["roomNo"] == r1["roomNo"] and my["currentClock"]["roomName"])
    ext = call("POST", "/admin-api/clock/tech/request-extension", tech_token, T, store,
               {"orderId": order["id"], "units": 1, "idempotencyKey": key()})
    es = call("POST", "/admin-api/app/scene/clock-extension", tech_token, T, store, {"extToken": ext["token"]})
    check("技师用加钟令牌换确认码（scene ≤ 32）", len(es["scene"]) <= 32 and es["sceneType"] == "CLOCK_EXT")
    sent = [m for m in es["notified"] if m["templateKey"] == "CLOCK_EXTENSION_PENDING"]
    check("给本包房扫过码、授权过的顾客发了加钟待确认订阅消息（模拟通道）",
          len(sent) == 1 and sent[0]["status"] == "SENT" and sent[0]["channel"] == "MOCK")
    call("POST", "/admin-api/app/scene/clock-extension", tech_token, T, store, {"extToken": "not-a-token"},
         expect_code=EXT_NOT_EXISTS)
    check("无效加钟令牌不能换码", True)
    res = call("GET", f"/app-api/customer/scene/resolve?scene={es['scene']}", tenant=T)
    pv = res["extension"]
    check("顾客扫确认码：解出令牌 + 预览（项目、钟数、金额、技师工号、待确认）",
          res["sceneType"] == "CLOCK_EXT" and res["extToken"] == ext["token"] and pv["units"] == 1 and pv["amount"] == 19800
          and pv["techNo"] == tech_no and pv["status"] == "PENDING")
    pv2 = call("POST", "/app-api/customer/clock/extension/preview", tenant=T, body={"extToken": res["extToken"]})
    check("预览不消耗令牌", pv2["status"] == "PENDING")
    call("POST", "/app-api/customer/room/enter", tenant=T, body={"scene": es["scene"]}, expect_code=SCENE_TYPE_MISMATCH)
    check("加钟确认码不能当包房码进包房", True)
    cf = call("POST", "/app-api/customer/clock/extension/confirm", tenant=T, body={"extToken": res["extToken"]})
    cf2 = call("POST", "/app-api/customer/clock/extension/confirm", tenant=T, body={"extToken": res["extToken"]})
    check("确认加钟（重复确认幂等）", cf["status"] == "CONFIRMED" and cf2["extensionId"] == cf["extensionId"])
    call("POST", "/admin-api/app/scene/clock-extension", tech_token, T, store, {"extToken": ext["token"]},
         expect_code=SCENE_EXTENSION_INVALID)
    check("已确认的加钟不能再换码", True)
    adm("POST", f"/clock/order/finish?orderId={order['id']}", store=store)

    # ==================== 我的权益 / 绑定会员 / 存酒 ====================
    print("== 我的权益（营销 / 会员 / 交易真实数据）、绑定会员、存酒")
    tpl = adm("POST", "/marketing/coupon-template/save", {"code": "Q3" + SUFFIX, "name": "小程序减 10 元", "couponType": "CASH",
                                                         "faceValue": 1000, "minSpend": 0, "currency": "CNY", "validDays": 7,
                                                         "perMemberLimit": 5, "claimable": False})
    cpn = adm("POST", "/marketing/coupon/issue", {"templateId": tpl["id"], "memberId": member_id, "idempotencyKey": key()})
    assets = call("GET", "/app-api/customer/member/assets", tenant=T, headers={"member-token": mt, **H1})
    check("我的资产：券（真实发放）、积分、次卡列表；只看自己的", str(assets["memberId"]) == str(member_id)
          and any(str(c["id"]) == str(cpn["id"]) and c["status"] == "UNUSED" and c["name"] == "小程序减 10 元"
                  for c in assets["coupons"]) and assets["points"] is not None and isinstance(assets["cards"], list), str(assets))
    call("GET", "/app-api/customer/member/assets", tenant=T, headers=H1, expect_code=MEMBER_TOKEN_MISSING)
    call("GET", "/app-api/customer/member/assets", tenant=t2, headers={"member-token": mt}, expect_code=MEMBER_TOKEN_INVALID)
    check("没登录 / 换品牌查资产被拒", True)
    adm("POST", "/service/wine/deposit", {"memberId": member_id, "productName": "轩尼诗 VSOP", "unit": "瓶", "quantity": 2,
                                          "idempotencyKey": key()}, store=store)
    wines = call("GET", "/app-api/customer/wine/list", tenant=T, headers={"member-token": mt, **H1})
    check("我的存酒：本店、本人寄存的酒", len(wines) == 1 and wines[0]["productName"] == "轩尼诗 VSOP" and wines[0]["remaining"] == 2)
    b1 = call("POST", "/app-api/customer/room/bind-member", tenant=T, headers={"member-token": mt, **H1})
    b1b = call("POST", "/app-api/customer/room/bind-member", tenant=T, headers={"member-token": mt, **H1})
    sdet = adm("GET", f"/trade/session/get?id={sess1}", store=store)
    check("把自己绑到本包房消费（重复绑定幂等），前台会话可见会员", str(b1["memberId"]) == str(member_id) and b1b == b1
          and str(sdet["session"]["memberId"]) == str(member_id))
    bob = call("POST", "/app-api/wx/login", tenant=T, body={"code": "u:bob" + SUFFIX})["memberToken"]
    call("POST", "/app-api/wx/phone", tenant=T, headers={"member-token": bob},
         body={"code": "phone:137" + str(random.randint(10_000_000, 99_999_999))})
    call("POST", "/app-api/customer/room/bind-member", tenant=T, headers={"member-token": bob, **H1}, expect_code=SESSION_MEMBER_TAKEN)
    check("包房已绑别的会员：不能顶替", True)

    # ==================== 账单 ====================
    print("== 只读账单")
    bill = call("GET", "/app-api/trade/bill/my", tenant=T, headers=H1)
    svc = [i for i in bill["items"] if i["itemType"] == "SERVICE"]
    check("账单：本会话、含钟房写入的服务明细（2 个钟），未结账无应收",
          str(bill["sessionId"]) == str(sess1) and len(svc) == 1 and svc[0]["amount"] == 39600 and bill["amountDue"] is None)
    check("账单不含计价过程等内部字段", "pricingDetail" not in bill and "pricingRuleId" not in bill)
    bill2 = call("GET", "/app-api/trade/bill/my", tenant=T, headers=H2)
    check("另一包房令牌只看到自己的账单", str(bill2["sessionId"]) == str(sess2) and not bill2["items"])

    # ==================== 支付 ====================
    print("== 用券 + 小程序支付（收银模块统一支付通道：JSAPI 支付单 → 模拟回调 → 入账）")
    call("POST", "/app-api/wx-pay/prepay", tenant=T, headers=H1, body={"idempotencyKey": key()}, expect_code=PAY_BILL_NOT_SETTLING)
    check("未开始结账不能付", True)
    adm("POST", f"/trade/bill/start-settle?sessionId={sess1}", store=store)
    before = call("GET", "/app-api/trade/bill/my", tenant=T, headers=H1)
    call("POST", "/app-api/customer/bill/redeem-coupon", tenant=T, headers={"member-token": mt, **H2},
         body={"couponId": cpn["id"], "idempotencyKey": key()}, expect_code=NOT_MY_SESSION)
    ck = key()
    used = call("POST", "/app-api/customer/bill/redeem-coupon", tenant=T, headers={"member-token": mt, **H1},
                body={"couponId": cpn["id"], "idempotencyKey": ck})
    used2 = call("POST", "/app-api/customer/bill/redeem-coupon", tenant=T, headers={"member-token": mt, **H1},
                 body={"couponId": cpn["id"], "idempotencyKey": ck})
    after = call("GET", "/app-api/trade/bill/my", tenant=T, headers=H1)
    check("结账中用自己的券：账单减 10 元（同一幂等键只用一次）；别的包房不能用",
          used["amount"] == -1000 and used2["id"] == used["id"] and after["amountDue"] == before["amountDue"] - 1000,
          f"{before['amountDue']} → {after['amountDue']}")
    msgs = adm("POST", f"/app/notify/bill-due?sessionId={sess1}", store=store)
    msgs2 = adm("POST", f"/app/notify/bill-due?sessionId={sess1}", store=store)
    outbox = adm("GET", "/marketing/mock-channel/messages")
    check("推送账单待付订阅消息：经营销触达通道 MINI_APP 发出（同一应收只发一次）",
          len(msgs) == 1 and msgs[0]["status"] == "SENT" and msgs[0]["channel"] == "MOCK" and msgs2[0]["id"] == msgs[0]["id"]
          and any(m["channel"] == "MINI_APP" and "mock-tpl-bill-due" in (m["content"] or "") for m in outbox))
    bill = call("GET", "/app-api/trade/bill/my", tenant=T, headers=H1)
    due = bill["amountDue"] - bill["paidAmount"]
    pk = key()
    pre = call("POST", "/app-api/wx-pay/prepay", tenant=T, headers=H1, body={"idempotencyKey": pk})
    pre2 = call("POST", "/app-api/wx-pay/prepay", tenant=T, headers=H1, body={"idempotencyKey": pk})
    check("下单：收银支付单（JSAPI），金额 = 应收 − 已付（后端计算），返回模拟调起参数；同一幂等键同一单",
          pre["amount"] == due and pre["status"] == "PAYING" and pre["params"]["mock"] == "true"
          and pre["params"]["package"].startswith("prepay_id=") and pre2["orderNo"] == pre["orderNo"], str(pre))
    call("POST", "/app-api/wx-pay/prepay", tenant=T, headers=H1, body={"idempotencyKey": key()}, expect_code=PAY_NOTHING_DUE)
    check("支付中的金额占用待付：另一个幂等键不能再下一张", True)
    call("GET", f"/app-api/wx-pay/order?orderNo={pre['orderNo']}", tenant=T, headers=H2, expect_code=PAY_ORDER_NOT_EXISTS)
    call("POST", "/app-api/wx-pay/mock/notify", tenant=T, headers=H2, body={"orderNo": pre["orderNo"]},
         expect_code=PAY_ORDER_NOT_EXISTS)
    check("别的包房的令牌查不到、也「支付」不了本包房的支付单", True)
    results = parallel(5, lambda i: raw("POST", "/app-api/wx-pay/mock/notify", tenant=T, headers=H1,
                                        body={"orderNo": pre["orderNo"]}))
    oks = [r for r in results if r[0] == 0]
    check("并发重复模拟付款：都成功返回，支付单 SUCCESS 且已入账", len(oks) >= 1 and all(r[1]["status"] == "SUCCESS" for r in oks)
          and any(r[1]["applied"] for r in oks), str(results))
    detail = adm("GET", f"/trade/session/get?id={sess1}", store=store)
    wx = [p for p in detail["payments"] if p["method"] == "WECHAT"]
    check("交易收款只写一笔（方法 WECHAT，幂等键 payorder:<支付单号>），账单结清", len(wx) == 1 and wx[0]["amount"] == due
          and detail["bill"]["status"] == "PAID" and wx[0]["idempotencyKey"] == "payorder:" + pre["orderNo"], str(detail["payments"]))
    orders = adm("GET", f"/pay/order/list-by-bill?billId={detail['bill']['id']}", store=store)
    check("收银支付单里能看到小程序付款（交班 / 退款 / 对账同一张表）", len(orders) == 1 and orders[0]["payMode"] == "JSAPI"
          and orders[0]["applyStatus"] == "APPLIED" and orders[0]["channel"] == "WECHAT")
    call("GET", "/app-api/customer/room/info", tenant=T, headers=H1, expect_code=ROOM_TOKEN_SESSION_ENDED)
    call("GET", "/app-api/karaoke/queue/get", tenant=T, headers=H1, expect_code=ROOM_TOKEN_INVALID)
    check("结账后会话令牌失效（先报会话已结束，随后令牌被吊销）", True)

    # 资金兜底：顾客已在小程序发起付款、店员同时收了现金结清 → 顾客付款到账时账单已不能入账 → 原路自动退款
    print("== 资金兜底：小程序付款与现金同时结清同一账单")
    adm("POST", "/trade/bill/add-item", {"sessionId": sess2, "itemType": "PRODUCT", "name": "果盘", "quantity": 1,
                                        "unitPrice": 8800, "idempotencyKey": key()}, store=store)
    bill2 = adm("POST", f"/trade/bill/start-settle?sessionId={sess2}", store=store)
    pa = call("POST", "/app-api/wx-pay/prepay", tenant=T, headers=H2, body={"idempotencyKey": key()})
    adm("POST", "/trade/bill/pay", {"billId": bill2["id"], "method": "CASH", "amount": bill2["amountDue"] - bill2["paidAmount"],
                                    "idempotencyKey": key()}, store=store)
    res = adm("POST", "/pay/debug/mock/pay-success", {"tenantId": T, "storeId": store, "orderNo": pa["orderNo"]})
    order_a = adm("GET", f"/pay/order/get?orderNo={pa['orderNo']}", store=store)["order"]
    detail2 = adm("GET", f"/trade/session/get?id={sess2}", store=store)
    check("账单已被现金结清：小程序付款不入账、原路自动退款（REJECTED + 退款单号），账单不超付",
          res["result"] == "REJECTED" and order_a["applyStatus"] == "REJECTED" and (order_a["autoRefundNo"] or "").startswith("AR")
          and not [p for p in detail2["payments"] if p["method"] == "WECHAT"]
          and detail2["bill"]["paidAmount"] == detail2["bill"]["amountDue"], str(order_a))

    # ==================== E4：超时转加钟 + 顾客自助结账 ====================
    print("== E4 超时转加钟（clock.overtime.offerExtension）：系统邀请 → 订阅消息 + 确认码 → 顾客确认按加钟计费；不确认不收费")

    def clock_advance(minutes):
        call("POST", f"/admin-api/trade/debug/clock/advance?minutes={minutes}", admin, 1)

    r4 = [r for r in rooms if r["roomType"] == "KTV_MEDIUM"][0]
    s4 = adm("POST", "/app/scene/room", {"roomId": r4["id"]}, store=store)
    adm("POST", "/trade/session/open", {"roomId": r4["id"], "guestCount": 1, "idempotencyKey": key()}, store=store)
    H1b = {"room-token": call("POST", "/app-api/customer/room/enter", tenant=T, body={"scene": s4["scene"]})["roomToken"]}
    sess3 = adm("POST", "/trade/session/open", {"roomId": r2["id"], "guestCount": 2, "idempotencyKey": key()}, store=store)
    rt3 = call("POST", "/app-api/customer/room/enter", tenant=T, headers={"member-token": mt}, body={"scene": s2["scene"]})["roomToken"]
    H3 = {"room-token": rt3}
    call("POST", "/app-api/wx/subscribe/accept", tenant=T, headers={"member-token": mt},
         body={"templateKeys": ["CLOCK_EXTENSION_PENDING"]})
    seats3 = adm("GET", f"/clock/session/seats?sessionId={sess3}", store=store)
    o3 = adm("POST", "/clock/order/dispatch", {"sessionId": sess3, "seatId": seats3[0]["id"], "itemId": item["id"],
                                               "technicianId": tech, "idempotencyKey": key()}, store=store)
    call("POST", f"/admin-api/clock/tech/report-start?orderId={o3['id']}", tech_token, T, store)
    clock_advance(66)
    check("E4 默认不开启：超时也不发起邀请", adm("POST", "/clock/overtime/scan", store=store) == [])
    seen_msgs = {m["msgId"] for m in adm("GET", "/marketing/mock-channel/messages")}
    adm("POST", "/store/config/set", {"key": "clock.overtime.offerExtension", "level": "STORE", "value": "true"}, store=store)
    # 定时扫描（每分钟）也可能先发起：以邀请结果为准，两次手动扫描合计最多 1 个
    offers = adm("POST", "/clock/overtime/scan", store=store)
    again = adm("POST", "/clock/overtime/scan", store=store)
    pending = call("GET", "/app-api/customer/clock/overtime/pending", tenant=T, headers=H3)
    check("E4 开启后：超时（超过计划下钟 + 5 分钟容差）发起 1 个加钟邀请，重复扫描不重复邀请",
          len(offers) + len(again) <= 1 and len(pending) == 1 and str(pending[0]["orderId"]) == str(o3["id"])
          and pending[0]["units"] == 1 and pending[0]["amount"] == 19800 and again == [], str(offers))
    offers = pending
    check("E4 顾客包房页看到超时加钟邀请（项目、技师工号、金额、门店时区）", len(pending) == 1
          and pending[0]["techNo"] == tech_no and pending[0]["amount"] == 19800 and pending[0]["timezone"] == "Asia/Shanghai")
    check("E4 别的包房看不到", call("GET", "/app-api/customer/clock/overtime/pending", tenant=T, headers=H1b) == [])
    outbox = adm("GET", "/marketing/mock-channel/messages")
    ot_msgs = [m for m in outbox if "服务已超时" in (m["content"] or "") and m["msgId"] not in seen_msgs]
    check("E4 给授权过订阅的顾客发了\"是否加钟\"订阅消息（经营销触达通道 MINI_APP），消息带加钟确认码",
          len(ot_msgs) == 1 and ot_msgs[0]["channel"] == "MINI_APP" and "scene=" in ot_msgs[0]["content"], str(ot_msgs))
    ot_scene = json.loads(ot_msgs[0]["content"])["page"].split("scene=")[1]
    res3 = call("GET", f"/app-api/customer/scene/resolve?scene={ot_scene}", tenant=T)
    check("E4 扫消息里的确认码：CLOCK_EXT 预览待确认、加 1 个钟", res3["sceneType"] == "CLOCK_EXT"
          and res3["extension"]["status"] == "PENDING" and res3["extension"]["units"] == 1)
    # 自助结账前置检查（顺带）：未开启 / 待确认加钟
    call("POST", "/app-api/trade/bill/self-checkout", tenant=T, headers=H3, expect_code=SELF_CHECKOUT_DISABLED)
    check("E4 自助结账默认关闭：拒绝；账单页 selfCheckoutEnabled=false",
          call("GET", "/app-api/trade/bill/my", tenant=T, headers=H3)["selfCheckoutEnabled"] is False)
    adm("POST", "/store/config/set", {"key": "trade.selfCheckout.enabled", "level": "STORE", "value": "true"}, store=store)
    call("POST", "/app-api/trade/bill/self-checkout", tenant=T, headers=H3, expect_code=SELF_CHECKOUT_EXTENSION_PENDING)
    check("E4 有待确认的加钟：不能自助结账", True)
    call("POST", "/app-api/customer/clock/overtime/confirm", tenant=T, headers=H1b, body={"extensionId": offers[0]["extensionId"]},
         expect_code=EXT_NOT_EXISTS)
    check("E4 别的包房的令牌不能确认本包房的邀请", True)
    c3 = call("POST", "/app-api/customer/clock/overtime/confirm", tenant=T, headers=H3, body={"extensionId": offers[0]["extensionId"]})
    c3b = call("POST", "/app-api/customer/clock/overtime/confirm", tenant=T, headers=H3, body={"extensionId": offers[0]["extensionId"]})
    check("E4 顾客在包房页确认超时加钟（重复确认幂等），计划下钟顺延一个钟", c3["status"] == "CONFIRMED"
          and c3b["extensionId"] == c3["extensionId"] and call("GET", "/app-api/customer/clock/overtime/pending", tenant=T, headers=H3) == [])
    call("POST", "/app-api/trade/bill/self-checkout", tenant=T, headers=H3, expect_code=SELF_CHECKOUT_CLOCK_ACTIVE)
    check("E4 有进行中的钟：不能自助结账", True)
    clock_advance(66)  # 132 分钟 > 已确认 120 分钟 + 5：再次超时
    adm("POST", "/clock/overtime/scan", store=store)
    offers2 = call("GET", "/app-api/customer/clock/overtime/pending", tenant=T, headers=H3)
    check("E4 确认后再次超时：新的超时区间再邀请一次", len(offers2) == 1 and offers2[0]["extensionId"] != offers[0]["extensionId"])
    fin = adm("POST", f"/clock/order/finish?orderId={o3['id']}", store=store)
    bill3 = call("GET", "/app-api/trade/bill/my", tenant=T, headers=H3)
    svc3 = [i for i in bill3["items"] if i["itemType"] == "SERVICE"]
    audits = adm("GET", f"/clock/audit/list?businessDate={o3['businessDate']}", store=store)
    mine = [a for a in audits if str(a["orderId"]) == str(o3["id"])]
    check("E4 下钟：确认的超时加钟按加钟计费（2 个钟 396 元）；第二次没确认的超时部分不收费并写审计",
          fin["billedUnits"] == 2 and len(svc3) == 1 and svc3[0]["amount"] == 39600
          and sum(1 for a in mine if a["eventType"] == "OVERTIME_OFFERED") == 2
          and any(a["eventType"] == "OVERTIME_UNCONFIRMED" for a in mine)
          and any(a["eventType"] == "EXTENSION_EXPIRED" or a["eventType"] == "EXTENSION_CANCELLED" for a in mine), str(mine))

    print("== E4 顾客自助结账（trade.selfCheckout.enabled）：未出品拒绝、与店员并发互斥、只计价一次、小程序支付结清")
    cat = adm("POST", "/service/menu/category/save", {"name": "E4 小吃" + SUFFIX, "sort": 9, "status": 0})
    fruit = adm("POST", "/service/menu/product/save", {"categoryId": cat["id"], "code": "E4F" + SUFFIX, "name": "E4 果盘",
                                                       "station": "KITCHEN", "currency": "CNY",
                                                       "specs": [{"specName": "标准", "price": 6800}]})
    placed = adm("POST", "/service/order/place", {"sessionId": sess3, "lines": [{"skuId": fruit["skus"][0]["id"], "quantity": 1}],
                                                  "idempotencyKey": key()}, store=store)
    call("POST", "/app-api/trade/bill/self-checkout", tenant=T, headers=H3, expect_code=SELF_CHECKOUT_ORDER_UNDELIVERED)
    check("E4 有未出品的点单：不能自助结账", True)
    for tk in placed["tickets"]:
        adm("POST", f"/service/ticket/done?id={tk['id']}", store=store)
    check("E4 账单页显示自助结账按钮（门店已开启）",
          call("GET", "/app-api/trade/bill/my", tenant=T, headers=H3)["selfCheckoutEnabled"] is True)
    results = []

    def customer(i):
        return raw("POST", "/app-api/trade/bill/self-checkout", tenant=T, headers=H3)

    def staff(i):
        return raw("POST", f"/admin-api/trade/bill/start-settle?sessionId={sess3}", admin, T, store)

    with ThreadPoolExecutor(max_workers=7) as pool:
        futs = [pool.submit(customer, i) for i in range(6)] + [pool.submit(staff, 0)]
        results = [f.result() for f in futs]
    cust = results[:6]
    staff_r = results[6]
    detail3 = adm("GET", f"/trade/session/get?id={sess3}", store=store)
    fee_lines = [i for i in detail3["items"] if i["itemType"] == "ROOM_FEE"]
    due3 = detail3["bill"]["amountDue"] - detail3["bill"]["paidAmount"]
    check("E4 6 个顾客请求 + 店员同时开始结账：全部成功或幂等返回，房费只计一次，待付一致",
          all(r[0] == 0 for r in cust) and staff_r[0] in (0, BILL_NOT_OPEN) and len(fee_lines) == 1
          and detail3["bill"]["status"] == "SETTLING" and all(r[1]["toPay"] == due3 for r in cust)
          and sum(1 for r in cust if r[1]["started"]) == (0 if staff_r[0] == 0 else 1), str([r[:1] for r in results]))
    again3 = call("POST", "/app-api/trade/bill/self-checkout", tenant=T, headers=H3)
    check("E4 结账中再次点自助结账：幂等返回同一应收，不重复计价", again3["started"] is False and again3["toPay"] == due3
          and len([i for i in adm("GET", f"/trade/session/get?id={sess3}", store=store)["items"] if i["itemType"] == "ROOM_FEE"]) == 1)
    pay3 = call("POST", "/app-api/wx-pay/prepay", tenant=T, headers=H3, body={"idempotencyKey": key()})
    done3 = call("POST", "/app-api/wx-pay/mock/notify", tenant=T, headers=H3, body={"orderNo": pay3["orderNo"]})
    final3 = adm("GET", f"/trade/session/get?id={sess3}", store=store)
    check("E4 自助结账后小程序支付：金额 = 待付，入账后账单结清", pay3["amount"] == due3 and done3["applied"]
          and final3["bill"]["status"] == "PAID")
    call("POST", "/app-api/trade/bill/self-checkout", tenant=T, headers=H3, expect_code=ROOM_TOKEN_SESSION_ENDED)
    check("E4 结清后会话令牌失效，不能再自助结账", True)
    adm("DELETE", "/store/config/delete?key=trade.selfCheckout.enabled&level=STORE", store=store)
    adm("DELETE", "/store/config/delete?key=clock.overtime.offerExtension&level=STORE", store=store)
    call("POST", "/admin-api/trade/debug/clock/reset", admin, 1)

    # ==================== 吊销 / 过期 ====================
    print("== 吊销包房码、会话外操作")
    adm("POST", f"/app/scene/revoke?id={s3['id']}", store=store)
    adm("POST", "/trade/session/open", {"roomId": r3["id"], "guestCount": 1, "idempotencyKey": key()}, store=store)
    call("POST", "/app-api/customer/room/enter", tenant=T, body={"scene": s3["scene"]}, expect_code=SCENE_REVOKED)
    check("吊销后的包房码不能进入", True)
    sess1b = adm("POST", "/trade/session/open", {"roomId": r1["id"], "guestCount": 2, "idempotencyKey": key()}, store=store)
    e1b = call("POST", "/app-api/customer/room/enter", tenant=T, body={"scene": s1["scene"]})
    check("同一包房再开台：重新扫码拿到新会话的令牌（旧令牌仍无效）", str(e1b["room"]["sessionId"]) == str(sess1b)
          and raw("GET", "/app-api/customer/room/info", tenant=T, headers=H1)[0] == ROOM_TOKEN_INVALID)
    adm("POST", "/trade/session/cancel", {"sessionId": sess1b, "idempotencyKey": key()}, store=store)
    call("GET", "/app-api/trade/bill/my", tenant=T, headers={"room-token": e1b["roomToken"]}, expect_code=ROOM_TOKEN_SESSION_ENDED)
    check("误开台取消后会话令牌失效", True)
    logout = call("POST", "/app-api/wx/logout", tenant=T, headers={"member-token": mt})
    call("GET", "/app-api/wx/member/me", tenant=T, headers={"member-token": mt}, expect_code=MEMBER_TOKEN_INVALID)
    check("退出登录后登录令牌失效", logout is True)
    msgs = adm("GET", "/app/message/list", store=store)
    check("订阅消息发送记录可查（模拟通道记录内容）", any(m["templateKey"] == "BILL_DUE" for m in msgs)
          and any(m["templateKey"] == "CLOCK_EXTENSION_PENDING" for m in msgs))

    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    try:
        main()
    except AssertionError as e:
        print(f"\n✗ {e}\n已通过 {len(PASSED)} 项")
        sys.exit(1)
