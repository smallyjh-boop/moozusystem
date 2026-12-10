#!/usr/bin/env python3
"""
统一点歌层端到端验收：包房绑定点歌源（A 模拟曲库 / C 跳转）、能力查询、拼音首字母搜索、20 人并发点歌不丢不重、
置顶 / 删除 / 切歌、模拟播放盒拉指令并回报快照后云端镜像一致、播放盒离线期间点歌 → 上线后补齐（重发同一指令 ID 且不重复）、
播放盒本地切歌回报、打分回传、设备签名（错密钥 / 重放 / 停用）、C 模式跳转、点歌记录写入。

前提：服务已在 BASE_URL 启动且配置了 moozu.karaoke.device-master-key。
用法：BASE_URL=http://127.0.0.1:48086 python3 -I backend/scripts/e2e/karaoke_e2e.py
"""
import json
import os
import random
import string
import sys
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from karaoke_player_box import PlayerBox, DeviceError  # noqa: E402

BASE_URL = os.environ.get("BASE_URL", "http://localhost:48080")
BASE = BASE_URL + "/admin-api"
SUFFIX = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
PASSED = []

PROVIDER_UNSUPPORTED = 1_108_000_001
PROVIDER_MODE_INVALID = 1_108_000_002
PROVIDER_NOT_IMPLEMENTED = 1_108_000_003
SCORE_INVALID = 1_108_000_006
ROOM_NOT_BOUND = 1_108_001_000
QUEUE_ENTRY_NOT_FOUND = 1_108_002_000
IDEMPOTENCY_CONFLICT = 1_108_002_002
DEVICE_AUTH_FAILED = 1_108_003_000

KARAOKE_MENUS = {900500, 900501, 900502, 900510, 900511, 900512, 900520}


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
        return list(pool.map(fn, range(n)))


def entry_ids(state):
    now = [state["nowPlaying"]["entryId"]] if state.get("nowPlaying") else []
    return now + [e["entryId"] for e in state.get("items") or []]


def same_state(mirror, box_state):
    return (entry_ids(mirror) == entry_ids(box_state)
            and bool(mirror.get("paused")) == bool(box_state.get("paused"))
            and mirror.get("vocal") == box_state.get("vocal")
            and int(mirror.get("pitch") or 0) == int(box_state.get("pitch") or 0))


def main():
    print(f"== 准备：开通品牌、建门店（后缀 {SUFFIX}），服务 {BASE_URL}")
    platform = call("POST", "/system/auth/login", tenant=1, body={"username": "admin", "password": "admin123"})["accessToken"]
    base_menus = call("GET", "/system/tenant-package/get?id=111", platform, 1)["menuIds"]
    menus = set(base_menus) | {900000, 900001, 900002, 900003, 900010, 900011, 900012, 900013, 900020, 900021,
                               900022, 900023, 900030, 900031, 900032, 900100, 900101, 900102, 900103, 900104,
                               900110, 900111, 900120} | KARAOKE_MENUS
    package_id = call("POST", "/system/tenant-package/create", platform, 1, body={
        "name": f"点歌-{SUFFIX}", "status": 0, "menuIds": sorted(menus)})
    tenant = call("POST", "/system/tenant/create", platform, 1, body={
        "name": f"点歌测试{SUFFIX}", "contactName": "老板", "contactMobile": "13800000002", "status": 0,
        "packageId": package_id, "expireTime": "2099-12-31T00:00:00", "accountCount": 100,
        "username": f"boss{SUFFIX}", "password": "Boss@12345"})
    t = call("POST", "/system/auth/login", tenant=tenant, body={"username": f"boss{SUFFIX}", "password": "Boss@12345"})["accessToken"]
    entity = call("POST", "/store/legal-entity/save", t, tenant, body={"name": "点歌测试公司", "entityType": 1})
    store = call("POST", "/store/store/setup", t, tenant, body={
        "legalEntityId": entity, "code": "K01", "name": "点歌测试店", "timezone": "Asia/Shanghai",
        "currency": "CNY", "floors": [{"floorNo": 1, "roomGroups": [{"roomType": "KTV_MEDIUM", "count": 6}]}]})
    R = [r["id"] for r in call("GET", "/store/room/list", t, tenant, store)]

    def api(method, path, body=None, expect_code=0):
        return call(method, path, t, tenant, store, body, expect_code)

    def api_raw(method, path, body=None):
        return raw(method, path, t, tenant, store, body)

    def queue(session):
        return api("GET", f"/karaoke/queue/get?sessionId={session}")

    print("== 1. 包房点歌源绑定（同店混用 A / C）与能力查询")
    providers = {p["code"]: p for p in api("GET", "/karaoke/provider/list")}
    check("适配器已注册：MOCK、REDIRECT、全民K歌 / KaraFun / 视易K米骨架",
          {"MOCK", "REDIRECT", "QMKG_IOT", "KARAFUN", "SHIYI_KMI"} <= set(providers)
          and providers["MOCK"]["implemented"] and not providers["QMKG_IOT"]["implemented"])
    api("POST", "/karaoke/room/bind", {"roomId": R[0], "mode": "A_PLAYER_BOX", "providerCode": "MOCK"})
    api("POST", "/karaoke/room/bind", {"roomId": R[3], "mode": "A_PLAYER_BOX", "providerCode": "MOCK"})
    api("POST", "/karaoke/room/bind", {"roomId": R[1], "mode": "C_REDIRECT", "providerCode": "REDIRECT",
                                       "config": {"url": "https://vendor.example.com/k?room={roomId}&s={sessionId}",
                                                  "vendor": "原厂"}})
    api("POST", "/karaoke/room/bind", {"roomId": R[2], "mode": "A_PLAYER_BOX", "providerCode": "QMKG_IOT"},
        expect_code=PROVIDER_NOT_IMPLEMENTED)
    api("POST", "/karaoke/room/bind", {"roomId": R[2], "mode": "C_REDIRECT", "providerCode": "MOCK"},
        expect_code=PROVIDER_MODE_INVALID)
    check("未实现的适配器、模式不匹配都拒绝绑定", True)
    cap_a = api("GET", f"/karaoke/room/capabilities?roomId={R[0]}")
    cap_c = api("GET", f"/karaoke/room/capabilities?roomId={R[1]}")
    check("A 包房能力含搜索 / 加歌 / 置顶 / 切歌 / 原伴唱 / 升降调 / 打分",
          cap_a["mode"] == "A_PLAYER_BOX" and {"SEARCH", "QUEUE_ADD", "QUEUE_TOP", "NEXT", "ACCOMPANIMENT", "PITCH",
                                               "SCORE"} <= set(cap_a["capabilities"]), str(cap_a))
    check("C 包房只有跳转能力", cap_c["mode"] == "C_REDIRECT" and cap_c["capabilities"] == ["REDIRECT"], str(cap_c))
    api("GET", f"/karaoke/room/capabilities?roomId={R[2]}", expect_code=ROOM_NOT_BOUND)
    check("未绑定的包房返回明确错误", True)
    check("绑定列表 3 条", len(api("GET", "/karaoke/room/binding/list")) == 3)

    print("== 2. 开台、搜索（拼音首字母 / 歌手 / 语言）")
    s0 = api("POST", "/trade/session/open", {"roomId": R[0], "guestCount": 20, "idempotencyKey": key()})
    s1 = api("POST", "/trade/session/open", {"roomId": R[1], "guestCount": 4, "idempotencyKey": key()})
    bd = api("GET", f"/trade/session/get?id={s0}")["session"]["businessDate"]
    page = api("GET", f"/karaoke/song/search?sessionId={s0}&keyword=YL&pageSize=50")
    check("拼音首字母 YL 命中且都以 yl 开头（大小写不敏感）", page["total"] > 0 and all(
        s["initials"].startswith("yl") or "yl" in s["title"].lower() or s["artistInitials"].startswith("yl")
        for s in page["list"]), str(page["total"]))
    hots = [s["hot"] for s in page["list"]]
    check("按热度降序", hots == sorted(hots, reverse=True))
    artist = page["list"][0]["artist"]
    by_artist = api("GET", f"/karaoke/song/search?roomId={R[0]}&keyword={urllib.request.quote(artist)}&pageSize=50")
    check("按歌手搜索", by_artist["total"] > 0 and all(artist in s["artist"] or artist in s["title"]
                                                    for s in by_artist["list"]))
    th = api("GET", f"/karaoke/song/search?roomId={R[0]}&language=th&pageSize=5")
    en = api("GET", f"/karaoke/song/search?roomId={R[0]}&language=en&pageSize=5")
    check("中 / 英 / 泰文曲库都有", th["total"] > 0 and en["total"] > 0 and all(s["language"] == "th" for s in th["list"]))
    all_songs = api("GET", f"/karaoke/song/search?roomId={R[0]}&pageSize=50")
    check("模拟曲库有几百首", all_songs["total"] >= 300, str(all_songs["total"]))
    songs = [s["songId"] for s in all_songs["list"]]
    check("歌曲详情", api("GET", f"/karaoke/song/get?sessionId={s0}&songId={songs[0]}")["songId"] == songs[0])

    print("== 3. 登记播放盒，首次拉取得到会话基线")
    reg = api("POST", "/karaoke/device/register", {"roomId": R[0], "deviceCode": f"BOX-{SUFFIX}"})
    box = PlayerBox(BASE_URL, tenant, store, reg["deviceCode"], reg["secret"])
    box.sync()
    check("播放盒拿到当前会话（resync）", str(box.session_id) == str(s0) and box.applied_seq == 0)

    print("== 4. 20 人并发点歌 + 同一幂等键 10 次重放")
    member = random.randint(10_000_000, 99_999_999)
    results = parallel(20, lambda i: api_raw("POST", "/karaoke/queue/add", {
        "sessionId": s0, "songId": songs[i], "idempotencyKey": key(), "memberId": member if i == 0 else None}))
    check("20 个并发点歌全部成功", all(r[0] == 0 for r in results), str({(r[0], r[2]) for r in results}))
    k = key()
    replay = parallel(10, lambda i: api_raw("POST", "/karaoke/queue/add", {
        "sessionId": s0, "songId": songs[20], "idempotencyKey": k}))
    check("重放 10 次全部返回同一条目", all(r[0] == 0 for r in replay) and len({r[1]["entryId"] for r in replay}) == 1)
    ops = [r[1] for r in results] + [replay[0][1]]
    seqs = sorted(int(o["seq"]) for o in ops)
    check("seq 连续且不重复（1..21）", seqs == list(range(1, 22)), str(seqs))
    q = queue(s0)
    ids = entry_ids(q["state"])
    check("镜像里 21 首，不丢不重", len(ids) == 21 and len(set(ids)) == 21, str(len(ids)))
    by_seq = [o["entryId"] for o in sorted(ops, key=lambda o: int(o["seq"]))]
    check("顺序确定：队列顺序 = seq 顺序", ids == by_seq)
    check("未确认：ackedSeq=0、pending=21", int(q["seq"]) == 21 and int(q["ackedSeq"]) == 0 and int(q["pendingCount"]) == 21)

    print("== 5. 置顶 / 删除 / 切歌 / 播放控制")
    last = ids[-1]
    api("POST", "/karaoke/queue/top", {"sessionId": s0, "entryId": last, "idempotencyKey": key()})
    removed = ids[5]
    api("POST", "/karaoke/queue/remove", {"sessionId": s0, "entryId": removed, "idempotencyKey": key()})
    api("POST", "/karaoke/queue/remove", {"sessionId": s0, "entryId": removed, "idempotencyKey": key()},
        expect_code=QUEUE_ENTRY_NOT_FOUND)
    rk = key()
    api("POST", "/karaoke/queue/remove", {"sessionId": s0, "entryId": ids[6], "idempotencyKey": rk})
    api("POST", "/karaoke/queue/top", {"sessionId": s0, "entryId": ids[7], "idempotencyKey": rk},
        expect_code=IDEMPOTENCY_CONFLICT)
    check("删除不存在的条目、幂等键挪用都返回明确错误", True)
    first = ids[0]
    api("POST", "/karaoke/queue/control", {"sessionId": s0, "action": "NEXT", "idempotencyKey": key()})
    for action in ["PAUSE", "VOCAL_ORIGINAL", "PITCH_UP", "PITCH_UP", "PITCH_DOWN", "PLAY"]:
        api("POST", "/karaoke/queue/control", {"sessionId": s0, "action": action, "idempotencyKey": key()})
    q = queue(s0)
    st = q["state"]
    check("切歌后正在播放的是置顶的那首", st["nowPlaying"]["entryId"] == last and first not in entry_ids(st))
    check("删除生效", removed not in entry_ids(st) and ids[6] not in entry_ids(st))
    check("原唱 / 升调 / 播放状态生效", st["vocal"] == "ORIGINAL" and int(st["pitch"]) == 1 and not st.get("paused"))
    check("seq 递增到 31", int(q["seq"]) == 31, str(q["seq"]))

    print("== 6. 播放盒拉指令执行并回报，云端镜像与播放盒一致")
    resp = box.fetch()
    check("一次拉到 31 条指令", len(resp["commands"]) == 31 and [int(c["seq"]) for c in resp["commands"]] == list(range(1, 32)))
    box.apply(resp)
    rep = box.report()
    q = queue(s0)
    check("确认：ackedSeq = seq、无待确认", rep["accepted"] and int(q["ackedSeq"]) == 31 and int(q["pendingCount"]) == 0)
    check("云端镜像 = 播放盒本地", same_state(q["state"], box.state))
    version = int(q["version"])
    check("按 sinceVersion 轮询：未变化只回 unchanged",
          api("GET", f"/karaoke/queue/get?sessionId={s0}&sinceVersion={version}")["unchanged"] is True)

    print("== 7. 播放盒离线期间点歌，上线后补齐（重发同一指令 ID、执行不重复）")
    offline_ops = [api("POST", "/karaoke/queue/add", {"sessionId": s0, "songId": songs[30 + i], "idempotencyKey": key()})
                   for i in range(3)]
    api("POST", "/karaoke/queue/top", {"sessionId": s0, "entryId": offline_ops[2]["entryId"], "idempotencyKey": key()})
    q = queue(s0)
    check("离线期间镜像先乐观展示新点的歌，待确认 4 条", int(q["pendingCount"]) == 4
          and all(o["entryId"] in entry_ids(q["state"]) for o in offline_ops)
          and entry_ids(q["state"])[1] == offline_ops[2]["entryId"])
    lost = box.fetch()  # 上线后第一次拉取，响应在路上丢了（播放盒没收到、没执行）
    again = box.fetch()
    check("未确认的指令带同一指令 ID 重发", [c["commandId"] for c in lost["commands"]]
          == [c["commandId"] for c in again["commands"]] and len(again["commands"]) == 4)
    executed_before = box.executed_count
    box.apply(again)
    box.apply(lost)  # 迟到的重复投递
    check("重复投递只执行一次", box.executed_count - executed_before == 4)
    box.report()
    q = queue(s0)
    ids_now = entry_ids(q["state"])
    check("上线后补齐：镜像 = 播放盒，且无重复条目", same_state(q["state"], box.state) and len(ids_now) == len(set(ids_now))
          and int(q["ackedSeq"]) == int(q["seq"]) == 35)

    print("== 8. 长轮询：播放盒等待中有人点歌，立即拿到指令")
    with ThreadPoolExecutor(max_workers=1) as pool:
        fut = pool.submit(box.fetch, 10000)
        import time
        time.sleep(0.8)
        api("POST", "/karaoke/queue/add", {"sessionId": s0, "songId": songs[40], "idempotencyKey": key()})
        got = fut.result(timeout=15)
    check("长轮询返回新指令", len(got["commands"]) == 1 and int(got["commands"][0]["seq"]) == 36)
    box.apply(got)
    box.report()

    print("== 9. 播放盒本地唱完切歌（无云端指令）→ 回报后镜像跟上，旧回报被丢弃")
    singing = box.state["nowPlaying"]["entryId"]
    box.finish_song()
    rep = box.report()
    q = queue(s0)
    check("镜像以播放盒为准（正在播放已切换，version 增加，seq 不变）",
          q["state"]["nowPlaying"]["entryId"] != singing and same_state(q["state"], box.state)
          and int(q["version"]) > version and int(q["seq"]) == 36)
    stale = box.report(report_no=1)
    check("乱序的旧回报被丢弃", stale["accepted"] is False)

    print("== 10. 打分回传（换算 0–100，只记第一次）")
    sc = box.score(singing, 87.6)
    sc2 = box.score(singing, 12)
    check("打分记录为 88，重复回报不覆盖", sc["score"] == 88 and sc["recorded"] and not sc2["recorded"] and sc2["score"] == 88)
    try:
        box.score(box.state["nowPlaying"]["entryId"], 150)
        check("非法分数被拒绝", False)
    except DeviceError as e:
        check("非法分数被拒绝", e.code == SCORE_INVALID, str(e))

    print("== 11. 设备签名：错密钥、重放、停用")
    bad = PlayerBox(BASE_URL, tenant, store, reg["deviceCode"], "0" * 64)
    try:
        bad.fetch()
        check("错误密钥被拒", False)
    except DeviceError as e:
        check("错误密钥被拒", e.code == DEVICE_AUTH_FAILED)
    body = json.dumps({"sessionId": box.session_id, "appliedSeq": box.applied_seq, "waitMs": 0}).encode()
    h = box.headers("POST", PlayerBox.API + "/pull", body)
    first_try = box.raw_post("/pull", json.loads(body), headers=h)
    second_try = box.raw_post("/pull", json.loads(body), headers=h)
    check("同一 nonce 重放被拒", first_try[0] == 0 and second_try[0] == DEVICE_AUTH_FAILED, str(second_try))
    other_store = PlayerBox(BASE_URL, tenant, int(store) + 1, reg["deviceCode"], reg["secret"])
    try:
        other_store.fetch()
        check("冒充其他门店被拒", False)
    except DeviceError as e:
        check("冒充其他门店被拒", e.code == DEVICE_AUTH_FAILED)
    api("POST", f"/karaoke/device/disable?deviceCode={reg['deviceCode']}")
    try:
        box.fetch()
        check("停用后被拒", False)
    except DeviceError as e:
        check("停用后被拒", e.code == DEVICE_AUTH_FAILED)
    rotated = api("POST", f"/karaoke/device/rotate-key?deviceCode={reg['deviceCode']}")
    try:
        box.fetch()
        check("轮换后旧密钥失效", False)
    except DeviceError as e:
        check("轮换后旧密钥失效", e.code == DEVICE_AUTH_FAILED)
    box.secret = rotated["secret"]
    check("轮换后新密钥可用", box.fetch() is not None and int(rotated["secretVersion"]) == 2)

    print("== 12. 转房：队列跟着会话走，新包房的播放盒拿到完整快照")
    api("POST", "/trade/session/transfer", {"sessionId": s0, "toRoomId": R[3]})
    box2_reg = api("POST", "/karaoke/device/register", {"roomId": R[3], "deviceCode": f"BOX2-{SUFFIX}"})
    box2 = PlayerBox(BASE_URL, tenant, store, box2_reg["deviceCode"], box2_reg["secret"])
    box2.sync()
    check("新包房播放盒 resync 到同一会话与队列", str(box2.session_id) == str(s0)
          and entry_ids(box2.state) == entry_ids(box.state))
    old = box.fetch()
    check("原包房播放盒收到空闲（清空）", old["sessionId"] is None and old["resync"] is True)

    print("== 13. C 模式：只返回跳转信息，点歌操作明确不支持")
    redirect = api("GET", f"/karaoke/redirect?sessionId={s1}")
    check("跳转链接带包房与会话", redirect["url"] == f"https://vendor.example.com/k?room={R[1]}&s={s1}"
          and redirect["qrContent"] == redirect["url"], str(redirect))
    api("POST", "/karaoke/queue/add", {"sessionId": s1, "songId": songs[0], "idempotencyKey": key()},
        expect_code=PROVIDER_UNSUPPORTED)
    api("GET", f"/karaoke/song/search?sessionId={s1}&keyword=yl", expect_code=PROVIDER_UNSUPPORTED)
    api("GET", f"/karaoke/redirect?sessionId={s0}", expect_code=PROVIDER_UNSUPPORTED)
    check("C 包房点歌 / 搜索、A 包房跳转都返回明确错误", True)

    print("== 14. 点歌记录")
    records = api("GET", f"/karaoke/play-record/list?businessDate={bd}&sessionId={s0}")
    check("每次点唱一条：21 + 3 + 1 = 25 条，条目不重复", len(records) == 25
          and len({r["entryId"] for r in records}) == 25, str(len(records)))
    check("记录来源、会话、营业日正确", all(r["providerCode"] == "MOCK" and str(r["sessionId"]) == str(s0)
                                       and r["businessDate"] == bd and r["mode"] == "A_PLAYER_BOX" for r in records))
    check("会员点歌带 member_id", sum(1 for r in records if r.get("memberId") and int(r["memberId"]) == member) == 1)
    check("打分写入点歌记录", any(r["entryId"] == singing and r.get("score") == 88 for r in records))

    print(f"\n全部通过：{len(PASSED)} 项")


if __name__ == "__main__":
    main()
