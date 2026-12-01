package com.smartshop.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Text-to-SQL 对话审计日志实体，对应表 ai_chat_log。
 */
@Data
@TableName("ai_chat_log")
public class AiChatLog {

    /** 主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属门店 ID（多租户隔离键）。 */
    private Long storeId;

    /** 会话 ID。 */
    private String sessionId;

    /** 用户自然语言提问。 */
    private String userQuestion;

    /** 生成的 SQL。 */
    private String generatedSql;

    /** 是否通过只读安全校验（1通过 0拦截）。 */
    private Integer sqlSafePassed;

    /** SQL 是否执行成功（1成功 0失败）。 */
    private Integer execSuccess;

    /** 响应耗时（毫秒）。 */
    private Integer latencyMs;

    /** AI 归因分析结论。 */
    private String aiAnswer;

    /** 创建时间。 */
    private LocalDateTime createdAt;
}
