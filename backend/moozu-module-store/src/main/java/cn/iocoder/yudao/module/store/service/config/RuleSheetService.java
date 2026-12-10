package cn.iocoder.yudao.module.store.service.config;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.store.dal.dataobject.RuleConfirmDO;
import cn.iocoder.yudao.module.store.dal.dataobject.RuleConfirmItemDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.RuleConfirmItemMapper;
import cn.iocoder.yudao.module.store.dal.mysql.RuleConfirmMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.store.enums.RuleSheetErrorCodes.*;

/**
 * 规则确认单：把配置注册表里品牌 / 门店可调整的规则按分类列成一张单（平台默认、品牌值、门店值、生效值及来源），
 * 品牌或门店负责人对"当前整张单"签字确认，记录确认人、时间、范围和每条规则当时生效值的快照（只追加，不提供修改 / 删除）。
 * <ul>
 *     <li>品牌确认：快照品牌层生效值（品牌值，未设置为平台默认），与当前选的门店无关</li>
 *     <li>门店确认：必须带门店上下文，快照门店层生效值（门店 → 品牌 → 默认）</li>
 *     <li>防"看到的和签的不是一张单"：确认时带上查看时的摘要，规则已被别人改过则拒绝</li>
 * </ul>
 * 只列允许 BRAND / STORE 覆盖的配置项；只用平台默认值的项不进确认单。
 */
@Service
public class RuleSheetService {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    @Resource
    private MoozuConfigService moozuConfigService;
    @Resource
    private RuleConfirmMapper ruleConfirmMapper;
    @Resource
    private RuleConfirmItemMapper ruleConfirmItemMapper;
    @Resource
    private StoreMapper ruleSheetStoreMapper;
    @Resource
    private TransactionTemplate transactionTemplate;

    // ==================== 视图 ====================

    @Data
    public static class Rule {
        private String key;
        private String name;
        private String category;
        private String decisionRef;
        private String description;
        private String type;
        private List<String> enumValues;
        private Map<String, String> optionLabels;
        private Long min;
        private Long max;
        private List<String> overridableAt;
        private String defaultValue;
        private String brandValue;
        /** 当前门店的覆盖值（没选门店时为空） */
        private String storeValue;
        /** 品牌层生效值（品牌值或平台默认）及来源 */
        private String brandEffectiveValue;
        private String brandEffectiveSource;
        /** 当前生效值（选了门店时为门店层生效值，否则同品牌层）及来源 PLATFORM / BRAND / STORE */
        private String effectiveValue;
        private String effectiveDisplay;
        private String source;
    }

    public record Category(String name, List<Rule> rules) {
    }

    @Data
    public static class ConfirmView {
        private Long id;
        private String confirmLevel;
        private Long scopeStoreId;
        private String scopeStoreName;
        private Long confirmerUserId;
        private String confirmerName;
        private LocalDateTime confirmedAtUtc;
        private Integer ruleCount;
        private Integer customizedCount;
        private String sheetDigest;
        private String remark;
        /** 详情时返回快照明细 */
        private List<RuleConfirmItemDO> items;
    }

    @Data
    public static class Sheet {
        /** 当前门店（没选门店为空） */
        private Long storeId;
        private String storeName;
        private List<Category> categories;
        private int ruleCount;
        /** 品牌层摘要 / 门店层摘要（确认时回传） */
        private String brandDigest;
        private String storeDigest;
        private ConfirmView lastBrandConfirm;
        private ConfirmView lastStoreConfirm;
        /** 最近一次确认之后规则是否有变化 */
        private boolean brandChangedSinceConfirm;
        private boolean storeChangedSinceConfirm;
    }

    /** 当前整张单（有门店上下文时含门店层） */
    public Sheet sheet() {
        List<Rule> rules = rules();
        Long storeId = currentStoreId();
        Sheet sheet = new Sheet();
        sheet.setStoreId(storeId);
        sheet.setStoreName(storeName(storeId));
        Map<String, List<Rule>> byCategory = new LinkedHashMap<>();
        rules.forEach(r -> byCategory.computeIfAbsent(r.getCategory(), k -> new ArrayList<>()).add(r));
        sheet.setCategories(byCategory.entrySet().stream().map(e -> new Category(e.getKey(), e.getValue())).toList());
        sheet.setRuleCount(rules.size());
        sheet.setBrandDigest(digest(rules, ConfigLevel.BRAND));
        RuleConfirmDO lastBrand = ruleConfirmMapper.selectLatest(RuleConfirmDO.LEVEL_BRAND, null);
        sheet.setLastBrandConfirm(view(lastBrand, false));
        sheet.setBrandChangedSinceConfirm(lastBrand != null && !lastBrand.getSheetDigest().equals(sheet.getBrandDigest()));
        if (storeId != null) {
            sheet.setStoreDigest(digest(rules, ConfigLevel.STORE));
            RuleConfirmDO lastStore = ruleConfirmMapper.selectLatest(RuleConfirmDO.LEVEL_STORE, storeId);
            sheet.setLastStoreConfirm(view(lastStore, false));
            sheet.setStoreChangedSinceConfirm(lastStore != null && !lastStore.getSheetDigest().equals(sheet.getStoreDigest()));
        }
        return sheet;
    }

    /** 确认单上的规则：只取允许品牌 / 门店覆盖的项，按分类顺序、PRODUCT-DECISIONS 条目编号、键排序 */
    public List<Rule> rules() {
        boolean hasStore = currentStoreId() != null;
        Map<String, ConfigDefinition> defs = new HashMap<>();
        List<Rule> rules = new ArrayList<>();
        for (MoozuConfigService.Item item : moozuConfigService.list()) {
            if (item.getOverridableAt() == null || item.getOverridableAt().isEmpty()) {
                continue;
            }
            Rule r = new Rule();
            r.setKey(item.getKey());
            r.setName(item.getName());
            r.setCategory(item.getCategory());
            r.setDecisionRef(item.getDecisionRef());
            r.setDescription(item.getDescription());
            r.setType(item.getType());
            r.setEnumValues(item.getEnumValues());
            r.setOptionLabels(item.getOptionLabels());
            r.setMin(item.getMin());
            r.setMax(item.getMax());
            r.setOverridableAt(item.getOverridableAt());
            r.setDefaultValue(item.getDefaultValue());
            r.setBrandValue(item.getBrandValue());
            r.setStoreValue(hasStore ? item.getStoreValue() : null);
            boolean brandSet = item.getBrandValue() != null;
            r.setBrandEffectiveValue(brandSet ? item.getBrandValue() : item.getDefaultValue());
            r.setBrandEffectiveSource(brandSet ? ConfigLevel.BRAND.name() : ConfigLevel.PLATFORM.name());
            r.setEffectiveValue(item.getEffectiveValue());
            r.setSource(item.getSource());
            r.setEffectiveDisplay(display(item.getOptionLabels(), item.getEffectiveValue()));
            rules.add(r);
        }
        rules.sort(Comparator.comparingInt((Rule r) -> RuleCategories.order(r.getCategory()))
                .thenComparing(Rule::getCategory)
                .thenComparingInt(r -> firstRef(r.getDecisionRef()))
                .thenComparing(Rule::getKey));
        return rules;
    }

    // ==================== 确认 ====================

    /**
     * 对当前整张单签字确认（只追加）。
     *
     * @param level  BRAND / STORE
     * @param digest 查看时的摘要（{@link Sheet#getBrandDigest()} / {@link Sheet#getStoreDigest()}）；为空不校验
     */
    public ConfirmView confirm(ConfigLevel level, String digest, String remark, Long userId, String userName) {
        if (level != ConfigLevel.BRAND && level != ConfigLevel.STORE) {
            throw exception(RULE_SHEET_LEVEL_INVALID);
        }
        Long storeId = currentStoreId();
        if (level == ConfigLevel.STORE && storeId == null) {
            throw exception(RULE_SHEET_STORE_REQUIRED);
        }
        List<Rule> rules = rules();
        String current = digest(rules, level);
        if (StrUtil.isNotBlank(digest) && !digest.equals(current)) {
            throw exception(RULE_SHEET_CHANGED);
        }
        RuleConfirmDO head = new RuleConfirmDO();
        head.setConfirmLevel(level.name());
        head.setScopeStoreId(level == ConfigLevel.STORE ? storeId : null);
        head.setScopeStoreName(level == ConfigLevel.STORE ? storeName(storeId) : null);
        head.setConfirmerUserId(userId);
        head.setConfirmerName(StrUtil.maxLength(StrUtil.blankToDefault(userName, String.valueOf(userId)), 60));
        head.setConfirmedAtUtc(LocalDateTime.now(ZoneOffset.UTC));
        head.setRuleCount(rules.size());
        head.setSheetDigest(current);
        head.setRemark(StrUtil.maxLength(StrUtil.trimToNull(remark), 250));
        List<RuleConfirmItemDO> items = new ArrayList<>();
        int customized = 0;
        for (int i = 0; i < rules.size(); i++) {
            Rule r = rules.get(i);
            RuleConfirmItemDO it = new RuleConfirmItemDO();
            it.setSort(i + 1);
            it.setCategory(r.getCategory());
            it.setConfigKey(r.getKey());
            it.setRuleName(StrUtil.maxLength(r.getName(), 120));
            it.setDecisionRef(r.getDecisionRef());
            it.setValueType(r.getType());
            it.setDescription(StrUtil.maxLength(r.getDescription(), 1000));
            it.setDefaultValue(r.getDefaultValue());
            it.setBrandValue(r.getBrandValue());
            if (level == ConfigLevel.STORE) {
                it.setStoreValue(r.getStoreValue());
                it.setEffectiveValue(r.getEffectiveValue());
                it.setSource(r.getSource());
            } else {
                it.setEffectiveValue(r.getBrandEffectiveValue());
                it.setSource(r.getBrandEffectiveSource());
            }
            it.setEffectiveDisplay(StrUtil.maxLength(display(r.getOptionLabels(), it.getEffectiveValue()), 600));
            if (!Objects.equals(it.getEffectiveValue(), r.getDefaultValue())) {
                customized++;
            }
            items.add(it);
        }
        head.setCustomizedCount(customized);
        transactionTemplate.executeWithoutResult(status -> {
            ruleConfirmMapper.insert(head);
            items.forEach(it -> it.setConfirmId(head.getId()));
            if (!items.isEmpty()) {
                ruleConfirmItemMapper.insertBatch(items);
            }
        });
        return getConfirm(head.getId());
    }

    // ==================== 确认记录 ====================

    /** 确认记录：品牌确认 + 当前门店的确认（没选门店只看品牌确认） */
    public List<ConfirmView> listConfirms() {
        return ruleConfirmMapper.selectVisibleList(currentStoreId()).stream().map(c -> view(c, false)).toList();
    }

    public ConfirmView getConfirm(Long id) {
        RuleConfirmDO c = ruleConfirmMapper.selectById(id);
        if (c == null || !visible(c)) {
            throw exception(RULE_CONFIRM_NOT_EXISTS);
        }
        return view(c, true);
    }

    private boolean visible(RuleConfirmDO c) {
        return RuleConfirmDO.LEVEL_BRAND.equals(c.getConfirmLevel()) || Objects.equals(c.getScopeStoreId(), currentStoreId());
    }

    // ==================== 导出（可打印 HTML） ====================

    /** 导出确认记录（confirmId 非空）或当前整张单（level 为 BRAND / STORE）为可打印的 HTML */
    public String exportHtml(Long confirmId, ConfigLevel level) {
        String title;
        String scope;
        String footer;
        List<String[]> rows = new ArrayList<>();
        ZoneId zone = storeZone(currentStoreId());
        if (confirmId != null) {
            ConfirmView c = getConfirm(confirmId);
            scope = RuleConfirmDO.LEVEL_STORE.equals(c.getConfirmLevel()) ? "门店：" + nz(c.getScopeStoreName()) : "品牌（全部门店默认）";
            title = "业务规则确认单（已确认）";
            footer = "确认人：" + nz(c.getConfirmerName()) + "　　确认时间：" + fmt(c.getConfirmedAtUtc(), zone)
                    + "　　规则 " + c.getRuleCount() + " 条，其中与平台默认不同 " + c.getCustomizedCount() + " 条"
                    + (c.getRemark() == null ? "" : "　　备注：" + esc(c.getRemark()))
                    + "<br>快照摘要：" + esc(c.getSheetDigest());
            for (RuleConfirmItemDO it : c.getItems()) {
                rows.add(new String[]{it.getCategory(), it.getDecisionRef(), it.getRuleName(), it.getConfigKey(),
                        it.getDefaultValue(), it.getBrandValue(), it.getStoreValue(), it.getEffectiveDisplay(),
                        sourceLabel(it.getSource()), it.getDescription()});
            }
        } else {
            boolean store = level == ConfigLevel.STORE;
            if (store && currentStoreId() == null) {
                throw exception(RULE_SHEET_STORE_REQUIRED);
            }
            title = "业务规则确认单（待确认）";
            scope = store ? "门店：" + nz(storeName(currentStoreId())) : "品牌（全部门店默认）";
            footer = "导出时间：" + fmt(LocalDateTime.now(ZoneOffset.UTC), zone) + "<br>负责人签字：________________　　日期：____________";
            for (Rule r : rules()) {
                String effective = store ? r.getEffectiveValue() : r.getBrandEffectiveValue();
                rows.add(new String[]{r.getCategory(), r.getDecisionRef(), r.getName(), r.getKey(), r.getDefaultValue(),
                        r.getBrandValue(), store ? r.getStoreValue() : null, display(r.getOptionLabels(), effective),
                        sourceLabel(store ? r.getSource() : r.getBrandEffectiveSource()), r.getDescription()});
            }
        }
        return render(title, scope, rows, footer);
    }

    static String render(String title, String scope, List<String[]> rows, String footer) {
        StringBuilder sb = new StringBuilder(16 * 1024);
        sb.append("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><title>").append(esc(title))
                .append("</title><style>body{font-family:'PingFang SC','Microsoft YaHei',sans-serif;font-size:12px;margin:24px}")
                .append("h1{font-size:18px;margin:0 0 4px}h2{font-size:14px;margin:16px 0 6px}")
                .append("table{border-collapse:collapse;width:100%}th,td{border:1px solid #999;padding:4px 6px;vertical-align:top}")
                .append("th{background:#f2f2f2}td.v{white-space:nowrap}.desc{color:#555}.foot{margin-top:16px;line-height:2}")
                .append("@media print{body{margin:8mm}h2{page-break-after:avoid}tr{page-break-inside:avoid}}</style></head><body>");
        sb.append("<h1>").append(esc(title)).append("</h1><div>").append(esc(scope)).append("</div>");
        String category = null;
        for (String[] r : rows) {
            if (!Objects.equals(category, r[0])) {
                if (category != null) {
                    sb.append("</tbody></table>");
                }
                category = r[0];
                sb.append("<h2>").append(esc(category)).append("</h2><table><thead><tr><th>条目</th><th>规则</th>")
                        .append("<th>平台默认</th><th>品牌值</th><th>门店值</th><th>生效值</th><th>来源</th><th>说明</th></tr></thead><tbody>");
            }
            sb.append("<tr><td>").append(esc(r[1])).append("</td><td>").append(esc(r[2])).append("<br><small>")
                    .append(esc(r[3])).append("</small></td><td class=\"v\">").append(esc(r[4])).append("</td><td class=\"v\">")
                    .append(esc(r[5])).append("</td><td class=\"v\">").append(esc(r[6])).append("</td><td><b>")
                    .append(esc(r[7])).append("</b></td><td class=\"v\">").append(esc(r[8])).append("</td><td class=\"desc\">")
                    .append(esc(r[9])).append("</td></tr>");
        }
        if (category != null) {
            sb.append("</tbody></table>");
        }
        // footer 由本类拼装：动态部分已转义（见 nz / fmt），只含 <br>
        sb.append("<div class=\"foot\">").append(footer).append("</div></body></html>");
        return sb.toString();
    }

    // ==================== 内部 ====================

    /** 摘要：每条规则的 键=生效值@来源（按确认单顺序），SHA-256 */
    static String digest(List<Rule> rules, ConfigLevel level) {
        StringBuilder sb = new StringBuilder();
        for (Rule r : rules) {
            boolean store = level == ConfigLevel.STORE;
            sb.append(r.getKey()).append('=').append(store ? r.getEffectiveValue() : r.getBrandEffectiveValue())
                    .append('@').append(store ? r.getSource() : r.getBrandEffectiveSource()).append('\n');
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private ConfirmView view(RuleConfirmDO c, boolean withItems) {
        if (c == null) {
            return null;
        }
        ConfirmView v = new ConfirmView();
        v.setId(c.getId());
        v.setConfirmLevel(c.getConfirmLevel());
        v.setScopeStoreId(c.getScopeStoreId());
        v.setScopeStoreName(c.getScopeStoreName());
        v.setConfirmerUserId(c.getConfirmerUserId());
        v.setConfirmerName(c.getConfirmerName());
        v.setConfirmedAtUtc(c.getConfirmedAtUtc());
        v.setRuleCount(c.getRuleCount());
        v.setCustomizedCount(c.getCustomizedCount());
        v.setSheetDigest(c.getSheetDigest());
        v.setRemark(c.getRemark());
        if (withItems) {
            v.setItems(ruleConfirmItemMapper.selectListByConfirmId(c.getId()));
        }
        return v;
    }

    private static Long currentStoreId() {
        return StoreContextHolder.isIgnore() ? null : StoreContextHolder.getStoreId();
    }

    private String storeName(Long storeId) {
        if (storeId == null) {
            return null;
        }
        StoreDO store = ruleSheetStoreMapper.selectById(storeId);
        return store == null ? null : store.getName();
    }

    private ZoneId storeZone(Long storeId) {
        if (storeId == null) {
            return ZoneOffset.UTC;
        }
        StoreDO store = ruleSheetStoreMapper.selectById(storeId);
        try {
            return store == null || StrUtil.isBlank(store.getTimezone()) ? ZoneOffset.UTC : ZoneId.of(store.getTimezone());
        } catch (RuntimeException e) {
            return ZoneOffset.UTC;
        }
    }

    static String display(Map<String, String> labels, String value) {
        if (value == null) {
            return null;
        }
        String label = labels == null ? null : labels.get(value);
        return label == null ? value : label + "（" + value + "）";
    }

    static String sourceLabel(String source) {
        if (source == null) {
            return null;
        }
        return switch (source) {
            case "STORE" -> "门店";
            case "BRAND" -> "品牌";
            default -> "平台默认";
        };
    }

    private static int firstRef(String ref) {
        if (StrUtil.isBlank(ref)) {
            return Integer.MAX_VALUE;
        }
        try {
            return Integer.parseInt(ref.split(",")[0].trim());
        } catch (NumberFormatException e) {
            return Integer.MAX_VALUE;
        }
    }

    private static String fmt(LocalDateTime utc, ZoneId zone) {
        if (utc == null) {
            return "";
        }
        return esc(utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).format(TIME) + (zone.equals(ZoneOffset.UTC) ? " UTC" : ""));
    }

    private static String nz(String s) {
        return esc(s == null ? "" : s);
    }

    static String esc(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '&' -> sb.append("&amp;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(ch);
            }
        }
        return sb.toString();
    }

}
