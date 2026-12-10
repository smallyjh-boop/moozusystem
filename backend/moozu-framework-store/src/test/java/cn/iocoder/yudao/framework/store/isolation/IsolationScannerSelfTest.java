package cn.iocoder.yudao.framework.store.isolation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 扫描器自测：用内存里的源码片段证明"漏租户 / 门店条件的手写 SQL、未登记的逃生口"能被识别。
 * 表结构和实体用真实代码库（moozu_room 为门店级表，moozu_store 为品牌级表）。
 */
class IsolationScannerSelfTest {

    private final IsolationScanner scanner = new IsolationScanner(IsolationCodebase.get());

    private List<IsolationScanner.Finding> scan(String source) {
        return scanner.scan(JavaSourceIndex.parse("Demo.java", source));
    }

    private static List<IsolationScanner.Finding> ofType(List<IsolationScanner.Finding> fs, IsolationScanner.Type type) {
        return fs.stream().filter(f -> f.type() == type).toList();
    }

    @Test
    void handwrittenSqlInTenantIgnoredMethodIsFlagged() {
        List<IsolationScanner.Finding> fs = scan("""
                package demo;
                @Mapper
                public interface DemoMapper extends BaseMapperX<RoomDO> {
                    @TenantIgnore
                    @Select("SELECT * FROM moozu_room WHERE id = #{id}")
                    RoomDO selectAnyTenant(@Param("id") Long id);

                    @Select("SELECT * FROM moozu_room WHERE id = #{id}")
                    RoomDO selectNormal(@Param("id") Long id);
                }
                """);
        List<IsolationScanner.Finding> sql = ofType(fs, IsolationScanner.Type.SQL_UNFILTERED);
        assertEquals(2, sql.size(), sql.toString()); // tenant_id + store_id 各一条
        assertTrue(sql.stream().allMatch(f -> f.key().equals("demo.DemoMapper#selectAnyTenant")), sql.toString());
        assertEquals(List.of("demo.DemoMapper#selectAnyTenant"),
                ofType(fs, IsolationScanner.Type.ESCAPE).stream().map(IsolationScanner.Finding::key).toList());
    }

    @Test
    void interceptorIgnoreDisablesBothTenantAndStore() {
        List<IsolationScanner.Finding> fs = scan("""
                package demo;
                public interface DemoMapper extends BaseMapperX<RoomDO> {
                    @InterceptorIgnore(tenantLine = "true")
                    @Update("UPDATE moozu_room SET status = 1 WHERE tenant_id = #{t}")
                    int disableAll(@Param("t") Long t);
                }
                """);
        List<IsolationScanner.Finding> sql = ofType(fs, IsolationScanner.Type.SQL_UNFILTERED);
        assertEquals(1, sql.size(), sql.toString());
        assertTrue(sql.get(0).detail().contains("store_id"), sql.toString());
    }

    @Test
    void rawSqlOutsideMybatisMustCarryTenantCondition() {
        List<IsolationScanner.Finding> fs = scan("""
                package demo;
                public class DemoDao {
                    private JdbcTemplate jdbc;
                    public List<Map<String, Object>> leak(Long id) {
                        return jdbc.queryForList("select * from moozu_store where id = ?", id);
                    }
                    public List<Map<String, Object>> ok(Long tenantId, Long id) {
                        return jdbc.queryForList("select * from moozu_store where tenant_id = ? and id = ?", tenantId, id);
                    }
                }
                """);
        List<IsolationScanner.Finding> sql = ofType(fs, IsolationScanner.Type.SQL_UNFILTERED);
        assertEquals(1, sql.size(), sql.toString());
        assertEquals("demo.DemoDao#leak", sql.get(0).key());
    }

    @Test
    void escapeHatchesAreAttributedToClassAndMethod() {
        List<IsolationScanner.Finding> fs = scan("""
                package demo;
                import static cn.iocoder.yudao.framework.store.core.util.StoreUtils.executeIgnore;
                @StoreIgnore
                public class DemoService {
                    public void a() {
                        list.forEach(x -> {
                            TenantUtils.executeIgnore(() -> mapper.selectList());
                        });
                    }
                    static class Inner {
                        Object b() {
                            return executeIgnore(() -> 1);
                        }
                    }
                    void c() {
                        TenantContextHolder.setIgnore(true);
                    }
                }
                """);
        List<String> keys = ofType(fs, IsolationScanner.Type.ESCAPE).stream().map(IsolationScanner.Finding::key).toList();
        assertEquals(List.of("demo.DemoService#*", "demo.DemoService#a", "demo.DemoService.Inner#b", "demo.DemoService#c"), keys);
    }

    @Test
    void dynamicSqlIsFlagged() {
        List<IsolationScanner.Finding> fs = scan("""
                package demo;
                public class DemoService {
                    void a(int n) {
                        mapper.selectList(new LambdaQueryWrapperX<RoomDO>().last("limit " + n));
                        mapper.selectList(new LambdaQueryWrapperX<RoomDO>().last("limit 1"));
                    }
                }
                """);
        List<IsolationScanner.Finding> dyn = ofType(fs, IsolationScanner.Type.DYNAMIC_SQL);
        assertEquals(1, dyn.size(), dyn.toString());
        assertEquals("demo.DemoService#a", dyn.get(0).key());
    }

    @Test
    void subqueryOnStoreTableInStoreIgnoredMethodIsFlagged() {
        List<IsolationScanner.Finding> fs = scan("""
                package demo;
                public class DemoService {
                    @StoreIgnore
                    List<StoreDO> storesWithRooms() {
                        return storeMapper.selectList(new LambdaQueryWrapperX<StoreDO>()
                                .inSql(StoreDO::getId, "select store_id from moozu_room where status = 0"));
                    }
                    List<StoreDO> storesWithRoomsInCurrentStore() {
                        return storeMapper.selectList(new LambdaQueryWrapperX<StoreDO>()
                                .inSql(StoreDO::getId, "select id from moozu_room where status = 0"));
                    }
                }
                """);
        // 第一个方法忽略了门店，子查询只在 select 列表里出现 store_id、没有 store_id 条件 → 报；
        // 第二个方法未忽略门店，拦截器会给子查询加条件 → 不报
        List<IsolationScanner.Finding> sql = ofType(fs, IsolationScanner.Type.SQL_UNFILTERED);
        assertEquals(1, sql.size(), sql.toString());
        assertEquals("demo.DemoService#storesWithRooms", sql.get(0).key());
        assertEquals(1, ofType(fs, IsolationScanner.Type.ESCAPE).size());
    }

    @Test
    void conditionDetectionIgnoresSelectList() {
        assertFalse(IsolationScanner.hasCondition("select store_id from moozu_room", "store_id"));
        assertTrue(IsolationScanner.hasCondition("select * from moozu_room r where r.store_id = ?", "store_id"));
        assertTrue(IsolationScanner.hasCondition("select * from t where `tenant_id` in (1,2)", "tenant_id"));
        assertTrue(IsolationScanner.hasCondition("insert into t (tenant_id, name) values (?, ?)", "tenant_id"));
    }

}
