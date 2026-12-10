package cn.iocoder.yudao.module.pay.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.MerchantCredential;
import cn.iocoder.yudao.module.pay.dal.dataobject.MoozuPayMerchantDO;
import cn.iocoder.yudao.module.pay.dal.mysql.MoozuPayMerchantMapper;
import cn.iocoder.yudao.module.pay.framework.MoozuPayMethods;
import cn.iocoder.yudao.module.pay.framework.MoozuPaySecretCrypto;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import jakarta.annotation.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.*;

/**
 * 子商户配置（服务商模式，品牌级）：品牌默认（scope_store_id = 0）+ 门店专属覆盖，门店优先。
 * 密钥 AES-GCM 加密存（附加认证数据 = 租户|通道|子商户号），接口只返回末 4 位；每次修改写审计（不含明文）。
 */
@Service
public class MoozuPayMerchantService {

    @Resource
    private MoozuPayMerchantMapper moozuPayMerchantMapper;
    @Resource
    private MoozuPaySecretCrypto moozuPaySecretCrypto;
    @Resource
    private StoreMapper storeMapper;
    @Resource
    private MoozuPayAuditService moozuPayAuditService;
    @Resource
    private MoozuPayStoreContext moozuPayStoreContext;
    @Resource
    private TransactionTemplate transactionTemplate;

    /** 界面视图（不含密钥） */
    public record MerchantView(Long id, String channel, Long scopeStoreId, String subMchId, String subAppId,
                               boolean hasSecret, String secretHint, Integer status, String remark) {
    }

    /**
     * 保存（新增或覆盖同一通道同一范围的配置）。secret 为空表示保留原密钥（子商户号变化时必须重新提供）。
     */
    public MerchantView save(String channel, Long scopeStoreId, String subMchId, String subAppId, String secret,
                             Integer status, String remark) {
        if (!MoozuPayMethods.MERCHANT_CHANNELS.contains(channel)) {
            throw exception(MERCHANT_CHANNEL_INVALID, channel);
        }
        long scope = scopeStoreId == null ? 0L : scopeStoreId;
        if (scope != 0 && storeMapper.selectById(scope) == null) {
            throw exception(MERCHANT_STORE_INVALID);
        }
        MoozuPayMerchantDO old = moozuPayMerchantMapper.selectByScope(channel, scope);
        MoozuPayMerchantDO m = new MoozuPayMerchantDO();
        m.setChannel(channel);
        m.setScopeStoreId(scope);
        m.setSubMchId(subMchId);
        m.setSubAppId(subAppId);
        m.setStatus(status == null ? 0 : status);
        m.setRemark(remark);
        if (StrUtil.isNotBlank(secret)) {
            m.setSecretCipher(moozuPaySecretCrypto.encrypt(secret, aad(channel, subMchId)));
            m.setSecretHint(secret.trim().startsWith("{") ? "JSON(" + (cn.iocoder.yudao.module.pay.channel.wechat.WechatPayV3Config
                    .isReal(new MerchantCredential(channel, subMchId, subAppId, secret)) ? "REAL" : "MOCK") + ")"
                    : secret.length() <= 4 ? "****" : "****" + secret.substring(secret.length() - 4));
        } else if (old != null && Objects.equals(old.getSubMchId(), subMchId)) {
            m.setSecretCipher(old.getSecretCipher());
            m.setSecretHint(old.getSecretHint());
        }
        Map<String, Object> before = old == null ? null : auditView(old);
        try {
            transactionTemplate.executeWithoutResult(s -> {
                if (old == null) {
                    moozuPayMerchantMapper.insert(m);
                } else if (m.getSecretCipher() == null && old.getSecretCipher() != null) {
                    // 换了子商户号又没给新密钥：旧密文（绑定旧子商户号）不能沿用，updateById 又不会把列置空 → 删旧建新
                    moozuPayMerchantMapper.deleteById(old.getId());
                    moozuPayMerchantMapper.insert(m);
                } else {
                    m.setId(old.getId());
                    moozuPayMerchantMapper.updateById(m);
                }
                moozuPayAuditService.record(MoozuPayAuditService.MERCHANT_UPDATE, "MERCHANT", m.getId(), null,
                        StrUtil.isNotBlank(secret) ? "更新配置（含密钥）" : "更新配置", before, auditView(m),
                        moozuPayStoreContext.operatorId());
            });
        } catch (DuplicateKeyException e) {
            // 并发新增同一范围：以先到的为准，再覆盖一次
            return save(channel, scopeStoreId, subMchId, subAppId, secret, status, remark);
        }
        return view(m);
    }

    public List<MerchantView> list() {
        return moozuPayMerchantMapper.selectListOrdered().stream().map(this::view).toList();
    }

    /** 门店收款用的子商户（门店专属优先，其次品牌默认；停用视为没有） */
    public MerchantCredential resolve(String channel, Long storeId) {
        MoozuPayMerchantDO m = moozuPayMerchantMapper.selectByScope(channel, storeId);
        if (m == null || m.getStatus() != 0) {
            m = moozuPayMerchantMapper.selectByScope(channel, 0L);
        }
        if (m == null || m.getStatus() != 0) {
            throw exception(MERCHANT_NOT_CONFIGURED, MoozuPayMethods.displayName(channel));
        }
        return credential(m);
    }

    /** 按订单记录的子商户号取凭据（回调验签、查询、退款；配置后来改了也按下单时的子商户） */
    public MerchantCredential resolveBySubMch(String channel, Long storeId, String subMchId) {
        MerchantCredential current = null;
        try {
            current = resolve(channel, storeId);
        } catch (RuntimeException ignored) {
            // 当前没有可用配置时，仍可按历史子商户号找
        }
        if (current != null && current.subMchId().equals(subMchId)) {
            return current;
        }
        return moozuPayMerchantMapper.selectListOrdered().stream()
                .filter(x -> x.getChannel().equals(channel) && x.getSubMchId().equals(subMchId))
                .findFirst().map(this::credential)
                .orElseThrow(() -> exception(MERCHANT_NOT_CONFIGURED, MoozuPayMethods.displayName(channel)));
    }

    /** 本租户该通道全部启用的子商户凭据（真实微信回调密文定位订单用） */
    public List<MerchantCredential> credentials(String channel) {
        return moozuPayMerchantMapper.selectListOrdered().stream()
                .filter(x -> x.getChannel().equals(channel) && x.getSecretCipher() != null)
                .map(this::credential).toList();
    }

    private MerchantCredential credential(MoozuPayMerchantDO m) {
        String secret = m.getSecretCipher() == null ? null
                : moozuPaySecretCrypto.decrypt(m.getSecretCipher(), aad(m.getChannel(), m.getSubMchId()));
        return new MerchantCredential(m.getChannel(), m.getSubMchId(), m.getSubAppId(), secret);
    }

    private static String aad(String channel, String subMchId) {
        return TenantContextHolder.getRequiredTenantId() + "|" + channel + "|" + subMchId;
    }

    private MerchantView view(MoozuPayMerchantDO m) {
        return new MerchantView(m.getId(), m.getChannel(), m.getScopeStoreId(), m.getSubMchId(), m.getSubAppId(),
                m.getSecretCipher() != null, m.getSecretHint(), m.getStatus(), m.getRemark());
    }

    private static Map<String, Object> auditView(MoozuPayMerchantDO m) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("channel", m.getChannel());
        v.put("scopeStoreId", m.getScopeStoreId());
        v.put("subMchId", m.getSubMchId());
        v.put("subAppId", m.getSubAppId());
        v.put("secretHint", m.getSecretHint());
        v.put("status", m.getStatus());
        return v;
    }

}
