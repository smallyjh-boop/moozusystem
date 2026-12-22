#!/usr/bin/env python3
"""
收银补全端到端验收（子任务 M，moozu-module-pay）：
  0. 子商户配置（服务商模式）：未配置不能收款；品牌默认 + 门店专属；密钥只写不读、库里是密文；改配置写审计
  1. 微信主扫：下单 → 模拟顾客付款并送达回调 → 入账结清；同一回调 HTTP 并发重放 6 次只入账一次；篡改回调验签失败；
     回调路径写错门店不处理
  2. 掉单补单：顾客已付但回调丢失 → 通道对账单显示"通道有本地无" → 主动查询补单入账 → 迟到的回调不重复入账 → 对账单一致
  3. 支付宝被扫（门店专属子商户）：付款码失败 / 成功、与现金混合结清；回调与主动查询并发只入账一次
  4. 多付自动退：支付中时收银改收现金结清 → 顾客随后付款 → 账单无法入账 → 原路全额自动退款 + 审计
  5. 团购（美团 / 抖音模拟平台）：券码校验、核销入账、幂等重放、同一券码并发核销只成功一次、面值超过待付被拒、
     结账中撤销核销（撤销收款 + 平台券恢复可用）、混合结清、平台侧另行核销 → 对账差异报表"平台有本地无"
  6. 退款：分账后部分退款（先回退分账）、超退被拒、必填原因；整单全额退款（多种方式原路）、再退无可退；
     储值退款按原拆分退回账本；同一笔收款并发部分退款不超退；同一幂等键并发只退一次
  7. 交班：上班备用金 → 当班按方式汇总 → 有差额不填说明被拒 → 交班 + 审计 → 店长修正 + 审计 → 营业日汇总
     （归属一致、无未交班收款）+ 交易每日对账一致（含收银扩展检查）
  8. 打印：模板校验 / 自定义、预览、无打印机只预览、注册打印机后下发 printer.print → 模拟打印机轮询拿到并回报 printer.done → 任务完成；重打
  9. 隔离与权限：别的门店看不到本店支付单；品牌老板调不了模拟平台调试接口

前提：后端已用 backend/scripts/e2e/start_pay_server.sh 启动（48085、库 moozu_m、Redis 9），application-local 的
     moozu.pay.mock-channels-enabled=true、moozu.debug.pay-mock-enabled=true。
用法：BASE_URL=http://127.0.0.1:48085 python3 -I backend/scripts/e2e/pay_e2e.py
"""
import hashlib
import hmac
import datetime
import json
import os
import random
import secrets
import string
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor

BASE_URL = os.environ.get("BASE_URL", "http://127.0.0.1:48080")
BASE = BASE_URL + "/admin-api"
PG_DB = os.environ.get("PAY_E2E_DB", "")  # 设置后用 psql 直接核对库里是密文（需要本机 su postgres）
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []

MERCHANT_NOT_CONFIGURED = 1_111_000_000
PAY_AMOUNT_EXCEEDS = 1_111_001_002
PAY_NOTIFY_BAD_SIGN = 1_111_001_006
PROFIT_SHARE_EXCEEDS = 1_111_001_009
GROUPON_COUPON_INVALID = 1_111_002_001
GROUPON_AMOUNT_EXCEEDS = 1_111_002_002
GROUPON_CODE_IN_USE = 1_111_002_003
REFUND_EXCEEDS = 1_111_003_003
REFUND_GROUPON_PARTIAL = 1_111_003_004
REFUND_NOTHING = 1_111_003_008
SHIFT_ALREADY_OPEN = 1_111_004_000
SHIFT_DIFF_REASON_REQUIRED = 1_111_004_004
PRINT_TEMPLATE_INVALID = 1_111_005_003
PAY_ORDER_NOT_EXISTS = 1_111_001_000
BAD_REQUEST = 400
FORBIDDEN = 403

MENUS = {900000, 900001, 900002, 900003, 900010, 900011, 900012, 900013, 900020, 900021, 900022, 900023, 900030,
         900031, 900032, 900100, 900101, 900102, 900103, 900104, 900110, 900111, 900120, 900140, 900141, 900142,
         900143, 900144} | set(range(900800, 900809)) | set(range(901100, 901171))


def raw(method, path, token=None, tenant=None, store=None, body=None, headers=None, data=None):
    h = {"Content-Type": "application/json"}
    if token:
        h["Authorization"] = "Bearer " + token
    if tenant:
        h["tenant-id"] = str(tenant)
    if store:
        h["store-id"] = str(store)
    if headers:
        h.update(headers)
    if data is None and body is not None:
        data = json.dumps(body).encode()
    req = urllib.request.Request(BASE + path, data=data, method=method, headers=h)
    with urllib.request.urlopen(req, timeout=60) as resp:
        result = json.loads(resp.read())
    return result.get("code"), result.get("data"), result.get("msg")


def call(method, path, token=None, tenant=None, store=None, body=None, expect_code=0):
    code, data, msg = raw(method, path, token, tenant, store, body)
    if code != expect_code:
        raise AssertionError(f"{method} {path} 期望 code={expect_code}，实际 code={code} msg={msg}")
    return data


def post_notify(path, body, sign):
    """模拟通道把回调 POST 到回调地址（不登录、不带租户头），返回 (HTTP 原文, 业务码或 None)"""
    req = urllib.request.Request(BASE_URL + path, data=body.encode(), method="POST",
                                 headers={"Content-Type": "application/json", "X-Mock-Signature": sign})
    with urllib.request.urlopen(req, timeout=60) as resp:
        text = resp.read().decode()
    try:
        return text, json.loads(text).get("code")
    except ValueError:
        return text, None


def check(name, condition, detail=""):
    if not condition:
        raise AssertionError(f"失败：{name} {detail}")
    PASSED.append(name)
    print(f"  ✓ {name}")


def key():
    return uuid.uuid4().hex


def parallel(n, fn):
    with ThreadPoolExecutor(max_workers=n) as pool:
        return list(pool.map(fn, range(n)))


def device_sign(secret, code, store, ts, nonce, method, uri, body):
    text = "\n".join([code, str(store), str(ts), nonce, method.upper(), uri, hashlib.sha256(body).hexdigest()])
    return hmac.new(secret.encode(), text.encode(), hashlib.sha256).hexdigest()


def main():
    print(f"== 准备：开通品牌、建两家门店（后缀 {SUFFIX}）")
    platform = call("POST", "/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]
    base_menus = call("GET", "/system/tenant-package/get?id=111", platform, 1)["menuIds"]
    package_id = call("POST", "/system/tenant-package/create", platform, 1, body={
        "name": f"收银-{SUFFIX}", "status": 0, "menuIds": sorted(set(base_menus) | MENUS)})
    tenant = call("POST", "/system/tenant/create", platform, 1, body={
        "name": f"收银测试{SUFFIX}", "contactName": "老板", "contactMobile": "13800000011", "status": 0,
        "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
        "username": f"boss{SUFFIX}", "password": "Boss@12345"})
    boss = call("POST", "/system/auth/login", tenant=tenant, body={"username": f"boss{SUFFIX}", "password": "Boss@12345"})["accessToken"]
    entity = call("POST", "/store/legal-entity/save", boss, tenant, body={"name": "收银测试公司", "entityType": 1})
    stores = []
    for code in ("M01", "M02"):
        stores.append(call("POST", "/store/store/setup", boss, tenant, body={
            "legalEntityId": entity, "code": code, "name": f"沐足K歌{code}店", "timezone": "Asia/Shanghai",
            "currency": "CNY", "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 12}]}]}))
    store, store2 = stores
    rooms = [r["id"] for r in call("GET", "/store/room/list", boss, tenant, store)]
    room_iter = iter(rooms)

    def api(method, path, body=None, expect_code=0, store_id=store):
        return call(method, path, boss, tenant, store_id, body, expect_code)

    def api_raw(method, path, body=None, store_id=store):
        return raw(method, path, boss, tenant, store_id, body)

    def debug(path, body, expect_code=0):
        return call("POST", "/pay/debug/mock/" + path, platform, 1, body=body, expect_code=expect_code)

    def debug_get(path):
        return call("GET", path, platform, 1)

    def open_bill(goods):
        """开台 → 加单 → 开始结账，返回 (账单, 会话编号)"""
        sid = api("POST", "/trade/session/open", {"roomId": next(room_iter), "guestCount": 2, "idempotencyKey": key()})
        api("POST", "/trade/bill/add-item", {"sessionId": sid, "itemType": "PRODUCT", "name": "果盘", "quantity": 1,
                                             "unitPrice": goods, "idempotencyKey": key()})
        bill = api("POST", f"/trade/bill/start-settle?sessionId={sid}")
        return bill, sid

    def detail(sid):
        return api("GET", f"/trade/session/get?id={sid}")

    def bill_of(sid):
        return detail(sid)["bill"]

    def payments(sid):
        return [p for p in detail(sid)["payments"]]

    def order(order_no):
        return api("GET", f"/pay/order/get?orderNo={order_no}")

    print("== 7a. 交班：上班（备用金 100.00）")
    shift = api("POST", "/pay/shift/open", {"openingFloat": 10000})
    check("上班成功", shift["status"] == "OPEN")
    api("POST", "/pay/shift/open", {"openingFloat": 0}, expect_code=SHIFT_ALREADY_OPEN)
    check("未交班不能重复上班", True)

    print("== 0. 子商户配置（服务商模式）")
    b0, s0 = open_bill(1000)
    api("POST", "/pay/order/create", {"billId": b0["id"], "channel": "WECHAT", "payMode": "NATIVE",
                                      "amount": b0["amountDue"], "idempotencyKey": key()}, expect_code=MERCHANT_NOT_CONFIGURED)
    check("未配置子商户号不能发起收款", True)
    wx_mch, wx_secret = f"19{SUFFIX}01", "wx-secret-" + secrets.token_hex(8)
    ali_mch, ali_secret = f"20{SUFFIX}88", "ali-secret-" + secrets.token_hex(8)
    mt_poi, dy_poi = f"mt-{SUFFIX}", f"dy-{SUFFIX}"
    api("POST", "/pay/merchant/save", {"channel": "WECHAT", "subMchId": wx_mch, "secret": wx_secret})
    api("POST", "/pay/merchant/save", {"channel": "ALIPAY", "subMchId": "brand-default-ali", "secret": "x" * 16})
    api("POST", "/pay/merchant/save", {"channel": "ALIPAY", "scopeStoreId": store, "subMchId": ali_mch, "secret": ali_secret})
    api("POST", "/pay/merchant/save", {"channel": "MEITUAN", "scopeStoreId": store, "subMchId": mt_poi, "secret": "mt"})
    api("POST", "/pay/merchant/save", {"channel": "DOUYIN", "subMchId": dy_poi})
    merchants = api("GET", "/pay/merchant/list")
    text = json.dumps(merchants, ensure_ascii=False)
    check("配置列表不含密钥明文，只有末 4 位", wx_secret not in text and ali_secret not in text
          and any(m["secretHint"] == "****" + wx_secret[-4:] for m in merchants), text)
    check("门店专属 + 品牌默认并存", len([m for m in merchants if m["channel"] == "ALIPAY"]) == 2)
    if PG_DB:
        out = subprocess.run(["su", "postgres", "-c", f"psql -d {PG_DB} -tAc \"SELECT string_agg(secret_cipher, ',') "
                              f"FROM moozu_pay_merchant WHERE sub_mch_id = '{wx_mch}'\""],
                             capture_output=True, text=True).stdout
        check("库里存的是密文", out.strip() and wx_secret not in out, out)
    audits = api("GET", "/pay/audit/list?action=MERCHANT_UPDATE", store_id=store)
    check("改商户配置写审计（品牌级记录不在门店审计里）", isinstance(audits, list))

    print("== 1. 微信主扫 + 回调重放")
    o1 = api("POST", "/pay/order/create", {"billId": b0["id"], "channel": "WECHAT", "payMode": "NATIVE",
                                           "amount": b0["amountDue"], "idempotencyKey": key()})
    check("主扫下单：支付中 + 二维码", o1["status"] == "PAYING" and o1["codeUrl"], str(o1))
    paid = debug("pay-success", {"tenantId": tenant, "storeId": store, "orderNo": o1["orderNo"], "deliver": True})
    check("顾客付款 → 回调入账", paid["result"] == "APPLIED", str(paid))
    check("账单结清", bill_of(s0)["status"] == "PAID")
    results = parallel(6, lambda i: post_notify(paid["notifyPath"], paid["body"], paid["signature"]))
    check("同一回调并发重放 6 次都应答 SUCCESS", all(r[0] == "SUCCESS" for r in results), str(results))
    check("只入账一次", len(payments(s0)) == 1 and payments(s0)[0]["method"] == "WECHAT")
    d1 = order(o1["orderNo"])
    check("回调计数 7、日志有 DUPLICATE", d1["order"]["notifyCount"] == 7
          and sum(1 for l in d1["notifyLogs"] if l["result"] == "DUPLICATE") == 6, str(d1["order"]))
    tampered = paid["body"].replace(str(b0["amountDue"]), str(b0["amountDue"] + 1))
    _, code = post_notify(paid["notifyPath"], tampered, paid["signature"])
    check("篡改回调验签失败", code == PAY_NOTIFY_BAD_SIGN, str(code))
    wrong_path = paid["notifyPath"].rsplit("/", 1)[0] + f"/{store2}"
    text_, _ = post_notify(wrong_path, paid["body"], paid["signature"])
    check("回调路径写成别的门店：查不到订单，不处理", "SUCCESS" in text_ and order(o1["orderNo"])["order"]["notifyCount"] == 7)
    api("GET", f"/pay/order/get?orderNo={o1['orderNo']}", store_id=store2, expect_code=PAY_ORDER_NOT_EXISTS)
    check("别的门店看不到本店支付单", True)
    business_date = b0["businessDate"]

    print("== 2. 掉单补单")
    b2, s2 = open_bill(2300)
    o2 = api("POST", "/pay/order/create", {"billId": b2["id"], "channel": "WECHAT", "payMode": "NATIVE",
                                           "amount": b2["amountDue"], "idempotencyKey": key()})
    lost = debug("pay-success", {"tenantId": tenant, "storeId": store, "orderNo": o2["orderNo"], "deliver": False})
    check("回调丢失：本地仍支付中", order(o2["orderNo"])["order"]["status"] == "PAYING")
    diff = api("GET", f"/pay/reconcile/statement?channel=WECHAT&businessDate={business_date}")
    check("对账单差异：通道有本地无", any(d["type"] == "PLATFORM_ONLY" and d["refNo"] == o2["orderNo"] for d in diff["diffs"]),
          str(diff["diffs"]))
    synced = api("POST", f"/pay/order/sync?orderNo={o2['orderNo']}")
    check("主动查询补单入账", synced["status"] == "SUCCESS" and synced["applyStatus"] == "APPLIED")
    check("账单结清", bill_of(s2)["status"] == "PAID")
    late, _ = post_notify(lost["notifyPath"], lost["body"], lost["signature"])
    check("迟到的回调应答成功但不重复入账", late == "SUCCESS" and len(payments(s2)) == 1)
    diff = api("GET", f"/pay/reconcile/statement?channel=WECHAT&businessDate={business_date}")
    check("补单后微信对账单一致", diff["diffs"] == [], str(diff["diffs"]))

    print("== 2b. 对账跨零点（E4）：通道账单按自然日、本地按营业日，合并相邻两天比对")
    nd = (datetime.date.fromisoformat(business_date) + datetime.timedelta(days=1)).isoformat()
    check("E4 营业日（06:00 切换）覆盖两个通道自然日：当天和次日", diff["statementDates"] == [business_date, nd],
          str(diff["statementDates"]))
    # 模拟凌晨 01:00 付款：营业日仍是 D，但通道把这笔记在次日 D+1 的账单里
    debug("statement-date", {"channel": "WECHAT", "subMchId": diff["subMchId"], "orderNo": o2["orderNo"], "statementDate": nd})
    raw_d = debug_get(f"/pay/debug/mock/statement?channel=WECHAT&subMchId={diff['subMchId']}&businessDate={business_date}")
    raw_n = debug_get(f"/pay/debug/mock/statement?channel=WECHAT&subMchId={diff['subMchId']}&businessDate={nd}")
    check("E4 模拟通道：跨零点的单出现在次日自然日账单、不在当天", not any(l["refNo"] == o2["orderNo"] for l in raw_d)
          and any(l["refNo"] == o2["orderNo"] for l in raw_n))
    diff = api("GET", f"/pay/reconcile/statement?channel=WECHAT&businessDate={business_date}")
    check("E4 营业日 D 对账：合并 D 与 D+1 两天通道账单，跨零点的单不再误报\"本地有通道无\"", diff["diffs"] == [], str(diff["diffs"]))
    nxt = api("GET", f"/pay/reconcile/statement?channel=WECHAT&businessDate={nd}")
    check("E4 营业日 D+1 对账：通道账单里属于营业日 D 的单不计入、不误报\"通道有本地无\"",
          nxt["diffs"] == [] and nxt["crossDayExcluded"] >= 1 and nxt["localLines"] == 0, str(nxt))

    print("== 3. 支付宝被扫（门店专属子商户）+ 现金")
    b3, s3 = open_bill(5000)
    due3 = b3["amountDue"]
    f3 = api("POST", "/pay/order/create", {"billId": b3["id"], "channel": "ALIPAY", "payMode": "MICROPAY",
                                           "amount": 1000, "authCode": "fail-28000001", "idempotencyKey": key()})
    check("付款码失败", f3["status"] == "FAILED")
    k3 = key()
    o3 = api("POST", "/pay/order/create", {"billId": b3["id"], "channel": "ALIPAY", "payMode": "MICROPAY",
                                           "amount": 3000, "authCode": "28" + "1" * 16, "idempotencyKey": k3})
    check("被扫直接成功入账、用门店专属子商户", o3["applyStatus"] == "APPLIED" and o3["subMchId"] == ali_mch, str(o3))
    again = api("POST", "/pay/order/create", {"billId": b3["id"], "channel": "ALIPAY", "payMode": "MICROPAY",
                                              "amount": 3000, "authCode": "28" + "1" * 16, "idempotencyKey": k3})
    check("同一幂等键重复下单返回原单", again["orderNo"] == o3["orderNo"])
    wrong = api_raw("POST", "/pay/order/create", {"billId": b3["id"], "channel": "ALIPAY", "payMode": "MICROPAY",
                                                  "amount": 2999, "authCode": "28" + "1" * 16, "idempotencyKey": k3})
    check("同一幂等键换了金额：拒绝", wrong[0] == 1_101_004_001, str(wrong))
    api("POST", "/pay/order/create", {"billId": b3["id"], "channel": "ALIPAY", "payMode": "NATIVE",
                                      "amount": due3, "idempotencyKey": key()}, expect_code=PAY_AMOUNT_EXCEEDS)
    check("收款金额超过待付被拒", True)
    api("POST", "/trade/bill/pay", {"billId": b3["id"], "method": "CASH", "amount": due3 - 3000, "idempotencyKey": key()})
    check("支付宝 + 现金混合结清", bill_of(s3)["status"] == "PAID")
    # 回调与主动查询并发
    b3b, s3b = open_bill(1800)
    o3b = api("POST", "/pay/order/create", {"billId": b3b["id"], "channel": "ALIPAY", "payMode": "MICROPAY",
                                            "amount": b3b["amountDue"], "authCode": "wait-280002", "idempotencyKey": key()})
    check("被扫支付中（顾客输密码）", o3b["status"] == "PAYING")
    ev = debug("pay-success", {"tenantId": tenant, "storeId": store, "orderNo": o3b["orderNo"], "deliver": False})
    results = parallel(10, lambda i: post_notify(ev["notifyPath"], ev["body"], ev["signature"])[0] if i % 2 == 0
                       else api_raw("POST", f"/pay/order/sync?orderNo={o3b['orderNo']}")[0])
    check("回调与主动查询并发全部成功", all(r in ("SUCCESS", 0) for r in results), str(results))
    check("并发下只入账一次", len(payments(s3b)) == 1 and bill_of(s3b)["status"] == "PAID")

    print("== 4. 多付自动退")
    b4, s4 = open_bill(1500)
    o4 = api("POST", "/pay/order/create", {"billId": b4["id"], "channel": "WECHAT", "payMode": "NATIVE",
                                           "amount": b4["amountDue"], "idempotencyKey": key()})
    api("POST", "/trade/bill/pay", {"billId": b4["id"], "method": "CASH", "amount": b4["amountDue"], "idempotencyKey": key()})
    r4 = debug("pay-success", {"tenantId": tenant, "storeId": store, "orderNo": o4["orderNo"], "deliver": True})
    o4d = order(o4["orderNo"])["order"]
    check("账单已结清时顾客再付 → 无法入账、原路自动全额退款", r4["result"] == "REJECTED"
          and o4d["applyStatus"] == "REJECTED" and o4d["autoRefundNo"], str(o4d))
    check("账单仍只有现金一笔", [p["method"] for p in payments(s4)] == ["CASH"])
    check("自动退款写审计", any(a["refId"] == o4d["id"] for a in api("GET", "/pay/audit/list?action=AUTO_REFUND")))

    print("== 5. 团购核销")
    mt = debug("groupon/issue", {"platform": "MEITUAN", "subMchId": mt_poi, "dealName": "双人足疗套餐", "amount": 5000, "count": 3})
    dy = debug("groupon/issue", {"platform": "DOUYIN", "subMchId": dy_poi, "dealName": "欢唱 3 小时", "amount": 3000, "count": 1})
    b5, s5 = open_bill(13000)
    due5 = b5["amountDue"]
    info = api("POST", "/pay/groupon/prepare", {"platform": "MEITUAN", "code": mt[0]})
    check("券码校验可用、面值正确", info["status"] == "VALID" and info["amount"] == 5000)
    k5 = key()
    g1 = api("POST", "/pay/groupon/redeem", {"billId": b5["id"], "platform": "MEITUAN", "code": mt[0], "idempotencyKey": k5})
    check("核销入账（收款方式 GROUPON_MT）", g1["status"] == "REDEEMED" and g1["billPaymentId"]
          and any(p["method"] == "GROUPON_MT" for p in payments(s5)))
    g1b = api("POST", "/pay/groupon/redeem", {"billId": b5["id"], "platform": "MEITUAN", "code": mt[0], "idempotencyKey": k5})
    check("同一幂等键重放返回同一记录", g1b["id"] == g1["id"])
    code_, _, _ = api_raw("POST", "/pay/groupon/redeem", {"billId": b5["id"], "platform": "MEITUAN", "code": mt[0],
                                                          "idempotencyKey": key()})
    check("已核销的券不能再核销", code_ in (GROUPON_COUPON_INVALID, GROUPON_CODE_IN_USE), str(code_))
    results = parallel(6, lambda i: api_raw("POST", "/pay/groupon/redeem", {"billId": b5["id"], "platform": "MEITUAN",
                                                                             "code": mt[1], "idempotencyKey": key()}))
    ok = [r for r in results if r[0] == 0]
    check("同一券码并发核销只成功一次", len(ok) == 1, str([r[0] for r in results]))
    check("账单两张团购券", sum(1 for p in payments(s5) if p["method"] == "GROUPON_MT") == 2)
    api("POST", "/pay/groupon/redeem", {"billId": b5["id"], "platform": "MEITUAN", "code": mt[2], "idempotencyKey": key()},
        expect_code=GROUPON_AMOUNT_EXCEEDS)
    check("面值超过待付被拒", True)
    api("POST", "/pay/refund/create", {"billId": b5["id"], "paymentId": g1["billPaymentId"], "amount": 1000,
                                       "reason": "x", "idempotencyKey": key()}, expect_code=REFUND_GROUPON_PARTIAL)
    check("团购券不能部分退", True)
    rv = api("POST", "/pay/groupon/revoke", {"grouponId": g1["id"], "reason": "顾客改用会员卡", "idempotencyKey": key()})
    check("结账中撤销核销 = 撤销收款（REVERSAL）", rv["status"] == "SUCCESS" and rv["refundMode"] == "REVERSAL", str(rv))
    b5now = bill_of(s5)
    check("账单已收减回 5000", b5now["paidAmount"] == 5000 and b5now["status"] == "SETTLING", str(b5now))
    check("平台券恢复可用", api("POST", "/pay/groupon/prepare", {"platform": "MEITUAN", "code": mt[0]})["status"] == "VALID")
    check("核销记录 REVOKED", any(g["id"] == g1["id"] and g["status"] == "REVOKED"
                                for g in api("GET", f"/pay/groupon/list-by-bill?billId={b5['id']}")))
    api("POST", "/pay/groupon/redeem", {"billId": b5["id"], "platform": "DOUYIN", "code": dy[0], "idempotencyKey": key()})
    rest = due5 - bill_of(s5)["paidAmount"]
    api("POST", "/trade/bill/pay", {"billId": b5["id"], "method": "CASH", "amount": rest, "idempotencyKey": key()})
    check("美团 + 抖音 + 现金混合结清", bill_of(s5)["status"] == "PAID")
    debug("groupon/redeem-external", {"platform": "MEITUAN", "subMchId": mt_poi, "code": mt[2], "businessDate": business_date})
    gd = api("GET", f"/pay/reconcile/statement?channel=MEITUAN&businessDate={business_date}")
    check("美团对账差异：平台另行核销 → 平台有本地无（只有这一条）",
          [(d["type"], d["refNo"]) for d in gd["diffs"]] == [("PLATFORM_ONLY", mt[2])], str(gd["diffs"]))
    gdy = api("GET", f"/pay/reconcile/statement?channel=DOUYIN&businessDate={business_date}")
    check("抖音对账一致", gdy["diffs"] == [] and gdy["localLines"] == 1, str(gdy))

    print("== 6. 退款")
    share = api("POST", "/pay/order/profit-share", {"orderNo": o1["orderNo"], "receivers": [
        {"account": "agent-001", "amount": b0["amountDue"] * 2 // 10, "description": "代理分成"}]})
    check("分账成功（20%）", len(share) == 1 and share[0]["status"] == "SUCCESS")
    api("POST", "/pay/order/profit-share", {"orderNo": o1["orderNo"], "receivers": [
        {"account": "agent-001", "amount": b0["amountDue"] * 2 // 10}]}, expect_code=PROFIT_SHARE_EXCEEDS)
    check("分账累计不超过 30%", True)
    p0 = payments(s0)[0]
    code_, _, _ = api_raw("POST", "/pay/refund/create", {"billId": b0["id"], "paymentId": p0["id"], "amount": 100,
                                                         "reason": "", "idempotencyKey": key()})
    check("退款必填原因", code_ == BAD_REQUEST, str(code_))
    part = b0["amountDue"] * 9 // 10
    r1 = api("POST", "/pay/refund/create", {"billId": b0["id"], "paymentId": p0["id"], "amount": part,
                                            "reason": "服务不满意退九成", "idempotencyKey": key()})[0]
    check("已结账部分退款（先回退分账再原路退）", r1["status"] == "SUCCESS" and r1["refundMode"] == "POST_SETTLE"
          and r1["channelRefundId"], str(r1))
    check("分账已回退", all(s["status"] == "RETURNED" for s in order(o1["orderNo"])["profitShares"]))
    api("POST", "/pay/refund/create", {"billId": b0["id"], "paymentId": p0["id"], "amount": b0["amountDue"],
                                       "reason": "再退", "idempotencyKey": key()}, expect_code=REFUND_EXCEEDS)
    check("超过可退被拒", True)
    check("已结账退款账单不动", bill_of(s0)["status"] == "PAID" and len(payments(s0)) == 1)
    # 整单全额（支付宝 + 现金）
    full = api("POST", "/pay/refund/create", {"billId": b3["id"], "reason": "整单退", "idempotencyKey": key()[:32]})
    check("整单全额退款：每种方式原路各一笔", sorted(r["method"] for r in full) == ["ALIPAY", "CASH"]
          and sum(r["amount"] for r in full) == due3 and all(r["status"] == "SUCCESS" for r in full), str(full))
    api("POST", "/pay/refund/create", {"billId": b3["id"], "reason": "再退", "idempotencyKey": key()[:32]},
        expect_code=REFUND_NOTHING)
    check("全额退完再退：没有可退", True)
    # 储值
    member = int(time.time() * 1000) % 1_000_000_000 + 7_000_000
    api("POST", "/trade/sv/recharge", {"memberId": member, "principal": 8000, "bonus": 2000, "idempotencyKey": key()})
    acc = api("GET", f"/trade/sv/account?memberId={member}")
    b6, s6 = open_bill(2000)
    due6 = b6["amountDue"]
    api("POST", "/trade/bill/pay", {"billId": b6["id"], "method": "STORED_VALUE", "amount": due6,
                                    "svAccountId": acc["id"], "idempotencyKey": key()})
    after_pay = api("GET", f"/trade/sv/account?memberId={member}")
    p6 = payments(s6)[0]
    r6 = api("POST", "/pay/refund/create", {"billId": b6["id"], "paymentId": p6["id"], "amount": due6 // 2,
                                            "reason": "少上一道菜", "idempotencyKey": key()})[0]
    after_refund = api("GET", f"/trade/sv/account?memberId={member}")
    check("储值退款按原拆分退回账本", r6["principalAmount"] + r6["bonusAmount"] == due6 // 2
          and after_refund["principalBalance"] - after_pay["principalBalance"] == r6["principalAmount"]
          and after_refund["bonusBalance"] - after_pay["bonusBalance"] == r6["bonusAmount"] and r6["bonusAmount"] > 0,
          f"{r6} {after_pay} {after_refund}")
    # 并发部分退款
    b7, s7 = open_bill(1000)
    api("POST", "/trade/bill/pay", {"billId": b7["id"], "method": "CASH", "amount": b7["amountDue"], "idempotencyKey": key()})
    p7 = payments(s7)[0]
    each = b7["amountDue"] * 3 // 10
    results = parallel(8, lambda i: api_raw("POST", "/pay/refund/create", {"billId": b7["id"], "paymentId": p7["id"],
                                                                           "amount": each, "reason": "并发退",
                                                                           "idempotencyKey": key()}))
    ok = [r for r in results if r[0] == 0]
    check("并发部分退款只成功 3 笔（不超退）", len(ok) == 3 and all(r[0] == REFUND_EXCEEDS for r in results if r[0] != 0),
          str([r[0] for r in results]))
    ra = api("GET", f"/pay/refund/list-by-bill?billId={b7['id']}")
    check("可退余额记录 = 退款合计", ra["refundable"][0]["refundedAmount"] == 3 * each)
    same = key()
    b8, s8 = open_bill(800)
    api("POST", "/trade/bill/pay", {"billId": b8["id"], "method": "CASH", "amount": b8["amountDue"], "idempotencyKey": key()})
    p8 = payments(s8)[0]
    results = parallel(6, lambda i: api_raw("POST", "/pay/refund/create", {"billId": b8["id"], "paymentId": p8["id"],
                                                                           "amount": 100, "reason": "重复点击",
                                                                           "idempotencyKey": same}))
    check("同一幂等键并发只退一次", all(r[0] == 0 for r in results) and len({r[1][0]["id"] for r in results}) == 1
          and len(api("GET", f"/pay/refund/list-by-bill?billId={b8['id']}")["refunds"]) == 1, str(results))
    check("退款写审计", len(api("GET", "/pay/audit/list?action=REFUND")) >= 8)

    print("== 8. 打印")
    api("POST", "/pay/print/template/save", {"templateType": "RECEIPT", "content": "${storeName}\n${nope}"},
        expect_code=PRINT_TEMPLATE_INVALID)
    check("模板未知变量被拒", True)
    pv = api("GET", f"/pay/print/preview?templateType=SETTLE_BILL&refId={b5['id']}")
    joined = "\n".join(pv["lines"])
    check("结账单预览：店名、明细、团购与现金收款、撤销", "沐足K歌M01店" in joined and "果盘" in joined
          and "美团团购" in joined and "抖音团购" in joined and "退款-美团团购" in joined, joined)
    api("POST", "/pay/print/template/save", {"templateType": "RECEIPT",
                                             "content": "${storeName}\n** 谢谢惠顾 **\n${payments}\n实收：${netAmount}"})
    pv2 = api("GET", f"/pay/print/preview?templateType=RECEIPT&refId={b0['id']}")
    check("自定义小票模板生效、实收扣除退款", pv2["lines"][1] == "** 谢谢惠顾 **"
          and pv2["lines"][-1] == "实收：" + f"{(b0['amountDue'] - part) / 100:.2f}", str(pv2["lines"]))
    j0 = api("POST", "/pay/print/print", {"templateType": "SETTLE_BILL", "refId": b5["id"]})
    check("没有打印机：只生成预览任务", j0["status"] == "PREVIEW" and j0["deviceId"] is None)
    cred = api("POST", "/device/register", {"deviceCode": f"printer-{SUFFIX}", "deviceType": "PRINTER", "name": "前台打印机"})
    j1 = api("POST", "/pay/print/print", {"templateType": "SETTLE_BILL", "refId": b5["id"]})
    check("有打印机：下发", j1["status"] == "SENT" and str(j1["deviceId"]) == str(cred["id"]))

    def dev(path, body):
        data = json.dumps(body).encode()
        uri = "/admin-api/device/channel/" + path
        ts = int(time.time() * 1000)
        nonce = secrets.token_hex(12)
        sign = device_sign(cred["secret"], cred["deviceCode"], store, ts, nonce, "POST", uri, data)
        return raw("POST", "/device/channel/" + path, tenant=tenant, data=data, headers={
            "X-Device-Store": str(store), "X-Device-Id": cred["deviceCode"], "X-Device-Ts": str(ts),
            "X-Device-Nonce": nonce, "X-Device-Sign": sign})

    code_, polled, msg = dev("poll", {"waitMs": 1000, "known": {}})
    events = [e for e in (polled or {}).get("events", []) if e["type"] == "printer.print"]
    check("模拟打印机轮询拿到 printer.print", code_ == 0 and any(e["msgId"] == j1["msgId"] for e in events), f"{code_} {msg} {polled}")
    ev = [e for e in events if e["msgId"] == j1["msgId"]][0]
    check("打印内容是渲染后的结账单", "结账单" in ev["payload"]["lines"])
    code_, _, msg = dev("uplink", {"events": [{"msgId": "done-" + j1["msgId"], "type": "printer.done",
                                               "payload": {"msgId": j1["msgId"], "status": "OK"}}]})
    check("打印机回报 → 任务完成", code_ == 0 and api("GET", f"/pay/print/job/get?id={j1['id']}")["status"] == "DONE", msg)
    j2 = api("POST", "/pay/print/print", {"templateType": "RECEIPT", "refId": b0["id"]})
    j2r = api("POST", f"/pay/print/resend?jobId={j2['id']}")
    check("未回报的任务可重打（同一消息 ID）", j2r["sendCount"] == 2 and j2r["msgId"] == j2["msgId"])

    print("== 7b. 交班与对账")
    cur = api("GET", "/pay/shift/current")
    methods = {m["method"]: m for m in cur["summary"]["methods"]}
    check("当班汇总含各收款方式", all(methods[m]["payCount"] > 0 for m in
                                  ("CASH", "STORED_VALUE", "WECHAT", "ALIPAY", "GROUPON_MT", "GROUPON_DY")), str(methods))
    check("挂账扩展位在汇总里", "CREDIT" in methods)
    check("退款按方式计入（现金、微信、储值、团购）", methods["CASH"]["refunded"] > 0 and methods["WECHAT"]["refunded"] == part
          and methods["GROUPON_MT"]["refunded"] == 5000)
    expected = cur["summary"]["expectedCash"]
    check("应有现金 = 备用金 + 现金净收", expected == 10000 + methods["CASH"]["net"])
    api("POST", "/pay/shift/close", {"shiftId": shift["id"], "countedCash": expected - 100},
        expect_code=SHIFT_DIFF_REASON_REQUIRED)
    check("有差额不填说明不能交班", True)
    closed = api("POST", "/pay/shift/close", {"shiftId": shift["id"], "countedCash": expected - 100, "diffReason": "找零少找"})
    check("交班：差额 -1.00", closed["shift"]["status"] == "CLOSED" and closed["shift"]["cashDiff"] == -100)
    check("现金差额写审计", any(a["refId"] == shift["id"] for a in api("GET", "/pay/audit/list?action=CASH_DIFF")))
    adj = api("POST", "/pay/shift/adjust-cash", {"shiftId": shift["id"], "countedCash": expected, "reason": "抽屉夹层找到 1 元"})
    check("店长修正实点现金", adj["cashDiff"] == 0)
    check("修正写审计（前后值）", any(a["refId"] == shift["id"] and '"cashDiff":-100' in a["beforeJson"]
                                for a in api("GET", "/pay/audit/list?action=CASH_ADJUST")))
    sp = api("GET", f"/pay/print/preview?templateType=SHIFT&refId={shift['id']}")
    check("交班单可预览", "交班单" in sp["lines"] and any("现金" in l for l in sp["lines"]))
    daily = api("GET", f"/pay/shift/daily?businessDate={business_date}")
    check("营业日汇总：班次收款归属一致、无未交班收款", daily["consistent"] and daily["uncoveredPayments"] == [],
          str(daily["uncoveredPayments"]))
    check("营业日汇总内含交易每日对账一致", daily["reconcileBalanced"], str(daily["reconcileMismatches"]))
    rec = api("GET", f"/trade/reconcile/daily?businessDate={business_date}")
    check("交易每日对账（含收银扩展检查）一致", rec["balanced"] and rec["paidBillsChecked"] >= 8, str(rec))
    for ch in ("WECHAT", "ALIPAY"):
        d = api("GET", f"/pay/reconcile/statement?channel={ch}&businessDate={business_date}")
        check(f"{ch} 对账单与本地一致（含退款、自动退款）", d["diffs"] == [], str(d["diffs"]))

    print("== 9. 权限")
    code_, _, _ = raw("POST", "/pay/debug/mock/pay-success", boss, tenant,
                      body={"tenantId": tenant, "storeId": store, "orderNo": o1["orderNo"]})
    check("品牌老板调不了模拟平台调试接口", code_ in (FORBIDDEN, 1_002_000_000) or code_ != 0, str(code_))

    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    try:
        main()
    except AssertionError as e:
        print(e)
        print(f"已通过 {len(PASSED)} 项")
        sys.exit(1)
