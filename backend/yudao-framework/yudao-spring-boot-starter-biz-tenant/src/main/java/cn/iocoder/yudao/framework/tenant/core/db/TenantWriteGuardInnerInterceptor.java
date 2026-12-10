package cn.iocoder.yudao.framework.tenant.core.db;

import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import com.baomidou.mybatisplus.core.plugins.InterceptorIgnoreHelper;
import com.baomidou.mybatisplus.extension.parser.JsqlParserSupport;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import com.baomidou.mybatisplus.extension.toolkit.SqlParserUtils;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.relational.ExpressionList;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.select.Values;
import net.sf.jsqlparser.statement.update.Update;
import net.sf.jsqlparser.statement.update.UpdateSet;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.reflection.MetaObject;
import org.apache.ibatis.session.Configuration;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * moozu 补丁：租户写入守卫。
 *
 * MyBatis Plus 的 TenantLineInnerInterceptor 在 INSERT 已经带 tenant_id 列时不再填充（沿用实体上的值），
 * UPDATE 只在 WHERE 里加租户条件、不管 SET。所以实体上手动设置的 tenantId（或 update(wrapper) 的 set("tenant_id", x)、
 * 手写 SQL 里的 tenant_id）可以把数据写到 / 挪到别的租户。
 *
 * 本拦截器在执行器层（每条写入都会经过，批量写入也是逐条）检查 INSERT / UPDATE 里显式写入的 tenant_id：
 * <ul>
 *     <li>当前有租户上下文且未 ignore、表是租户表：显式写入的值必须等于上下文租户，否则抛异常
 *     （包括 NULL 和无法判定的表达式，fail closed）；不写 tenant_id 时由租户拦截器填充</li>
 *     <li>ignore（TenantUtils.executeIgnore / @TenantIgnore）、没有租户上下文、非租户表、
 *     语句标了 @InterceptorIgnore(tenantLine = "true")：放行（与租户拦截器的忽略口径一致）</li>
 * </ul>
 * 平台确需跨租户写入时，用 TenantUtils.execute(目标租户, ...) 切换上下文，或 TenantUtils.executeIgnore 显式放行。
 */
public class TenantWriteGuardInnerInterceptor extends JsqlParserSupport implements InnerInterceptor {

    private final TenantLineHandler tenantLineHandler;

    public TenantWriteGuardInnerInterceptor(TenantLineHandler tenantLineHandler) {
        this.tenantLineHandler = tenantLineHandler;
    }

    @Override
    public void beforeUpdate(Executor executor, MappedStatement ms, Object parameter) {
        SqlCommandType type = ms.getSqlCommandType();
        if (type != SqlCommandType.INSERT && type != SqlCommandType.UPDATE) {
            return;
        }
        Long contextTenantId = TenantContextHolder.getTenantId();
        if (contextTenantId == null || TenantContextHolder.isIgnore()
                || InterceptorIgnoreHelper.willIgnoreTenantLine(ms.getId())) {
            return;
        }
        BoundSql boundSql = ms.getBoundSql(parameter);
        // 快速过滤：SQL 里根本没出现租户列，就不用解析
        if (!boundSql.getSql().toLowerCase(Locale.ROOT).contains(tenantColumn())) {
            return;
        }
        parserMulti(boundSql.getSql(), new Ctx(ms.getConfiguration(), boundSql, contextTenantId));
    }

    @Override
    protected void processInsert(Insert insert, int index, String sql, Object obj) {
        Ctx ctx = (Ctx) obj;
        if (tenantLineHandler.ignoreTable(insert.getTable().getName())) {
            return;
        }
        // INSERT INTO t (cols) VALUES (...)[, (...)] / INSERT INTO t (cols) SELECT ...
        int column = indexOfTenantColumn(insert.getColumns());
        if (column >= 0) {
            Values values = insert.getValues();
            if (values == null) {
                // INSERT ... SELECT：无法判定写入的租户
                throw violation(ctx, insert.getTable().getName(), "INSERT ... SELECT 显式写入 tenant_id");
            }
            ExpressionList<?> expressions = values.getExpressions();
            if (expressions instanceof ParenthesedExpressionList || !containsRows(expressions)) {
                check(ctx, insert.getTable().getName(), expressions.get(column));
            } else {
                for (Object row : expressions) {
                    check(ctx, insert.getTable().getName(), ((ExpressionList<?>) row).get(column));
                }
            }
        }
        // MySQL INSERT ... SET、ON DUPLICATE KEY UPDATE；PostgreSQL ON CONFLICT DO UPDATE SET
        checkUpdateSets(ctx, insert.getTable().getName(), insert.getSetUpdateSets());
        checkUpdateSets(ctx, insert.getTable().getName(), insert.getDuplicateUpdateSets());
        if (insert.getConflictAction() != null) {
            checkUpdateSets(ctx, insert.getTable().getName(), insert.getConflictAction().getUpdateSets());
        }
    }

    @Override
    protected void processUpdate(Update update, int index, String sql, Object obj) {
        if (tenantLineHandler.ignoreTable(update.getTable().getName())) {
            return;
        }
        checkUpdateSets((Ctx) obj, update.getTable().getName(), update.getUpdateSets());
    }

    private void checkUpdateSets(Ctx ctx, String table, List<UpdateSet> updateSets) {
        if (updateSets == null) {
            return;
        }
        for (UpdateSet set : updateSets) {
            int column = indexOfTenantColumn(set.getColumns());
            if (column < 0) {
                continue;
            }
            ExpressionList<?> values = set.getValues();
            if (values == null || values.size() != set.getColumns().size()) {
                // SET (a, tenant_id) = (SELECT ...) 之类：无法判定
                throw violation(ctx, table, "无法判定 SET 中的 tenant_id");
            }
            check(ctx, table, set.getValue(column));
        }
    }

    private static boolean containsRows(ExpressionList<?> expressions) {
        return !expressions.isEmpty() && expressions.get(0) instanceof ParenthesedExpressionList;
    }

    private int indexOfTenantColumn(ExpressionList<Column> columns) {
        if (columns == null) {
            return -1;
        }
        for (int i = 0; i < columns.size(); i++) {
            String name = SqlParserUtils.removeWrapperSymbol(columns.get(i).getColumnName());
            if (tenantColumn().equalsIgnoreCase(name)) {
                return i;
            }
        }
        return -1;
    }

    private String tenantColumn() {
        return tenantLineHandler.getTenantIdColumn().toLowerCase(Locale.ROOT);
    }

    private void check(Ctx ctx, String table, Expression expression) {
        Object value = evaluate(ctx, expression);
        Long written = toLong(value);
        if (!Objects.equals(written, ctx.tenantId)) {
            throw violation(ctx, table, "写入 tenant_id=" + value);
        }
    }

    private Object evaluate(Ctx ctx, Expression expression) {
        if (expression instanceof LongValue longValue) {
            return longValue.getValue();
        }
        if (expression instanceof StringValue stringValue) {
            return stringValue.getValue();
        }
        if (expression instanceof NullValue) {
            return null;
        }
        if (expression instanceof JdbcParameter parameter && parameter.getIndex() != null
                && !parameter.isUseFixedIndex()) {
            return parameterValue(ctx, parameter.getIndex() - 1);
        }
        // 列引用、函数、子查询、命名参数等：无法判定，fail closed
        throw violation(ctx, null, "无法判定的 tenant_id 表达式 " + expression);
    }

    /**
     * 与 MyBatis DefaultParameterHandler 相同的取值方式
     */
    private static Object parameterValue(Ctx ctx, int index) {
        List<ParameterMapping> mappings = ctx.boundSql.getParameterMappings();
        if (index < 0 || index >= mappings.size()) {
            throw new IllegalStateException("租户写入校验：SQL 参数个数与映射不一致");
        }
        String property = mappings.get(index).getProperty();
        if (ctx.boundSql.hasAdditionalParameter(property)) {
            return ctx.boundSql.getAdditionalParameter(property);
        }
        Object parameterObject = ctx.boundSql.getParameterObject();
        if (parameterObject == null) {
            return null;
        }
        if (ctx.configuration.getTypeHandlerRegistry().hasTypeHandler(parameterObject.getClass())) {
            return parameterObject;
        }
        MetaObject metaObject = ctx.configuration.newMetaObject(parameterObject);
        return metaObject.getValue(property);
    }

    private static Long toLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.valueOf(value.toString().trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static IllegalStateException violation(Ctx ctx, String table, String detail) {
        return new IllegalStateException("禁止跨租户写入：当前租户 " + ctx.tenantId
                + (table != null ? "，表 " + table : "") + "，" + detail
                + "。tenant_id 由上下文自动填充，不要手动设置；平台跨租户写入请用 TenantUtils.execute / executeIgnore");
    }

    private record Ctx(Configuration configuration, BoundSql boundSql, Long tenantId) {
    }

}
