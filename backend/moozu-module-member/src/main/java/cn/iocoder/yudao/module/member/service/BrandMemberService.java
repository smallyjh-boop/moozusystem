package cn.iocoder.yudao.module.member.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.member.controller.admin.vo.*;
import cn.iocoder.yudao.module.member.dal.dataobject.*;
import cn.iocoder.yudao.module.member.dal.mysql.*;
import cn.iocoder.yudao.module.member.enums.MemberSource;
import cn.iocoder.yudao.module.store.dal.dataobject.AccountLinkDO;
import cn.iocoder.yudao.module.store.dal.dataobject.GlobalAccountDO;
import cn.iocoder.yudao.module.store.dal.mysql.GlobalAccountMapper;
import cn.iocoder.yudao.module.store.service.identity.GlobalAccountService;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.MonthDay;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.member.enums.MemberErrorCodes.*;

/**
 * 品牌会员档案（品牌级）。
 * <ul>
 *     <li>同一手机号 = 同一平台全局账号；在每个品牌各有一份独立档案（品牌之间不互通），(tenant_id, account_id) 唯一</li>
 *     <li>手机号只存在全局账号的密文 + 盲索引里；本模块对外只给脱敏值，明文需 member:mobile:view 且写审计</li>
 *     <li>并发开卡：全局账号靠盲索引唯一键、会员档案靠 (tenant_id, account_id) 唯一键兜底，冲突后重读</li>
 * </ul>
 */
@Service
public class BrandMemberService {

    /** 标签：中英文、数字、下划线、短横线，1–32 字 */
    private static final Pattern TAG = Pattern.compile("^[\\p{IsHan}\\w\\-]{1,32}$");
    /** 按标签筛选时最多取多少会员（MVP；标签人群过大时改为联表分页） */
    static final int TAG_FILTER_LIMIT = 5000;

    @Resource
    private BrandMemberMapper memberMapper;
    @Resource
    private BrandMemberTagMapper tagMapper;
    @Resource
    private BrandMemberLevelMapper levelMapper;
    @Resource
    private BrandMemberStoreStatMapper storeStatMapper;
    @Resource
    private BrandMemberPiiAuditMapper auditMapper;
    @Resource
    private GlobalAccountService globalAccountService;
    @Resource
    private GlobalAccountMapper globalAccountMapper;

    @Data
    public static class OpenResult {
        private MemberRespVO member;
        /** true 新开卡；false 本品牌已有档案，返回已有的 */
        private boolean created;
    }

    // ==================== 开卡 / 查找 ====================

    /** 前台开卡（幂等：同一品牌同一手机号只有一份档案）。homeStoreId 为当前门店 */
    public OpenResult open(MemberOpenReqVO req, Long homeStoreId) {
        MemberSource source = parseSource(req.getSource());
        Integer gender = validateGender(req.getGender());
        MonthDay birthday = parseBirthday(req.getBirthday());
        GlobalAccountDO account = globalAccountService.findOrCreateByMobile(cc(req.getCountryCallingCode()), req.getMobile());
        BrandMemberDO existing = memberMapper.selectByAccountId(account.getId());
        OpenResult result = new OpenResult();
        if (existing != null) {
            result.setMember(toResp(existing, account, false));
            return result;
        }
        BrandMemberDO member = new BrandMemberDO();
        member.setAccountId(account.getId());
        member.setNickname(req.getNickname());
        member.setGender(gender == null ? 0 : gender);
        if (birthday != null) {
            member.setBirthdayMonth(birthday.getMonthValue());
            member.setBirthdayDay(birthday.getDayOfMonth());
        }
        member.setLevelCode(entryLevelCode());
        member.setSource(source.name());
        member.setHomeStoreId(homeStoreId);
        member.setStatus(BrandMemberDO.STATUS_NORMAL);
        member.setVisitCount(0);
        member.setTotalSpend(0L);
        try {
            memberMapper.insert(member);
            result.setCreated(true);
        } catch (DuplicateKeyException e) {
            // 并发开卡：另一个请求已建档，重读返回
            member = memberMapper.selectByAccountId(account.getId());
        }
        globalAccountService.linkIdentity(account.getId(), TenantContextHolder.getRequiredTenantId(),
                AccountLinkDO.USER_TYPE_MEMBER, member.getId());
        result.setMember(toResp(member, account, false));
        return result;
    }

    /** 前台按手机号查找（盲索引精确匹配）。全局账号存在但本品牌没有档案时也返回 null，不透露其他品牌的信息 */
    public BrandMemberDO findByMobile(String countryCallingCode, String mobile) {
        GlobalAccountDO account = globalAccountService.findByMobile(cc(countryCallingCode), mobile);
        return account == null ? null : memberMapper.selectByAccountId(account.getId());
    }

    /** 微信身份绑定（预留给小程序：登录时 openid → 全局账号 → 本品牌会员） */
    public void bindWechat(Long memberId, String appId, String openId, String unionId) {
        BrandMemberDO member = validateMember(memberId);
        globalAccountService.bindWechat(member.getAccountId(), appId, openId, unionId);
    }

    /** 按微信身份找本品牌会员（预留给小程序）；找不到返回 null */
    public BrandMemberDO findByWechat(String appId, String openId) {
        GlobalAccountDO account = globalAccountService.findByWechat(appId, openId);
        return account == null ? null : memberMapper.selectByAccountId(account.getId());
    }

    // ==================== 查询 ====================

    public BrandMemberDO getMember(Long id) {
        return memberMapper.selectById(id);
    }

    /** 批量取会员（查不到的不返回） */
    public List<BrandMemberDO> getMembers(Collection<Long> ids) {
        return ids.isEmpty() ? List.of() : memberMapper.selectByIds(ids);
    }

    public BrandMemberDO validateMember(Long id) {
        BrandMemberDO member = id == null ? null : memberMapper.selectById(id);
        if (member == null) {
            throw exception(MEMBER_NOT_EXISTS);
        }
        return member;
    }

    public PageResult<MemberRespVO> page(MemberPageReqVO req) {
        Long accountId = null;
        if (StrUtil.isNotBlank(req.getMobile())) {
            GlobalAccountDO account = globalAccountService.findByMobile(cc(req.getCountryCallingCode()), req.getMobile());
            if (account == null) {
                return PageResult.empty();
            }
            accountId = account.getId();
        }
        Set<Long> ids = null;
        if (StrUtil.isNotBlank(req.getTag())) {
            ids = tagMapper.selectListByTag(req.getTag().trim()).stream().map(BrandMemberTagDO::getMemberId)
                    .limit(TAG_FILTER_LIMIT).collect(Collectors.toCollection(LinkedHashSet::new));
            if (ids.isEmpty()) {
                return PageResult.empty();
            }
        }
        PageResult<BrandMemberDO> page = memberMapper.selectPage(req, accountId, ids,
                StrUtil.emptyToNull(req.getLevelCode()), req.getStatus(), escapeLike(StrUtil.trimToNull(req.getNickname())));
        return new PageResult<>(toRespList(page.getList()), page.getTotal());
    }

    /** LIKE 通配符转义：用户输入的 % _ \ 按普通字符匹配（PostgreSQL / H2 默认转义符都是反斜杠） */
    static String escapeLike(String s) {
        if (s == null) {
            return null;
        }
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    public MemberRespVO detail(Long id) {
        BrandMemberDO member = validateMember(id);
        GlobalAccountDO account = globalAccountMapper.selectById(member.getAccountId());
        return toResp(member, account, true);
    }

    /** 查看手机号明文：调用方已校验 member:mobile:view；必须填原因，写审计（只追加） */
    public String viewMobile(Long id, String reason, Long operatorUserId, String clientIp, Instant now) {
        if (StrUtil.isBlank(reason)) {
            throw exception(MEMBER_MOBILE_REASON_REQUIRED);
        }
        BrandMemberDO member = validateMember(id);
        GlobalAccountDO account = globalAccountMapper.selectById(member.getAccountId());
        BrandMemberPiiAuditDO audit = new BrandMemberPiiAuditDO();
        audit.setMemberId(id);
        audit.setAction(BrandMemberPiiAuditDO.ACTION_VIEW_MOBILE);
        audit.setOperatorUserId(operatorUserId);
        audit.setReason(StrUtil.maxLength(reason.trim(), 250));
        audit.setClientIp(StrUtil.maxLength(clientIp, 60));
        audit.setCreatedAtUtc(LocalDateTime.ofInstant(now, ZoneOffset.UTC));
        auditMapper.insert(audit);
        return globalAccountService.decryptMobile(account);
    }

    public List<BrandMemberPiiAuditDO> listAudits(Long memberId) {
        return auditMapper.selectListByMember(memberId);
    }

    // ==================== 修改 ====================

    public MemberRespVO update(MemberUpdateReqVO req) {
        BrandMemberDO member = validateMember(req.getId());
        BrandMemberDO update = new BrandMemberDO();
        update.setId(member.getId());
        update.setNickname(req.getNickname());
        update.setGender(validateGender(req.getGender()));
        if (req.getBirthday() != null) {
            MonthDay birthday = parseBirthday(req.getBirthday());
            // 清除生日走专门的更新（MyBatis Plus 默认不更新 null 字段）
            update.setBirthdayMonth(birthday == null ? null : birthday.getMonthValue());
            update.setBirthdayDay(birthday == null ? null : birthday.getDayOfMonth());
        }
        if (req.getStatus() != null) {
            if (req.getStatus() != BrandMemberDO.STATUS_NORMAL && req.getStatus() != BrandMemberDO.STATUS_DISABLED) {
                throw exception(MEMBER_STATUS_INVALID, req.getStatus());
            }
            update.setStatus(req.getStatus());
        }
        memberMapper.updateById(update);
        if (req.getBirthday() != null && req.getBirthday().isEmpty()) {
            memberMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<BrandMemberDO>()
                    .eq(BrandMemberDO::getId, member.getId())
                    .set(BrandMemberDO::getBirthdayMonth, null).set(BrandMemberDO::getBirthdayDay, null));
        }
        if (req.getLevelCode() != null) {
            String code = StrUtil.emptyToNull(req.getLevelCode().trim());
            if (code != null && levelMapper.selectByCode(code) == null) {
                throw exception(MEMBER_LEVEL_NOT_EXISTS, code);
            }
            memberMapper.updateLevel(member.getId(), code);
        }
        return detail(member.getId());
    }

    /** 打标签 / 去标签（幂等） */
    public List<String> updateTags(Long memberId, Collection<String> add, Collection<String> remove) {
        validateMember(memberId);
        Set<String> current = tagMapper.selectListByMember(memberId).stream().map(BrandMemberTagDO::getTag)
                .collect(Collectors.toSet());
        for (String raw : Optional.ofNullable(add).orElse(List.of())) {
            String tag = validateTag(raw);
            if (current.contains(tag)) {
                continue;
            }
            BrandMemberTagDO row = new BrandMemberTagDO();
            row.setMemberId(memberId);
            row.setTag(tag);
            try {
                tagMapper.insert(row);
            } catch (DuplicateKeyException ignored) {
                // 并发打同一标签，已存在即可
            }
            current.add(tag);
        }
        for (String raw : Optional.ofNullable(remove).orElse(List.of())) {
            String tag = raw == null ? "" : raw.trim();
            if (current.remove(tag)) {
                tagMapper.deleteTag(memberId, tag);
            }
        }
        return tagMapper.selectListByMember(memberId).stream().map(BrandMemberTagDO::getTag).toList();
    }

    /** 品牌内已用标签及人数 */
    public Map<String, Long> tagCounts() {
        return tagMapper.selectList().stream()
                .collect(Collectors.groupingBy(BrandMemberTagDO::getTag, TreeMap::new, Collectors.counting()));
    }

    // ==================== 内部 ====================

    /** 开卡即得的等级：门槛为 0 的启用等级中最高的一个；没有则为普通会员 */
    private String entryLevelCode() {
        return levelMapper.selectListOrdered().stream()
                .filter(l -> l.getStatus() == 0 && l.getThresholdSpend() == 0)
                .reduce((a, b) -> b).map(BrandMemberLevelDO::getLevelCode).orElse(null);
    }

    private List<MemberRespVO> toRespList(List<BrandMemberDO> members) {
        if (members.isEmpty()) {
            return List.of();
        }
        Map<Long, GlobalAccountDO> accounts = globalAccountMapper.selectList(GlobalAccountDO::getId,
                        members.stream().map(BrandMemberDO::getAccountId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(GlobalAccountDO::getId, a -> a));
        Map<Long, List<String>> tags = tagMapper.selectListByMembers(members.stream().map(BrandMemberDO::getId).toList())
                .stream().collect(Collectors.groupingBy(BrandMemberTagDO::getMemberId,
                        Collectors.mapping(BrandMemberTagDO::getTag, Collectors.toList())));
        Map<String, String> levelNames = levelNames();
        return members.stream().map(m -> {
            MemberRespVO vo = baseResp(m, accounts.get(m.getAccountId()), levelNames);
            vo.setTags(tags.getOrDefault(m.getId(), List.of()).stream().sorted().toList());
            return vo;
        }).toList();
    }

    private MemberRespVO toResp(BrandMemberDO member, GlobalAccountDO account, boolean withStats) {
        MemberRespVO vo = baseResp(member, account, levelNames());
        vo.setTags(tagMapper.selectListByMember(member.getId()).stream().map(BrandMemberTagDO::getTag).toList());
        if (withStats) {
            vo.setStoreStats(storeStatMapper.selectListByMember(member.getId()).stream().map(s -> {
                MemberRespVO.StoreStat st = new MemberRespVO.StoreStat();
                st.setStoreId(s.getVisitStoreId());
                st.setVisitCount(s.getVisitCount());
                st.setTotalSpend(s.getTotalSpend());
                st.setCurrency(s.getCurrency());
                st.setLastVisitDate(s.getLastVisitDate());
                return st;
            }).sorted(Comparator.comparing(MemberRespVO.StoreStat::getVisitCount).reversed()).toList());
        }
        return vo;
    }

    private MemberRespVO baseResp(BrandMemberDO m, GlobalAccountDO account, Map<String, String> levelNames) {
        MemberRespVO vo = new MemberRespVO();
        vo.setId(m.getId());
        if (account != null) {
            vo.setMobileMasked(MobileMasker.mask(globalAccountService.decryptMobile(account)));
            vo.setCountryCallingCode(account.getCountryCallingCode());
        }
        vo.setNickname(m.getNickname());
        vo.setGender(m.getGender());
        if (m.getBirthdayMonth() != null && m.getBirthdayDay() != null) {
            vo.setBirthday(String.format("%02d-%02d", m.getBirthdayMonth(), m.getBirthdayDay()));
        }
        vo.setLevelCode(m.getLevelCode());
        vo.setLevelName(m.getLevelCode() == null ? null : levelNames.get(m.getLevelCode()));
        vo.setSource(m.getSource());
        vo.setHomeStoreId(m.getHomeStoreId());
        vo.setStatus(m.getStatus());
        vo.setVisitCount(m.getVisitCount());
        vo.setTotalSpend(m.getTotalSpend());
        vo.setSpendCurrency(m.getSpendCurrency());
        vo.setLastVisitDate(m.getLastVisitDate());
        vo.setFavoriteStoreId(m.getFavoriteStoreId());
        vo.setCreateTime(m.getCreateTime());
        return vo;
    }

    private Map<String, String> levelNames() {
        return levelMapper.selectListOrdered().stream()
                .collect(Collectors.toMap(BrandMemberLevelDO::getLevelCode, BrandMemberLevelDO::getName, (a, b) -> a));
    }

    private static String cc(String countryCallingCode) {
        return StrUtil.blankToDefault(countryCallingCode, "86");
    }

    static MemberSource parseSource(String source) {
        if (StrUtil.isBlank(source)) {
            return MemberSource.FRONT_DESK;
        }
        try {
            return MemberSource.valueOf(source.trim());
        } catch (IllegalArgumentException e) {
            throw exception(MEMBER_SOURCE_INVALID, source);
        }
    }

    static Integer validateGender(Integer gender) {
        if (gender != null && (gender < 0 || gender > 2)) {
            throw exception(MEMBER_GENDER_INVALID, gender);
        }
        return gender;
    }

    /** MM-DD → MonthDay；空返回 null。02-29 合法 */
    static MonthDay parseBirthday(String birthday) {
        if (StrUtil.isBlank(birthday)) {
            return null;
        }
        try {
            return MonthDay.parse("--" + birthday.trim());
        } catch (DateTimeParseException e) {
            throw exception(MEMBER_BIRTHDAY_INVALID);
        }
    }

    static String validateTag(String raw) {
        String tag = raw == null ? "" : raw.trim();
        if (!TAG.matcher(tag).matches()) {
            throw exception(MEMBER_TAG_INVALID, raw);
        }
        return tag;
    }

}
