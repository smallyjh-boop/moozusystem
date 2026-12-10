package cn.iocoder.yudao.framework.store.core.rls;

import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import lombok.extern.slf4j.Slf4j;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Set;

/**
 * PostgreSQL 行级安全（RLS）的会话变量注入：把 {@link TenantContextHolder} 的租户编号同步到 app.tenant_id。
 *
 * 规则：
 * 1. 每次创建 Statement 之前（createStatement / prepareStatement / prepareCall），如果连接上已应用的值与当前线程的租户不同，
 *    就执行 set_config('app.tenant_id', ?, is_local)：
 *    - 事务中（autoCommit=false）：is_local=true，即 SET LOCAL，提交 / 回滚后自动失效；
 *    - 非事务（autoCommit=true）：is_local=false（会话级），并标记 dirty，归还连接（close）时重置为空串。
 * 2. commit / rollback / setAutoCommit 之后，已应用的值视为未知，下一条语句前重新设置。
 * 3. 没有租户上下文时设置为空串：RLS 策略里 NULLIF('')::bigint 为 NULL，查询返回 0 行（拒绝而不是放行）。
 * 4. TenantContextHolder.isIgnore()（@TenantIgnore）不影响会话变量：RLS 表上的跨租户访问必须走 platform 数据源
 *    （数据库角色 moozu_platform，靠 platform_all 策略放行，不依赖 BYPASSRLS）。
 * 5. 上 PgBouncer transaction 模式前，非事务路径要改成只在事务内注入（会话级设置会串到别的客户端）。
 */
@Slf4j
public final class TenantRlsConnections {

    public static final String GUC = "app.tenant_id";

    private static final String SET_SQL = "SELECT set_config('" + GUC + "', ?, ?)";

    private static final Set<String> STATEMENT_METHODS = Set.of("createStatement", "prepareStatement", "prepareCall");

    private TenantRlsConnections() {
    }

    public static Connection wrap(Connection target) {
        if (target == null || Proxy.isProxyClass(target.getClass())
                && Proxy.getInvocationHandler(target) instanceof Handler) {
            return target;
        }
        return (Connection) Proxy.newProxyInstance(TenantRlsConnections.class.getClassLoader(),
                new Class<?>[]{Connection.class}, new Handler(target));
    }

    static String currentTenantValue() {
        Long tenantId = TenantContextHolder.getTenantId();
        return tenantId == null ? "" : tenantId.toString();
    }

    static final class Handler implements InvocationHandler {

        private final Connection target;
        /** 连接上当前生效的值；null 表示未知，需要重新设置 */
        private String applied;
        /** 是否设置过会话级（非 LOCAL）的值，归还时需要重置 */
        private boolean sessionDirty;

        Handler(Connection target) {
            this.target = target;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            switch (name) {
                case "unwrap":
                    if (((Class<?>) args[0]).isInstance(proxy)) {
                        return proxy;
                    }
                    break;
                case "isWrapperFor":
                    if (((Class<?>) args[0]).isInstance(proxy)) {
                        return true;
                    }
                    break;
                case "equals":
                    return proxy == args[0];
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "close":
                    resetBeforeClose();
                    break;
                default:
                    if (STATEMENT_METHODS.contains(name)) {
                        ensureTenant();
                    }
            }
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            } finally {
                if (name.equals("commit") || name.equals("rollback") || name.equals("setAutoCommit")) {
                    applied = null; // SET LOCAL 已失效 / 回滚可能撤销了会话级设置
                }
            }
        }

        private void ensureTenant() throws SQLException {
            if (target.isClosed()) {
                return;
            }
            String desired = currentTenantValue();
            if (desired.equals(applied)) {
                return;
            }
            boolean local = !target.getAutoCommit();
            try (PreparedStatement ps = target.prepareStatement(SET_SQL)) {
                ps.setString(1, desired);
                ps.setBoolean(2, local);
                ps.execute();
            }
            applied = desired;
            if (!local) {
                sessionDirty = true;
            }
        }

        private void resetBeforeClose() {
            if (!sessionDirty) {
                return;
            }
            try {
                if (!target.isClosed() && target.getAutoCommit()) {
                    try (PreparedStatement ps = target.prepareStatement(SET_SQL)) {
                        ps.setString(1, "");
                        ps.setBoolean(2, false);
                        ps.execute();
                    }
                }
            } catch (SQLException e) {
                // 重置失败不阻断归还；下一个借用者在第一条语句前一定会重新设置
                log.warn("[resetBeforeClose][重置 {} 失败]", GUC, e);
            }
            sessionDirty = false;
            applied = null;
        }
    }

}
