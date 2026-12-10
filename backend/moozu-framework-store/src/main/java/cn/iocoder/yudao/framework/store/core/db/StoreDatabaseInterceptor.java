package cn.iocoder.yudao.framework.store.core.db;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.toolkit.SqlParserUtils;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于 MyBatis Plus TenantLine 机制实现的门店隔离：只作用于继承 {@link StoreBaseDO} 的表（按实体类型判断，显式加入）。
 */
public class StoreDatabaseInterceptor implements TenantLineHandler {

    public static final String STORE_ID_COLUMN = "store_id";

    /** 表名（小写）→ 是否为门店级表 */
    private final Map<String, Boolean> storeTables = new ConcurrentHashMap<>();

    @Override
    public Expression getTenantId() {
        return new LongValue(StoreContextHolder.getRequiredStoreId());
    }

    @Override
    public String getTenantIdColumn() {
        return STORE_ID_COLUMN;
    }

    @Override
    public boolean ignoreTable(String tableName) {
        if (!isStoreTable(tableName)) {
            return true;
        }
        // 平台全局忽略租户时，同时忽略门店（例如平台级定时任务）；品牌级显式忽略门店
        return TenantContextHolder.isIgnore() || StoreContextHolder.isIgnore();
    }

    @Override
    public boolean ignoreInsert(java.util.List<net.sf.jsqlparser.schema.Column> columns, String tenantIdColumn) {
        // StoreBaseDO.storeId 不参与 INSERT，所以列里不应出现 store_id；出现说明是手写 SQL，拒绝执行
        for (net.sf.jsqlparser.schema.Column column : columns) {
            if (STORE_ID_COLUMN.equalsIgnoreCase(SqlParserUtils.removeWrapperSymbol(column.getColumnName()))) {
                throw new IllegalStateException("禁止在 INSERT 中显式写入 store_id，应由门店上下文自动填充");
            }
        }
        return false;
    }

    private boolean isStoreTable(String tableName) {
        String key = SqlParserUtils.removeWrapperSymbol(tableName).toLowerCase();
        Boolean cached = storeTables.get(key);
        if (cached != null) {
            return cached;
        }
        TableInfo tableInfo = TableInfoHelper.getTableInfo(key);
        if (tableInfo == null) {
            // 实体还没注册（Mapper 懒加载时可能出现）：不缓存"不是门店表"的结论，避免之后注册了也一直被当成非门店表
            return false;
        }
        boolean storeTable = StoreBaseDO.class.isAssignableFrom(tableInfo.getEntityType());
        storeTables.put(key, storeTable);
        return storeTable;
    }

}
