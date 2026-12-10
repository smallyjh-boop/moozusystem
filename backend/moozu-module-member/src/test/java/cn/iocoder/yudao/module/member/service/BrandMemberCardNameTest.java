package cn.iocoder.yudao.module.member.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 次卡按明细名称匹配：去掉钟房写账时附加的全角括号说明 */
class BrandMemberCardNameTest {

    @Test
    void stripsTrailingFullWidthParenthesis() {
        assertEquals("足疗 60 分钟", BrandMemberCardService.baseItemName("足疗 60 分钟（101 号，点钟）"));
        assertEquals("足疗 60 分钟", BrandMemberCardService.baseItemName("足疗 60 分钟"));
        assertEquals("（特）果盘", BrandMemberCardService.baseItemName("（特）果盘"));
        assertEquals("啤酒(大)", BrandMemberCardService.baseItemName("啤酒(大)"));
        assertNull(BrandMemberCardService.baseItemName(null));
    }

}
