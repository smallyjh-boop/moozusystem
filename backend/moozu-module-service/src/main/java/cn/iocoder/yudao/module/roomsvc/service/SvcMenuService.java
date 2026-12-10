package cn.iocoder.yudao.module.roomsvc.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.*;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.*;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.roomsvc.enums.SvcErrorCodes.*;

/**
 * 点单菜单：品牌级分类 / 商品 / 规格（品牌价）；门店级上下架、售罄、门店价（只存差异）。
 * 顾客与员工看到的"可售菜单"= 品牌启用的商品规格 ∩ 本店上架，价格门店价优先，售罄的显示但不能点。
 */
@Service
public class SvcMenuService {

    public static final Set<String> STATIONS = Set.of(SvcProductDO.STATION_BAR, SvcProductDO.STATION_KITCHEN,
            SvcProductDO.STATION_NONE);

    @Resource
    private SvcCategoryMapper svcCategoryMapper;
    @Resource
    private SvcProductMapper svcProductMapper;
    @Resource
    private SvcSkuMapper svcSkuMapper;
    @Resource
    private SvcStoreSkuMapper svcStoreSkuMapper;
    @Resource
    private TransactionTemplate transactionTemplate;
    @Resource
    private cn.iocoder.yudao.module.store.service.config.MoozuConfigService svcMenuConfigService;

    // ==================== 品牌级维护 ====================

    public SvcCategoryDO saveCategory(Long id, String name, int sort, int status) {
        SvcCategoryDO same = svcCategoryMapper.selectByName(name);
        if (same != null && !same.getId().equals(id)) {
            throw exception(CATEGORY_NAME_EXISTS, name);
        }
        SvcCategoryDO c = id == null ? new SvcCategoryDO() : svcCategoryMapper.selectById(id);
        if (c == null) {
            throw exception(CATEGORY_NOT_EXISTS);
        }
        c.setName(name);
        c.setSort(sort);
        c.setStatus(status);
        if (id == null) {
            svcCategoryMapper.insert(c);
        } else {
            svcCategoryMapper.updateById(c);
        }
        return svcCategoryMapper.selectById(c.getId());
    }

    public List<SvcCategoryDO> listCategories() {
        return svcCategoryMapper.selectListOrdered();
    }

    /** 规格入参 */
    public record SpecInput(String specName, long price, int sort, int status) {}

    /** 商品 + 规格（品牌级） */
    @Data
    public static class ProductView {
        private SvcProductDO product;
        private List<SvcSkuDO> skus = new ArrayList<>();
    }

    /**
     * 保存商品及其规格（按规格名对齐：已有的更新价格 / 状态，新的插入，未提交的停用）。
     */
    public ProductView saveProduct(Long id, Long categoryId, String code, String name, String unit, String station,
                                   String imageUrl, String description, int sort, int status, String currency,
                                   List<SpecInput> specs) {
        if (svcCategoryMapper.selectById(categoryId) == null) {
            throw exception(CATEGORY_NOT_EXISTS);
        }
        String st = StrUtil.blankToDefault(station, SvcProductDO.STATION_BAR).toUpperCase();
        if (!STATIONS.contains(st)) {
            throw exception(STATION_INVALID, station);
        }
        if (specs == null || specs.isEmpty()) {
            throw exception(SPEC_REQUIRED);
        }
        SvcProductDO same = svcProductMapper.selectByCode(code);
        if (same != null && !same.getId().equals(id)) {
            throw exception(PRODUCT_CODE_EXISTS, code);
        }
        SvcProductDO p = id == null ? new SvcProductDO() : svcProductMapper.selectById(id);
        if (p == null) {
            throw exception(PRODUCT_NOT_EXISTS);
        }
        p.setCategoryId(categoryId);
        p.setCode(code);
        p.setName(name);
        p.setUnit(StrUtil.blankToDefault(unit, "份"));
        p.setStation(st);
        p.setImageUrl(imageUrl);
        p.setDescription(description);
        p.setSort(sort);
        p.setStatus(status);
        transactionTemplate.executeWithoutResult(tx -> {
            if (id == null) {
                svcProductMapper.insert(p);
            } else {
                svcProductMapper.updateById(p);
            }
            Map<String, SvcSkuDO> existing = svcSkuMapper.selectListByProductIds(List.of(p.getId())).stream()
                    .collect(Collectors.toMap(SvcSkuDO::getSpecName, Function.identity()));
            Set<String> submitted = new HashSet<>();
            for (SpecInput in : specs) {
                if (in.price() < 0) {
                    throw exception(cn.iocoder.yudao.module.trade.enums.TradeErrorCodes.AMOUNT_INVALID);
                }
                submitted.add(in.specName());
                SvcSkuDO sku = existing.getOrDefault(in.specName(), new SvcSkuDO());
                sku.setProductId(p.getId());
                sku.setSpecName(in.specName());
                sku.setPrice(in.price());
                sku.setCurrency(currency);
                sku.setSort(in.sort());
                sku.setStatus(in.status());
                if (sku.getId() == null) {
                    svcSkuMapper.insert(sku);
                } else {
                    svcSkuMapper.updateById(sku);
                }
            }
            existing.values().stream().filter(s -> !submitted.contains(s.getSpecName())).forEach(s -> {
                s.setStatus(1);
                svcSkuMapper.updateById(s);
            });
        });
        return product(p.getId());
    }

    public ProductView product(Long id) {
        SvcProductDO p = svcProductMapper.selectById(id);
        if (p == null) {
            throw exception(PRODUCT_NOT_EXISTS);
        }
        ProductView v = new ProductView();
        v.setProduct(p);
        v.setSkus(svcSkuMapper.selectListByProductIds(List.of(id)));
        return v;
    }

    public List<ProductView> listProducts() {
        List<SvcProductDO> products = svcProductMapper.selectListOrdered();
        if (products.isEmpty()) {
            return List.of();
        }
        Map<Long, List<SvcSkuDO>> skus = svcSkuMapper.selectListByProductIds(products.stream().map(SvcProductDO::getId).toList())
                .stream().collect(Collectors.groupingBy(SvcSkuDO::getProductId));
        return products.stream().map(p -> {
            ProductView v = new ProductView();
            v.setProduct(p);
            v.setSkus(skus.getOrDefault(p.getId(), List.of()));
            return v;
        }).toList();
    }

    // ==================== 门店级设置 ====================

    /** 门店设置某规格：上下架、售罄、门店价（priceOverride 为空 = 品牌价）。需门店上下文 */
    public SvcStoreSkuDO setStoreSku(Long skuId, Boolean onShelf, Boolean soldOut, Long priceOverride, boolean clearPrice) {
        if (svcSkuMapper.selectById(skuId) == null) {
            throw exception(SKU_NOT_EXISTS);
        }
        if (priceOverride != null && priceOverride < 0) {
            throw exception(cn.iocoder.yudao.module.trade.enums.TradeErrorCodes.AMOUNT_INVALID);
        }
        SvcStoreSkuDO s = svcStoreSkuMapper.selectBySkuId(skuId);
        boolean create = s == null;
        if (create) {
            s = new SvcStoreSkuDO();
            s.setSkuId(skuId);
            s.setOnShelf(defaultOnShelf());
            s.setSoldOut(false);
        }
        if (onShelf != null) {
            s.setOnShelf(onShelf);
        }
        if (soldOut != null) {
            s.setSoldOut(soldOut);
        }
        if (priceOverride != null) {
            s.setPriceOverride(priceOverride);
        }
        if (clearPrice) {
            s.setPriceOverride(null);
        }
        if (create) {
            try {
                svcStoreSkuMapper.insert(s);
            } catch (org.springframework.dao.DuplicateKeyException e) {
                return setStoreSku(skuId, onShelf, soldOut, priceOverride, clearPrice);
            }
        } else {
            svcStoreSkuMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<SvcStoreSkuDO>()
                    .eq(SvcStoreSkuDO::getId, s.getId())
                    .set(SvcStoreSkuDO::getOnShelf, s.getOnShelf())
                    .set(SvcStoreSkuDO::getSoldOut, s.getSoldOut())
                    .set(SvcStoreSkuDO::getPriceOverride, s.getPriceOverride()));
        }
        return svcStoreSkuMapper.selectBySkuId(skuId);
    }

    /** 配置 service.product.defaultOnShelf：门店没单独设置的商品是否上架（默认 true） */
    private boolean defaultOnShelf() {
        return svcMenuConfigService.getBool(cn.iocoder.yudao.module.roomsvc.framework.SvcConfigKeys.PRODUCT_DEFAULT_ON_SHELF);
    }

    /** 门店是否上架：有门店设置按设置，否则按配置的默认值 */
    static boolean onShelf(Boolean storeSetting, boolean defaultOnShelf) {
        return storeSetting == null ? defaultOnShelf : storeSetting;
    }

    // ==================== 可售菜单（门店上下文） ====================

    /** 可售规格（下单用的报价快照） */
    public record SellableSku(Long skuId, Long productId, Long categoryId, String productName, String specName,
                              String unit, String station, String imageUrl, long price, long brandPrice,
                              String currency, boolean soldOut) {}

    public record MenuCategory(Long categoryId, String name, List<SellableSku> items) {}

    /** 当前门店的可售菜单（品牌启用 ∩ 门店上架），按分类分组；售罄的保留但 soldOut=true */
    public List<MenuCategory> storeMenu() {
        List<SvcCategoryDO> categories = svcCategoryMapper.selectListOrdered().stream().filter(c -> c.getStatus() == 0).toList();
        Map<Long, SellableSku> all = sellable(null);
        Map<Long, List<SellableSku>> byCategory = all.values().stream()
                .collect(Collectors.groupingBy(SellableSku::categoryId, LinkedHashMap::new, Collectors.toList()));
        List<MenuCategory> result = new ArrayList<>();
        for (SvcCategoryDO c : categories) {
            List<SellableSku> items = byCategory.get(c.getId());
            if (items != null && !items.isEmpty()) {
                result.add(new MenuCategory(c.getId(), c.getName(), items));
            }
        }
        return result;
    }

    /**
     * 解析规格的可售信息；skuIds 为空表示全部。品牌停用 / 门店下架的不返回。
     */
    public Map<Long, SellableSku> sellable(Collection<Long> skuIds) {
        List<SvcSkuDO> skus = skuIds == null ? svcSkuMapper.selectList() : (skuIds.isEmpty() ? List.of() : svcSkuMapper.selectByIds(skuIds));
        if (skus.isEmpty()) {
            return Map.of();
        }
        Map<Long, SvcProductDO> products = svcProductMapper.selectByIds(skus.stream().map(SvcSkuDO::getProductId).distinct().toList())
                .stream().collect(Collectors.toMap(SvcProductDO::getId, Function.identity()));
        Map<Long, SvcCategoryDO> categories = svcCategoryMapper.selectList().stream()
                .collect(Collectors.toMap(SvcCategoryDO::getId, Function.identity()));
        Map<Long, SvcStoreSkuDO> storeSettings = svcStoreSkuMapper.selectList().stream()
                .collect(Collectors.toMap(SvcStoreSkuDO::getSkuId, Function.identity(), (a, b) -> a));
        boolean defaultOnShelf = defaultOnShelf();
        List<SvcSkuDO> sorted = new ArrayList<>(skus);
        sorted.sort(Comparator.comparing((SvcSkuDO s) -> {
            SvcProductDO p = products.get(s.getProductId());
            return p == null || p.getSort() == null ? 0 : p.getSort();
        }).thenComparing(SvcSkuDO::getProductId).thenComparing(s -> s.getSort() == null ? 0 : s.getSort()).thenComparing(SvcSkuDO::getId));
        Map<Long, SellableSku> result = new LinkedHashMap<>();
        for (SvcSkuDO sku : sorted) {
            SvcProductDO p = products.get(sku.getProductId());
            SvcCategoryDO c = p == null ? null : categories.get(p.getCategoryId());
            if (p == null || c == null || sku.getStatus() != 0 || p.getStatus() != 0 || c.getStatus() != 0) {
                continue;
            }
            SvcStoreSkuDO setting = storeSettings.get(sku.getId());
            if (!onShelf(setting == null ? null : setting.getOnShelf(), defaultOnShelf)) {
                continue;
            }
            long price = setting != null && setting.getPriceOverride() != null ? setting.getPriceOverride() : sku.getPrice();
            boolean soldOut = setting != null && Boolean.TRUE.equals(setting.getSoldOut());
            result.put(sku.getId(), new SellableSku(sku.getId(), p.getId(), p.getCategoryId(), p.getName(), sku.getSpecName(),
                    p.getUnit(), p.getStation(), p.getImageUrl(), price, sku.getPrice(), sku.getCurrency(), soldOut));
        }
        return result;
    }

}
