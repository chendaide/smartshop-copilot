package com.smartshop.config;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.web.server.PortInUseException;

/**
 * 端口占用启动失败中文诊断器。
 *
 * <p>匹配端口占用异常，输出中文诊断信息（占用端口号 + 释放端口或改用 SERVER_PORT 环境变量的建议），
 * 提升开发者排障体验。通过 META-INF/spring.factories 注册到 Spring Boot 失败分析机制。</p>
 */
public class PortConflictFailureAnalyzer extends AbstractFailureAnalyzer<PortInUseException> {

    /**
     * 分析端口占用异常并生成中文诊断。
     *
     * @param rootFailure 根因异常
     * @param cause       当前异常（端口占用）
     * @return 中文诊断结果
     */
    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, PortInUseException cause) {
        String port = String.valueOf(cause.getPort());
        String description = "服务端口 " + port + " 已被其他进程占用，应用无法启动。";
        String action = "请释放端口 " + port + "（结束占用该端口的进程），"
                + "或通过环境变量 SERVER_PORT 指定其他端口后重新启动。";
        return new FailureAnalysis(description, action, cause);
    }
}