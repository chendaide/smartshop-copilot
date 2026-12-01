package com.smartshop.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartshop.entity.AnomalyAlert;
import org.apache.ibatis.annotations.Mapper;

/**
 * 经营异常告警记录表 Mapper 接口。
 */
@Mapper
public interface AnomalyAlertMapper extends BaseMapper<AnomalyAlert> {
}
