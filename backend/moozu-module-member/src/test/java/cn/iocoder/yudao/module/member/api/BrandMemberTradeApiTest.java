package cn.iocoder.yudao.module.member.api;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberDO;
import cn.iocoder.yudao.module.member.enums.MemberScope;
import cn.iocoder.yudao.module.member.framework.MemberConfigKeys;
import cn.iocoder.yudao.module.member.service.BrandMemberService;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static cn.iocoder.yudao.module.member.enums.MemberErrorCodes.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 交易用的会员接口：计价身份与会员通用范围（member.scope）、储值可用范围、绑定校验 */
class BrandMemberTradeApiTest {

    static final long HOME = 10L;
    static final long OTHER = 20L;

    private final BrandMemberService memberService = mock(BrandMemberService.class);
    private final MoozuConfigService config = mock(MoozuConfigService.class);
    private final BrandMemberTradeApi api = new BrandMemberTradeApi();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(api, "memberService", memberService);
        ReflectionTestUtils.setField(api, "moozuConfigService", config);
        when(memberService.getMember(1L)).thenReturn(member(1L, BrandMemberDO.STATUS_NORMAL, "GOLD"));
        when(memberService.getMember(2L)).thenReturn(member(2L, BrandMemberDO.STATUS_DISABLED, "GOLD"));
        when(memberService.validateMember(1L)).thenReturn(member(1L, BrandMemberDO.STATUS_NORMAL, "GOLD"));
        when(memberService.validateMember(2L)).thenReturn(member(2L, BrandMemberDO.STATUS_DISABLED, "GOLD"));
        scope(MemberScope.BRAND);
    }

    private void scope(MemberScope scope) {
        when(config.getEnum(MemberConfigKeys.SCOPE, MemberScope.class)).thenReturn(scope);
    }

    private static BrandMemberDO member(long id, int status, String level) {
        BrandMemberDO m = new BrandMemberDO();
        m.setId(id);
        m.setStatus(status);
        m.setLevelCode(level);
        m.setHomeStoreId(HOME);
        return m;
    }

    @Test
    void pricingFollowsScope() {
        assertSame(BrandMemberTradeApi.MemberPricing.NONE, api.pricing(null, HOME));
        assertTrue(api.pricing(1L, OTHER).isMember());
        assertEquals("GOLD", api.pricing(1L, OTHER).level());
        assertFalse(api.pricing(2L, HOME).isMember(), "停用会员按散客");
        assertFalse(api.pricing(99L, HOME).isMember(), "查不到（别的品牌）按散客");

        scope(MemberScope.HOME_STORE);
        assertTrue(api.pricing(1L, HOME).isMember());
        BrandMemberTradeApi.MemberPricing out = api.pricing(1L, OTHER);
        assertFalse(out.isMember());
        assertEquals("OUT_OF_SCOPE", out.note());
    }

    @Test
    void storedValueScope() {
        api.checkStoredValueUsable(1L, OTHER);
        api.checkStoredValueUsable(99L, OTHER); // 没有档案的老储值账户：不校验
        api.checkStoredValueUsable(null, OTHER);
        assertEquals(MEMBER_DISABLED.getCode(),
                assertThrows(ServiceException.class, () -> api.checkStoredValueUsable(2L, HOME)).getCode());

        scope(MemberScope.HOME_STORE);
        api.checkStoredValueUsable(1L, HOME);
        assertEquals(MEMBER_SCOPE_DENIED.getCode(),
                assertThrows(ServiceException.class, () -> api.checkStoredValueUsable(1L, OTHER)).getCode());
    }

    @Test
    void bindable() {
        assertEquals(1L, api.validateBindable(1L).getId());
        assertEquals(MEMBER_DISABLED.getCode(),
                assertThrows(ServiceException.class, () -> api.validateBindable(2L)).getCode());
    }

}
