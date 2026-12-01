package com.smartshop.config;

import com.smartshop.service.AuthService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * 应用启动期超级管理员显式引导初始化器。
 *
 * <p>仅当运维显式配置 {@code smartshop.admin.bootstrap-enabled=true} 并通过环境变量
 * {@code ADMIN_BOOTSTRAP_PASSWORD} 注入独立强密码时才会创建超级管理员。
 * 配置不合规或存在同名普通账号冲突时直接抛出异常快速失败（Fail-Fast），绝不降级使用公开默认密码或自动提权。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AdminBootstrapInitializer implements ApplicationRunner {

    private final AuthService authService;

    @Override
    public void run(ApplicationArguments args) {
        try {
            authService.bootstrapAdminIfConfigured();
        } catch (DataAccessException ex) {
            log.warn("启动期检查管理员引导状态失败（若为存量旧库，请先执行 backend/src/main/resources/sql/migrate_v3_admin_and_batch.sql）: {}",
                    ex.getMessage());
        }
    }
}
