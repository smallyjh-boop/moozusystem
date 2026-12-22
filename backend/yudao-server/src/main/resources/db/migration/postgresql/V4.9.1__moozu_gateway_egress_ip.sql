-- 网关访问云端时的外网出口地址：员工设备与网关同一出口 = 人在店里，断网时才自动跳到店内网关页（店外的老板 / 总部不跳）
ALTER TABLE moozu_device ADD COLUMN egress_ip varchar(64) NULL;
COMMENT ON COLUMN moozu_device.egress_ip IS '网关最近一次轮询云端时的外网出口地址（只用于判断员工设备是否在店内，不作鉴权）';
