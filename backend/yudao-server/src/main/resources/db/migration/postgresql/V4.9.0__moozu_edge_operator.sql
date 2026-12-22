-- H2 断网员工界面：离线命令的操作人（员工凭断网凭证在网关上操作，恢复后重放时按本人身份写入；离线日报可见）
ALTER TABLE moozu_edge_command_log ADD COLUMN operator_user_id bigint NULL;
ALTER TABLE moozu_edge_command_log ADD COLUMN operator_name varchar(64) NULL;
COMMENT ON COLUMN moozu_edge_command_log.operator_user_id IS '操作员工编号（员工断网页的操作）；空 = 网关登录令牌的身份或顾客操作';
COMMENT ON COLUMN moozu_edge_command_log.operator_name IS '操作员工显示名（签发断网凭证时的昵称）';
