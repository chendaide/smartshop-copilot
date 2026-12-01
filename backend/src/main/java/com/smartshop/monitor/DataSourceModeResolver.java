package com.smartshop.monitor;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 数据源模式判定器。
 *
 * <p>从 {@code spring.datasource.url} 解析主机地址，判定当前连接的是
 * “本地 MySQL”还是“华为云 RDS”，供启动横幅与自检接口展示。</p>
 */
@Component
public class DataSourceModeResolver {

    private final Environment environment;

    /**
     * 构造方法注入 Spring 环境。
     *
     * @param environment Spring 环境（读取数据源 URL）
     */
    public DataSourceModeResolver(Environment environment) {
        this.environment = environment;
    }

    /**
     * 解析数据源 URL 中的主机与端口。
     *
     * @return host:port 字符串；解析失败返回 "UNKNOWN"
     */
    public String resolveHostPort() {
        String url = getUrl();
        if (url == null) {
            return "UNKNOWN";
        }
        try {
            int start = url.indexOf("//");
            if (start < 0) {
                return "UNKNOWN";
            }
            String rest = url.substring(start + 2);
            int end = rest.indexOf('/');
            if (end < 0) {
                end = rest.length();
            }
            String hostPort = rest.substring(0, end);
            return hostPort.isEmpty() ? "UNKNOWN" : hostPort;
        } catch (Exception e) {
            return "UNKNOWN";
        }
    }

    /**
     * 判定数据源模式。
     *
     * @return “本地 MySQL” / “华为云 RDS” / “UNKNOWN”
     */
    public String resolve() {
        String hostPort = resolveHostPort();
        if ("UNKNOWN".equals(hostPort)) {
            return "UNKNOWN";
        }
        String host = hostPort.contains(":") ? hostPort.substring(0, hostPort.indexOf(':')) : hostPort;
        if ("localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host)) {
            return "本地 MySQL";
        }
        return "华为云 RDS";
    }

    /**
     * 解析数据库名。
     *
     * @return 数据库名；解析失败返回空串
     */
    public String resolveDatabaseName() {
        String url = getUrl();
        if (url == null) {
            return "";
        }
        int hostSlash = url.indexOf('/', url.indexOf("//") + 2);
        if (hostSlash < 0 || hostSlash + 1 >= url.length()) {
            return "";
        }
        String rest = url.substring(hostSlash + 1);
        int q = rest.indexOf('?');
        return q >= 0 ? rest.substring(0, q) : rest;
    }

    /**
     * 读取数据源 URL。
     *
     * @return 数据源 URL；未配置返回 null
     */
    private String getUrl() {
        return environment.getProperty("spring.datasource.url");
    }
}