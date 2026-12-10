package cn.iocoder.yudao.module.store.enums;

/**
 * 门店岗位
 */
public enum StaffRoleEnum {
    STORE_MANAGER, CASHIER, WAITER, TECHNICIAN, CLEANER;

    public static StaffRoleEnum parse(String value) {
        for (StaffRoleEnum role : values()) {
            if (role.name().equals(value)) {
                return role;
            }
        }
        throw cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception(
                ErrorCodeConstants.STAFF_ROLE_INVALID, value);
    }
}
