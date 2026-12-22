#!/usr/bin/env python3
"""
交易核心并发验收（对真实 MySQL）：开台唯一、幂等重放、加单与结账互斥、AA 并发防超付、储值并发扣款不扣成负数、
转房/并房、冲销、取消结账、每日对账。

前提：服务已在 BASE_URL 启动。用法：python3 -I scripts/e2e/trade_concurrency_e2e.py
"""
import datetime
import json
import os
import random
import string
import sys
import urllib.error
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor
from zoneinfo import ZoneInfo

BASE = os.environ.get("BASE_URL", "http://localhost:48080") + "/admin-api"
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []

ROOM_OCCUPIED = 1_101_000_001
BILL_NOT_OPEN = 1_101_001_001
BILL_OVERPAY = 1_101_001_003
SV_NOT_ENOUGH = 1_101_003_001
ITEM_ALREADY_VOIDED = 1_101_001_006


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


def parallel(n, fn):
    with ThreadPoolExecutor(max_workers=n) as pool:
        return list(pool.map(lambda i: fn(i), range(n)))


def main():
    print(f"== 准备：开通品牌、建门店（后缀 {SUFFIX}）")
    platform = call("POST", "/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]
    base_menus = call("GET", "/system/tenant-package/get?id=111", platform, 1)["menuIds"]
    menus = set(base_menus) | {900000, 900001, 900002, 900003, 900010, 900011, 900012, 900013, 900020, 900021,
                               900022, 900023, 900030, 900031, 900032, 900100, 900101, 900102, 900103, 900104,
                               900110, 900111, 900120}
    package_id = call("POST", "/system/tenant-package/create", platform, 1, body={
        "name": f"融合店-{SUFFIX}", "status": 0, "menuIds": sorted(menus)})
    tenant = call("POST", "/system/tenant/create", platform, 1, body={
        "name": f"交易测试{SUFFIX}", "contactName": "老板", "contactMobile": "13800000001", "status": 0,
        "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
        "username": f"boss{SUFFIX}", "password": "Boss@12345"})
    t = call("POST", "/system/auth/login", tenant=tenant, body={"username": f"boss{SUFFIX}", "password": "Boss@12345"})["accessToken"]
    entity = call("POST", "/store/legal-entity/save", t, tenant, body={"name": "交易测试公司", "entityType": 1})
    store = call("POST", "/store/store/setup", t, tenant, body={
        "legalEntityId": entity, "code": "T01", "name": "交易测试店", "timezone": "Asia/Shanghai",
        "currency": "CNY", "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 10}]}]})
    rooms = call("GET", "/store/room/list", t, tenant, store)
    R = [r["id"] for r in rooms]

    def api(method, path, body=None, expect_code=0):
        return call(method, path, t, tenant, store, body, expect_code)

    def api_raw(method, path, body=None):
        return raw(method, path, t, tenant, store, body)

    print("== 1. 开台：同一间房 30 个并发开台，只能成功 1 个")
    results = parallel(30, lambda i: api_raw("POST", "/trade/session/open",
                                             {"roomId": R[0], "guestCount": 2, "idempotencyKey": key()}))
    ok = [r for r in results if r[0] == 0]
    check("并发开台恰好 1 个成功", len(ok) == 1, f"成功 {len(ok)}")
    check("其余全部返回包房已占用", all(r[0] == ROOM_OCCUPIED for r in results if r[0] != 0),
          str({r[0] for r in results}))
    s1 = ok[0][1]

    print("== 2. 幂等：同一幂等键 20 个并发开台，返回同一会话")
    k = key()
    results = parallel(20, lambda i: api_raw("POST", "/trade/session/open", {"roomId": R[1], "idempotencyKey": k}))
    check("全部成功且会话相同", all(r[0] == 0 for r in results) and len({r[1] for r in results}) == 1,
          str({(r[0], r[1]) for r in results}))
    s2 = results[0][1]

    print("== 3. 加单：50 个并发加单 + 同一幂等键 20 次重放")
    parallel(50, lambda i: api("POST", "/trade/bill/add-item", {
        "sessionId": s1, "itemType": "PRODUCT", "name": f"啤酒{i}", "quantity": 2, "unitPrice": 1500,
        "idempotencyKey": key()}))
    k = key()
    replay = parallel(20, lambda i: api_raw("POST", "/trade/bill/add-item", {
        "sessionId": s1, "itemType": "SERVICE", "name": "技师钟", "quantity": 1, "unitPrice": 19800,
        "idempotencyKey": k}))
    items = api("GET", f"/trade/session/get?id={s1}")["items"]
    check("50 条加单全部入账", sum(1 for i in items if i["itemType"] == "PRODUCT") == 50)
    check("重放 20 次只入账 1 条", sum(1 for i in items if i["itemType"] == "SERVICE") == 1
          and len({r[1]["id"] for r in replay if r[0] == 0}) == 1)
    seqs = [i["seq"] for i in items]
    check("明细序号唯一", len(seqs) == len(set(seqs)))

    print("== 4. 冲销")
    beer = next(i for i in items if i["itemType"] == "PRODUCT")
    api("POST", "/trade/bill/void-item", {"itemId": beer["id"], "idempotencyKey": key()})
    api("POST", "/trade/bill/void-item", {"itemId": beer["id"], "idempotencyKey": key()}, expect_code=ITEM_ALREADY_VOIDED)
    check("同一明细不能冲销两次", True)

    print("== 5. 加单与结账互斥：30 个加单与结账同时发起")
    def race(i):
        if i == 15:
            return ("settle", api_raw("POST", f"/trade/bill/start-settle?sessionId={s2}"))
        return ("add", api_raw("POST", "/trade/bill/add-item", {
            "sessionId": s2, "itemType": "PRODUCT", "name": f"果盘{i}", "unitPrice": 3800, "idempotencyKey": key()}))
    results = parallel(31, race)
    settle = next(r for kind, r in results if kind == "settle")
    check("结账成功", settle[0] == 0, str(settle))
    rejected = [r for kind, r in results if kind == "add" and r[0] != 0]
    check("结账后的加单被拒绝（账单已锁）", all(r[0] == BILL_NOT_OPEN for r in rejected), str({r[0] for r in rejected}))
    detail = api("GET", f"/trade/session/get?id={s2}")
    item_sum = sum(i["amount"] for i in detail["items"])
    check("应收 = 明细合计（含房费）", detail["bill"]["amountDue"] == item_sum,
          f"应收 {detail['bill']['amountDue']} 明细 {item_sum}")

    print("== 6. AA 并发付款：每人付 1/4，10 人同时付，只能成功 4 人")
    due = detail["bill"]["amountDue"]
    if due % 4:
        # 补一个调整使应收能被 4 整除：先取消结账、加调整、再结账
        api("POST", f"/trade/bill/cancel-settle?billId={detail['bill']['id']}")
        api("POST", "/trade/bill/add-item", {"sessionId": s2, "itemType": "ADJUST", "name": "抹零",
                                             "unitPrice": -(due % 4), "idempotencyKey": key()})
        api("POST", f"/trade/bill/start-settle?sessionId={s2}")
        detail = api("GET", f"/trade/session/get?id={s2}")
        due = detail["bill"]["amountDue"]
    bill2 = detail["bill"]["id"]
    results = parallel(10, lambda i: api_raw("POST", "/trade/bill/pay", {
        "billId": bill2, "method": "CASH", "amount": due // 4, "idempotencyKey": key()}))
    check("恰好 4 笔成功", sum(1 for r in results if r[0] == 0) == 4, str([r[0] for r in results]))
    check("其余因超付被拒", all(r[0] == BILL_OVERPAY for r in results if r[0] != 0))
    detail = api("GET", f"/trade/session/get?id={s2}")
    check("账单已结清、会话关闭", detail["bill"]["status"] == "PAID" and detail["session"]["status"] == "CLOSED")
    check("包房已释放（可再次开台）", api("POST", "/trade/session/open", {"roomId": R[1], "idempotencyKey": key()}) is not None)

    print("== 6b. 同一幂等键并发付清：10 次重放都返回同一笔收款")
    s6 = api("POST", "/trade/session/open", {"roomId": R[6], "idempotencyKey": key()})
    api("POST", "/trade/bill/add-item", {"sessionId": s6, "itemType": "PRODUCT", "name": "果盘", "unitPrice": 5800,
                                         "idempotencyKey": key()})
    b6 = api("POST", f"/trade/bill/start-settle?sessionId={s6}")
    pk6 = key()
    replay6 = parallel(10, lambda i: api_raw("POST", "/trade/bill/pay", {
        "billId": b6["id"], "method": "CASH", "amount": b6["amountDue"], "idempotencyKey": pk6}))
    check("10 次并发重放全部成功", all(r[0] == 0 for r in replay6), str({(r[0], r[2]) for r in replay6}))
    check("返回同一笔收款", len({r[1]["id"] for r in replay6}) == 1)
    check("只收一次", api("GET", f"/trade/session/get?id={s6}")["bill"]["paidAmount"] == b6["amountDue"])
    wrong = api_raw("POST", "/trade/bill/pay", {"billId": b6["id"], "method": "CASH", "amount": b6["amountDue"] - 1,
                                                 "idempotencyKey": pk6})
    check("同一幂等键换了金额：拒绝，不返回原收款", wrong[0] == 1_101_004_001, str(wrong))

    print("== 7. 储值并发扣款：余额 17000（含重放充值验证），40 笔各 500 同时扣，只能成功 34 笔，余额归零不为负")
    member = random.randint(10_000_000, 99_999_999)
    api("POST", "/trade/sv/recharge", {"memberId": member, "principal": 10000, "bonus": 2000, "idempotencyKey": key()})
    rk = key()
    parallel(10, lambda i: api("POST", "/trade/sv/recharge", {"memberId": member, "principal": 5000, "bonus": 0,
                                                              "idempotencyKey": rk}))
    account = api("GET", f"/trade/sv/account?memberId={member}")
    check("充值幂等：重放 10 次只入账一次", account["principalBalance"] == 15000 and account["bonusBalance"] == 2000,
          str(account))
    wrong = api_raw("POST", "/trade/sv/recharge", {"memberId": member + 1, "principal": 5000, "bonus": 0,
                                                   "idempotencyKey": rk})
    check("充值幂等键换了会员：拒绝", wrong[0] == 1_101_004_001, str(wrong))
    s3 = api("POST", "/trade/session/open", {"roomId": R[2], "idempotencyKey": key()})
    api("POST", "/trade/bill/add-item", {"sessionId": s3, "itemType": "PRODUCT", "name": "洋酒", "quantity": 1,
                                         "unitPrice": 50000, "idempotencyKey": key()})
    bill3 = api("POST", f"/trade/bill/start-settle?sessionId={s3}")
    results = parallel(40, lambda i: api_raw("POST", "/trade/bill/pay", {
        "billId": bill3["id"], "method": "STORED_VALUE", "amount": 500, "svAccountId": account["id"],
        "idempotencyKey": key()}))
    succeeded = sum(1 for r in results if r[0] == 0)
    account = api("GET", f"/trade/sv/account?memberId={member}")
    check("恰好 34 笔成功（17000 / 500）", succeeded == 34, f"成功 {succeeded}")
    check("余额归零且不为负", account["principalBalance"] == 0 and account["bonusBalance"] == 0, str(account))
    check("失败的都是余额不足", all(r[0] == SV_NOT_ENOUGH for r in results if r[0] != 0))
    pk = key()
    api("POST", "/trade/sv/recharge", {"memberId": member, "principal": 1000, "bonus": 0, "idempotencyKey": key()})
    replay = parallel(10, lambda i: api_raw("POST", "/trade/bill/pay", {
        "billId": bill3["id"], "method": "STORED_VALUE", "amount": 300, "svAccountId": account["id"],
        "idempotencyKey": pk}))
    account = api("GET", f"/trade/sv/account?memberId={member}")
    check("储值支付重放 10 次只扣一次", account["principalBalance"] == 700 and all(r[0] == 0 for r in replay),
          str(account))
    paid = api("GET", f"/trade/session/get?id={s3}")["bill"]
    api("POST", "/trade/bill/pay", {"billId": bill3["id"], "method": "CASH",
                                    "amount": paid["amountDue"] - paid["paidAmount"], "idempotencyKey": key()})
    check("储值 + 现金混合结清", api("GET", f"/trade/session/get?id={s3}")["bill"]["status"] == "PAID")

    print("== 8. 转房与并房")
    a = api("POST", "/trade/session/open", {"roomId": R[3], "idempotencyKey": key()})
    b = api("POST", "/trade/session/open", {"roomId": R[4], "idempotencyKey": key()})
    api("POST", "/trade/session/transfer", {"sessionId": a, "toRoomId": R[5]})
    api("POST", "/trade/session/transfer", {"sessionId": a, "toRoomId": R[4]}, expect_code=ROOM_OCCUPIED)
    check("转到已占用的包房被拒", True)
    c = api("POST", "/trade/session/open", {"roomId": R[3], "idempotencyKey": key()})
    check("转房后原包房已释放", c is not None)
    api("POST", "/trade/bill/add-item", {"sessionId": b, "itemType": "PRODUCT", "name": "B房小吃", "unitPrice": 2800,
                                         "idempotencyKey": key()})
    api("POST", "/trade/session/merge", {"targetSessionId": a, "sourceSessionId": b})
    api("POST", "/trade/bill/add-item", {"sessionId": b, "itemType": "PRODUCT", "name": "并房后加单",
                                         "unitPrice": 100, "idempotencyKey": key()}, expect_code=BILL_NOT_OPEN)
    check("并入后原会话不能再加单", True)
    bill_a = api("POST", f"/trade/bill/start-settle?sessionId={a}")
    items_a = api("GET", f"/trade/session/get?id={a}")["items"]
    check("结账含 3 段房费（A 原房、A 转入房、B 房）", sum(1 for i in items_a if i["itemType"] == "ROOM_FEE") == 3)
    check("结账含并入会话的明细", any(i["name"] == "B房小吃" for i in items_a))
    api("POST", f"/trade/bill/cancel-settle?billId={bill_a['id']}")
    bill_a = api("POST", f"/trade/bill/start-settle?sessionId={a}")
    items_a = api("GET", f"/trade/session/get?id={a}")["items"]
    check("取消结账后房费已冲销、重结不重复计费", bill_a["amountDue"] == sum(i["amount"] for i in items_a))
    api("POST", "/trade/bill/pay", {"billId": bill_a["id"], "method": "CASH", "amount": bill_a["amountDue"],
                                    "idempotencyKey": key()})
    for room in (R[4], R[5]):
        check(f"结清后包房 {room} 已释放", api("POST", "/trade/session/open", {"roomId": room, "idempotencyKey": key()}))

    print("== 9. 每日对账")
    now_local = datetime.datetime.now(ZoneInfo("Asia/Shanghai")) - datetime.timedelta(hours=6)
    report = api("GET", f"/trade/reconcile/daily?businessDate={now_local.date().isoformat()}")
    check("对账平衡", report["balanced"] and not report["mismatches"], str(report["mismatches"]))
    check("已核对的已结账单 ≥ 3、储值账户 ≥ 1",
          report["paidBillsChecked"] >= 3 and report["svAccountsChecked"] >= 1, str(report))

    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    try:
        main()
    except (AssertionError, urllib.error.URLError) as e:
        print(f"\n✗ {e}")
        sys.exit(1)
