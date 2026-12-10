package cn.iocoder.yudao.module.member.service;

import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberDO;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberLevelDO;
import cn.iocoder.yudao.module.member.dal.mysql.BrandMemberLevelMapper;
import cn.iocoder.yudao.module.member.dal.mysql.BrandMemberMapper;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.member.enums.MemberErrorCodes.MEMBER_LEVEL_INVALID;

/**
 * 会员等级表（品牌级）：名称、门槛（累计消费）、折扣万分比。
 * <ul>
 *     <li>折扣不在这里直接算：计价统一走规则引擎，规则里的 discountBps 表达式按 isMember / memberLevel 取值；
 *     {@link #discountExpression()} 按等级表生成该表达式，发布规则时使用（规则才是计价的唯一依据，可回放）</li>
 *     <li>自动升级：结账累计消费达到更高等级门槛时升级，只升不降；手工调整走会员资料修改</li>
 * </ul>
 */
@Service
public class BrandMemberLevelService {

    /** 等级编码会嵌进 CEL 字符串字面量，只允许大写字母、数字、下划线 */
    static final Pattern LEVEL_CODE = Pattern.compile("^[A-Z][A-Z0-9_]{0,31}$");
    static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");

    @Resource
    private BrandMemberLevelMapper levelMapper;
    @Resource
    private BrandMemberMapper memberMapper;

    @Data
    public static class SaveReq {
        private String levelCode;
        private String name;
        private Integer levelRank;
        private Long thresholdSpend;
        private String currency;
        private Integer discountBps;
        private Integer status;
    }

    public List<BrandMemberLevelDO> list() {
        return levelMapper.selectListOrdered();
    }

    /** 新增或按编码更新（编码不可改） */
    public BrandMemberLevelDO save(SaveReq req) {
        validate(req);
        BrandMemberLevelDO existing = levelMapper.selectByCode(req.getLevelCode());
        BrandMemberLevelDO level = existing != null ? existing : new BrandMemberLevelDO();
        level.setLevelCode(req.getLevelCode());
        level.setName(req.getName().trim());
        level.setLevelRank(req.getLevelRank());
        level.setThresholdSpend(req.getThresholdSpend());
        level.setCurrency(req.getCurrency());
        level.setDiscountBps(req.getDiscountBps());
        level.setStatus(req.getStatus() == null ? 0 : req.getStatus());
        if (existing != null) {
            levelMapper.updateById(level);
            return level;
        }
        try {
            levelMapper.insert(level);
            return level;
        } catch (DuplicateKeyException e) {
            throw exception(MEMBER_LEVEL_INVALID, "等级编码已存在：" + req.getLevelCode());
        }
    }

    /**
     * 按等级表生成规则表达式 discountBps：非会员 10000；会员按等级取折扣；未定级 / 停用等级 10000。
     * 例：{@code !isMember ? 10000 : (memberLevel == 'GOLD' ? 8800 : (memberLevel == 'SILVER' ? 9500 : 10000))}
     */
    public String discountExpression() {
        List<BrandMemberLevelDO> levels = levelMapper.selectListOrdered().stream()
                .filter(l -> l.getStatus() == 0 && l.getDiscountBps() != 10000).toList();
        return buildDiscountExpression(levels.stream()
                .collect(Collectors.toMap(BrandMemberLevelDO::getLevelCode, BrandMemberLevelDO::getDiscountBps,
                        (a, b) -> a, java.util.LinkedHashMap::new)));
    }

    static String buildDiscountExpression(Map<String, Integer> bpsByLevel) {
        String inner = "10000";
        List<Map.Entry<String, Integer>> entries = List.copyOf(bpsByLevel.entrySet());
        for (int i = entries.size() - 1; i >= 0; i--) {
            Map.Entry<String, Integer> e = entries.get(i);
            if (!LEVEL_CODE.matcher(e.getKey()).matches()) {
                throw new IllegalArgumentException("level code " + e.getKey());
            }
            inner = "(memberLevel == '" + e.getKey() + "' ? " + e.getValue() + " : " + inner + ")";
        }
        return "!isMember ? 10000 : " + inner;
    }

    /**
     * 自动升级（结账事务内调用，会员行已被锁）：取累计消费达到门槛的最高启用等级，高于当前等级才升级。
     * 门槛币种与会员累计消费币种不同的等级不参与。
     */
    public void autoUpgrade(BrandMemberDO member) {
        if (member.getSpendCurrency() == null) {
            return;
        }
        List<BrandMemberLevelDO> levels = levelMapper.selectListOrdered();
        int currentRank = levels.stream().filter(l -> Objects.equals(l.getLevelCode(), member.getLevelCode()))
                .mapToInt(BrandMemberLevelDO::getLevelRank).findFirst().orElse(Integer.MIN_VALUE);
        BrandMemberLevelDO target = null;
        for (BrandMemberLevelDO l : levels) {
            if (l.getStatus() == 0 && member.getSpendCurrency().equals(l.getCurrency())
                    && member.getTotalSpend() >= l.getThresholdSpend() && l.getLevelRank() > currentRank
                    && (target == null || l.getLevelRank() > target.getLevelRank())) {
                target = l;
            }
        }
        if (target != null) {
            memberMapper.updateLevel(member.getId(), target.getLevelCode());
        }
    }

    private static void validate(SaveReq req) {
        if (req.getLevelCode() == null || !LEVEL_CODE.matcher(req.getLevelCode()).matches()) {
            throw exception(MEMBER_LEVEL_INVALID, "等级编码只能是大写字母开头的大写字母、数字、下划线（≤32）");
        }
        if (req.getName() == null || req.getName().isBlank() || req.getName().length() > 64) {
            throw exception(MEMBER_LEVEL_INVALID, "名称必填且不超过 64 字");
        }
        if (req.getLevelRank() == null || req.getThresholdSpend() == null || req.getThresholdSpend() < 0) {
            throw exception(MEMBER_LEVEL_INVALID, "等级高低、门槛必填，门槛不能为负");
        }
        if (req.getCurrency() == null || !CURRENCY.matcher(req.getCurrency()).matches()) {
            throw exception(MEMBER_LEVEL_INVALID, "币种必须是 ISO 4217 三位大写字母");
        }
        if (req.getDiscountBps() == null || req.getDiscountBps() < 0 || req.getDiscountBps() > 10000) {
            throw exception(MEMBER_LEVEL_INVALID, "折扣万分比必须在 0–10000 之间（10000 不打折）");
        }
        if (req.getStatus() != null && req.getStatus() != 0 && req.getStatus() != 1) {
            throw exception(MEMBER_LEVEL_INVALID, "状态只能是 0 启用 / 1 停用");
        }
    }

}
