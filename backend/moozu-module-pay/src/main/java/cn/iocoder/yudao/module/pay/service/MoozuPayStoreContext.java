package cn.iocoder.yudao.module.pay.service;

import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 收银模块的门店 / 时间 / 经办人上下文（单测里整体 Mock）。时间用交易时钟（调试时钟可拨，与账单营业日一致）。
 */
@Component
public class MoozuPayStoreContext {

    @Resource
    private StoreMapper storeMapper;
    @Resource
    private TradeClock tradeClock;

    public Long storeId() {
        return StoreContextHolder.getRequiredStoreId();
    }

    public StoreDO store() {
        return storeMapper.selectById(storeId());
    }

    public LocalDateTime nowUtc() {
        return BusinessDayUtils.utc(tradeClock.now());
    }

    /** 当前门店此刻的营业日 */
    public LocalDate businessDate() {
        return BusinessDayUtils.businessDate(store(), tradeClock.now());
    }

    /** 当前登录用户（通道回调线程为空） */
    public Long operatorId() {
        return SecurityFrameworkUtils.getLoginUserId();
    }

    public String operatorName() {
        return SecurityFrameworkUtils.getLoginUserNickname();
    }

}
