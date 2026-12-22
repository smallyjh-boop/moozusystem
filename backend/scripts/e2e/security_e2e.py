#!/usr/bin/env python3
"""
安全审查（E2）回归：URL 编码路径绕过租户 / 代登录 / 订阅守卫。
  1. 品牌 A 的令牌带 tenant-id = 品牌 B：正常路径、编码前缀（/%61dmin-api/...）、编码段（/admin-api/%73tore/...）
     都必须被租户越权校验拒绝（修复前编码前缀会跳过 TenantSecurityWebFilter）
  2. 代登录令牌：写 /admin-api/%73ystem/user/create、/admin-api/%6Dember/... 必须按前缀黑名单拒绝
     （修复前原始 URI 不匹配前缀，代登录可新建账号）
  3. 访问日志不记录手机号明文（infra_api_access_log）

前提：服务已在 BASE_URL 启动（本地配置，调试时钟开启），本机可 su postgres 执行 psql。
用法：BASE_URL=http://localhost:48095 PG_DB=moozu_e2 python3 -I backend/scripts/e2e/security_e2e.py
"""
import json
import os
import random
import string
import subprocess
import urllib.request

ROOT = os.environ.get("BASE_URL", "http://localhost:48095")
PG_DB = os.environ.get("PG_DB", "moozu_e2")
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []

TENANT_FORBIDDEN_MSG = "您无权访问该租户的数据"
IMPERSONATION_DENIED = 1_130_003_004
BRAND_PLATFORM_MENUS = {900770, 900771, 900772}


# 门店与包房二维码（I2 代登录用例要真实门店）
STORE_MENUS = [900000, 900001, 900002, 900010, 900011, 900013, 900020, 901980, 901981, 901982]


def raw(method, full_path, token=None, tenant=None, store=None, body=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    if tenant:
        headers["tenant-id"] = str(tenant)
    if store:
        headers["store-id"] = str(store)
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(ROOT + full_path, data=data, method=method, headers=headers)
    with urllib.request.urlopen(req, timeout=60) as resp:
        result = json.loads(resp.read())
    return result.get("code"), result.get("data"), result.get("msg")


def call(method, path, token=None, tenant=None, store=None, body=None, expect_code=0):
    code, data, msg = raw(method, "/admin-api" + path, token, tenant, store, body)
    if code != expect_code:
        raise AssertionError(f"{method} {path} 期望 code={expect_code}，实际 code={code} msg={msg}")
    return data


def check(name, condition, detail=""):
    if not condition:
        raise AssertionError(f"失败：{name} {detail}")
    PASSED.append(name)
    print(f"  ✓ {name}")


def psql(sql):
    out = subprocess.run(["su", "postgres", "-c", f"psql -v ON_ERROR_STOP=1 -tA -d {PG_DB}"], input=sql.encode(),
                         check=True, capture_output=True)
    return out.stdout.decode().strip()


def main():
    print(f"== 准备：平台账号、品牌 A/B（后缀 {SUFFIX}）")
    P = call("POST", "/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]

    def plat(method, path, body=None, expect_code=0):
        return call(method, path, P, 1, None, body, expect_code)

    base_menus = plat("GET", "/system/tenant-package/get?id=111")["menuIds"]
    package_id = plat("POST", "/system/tenant-package/create", {
        "name": f"安全测试-{SUFFIX}", "status": 0, "menuIds": sorted(set(base_menus) | BRAND_PLATFORM_MENUS
                                                                       | set(STORE_MENUS))})
    brands = {}
    for b in ("A", "B"):
        tid = plat("POST", "/system/tenant/create", {
            "name": f"安全测试{b}{SUFFIX}", "contactName": "老板", "contactMobile": "13800000002", "status": 0,
            "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
            "username": f"sec{b}{SUFFIX}", "password": "Boss@12345"})
        tok = call("POST", "/system/auth/login", tenant=tid,
                   body={"username": f"sec{b}{SUFFIX}", "password": "Boss@12345"})["accessToken"]
        brands[b] = (tid, tok)
    A, bossA = brands["A"]
    B, bossB = brands["B"]

    print("== 1. 跨租户：编码路径不能绕过租户越权校验")
    for path in ("/admin-api/store/store/my-list", "/%61dmin-api/store/store/my-list",
                 "/admin-api/%73tore/store/my-list", "/%61dmin-api/system/user/simple-list"):
        code, _, msg = raw("GET", path, bossA, B)
        check(f"A 的令牌 + tenant-id=B 访问 {path} 被拒", code == 403 and msg == TENANT_FORBIDDEN_MSG, f"{code} {msg}")
    code, data, _ = raw("GET", "/%61dmin-api/store/store/my-list", bossA, A)
    check("编码路径访问本租户照常可用（只是规范化，不是拒绝编码）", code == 0 and isinstance(data, list))

    print("== 2. 代登录：编码路径不能绕过写接口前缀黑名单")
    imp = plat("POST", "/platform/impersonation/request", {"brandTenantId": A, "reason": "安全回归"})
    call("POST", "/platform/brand/impersonation/approve", bossA, A, None, {"id": imp["id"], "approve": True})
    entity = call("POST", "/store/legal-entity/save", bossA, A, None, {"name": "安全公司", "entityType": 1})
    store = call("POST", "/store/store/setup", bossA, A, None, {
        "legalEntityId": entity, "code": "SEC", "name": "安全店", "timezone": "Asia/Shanghai", "currency": "CNY",
        "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_SPA", "count": 1}]}]})
    room = call("GET", "/store/room/list", bossA, A, store)[0]["id"]
    IT = plat("POST", f"/platform/impersonation/start?id={imp['id']}")["accessToken"]
    try:
        body = {"username": f"imp{SUFFIX}", "nickname": "x", "password": "Pass@123456"}
        for path in ("/admin-api/system/user/create", "/admin-api/%73ystem/user/create",
                     "/admin-api/system/%75ser/create"):
            code, _, msg = raw("POST", path, IT, A, None, body)
            check(f"代登录写 {path} 被拒", code == IMPERSONATION_DENIED, f"{code} {msg}")
        # I2：平台人员代登录取不到包房码 / 断网码 / 店内 Wi-Fi 密码；品牌自己能取
        for path in ("/admin-api/app/room-code/sheet", "/admin-api/app/%72oom-code/sheet"):
            code, data, msg = raw("POST", path, IT, A, store, {"roomIds": [room]})
            check(f"代登录取包房贴纸 {path} 被拒", code == IMPERSONATION_DENIED and not data, f"{code} {msg}")
        check("品牌老板自己能取", raw("POST", "/admin-api/app/room-code/sheet", bossA, A, store, {"roomIds": [room]})[0] == 0)
        cnt = psql(f"SELECT count(*) FROM system_users WHERE username = 'imp{SUFFIX}';")
        check("没有建出账号", cnt == "0", cnt)
        code, _, msg = raw("POST", "/admin-api/%6Dember/level/save", IT, A, None,
                           {"code": f"L{SUFFIX}", "name": "安全", "rank": 1, "currency": "CNY"})
        check("代登录写 /admin-api/%6Dember/... 被拒", code == IMPERSONATION_DENIED, f"{code} {msg}")
    finally:
        plat("POST", f"/platform/impersonation/end?id={imp['id']}")

    print("== 3. 访问日志不记录手机号明文")
    mobile = "1380013" + "".join(random.choices(string.digits, k=4))
    raw("GET", f"/admin-api/member/find-by-mobile?mobile={mobile}", bossA, A)
    raw("POST", "/admin-api/system/user/create", bossA, A, None,
        {"username": f"log{SUFFIX}", "nickname": "日志", "password": "Pass@123456", "mobile": mobile})
    enabled = psql("SELECT count(*) FROM infra_api_access_log WHERE create_time > now() - interval '5 minutes';")
    leaked = psql(f"SELECT count(*) FROM infra_api_access_log WHERE request_params LIKE '%{mobile}%';")
    check("访问日志里没有手机号明文" + ("" if enabled != "0" else "（本地配置未开访问日志，仅校验无泄露）"),
          leaked == "0", leaked)

    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    main()
