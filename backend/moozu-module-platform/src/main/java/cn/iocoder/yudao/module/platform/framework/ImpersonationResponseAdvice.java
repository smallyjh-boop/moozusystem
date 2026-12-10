package cn.iocoder.yudao.module.platform.framework;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.platform.dal.dataobject.ImpersonationDO;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.util.*;
import java.util.regex.Pattern;

/**
 * 代登录期间的响应脱敏（默认开启）：把响应里的手机号改为 138****0002。
 * <ul>
 *     <li>所有字符串里独立出现的大陆手机号（前后不是数字，避免误伤长编号）</li>
 *     <li>字段名含 mobile / phone / tel 的值（含海外号码）：保留前 3 位和后 4 位</li>
 * </ul>
 * 只处理 CommonResult，脱敏后仍返回 CommonResult（data 换成脱敏后的 JSON 树），不改变响应结构。
 */
@ControllerAdvice
public class ImpersonationResponseAdvice implements ResponseBodyAdvice<Object> {

    private static final Pattern CN_MOBILE = Pattern.compile("(?<!\\d)(1[3-9]\\d)\\d{4}(\\d{4})(?!\\d)");

    @Override
    public boolean supports(MethodParameter returnType, Class converterType) {
        return returnType.getMethod() != null && returnType.getMethod().getReturnType() == CommonResult.class;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType selectedContentType,
                                  Class selectedConverterType, ServerHttpRequest request, ServerHttpResponse response) {
        if (!(body instanceof CommonResult<?> result) || !(request instanceof ServletServerHttpRequest servlet)) {
            return body;
        }
        Object attr = servlet.getServletRequest().getAttribute(ImpersonationGuardInterceptor.ATTR_IMPERSONATION);
        if (!(attr instanceof ImpersonationDO imp) || !Boolean.TRUE.equals(imp.getMaskMobile()) || result.getData() == null) {
            return body;
        }
        Object tree = JsonUtils.parseObject(JsonUtils.toJsonString(result.getData()), Object.class);
        CommonResult<Object> masked = new CommonResult<>();
        masked.setCode(result.getCode());
        masked.setMsg(result.getMsg());
        masked.setData(mask(null, tree));
        return masked;
    }

    @SuppressWarnings("unchecked")
    static Object mask(String key, Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            ((Map<String, Object>) map).forEach((k, v) -> out.put(k, mask(k, v)));
            return out;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            list.forEach(v -> out.add(mask(key, v)));
            return out;
        }
        if (value instanceof String s) {
            if (isPhoneKey(key) && s.length() >= 7) {
                return s.substring(0, 3) + "****" + s.substring(s.length() - 4);
            }
            return CN_MOBILE.matcher(s).replaceAll("$1****$2");
        }
        if (value instanceof Number n && isPhoneKey(key)) {
            String s = n.toString();
            return s.length() >= 7 ? s.substring(0, 3) + "****" + s.substring(s.length() - 4) : s;
        }
        return value;
    }

    static boolean isPhoneKey(String key) {
        if (key == null) {
            return false;
        }
        String k = key.toLowerCase(Locale.ROOT);
        return k.contains("mobile") || k.contains("phone") || k.equals("tel") || k.endsWith("tel");
    }

}
