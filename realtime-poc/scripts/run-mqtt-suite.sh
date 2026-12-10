#!/usr/bin/env bash
# MQTT 侧压测套件（结果写到 results/mqtt-*）。单次 2–4 分钟。
set -u
cd "$(dirname "$0")/.."
B=./bin/rtpoc
run() { local name=$1; shift; echo "=== $name: $*"; $B bench-mqtt -out results/$name "$@" > results/$name.log 2>&1; grep -E "connected=|sent=|puback|cloud->device|catchup|round-trip|storm  " results/$name.log; }
# 1) 单账户：设备数扫描，固定 2500 条/秒点歌（Broker 入站 5000 条/秒）
for n in 1000 2000 4000; do run mqtt-1acct-$n -devices $n -procs 2 -song-rate 2500 -dur 30s -storm=false; done
# 2) 单账户 18000 设备（已知过载，保留做对照）—— 见 results/mqtt-18k
# 3) 按账户分片：18000 设备 / 18 账户（每账户 1000 设备）
run mqtt-18acct-18k -devices 18000 -procs 3 -accounts 18 -song-rate 2500 -dur 60s -storm=false
# 4) 同上 + 重连风暴（1/3 设备掉线 10 秒后同时重连）
run mqtt-18acct-18k-storm -devices 18000 -procs 3 -accounts 18 -song-rate 2500 -dur 60s -storm=true
# 5) 单账户 18000 设备，点歌与上报都用 QoS0（可靠性交给应用层 ack/对账）
run mqtt-1acct-18k-qos0 -devices 18000 -procs 3 -song-rate 2500 -song-qos 0 -report-qos 0 -dur 60s -storm=false
