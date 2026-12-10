package cn.iocoder.yudao.module.platform.framework;

import cn.iocoder.yudao.framework.security.core.LoginUser;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 代登录脱敏与受限令牌识别 */
class ImpersonationResponseAdviceTest {

    @Test
    @SuppressWarnings("unchecked")
    void masksMobilesInStringsAndPhoneFields() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("contactMobile", "13800000002");
        m.put("overseasPhone", "+66812345678");
        m.put("remark", "会员张三 13912345678 预订");
        m.put("id", "1866321456789012345"); // 雪花编号不能被误伤
        m.put("amount", 13800000002L);       // 非手机字段的数字不动
        m.put("list", List.of(Map.of("mobile", "15011112222")));
        Map<String, Object> out = (Map<String, Object>) ImpersonationResponseAdvice.mask(null, m);
        assertEquals("138****0002", out.get("contactMobile"));
        assertEquals("+66****5678", out.get("overseasPhone"));
        assertEquals("会员张三 139****5678 预订", out.get("remark"));
        assertEquals("1866321456789012345", out.get("id"));
        assertEquals(13800000002L, out.get("amount"));
        assertEquals("150****2222", ((List<Map<String, Object>>) out.get("list")).get(0).get("mobile"));
    }

    @Test
    void recognizesImpersonationScope() {
        LoginUser u = new LoginUser();
        assertNull(ImpersonationGuardInterceptor.impersonationId(u));
        u.setScopes(List.of("user.read"));
        assertNull(ImpersonationGuardInterceptor.impersonationId(u));
        u.setScopes(List.of("moozu-impersonation:42"));
        assertEquals(42L, ImpersonationGuardInterceptor.impersonationId(u));
        u.setScopes(List.of("moozu-impersonation:abc"));
        assertEquals(-1L, ImpersonationGuardInterceptor.impersonationId(u));
    }

}
