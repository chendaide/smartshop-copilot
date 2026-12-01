package com.smartshop.monitor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;

/**
 * 数据源连通性 fail-fast 检查器。
 *
 * <p>在 ApplicationRunner 阶段（最高优先级）执行 {@code SELECT 1}，主动触发 Hikari 建池，
 * 规避连接池默认惰性启动导致的“MySQL 不可达却假启动成功”。失败时输出中文错误日志并终止启动。</p>
 */
@Component
@Order(Integer.MIN_VALUE)
public class DataSourceConnectivityChecker implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DataSourceConnectivityChecker.class);

    private final DataSource dataSource;
    private final DataSourceModeResolver modeResolver;

    /**
     * 构造方法注入数据源与模式解析器。
     *
     * @param dataSource   数据源
     * @param modeResolver 数据源模式解析器（用于输出目标主机）
     */
    public DataSourceConnectivityChecker(DataSource dataSource, DataSourceModeResolver modeResolver) {
        this.dataSource = dataSource;
        this.modeResolver = modeResolver;
    }

    /**
     * 执行数据源连通性检查。
     *
     * @param args 应用启动参数
     */
    @Override
    public void run(ApplicationArguments args) {
        String hostPort = modeResolver.resolveHostPort();
        String dbName = modeResolver.resolveDatabaseName();
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("SELECT 1");
            log.info("数据源连通性检查通过：已连接 {} / 数据库 {}", hostPort, dbName);
        } catch (Exception e) {
            String message = "数据源连接失败，应用终止启动。目标主机：" + hostPort
                    + "，数据库：" + dbName + "，底层原因：" + e.getMessage();
            log.error(message, e);
            throw new IllegalStateException(message, e);
        }
    }
}