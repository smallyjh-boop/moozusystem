package cn.iocoder.yudao.module.app.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.app.dal.dataobject.MiniMessageDO;
import cn.iocoder.yudao.module.app.dal.dataobject.MiniRoomTokenDO;
import cn.iocoder.yudao.module.app.dal.dataobject.MiniSubscribeDO;
import cn.iocoder.yudao.module.app.dal.mysql.MiniMessageMapper;
import cn.iocoder.yudao.module.app.dal.mysql.MiniRoomTokenMapper;
import cn.iocoder.yudao.module.app.dal.mysql.MiniSubscribeMapper;
import cn.iocoder.yudao.module.app.framework.MiniAppProperties;
import cn.iocoder.yudao.module.app.wechat.WxMiniClient;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.WX_TEMPLATE_UNKNOWN;

/**
 * 订阅消息（最小接口，合并时与 N 的触达通道统一）：
 * <ul>
 *     <li>授权：前端 wx.requestSubscribeMessage 用户点"允许"后上报 → 该模板额度 +1（一次性订阅：一次授权发一条）</li>
 *     <li>发送：按业务键幂等（同一事件同一顾客只发一次）；无额度记 NO_QUOTA 不发；模拟通道只记录内容</li>
 *     <li>用途：CLOCK_EXTENSION_PENDING 加钟待确认、BILL_DUE 账单待付、RESERVATION_REMIND 预订提醒（预订由 L 调 {@link #send}）</li>
 * </ul>
 * 模板字段名（thing1 / amount2 …）取决于在小程序后台选用的模板，上线时按实际模板调整 data 的键。
 */
@Service
@Slf4j
public class MiniMessageService {

    public static final String CLOCK_EXTENSION_PENDING = "CLOCK_EXTENSION_PENDING";
    public static final String BILL_DUE = "BILL_DUE";
    public static final String RESERVATION_REMIND = "RESERVATION_REMIND";

    @Resource
    private MiniSubscribeMapper miniSubscribeMapper;
    @Resource
    private MiniMessageMapper miniMessageMapper;
    @Resource
    private MiniRoomTokenMapper miniRoomTokenMapper;
    @Resource
    private WxMiniClient miniWxClient;
    @Resource
    private MiniAppProperties miniAppProperties;
    @Resource
    private MiniTokenService miniTokenService;

    /** 模板用途 → 模板编号（前端 requestSubscribeMessage 用） */
    public Map<String, String> templates() {
        return miniAppProperties.getWechat().getTemplates();
    }

    /** 用户同意订阅：每个模板额度 +1 */
    public Map<String, Integer> accept(String openId, Collection<String> templateKeys) {
        Map<String, Integer> result = new LinkedHashMap<>();
        for (String key : new LinkedHashSet<>(templateKeys)) {
            if (!templates().containsKey(key)) {
                throw exception(WX_TEMPLATE_UNKNOWN, key);
            }
            MiniSubscribeDO row = miniSubscribeMapper.selectByOpenIdAndKey(openId, key);
            if (row == null) {
                row = new MiniSubscribeDO();
                row.setOpenId(openId);
                row.setTemplateKey(key);
                row.setQuota(0);
                try {
                    miniSubscribeMapper.insert(row);
                } catch (DuplicateKeyException e) {
                    row = miniSubscribeMapper.selectByOpenIdAndKey(openId, key);
                }
            }
            miniSubscribeMapper.increase(row.getId());
            result.put(key, miniSubscribeMapper.selectById(row.getId()).getQuota());
        }
        return result;
    }

    public int quota(String openId, String templateKey) {
        MiniSubscribeDO row = miniSubscribeMapper.selectByOpenIdAndKey(openId, templateKey);
        return row == null ? 0 : row.getQuota();
    }

    /** 发送一条（幂等：bizKey 已发过直接返回原记录） */
    public MiniMessageDO send(String openId, String templateKey, String page, Map<String, String> data, String bizKey) {
        String templateId = templates().get(templateKey);
        if (templateId == null) {
            throw exception(WX_TEMPLATE_UNKNOWN, templateKey);
        }
        MiniMessageDO existing = miniMessageMapper.selectByBizKey(bizKey);
        if (existing != null) {
            return existing;
        }
        MiniMessageDO msg = new MiniMessageDO();
        msg.setOpenId(openId);
        msg.setTemplateKey(templateKey);
        msg.setTemplateId(templateId);
        msg.setPage(page);
        msg.setDataJson(JsonUtils.toJsonString(data));
        msg.setChannel(miniWxClient.channel());
        msg.setBizKey(bizKey);
        msg.setSentAtUtc(miniTokenService.nowUtc());
        // 先占业务键（唯一索引），再扣额度、再发：并发重复触发只有一条能占到
        msg.setStatus(MiniMessageDO.NO_QUOTA);
        try {
            miniMessageMapper.insert(msg);
        } catch (DuplicateKeyException e) {
            return miniMessageMapper.selectByBizKey(bizKey);
        }
        MiniSubscribeDO row = miniSubscribeMapper.selectByOpenIdAndKey(openId, templateKey);
        if (row == null || miniSubscribeMapper.consume(row.getId()) != 1) {
            return msg;
        }
        MiniMessageDO update = new MiniMessageDO();
        update.setId(msg.getId());
        try {
            miniWxClient.sendSubscribeMessage(openId, templateId, page, data);
            update.setStatus(MiniMessageDO.SENT);
        } catch (RuntimeException e) {
            log.warn("[订阅消息] 发送失败 openid={} key={} biz={}", openId, templateKey, bizKey, e);
            update.setStatus(MiniMessageDO.FAILED);
            update.setError(StrUtil.maxLength(e.getMessage(), 250));
        }
        miniMessageMapper.updateById(update);
        msg.setStatus(update.getStatus());
        msg.setError(update.getError());
        return msg;
    }

    /** 某会话上扫过码、登录过微信的顾客 openid（会话令牌未吊销、未过期），去重。调用方在门店上下文 */
    public List<String> sessionOpenIds(Long sessionId) {
        LocalDateTime now = miniTokenService.nowUtc();
        Set<String> ids = new LinkedHashSet<>();
        for (MiniRoomTokenDO t : miniRoomTokenMapper.selectListBySession(sessionId)) {
            if (t.getOpenId() != null && !Integer.valueOf(1).equals(t.getRevoked()) && now.isBefore(t.getExpiresAtUtc())) {
                ids.add(t.getOpenId());
            }
        }
        return new ArrayList<>(ids);
    }

    /** 给会话上的顾客发同一模板（门店上下文内调用），返回发送记录 */
    public List<MiniMessageDO> sendToSession(Long sessionId, String templateKey, String page, Map<String, String> data,
                                             String bizPrefix) {
        List<MiniMessageDO> list = new ArrayList<>();
        for (String openId : sessionOpenIds(sessionId)) {
            list.add(send(openId, templateKey, page, data, bizPrefix + ":" + openId));
        }
        return list;
    }

    public List<MiniMessageDO> recent(String openId, String templateKey) {
        return miniMessageMapper.selectRecent(openId, templateKey);
    }

}
