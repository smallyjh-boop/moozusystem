package cn.iocoder.yudao.module.marketing.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.marketing.dal.dataobject.MktSegmentDO;
import cn.iocoder.yudao.module.marketing.dal.mysql.MktSegmentMapper;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberDO;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberTagDO;
import cn.iocoder.yudao.module.member.dal.mysql.BrandMemberMapper;
import cn.iocoder.yudao.module.member.dal.mysql.BrandMemberTagMapper;
import cn.iocoder.yudao.module.member.service.MobileMasker;
import cn.iocoder.yudao.module.store.dal.dataobject.GlobalAccountDO;
import cn.iocoder.yudao.module.store.dal.mysql.GlobalAccountMapper;
import cn.iocoder.yudao.module.store.service.identity.GlobalAccountService;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.MonthDay;
import java.util.*;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.marketing.enums.MarketingErrorCodes.*;

/**
 * 人群圈选（品牌级）：按标签（任一）、等级、到店次数、最近到店、N 天未到店、生日月、累计消费、开卡门店，只含正常状态会员。
 * MVP 一次最多圈 {@value #MAX_TARGETS} 人（与会员标签筛选上限一致）；人群更大时改分页游标（见交接文档）。
 */
@Service
public class MktSegmentService {

    public static final int MAX_TARGETS = 5000;

    @Resource
    private MktSegmentMapper mktSegmentMapper;
    @Resource
    private BrandMemberMapper memberMapper;
    @Resource
    private BrandMemberTagMapper memberTagMapper;
    @Resource
    private GlobalAccountMapper globalAccountMapper;
    @Resource
    private GlobalAccountService globalAccountService;

    /** 圈选条件（全部可空，多个条件之间为"且"） */
    @Data
    public static class Conditions {
        /** 带任一标签 */
        private List<String> tags;
        /** 等级编码之一 */
        private List<String> levels;
        private Integer minVisits;
        private Integer maxVisits;
        /** 最近 N 天内到过店 */
        private Integer visitedWithinDays;
        /** 至少 N 天没到店（从没到过店的不算） */
        private Integer notVisitedDays;
        /** 生日月 1–12；0 表示当月 */
        private Integer birthdayMonth;
        private Long minSpend;
        private Long maxSpend;
        /** 开卡门店之一 */
        private List<Long> homeStoreIds;
    }

    @Data
    public static class Preview {
        private int count;
        private boolean truncated;
        /** 前 20 人（脱敏） */
        private List<Map<String, Object>> sample;
    }

    public MktSegmentDO save(Long id, String name, Conditions conditions) {
        if (StrUtil.isBlank(name) || name.length() > 64) {
            throw exception(SEGMENT_INVALID, "名称 1–64 字");
        }
        validate(conditions);
        MktSegmentDO row = new MktSegmentDO();
        row.setName(name.trim());
        row.setConditions(JsonUtils.toJsonString(conditions));
        if (id != null) {
            validateSegment(id);
            row.setId(id);
            mktSegmentMapper.updateById(row);
        } else {
            mktSegmentMapper.insert(row);
        }
        return mktSegmentMapper.selectById(row.getId());
    }

    public List<MktSegmentDO> list() {
        return mktSegmentMapper.selectList();
    }

    public MktSegmentDO validateSegment(Long id) {
        MktSegmentDO s = id == null ? null : mktSegmentMapper.selectById(id);
        if (s == null) {
            throw exception(SEGMENT_NOT_EXISTS);
        }
        return s;
    }

    public Conditions conditions(MktSegmentDO segment) {
        return JsonUtils.parseObject(segment.getConditions(), Conditions.class);
    }

    public Preview preview(Conditions conditions, LocalDate today) {
        validate(conditions);
        List<BrandMemberDO> members = resolve(conditions, today, null);
        Preview p = new Preview();
        p.setCount(members.size());
        p.setTruncated(members.size() >= MAX_TARGETS);
        List<BrandMemberDO> head = members.subList(0, Math.min(20, members.size()));
        Map<Long, GlobalAccountDO> accounts = head.isEmpty() ? Map.of() : globalAccountMapper.selectList(
                        GlobalAccountDO::getId, head.stream().map(BrandMemberDO::getAccountId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(GlobalAccountDO::getId, a -> a));
        p.setSample(head.stream().map(m -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("memberId", m.getId());
            row.put("nickname", m.getNickname());
            GlobalAccountDO a = accounts.get(m.getAccountId());
            row.put("mobileMasked", a == null ? null : MobileMasker.mask(globalAccountService.decryptMobile(a)));
            row.put("levelCode", m.getLevelCode());
            row.put("visitCount", m.getVisitCount());
            row.put("lastVisitDate", m.getLastVisitDate());
            return row;
        }).toList());
        return p;
    }

    /**
     * 圈选：返回满足条件的正常状态会员（最多 {@value #MAX_TARGETS} 人，按编号升序）。
     *
     * @param extra 额外条件（生日、沉睡活动叠加的条件），可空
     */
    public List<BrandMemberDO> resolve(Conditions c, LocalDate today,
                                       java.util.function.Consumer<LambdaQueryWrapperX<BrandMemberDO>> extra) {
        Conditions cond = c == null ? new Conditions() : c;
        LambdaQueryWrapperX<BrandMemberDO> w = new LambdaQueryWrapperX<>();
        w.eq(BrandMemberDO::getStatus, BrandMemberDO.STATUS_NORMAL);
        if (cond.getTags() != null && !cond.getTags().isEmpty()) {
            Set<Long> ids = new LinkedHashSet<>();
            for (String tag : cond.getTags()) {
                memberTagMapper.selectListByTag(tag.trim()).stream().map(BrandMemberTagDO::getMemberId)
                        .limit(MAX_TARGETS).forEach(ids::add);
            }
            if (ids.isEmpty()) {
                return List.of();
            }
            w.in(BrandMemberDO::getId, ids);
        }
        if (cond.getLevels() != null && !cond.getLevels().isEmpty()) {
            w.in(BrandMemberDO::getLevelCode, cond.getLevels());
        }
        w.geIfPresent(BrandMemberDO::getVisitCount, cond.getMinVisits());
        w.leIfPresent(BrandMemberDO::getVisitCount, cond.getMaxVisits());
        if (cond.getVisitedWithinDays() != null) {
            w.ge(BrandMemberDO::getLastVisitDate, today.minusDays(cond.getVisitedWithinDays()));
        }
        if (cond.getNotVisitedDays() != null) {
            w.le(BrandMemberDO::getLastVisitDate, today.minusDays(cond.getNotVisitedDays()));
        }
        if (cond.getBirthdayMonth() != null) {
            w.eq(BrandMemberDO::getBirthdayMonth, cond.getBirthdayMonth() == 0 ? today.getMonthValue() : cond.getBirthdayMonth());
        }
        w.geIfPresent(BrandMemberDO::getTotalSpend, cond.getMinSpend());
        w.leIfPresent(BrandMemberDO::getTotalSpend, cond.getMaxSpend());
        if (cond.getHomeStoreIds() != null && !cond.getHomeStoreIds().isEmpty()) {
            w.in(BrandMemberDO::getHomeStoreId, cond.getHomeStoreIds());
        }
        if (extra != null) {
            extra.accept(w);
        }
        w.orderByAsc(BrandMemberDO::getId).last("LIMIT 5000");
        return memberMapper.selectList(w);
    }

    /** 生日在 [today, today + daysBefore] 内的会员（叠加到圈选条件上；2 月 29 日生日在平年按 2 月 28 日） */
    public static java.util.function.Consumer<LambdaQueryWrapperX<BrandMemberDO>> birthdayWithin(LocalDate today, int daysBefore) {
        Set<MonthDay> days = new LinkedHashSet<>();
        for (int i = 0; i <= daysBefore; i++) {
            LocalDate d = today.plusDays(i);
            days.add(MonthDay.from(d));
            if (d.getMonthValue() == 2 && d.getDayOfMonth() == 28 && !d.isLeapYear()) {
                days.add(MonthDay.of(2, 29));
            }
        }
        return w -> w.and(q -> {
            boolean first = true;
            for (MonthDay md : days) {
                if (!first) {
                    q.or();
                }
                q.nested(x -> x.eq(BrandMemberDO::getBirthdayMonth, md.getMonthValue())
                        .eq(BrandMemberDO::getBirthdayDay, md.getDayOfMonth()));
                first = false;
            }
        });
    }

    /** 到过店且最近到店营业日不晚于 today - days */
    public static java.util.function.Consumer<LambdaQueryWrapperX<BrandMemberDO>> dormantFor(LocalDate today, int days) {
        return w -> w.gt(BrandMemberDO::getVisitCount, 0).le(BrandMemberDO::getLastVisitDate, today.minusDays(days));
    }

    private static void validate(Conditions c) {
        if (c == null) {
            return;
        }
        if (c.getBirthdayMonth() != null && (c.getBirthdayMonth() < 0 || c.getBirthdayMonth() > 12)) {
            throw exception(SEGMENT_INVALID, "生日月 0–12（0 为当月）");
        }
        for (Integer d : Arrays.asList(c.getVisitedWithinDays(), c.getNotVisitedDays(), c.getMinVisits(), c.getMaxVisits())) {
            if (d != null && (d < 0 || d > 3650)) {
                throw exception(SEGMENT_INVALID, "天数 / 次数 0–3650");
            }
        }
        if ((c.getMinSpend() != null && c.getMinSpend() < 0) || (c.getMaxSpend() != null && c.getMaxSpend() < 0)) {
            throw exception(SEGMENT_INVALID, "消费额不能为负");
        }
    }

}
