package cn.iocoder.yudao.module.infra.service.file;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.infra.enums.ErrorCodeConstants.FILE_PATH_INVALID;

/**
 * moozu 补丁：文件按租户隔离（存储路径前缀）。
 *
 * infra_file / infra_file_content 表目前没有 tenant_id 列（需主线补 Flyway 后再去掉 FileDO 的 @TenantIgnore），
 * 先用存储路径的首段标记归属：
 * <ul>
 *     <li>{@code tenant-<租户编号>/...}：租户私有文件，下载需要登录，且只有该租户的登录用户能读</li>
 *     <li>{@code public/tenant-<租户编号>/...}：上传时显式选择公开（头像、品牌 logo 等），允许匿名读取</li>
 *     <li>其它（无租户上下文时上传，或修补前的历史文件）：开启多租户时只有平台（ignore 上下文）能管理，租户用户读不到</li>
 * </ul>
 * 首段是保留字：用户传入的 directory / path 不能伪造成以上前缀。
 */
public class FileTenantPathUtils {

    public static final String PUBLIC_SEGMENT = "public";
    public static final String TENANT_SEGMENT_PREFIX = "tenant-";

    private FileTenantPathUtils() {
    }

    /**
     * 当前租户上下文下上传文件的路径前缀（以 / 结尾）；没有租户上下文时为 null
     */
    public static String uploadPrefix(boolean publicAccess) {
        Long tenantId = TenantContextHolder.getTenantId();
        if (tenantId == null) {
            return null;
        }
        return publicAccess ? publicPrefix(tenantId) : privatePrefix(tenantId);
    }

    public static String privatePrefix(Long tenantId) {
        return TENANT_SEGMENT_PREFIX + tenantId + StrUtil.SLASH;
    }

    public static String publicPrefix(Long tenantId) {
        return PUBLIC_SEGMENT + StrUtil.SLASH + privatePrefix(tenantId);
    }

    /**
     * 给相对路径加上当前租户的前缀；没有租户上下文时，校验路径没有占用保留的首段
     */
    public static String withTenantPrefix(String path, boolean publicAccess) {
        String prefix = uploadPrefix(publicAccess);
        if (prefix == null) {
            if (publicAccess) {
                // 没有租户上下文时不能上传公开文件：公开文件必须能追溯到租户
                throw exception(FILE_PATH_INVALID);
            }
            validateNotReserved(path);
            return path;
        }
        return prefix + path;
    }

    /**
     * 是否是公开文件（允许匿名读取）
     */
    public static boolean isPublic(String path) {
        return StrUtil.startWith(path, PUBLIC_SEGMENT + StrUtil.SLASH + TENANT_SEGMENT_PREFIX);
    }

    /**
     * 文件是否属于指定租户（私有或公开）
     */
    public static boolean belongsTo(String path, Long tenantId) {
        return tenantId != null && (StrUtil.startWith(path, privatePrefix(tenantId))
                || StrUtil.startWith(path, publicPrefix(tenantId)));
    }

    /**
     * 下载时的读权限：公开文件任何人可读；其余文件必须登录，开启多租户时只能读登录用户所属租户的文件
     *
     * @param path         已校验过的相对路径（无目录穿越）
     * @param loginUser    当前登录用户，未登录为 null
     * @param tenantEnable 是否开启多租户
     */
    public static boolean canRead(String path, LoginUser loginUser, boolean tenantEnable) {
        if (isPublic(path)) {
            return true;
        }
        if (loginUser == null) {
            return false;
        }
        if (!tenantEnable) {
            return true;
        }
        return belongsTo(path, loginUser.getTenantId());
    }

    /**
     * 当前上下文是否需要按租户过滤文件记录：有租户上下文且未 ignore
     */
    public static Long currentFilterTenantId() {
        if (TenantContextHolder.isIgnore()) {
            return null;
        }
        return TenantContextHolder.getTenantId();
    }

    /**
     * 校验路径属于当前租户（前端直传登记文件时用）；没有租户上下文时，路径不能占用保留首段
     */
    public static void validateCurrentTenantPath(String path) {
        Long tenantId = currentFilterTenantId();
        if (tenantId == null) {
            if (!TenantContextHolder.isIgnore()) {
                validateNotReserved(path);
            }
            return;
        }
        if (!belongsTo(path, tenantId)) {
            throw exception(FILE_PATH_INVALID);
        }
    }

    private static void validateNotReserved(String path) {
        String first = StrUtil.subBefore(StrUtil.nullToEmpty(path), StrUtil.SLASH, false);
        if (PUBLIC_SEGMENT.equals(first) || first.startsWith(TENANT_SEGMENT_PREFIX)) {
            throw exception(FILE_PATH_INVALID);
        }
    }

}
