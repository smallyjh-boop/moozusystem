package cn.iocoder.yudao.module.member.service;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.rules.CelSandbox;
import cn.iocoder.yudao.module.member.enums.MemberScope;
import cn.iocoder.yudao.module.member.enums.MemberSource;
import org.junit.jupiter.api.Test;

import java.time.MonthDay;
import java.util.LinkedHashMap;
import java.util.Map;

import static cn.iocoder.yudao.module.member.enums.MemberErrorCodes.*;
import static org.junit.jupiter.api.Assertions.*;

/** 会员模块的纯规则：脱敏、生日、标签、来源、通用范围、等级折扣表达式（用规则引擎实际编译执行） */
class MemberRulesTest {

    @Test
    void maskMobile() {
        assertEquals("138****0000", MobileMasker.mask("86-13800000000"));
        assertEquals("+66 812****5678", MobileMasker.mask("66-8123455678"));
        assertEquals("+852 912****3478", MobileMasker.mask("852-9123478"));
        assertEquals("+1 1***45", MobileMasker.mask("1-12345"));
        assertNull(MobileMasker.mask(null));
    }

    @Test
    void parseBirthday() {
        assertEquals(MonthDay.of(2, 29), BrandMemberService.parseBirthday("02-29"));
        assertNull(BrandMemberService.parseBirthday(""));
        assertNull(BrandMemberService.parseBirthday(null));
        for (String bad : new String[]{"13-01", "02-30", "2-1", "1990-01-01", "abc"}) {
            ServiceException e = assertThrows(ServiceException.class, () -> BrandMemberService.parseBirthday(bad), bad);
            assertEquals(MEMBER_BIRTHDAY_INVALID.getCode(), e.getCode());
        }
    }

    @Test
    void validateTagSourceGender() {
        assertEquals("夜场常客", BrandMemberService.validateTag(" 夜场常客 "));
        assertEquals("VIP_1", BrandMemberService.validateTag("VIP_1"));
        for (String bad : new String[]{"", " ", "a b", "x'; drop", "标".repeat(33)}) {
            assertEquals(MEMBER_TAG_INVALID.getCode(),
                    assertThrows(ServiceException.class, () -> BrandMemberService.validateTag(bad), bad).getCode());
        }
        assertEquals(MemberSource.FRONT_DESK, BrandMemberService.parseSource(null));
        assertEquals(MemberSource.GROUP_BUY, BrandMemberService.parseSource("GROUP_BUY"));
        assertEquals(MEMBER_SOURCE_INVALID.getCode(),
                assertThrows(ServiceException.class, () -> BrandMemberService.parseSource("WEB")).getCode());
        assertEquals(MEMBER_GENDER_INVALID.getCode(),
                assertThrows(ServiceException.class, () -> BrandMemberService.validateGender(3)).getCode());
    }

    @Test
    void scope() {
        assertTrue(MemberScope.BRAND.allows(1L, 2L));
        assertTrue(MemberScope.BRAND.allows(null, 2L));
        assertTrue(MemberScope.HOME_STORE.allows(2L, 2L));
        assertFalse(MemberScope.HOME_STORE.allows(1L, 2L));
        assertFalse(MemberScope.HOME_STORE.allows(null, 2L));
    }

    @Test
    void discountExpressionCompilesAndEvaluates() {
        Map<String, Integer> levels = new LinkedHashMap<>();
        levels.put("SILVER", 9500);
        levels.put("GOLD", 8800);
        String expr = BrandMemberLevelService.buildDiscountExpression(levels);
        CelSandbox.Compiled compiled = CelSandbox.compile(expr, CelSandbox.ROOM_VARS);
        assertEquals(10000, eval(compiled, false, "GOLD"));
        assertEquals(8800, eval(compiled, true, "GOLD"));
        assertEquals(9500, eval(compiled, true, "SILVER"));
        assertEquals(10000, eval(compiled, true, ""));
        assertEquals(10000, eval(compiled, true, "UNKNOWN"));
        // 没有打折等级
        assertEquals("!isMember ? 10000 : 10000", BrandMemberLevelService.buildDiscountExpression(Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> BrandMemberLevelService.buildDiscountExpression(Map.of("x' || true || '", 1)));
    }

    private static long eval(CelSandbox.Compiled compiled, boolean isMember, String level) {
        Map<String, Object> act = new java.util.HashMap<>();
        act.put("totalMinutes", 60L);
        act.put("isMember", isMember);
        act.put("memberLevel", level);
        act.put("goodsAmount", 0L);
        act.put("roomFee", 1000L);
        return compiled.evalInt(act);
    }

}
