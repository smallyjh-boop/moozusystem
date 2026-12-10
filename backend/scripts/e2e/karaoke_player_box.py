#!/usr/bin/env python3
"""
模拟播放盒（统一点歌层，A 模式）：通过云端设备接口拉指令、本地执行、回报"队列快照 + 已执行 seq"、回报打分。

协议（见 moozu-module-karaoke 的 KaraokeDeviceService / DeviceAuthenticator）：
  - 本地队列为准；指令按 seq 顺序执行，按指令 ID 幂等（重复下发、乱序重发都不会重复执行）
  - 回报的 appliedSeq 即确认；未确认的指令云端带同一指令 ID 重发
  - 拉取时云端发现播放盒持有的会话不是包房当前会话（开台、转房、换机），返回完整快照（resync）
  - 签名：hex(HMAC-SHA256(设备密钥, 设备编号\\n门店\\nts\\nnonce\\nMETHOD\\nURI\\nhex(SHA256(请求体))))

曲目可带 mediaUrl（可空）/ durationSec（可空）：老云端没有这两个字段、新云端多了字段，本模拟器都原样保留（条目是字典，
回报时原样带回），见 media_of()。

云端明确拒绝设备身份（1_108_003_004 已停用、1_108_003_005 密钥失效 / 设备不存在）时停止同步，不再重试；
1_108_003_000（时间戳、重放等）可恢复，退避重试。

本期走 HTTP 长轮询；正式接 NATS/MQTT 时只换传输（TODO，见 HANDOVER）。
队列状态机 reduce() 与 Java 的 QueueReducer 必须一致。

单独运行（演示用，持续拉指令并回报）：
  python3 -I karaoke_player_box.py --base http://127.0.0.1:48086 --tenant 2 --store 1 --device BOX-1 --secret <密钥>
"""
import argparse
import copy
import hashlib
import hmac
import json
import os
import time
import urllib.request

PITCH_LIMIT = 5
DEVICE_REVOKED = 1_108_003_004
DEVICE_CREDENTIAL_INVALID = 1_108_003_005
CREDENTIAL_REJECTED = {DEVICE_REVOKED, DEVICE_CREDENTIAL_INVALID}


def media_of(entry, template=None, placeholder_sec=240):
    """外壳的取媒体规则：曲目自带 mediaUrl 优先 → 地址模板 → 占位画面（按 durationSec 计时，没有用默认时长）。
    返回 (地址或 None, 占位 / 计时秒数)"""
    url = (entry or {}).get("mediaUrl")
    if not (isinstance(url, str) and url.startswith(("http://", "https://"))):
        url = None
        if template and (entry or {}).get("songId"):
            url = template.replace("{provider}", entry.get("provider") or "").replace("{songId}", entry["songId"])
    dur = (entry or {}).get("durationSec")
    return url, (int(dur) if isinstance(dur, int) and dur > 0 else placeholder_sec)


def empty_state():
    return {"nowPlaying": None, "items": [], "paused": False, "vocal": "ACCOMPANIMENT", "pitch": 0}


def normalize(state):
    s = empty_state()
    if state:
        s.update({k: v for k, v in state.items() if k in s})
    s["items"] = list(s["items"] or [])
    return s


def _contains(s, entry_id):
    return any(e["entryId"] == entry_id for e in s["items"]) or (
        s["nowPlaying"] is not None and s["nowPlaying"]["entryId"] == entry_id)


def _take(s, entry_id):
    for i, e in enumerate(s["items"]):
        if e["entryId"] == entry_id:
            return s["items"].pop(i)
    return None


def _next(s):
    s["nowPlaying"] = s["items"].pop(0) if s["items"] else None
    s["paused"] = False
    s["pitch"] = 0


def reduce(state, cmd):
    """与 QueueReducer.apply 同一套规则"""
    s = copy.deepcopy(state)
    t = cmd["type"]
    if t == "ADD":
        entry = cmd.get("entry")
        if entry and not _contains(s, entry["entryId"]):
            s["items"].append(entry)
            if s["nowPlaying"] is None and len(s["items"]) == 1:
                s["nowPlaying"] = s["items"].pop(0)
                s["paused"] = False
    elif t == "TOP":
        found = _take(s, cmd.get("entryId"))
        if found:
            s["items"].insert(0, found)
    elif t == "REMOVE":
        _take(s, cmd.get("entryId"))
    elif t == "NEXT":
        _next(s)
    elif t == "PLAY":
        if s["nowPlaying"] is None:
            _next(s)
        s["paused"] = False
    elif t == "PAUSE":
        s["paused"] = s["nowPlaying"] is not None
    elif t == "REPLAY":
        s["paused"] = False
    elif t == "VOCAL_ORIGINAL":
        s["vocal"] = "ORIGINAL"
    elif t == "VOCAL_ACCOMPANIMENT":
        s["vocal"] = "ACCOMPANIMENT"
    elif t == "PITCH_UP":
        s["pitch"] = min(PITCH_LIMIT, s["pitch"] + 1)
    elif t == "PITCH_DOWN":
        s["pitch"] = max(-PITCH_LIMIT, s["pitch"] - 1)
    else:
        raise ValueError("未知指令类型：" + t)
    return s


class DeviceError(Exception):
    def __init__(self, code, msg):
        super().__init__(f"code={code} msg={msg}")
        self.code = code
        self.msg = msg

    @property
    def credential_rejected(self):
        """云端明确拒绝设备身份：停止同步、提示重新绑定（重试不会好）"""
        return self.code in CREDENTIAL_REJECTED


class PlayerBox:
    API = "/admin-api/karaoke/device-api"

    def __init__(self, base, tenant, store, device_code, secret):
        self.base = base.rstrip("/")
        self.tenant = str(tenant)
        self.store = str(store)
        self.device_code = device_code
        self.secret = secret
        self.session_id = None
        self.applied_seq = 0
        self.state = empty_state()
        self.executed_ids = set()
        self.executed_count = 0
        self.report_no = int(time.time() * 1000)
        self.rejected = None

    # ---------- 传输 ----------
    def headers(self, method, uri, body, ts=None, nonce=None, secret=None):
        ts = ts if ts is not None else int(time.time() * 1000)
        nonce = nonce or os.urandom(12).hex()
        text = "\n".join([self.device_code, self.store, str(ts), nonce, method.upper(), uri,
                          hashlib.sha256(body).hexdigest()])
        sign = hmac.new((secret or self.secret).encode(), text.encode(), hashlib.sha256).hexdigest()
        return {"Content-Type": "application/json", "tenant-id": self.tenant, "X-Device-Store": self.store,
                "X-Device-Id": self.device_code, "X-Device-Ts": str(ts), "X-Device-Nonce": nonce,
                "X-Device-Sign": sign}

    def raw_post(self, path, payload, headers=None):
        uri = self.API + path
        body = json.dumps(payload, ensure_ascii=False).encode()
        h = headers or self.headers("POST", uri, body)
        req = urllib.request.Request(self.base + uri, data=body, method="POST", headers=h)
        with urllib.request.urlopen(req, timeout=60) as resp:
            result = json.loads(resp.read())
        return result.get("code"), result.get("data"), result.get("msg")

    def post(self, path, payload):
        code, data, msg = self.raw_post(path, payload)
        if code != 0:
            raise DeviceError(code, msg)
        return data

    # ---------- 指令 ----------
    def fetch(self, wait_ms=0):
        """只拉不执行（用于模拟"响应在路上丢了"）"""
        return self.post("/pull", {"sessionId": self.session_id, "appliedSeq": self.applied_seq, "waitMs": wait_ms})

    def apply(self, resp):
        """执行拉到的指令：换会话则重建；按 seq 顺序、按指令 ID 幂等"""
        if resp.get("resync"):
            self.session_id = resp.get("sessionId")
            self.state = normalize(resp.get("state"))
            self.applied_seq = int(resp.get("seq") or 0)
            self.executed_ids = set()
            return 0
        applied = 0
        for cmd in resp.get("commands") or []:
            seq = int(cmd["seq"])
            if cmd["commandId"] in self.executed_ids or seq <= self.applied_seq:
                continue  # 重发的指令：已执行过，幂等跳过
            if seq != self.applied_seq + 1:
                break  # 有缺口：等下次拉取补齐
            self.state = reduce(self.state, cmd)
            self.applied_seq = seq
            self.executed_ids.add(cmd["commandId"])
            self.executed_count += 1
            applied += 1
        return applied

    def report(self, report_no=None):
        if self.session_id is None:
            return None
        self.report_no = max(self.report_no + 1, int(time.time() * 1000))
        return self.post("/report", {"sessionId": self.session_id, "appliedSeq": self.applied_seq,
                                     "reportNo": self.report_no if report_no is None else report_no,
                                     "state": self.state})

    def sync(self, wait_ms=0):
        """拉取 → 执行 → 回报（一次完整的确认往返）"""
        resp = self.fetch(wait_ms)
        self.apply(resp)
        return self.report()

    # ---------- 本地行为 ----------
    def finish_song(self):
        """一首唱完：播放盒本地自动切下一首（没有云端指令，靠回报同步给云端）"""
        _next(self.state)

    def score(self, entry_id, score):
        return self.post("/score", {"sessionId": self.session_id, "entryId": entry_id, "score": score})

    def run(self, wait_ms=0, max_rounds=None, sleep=time.sleep, on_round=None):
        """持续同步；被云端拒绝设备身份时停止并返回该错误（不再重试），其他异常退避重试。
        返回 (被拒错误或 None, 尝试次数)"""
        rounds = 0
        failures = 0
        while max_rounds is None or rounds < max_rounds:
            rounds += 1
            try:
                self.sync(wait_ms)
                failures = 0
                if on_round:
                    on_round(self)
            except DeviceError as e:
                if e.credential_rejected:
                    self.rejected = e
                    return e, rounds
                failures += 1
                sleep(min(30.0, 0.5 * 2 ** min(failures - 1, 10)))
            except OSError:
                failures += 1
                sleep(min(30.0, 0.5 * 2 ** min(failures - 1, 10)))
        return None, rounds

    def entries(self):
        now = [self.state["nowPlaying"]] if self.state["nowPlaying"] else []
        return now + list(self.state["items"])


def main():
    ap = argparse.ArgumentParser(description="模拟播放盒")
    ap.add_argument("--base", default=os.environ.get("BASE_URL", "http://127.0.0.1:48080"))
    ap.add_argument("--tenant", required=True)
    ap.add_argument("--store", required=True)
    ap.add_argument("--device", required=True)
    ap.add_argument("--secret", required=True)
    ap.add_argument("--wait-ms", type=int, default=15000)
    args = ap.parse_args()
    box = PlayerBox(args.base, args.tenant, args.store, args.device, args.secret)

    def show(b):
        now = b.state["nowPlaying"]
        if now:
            url, sec = media_of(now)
            media = url or f"占位 {sec} 秒"
        print(f"会话 {b.session_id} seq {b.applied_seq} 正在播放 {now['title'] if now else '-'}"
              f"{'（' + media + '）' if now else ''} 待播 {len(b.state['items'])} 首", flush=True)

    rejected, _ = box.run(args.wait_ms, on_round=show)
    print(f"设备已停用，请联系管理员重新绑定（{rejected.msg}），停止同步", flush=True)

if __name__ == "__main__":
    main()
