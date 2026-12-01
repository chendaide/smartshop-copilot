package com.smartshop.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartshop.entity.ImportBatch;
import org.apache.ibatis.annotations.Mapper;

/**
 * 账单导入批次审计表 Mapper。
 */
@Mapper
public interface ImportBatchMapper extends BaseMapper<ImportBatch> {
}
