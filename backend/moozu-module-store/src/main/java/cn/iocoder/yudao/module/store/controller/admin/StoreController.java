package cn.iocoder.yudao.module.store.controller.admin;

import cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.web.StoreAccessChecker;
import cn.iocoder.yudao.module.store.controller.admin.vo.StoreBrandRespVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.StoreSetupReqVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.StoreUpdateReqVO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.service.store.StoreService;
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

@Tag(name = "管理后台 - 门店")
@RestController
@RequestMapping("/store/store")
@Validated
public class StoreController {

    @Resource
    private StoreService storeService;
    @Resource
    private StoreAccessChecker storeAccessChecker;

    @PostMapping("/setup")
    @Operation(summary = "开店向导：创建门店、楼层、包房、客位")
    @PreAuthorize("@ss.hasPermission('store:store:create')")
    public CommonResult<Long> setup(@Valid @RequestBody StoreSetupReqVO reqVO) {
        return success(storeService.setupStore(reqVO));
    }

    @PutMapping("/update")
    @Operation(summary = "修改门店")
    @PreAuthorize("@ss.hasPermission('store:store:update')")
    public CommonResult<Boolean> update(@Valid @RequestBody StoreUpdateReqVO reqVO) {
        checkAccess(reqVO.getId());
        storeService.updateStore(reqVO);
        return success(true);
    }

    @GetMapping("/get")
    @Operation(summary = "门店详情")
    @PreAuthorize("@ss.hasPermission('store:store:query')")
    public CommonResult<StoreDO> get(@RequestParam("id") Long id) {
        checkAccess(id);
        return success(storeService.getStore(id));
    }

    @GetMapping("/my-list")
    @Operation(summary = "我可访问的门店（登录后选择门店用）")
    public CommonResult<List<StoreDO>> myList() {
        return success(storeService.getStoreList(storeAccessChecker.getAccessibleStoreIds(getLoginUserId())));
    }

    @GetMapping("/list")
    @Operation(summary = "品牌门店列表：只含我可访问的门店（有 store:store:all 为全部门店），附经营主体名称与包房 / 客位统计")
    @PreAuthorize("@ss.hasPermission('store:store:query')")
    public CommonResult<List<StoreBrandRespVO>> list(@RequestParam(value = "keyword", required = false) String keyword,
                                                     @RequestParam(value = "status", required = false) Integer status,
                                                     @RequestParam(value = "legalEntityId", required = false) Long legalEntityId) {
        return success(storeService.getBrandStoreList(storeAccessChecker.getAccessibleStoreIds(getLoginUserId()),
                keyword, status, legalEntityId));
    }

    private void checkAccess(Long storeId) {
        if (!storeAccessChecker.canAccess(getLoginUserId(), storeId)) {
            throw exception0(GlobalErrorCodeConstants.FORBIDDEN.getCode(), "您无权访问该门店");
        }
    }

}
