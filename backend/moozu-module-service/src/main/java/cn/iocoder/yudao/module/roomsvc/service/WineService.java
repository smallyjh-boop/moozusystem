package cn.iocoder.yudao.module.roomsvc.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberDO;
import cn.iocoder.yudao.module.member.service.BrandMemberService;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.WineDepositDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.WineLogDO;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.WineDepositMapper;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.WineLogMapper;
import cn.iocoder.yudao.module.roomsvc.framework.SvcConfigKeys;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.roomsvc.enums.SvcErrorCodes.*;

/**
 * 存取酒（门店级，存哪家店取哪家店）。寄存人按会员或手机号（全局账号，手机号不入本表）；
 * 取酒按剩余数量条件原子扣减（并发取酒不会取超）；每次变动写只追加的台账（审计）。
 * 过期：到期日（含当天）之后仍寄存中的，处理时转 EXPIRED（查询时也惰性收敛），过期后可延期或做过期处理（DISPOSED）。
 */
@Service
public class WineService {

    @Resource
    private WineDepositMapper wineDepositMapper;
    @Resource
    private WineLogMapper wineLogMapper;
    @Resource
    private SvcContext svcContext;
    @Resource
    private MoozuConfigService configService;
    @Resource
    private BrandMemberService brandMemberService;
    @Resource
    private TransactionTemplate transactionTemplate;

    @Data
    public static class WineView {
        private WineDepositDO wine;
        /** 寄存人脱敏手机号 */
        private String mobileMasked;
        private List<WineLogDO> logs = new ArrayList<>();
    }

    /** 存酒（幂等） */
    public WineView deposit(Long memberId, String countryCode, String mobile, String productName, String unit, int quantity,
                            LocalDate expireDate, String photoUrl, String remark, Long operator, String idempotencyKey) {
        WineDepositDO existing = wineDepositMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return view(existing, true);
        }
        Long accountId = null;
        if (memberId != null) {
            BrandMemberDO member = brandMemberService.validateMember(memberId);
            accountId = member.getAccountId();
        } else if (StrUtil.isNotBlank(mobile)) {
            accountId = svcContext.accountIdOf(countryCode, mobile);
            BrandMemberDO member = brandMemberService.findByMobile(countryCode == null ? "86" : countryCode, mobile);
            memberId = member != null ? member.getId() : null;
        } else {
            throw exception(WINE_OWNER_REQUIRED);
        }
        LocalDate today = svcContext.businessDate();
        LocalDate expire = expireDate != null ? expireDate : today.plusDays(configService.getInt(SvcConfigKeys.WINE_KEEP_DAYS));
        if (expire.isBefore(today)) {
            throw exception(WINE_EXPIRE_DATE_INVALID);
        }
        LocalDateTime now = svcContext.nowUtc();
        WineDepositDO w = new WineDepositDO();
        w.setDepositNo(SvcContext.newNo("W", today));
        w.setAccountId(accountId);
        w.setMemberId(memberId);
        w.setProductName(productName);
        w.setUnit(StrUtil.blankToDefault(unit, "瓶"));
        w.setQuantity(quantity);
        w.setRemaining(quantity);
        w.setExpireDate(expire);
        w.setPhotoUrl(photoUrl);
        w.setStatus(WineDepositDO.STORED);
        w.setBusinessDate(today);
        w.setDepositedAtUtc(now);
        w.setOperatorUserId(operator);
        w.setRemark(StrUtil.trimToNull(remark));
        w.setIdempotencyKey(idempotencyKey);
        try {
            transactionTemplate.executeWithoutResult(tx -> {
                wineDepositMapper.insert(w);
                writeLog(w.getId(), WineLogDO.DEPOSIT, quantity, quantity, null, today, now, operator,
                        "存入 " + productName + " " + quantity + w.getUnit() + "，到期日 " + expire, "deposit:" + idempotencyKey);
            });
        } catch (DuplicateKeyException e) {
            WineDepositDO winner = wineDepositMapper.selectByIdempotencyKey(idempotencyKey);
            if (winner != null) {
                return view(winner, true);
            }
            throw exception(WINE_IDEMPOTENCY_CONFLICT);
        }
        return view(wineDepositMapper.selectById(w.getId()), true);
    }

    /** 取酒（幂等）：剩余数量条件原子扣减，取完转 TAKEN；过期的不能取（先延期） */
    public WineView take(Long wineId, int quantity, Long sessionId, Long operator, String idempotencyKey) {
        WineLogDO done = wineLogMapper.selectByIdempotencyKey("take:" + idempotencyKey);
        if (done != null) {
            return view(validate(done.getWineId()), true);
        }
        WineDepositDO w = validate(wineId);
        LocalDate today = svcContext.businessDate();
        try {
            transactionTemplate.executeWithoutResult(tx -> {
                if (wineDepositMapper.take(wineId, quantity, today) != 1) {
                    WineDepositDO latest = wineDepositMapper.selectById(wineId);
                    throw exception(WINE_TAKE_FAILED, latest.getStatus(), latest.getRemaining(), latest.getExpireDate());
                }
                WineDepositDO after = wineDepositMapper.selectById(wineId);
                writeLog(wineId, WineLogDO.TAKE, quantity, after.getRemaining(), sessionId, today, svcContext.nowUtc(), operator,
                        "取出 " + quantity + w.getUnit() + "，剩余 " + after.getRemaining(), "take:" + idempotencyKey);
            });
        } catch (DuplicateKeyException e) {
            WineLogDO winner = wineLogMapper.selectByIdempotencyKey("take:" + idempotencyKey);
            if (winner != null) {
                return view(validate(winner.getWineId()), true);
            }
            throw exception(WINE_IDEMPOTENCY_CONFLICT);
        }
        return view(wineDepositMapper.selectById(wineId), true);
    }

    /** 延期（寄存中或已过期、仍有剩余） */
    public WineView extend(Long wineId, LocalDate newExpireDate, Long operator) {
        WineDepositDO w = validate(wineId);
        LocalDate today = svcContext.businessDate();
        if (newExpireDate.isBefore(today)) {
            throw exception(WINE_EXPIRE_DATE_INVALID);
        }
        transactionTemplate.executeWithoutResult(tx -> {
            if (wineDepositMapper.extend(wineId, newExpireDate) != 1) {
                throw exception(WINE_STATUS_INVALID, wineDepositMapper.selectById(wineId).getStatus(), "延期");
            }
            writeLog(wineId, WineLogDO.EXTEND, 0, w.getRemaining(), null, today, svcContext.nowUtc(), operator,
                    "到期日 " + w.getExpireDate() + " → " + newExpireDate, "extend:" + wineId + ":" + System.nanoTime());
        });
        return view(wineDepositMapper.selectById(wineId), true);
    }

    /** 过期处理：到期日已过仍寄存中的转 EXPIRED（每条写台账），返回本次转过期的条数 */
    public int processExpired() {
        LocalDate today = svcContext.businessDate();
        int n = 0;
        for (WineDepositDO w : wineDepositMapper.selectExpiredStored(today)) {
            Integer changed = transactionTemplate.execute(tx -> {
                if (wineDepositMapper.expire(w.getId(), today) != 1) {
                    return 0;
                }
                writeLog(w.getId(), WineLogDO.EXPIRE, 0, w.getRemaining(), null, today, svcContext.nowUtc(), null,
                        "到期日 " + w.getExpireDate() + " 已过，剩余 " + w.getRemaining() + w.getUnit() + " 转为过期",
                        "expire:" + w.getId() + ":" + w.getExpireDate());
                return 1;
            });
            n += changed == null ? 0 : changed;
        }
        return n;
    }

    /** 过期酒处理（报损 / 门店自用等，原因写台账）：EXPIRED → DISPOSED */
    public WineView dispose(Long wineId, String reason, Long operator) {
        WineDepositDO w = validate(wineId);
        transactionTemplate.executeWithoutResult(tx -> {
            if (wineDepositMapper.dispose(wineId) != 1) {
                throw exception(WINE_STATUS_INVALID, wineDepositMapper.selectById(wineId).getStatus(), "做过期处理");
            }
            writeLog(wineId, WineLogDO.DISPOSE, w.getRemaining(), w.getRemaining(), null, svcContext.businessDate(),
                    svcContext.nowUtc(), operator, "过期处理：" + StrUtil.blankToDefault(reason, "未填原因"), "dispose:" + wineId);
        });
        return view(wineDepositMapper.selectById(wineId), true);
    }

    // ==================== 查询 ====================

    /** 按寄存人（会员 / 手机号）或状态查本店存酒（先收敛过期） */
    public List<WineView> search(Long memberId, String countryCode, String mobile, String status) {
        processExpired();
        Long accountId = null;
        if (StrUtil.isNotBlank(mobile)) {
            accountId = svcContext.findAccountId(countryCode, mobile);
            if (accountId == null) {
                return List.of();
            }
        }
        return wineDepositMapper.selectListByFilter(accountId, memberId, StrUtil.blankToDefault(status, null)).stream()
                .map(w -> view(w, false)).toList();
    }

    public WineView get(Long wineId) {
        return view(validate(wineId), true);
    }

    /** 门店台账：某营业日的全部变动 */
    public List<WineLogDO> ledger(LocalDate businessDate) {
        return wineLogMapper.selectListByBusinessDate(businessDate);
    }

    private WineView view(WineDepositDO w, boolean withLogs) {
        WineView v = new WineView();
        v.setWine(w);
        v.setMobileMasked(svcContext.maskedMobile(w.getAccountId()));
        if (withLogs) {
            v.setLogs(wineLogMapper.selectListByWineId(w.getId()));
        }
        return v;
    }

    private WineDepositDO validate(Long wineId) {
        WineDepositDO w = wineDepositMapper.selectById(wineId);
        if (w == null) {
            throw exception(WINE_NOT_EXISTS);
        }
        return w;
    }

    private void writeLog(Long wineId, String action, int quantity, int remainingAfter, Long sessionId, LocalDate businessDate,
                          LocalDateTime now, Long operator, String detail, String idempotencyKey) {
        WineLogDO log = new WineLogDO();
        log.setWineId(wineId);
        log.setAction(action);
        log.setQuantity(quantity);
        log.setRemainingAfter(remainingAfter);
        log.setSessionId(sessionId);
        log.setBusinessDate(businessDate);
        log.setOccurredAtUtc(now);
        log.setOperatorUserId(operator);
        log.setDetail(StrUtil.maxLength(detail, 250));
        log.setIdempotencyKey(idempotencyKey);
        wineLogMapper.insert(log);
    }

}
