package cn.iocoder.yudao.module.trade.service;

import org.springframework.stereotype.Component;

import java.time.Instant;

/** 当前时间（可在测试中替换） */
@Component
public class TradeClock {

    public Instant now() {
        return Instant.now();
    }

}
