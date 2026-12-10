package cn.iocoder.yudao.module.store.service.config;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.module.store.dal.dataobject.RuleConfirmDO;
import cn.iocoder.yudao.module.store.dal.dataobject.RuleConfirmItemDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.RuleConfirmItemMapper;
import cn.iocoder.yudao.module.store.dal.mysql.RuleConfirmMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

import static cn.iocoder.yudao.module.store.enums.RuleSheetErrorCodes.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 规则确认单：分类排序、品牌层 / 门店层生效值、摘要防改、快照只追加、导出转义 */
class RuleSheetServiceTest {

    private RuleSheetService service;
    private MoozuConfigService config;
    private RuleConfirmMapper confirmMapper;
    private RuleConfirmItemMapper itemMapper;
    private final Map<Long, RuleConfirmDO> confirms = new HashMap<>();
    private final List<RuleConfirmItemDO> items = new ArrayList<>();

    private static MoozuConfigService.Item item(String key, String category, String ref, String def, String brand,
                                                String store, List<String> levels) {
        MoozuConfigService.Item i = new MoozuConfigService.Item();
        i.setKey(key);
        i.setName(key + "名");
        i.setCategory(category);
        i.setDecisionRef(ref);
        i.setType("INT");
        i.setDefaultValue(def);
        i.setBrandValue(brand);
        i.setStoreValue(store);
        i.setOverridableAt(levels);
        i.setOptionLabels(Map.of());
        String eff = store != null ? store : brand != null ? brand : def;
        i.setEffectiveValue(eff);
        i.setSource(store != null ? "STORE" : brand != null ? "BRAND" : "PLATFORM");
        i.setDescription("说明<b>");
        return i;
    }

    private List<MoozuConfigService.Item> current;

    @BeforeEach
    void setUp() {
        service = new RuleSheetService();
        config = mock(MoozuConfigService.class);
        confirmMapper = mock(RuleConfirmMapper.class);
        itemMapper = mock(RuleConfirmItemMapper.class);
        StoreMapper storeMapper = mock(StoreMapper.class);
        StoreDO store = new StoreDO();
        store.setId(7L);
        store.setName("一号店");
        store.setTimezone("Asia/Shanghai");
        when(storeMapper.selectById(7L)).thenReturn(store);
        current = new ArrayList<>(List.of(
                item("member.points.maxRedeemBps", RuleCategories.MEMBER, "50", "5000", null, null, List.of("BRAND")),
                item("clock.refund.graceMinutes", RuleCategories.CLOCK, "6", "10", "15", "20", List.of("BRAND", "STORE")),
                item("audit.auth.discountFreeLimit", RuleCategories.AUDIT, "25,26", "5000", "8000", null, List.of("BRAND", "STORE")),
                item("platform.only", RuleCategories.CLOCK, "", "1", null, null, List.of())));
        when(config.list()).thenAnswer(inv -> current);
        when(confirmMapper.insert(any(RuleConfirmDO.class))).thenAnswer(inv -> {
            RuleConfirmDO c = inv.getArgument(0);
            c.setId(100L + confirms.size());
            confirms.put(c.getId(), c);
            return 1;
        });
        when(confirmMapper.selectById(anyLong())).thenAnswer(inv -> confirms.get(inv.<Long>getArgument(0)));
        when(itemMapper.insertBatch(anyCollection())).thenAnswer(inv -> {
            items.addAll(inv.getArgument(0));
            return true;
        });
        when(itemMapper.selectListByConfirmId(anyLong())).thenAnswer(inv -> items.stream()
                .filter(i -> i.getConfirmId().equals(inv.getArgument(0))).toList());
        ReflectionTestUtils.setField(service, "moozuConfigService", config);
        ReflectionTestUtils.setField(service, "ruleConfirmMapper", confirmMapper);
        ReflectionTestUtils.setField(service, "ruleConfirmItemMapper", itemMapper);
        ReflectionTestUtils.setField(service, "ruleSheetStoreMapper", storeMapper);
        ReflectionTestUtils.setField(service, "transactionTemplate", new TransactionTemplate(mock(PlatformTransactionManager.class)));
    }

    @AfterEach
    void tearDown() {
        StoreContextHolder.clear();
    }

    @Test
    void sheetGroupsByCategoryAndSkipsPlatformOnly() {
        RuleSheetService.Sheet sheet = service.sheet();
        assertEquals(List.of(RuleCategories.CLOCK, RuleCategories.AUDIT, RuleCategories.MEMBER),
                sheet.getCategories().stream().map(RuleSheetService.Category::name).toList(), "按确认单分类顺序");
        assertEquals(3, sheet.getRuleCount(), "只用平台默认值的项不进确认单");
        assertNull(sheet.getStoreDigest(), "没选门店没有门店层");
        RuleSheetService.Rule grace = sheet.getCategories().get(0).rules().get(0);
        assertEquals("15", grace.getBrandEffectiveValue());
        assertEquals("BRAND", grace.getBrandEffectiveSource());
    }

    @Test
    void brandConfirmSnapshotsBrandLevelEvenWithStoreSelected() {
        RuleSheetService.ConfirmView v = StoreUtils.execute(7L, () -> {
            RuleSheetService.Sheet sheet = service.sheet();
            return service.confirm(ConfigLevel.BRAND, sheet.getBrandDigest(), "总部确认", 1L, "老板");
        });
        assertEquals("BRAND", v.getConfirmLevel());
        assertNull(v.getScopeStoreId());
        RuleConfirmItemDO grace = v.getItems().stream().filter(i -> i.getConfigKey().equals("clock.refund.graceMinutes")).findFirst().orElseThrow();
        assertEquals("15", grace.getEffectiveValue(), "品牌确认取品牌层生效值，不含门店覆盖");
        assertEquals("BRAND", grace.getSource());
        assertNull(grace.getStoreValue());
        assertEquals(2, v.getCustomizedCount(), "宽限 15、打折阈值 8000 与默认不同");
    }

    @Test
    void storeConfirmSnapshotsStoreLevel() {
        RuleSheetService.ConfirmView v = StoreUtils.execute(7L, () -> {
            RuleSheetService.Sheet sheet = service.sheet();
            assertNotNull(sheet.getStoreDigest());
            return service.confirm(ConfigLevel.STORE, sheet.getStoreDigest(), null, 2L, "店长");
        });
        assertEquals(7L, v.getScopeStoreId());
        assertEquals("一号店", v.getScopeStoreName());
        RuleConfirmItemDO grace = v.getItems().stream().filter(i -> i.getConfigKey().equals("clock.refund.graceMinutes")).findFirst().orElseThrow();
        assertEquals("20", grace.getEffectiveValue());
        assertEquals("STORE", grace.getSource());
        assertEquals("15", grace.getBrandValue());
    }

    @Test
    void confirmRejectedWhenSheetChangedOrStoreMissing() {
        String digest = service.sheet().getBrandDigest();
        current.set(0, item("member.points.maxRedeemBps", RuleCategories.MEMBER, "50", "5000", "3000", null, List.of("BRAND")));
        ServiceException e = assertThrows(ServiceException.class, () -> service.confirm(ConfigLevel.BRAND, digest, null, 1L, "老板"));
        assertEquals(RULE_SHEET_CHANGED.getCode(), e.getCode());
        assertEquals(RULE_SHEET_STORE_REQUIRED.getCode(), assertThrows(ServiceException.class,
                () -> service.confirm(ConfigLevel.STORE, null, null, 1L, "老板")).getCode());
        verify(confirmMapper, never()).insert(any(RuleConfirmDO.class));
    }

    @Test
    void otherStoreCannotReadStoreConfirm() {
        Long id = StoreUtils.execute(7L, () -> service.confirm(ConfigLevel.STORE, null, null, 2L, "店长").getId());
        assertEquals(RULE_CONFIRM_NOT_EXISTS.getCode(), assertThrows(ServiceException.class,
                () -> StoreUtils.execute(8L, () -> service.getConfirm(id))).getCode());
        assertEquals(RULE_CONFIRM_NOT_EXISTS.getCode(), assertThrows(ServiceException.class, () -> service.getConfirm(id)).getCode());
    }

    @Test
    void exportHtmlEscapes() {
        ArgumentCaptor<RuleConfirmDO> captor = ArgumentCaptor.forClass(RuleConfirmDO.class);
        Long id = service.confirm(ConfigLevel.BRAND, null, "<script>", 1L, "老板").getId();
        verify(confirmMapper).insert(captor.capture());
        String html = service.exportHtml(id, null);
        assertTrue(html.contains("业务规则确认单（已确认）"));
        assertTrue(html.contains("&lt;script&gt;"));
        assertFalse(html.contains("<script>"));
        assertTrue(html.contains("说明&lt;b&gt;"));
        String pending = service.exportHtml(null, ConfigLevel.BRAND);
        assertTrue(pending.contains("负责人签字"));
    }

}
