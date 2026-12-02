package com.smartshop.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.StringUtils;

import javax.sql.DataSource;

/**
 * Text-to-SQL 专用受限执行边界配置：
 *
 * <p>1. 强制独立 {@link JdbcTemplate}（不污染主业务模板），统一施加单次查询超时（默认 5 秒）与最大返回行数（默认 100 行）；
 * 2. 当通过环境变量配置了独立只读账号（{@code AI_READONLY_DB_USERNAME}）时，自动创建独立 {@code readOnly=true}
 *    只读连接池，与主库写账号彻底隔离，形成“应用层六层安全沙箱 + 数据库层最小权限”的纵深防御。</p>
 */
@Slf4j
@Configuration
public class AiSqlExecutionConfig {

    /** 独立创建的只读连接池引用，用于在应用停机时优雅释放数据库连接。 */
    private HikariDataSource dedicatedReadonlyDataSource;

    @Bean(name = "aiReadonlyJdbcTemplate")
    public JdbcTemplate aiReadonlyJdbcTemplate(
            DataSource primaryDataSource,
            SmartShopProperties properties,
            Environment environment) {

        SmartShopProperties.AiSql aiSqlCfg = properties.getAiSql();
        int timeoutSec = Math.max(1, Math.min(30, aiSqlCfg.getQueryTimeoutSeconds()));
        int maxRows = Math.max(10, Math.min(500, aiSqlCfg.getMaxRows()));

        DataSource targetDs = primaryDataSource;
        if (aiSqlCfg.hasDedicatedReadonlyAccount()) {
            String url = StringUtils.hasText(aiSqlCfg.getReadonlyUrl())
                    ? aiSqlCfg.getReadonlyUrl().trim()
                    : environment.getProperty("spring.datasource.url", "");
            if (StringUtils.hasText(url)) {
                HikariConfig cfg = new HikariConfig();
                cfg.setPoolName("smartshop-ai-readonly-pool");
                cfg.setJdbcUrl(url);
                cfg.setUsername(aiSqlCfg.getReadonlyUsername().trim());
                cfg.setPassword(aiSqlCfg.getReadonlyPassword() == null ? "" : aiSqlCfg.getReadonlyPassword());
                cfg.setReadOnly(true);
                cfg.setMaximumPoolSize(4);
                cfg.setMinimumIdle(1);
                cfg.setConnectionTimeout(5000L);
                this.dedicatedReadonlyDataSource = new HikariDataSource(cfg);
                targetDs = this.dedicatedReadonlyDataSource;
                log.info("Text-to-SQL 已启用独立只读数据库账号连接池（user={}, queryTimeout={}s, maxRows={}）",
                        aiSqlCfg.getReadonlyUsername().trim(), timeoutSec, maxRows);
            }
        } else {
            log.info("Text-to-SQL 复用主数据源并强制施加查询边界（queryTimeout={}s, maxRows={}；对外部署可配 AI_READONLY_DB_USERNAME 启用独立只读账号）",
                    timeoutSec, maxRows);
        }

        JdbcTemplate template = new JdbcTemplate(targetDs);
        template.setQueryTimeout(timeoutSec);
        template.setMaxRows(maxRows);
        return template;
    }

    /**
     * 容器关闭时优雅回收独立只读连接池，避免云端重启残留闲置 RDS 连接。
     */
    @PreDestroy
    public void closeDedicatedReadonlyPool() {
        if (this.dedicatedReadonlyDataSource != null && !this.dedicatedReadonlyDataSource.isClosed()) {
            log.info("正在关闭 Text-to-SQL 独立只读数据库连接池...");
            this.dedicatedReadonlyDataSource.close();
        }
    }

    /**
     * 辅助校验：仅作为命名常量供注入使用。
     */
    public static final String BEAN_NAME = "aiReadonlyJdbcTemplate";
}
