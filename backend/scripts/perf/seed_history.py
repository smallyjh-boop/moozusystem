#!/usr/bin/env python3
"""
给压测库灌"历史营业日"数据：把库里已结束的交易链（会话、占用段、账单、明细、收款、钟单、提成、钟房审计、点单、出品单、
支付单、可退余额、点歌队列 / 指令 / 记录、会员到店）整体复制 N 份，每份时间 / 营业日往前平移 d 天，
让表的数据量接近"开业几个月"的样子 —— 缺索引、走错计划这类问题只有数据量上来才会暴露。

规则：
  - 主键和指向被复制表的引用列：减 d × 10^13（雪花 ID 在压测期间的跨度远小于 10^13，不会与真实 ID 冲突）；
  - timestamp 列减 d 天，date 列减 d 天；
  - 参与唯一索引的字符串列（幂等键、单号）截断后加 "~<d>" 后缀，保证唯一；
  - 只复制"原始"行（ID 在本表最大 ID 往下 10^13 以内，即最近压测产生的；已灌的历史不会被再复制）；只复制已关闭的会话及其下游（先用 peak_load.py run 的 drain 把单都结掉）；以超级用户执行（绕过行级安全，tenant_id 原样保留）。
用法（须 root，可 su postgres）：python3 -I backend/scripts/perf/seed_history.py moozu_e1 --days 60
只用于压测库，不要对业务库执行。
"""
import argparse
import subprocess
import sys
import time

K = 10 ** 13
# 表 → 需要平移的引用列（指向本列表中被复制的表）
TABLES = {
    "moozu_room_session": ["merged_into_session_id"],
    "moozu_room_occupancy": ["session_id"],
    "moozu_bill": ["session_id"],
    "moozu_bill_item": ["bill_id", "reverses_item_id", "ref_id"],
    "moozu_bill_payment": ["bill_id"],
    "moozu_clock_order": ["session_id", "bill_item_id"],
    "moozu_clock_commission": ["order_id"],
    "moozu_clock_audit": ["order_id", "extension_id"],
    "moozu_svc_order": ["session_id", "guest_token_id"],
    "moozu_svc_order_line": ["order_id", "bill_item_id"],
    "moozu_svc_ticket": ["order_id"],
    "moozu_pay_order": ["bill_id", "bill_payment_id"],
    "moozu_pay_refundable": ["payment_id", "bill_id"],
    "moozu_karaoke_queue": ["session_id"],
    "moozu_karaoke_command": ["queue_id", "session_id"],
    "moozu_karaoke_play_record": ["session_id"],
    "moozu_member_visit": ["bill_id"],
}
# 只复制"已结束"的行
FILTERS = {
    "moozu_room_session": "status NOT IN ('OPEN', 'SETTLING')",
    "moozu_room_occupancy": "active_room_id IS NULL",
}


def psql(db, sql):
    r = subprocess.run(["su", "postgres", "-c", f"psql -d {db} -AtF '|' -v ON_ERROR_STOP=1"],
                       input=sql, capture_output=True, text=True)
    if r.returncode != 0:
        raise RuntimeError(r.stderr.strip())
    return [line.split("|") for line in r.stdout.strip().splitlines() if line]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("db")
    ap.add_argument("--days", type=int, default=60)
    a = ap.parse_args()
    if a.db in ("moozu", "moozu_t6"):
        sys.exit("拒绝：只用于压测库")
    open_sessions = int(psql(a.db, "SELECT count(*) FROM moozu_room_session WHERE status IN ('OPEN','SETTLING')")[0][0])
    if open_sessions:
        print(f"注意：还有 {open_sessions} 个未结会话，它们和下游行不复制")
    for table, refs in TABLES.items():
        cols = psql(a.db, f"""SELECT column_name, data_type, coalesce(character_maximum_length, 0)
            FROM information_schema.columns WHERE table_name = '{table}' AND table_schema = 'public'
            ORDER BY ordinal_position""")
        uniq = {r[0] for r in psql(a.db, f"""SELECT DISTINCT a.attname FROM pg_index i
            JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = ANY(i.indkey)
            WHERE i.indrelid = '{table}'::regclass AND i.indisunique AND NOT i.indisprimary""")}
        exprs = []
        for name, dtype, maxlen in cols:
            maxlen = int(maxlen)
            if name == "id" or name in refs:
                exprs.append(f"{name} - d::bigint * {K}")
            elif dtype.startswith("timestamp"):
                exprs.append(f"{name} - d * interval '1 day'")
            elif dtype == "date":
                exprs.append(f"{name} - d")
            elif name in uniq and dtype in ("character varying", "text"):
                keep = f"left({name}, {maxlen - 4})" if maxlen else name
                exprs.append(f"CASE WHEN {name} IS NULL THEN NULL ELSE {keep} || '~' || lpad(d::text, 3, '0') END")
            else:
                exprs.append(name)
        where = FILTERS.get(table)
        if table != "moozu_room_session" and "session_id" in refs:
            # 下游表：只复制属于已结束会话的行
            extra = "session_id IN (SELECT id FROM moozu_room_session WHERE status NOT IN ('OPEN','SETTLING'))"
            where = f"({where}) AND {extra}" if where else extra
        sql = (f"INSERT INTO {table} ({', '.join(c[0] for c in cols)}) SELECT {', '.join(exprs)} "
               f"FROM (SELECT * FROM {table} WHERE id > (SELECT max(id) - {K} FROM {table})"
               f"{' AND ' + where if where else ''}) src "
               f"CROSS JOIN generate_series(1, {a.days}) d;")
        t0 = time.time()
        try:
            psql(a.db, sql)
            n = psql(a.db, f"SELECT count(*) FROM {table}")[0][0]
            print(f"  {table}：现有 {n} 行（{time.time() - t0:.0f}s）")
        except RuntimeError as e:
            print(f"  {table}：跳过（{str(e)[:200]}）")
    psql(a.db, "ANALYZE;")
    print("完成，已 ANALYZE")


if __name__ == "__main__":
    sys.exit(main())
