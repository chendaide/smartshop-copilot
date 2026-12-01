package com.smartshop.controller;

import com.smartshop.common.ApiResponse;
import com.smartshop.entity.StoreInfo;
import com.smartshop.service.StoreService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 多门店管理 REST 控制器。
 */
@RestController
@RequestMapping("/api/stores")
@RequiredArgsConstructor
public class StoreController {

    private final StoreService storeService;

    /**
     * 查询当前用户名下全部在营门店。
     */
    @GetMapping
    public ApiResponse<List<StoreInfo>> listStores() {
        return ApiResponse.ok(storeService.listMyStores());
    }

    /**
     * 新建门店（支持空白门店或自动填充 30 天示例数据）。
     */
    @PostMapping
    public ApiResponse<StoreInfo> createStore(@RequestBody Map<String, Object> req) {
        return ApiResponse.ok(storeService.createStore(req));
    }

    /**
     * 编辑指定门店信息与默认毛利警戒红线。
     */
    @PutMapping("/{id}")
    public ApiResponse<StoreInfo> updateStore(@PathVariable Long id, @RequestBody Map<String, Object> req) {
        return ApiResponse.ok(storeService.updateStore(id, req));
    }

    /**
     * 归档/删除指定门店（禁止删除名下最后一家门店）。
     */
    @DeleteMapping("/{id}")
    public ApiResponse<String> deleteStore(@PathVariable Long id) {
        storeService.deleteStore(id);
        return ApiResponse.ok("门店已归档删除");
    }
}
