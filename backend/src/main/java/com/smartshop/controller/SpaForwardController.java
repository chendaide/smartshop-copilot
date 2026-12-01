package com.smartshop.controller;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Vue 3 SPA 前端路由兜底控制器（永久生效）。
 *
 * <p>当通过前后端一体打包部署到华为云 ECS 单端口（8080）时，
 * 浏览器直接刷新前端子路由（如 /dashboard、/ai-analyst、/restock 等）
 * 会自动转发至 /index.html，由 Vue Router 接管页面渲染；
 * /api/**、/actuator/** 以及带文件后缀的静态资源均不受影响。</p>
 */
@Controller
public class SpaForwardController {

    /**
     * 匹配所有不含点号（非静态文件）且非 api/actuator 前缀的一级与二级前端路由。
     */
    @GetMapping(value = {
            "/{path:^(?!api|actuator|assets)[^\\.]*}",
            "/{path:^(?!api|actuator|assets)[^\\.]*}/{subPath:[^\\.]*}"
    })
    public String forwardToIndex() {
        return "forward:/index.html";
    }
}
