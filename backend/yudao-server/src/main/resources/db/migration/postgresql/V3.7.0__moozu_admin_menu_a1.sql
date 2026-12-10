-- A1 管理后台页面（门店基础 / 钟房 / 会员 / 营销）的菜单修正：只改 system_menu，不建表。
--
-- 会员等级菜单（900405）的 component_name 与芋道 V1 基线里会员模块的"会员等级"菜单（412，component 同为
-- member/level/index）重名，都叫 MemberLevel。前端按 component_name 注册路由名，重名时后注册的路由覆盖先注册的，
-- 套餐同时含这两个菜单时 /moozu-member/level 打开是 404。改成 MoozuMemberLevel（前端页面 defineOptions 同名，页面缓存按此匹配）。
UPDATE system_menu SET component_name = 'MoozuMemberLevel', updater = 'flyway', update_time = CURRENT_TIMESTAMP
WHERE id = 900405;
