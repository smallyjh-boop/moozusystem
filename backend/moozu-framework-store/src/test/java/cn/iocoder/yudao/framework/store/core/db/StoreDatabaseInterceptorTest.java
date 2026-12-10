package cn.iocoder.yudao.framework.store.core.db;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.schema.Column;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StoreDatabaseInterceptorTest {

    private final StoreDatabaseInterceptor interceptor = new StoreDatabaseInterceptor();

    @AfterEach
    void clear() {
        StoreContextHolder.clear();
    }

    @Test
    void missingStoreContextFailsInsteadOfSkipping() {
        assertThrows(IllegalStateException.class, interceptor::getTenantId);
    }

    @Test
    void storeIdComesFromContext() {
        Long value = StoreUtils.execute(42L, () -> ((LongValue) interceptor.getTenantId()).getValue());
        assertEquals(42L, value);
        assertNull(StoreContextHolder.getStoreId(), "执行完恢复原上下文");
    }

    @Test
    void explicitStoreIdInInsertIsRejected() {
        assertThrows(IllegalStateException.class,
                () -> interceptor.ignoreInsert(List.of(new Column("name"), new Column("`store_id`")), "store_id"));
        assertFalse(interceptor.ignoreInsert(List.of(new Column("name")), "store_id"));
    }

    @Test
    void tablesNotManagedByMybatisPlusAreIgnored() {
        assertTrue(interceptor.ignoreTable("some_unknown_table"));
    }

}
