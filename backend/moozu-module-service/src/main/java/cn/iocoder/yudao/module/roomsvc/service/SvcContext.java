package cn.iocoder.yudao.module.roomsvc.service;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.store.dal.dataobject.GlobalAccountDO;
import cn.iocoder.yudao.module.store.dal.mysql.GlobalAccountMapper;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.identity.GlobalAccountService;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 包房服务用的当前时间、当前门店、营业日、手机号（全局账号）与令牌工具。
 * 时间与交易模块共用 TradeClock（调试时钟前拨同样生效）。
 */
@Component
public class SvcContext {

    private static final SecureRandom RANDOM = new SecureRandom();

    @Resource
    private TradeClock clock;
    @Resource
    private StoreMapper storeMapper;
    @Resource
    private GlobalAccountService globalAccountService;
    @Resource
    private GlobalAccountMapper globalAccountMapper;

    public Instant now() {
        return clock.now();
    }

    /** 截到毫秒，与 timestamp(3) 列一致 */
    public LocalDateTime nowUtc() {
        return BusinessDayUtils.utc(clock.now()).truncatedTo(ChronoUnit.MILLIS);
    }

    public StoreDO store() {
        return storeMapper.selectById(StoreContextHolder.getRequiredStoreId());
    }

    public Long storeId() {
        return StoreContextHolder.getRequiredStoreId();
    }

    public LocalDate businessDate() {
        return BusinessDayUtils.businessDate(store(), clock.now());
    }

    public static ZoneId zone(StoreDO store) {
        return ZoneId.of(store.getTimezone());
    }

    /** 门店当地时间 → UTC（截到毫秒） */
    public static LocalDateTime toUtc(StoreDO store, LocalDateTime local) {
        return local.atZone(zone(store)).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime().truncatedTo(ChronoUnit.MILLIS);
    }

    public static LocalDateTime toLocal(StoreDO store, LocalDateTime utc) {
        return utc == null ? null : utc.atZone(ZoneOffset.UTC).withZoneSameInstant(zone(store)).toLocalDateTime();
    }

    public static Instant toInstant(LocalDateTime utc) {
        return utc.toInstant(ZoneOffset.UTC);
    }

    // ==================== 手机号（只经全局账号，不入本模块表） ====================

    /** 按手机号找或建全局账号，返回编号 */
    public Long accountIdOf(String countryCallingCode, String mobile) {
        return globalAccountService.findOrCreateByMobile(countryCallingCode == null ? "86" : countryCallingCode, mobile).getId();
    }

    /** 按手机号查全局账号编号（不创建）；查不到返回 null */
    public Long findAccountId(String countryCallingCode, String mobile) {
        GlobalAccountDO account = globalAccountService.findByMobile(countryCallingCode == null ? "86" : countryCallingCode, mobile);
        return account == null ? null : account.getId();
    }

    /** 脱敏手机号（界面只显示脱敏值） */
    public String maskedMobile(Long accountId) {
        if (accountId == null) {
            return null;
        }
        GlobalAccountDO account = globalAccountMapper.selectById(accountId);
        if (account == null) {
            return null;
        }
        return mask(globalAccountService.decryptMobile(account));
    }

    static String mask(String normalized) {
        if (normalized == null) {
            return null;
        }
        int dash = normalized.indexOf('-');
        String cc = dash > 0 ? normalized.substring(0, dash) : "";
        String number = dash >= 0 ? normalized.substring(dash + 1) : normalized;
        String masked = number.length() >= 7 ? number.substring(0, 3) + "****" + number.substring(number.length() - 4)
                : number.length() >= 3 ? number.charAt(0) + "***" + number.substring(number.length() - 2) : "****";
        return cc.isEmpty() || "86".equals(cc) ? masked : "+" + cc + " " + masked;
    }

    // ==================== 令牌 ====================

    public static String newToken() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String sha256(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 门店内单号：前缀 + 本地日期 + 6 位随机数（撞唯一键时调用方重试） */
    public static String newNo(String prefix, LocalDate date) {
        return prefix + date.toString().replace("-", "") + String.format("%06d", RANDOM.nextInt(1_000_000));
    }

}
