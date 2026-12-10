package cn.iocoder.yudao.module.member.service.imports;

import cn.hutool.core.util.StrUtil;
import cn.hutool.crypto.digest.DigestUtil;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.member.api.MemberOpeningBalanceWriter;
import cn.iocoder.yudao.module.member.dal.dataobject.*;
import cn.iocoder.yudao.module.member.dal.mysql.*;
import cn.iocoder.yudao.module.member.enums.MemberSource;
import cn.iocoder.yudao.module.member.service.BrandMemberCardService;
import cn.iocoder.yudao.module.member.service.BrandMemberPointsService;
import cn.iocoder.yudao.module.member.service.MobileMasker;
import cn.iocoder.yudao.module.member.service.imports.MemberImportCsv.Column;
import cn.iocoder.yudao.module.store.dal.dataobject.AccountLinkDO;
import cn.iocoder.yudao.module.store.dal.dataobject.GlobalAccountDO;
import cn.iocoder.yudao.module.store.dal.mysql.GlobalAccountMapper;
import cn.iocoder.yudao.module.store.service.identity.GlobalAccountService;
import cn.iocoder.yudao.module.store.service.identity.MobileCrypto;
import jakarta.annotation.Resource;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.*;
import java.util.regex.Pattern;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.member.enums.MemberBenefitErrorCodes.*;

/**
 * 老系统会员导入（品牌级）：
 * <ol>
 *     <li>预检：解析 CSV，逐行校验格式（手机号、金额小数位、等级、卡种、日期）、文件内重复（按手机号盲索引，保留第一行）、
 *     本品牌已存在（跳过）；建批次与导入行（手机号只存密文 + 盲索引 + 脱敏值），返回报告。不写任何会员数据</li>
 *     <li>确认：PRECHECKED → IMPORTING（记确认人、时间）</li>
 *     <li>导入：每次最多处理 N 行；每行一个事务（认领行 → 建档 → 等级 → 储值期初流水 → 次卡 → 积分 → 标记完成并清除密文），
 *     幂等键都由"批次 + 行号"派生，任何一步失败该行整体回滚并标 FAILED；中断后再次调用从剩余的 VALID 行继续（断点续传），
 *     FAILED 行可重置后重试；全部处理完批次 DONE 并清除所有手机号密文</li>
 * </ol>
 * 导入的会员来源 MIGRATION、开卡门店为批次目标门店。
 */
@Slf4j
@Service
public class BrandMemberImportService {

    public static final int MAX_ROWS = 20_000;
    private static final Pattern CN_MOBILE = Pattern.compile("^1\\d{10}$");

    @Resource
    private BrandMemberImportBatchMapper importBatchMapper;
    @Resource
    private BrandMemberImportRowMapper importRowMapper;
    @Resource
    private BrandMemberMapper memberMapper;
    @Resource
    private BrandMemberLevelMapper levelMapper;
    @Resource
    private GlobalAccountMapper globalAccountMapper;
    @Resource
    private GlobalAccountService globalAccountService;
    @Resource
    private MobileCrypto mobileCrypto;
    @Resource
    private BrandMemberCardService brandMemberCardService;
    @Resource
    private BrandMemberPointsService brandMemberPointsService;
    @Resource
    private ObjectProvider<MemberOpeningBalanceWriter> openingBalanceWriterProvider;
    @Resource
    private TransactionTemplate transactionTemplate;

    @Data
    public static class Report {
        private BrandMemberImportBatchDO batch;
        /** 未通过的行（格式错误、重复、已存在、失败），最多 500 行，手机号脱敏 */
        private List<BrandMemberImportRowDO> problems;
        private List<String> unknownHeaders;
    }

    // ==================== 预检 ====================

    public Report precheck(String fileName, byte[] content, Long targetStoreId, String currency, ZoneId storeZone,
                           Long operatorUserId, LocalDateTime nowUtc) {
        MemberImportCsv.Parsed parsed;
        try {
            parsed = MemberImportCsv.parse(content, MAX_ROWS);
        } catch (MemberImportCsv.TooManyRowsException e) {
            throw exception(IMPORT_TOO_MANY_ROWS, e.max);
        } catch (IllegalArgumentException e) {
            throw exception(IMPORT_FILE_INVALID, e.getMessage());
        }
        Set<String> levels = new HashSet<>();
        levelMapper.selectListOrdered().forEach(l -> levels.add(l.getLevelCode()));
        Map<String, BrandMemberCardTypeDO> cardTypes = new HashMap<>();
        brandMemberCardService.listTypes().forEach(t -> cardTypes.put(t.getCode(), t));
        LocalDate today = LocalDate.ofInstant(nowUtc.toInstant(ZoneOffset.UTC), storeZone);

        BrandMemberImportBatchDO batch = new BrandMemberImportBatchDO();
        batch.setFileName(StrUtil.maxLength(StrUtil.blankToDefault(fileName, "import.csv"), 250));
        batch.setFileSha256(DigestUtil.sha256Hex(content));
        batch.setTargetStoreId(targetStoreId);
        batch.setCurrency(currency);
        batch.setStatus(BrandMemberImportBatchDO.PRECHECKED);
        batch.setOperatorUserId(operatorUserId);
        batch.setPrecheckedAtUtc(nowUtc);
        batch.setTotalRows(parsed.rows().size());
        importBatchMapper.insert(batch);

        Set<String> seen = new HashSet<>();
        int valid = 0, errors = 0, dups = 0, existing = 0;
        long principal = 0, bonus = 0;
        List<BrandMemberImportRowDO> rows = new ArrayList<>();
        for (MemberImportCsv.Row r : parsed.rows()) {
            BrandMemberImportRowDO row = new BrandMemberImportRowDO();
            row.setBatchId(batch.getId());
            row.setRowNo(r.rowNo());
            row.setSvPrincipal(0L);
            row.setSvBonus(0L);
            row.setPoints(0L);
            try {
                String cc = StrUtil.blankToDefault(r.get(Column.COUNTRY_CODE), "86").replace("+", "");
                String normalized;
                try {
                    normalized = MobileCrypto.normalize(cc, r.get(Column.MOBILE));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("手机号格式不正确");
                }
                String number = normalized.substring(normalized.indexOf('-') + 1);
                if ("86".equals(cc) && !CN_MOBILE.matcher(number).matches()) {
                    throw new IllegalArgumentException("中国大陆手机号应为 1 开头的 11 位数字");
                }
                row.setCountryCode(cc);
                row.setMobileMasked(MobileMasker.mask(normalized));
                row.setMobileBlind(mobileCrypto.blindIndex(normalized));
                String name = r.get(Column.NAME);
                if (name.length() > 64) {
                    throw new IllegalArgumentException("姓名超过 64 字");
                }
                row.setNickname(StrUtil.emptyToNull(name));
                String level = r.get(Column.LEVEL);
                if (!level.isEmpty() && !levels.contains(level)) {
                    throw new IllegalArgumentException("等级不存在：" + level);
                }
                row.setLevelCode(StrUtil.emptyToNull(level));
                row.setSvPrincipal(MemberImportCsv.amount(r.get(Column.SV_PRINCIPAL), currency));
                row.setSvBonus(MemberImportCsv.amount(r.get(Column.SV_BONUS), currency));
                row.setPoints(MemberImportCsv.nonNegativeLong(r.get(Column.POINTS), "积分"));
                String cardCode = r.get(Column.CARD_TYPE);
                Integer times = MemberImportCsv.positiveInt(r.get(Column.CARD_TIMES), "次卡剩余次数");
                LocalDate expire = MemberImportCsv.date(r.get(Column.CARD_EXPIRE));
                if (!cardCode.isEmpty()) {
                    BrandMemberCardTypeDO type = cardTypes.get(cardCode);
                    if (type == null) {
                        throw new IllegalArgumentException("次卡卡种不存在：" + cardCode);
                    }
                    if (brandMemberCardService.entries(type).size() != 1) {
                        throw new IllegalArgumentException("套餐卡（多个次数池）不支持导入：" + cardCode);
                    }
                    if (!type.getCurrency().equals(currency)) {
                        throw new IllegalArgumentException("卡种币种与门店币种不一致：" + cardCode);
                    }
                    if (times == null) {
                        throw new IllegalArgumentException("有次卡卡种时必须填剩余次数");
                    }
                    if (expire != null && !expire.isAfter(today)) {
                        throw new IllegalArgumentException("次卡已过期：" + expire);
                    }
                    row.setCardTypeCode(cardCode);
                    row.setCardTimes(times);
                    row.setCardExpireDate(expire);
                } else if (times != null || expire != null) {
                    throw new IllegalArgumentException("填了次卡次数 / 到期日但没有卡种");
                }
                if (!seen.add(row.getMobileBlind())) {
                    row.setStatus(BrandMemberImportRowDO.DUPLICATE);
                    row.setMessage("文件内手机号重复（保留第一行）");
                    dups++;
                } else if (existsInBrand(row.getMobileBlind())) {
                    row.setStatus(BrandMemberImportRowDO.EXISTING);
                    row.setMessage("本品牌已有该会员，跳过");
                    existing++;
                } else {
                    row.setStatus(BrandMemberImportRowDO.VALID);
                    row.setMobileCipher(mobileCrypto.encrypt(normalized));
                    principal = Math.addExact(principal, row.getSvPrincipal());
                    bonus = Math.addExact(bonus, row.getSvBonus());
                    valid++;
                }
            } catch (IllegalArgumentException | ArithmeticException e) {
                row.setStatus(BrandMemberImportRowDO.ERROR);
                row.setMessage(StrUtil.maxLength(e.getMessage(), 490));
                row.setMobileCipher(null);
                errors++;
            }
            rows.add(row);
            if (rows.size() >= 500) {
                importRowMapper.insertBatch(rows);
                rows.clear();
            }
        }
        if (!rows.isEmpty()) {
            importRowMapper.insertBatch(rows);
        }
        BrandMemberImportBatchDO counts = new BrandMemberImportBatchDO();
        counts.setId(batch.getId());
        counts.setValidRows(valid);
        counts.setErrorRows(errors);
        counts.setDuplicateRows(dups);
        counts.setExistingRows(existing);
        counts.setImportedRows(0);
        counts.setFailedRows(0);
        counts.setTotalPrincipal(principal);
        counts.setTotalBonus(bonus);
        importBatchMapper.updateById(counts);
        Report report = report(batch.getId());
        report.setUnknownHeaders(parsed.unknownHeaders());
        return report;
    }

    // ==================== 确认 / 导入 ====================

    public BrandMemberImportBatchDO confirm(Long batchId, Long operatorUserId, LocalDateTime nowUtc) {
        BrandMemberImportBatchDO batch = validateBatch(batchId);
        if (BrandMemberImportBatchDO.IMPORTING.equals(batch.getStatus())) {
            return batch; // 重复确认
        }
        if (importBatchMapper.updateStatusIf(batchId, BrandMemberImportBatchDO.PRECHECKED, BrandMemberImportBatchDO.IMPORTING) != 1) {
            throw exception(IMPORT_BATCH_STATUS, batch.getStatus());
        }
        BrandMemberImportBatchDO update = new BrandMemberImportBatchDO();
        update.setId(batchId);
        update.setConfirmedBy(operatorUserId);
        update.setConfirmedAtUtc(nowUtc);
        importBatchMapper.updateById(update);
        return importBatchMapper.selectById(batchId);
    }

    /**
     * 导入（断点续传）：最多处理 maxRows 个 VALID 行；返回批次最新状态。必须在目标门店上下文中调用（储值期初流水按门店币种）。
     */
    public BrandMemberImportBatchDO run(Long batchId, int maxRows, Long currentStoreId, LocalDateTime nowUtc) {
        BrandMemberImportBatchDO batch = validateBatch(batchId);
        if (!BrandMemberImportBatchDO.IMPORTING.equals(batch.getStatus())) {
            throw exception(IMPORT_BATCH_STATUS, batch.getStatus());
        }
        if (!Objects.equals(batch.getTargetStoreId(), currentStoreId)) {
            throw exception(IMPORT_STORE_MISMATCH);
        }
        int budget = Math.max(1, Math.min(maxRows, 2000));
        String lastError = null;
        while (budget > 0) {
            List<BrandMemberImportRowDO> rows = importRowMapper.selectListByStatus(batchId, BrandMemberImportRowDO.VALID);
            if (rows.isEmpty()) {
                break;
            }
            for (BrandMemberImportRowDO row : rows) {
                if (budget-- <= 0) {
                    break;
                }
                try {
                    importRow(batch, row, nowUtc);
                } catch (RuntimeException e) {
                    lastError = "第 " + row.getRowNo() + " 行：" + StrUtil.maxLength(e.getMessage(), 200);
                    log.warn("[run][导入批次 {} 第 {} 行失败]", batchId, row.getRowNo(), e);
                    importRowMapper.markFailed(row.getId(), StrUtil.maxLength(e.getMessage(), 490));
                }
            }
        }
        return refreshCounts(batchId, lastError, nowUtc);
    }

    /** FAILED 行重置为 VALID，可再次 run */
    public BrandMemberImportBatchDO retryFailed(Long batchId) {
        BrandMemberImportBatchDO batch = validateBatch(batchId);
        if (!BrandMemberImportBatchDO.IMPORTING.equals(batch.getStatus())) {
            throw exception(IMPORT_BATCH_STATUS, batch.getStatus());
        }
        importRowMapper.resetFailed(batchId);
        return refreshCounts(batchId, null, null);
    }

    /** 作废预检批次（未确认前），清除手机号密文 */
    public BrandMemberImportBatchDO cancel(Long batchId) {
        BrandMemberImportBatchDO batch = validateBatch(batchId);
        if (importBatchMapper.updateStatusIf(batchId, BrandMemberImportBatchDO.PRECHECKED, BrandMemberImportBatchDO.CANCELLED) != 1) {
            throw exception(IMPORT_BATCH_STATUS, batch.getStatus());
        }
        importRowMapper.purgeCipher(batchId);
        return importBatchMapper.selectById(batchId);
    }

    public Report report(Long batchId) {
        Report report = new Report();
        report.setBatch(validateBatch(batchId));
        report.setProblems(importRowMapper.selectListByBatch(batchId, List.of(BrandMemberImportRowDO.ERROR,
                BrandMemberImportRowDO.DUPLICATE, BrandMemberImportRowDO.EXISTING, BrandMemberImportRowDO.FAILED)));
        report.getProblems().forEach(r -> r.setMobileCipher(null));
        return report;
    }

    public List<BrandMemberImportRowDO> rows(Long batchId, String status) {
        validateBatch(batchId);
        List<BrandMemberImportRowDO> rows = importRowMapper.selectListByBatch(batchId,
                StrUtil.isBlank(status) ? null : List.of(status));
        rows.forEach(r -> {
            r.setMobileCipher(null);
            r.setMobileBlind(null);
        });
        return rows;
    }

    public List<BrandMemberImportBatchDO> list() {
        return importBatchMapper.selectRecent();
    }

    // ==================== 内部 ====================

    private void importRow(BrandMemberImportBatchDO batch, BrandMemberImportRowDO row, LocalDateTime nowUtc) {
        String normalized = mobileCrypto.decrypt(row.getMobileCipher());
        String cc = normalized.substring(0, normalized.indexOf('-'));
        String number = normalized.substring(normalized.indexOf('-') + 1);
        // 全局账号在事务外查找或创建（它自己处理并发注册；放在事务内撞唯一键会让 PostgreSQL 整个事务作废）
        GlobalAccountDO account = globalAccountService.findOrCreateByMobile(cc, number);
        String keyPrefix = "import:" + batch.getId() + ":" + row.getRowNo();
        Long memberId = transactionTemplate.execute(status -> {
            if (importRowMapper.claim(row.getId()) != 1) {
                return null; // 已被并发的续传请求处理
            }
            BrandMemberDO exists = memberMapper.selectByAccountId(account.getId());
            if (exists != null) {
                importRowMapper.markDone(row.getId(), BrandMemberImportRowDO.EXISTING, exists.getId(), nowUtc,
                        "导入时本品牌已有该会员，未改动");
                return exists.getId();
            }
            BrandMemberDO member = new BrandMemberDO();
            member.setAccountId(account.getId());
            member.setNickname(row.getNickname());
            member.setGender(0);
            member.setLevelCode(row.getLevelCode());
            member.setSource(MemberSource.MIGRATION.name());
            member.setHomeStoreId(batch.getTargetStoreId());
            member.setStatus(BrandMemberDO.STATUS_NORMAL);
            member.setVisitCount(0);
            member.setTotalSpend(0L);
            memberMapper.insert(member);
            if (row.getSvPrincipal() > 0 || row.getSvBonus() > 0) {
                MemberOpeningBalanceWriter writer = openingBalanceWriterProvider.getIfAvailable();
                if (writer == null) {
                    throw new IllegalStateException("未部署储值账本，不能导入储值余额");
                }
                writer.writeOpeningInTransaction(member.getId(), row.getSvPrincipal(), row.getSvBonus(), keyPrefix + ":sv");
            }
            if (row.getCardTypeCode() != null) {
                BrandMemberCardTypeDO type = brandMemberCardService.getTypeByCode(row.getCardTypeCode());
                if (type == null) {
                    throw new IllegalStateException("次卡卡种已被删除：" + row.getCardTypeCode());
                }
                LocalDateTime expires = row.getCardExpireDate() != null
                        ? row.getCardExpireDate().plusDays(1).atStartOfDay()
                        : nowUtc.plusDays(type.getValidDays());
                brandMemberCardService.createCardInTransaction(member.getId(), type, BrandMemberCardDO.SOURCE_IMPORT,
                        batch.getTargetStoreId(), 0, null, null, expires, row.getCardTimes(), keyPrefix + ":card", nowUtc);
            }
            if (row.getPoints() > 0) {
                brandMemberPointsService.earnInTransaction(member.getId(), row.getPoints(), BrandMemberPointsLedgerDO.IMPORT,
                        "IMPORT", batch.getId(), batch.getTargetStoreId(), null, null, "老系统导入第 " + row.getRowNo() + " 行",
                        brandMemberPointsService.expiresOn(nowUtc.toLocalDate()), keyPrefix + ":points", nowUtc);
            }
            importRowMapper.markDone(row.getId(), BrandMemberImportRowDO.IMPORTED, member.getId(), nowUtc, null);
            return member.getId();
        });
        if (memberId != null) {
            globalAccountService.linkIdentity(account.getId(), TenantContextHolder.getRequiredTenantId(),
                    AccountLinkDO.USER_TYPE_MEMBER, memberId);
        }
    }

    private BrandMemberImportBatchDO refreshCounts(Long batchId, String lastError, LocalDateTime nowUtc) {
        BrandMemberImportBatchDO update = new BrandMemberImportBatchDO();
        update.setId(batchId);
        update.setImportedRows(Math.toIntExact(importRowMapper.countByStatus(batchId, BrandMemberImportRowDO.IMPORTED)));
        update.setFailedRows(Math.toIntExact(importRowMapper.countByStatus(batchId, BrandMemberImportRowDO.FAILED)));
        update.setExistingRows(Math.toIntExact(importRowMapper.countByStatus(batchId, BrandMemberImportRowDO.EXISTING)));
        if (lastError != null) {
            update.setLastError(lastError);
        }
        importBatchMapper.updateById(update);
        if (nowUtc != null && importRowMapper.countByStatus(batchId, BrandMemberImportRowDO.VALID) == 0
                && update.getFailedRows() == 0
                && importBatchMapper.updateStatusIf(batchId, BrandMemberImportBatchDO.IMPORTING, BrandMemberImportBatchDO.DONE) == 1) {
            BrandMemberImportBatchDO done = new BrandMemberImportBatchDO();
            done.setId(batchId);
            done.setFinishedAtUtc(nowUtc);
            importBatchMapper.updateById(done);
            importRowMapper.purgeCipher(batchId);
        }
        return importBatchMapper.selectById(batchId);
    }

    private boolean existsInBrand(String blindIndex) {
        GlobalAccountDO account = globalAccountMapper.selectByBlindIndex(blindIndex);
        return account != null && memberMapper.selectByAccountId(account.getId()) != null;
    }

    private BrandMemberImportBatchDO validateBatch(Long id) {
        BrandMemberImportBatchDO batch = id == null ? null : importBatchMapper.selectById(id);
        if (batch == null) {
            throw exception(IMPORT_BATCH_NOT_EXISTS);
        }
        return batch;
    }

}
