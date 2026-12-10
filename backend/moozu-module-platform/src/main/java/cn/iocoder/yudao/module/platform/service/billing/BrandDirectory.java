package cn.iocoder.yudao.module.platform.service.billing;

import jakarta.annotation.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.util.*;

/**
 * 品牌目录（芋道 system_tenant 的只读视图 + 账号上限同步）。
 * 不引用芋道 system 模块的 dal 包（架构规则），直接读平台级表 system_tenant（无行级安全）。只取名称等非个人字段。
 */
@Service
public class BrandDirectory {

    public record Brand(Long id, String name, Long contactUserId, Integer status) {
    }

    @Resource
    private DataSource dataSource;

    private JdbcTemplate jdbc() {
        return new JdbcTemplate(dataSource);
    }

    public Brand get(Long tenantId) {
        List<Brand> list = jdbc().query(
                "SELECT id, name, contact_user_id, status FROM system_tenant WHERE id = ? AND deleted = 0",
                (rs, i) -> new Brand(rs.getLong("id"), rs.getString("name"),
                        rs.getObject("contact_user_id") == null ? null : rs.getLong("contact_user_id"),
                        rs.getInt("status")), tenantId);
        return list.isEmpty() ? null : list.get(0);
    }

    /** 品牌编号 → 名称 */
    public Map<Long, String> names() {
        Map<Long, String> names = new HashMap<>();
        jdbc().query("SELECT id, name FROM system_tenant WHERE deleted = 0",
                rs -> {
                    names.put(rs.getLong("id"), rs.getString("name"));
                });
        return names;
    }

    /** 账号配额同步到芋道租户的账号上限（芋道新增用户时按它校验） */
    public void syncAccountCount(Long tenantId, int accountCount) {
        jdbc().update("UPDATE system_tenant SET account_count = ? WHERE id = ?", accountCount, tenantId);
    }

}
