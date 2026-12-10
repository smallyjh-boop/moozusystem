package cn.iocoder.yudao.module.clock.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.clock.dal.dataobject.ServiceItemDO;
import cn.iocoder.yudao.module.clock.dal.mysql.ServiceItemMapper;
import jakarta.annotation.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.clock.enums.ClockErrorCodes.*;

/** 服务项目（品牌级） */
@Service
public class ServiceItemService {

    /** 项目类别 */
    public static final Set<String> CATEGORIES = Set.of("FOOT", "MASSAGE", "EAR", "SPA", "OTHER");

    @Resource
    private ServiceItemMapper itemMapper;

    /** 新增或修改（id 为空为新增）。已派出的钟单存的是快照，改价不影响进行中的钟 */
    public ServiceItemDO save(ServiceItemDO req) {
        if (!CATEGORIES.contains(req.getCategory())) {
            throw exception(ITEM_CATEGORY_INVALID, req.getCategory());
        }
        ServiceItemDO sameCode = itemMapper.selectByCode(req.getCode());
        if (sameCode != null && !sameCode.getId().equals(req.getId())) {
            throw exception(ITEM_CODE_EXISTS, req.getCode());
        }
        req.setCommissionRuleId(StrUtil.emptyToNull(StrUtil.trim(req.getCommissionRuleId())));
        if (req.getStatus() == null) {
            req.setStatus(0);
        }
        if (req.getSort() == null) {
            req.setSort(0);
        }
        try {
            if (req.getId() == null) {
                itemMapper.insert(req);
            } else {
                if (itemMapper.selectById(req.getId()) == null) {
                    throw exception(ITEM_NOT_EXISTS);
                }
                itemMapper.updateById(req);
            }
        } catch (DuplicateKeyException e) {
            throw exception(ITEM_CODE_EXISTS, req.getCode());
        }
        return itemMapper.selectById(req.getId());
    }

    public List<ServiceItemDO> list() {
        return itemMapper.selectListOrdered();
    }

    public ServiceItemDO get(Long id) {
        return itemMapper.selectById(id);
    }

    /** 启用中的项目，否则抛"不存在或已停用" */
    public ServiceItemDO validateEnabled(Long id) {
        ServiceItemDO item = itemMapper.selectById(id);
        if (item == null || item.getStatus() == null || item.getStatus() != 0) {
            throw exception(ITEM_NOT_EXISTS);
        }
        return item;
    }

}
