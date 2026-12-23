#!/usr/bin/env python3
"""
顾客小程序自助预订（I1）端到端验收：可订门店 / 时段 / 房型（不泄露占用）、登录与手机号、下单幂等、每人上限、并发抢最后一间、
规则（开关、提前量、时段、爽约后须付定金 / 禁止）、定金（小程序支付通道、回调重放、金额）、到期未付自动释放、
释放后钱才到（有房自动重占、没房原路退款）、取消退定金、自动分房、一键到店、结账自动抵扣定金 / 取消结账退回抵扣、
消费低于定金自动退回、订阅消息（成功 / 提醒 / 取消）、门店停用自动取消、限流、越权（别人 / 别的品牌 / 别的门店）、每日对账。

前提：服务已在 BASE_URL 启动，本地配置 + moozu.debug.clock-enabled=true（默认），且
  --moozu.app.reservation-scan-ms=1000（默认 30 秒，端到端调快）。需要本机 su postgres（核对数据库、造极端状态），库名 RSV_E2E_DB。
用法：BASE_URL=http://127.0.0.1:48096 RSV_E2E_DB=moozu_i1 python3 -I backend/scripts/e2e/app_reservation_e2e.py
"""
import json
import os
import random
import string
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone

ROOT = os.environ.get("BASE_URL", "http://127.0.0.1:48096")
DB = os.environ.get("RSV_E2E_DB", "moozu_i1")
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []
TZ = timezone(timedelta(hours=8))

TOO_MANY = 429
MEMBER_TOKEN_MISSING = 1_114_000_003
MEMBER_TOKEN_INVALID = 1_114_000_004
NEED_PHONE = 1_114_007_000
NOT_EXISTS = 1_110_005_000
DISABLED, SLOT_INVALID, FULL, LIMIT, BLOCKED, PAY_UNAVAILABLE, TOO_LATE, NOT_PAYABLE = (1_110_005_020 + i for i in range(8))


def raw(method, path, token=None, tenant=None, store=None, body=None, headers=None):
    h = {"Content-Type": "application/json"}
    if token:
        h["Authorization"] = "Bearer " + token
    if tenant:
        h["tenant-id"] = str(tenant)
    if store:
        h["store-id"] = str(store)
    h.update(headers or {})
    req = urllib.request.Request(ROOT + path, data=json.dumps(body).encode() if body is not None else None, method=method, headers=h)
    try:
        with urllib.request.urlopen(req, timeout=60) as resp:
            r = json.loads(resp.read())
    except urllib.error.HTTPError as e:
        r = json.loads(e.read() or b"{}")
    return r.get("code"), r.get("data"), r.get("msg")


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


def psql(sql):
    p = subprocess.run(["su", "postgres", "-c", f"psql -d {DB} -v ON_ERROR_STOP=1 -tA"], input=sql, capture_output=True, text=True)
    if p.returncode:
        raise AssertionError(p.stderr)
    return p.stdout.strip()


def until(name, fn, seconds=20):
    end = time.time() + seconds
    while time.time() < end:
        v = fn()
        if v:
            return v
        time.sleep(0.5)
    raise AssertionError(f"失败：{name}（{seconds} 秒内没有等到）")


def main():
    print(f"== 准备（后缀 {SUFFIX}）")
    admin = call("POST", "/admin-api/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]
    T = 1

    def adm(method, path, body=None, store=None, expect_code=0):
        return call(method, "/admin-api" + path, admin, T, store, body, expect_code)

    clock = {"min": 0}

    def advance(minutes):
        adm("POST", f"/trade/debug/clock/advance?minutes={minutes}")
        clock["min"] += minutes

    adm("POST", "/trade/debug/clock/reset")
    try:
        run(adm, advance, clock, admin, T)
    finally:
        adm("POST", "/trade/debug/clock/reset")
    print(f"\n全部通过：{len(PASSED)} 项")


def run(adm, advance, clock, admin, T):
    def now():
        return datetime.now(TZ).replace(tzinfo=None) + timedelta(minutes=clock["min"])

    # 固定从门店当地 13:0x 开始，时段判断不受运行时刻影响
    target = now().replace(hour=13, minute=2, second=0)
    if target < now():
        target += timedelta(days=1)
    advance(int((target - now()).total_seconds() // 60) + 1)
    today = now().date()

    def at(hour, minute=0, day=0):
        return (datetime.combine(today, datetime.min.time()) + timedelta(days=day, hours=hour, minutes=minute)).strftime("%Y-%m-%dT%H:%M")

    entity = adm("POST", "/store/legal-entity/save", {"name": "预订公司" + SUFFIX, "entityType": 1})

    def new_store(name, groups):
        return adm("POST", "/store/store/setup", {"legalEntityId": entity, "code": name + SUFFIX, "name": f"预订{name}店{SUFFIX}",
                   "timezone": "Asia/Shanghai", "currency": "CNY", "address": "测试路 1 号", "contactPhone": "02012345678",
                   "floors": [{"floorNo": 1, "roomGroups": groups}]})

    store = new_store("A", [{"roomType": "KTV_MEDIUM", "count": 2}, {"roomType": "SPA", "count": 1}, {"roomType": "KTV_LARGE", "count": 6}])
    storeB = new_store("B", [{"roomType": "KTV_MEDIUM", "count": 1}])

    def conf(k, v, s=None):
        adm("POST", "/store/config/set", {"key": "service.reservation." + k, "level": "STORE", "value": str(v)}, store=s or store)

    # ---------- 顾客 ----------
    class Guest:
        def __init__(self, name, tenant=T, phone=True):
            self.tenant = tenant
            self.mobile = "138" + str(random.randint(10_000_000, 99_999_999))
            r = call("POST", "/app-api/wx/login", tenant=tenant, body={"code": f"u:{name}{SUFFIX}"})
            self.h = {"member-token": r["memberToken"]}
            if phone:
                self.bind()

        def bind(self):
            call("POST", "/app-api/wx/phone", tenant=self.tenant, headers=self.h, body={"code": "phone:" + self.mobile})

        def get(self, path, expect=0):
            return call("GET", "/app-api/reservation" + path, tenant=self.tenant, headers=self.h, expect_code=expect)

        def post(self, path, body, expect=0):
            return call("POST", "/app-api/reservation" + path, tenant=self.tenant, headers=self.h, body=body, expect_code=expect)

        def book(self, start, room_type="KTV_MEDIUM", s=None, guests=2, k=None, expect=0, **more):
            return self.post("/create", {"storeId": s or store, "roomType": room_type, "startLocal": start, "guestCount": guests,
                                         "idempotencyKey": k or key(), **more}, expect)

        def pay(self, rid):
            return call("POST", "/app-api/wx-pay/mock/deposit", tenant=self.tenant, headers=self.h, body={"reservationId": rid})

    print("== 开关与可订查询")
    alice = Guest("alice", phone=False)
    call("GET", "/app-api/reservation/stores", tenant=T, expect_code=MEMBER_TOKEN_MISSING)
    ids = lambda: {str(x["storeId"]) for x in alice.get("/stores")}
    check("默认不开放：门店不在列表里", not ids() & {str(store), str(storeB)})
    alice.get(f"/availability?storeId={store}", DISABLED)
    conf("online.enabled", "true")
    lst = [x for x in alice.get("/stores") if str(x["storeId"]) == str(store)]
    check("开启后出现，带地址与电话", len(lst) == 1 and lst[0]["address"] == "测试路 1 号" and lst[0]["phone"] == "02012345678")
    check("没开启的门店仍不出现", str(storeB) not in ids())
    av = alice.get(f"/availability?storeId={store}&date={today}&guests=2")
    lv = {s["startLocal"]: s["levels"] for s in av["slots"]}
    check("可订时段：半小时一档、去掉不够提前 30 分钟的、到 23 点", min(lv) == at(14, 0) and max(lv) == at(23) and len(lv) == 19, f"{min(lv)} {max(lv)} {len(lv)}")
    check("只返回有房 / 紧张 / 已满，没有包房号与数量", lv[at(19)] == {"KTV_MEDIUM": "FEW", "KTV_LARGE": "AVAILABLE", "SPA": "FEW"}
          and "roomNo" not in json.dumps(av) and "roomId" not in json.dumps(av), lv[at(19)])
    big = alice.get(f"/availability?storeId={store}&date={today}&guests=8")
    check("人数坐不下的房型不列出（足疗房 2 个客位）", "SPA" not in {t["roomType"] for t in big["types"]})
    check("超出可提前天数：没有时段", alice.get(f"/availability?storeId={store}&date={today + timedelta(days=15)}")["slots"] == [])

    print("== 下单")
    alice.book(at(19), expect=NEED_PHONE)
    alice.bind()
    k = key()
    a1 = alice.book(at(19), k=k, guestName="爱丽丝", remark="靠窗")
    check("系统自动确认、不用付定金", a1["status"] == "BOOKED" and a1["depositStatus"] == "NONE" and a1["startLocal"] == at(19)
          and a1["endLocal"] == at(22) and a1["holdUntilLocal"] == at(19, 15) and a1["cancellable"])
    with ThreadPoolExecutor(8) as pool:
        same = list(pool.map(lambda _: alice.book(at(19), k=k)["id"], range(6)))
    check("同一幂等键并发重复提交：都是同一单", set(same) == {a1["id"]})
    for bad in (at(19, 10), at(11), at(13, 0), at(19, day=20)):
        alice.book(bad, expect=SLOT_INVALID)
    check("不是可选时段 / 太早 / 太晚的都被拒", True)
    rows = adm("GET", f"/service/reservation/list?businessDate={today}", store=store)
    row = next(r for r in rows if r["reservation"]["id"] == a1["id"])
    check("店员列表能看到，来源小程序、手机号脱敏", row["reservation"]["source"] == "MINI_APP" and "****" in row["mobileMasked"]
          and row["reservation"]["guestName"] == "爱丽丝")
    alice.book(at(20, day=1), room_type="KTV_LARGE")
    alice2 = alice.get("/mine")
    check("我的预订：两单", len(alice2) == 2 and all(r["roomNo"] is None for r in alice2))
    alice.book(at(14, day=2), room_type="KTV_LARGE", expect=LIMIT)
    check("每人同时最多 2 个有效预订", True)

    print("== 并发抢最后一间")
    guests = [Guest(f"race{i}") for i in range(10)]
    with ThreadPoolExecutor(10) as pool:
        res = list(pool.map(lambda g: raw("POST", "/app-api/reservation/create", tenant=T, headers=g.h, body={
            "storeId": store, "roomType": "KTV_MEDIUM", "startLocal": at(19, 30), "guestCount": 2, "idempotencyKey": key()}), guests))
    wins = [i for i, r in enumerate(res) if r[0] == 0]
    check("中包剩 1 间，10 人同时抢：只成功 1 个，其余提示订满", len(wins) == 1 and all(r[0] == FULL for r in res if r[0]), [r[0] for r in res])
    winner = guests[wins[0]]
    wid = res[wins[0]][1]["id"]
    lv = {s["startLocal"]: s["levels"]["KTV_MEDIUM"] for s in alice.get(f"/availability?storeId={store}&date={today}")["slots"]}
    check("19:00 起显示已满，22:30 仍可订", lv[at(19)] == "FULL" and lv[at(22, 30)] != "FULL", lv)
    adm("POST", "/service/reservation/create", {"roomType": "KTV_MEDIUM", "startLocal": at(19), "endLocal": at(21), "guestName": "电话客",
        "guestCount": 2, "mobile": "13600000001", "idempotencyKey": key()}, store=store, expect_code=1_110_005_003)
    check("店员登记也看得到线上占用（同一容量）", True)

    print("== 越权")
    bob = next(g for i, g in enumerate(guests) if i != wins[0])
    bob.get(f"/get?id={a1['id']}", NOT_EXISTS)
    bob.post("/cancel", {"reservationId": a1["id"]}, NOT_EXISTS)
    bob.post("/deposit/prepay", {"reservationId": a1["id"]}, NOT_EXISTS)
    check("看不到、取消不了、付不了别人的预订", bob.get("/mine") == [])
    nophone = Guest("nophone", phone=False)
    check("没授权手机号的看不到任何预订", nophone.get("/mine") == [])
    nophone.get(f"/get?id={a1['id']}", NOT_EXISTS)
    pkg = adm("POST", "/system/tenant-package/create", {"name": "rsv-" + SUFFIX, "status": 0,
                                                        "menuIds": adm("GET", "/system/tenant-package/get?id=111")["menuIds"]})
    t2 = adm("POST", "/system/tenant/create", {"name": "预订二" + SUFFIX, "contactName": "老板", "contactMobile": "13800000009", "status": 0,
                                              "packageId": pkg, "expireTime": "2099-12-31T00:00:00", "accountCount": 20,
                                              "username": "rsvboss" + SUFFIX, "password": "Boss@12345"})
    call("GET", "/app-api/reservation/mine", tenant=t2, headers=alice.h, expect_code=MEMBER_TOKEN_INVALID)
    other = Guest("alice", tenant=t2, phone=False)
    check("同一微信在别的品牌：看不到本品牌的门店与预订", other.get("/mine") == [] and other.get("/stores") == [])
    other.get(f"/get?id={a1['id']}", NOT_EXISTS)
    other.get(f"/availability?storeId={store}", DISABLED)
    adm("GET", f"/service/reservation/get?id={a1['id']}", store=storeB, expect_code=NOT_EXISTS)
    check("别的品牌 / 别的门店都查不到", True)

    print("== 取消")
    c = winner.post("/cancel", {"reservationId": wid})
    check("顾客取消，时段立即放出来", c["status"] == "CANCELLED" and c["cancelType"] == "CUSTOMER"
          and winner.post("/cancel", {"reservationId": wid})["status"] == "CANCELLED")

    print("== 定金")
    conf("online.depositRequired", "true")
    conf("online.deposit.KTV_MEDIUM", 5000)
    carol = Guest("carol")
    # 同库跑过收银端到端时，品牌可能已有默认微信子商户：先临时停用，造出"没开通微信收款"
    brand_mch = psql(f"SELECT id FROM moozu_pay_merchant WHERE tenant_id={T} AND scope_store_id=0 AND channel='WECHAT' AND status=0 AND deleted=0").split()
    for m in brand_mch:
        psql(f"UPDATE moozu_pay_merchant SET status=1 WHERE id={m}")
    try:
        carol.book(at(20), expect=PAY_UNAVAILABLE)
    finally:
        for m in brand_mch:
            psql(f"UPDATE moozu_pay_merchant SET status=0 WHERE id={m}")
    check("要付定金但门店没开通微信收款：直接说明，不留付不了钱的预订", carol.get("/mine") == [])
    adm("POST", "/pay/merchant/save", {"channel": "WECHAT", "scopeStoreId": store, "subMchId": "rsv" + SUFFIX, "secret": "s" * 12 + SUFFIX}, store=store)
    check("可订查询带出定金金额", {t["roomType"]: t["depositAmount"] for t in carol.get(f"/availability?storeId={store}")["types"]}["KTV_MEDIUM"] == 5000)
    carol_sub = call("POST", "/app-api/wx/subscribe/accept", tenant=T, headers=carol.h, body={
        "templateKeys": ["RESERVATION_SUCCESS", "RESERVATION_REMIND", "RESERVATION_CANCELLED"]})
    check("一次授权三种通知各 1 条", set(carol_sub.values()) == {1})
    c1 = carol.book(at(20))
    check("待付定金，15 分钟内有效", c1["depositStatus"] == "PENDING" and c1["depositAmount"] == 5000 and 800 < c1["payRemainingSeconds"] <= 900)
    p1 = carol.post("/deposit/prepay", {"reservationId": c1["id"]})
    p2 = carol.post("/deposit/prepay", {"reservationId": c1["id"]})
    check("下单金额 = 服务端定金；重复点是同一张支付单", p1["amount"] == 5000 and p1["orderNo"] == p2["orderNo"] and p1["params"]["mock"] == "true")
    check("付款前查状态：支付中", carol.get(f"/deposit/order?reservationId={c1['id']}")["status"] == "PAYING")
    paid = carol.pay(c1["id"])
    check("付款成功 → 定金已收", paid["applied"] and carol.get(f"/get?id={c1['id']}")["depositStatus"] == "PAID")
    adm("POST", "/pay/debug/mock/pay-success", {"tenantId": T, "storeId": store, "orderNo": p1["orderNo"]})
    check("回调重放：不重复入账", carol.get(f"/get?id={c1['id']}")["depositStatus"] == "PAID"
          and psql(f"SELECT apply_status FROM moozu_pay_order WHERE order_no='{p1['orderNo']}'") == "APPLIED")
    carol.post("/deposit/prepay", {"reservationId": c1["id"]}, NOT_PAYABLE)

    def msgs(g, rid):
        return psql(f"SELECT template_key || ':' || status FROM moozu_app_wx_message WHERE biz_key LIKE 'rsv:{rid}:%' ORDER BY id").split()
    check("自动发「预订成功」", until("预订成功通知", lambda: msgs(carol, c1["id"])) == ["RESERVATION_SUCCESS:SENT"])

    print("== 到期未付自动释放；释放后钱才到")
    dave, erin = Guest("dave"), Guest("erin")
    d1 = dave.book(at(20), room_type="SPA")
    dpay = dave.post("/deposit/prepay", {"reservationId": d1["id"]})
    erin.book(at(20), room_type="SPA", expect=FULL)
    advance(16)
    until("自动释放", lambda: psql(f"SELECT cancel_type FROM moozu_svc_reservation WHERE id={d1['id']}") == "UNPAID")
    check("没人操作也自动释放，不算爽约", dave.get(f"/get?id={d1['id']}")["status"] == "CANCELLED")
    until("向通道关单", lambda: psql(f"SELECT status FROM moozu_pay_order WHERE order_no='{dpay['orderNo']}'") == "CLOSED")
    check("过期支付单已向通道关闭", True)
    # 钱晚到（释放与付款同时发生）：在扫描关单之前付
    f1 = dave.book(at(20), room_type="SPA")
    fpay = dave.post("/deposit/prepay", {"reservationId": f1["id"]})
    adm("POST", "/pay/debug/mock/pay-success", {"tenantId": T, "storeId": store, "orderNo": fpay["orderNo"], "deliver": False})
    psql(f"UPDATE moozu_svc_reservation SET status='CANCELLED', cancel_type='UNPAID', deposit_status='NONE' WHERE id={f1['id']}")
    until("自动重占", lambda: psql(f"SELECT status || deposit_status FROM moozu_svc_reservation WHERE id={f1['id']}") == "BOOKEDPAID")
    check("回调丢失 + 已释放，钱到了、还有房：自动补单并重新占上", True)
    dave.post("/cancel", {"reservationId": f1["id"]})
    # 释放后房没了、钱才到：定时扫描可能抢先关单（那样顾客就付不了款，也不丢钱），重试到真的付进来
    for n in range(8):
        g = Guest(f"late{n}")
        g1 = g.book(at(20), room_type="SPA")
        gpay = g.post("/deposit/prepay", {"reservationId": g1["id"]})
        psql(f"""BEGIN; UPDATE moozu_svc_reservation SET status='CANCELLED', cancel_type='UNPAID', deposit_status='NONE' WHERE id={g1['id']};
                 UPDATE moozu_room SET status=1 WHERE store_id={store} AND room_type='SPA'; COMMIT;""")
        code, _, _ = raw("POST", "/admin-api/pay/debug/mock/pay-success", admin, T, None,
                         {"tenantId": T, "storeId": store, "orderNo": gpay["orderNo"]})
        row = psql(f"SELECT status || ':' || apply_status || ':' || (auto_refund_no IS NOT NULL) FROM moozu_pay_order WHERE order_no='{gpay['orderNo']}'")
        psql(f"UPDATE moozu_room SET status=0 WHERE store_id={store} AND room_type='SPA'")
        if code == 0:
            break
        assert row.startswith("CLOSED"), row
    check("释放后已没房、钱才到：原路全额退款，预订不恢复", row == "SUCCESS:REJECTED:true"
          and psql(f"SELECT status FROM moozu_svc_reservation WHERE id={g1['id']}") == "CANCELLED", row)
    shown = g.get(f"/deposit/order?reservationId={g1['id']}")
    check("顾客能看到已退款", shown["applyStatus"] == "REJECTED" and shown["autoRefundNo"])

    print("== 取消退定金")
    check("（自动重占那单取消时）定金原路退回，支付单退款成功",
          until("退款", lambda: psql(f"SELECT refund_status FROM moozu_pay_order WHERE order_no='{fpay['orderNo']}'")) == "SUCCESS"
          and dave.get(f"/get?id={f1['id']}")["depositStatus"] == "REFUNDED")
    conf("freeCancelMinutes", 1440)
    frank = Guest("frank")
    h1 = frank.book(at(21), room_type="KTV_LARGE")
    frank.post("/deposit/prepay", {"reservationId": h1["id"]})
    frank.pay(h1["id"])
    v = frank.get(f"/get?id={h1['id']}")
    check("过了免费取消时限：提前告诉顾客取消不退", not v["refundIfCancel"] and v["freeCancelUntilLocal"] == at(21, day=-1))
    check("取消后定金没收", frank.post("/cancel", {"reservationId": h1["id"]})["depositStatus"] == "FORFEITED")
    conf("freeCancelMinutes", 0)

    print("== 自动分房、到店、结账自动抵扣")
    # carol 20:00 那单：到 19:05（开始前 60 分钟内）自动分房、发提醒
    advance(int((datetime.fromisoformat(at(19, 5)) - now()).total_seconds() // 60) + 1)
    rid = until("自动分房", lambda: psql(f"SELECT room_id FROM moozu_svc_reservation WHERE id={c1['id']} AND room_auto_assigned"))
    st = next(r for r in adm("GET", "/store/room-status/list", store=store)["rooms"] if str(r["roomId"]) == rid)
    check("开始前 1 小时自动分好房，房态显示预订将至，店员没有任何操作", st["baseStatus"] == "RESERVED" and "RESERVATION_SOON" in st["overlays"])
    check("自动发「即将到店」提醒，只发一次", until("提醒", lambda: len(msgs(carol, c1["id"])) == 2 and msgs(carol, c1["id"]))
          == ["RESERVATION_SUCCESS:SENT", "RESERVATION_REMIND:SENT"])
    # 19:00 的单（alice）已在时段内：店员点到店，不用选房
    arr = adm("POST", "/service/reservation/arrive", {"reservationId": a1["id"]}, store=store)
    check("只订房型的到店：不用选包房，直接开台", arr["reservation"]["status"] == "ARRIVED" and arr["roomNo"])
    check("到店后顾客能看到房号", alice.get(f"/get?id={a1['id']}")["roomNo"] == arr["roomNo"])
    # 走进来的散客占了自动分给 carol 的房 → 自动换一间 / 到店照样能开
    arrc = adm("POST", "/service/reservation/arrive", {"reservationId": c1["id"]}, store=store)
    sid = arrc["reservation"]["sessionId"]
    adm("POST", "/trade/bill/add-item", {"sessionId": sid, "itemType": "PRODUCT", "name": "套餐", "quantity": 1, "unitPrice": 30000,
                                         "idempotencyKey": key()}, store=store)
    b = adm("POST", f"/trade/bill/start-settle?sessionId={sid}", store=store)
    check("开始结账：定金自动抵扣 50 元", b["status"] == "SETTLING" and b["paidAmount"] == 5000 and b["amountDue"] >= 30000)
    adm("POST", f"/trade/bill/cancel-settle?billId={b['id']}", store=store)
    check("取消结账：抵扣自动退回，定金恢复已收", carol.get(f"/get?id={c1['id']}")["depositStatus"] == "PAID")
    b = adm("POST", f"/trade/bill/start-settle?sessionId={sid}", store=store)
    check("再次结账：重新抵扣一次", b["paidAmount"] == 5000 and carol.get(f"/get?id={c1['id']}")["depositStatus"] == "APPLIED")
    # 定金已自动抵上，仍然可以用券、撤券、取消结账：系统先撤回定金、算完权益再抵上
    mid = psql(f"SELECT member_id FROM moozu_svc_reservation WHERE id={c1['id']}")
    tpl = adm("POST", "/marketing/coupon-template/save", {"code": "R" + SUFFIX, "name": "满 50 减 10", "couponType": "CASH", "faceValue": 1000,
                                                          "minSpend": 5000, "currency": "CNY", "validDays": 7, "perMemberLimit": 1,
                                                          "claimable": True})
    cpn = adm("POST", "/marketing/coupon/claim", {"templateId": tpl["id"], "memberId": mid, "idempotencyKey": key()})
    bill = lambda: adm("GET", f"/trade/session/get?id={sid}", store=store)["bill"]
    due0 = b["amountDue"]
    used = adm("POST", "/member/benefit/redeem-coupon", {"sessionId": sid, "couponId": cpn["id"], "idempotencyKey": key()}, store=store)
    b = bill()
    check("抵过定金仍能用券：应收减 10 元，定金重新抵上", b["amountDue"] == due0 - 1000 and b["paidAmount"] == 5000, str(b))
    adm("POST", "/member/benefit/revoke", {"benefitItemId": used["id"]}, store=store)
    b = bill()
    check("撤券：应收恢复，定金仍抵着", b["amountDue"] == due0 and b["paidAmount"] == 5000, str(b))
    ks = [key() for _ in range(6)]
    with ThreadPoolExecutor(6) as ex:
        rs = list(ex.map(lambda k: raw("POST", "/admin-api/member/benefit/redeem-coupon", admin, T, store,
                                       {"sessionId": sid, "couponId": cpn["id"], "idempotencyKey": k})[0], ks))
    b = bill()
    check("6 人同时用同一张券：只减一次，定金只抵一次", b["amountDue"] == due0 - 1000 and b["paidAmount"] == 5000, f"{b} {rs}")
    check("定金状态与收款流水一致", carol.get(f"/get?id={c1['id']}")["depositStatus"] == "APPLIED"
          and psql(f"SELECT sum(amount) FROM moozu_bill_payment WHERE bill_id={b['id']} AND method='RSV_DEPOSIT'") == "5000")
    adm("POST", "/trade/bill/pay", {"billId": b["id"], "method": "CASH", "amount": b["amountDue"] - 5000, "idempotencyKey": key()}, store=store)
    pays = psql(f"SELECT sum(amount) FROM moozu_bill_payment WHERE bill_id={b['id']}")
    check("余款现金结清，收款合计 = 应收", int(pays) == b["amountDue"])

    print("== 消费低于定金、爽约")
    conf("online.deposit.KTV_LARGE", 9_000_000)
    gina = Guest("gina")
    i1 = gina.book(at(20), room_type="KTV_LARGE")
    ipay = gina.post("/deposit/prepay", {"reservationId": i1["id"]})
    gina.pay(i1["id"])
    sid = adm("POST", "/service/reservation/arrive", {"reservationId": i1["id"]}, store=store)["reservation"]["sessionId"]
    b = adm("POST", f"/trade/bill/start-settle?sessionId={sid}", store=store)
    check("应收低于定金：不抵扣", b["paidAmount"] == 0 or b["status"] == "PAID")
    if b["status"] == "SETTLING":
        adm("POST", "/trade/bill/pay", {"billId": b["id"], "method": "CASH", "amount": b["amountDue"], "idempotencyKey": key()}, store=store)
    until("自动退", lambda: psql(f"SELECT refund_status FROM moozu_pay_order WHERE order_no='{ipay['orderNo']}'") == "SUCCESS")
    check("离店后没用掉的定金自动原路退回", gina.get(f"/get?id={i1['id']}")["depositStatus"] == "REFUNDED")
    conf("online.depositRequired", "false")
    conf("online.deposit.KTV_LARGE", 6000)
    henry = Guest("henry")
    j1 = henry.book(at(21), room_type="KTV_LARGE")
    advance(int((datetime.fromisoformat(at(21, 16)) - now()).total_seconds() // 60) + 1)
    until("爽约", lambda: psql(f"SELECT status FROM moozu_svc_reservation WHERE id={j1['id']}") == "NO_SHOW")
    henry.post("/cancel", {"reservationId": j1["id"]}, 1_110_005_004)
    j2 = henry.book(at(20, day=1), room_type="KTV_LARGE")
    check("爽约 1 次后：下次须付定金（没爽约过的不用）", j2["depositAmount"] == 6000 and frank.book(at(20, day=1), room_type="KTV_LARGE")["depositAmount"] == 0)
    conf("online.noShowBlockThreshold", 1)
    henry.book(at(22, day=1), room_type="KTV_LARGE", expect=BLOCKED)
    check("达到禁止次数：不能线上预订", True)
    conf("online.noShowBlockThreshold", 3)

    print("== 停用、规则确认单、对账、限流")
    on = [i for i in adm("GET", "/store/config/list", store=store) if i["key"].startswith("service.reservation.online.")]
    check("线上预订规则都登记了（规则确认单读同一份）、有中文名与说明", len(on) == 18
          and all(i["name"] != i["key"] and i["description"] for i in on), len(on))
    rooms = [r for r in adm("GET", "/store/room/list", store=store) if r["roomType"] == "KTV_MEDIUM"]
    for r in rooms:
        psql(f"UPDATE moozu_room SET status=1 WHERE id={r['id']}")
    check("包房全部停用：该房型不再可订", "KTV_MEDIUM" not in {t["roomType"] for t in alice.get(f"/availability?storeId={store}&date={today + timedelta(days=1)}")["types"]})
    recon = adm("GET", f"/trade/reconcile/daily?businessDate={today}", store=store)
    bad = [m for m in recon.get("mismatches", []) if "支付单" in m or "定金" in m]
    check("每日对账：定金支付单没有差异", not bad, bad)
    psql(f"UPDATE moozu_store SET status=1 WHERE id={store}")
    until("停用自动取消", lambda: psql(f"SELECT cancel_type FROM moozu_svc_reservation WHERE id={j2['id']}") == "STORE_CLOSED")
    check("门店停用：不能再订，24 小时内的线上预订自动取消", str(store) not in ids())
    alice.book(at(20, day=1), expect=DISABLED)
    psql(f"UPDATE moozu_store SET status=0 WHERE id={store}")
    spam = Guest("spam")
    codes = [raw("POST", "/app-api/reservation/cancel", tenant=T, headers=spam.h, body={"reservationId": 1})[0] for _ in range(24)]
    check("写接口限流：每人每分钟 20 次", TOO_MANY in codes and codes[0] == NOT_EXISTS, codes)

    print("== 全局核对")
    q = f"tenant_id={T} AND store_id={store}"
    check("没有「钱收了却没入账也没退」的支付单", psql(f"SELECT count(*) FROM moozu_pay_order WHERE {q} AND status='SUCCESS' AND apply_status='PENDING'") == "0")
    lost = psql(f"""SELECT o.order_no FROM moozu_pay_order o LEFT JOIN moozu_svc_reservation r ON r.id=o.biz_id AND r.tenant_id=o.tenant_id
        WHERE o.tenant_id={T} AND o.store_id={store} AND o.biz_type='RSV_DEPOSIT' AND o.apply_status='APPLIED'
          AND NOT (r.deposit_payment_ref=o.order_no AND ((r.deposit_status='REFUNDED' AND o.refund_status='SUCCESS')
               OR (r.deposit_status IN ('PAID','APPLIED','FORFEITED') AND o.refund_status IS NULL)))""")
    check("每笔已入账定金都与预订状态对应（已收 / 已抵 / 没收 / 已退）", lost == "", lost)


if __name__ == "__main__":
    try:
        main()
    except AssertionError as e:
        print(f"\n{e}\n已通过 {len(PASSED)} 项后失败", file=sys.stderr)
        sys.exit(1)
