package com.smartshop.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 账单导入批次审计实体，对应表 import_batch。
 */
@Data
@TableName("import_batch")
public class ImportBatch {

    /** 批次主键 ID。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属门店 ID（多租户隔离键）。 */
    private Long storeId;

    /** 操作用户 ID。 */
    private Long operatorUserId;

    /** 操作用户名。 */
    private String operatorUsername;

    /** 导入文件名或来源说明。 */
    private String fileName;

    /** 导入方式（SMART_ETL / CSV / DEMO）。 */
    private String importType;

    /** 扫描总行数。 */
    private Integer totalRows;

    /** 实际入库行数。 */
    private Integer importedRows;

    /** 本次自动新建 SKU 数量。 */
    private Integer newSkuCount;

    /** 对齐后覆盖的销售日期范围。 */
    private String alignedDateRange;

    /** 批次状态（1 有效 / 0 已撤销或已清空）。 */
    private Integer status;

    /** 导入时间。 */
    private LocalDateTime createdAt;

    /** 撤销回滚时间。 */
    private LocalDateTime rolledBackAt;
}
