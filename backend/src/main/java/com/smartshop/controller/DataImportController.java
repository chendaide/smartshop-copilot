package com.smartshop.controller;

import com.smartshop.common.ApiResponse;
import com.smartshop.service.DataImportService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 模块 1：CSV 流水数据导入与脱敏模拟数据集一键重置 REST 接口。
 */
@RestController
@RequestMapping("/api/data")
@RequiredArgsConstructor
public class DataImportController {

    private final DataImportService dataImportService;

    /**
     * 上传 POS/外卖流水 CSV 文件并自动清洗入库。
     */
    @PostMapping("/import-csv")
    public ApiResponse<Map<String, Object>> importCsv(@RequestParam("file") MultipartFile file) {
        return ApiResponse.ok(dataImportService.importCsv(file));
    }

    /**
     * 一键重置 30 天脱敏餐饮门店示例数据集。
     */
    @PostMapping("/init-demo")
    public ApiResponse<Map<String, Object>> initDemo() {
        return ApiResponse.ok(dataImportService.initDemoData());
    }

    /**
     * 下载标准 CSV 订单流水导入模板。
     */
    @GetMapping("/template-csv")
    public ResponseEntity<byte[]> downloadTemplate() {
        byte[] bytes = ("\uFEFF" + dataImportService.buildCsvTemplate()).getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=smartshop_orders_template.csv")
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .body(bytes);
    }
}
