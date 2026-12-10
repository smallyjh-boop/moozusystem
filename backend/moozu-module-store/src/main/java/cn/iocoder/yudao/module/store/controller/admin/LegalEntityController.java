package cn.iocoder.yudao.module.store.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.store.controller.admin.vo.LegalEntitySaveReqVO;
import cn.iocoder.yudao.module.store.dal.dataobject.LegalEntityDO;
import cn.iocoder.yudao.module.store.service.store.StoreService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

@Tag(name = "管理后台 - 经营主体")
@RestController
@RequestMapping("/store/legal-entity")
@Validated
public class LegalEntityController {

    @Resource
    private StoreService storeService;

    @PostMapping("/save")
    @Operation(summary = "新增或修改经营主体")
    @PreAuthorize("@ss.hasAnyPermissions('store:legal-entity:create', 'store:legal-entity:update')")
    public CommonResult<Long> save(@Valid @RequestBody LegalEntitySaveReqVO reqVO) {
        return success(storeService.saveLegalEntity(reqVO));
    }

    @GetMapping("/list")
    @Operation(summary = "经营主体列表")
    @PreAuthorize("@ss.hasPermission('store:legal-entity:query')")
    public CommonResult<List<LegalEntityDO>> list() {
        return success(storeService.getLegalEntityList());
    }

}
