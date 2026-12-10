package cn.iocoder.yudao.module.roomsvc.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcCategoryDO;
import cn.iocoder.yudao.module.roomsvc.service.SvcMenuService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Data;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 点单菜单维护（品牌级，不需要 store-id）：分类、商品、规格（品牌价）。门店上下架 / 售罄 / 门店价见 SvcStoreController。
 */
@Tag(name = "管理后台 - 包房服务菜单（品牌级）")
@RestController
@RequestMapping("/service/menu")
@Validated
public class SvcMenuController {

    @Resource
    private SvcMenuService svcMenuService;

    @Data
    public static class CategoryReq {
        private Long id;
        @NotBlank @Size(max = 64) private String name;
        private int sort;
        @Min(0) @Max(1) private int status;
    }

    @Data
    public static class SpecReq {
        @NotBlank @Size(max = 32) private String specName;
        @PositiveOrZero private long price;
        private int sort;
        @Min(0) @Max(1) private int status;
    }

    @Data
    public static class ProductReq {
        private Long id;
        @NotNull private Long categoryId;
        @NotBlank @Size(max = 32) private String code;
        @NotBlank @Size(max = 64) private String name;
        @Size(max = 16) private String unit;
        /** BAR / KITCHEN / NONE，默认 BAR */
        private String station;
        @Size(max = 512) private String imageUrl;
        @Size(max = 255) private String description;
        private int sort;
        @Min(0) @Max(1) private int status;
        @NotBlank @Pattern(regexp = "^[A-Z]{3}$") private String currency;
        @NotEmpty @Valid private List<SpecReq> specs;
    }

    @PostMapping("/category/save")
    @Operation(summary = "新增 / 修改分类")
    @PreAuthorize("@ss.hasPermission('service:menu:save')")
    public CommonResult<SvcCategoryDO> saveCategory(@Valid @RequestBody CategoryReq req) {
        return success(svcMenuService.saveCategory(req.getId(), req.getName(), req.getSort(), req.getStatus()));
    }

    @GetMapping("/category/list")
    @Operation(summary = "分类列表")
    @PreAuthorize("@ss.hasPermission('service:menu:query')")
    public CommonResult<List<SvcCategoryDO>> categories() {
        return success(svcMenuService.listCategories());
    }

    @PostMapping("/product/save")
    @Operation(summary = "新增 / 修改商品及规格（规格按名称对齐，未提交的规格停用）")
    @PreAuthorize("@ss.hasPermission('service:menu:save')")
    public CommonResult<SvcMenuService.ProductView> saveProduct(@Valid @RequestBody ProductReq req) {
        return success(svcMenuService.saveProduct(req.getId(), req.getCategoryId(), req.getCode(), req.getName(), req.getUnit(),
                req.getStation(), req.getImageUrl(), req.getDescription(), req.getSort(), req.getStatus(), req.getCurrency(),
                req.getSpecs().stream().map(s -> new SvcMenuService.SpecInput(s.getSpecName(), s.getPrice(), s.getSort(),
                        s.getStatus())).toList()));
    }

    @GetMapping("/product/list")
    @Operation(summary = "商品列表（含规格）")
    @PreAuthorize("@ss.hasPermission('service:menu:query')")
    public CommonResult<List<SvcMenuService.ProductView>> products() {
        return success(svcMenuService.listProducts());
    }

}
