package cn.iocoder.yudao.module.store.controller.admin;

import cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.web.StoreAccessChecker;
import cn.iocoder.yudao.module.store.controller.admin.vo.StoreStaffSaveReqVO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreStaffDO;
import cn.iocoder.yudao.module.store.service.staff.StoreStaffService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception0;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@Tag(name = "管理后台 - 门店员工")
@RestController
@RequestMapping("/store/staff")
@Validated
public class StoreStaffController {

    @Resource
    private StoreStaffService staffService;
    @Resource
    private StoreAccessChecker storeAccessChecker;

    @PostMapping("/assign")
    @Operation(summary = "把员工分配到门店")
    @PreAuthorize("@ss.hasPermission('store:staff:create')")
    public CommonResult<Long> assign(@Valid @RequestBody StoreStaffSaveReqVO reqVO) {
        checkAccess(reqVO.getStoreId());
        return success(staffService.assignStaff(reqVO));
    }

    @DeleteMapping("/remove")
    @Operation(summary = "把员工移出门店")
    @PreAuthorize("@ss.hasPermission('store:staff:delete')")
    public CommonResult<Boolean> remove(@RequestParam("storeId") Long storeId, @RequestParam("id") Long id) {
        checkAccess(storeId);
        staffService.removeStaff(storeId, id);
        return success(true);
    }

    @GetMapping("/list")
    @Operation(summary = "门店员工列表")
    @PreAuthorize("@ss.hasPermission('store:staff:query')")
    public CommonResult<List<StoreStaffDO>> list(@RequestParam("storeId") Long storeId) {
        checkAccess(storeId);
        return success(staffService.getStaffList(storeId));
    }

    private void checkAccess(Long storeId) {
        if (!storeAccessChecker.canAccess(getLoginUserId(), storeId)) {
            throw exception0(GlobalErrorCodeConstants.FORBIDDEN.getCode(), "您无权访问该门店");
        }
    }

}
