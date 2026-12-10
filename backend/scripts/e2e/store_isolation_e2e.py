#!/usr/bin/env python3
"""
门店层级端到端验收：平台开通品牌 → 品牌建门店 → 店长只看本店。

前提：服务已在 BASE_URL 启动（默认 http://localhost:48080），空库或已有数据均可（用随机后缀避免重名）。
用法：python3 -I scripts/e2e/store_isolation_e2e.py
"""
import json
import os
import random
import string
import sys
import urllib.error
import urllib.request

BASE = os.environ.get("BASE_URL", "http://localhost:48080") + "/admin-api"
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []


def call(method, path, token=None, tenant=None, store=None, body=None, expect_code=0):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    if tenant:
        headers["tenant-id"] = str(tenant)
    if store:
        headers["store-id"] = str(store)
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, method=method, headers=headers)
    with urllib.request.urlopen(req, timeout=30) as resp:
        result = json.loads(resp.read())
    if result.get("code") != expect_code:
        raise AssertionError(f"{method} {path} 期望 code={expect_code}，实际 {result}")
    return result.get("data")


def check(name, condition, detail=""):
    if not condition:
        raise AssertionError(f"失败：{name} {detail}")
    PASSED.append(name)
    print(f"  ✓ {name}")


def login(tenant, username, password):
    return call("POST", "/system/auth/login", tenant=tenant,
                body={"username": username, "password": password})["accessToken"]


def main():
    print(f"== 1. 平台管理员开通品牌（后缀 {SUFFIX}）")
    platform = login(1, "admin", "admin123")
    base_package = call("GET", "/system/tenant-package/get?id=111", platform, 1)
    store_menu_ids = [900000, 900001, 900002, 900003, 900010, 900011, 900012, 900013,
                      900020, 900021, 900022, 900023, 900030, 900031, 900032]
    package_id = call("POST", "/system/tenant-package/create", platform, 1, body={
        "name": f"融合店标准版-{SUFFIX}", "status": 0, "remark": "e2e",
        "menuIds": sorted(set(base_package["menuIds"]) | set(store_menu_ids))})
    brand_admin_name = f"brand{SUFFIX}"
    tenant_id = call("POST", "/system/tenant/create", platform, 1, body={
        "name": f"测试品牌{SUFFIX}", "contactName": "老板", "contactMobile": "13800000000", "status": 0,
        "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
        "username": brand_admin_name, "password": "Brand@12345"})
    check("平台开通品牌（租户）", tenant_id is not None)

    print("== 2. 品牌管理员建经营主体、两家门店")
    brand = login(tenant_id, brand_admin_name, "Brand@12345")
    entity_id = call("POST", "/store/legal-entity/save", brand, tenant_id, body={
        "name": "测试餐饮娱乐有限公司", "entityType": 1, "countryCode": "CN"})

    def setup(code, floors):
        return call("POST", "/store/store/setup", brand, tenant_id, body={
            "legalEntityId": entity_id, "code": code, "name": f"门店{code}", "timezone": "Asia/Shanghai",
            "currency": "CNY", "roomQuota": 60, "floors": floors})

    store_a = setup("A01", [
        {"floorNo": 2, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 15}, {"roomType": "KTV_VIP", "count": 3}]},
        {"floorNo": 3, "roomGroups": [{"roomType": "SPA", "count": 12, "seatCount": 2},
                                      {"roomType": "KTV_SPA", "count": 10}]}])
    store_b = setup("B01", [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_SMALL", "count": 8}]}])
    check("开店向导创建两家门店", store_a and store_b)

    rooms_a = call("GET", "/store/room/list", brand, tenant_id, store_a)
    rooms_b = call("GET", "/store/room/list", brand, tenant_id, store_b)
    check("门店 A 自动生成 40 间包房", len(rooms_a) == 40, f"实际 {len(rooms_a)}")
    check("门店 B 自动生成 8 间包房", len(rooms_b) == 8, f"实际 {len(rooms_b)}")
    check("房号规则 V{floor}{seq}", {"V201", "V218", "V301", "V322"} <= {r["roomNo"] for r in rooms_a})
    check("包房的 store_id 由上下文填充", all(r["storeId"] == store_a for r in rooms_a))
    call("POST", "/store/room/create", brand, tenant_id, body={
        "floorId": rooms_a[0]["floorId"], "roomNo": "V299", "roomType": "KTV_SMALL"}, expect_code=400)
    check("门店级接口不带 store-id 返回 400", True)

    print("== 3. 品牌管理员建店长账号、角色，分配到门店 A")
    role_id = call("POST", "/system/role/create", brand, tenant_id, body={
        "name": "店长", "code": f"store_manager_{SUFFIX}", "sort": 1, "status": 0})
    call("POST", "/system/permission/assign-role-menu", brand, tenant_id, body={
        "roleId": role_id, "menuIds": [900000, 900010, 900020, 900021, 900022]})
    manager_id = call("POST", "/system/user/create", brand, tenant_id, body={
        "username": f"mgr{SUFFIX}", "nickname": "A店店长", "password": "Mgr@123456"})
    call("POST", "/system/permission/assign-user-role", brand, tenant_id, body={
        "userId": manager_id, "roleIds": [role_id]})
    call("POST", "/store/staff/assign", brand, tenant_id, body={
        "storeId": store_a, "userId": manager_id, "staffRole": "STORE_MANAGER"})
    check("店长分配到门店 A", True)

    print("== 4. 店长只看本店")
    mgr = login(tenant_id, f"mgr{SUFFIX}", "Mgr@123456")
    my_stores = call("GET", "/store/store/my-list", mgr, tenant_id)
    check("店长可访问门店列表只有 A", [s["id"] for s in my_stores] == [store_a], f"实际 {my_stores}")
    check("店长查看 A 的包房", len(call("GET", "/store/room/list", mgr, tenant_id, store_a)) == 40)
    call("GET", "/store/room/list", mgr, tenant_id, store_b, expect_code=403)
    check("店长带 B 的 store-id 被拒绝（403）", True)
    call("GET", "/store/room/list", mgr, tenant_id, expect_code=400)
    check("店长不带 store-id 被拒绝（400）", True)
    room_b = rooms_b[0]
    call("PUT", "/store/room/update", mgr, tenant_id, store_a, body={
        "id": room_b["id"], "floorId": room_b["floorId"], "roomNo": "HACK", "roomType": "KTV_SMALL"},
         expect_code=1_100_003_000)
    check("在 A 的上下文里改 B 的包房：查不到（包房不存在）", True)
    check("B 的包房未被修改",
          call("GET", "/store/room/list", brand, tenant_id, store_b)[0]["roomNo"] == room_b["roomNo"])

    print("== 5. 跨租户")
    call("GET", "/store/room/list", platform, 1, store_a, expect_code=403)
    check("平台租户的管理员带品牌门店的 store-id 被拒绝（门店不属于当前租户）", True)

    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    try:
        main()
    except (AssertionError, urllib.error.URLError) as e:
        print(f"\n✗ {e}")
        sys.exit(1)
