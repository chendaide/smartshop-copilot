package com.smartshop.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartshop.entity.StoreProduct;
import org.apache.ibatis.annotations.Mapper;

/**
 * 商品基础信息表 Mapper 接口。
 */
@Mapper
public interface StoreProductMapper extends BaseMapper<StoreProduct> {
}
