package cn.iocoder.yudao.module.store.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 楼层地图（门店级）。每个楼层一行草稿（DRAFT，可反复保存）+ 若干已发布版本（PUBLISHED，只追加，版本号递增）。
 *
 * 元素 JSON 结构见 {@link cn.iocoder.yudao.module.store.service.map.FloorMapElement}；
 * 发布时生成员工版 / 顾客版两份 JSON（{@link cn.iocoder.yudao.module.store.service.map.PublishedFloorMap}）。
 */
@TableName("moozu_floor_map")
@Data
@EqualsAndHashCode(callSuper = true)
public class FloorMapDO extends StoreBaseDO {

    public static final String STATUS_DRAFT = "DRAFT";
    public static final String STATUS_PUBLISHED = "PUBLISHED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long floorId;
    /** DRAFT / PUBLISHED */
    private String status;
    /** PUBLISHED：该版本号（从 1 起）；DRAFT：草稿基于的最近已发布版本号（从未发布为 0） */
    private Integer version;
    /** 草稿修订号（每次保存 +1，乐观锁）；已发布行记录发布时的草稿修订号 */
    private Integer revision;
    private Integer canvasWidth;
    private Integer canvasHeight;
    /** 底图（平面图照片）地址，可空 */
    private String backgroundUrl;
    /** 元素数组 JSON（jsonb）：FloorMapElement[] */
    private String elements;
    /** 员工版 JSON（jsonb，仅 PUBLISHED） */
    private String staffJson;
    /** 顾客版 JSON（jsonb，仅 PUBLISHED）：不含仅员工元素、员工备注、房型等内部信息 */
    private String customerJson;
    private LocalDateTime publishedAtUtc;
    /** 失效时间（UTC，仅 PUBLISHED）：楼层被删除时打上，此后该版本不再对外提供，只作历史保留 */
    private LocalDateTime retiredAtUtc;
}
