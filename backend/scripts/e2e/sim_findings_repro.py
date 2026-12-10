#!/usr/bin/env python3
"""
全链路仿真（simulation_e2e.py）发现的后端问题最小复现（只读后端行为，不改代码）。每项打印"复现"或"未复现"：

  F1 预订：客人到店转开台、结账离店后，该包房在原预订时段内的剩余时间仍被"已到店"的预订占着——
     同一包房后续时段的新预订（指定包房）与只订房型预订的到店分配都会报"该包房在这个时段已有预订"。
  F2 收银对账：品牌默认子商户（不指定门店）被多家门店共用时，门店维度的通道对账单把兄弟门店的支付单 / 退款
     报成"通道有本地无"（PLATFORM_ONLY）。
  F3 次卡：钟房下钟写账的服务明细名称是"项目名（工号 号，点钟 / 轮钟）"，次卡按明细名称精确匹配，
     登记项目名"足疗 60 分钟"的次卡核销钟房明细报"卡不适用"（只能把每个技师的完整名称都登记进卡种或用 *）。

前提：服务已开启调试时钟、模拟支付通道与模拟定金通道（start_simulation_server.sh 启动的 48084 实例即可）。
用法：BASE_URL=http://127.0.0.1:48084 python3 -I backend/scripts/e2e/sim_findings_repro.py
"""
import datetime
import json
import os
import random
import string
import urllib.request
import uuid
from zoneinfo import ZoneInfo

BASE = os.environ.get("BASE_URL", "http://127.0.0.1:48084") + "/admin-api"
TZ = ZoneInfo("Asia/Shanghai")
SFX = "".join(random.SystemRandom().choices(string.ascii_lowercase, k=6))


def raw(method, path, token=None, tenant=None, store=None, body=None):
    h = {"Content-Type": "application/json"}
    if token:
        h["Authorization"] = "Bearer " + token
    if tenant:
        h["tenant-id"] = str(tenant)
    if store:
        h["store-id"] = str(store)
    req = urllib.request.Request(BASE + path, data=json.dumps(body).encode() if body is not None else None,
                                 method=method, headers=h)
    with urllib.request.urlopen(req, timeout=60) as resp:
        d = json.loads(resp.read())
    return d.get("code"), d.get("data"), d.get("msg")


def call(method, path, token=None, tenant=None, store=None, body=None):
    code, data, msg = raw(method, path, token, tenant, store, body)
    if code != 0:
        raise AssertionError(f"{method} {path} code={code} msg={msg}")
    return data


def key():
    return uuid.uuid4().hex


def main():
    plat = call("POST", "/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]
    call("POST", "/trade/debug/clock/reset", plat, 1)
    menus = call("GET", "/system/menu/list", plat, 1)
    pkg = call("POST", "/system/tenant-package/create", plat, 1, body={
        "name": f"复现-{SFX}", "status": 0, "menuIds": sorted({m["id"] for m in menus})})
    t = call("POST", "/system/tenant/create", plat, 1, body={
        "name": f"复现{SFX}", "contactName": "x", "contactMobile": "13800000001", "status": 0, "packageId": pkg,
        "expireTime": "2099-12-31T00:00:00", "accountCount": 20, "username": f"r{SFX}", "password": "Boss@12345"})
    boss = call("POST", "/system/auth/login", tenant=t, body={"username": f"r{SFX}", "password": "Boss@12345"})["accessToken"]
    e = call("POST", "/store/legal-entity/save", boss, t, body={"name": "x", "entityType": 1})
    stores = [call("POST", "/store/store/setup", boss, t, body={
        "legalEntityId": e, "code": f"R{i}", "name": f"复现{i}店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 3}, {"roomType": "SPA", "count": 1}]}]})
        for i in (1, 2)]
    s1, s2 = stores
    rooms = {s: call("GET", "/store/room/list", boss, t, s) for s in stores}
    ktv = [r["id"] for r in rooms[s1] if r["roomType"] == "KTV_MEDIUM"]

    def api(method, path, body=None, store=s1):
        return call(method, path, boss, t, store, body)

    def settle_cash(sid, store=s1):
        b = api("POST", f"/trade/bill/start-settle?sessionId={sid}", store=store)
        if b["amountDue"] > 0:
            api("POST", "/trade/bill/pay", {"billId": b["id"], "method": "CASH", "amount": b["amountDue"],
                                            "idempotencyKey": key()}, store=store)

    # ---------- F1 ----------
    now = datetime.datetime.now(TZ).replace(tzinfo=None, second=0, microsecond=0) + datetime.timedelta(minutes=2)
    rv = api("POST", "/service/reservation/create", {
        "roomId": ktv[0], "startLocal": now.isoformat(), "endLocal": (now + datetime.timedelta(hours=3)).isoformat(),
        "guestName": "甲", "mobile": "13700000001", "idempotencyKey": key()})
    sid = api("POST", "/service/reservation/arrive", {"reservationId": rv["reservation"]["id"]})["reservation"]["sessionId"]
    settle_cash(sid)   # 客人 1 小时内就结账离店，包房空了
    later = now + datetime.timedelta(minutes=60)
    code, _, msg = raw("POST", "/service/reservation/create", boss, t, s1, {
        "roomId": ktv[0], "startLocal": later.isoformat(), "endLocal": (later + datetime.timedelta(hours=1)).isoformat(),
        "guestName": "乙", "mobile": "13700000002", "idempotencyKey": key()})
    print(f"F1 预订：已到店的预订结账离店后，同包房后续时段再预订 → code={code} {msg} → "
          f"{'复现' if code == 1_110_005_002 else '未复现'}")

    # ---------- F2 ----------
    call("POST", "/pay/merchant/save", boss, t, body={"channel": "WECHAT", "subMchId": f"19{SFX}", "secret": "x" * 16})
    biz = None
    for s in stores:
        room = [r["id"] for r in rooms[s] if r["roomType"] == "KTV_MEDIUM"][0]
        sid = api("POST", "/trade/session/open", {"roomId": room, "idempotencyKey": key()}, store=s)
        api("POST", "/trade/bill/add-item", {"sessionId": sid, "itemType": "PRODUCT", "name": "x", "quantity": 1,
                                             "unitPrice": 5000, "idempotencyKey": key()}, store=s)
        b = api("POST", f"/trade/bill/start-settle?sessionId={sid}", store=s)
        biz = b["businessDate"]
        o = api("POST", "/pay/order/create", {"billId": b["id"], "channel": "WECHAT", "payMode": "NATIVE",
                                              "amount": b["amountDue"], "idempotencyKey": key()}, store=s)
        call("POST", "/pay/debug/mock/pay-success", plat, 1, body={"tenantId": t, "storeId": s, "orderNo": o["orderNo"],
                                                                    "deliver": True})
    biz = "%04d-%02d-%02d" % tuple(biz[:3]) if isinstance(biz, list) else biz
    d = api("GET", f"/pay/reconcile/statement?channel=WECHAT&businessDate={biz}")
    print(f"F2 对账：两店共用品牌默认微信子商户、各收 1 笔，一店对账单差异 {[(x['type'], x['refNo']) for x in d['diffs']]} → "
          f"{'复现' if any(x['type'] == 'PLATFORM_ONLY' for x in d['diffs']) else '未复现'}")

    # ---------- F3 ----------
    call("POST", "/trade/rule/publish", boss, t, body={
        "ruleId": "c", "version": 1, "effectiveFrom": "2026-01-01T00:00:00+08:00", "kind": "COMMISSION", "currency": "CNY",
        "levelTable": [{"level": "JUNIOR", "coefficientBps": 2500}], "expressions": {"commission": "itemPrice / 4"}})
    item = call("POST", "/clock/item/save", boss, t, body={"code": "FOOT60", "name": "足疗 60 分钟", "category": "FOOT",
                                                           "durationMinutes": 60, "price": 16800, "currency": "CNY",
                                                           "commissionRuleId": "c"})
    uid = call("POST", "/system/user/create", boss, t, body={"username": f"t{SFX}", "nickname": "技师", "password": "Tech@12345"})
    call("POST", "/store/staff/assign", boss, t, body={"storeId": s1, "userId": uid, "staffRole": "TECHNICIAN"})
    tech = api("POST", "/clock/technician/save", {"userId": uid, "techNo": "101", "name": "101号", "level": "JUNIOR",
                                                  "skillItemIds": [item["id"]]})["technician"]["id"]
    api("POST", "/clock/rotation/work-status", {"technicianId": tech, "workStatus": "IDLE"})
    member = api("POST", "/member/open", {"mobile": "139" + "".join(random.choices(string.digits, k=8)), "nickname": "卡友"})["member"]["id"]
    ct = call("POST", "/member/card-type/save", boss, t, body={"code": "FOOT3", "name": "足疗 3 次卡", "entries": [
        {"items": ["足疗 60 分钟"], "times": 3}], "validDays": 30, "price": 30000, "currency": "CNY"})
    card = api("POST", "/member/benefit/card/sell", {"memberId": member, "cardTypeId": ct["id"], "payMethod": "CASH",
                                                     "idempotencyKey": key()})
    spa = [r["id"] for r in rooms[s1] if r["roomType"] == "SPA"][0]
    sid = api("POST", "/trade/session/open", {"roomId": spa, "memberId": member, "idempotencyKey": key()})
    seat = api("GET", f"/clock/session/seats?sessionId={sid}")[0]["id"]
    order = api("POST", "/clock/order/dispatch", {"sessionId": sid, "seatId": seat, "itemId": item["id"],
                                                  "technicianId": tech, "idempotencyKey": key()})
    api("POST", f"/clock/order/start?orderId={order['id']}")
    api("POST", f"/clock/order/finish?orderId={order['id']}")
    api("POST", f"/trade/bill/start-settle?sessionId={sid}")
    svc = [i for i in api("GET", f"/trade/session/get?id={sid}")["items"] if i["itemType"] == "SERVICE"][0]
    code, _, msg = raw("POST", "/member/benefit/redeem-card", boss, t, s1, {
        "sessionId": sid, "cardId": card["id"], "billItemId": svc["id"], "idempotencyKey": key()})
    print(f"F3 次卡：钟房明细名称「{svc['name']}」，用「足疗 60 分钟」次卡核销 → code={code} {msg} → "
          f"{'复现' if code == 1_112_001_014 else '未复现'}")


if __name__ == "__main__":
    main()
