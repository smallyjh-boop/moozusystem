package cn.iocoder.yudao.module.app.service;

import cn.iocoder.yudao.module.app.framework.MiniAppConfigKeys.KaraokeControlPermission;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 规则确认单第 55 条：多人扫码点歌权限（默认人人可切歌删歌 / 配置后只有绑定本单的会员） */
class CustomerKaraokePermissionTest {

    @Test
    void allByDefault() {
        assertTrue(CustomerKaraokeService.allowed(KaraokeControlPermission.ALL, null, 9L), "没登录会员也能切歌");
        assertTrue(CustomerKaraokeService.allowed(null, null, null), "未配置按默认");
    }

    @Test
    void boundMemberOnlyWhenConfigured() {
        assertTrue(CustomerKaraokeService.allowed(KaraokeControlPermission.BOUND_MEMBER, 9L, 9L), "绑定本单的会员");
        assertFalse(CustomerKaraokeService.allowed(KaraokeControlPermission.BOUND_MEMBER, 8L, 9L), "别的会员");
        assertFalse(CustomerKaraokeService.allowed(KaraokeControlPermission.BOUND_MEMBER, null, 9L), "未登录的顾客");
        assertFalse(CustomerKaraokeService.allowed(KaraokeControlPermission.BOUND_MEMBER, 9L, null), "本单还没绑定会员");
    }

}
