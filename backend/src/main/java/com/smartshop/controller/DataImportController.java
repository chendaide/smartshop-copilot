package com.smartshop.controller;

import com.smartshop.common.ApiResponse;
import com.smartshop.entity.ImportBatch;
import com.smartshop.service.DataImportService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * 模块 1：AI 异构账单智能识别（Smart ETL）、CSV 流水导入与脱敏模拟数据集重置 REST 接口。
 */
@RestController
@RequestMapping("/api/data")
@RequiredArgsConstructor
public class DataImportController {

    private final DataImportService dataImportService;

    /**
     * AI 智能表头识别与字段映射（接收原始表头 + 前 5 行样本，返回标准字段映射与置信度）。
     */
    @PostMapping("/infer-mapping")
    public ApiResponse<Map<String, Object>> inferMapping(@RequestBody Map<String, Object> req) {
        return ApiResponse.ok(dataImportService.inferMapping(req));
    }

    /**
     * 按确认后的字段映射批量清洗异构账单、自动建档新 SKU 并按当前门店 store_id 隔离入库。
     */
    @PostMapping("/import-mapped")
    public ApiResponse<Map<String, Object>> importMapped(@RequestBody Map<String, Object> req) {
        return ApiResponse.ok(dataImportService.importMappedData(req));
    }

    /**
     * 上传 POS/外卖流水 CSV 文件并自动清洗入库。
     */
    @PostMapping("/import-csv")
    public ApiResponse<Map<String, Object>> importCsv(@RequestParam("file") MultipartFile file) {
        return ApiResponse.ok(dataImportService.importCsv(file));
    }

    /**
     * 一键重置当前门店的 30 天脱敏餐饮门店示例数据集（若门店存在真实导入流水将被拦截保护）。
     */
    @PostMapping("/init-demo")
    public ApiResponse<Map<String, Object>> initDemo(
            @RequestParam(defaultValue = "false") boolean forceOverwrite) {
        return ApiResponse.ok(dataImportService.initDemoData(forceOverwrite));
    }

    /**
     * 查询当前门店最近 20 条账单导入批次审计记录。
     */
    @GetMapping("/batches")
    public ApiResponse<List<ImportBatch>> listBatches() {
        return ApiResponse.ok(dataImportService.listCurrentStoreBatches());
    }

    /**
     * 单批次撤销回滚：精准删除当前门店该批次写入的订单流水并刷新大屏缓存。
     */
    @PostMapping("/batches/{batchId}/rollback")
    public ApiResponse<Map<String, Object>> rollbackBatch(@PathVariable Long batchId) {
        return ApiResponse.ok(dataImportService.rollbackCurrentStoreBatch(batchId));
    }

    /**
     * 一键清空当前门店全部业务数据并恢复空白门店（保留门店本身档案）。
     */
    @PostMapping("/clear-store-data")
    public ApiResponse<Map<String, Object>> clearStoreData() {
        return ApiResponse.ok(dataImportService.clearCurrentStoreData());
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
