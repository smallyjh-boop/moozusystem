package cn.iocoder.yudao.module.edge.service;

import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 离线命令重放的操作人：换成实际操作的员工，执行完（含异常）还原成网关身份；查不到的员工不丢命令 */
class EdgeOperatorContextTest {

    private final AdminUserApi userApi = mock(AdminUserApi.class);
    private final EdgeOperatorContext context = new EdgeOperatorContext();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(context, "edgeAdminUserApi", userApi);
        TenantContextHolder.setTenantId(101L);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new LoginUser().setId(1L), null, List.of()));
        AdminUserRespDTO u = new AdminUserRespDTO();
        u.setId(7L).setNickname("小王");
        when(userApi.getUser(7L)).thenReturn(u);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        TenantContextHolder.clear();
    }

    @Test
    void runsAsOperatorAndRestores() {
        context.callAs(7L, () -> {
            assertEquals(7L, SecurityFrameworkUtils.getLoginUserId());
            assertEquals("小王", SecurityFrameworkUtils.getLoginUserNickname());
            assertEquals(101L, SecurityFrameworkUtils.getLoginUser().getTenantId());
            assertEquals(7L, EdgeOperatorContext.currentOperatorId());
            return null;
        });
        assertEquals(1L, SecurityFrameworkUtils.getLoginUserId());
        assertNull(EdgeOperatorContext.currentOperatorId());
        assertThrows(IllegalStateException.class, () -> context.callAs(7L, () -> {
            throw new IllegalStateException();
        }));
        assertEquals(1L, SecurityFrameworkUtils.getLoginUserId(), "异常后也还原");
        assertNull(EdgeOperatorContext.currentOperatorId());
    }

    @Test
    void unknownOrMissingOperatorKeepsGatewayIdentity() {
        for (Long id : new Long[]{null, 999L}) {
            assertEquals("done", context.callAs(id, () -> {
                assertEquals(1L, SecurityFrameworkUtils.getLoginUserId());
                assertNull(EdgeOperatorContext.currentOperatorId());
                return "done";
            }));
        }
    }

}
