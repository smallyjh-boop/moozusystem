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
import cn.iocoder.yudao.module.app.wechat.WxSubscribeTouchChannel;
import cn.iocoder.yudao.module.marketing.channel.TouchChannel;
import org.springframework.beans.factory.ObjectProvider;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.WX_TEMPLATE_UNKNOWN;

/**
 * 小程序订阅消息（Q3 起经营销模块的触达通道 {@link TouchChannel} 的 MINI_APP 通道发出；本服务只管额度与业务幂等）：
 * <ul>
 *     <li>授权：前端 wx.requestSubscribeMessage 用户点"允许"后上报 → 该模板额度 +1（一次性订阅：一次授权发一条）</li>
 *     <li>发送：按业务键幂等（同一事件同一顾客只发一次）；无额度记 NO_QUOTA 不发；有额度则交给触达通道
 *     （REAL 模式为 {@link WxSubscribeTouchChannel}，本地为营销模块的模拟通道，可在 /marketing/mock-channel/messages 查看）</li>
 *     <li>用途：CLOCK_EXTENSION_PENDING 加钟待确认、BILL_DUE 账单待付、RESERVATION_* 预订成功 / 提醒 / 取消（{@link ReservationNoticeService}）</li>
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
    private ObjectProvider<TouchChannel> appTouchChannelProvider;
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
        TouchChannel channel = appTouchChannelProvider.orderedStream()
                .filter(c -> c.channels().contains(TouchChannel.MINI_APP)).findFirst().orElse(null);
        msg.setChannel(channel instanceof WxSubscribeTouchChannel ? "WECHAT" : "MOCK");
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
        TouchChannel.Result result;
        if (channel == null) {
            result = TouchChannel.Result.fail("未配置小程序订阅消息通道");
        } else {
            try {
                result = channel.send(TouchChannel.MINI_APP, openId, WxSubscribeTouchChannel.encode(templateId, page, data));
            } catch (RuntimeException e) {
                result = TouchChannel.Result.fail(e.getMessage());
            }
        }
        if (result.success()) {
            update.setStatus(MiniMessageDO.SENT);
        } else {
            log.warn("[订阅消息] 发送失败 key={} biz={}：{}", templateKey, bizKey, result.failReason());
            update.setStatus(MiniMessageDO.FAILED);
            update.setError(StrUtil.maxLength(result.failReason(), 250));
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
