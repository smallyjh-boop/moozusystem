-- G2 断网顾客点单界面：网关店内访问地址（网关随设备通道轮询上报，顾客扫包房码时随断网点单凭证下发，只存 / 只下发私网地址）
ALTER TABLE moozu_device ADD COLUMN guest_base_url varchar(128) NULL;
COMMENT ON COLUMN moozu_device.guest_base_url IS '网关店内访问地址（如 http://192.168.1.2:8090，只存私网 IPv4；顾客手机连店内 Wi-Fi 时访问网关点单）';
