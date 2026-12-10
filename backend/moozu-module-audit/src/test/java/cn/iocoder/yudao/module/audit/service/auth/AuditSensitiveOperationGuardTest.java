package cn.iocoder.yudao.module.audit.service.auth;

import cn.iocoder.yudao.framework.common.biz.system.permission.PermissionCommonApi;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.audit.dal.dataobject.SensitiveOpLogDO;
import cn.iocoder.yudao.module.audit.framework.AuditConfigKeys;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillItemDO;
import cn.iocoder.yudao.module.trade.dal.mysql.BillItemMapper;
import cn.iocoder.yudao.module.trade.service.TradeOrigin;
import cn.iocoder.yudao.module.trade.service.guard.SensitiveOperationGuard.ItemChange;
import cn.iocoder.yudao.module.trade.service.guard.SensitiveOperationGuard.OpType;
import cn.iocoder.yudao.module.trade.service.guard.SensitiveOperationGuard.OverrideRequest;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;

import static cn.iocoder.yudao.module.audit.enums.AuditErrorCodes.AUTH_CODE_USED;
import static cn.iocoder.yudao.module.audit.enums.AuditErrorCodes.AUTH_REQUIRED;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 敏感操作判定（阈值、免单、赠送、冲销）与授权方式（本人 / 授权码 / 远程审批 / 离线重放 / 无授权被拒） */
class AuditSensitiveOperationGuardTest {

    private AuditSensitiveOperationGuard guard;
    private AuditAuthService authService;
    private SensitiveOpLogWriter writer;
    private PermissionCommonApi permissionApi;
    private BillItemMapper itemMapper;
    private MockHttpServletRequest request;
    private MoozuConfigService config;

    @BeforeEach
    void setUp() {
        guard = new AuditSensitiveOperationGuard();
        authService = mock(AuditAuthService.class);
        writer = mock(SensitiveOpLogWriter.class);
        permissionApi = mock(PermissionCommonApi.class);
        itemMapper = mock(BillItemMapper.class);
        config = mock(MoozuConfigService.class);
        when(config.getLong(AuditConfigKeys.DISCOUNT_FREE_LIMIT)).thenReturn(5000L);
        when(config.getLong(AuditConfigKeys.VOID_FREE_LIMIT)).thenReturn(5000L);
        when(config.getBool(AuditConfigKeys.GIFT_REQUIRES_AUTH)).thenReturn(true);
        when(config.getBool(AuditConfigKeys.SELF_GRANT_ALLOWED)).thenReturn(true); // 平台默认
        ReflectionTestUtils.setField(guard, "auditAuthService", authService);
        ReflectionTestUtils.setField(guard, "sensitiveOpLogWriter", writer);
        ReflectionTestUtils.setField(guard, "moozuConfigService", config);
        ReflectionTestUtils.setField(guard, "permissionCommonApi", permissionApi);
        ReflectionTestUtils.setField(guard, "auditBillItemMapper", itemMapper);
        request = new MockHttpServletRequest();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        LoginUser user = new LoginUser();
        user.setId(6L);
        user.setUserType(2);
        SecurityFrameworkUtils.setLoginUser(user, request);
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
        SecurityContextHolder.clearContext();
        TradeOrigin.clear();
    }

    private static ItemChange add(String type, long unitPrice) {
        return new ItemChange(false, 1L, 2L, type, "x", 1, unitPrice, unitPrice, null);
    }

    @Test
    void classify() {
        assertNull(AuditSensitiveOperationGuard.classify(add("PRODUCT", 3800), 0, 5000, 5000, true), "普通加单");
        assertNull(AuditSensitiveOperationGuard.classify(add("ADJUST", -5000), 20000, 5000, 5000, true), "阈值内折扣");
        assertEquals(OpType.DISCOUNT, AuditSensitiveOperationGuard.classify(add("ADJUST", -5001), 20000, 5000, 5000, true).op());
        assertEquals(OpType.FREE_BILL, AuditSensitiveOperationGuard.classify(add("ADJUST", -100), 100, 5000, 5000, true).op(),
                "抵掉整单 = 免单，金额小也要授权");
        assertNull(AuditSensitiveOperationGuard.classify(add("ADJUST", 500), 100, 5000, 5000, true), "正数调整不是敏感操作");
        assertEquals(OpType.GIFT, AuditSensitiveOperationGuard.classify(add("PRODUCT", 0), 100, 5000, 5000, true).op());
        assertNull(AuditSensitiveOperationGuard.classify(add("PRODUCT", 0), 100, 5000, 5000, false), "关闭赠送授权");
        ItemChange v = new ItemChange(true, 1L, 2L, "PRODUCT", "洋酒", 1, 68800, 68800, 9L);
        var c = AuditSensitiveOperationGuard.classify(v, 0, 5000, 5000, true);
        assertEquals(OpType.VOID_ITEM, c.op());
        assertEquals(68800, c.amount());
        assertEquals(9L, c.refId());
        assertNull(AuditSensitiveOperationGuard.classify(new ItemChange(true, 1L, 2L, "PRODUCT", "果盘", 1, 3800, 3800, 9L),
                0, 5000, 5000, true), "阈值内冲销");
    }

    @Test
    void denyWithoutCredentialAndWriteAudit() {
        BillItemDO beer = new BillItemDO();
        beer.setAmount(20000L);
        when(itemMapper.selectListByBillIds(List.of(2L))).thenReturn(List.of(beer));
        ServiceException e = assertThrows(ServiceException.class, () -> guard.beforeItemChange(add("ADJUST", -8000)));
        assertEquals(AUTH_REQUIRED.getCode(), e.getCode());
        verify(writer).denied(argThat(ctx -> ctx.opType().equals("DISCOUNT") && ctx.amount() == 8000),
                eq(SensitiveOpLogDO.METHOD_NONE), isNull(), eq(AUTH_REQUIRED.getCode()), anyString());
    }

    @Test
    void codeIsConsumedAndAudited() {
        request.addHeader(AuditSensitiveOperationGuard.HEADER_CODE, "12345678");
        when(authService.consume(any(), eq(OpType.GIFT), eq(0L), eq("SESSION"), eq(1L), any()))
                .thenReturn(new AuditAuthService.Consumed(77L, "CODE", 500L));
        guard.beforeItemChange(add("SERVICE", 0));
        verify(writer).allowed(argThat(ctx -> ctx.opType().equals("GIFT")), eq(SensitiveOpLogDO.METHOD_CODE), eq(500L), eq(77L));
    }

    @Test
    void invalidCodeIsDeniedAndAudited() {
        request.addHeader(AuditSensitiveOperationGuard.HEADER_CODE, "12345678");
        when(authService.consume(any(), any(), anyLong(), any(), any(), any()))
                .thenThrow(new ServiceException(AUTH_CODE_USED));
        ItemChange v = new ItemChange(true, 1L, 2L, "PRODUCT", "洋酒", 1, 68800, 68800, 9L);
        assertEquals(AUTH_CODE_USED.getCode(), assertThrows(ServiceException.class, () -> guard.beforeItemChange(v)).getCode());
        verify(writer).denied(any(), eq(SensitiveOpLogDO.METHOD_CODE), isNull(), eq(AUTH_CODE_USED.getCode()), any());
    }

    @Test
    void overrideSelfRemoteOfflineAndNone() {
        OverrideRequest self = new OverrideRequest(OpType.SESSION_CANCEL, 1L, 2L, "SESSION", 1L, 100, 5L, true, "走错房");
        assertEquals(5L, guard.authorizeOverride(self));
        verify(writer).allowed(any(), eq(SensitiveOpLogDO.METHOD_SELF), eq(5L), isNull());

        OverrideRequest clerk = new OverrideRequest(OpType.SESSION_CANCEL, 1L, 2L, "SESSION", 1L, 100, 6L, false, "走错房");
        assertFalse(guard.hasCredential());
        assertNull(guard.authorizeOverride(clerk), "没有凭证：交给业务方报需要授权");
        verify(writer).denied(any(), eq(SensitiveOpLogDO.METHOD_NONE), isNull(), isNull(), any());

        request.addHeader(AuditSensitiveOperationGuard.HEADER_GRANT, "88");
        assertTrue(guard.hasCredential());
        when(authService.consume(argThat(c -> c.grantId() == 88L), eq(OpType.SESSION_CANCEL), eq(100L), eq("SESSION"), eq(1L), eq(6L)))
                .thenReturn(new AuditAuthService.Consumed(88L, "REMOTE", 500L));
        assertEquals(500L, guard.authorizeOverride(clerk), "远程审批：授权人是审批的经理");
        verify(writer).allowed(any(), eq(SensitiveOpLogDO.METHOD_REMOTE), eq(500L), eq(88L));

        TradeOrigin.set(TradeOrigin.GATEWAY_OFFLINE);
        assertEquals(6L, guard.authorizeOverride(clerk), "离线重放不拦截，记 UNVERIFIED");
        verify(writer).allowed(any(), eq(SensitiveOpLogDO.METHOD_UNVERIFIED), isNull(), isNull());
    }


    // ==================== 第 27 条：有权限的人自己操作（配置 audit.auth.selfGrantAllowed） ====================

    @Test
    void selfGrantByDefaultForPermissionHolder() {
        when(permissionApi.hasAnyPermissions(6L, AuditAuthService.PERMISSION_GRANT)).thenReturn(true);
        BillItemDO beer = new BillItemDO();
        beer.setAmount(20000L);
        when(itemMapper.selectListByBillIds(List.of(2L))).thenReturn(List.of(beer));
        guard.beforeItemChange(add("ADJUST", -8000));
        verify(writer).allowed(argThat(ctx -> ctx.opType().equals("DISCOUNT")), eq(SensitiveOpLogDO.METHOD_SELF), eq(6L), isNull());
    }

    @Test
    void selfGrantDisabledRequiresAnotherPerson() {
        when(config.getBool(AuditConfigKeys.SELF_GRANT_ALLOWED)).thenReturn(false);
        when(permissionApi.hasAnyPermissions(6L, AuditAuthService.PERMISSION_GRANT)).thenReturn(true);
        BillItemDO beer = new BillItemDO();
        beer.setAmount(20000L);
        when(itemMapper.selectListByBillIds(List.of(2L))).thenReturn(List.of(beer));
        // 有权限也要授权码
        assertEquals(AUTH_REQUIRED.getCode(),
                assertThrows(ServiceException.class, () -> guard.beforeItemChange(add("ADJUST", -8000))).getCode());
        // 带授权码时：要求不是本人生成的码
        request.addHeader(AuditSensitiveOperationGuard.HEADER_CODE, "12345678");
        when(authService.consume(any(), eq(OpType.DISCOUNT), eq(8000L), any(), any(), eq(6L), eq(true)))
                .thenReturn(new AuditAuthService.Consumed(70L, "CODE", 500L));
        guard.beforeItemChange(add("ADJUST", -8000));
        verify(writer).allowed(any(), eq(SensitiveOpLogDO.METHOD_CODE), eq(500L), eq(70L));
        // 越权类：有越权权限但不允许本人授权、又没有凭证 → 交给业务方报需要授权
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        OverrideRequest self = new OverrideRequest(OpType.CLOCK_REFUND, 1L, 2L, "CLOCK_ORDER", 1L, 100, 5L, true, "顾客不满意");
        assertNull(guard.authorizeOverride(self));
    }

}
