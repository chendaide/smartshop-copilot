package com.smartshop.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartshop.entity.AiChatLog;
import org.apache.ibatis.annotations.Mapper;

/**
 * Text-to-SQL 对话审计日志表 Mapper 接口。
 */
@Mapper
public interface AiChatLogMapper extends BaseMapper<AiChatLog> {
}
