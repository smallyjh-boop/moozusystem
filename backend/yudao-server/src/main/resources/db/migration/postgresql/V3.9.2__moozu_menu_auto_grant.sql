-- 新增的 moozu 菜单（id >= 900000）自动进入已开通品牌：
-- 芋道的品牌管理员（tenant_admin）权限 = 套餐菜单的拷贝，套餐建好后新增的菜单不会自动带上，
-- 已开通的品牌就看不到新页面 / 新按钮。本函数把"上级菜单已在套餐里"的 moozu 菜单补进套餐（逐层直到稳定），
-- 再把套餐里的 moozu 菜单补给各品牌的 tenant_admin 角色。只补不删，可重复执行。
-- 约定：以后新增 moozu 菜单的迁移脚本末尾都执行一次 SELECT moozu_grant_new_menus_to_packages();
-- 注意：只处理 moozu 菜单，不动芋道自带菜单；套餐里有某页面时，该页面下新加的按钮会一并授予。
CREATE OR REPLACE FUNCTION moozu_grant_new_menus_to_packages() RETURNS void LANGUAGE plpgsql AS $$
DECLARE
    changed int := 1;
    pkg record;
    ids bigint[];
    adds bigint[];
BEGIN
    WHILE changed > 0 LOOP
        changed := 0;
        FOR pkg IN SELECT id, menu_ids FROM system_tenant_package WHERE deleted = 0 LOOP
            ids := ARRAY(SELECT jsonb_array_elements_text(COALESCE(NULLIF(pkg.menu_ids, ''), '[]')::jsonb)::bigint);
            adds := ARRAY(SELECT m.id FROM system_menu m
                          WHERE m.deleted = 0 AND m.id >= 900000 AND m.parent_id = ANY (ids) AND NOT (m.id = ANY (ids)));
            IF COALESCE(array_length(adds, 1), 0) > 0 THEN
                UPDATE system_tenant_package
                   SET menu_ids = (SELECT jsonb_agg(x ORDER BY x)::text FROM unnest(ids || adds) AS x),
                       update_time = now()
                 WHERE id = pkg.id;
                changed := changed + 1;
            END IF;
        END LOOP;
    END LOOP;

    INSERT INTO system_role_menu (id, role_id, menu_id, tenant_id, creator, create_time, updater, update_time, deleted)
    SELECT nextval('system_role_menu_seq'), r.id, pm.menu_id, r.tenant_id, '', now(), '', now(), 0
      FROM system_role r
      JOIN system_tenant t ON t.id = r.tenant_id AND t.deleted = 0
      JOIN system_tenant_package p ON p.id = t.package_id AND p.deleted = 0
     CROSS JOIN LATERAL (SELECT jsonb_array_elements_text(COALESCE(NULLIF(p.menu_ids, ''), '[]')::jsonb)::bigint AS menu_id) pm
     WHERE r.code = 'tenant_admin' AND r.deleted = 0 AND pm.menu_id >= 900000
       AND EXISTS (SELECT 1 FROM system_menu m WHERE m.id = pm.menu_id AND m.deleted = 0)
       AND NOT EXISTS (SELECT 1 FROM system_role_menu rm
                        WHERE rm.role_id = r.id AND rm.menu_id = pm.menu_id AND rm.deleted = 0);
END
$$;

COMMENT ON FUNCTION moozu_grant_new_menus_to_packages() IS '把上级已在套餐里的 moozu 新菜单补进套餐，并同步给各品牌 tenant_admin 角色（只补不删、可重复执行）';

SELECT moozu_grant_new_menus_to_packages();
