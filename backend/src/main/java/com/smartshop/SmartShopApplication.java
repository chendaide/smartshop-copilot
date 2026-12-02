package com.smartshop;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 智店副驾后端应用启动类。
 *
 * <p>这是“智店副驾——面向中小餐饮/零售门店的 AI 经营诊断与智能决策平台”的后端服务入口，
 * 默认监听 8080 端口，采用 Spring Boot 3 单类启动方式。</p>
 */
@SpringBootApplication
@EnableScheduling
@MapperScan("com.smartshop.mapper")
public class SmartShopApplication {

    /**
     * 应用主入口。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        SpringApplication.run(SmartShopApplication.class, args);
    }
}