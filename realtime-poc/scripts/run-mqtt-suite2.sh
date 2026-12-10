#!/usr/bin/env bash
# 第二轮：定位 QoS1 持久会话的容量边界 + 验证推荐配置。
set -u
cd "$(dirname "$0")/.."
B=./bin/rtpoc
run() { local name=$1; shift; echo "=== $name: $*"; $B bench-mqtt -out results/$name "$@" > results/$name.log 2>&1; grep -E "connected=|sent=|puback|cloud->device|catchup|round-trip|storm  " results/$name.log; grep -A1 "procs message" results/$name.log | tail -1; }
# 单账户 1000 设备（2000 个 QoS1 订阅），点歌速率扫描
for r in 250 500 1000; do run mqtt-1acct-1000-r$r -devices 1000 -procs 2 -song-rate $r -dur 30s -storm=false; done
# 推荐配置：点歌 QoS0（应用层确认），设备上报 QoS1，期望状态 QoS1，单账户 18000 设备
run mqtt-1acct-18k-mixed -devices 18000 -procs 3 -song-rate 2500 -song-qos 0 -report-qos 1 -dur 60s -storm=false
# 推荐配置 + 重连风暴
run mqtt-1acct-18k-mixed-storm -devices 18000 -procs 3 -song-rate 2500 -song-qos 0 -report-qos 1 -dur 60s -storm=true
# 全 QoS0 + clean session（不建任何持久会话/消费者）：测每设备内存下限
run mqtt-1acct-18k-clean -devices 18000 -procs 3 -song-rate 2500 -song-qos 0 -report-qos 0 -desired-qos 0 -clean -dur 30s -storm=false
