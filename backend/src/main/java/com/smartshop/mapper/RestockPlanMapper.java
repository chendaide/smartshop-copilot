package com.smartshop.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartshop.entity.RestockPlan;
import org.apache.ibatis.annotations.Mapper;

/**
 * 智能备货建议记录表 Mapper 接口。
 */
@Mapper
public interface RestockPlanMapper extends BaseMapper<RestockPlan> {
}
