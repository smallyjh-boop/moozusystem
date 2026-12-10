-- D1 播放盒收尾：点歌 → 播放盒 页面（登记 / 轮换密钥后直接显示登记二维码 moozubox://bind?...，供播放盒外壳扫码绑定）。
-- 只加菜单，不建表。原"播放盒管理"按钮（900512，挂在点歌源配置下）保留；新页面下的按钮用同一权限字符串。
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(901770, '播放盒', 'karaoke:device:query', 2, 4, 900500, 'device', '', 'karaoke/device/index', 'MoozuKaraokeDevice', 0, true, true, true, 'flyway', 'flyway'),
(901771, '播放盒登记', 'karaoke:device:manage', 3, 1, 901770, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway');

SELECT moozu_grant_new_menus_to_packages();
