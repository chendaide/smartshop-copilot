package com.smartshop.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smartshop.auth.UserContext;
import com.smartshop.entity.AnomalyAlert;
import com.smartshop.entity.StoreInfo;
import com.smartshop.mapper.AnomalyAlertMapper;
import com.smartshop.mapper.StoreInfoMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 多门店管理服务（查询、新建、编辑、归档/删除）。
 */
@Service
@RequiredArgsConstructor
public class StoreService {

    private final StoreInfoMapper storeInfoMapper;
    private final AnomalyAlertMapper anomalyAlertMapper;
    private final DataImportService dataImportService;
    private final CacheSupportService cacheSupportService;

    /**
     * 查询当前登录用户名下的全部在营门店。
     */
    public List<StoreInfo> listMyStores() {
        Long userId = UserContext.requireUserId();
        return storeInfoMapper.selectList(
                new LambdaQueryWrapper<StoreInfo>()
                        .eq(StoreInfo::getOwnerUserId, userId)
                        .eq(StoreInfo::getStatus, 1)
                        .orderByAsc(StoreInfo::getId)
        );
    }

    /**
     * 新建一家餐馆门店（支持空白门店或自动填充 30 天示例数据）。
     */
    @Transactional(rollbackFor = Exception.class)
    public StoreInfo createStore(Map<String, Object> req) {
        Long userId = UserContext.requireUserId();
        String storeName = getStr(req, "storeName");
        if (!StringUtils.hasText(storeName)) {
            throw new IllegalArgumentException("请输入门店名称");
        }

        StoreInfo store = new StoreInfo();
        store.setOwnerUserId(userId);
        store.setStoreName(storeName);
        store.setIndustryType(StringUtils.hasText(getStr(req, "industryType")) ? getStr(req, "industryType") : "轻食餐吧");
        store.setCity(StringUtils.hasText(getStr(req, "city")) ? getStr(req, "city") : "上海市");
        store.setAddress(getStr(req, "address"));
        store.setContactPhone(getStr(req, "contactPhone"));
        store.setBusinessHours(StringUtils.hasText(getStr(req, "businessHours")) ? getStr(req, "businessHours") : "09:00-22:00");
        store.setMarginThreshold(parseThreshold(req.get("marginThreshold")));
        store.setStatus(1);
        storeInfoMapper.insert(store);

        boolean seedDemo = Boolean.parseBoolean(String.valueOf(req.getOrDefault("seedDemo", false)));
        if (seedDemo) {
            dataImportService.seedStoreDemoData(store.getId(), store.getIndustryType());
        }
        return store;
    }

    /**
     * 编辑指定门店信息（严格校验门店归属当前用户）。
     */
    public StoreInfo updateStore(Long id, Map<String, Object> req) {
        Long userId = UserContext.requireUserId();
        StoreInfo store = storeInfoMapper.selectOne(
                new LambdaQueryWrapper<StoreInfo>()
                        .eq(StoreInfo::getId, id)
                        .eq(StoreInfo::getOwnerUserId, userId)
                        .eq(StoreInfo::getStatus, 1)
                        .last("LIMIT 1")
        );
        if (store == null) {
            throw new IllegalArgumentException("门店不存在或无权操作");
        }
        if (req.containsKey("storeName")) {
            String name = getStr(req, "storeName");
            if (!StringUtils.hasText(name)) {
                throw new IllegalArgumentException("门店名称不能为空");
            }
            store.setStoreName(name);
        }
        if (req.containsKey("industryType") && StringUtils.hasText(getStr(req, "industryType"))) {
            store.setIndustryType(getStr(req, "industryType"));
        }
        if (req.containsKey("city")) {
            store.setCity(getStr(req, "city"));
        }
        if (req.containsKey("address")) {
            store.setAddress(getStr(req, "address"));
        }
        if (req.containsKey("contactPhone")) {
            store.setContactPhone(getStr(req, "contactPhone"));
        }
        if (req.containsKey("businessHours")) {
            store.setBusinessHours(getStr(req, "businessHours"));
        }
        boolean thresholdChanged = false;
        if (req.containsKey("marginThreshold")) {
            BigDecimal newThreshold = parseThreshold(req.get("marginThreshold"));
            thresholdChanged = store.getMarginThreshold() == null
                    || store.getMarginThreshold().compareTo(newThreshold) != 0;
            store.setMarginThreshold(newThreshold);
        }
        storeInfoMapper.updateById(store);
        if (thresholdChanged) {
            anomalyAlertMapper.delete(new LambdaQueryWrapper<AnomalyAlert>()
                    .eq(AnomalyAlert::getStoreId, store.getId())
                    .eq(AnomalyAlert::getAlertType, "低毛利预警")
                    .eq(AnomalyAlert::getStatus, 0));
        }
        cacheSupportService.clearDashboardCache(store.getId());
        return store;
    }

    /**
     * 归档/删除指定门店（禁止删除名下最后一家门店）。
     */
    public void deleteStore(Long id) {
        Long userId = UserContext.requireUserId();
        List<StoreInfo> stores = listMyStores();
        if (stores.size() <= 1) {
            throw new IllegalArgumentException("至少需要保留一家在营门店，无法删除最后一家门店");
        }
        StoreInfo target = stores.stream()
                .filter(s -> s.getId().equals(id))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("门店不存在或无权删除"));
        target.setStatus(0);
        storeInfoMapper.updateById(target);
        cacheSupportService.clearDashboardCache(target.getId());
    }

    private BigDecimal parseThreshold(Object val) {
        if (val == null || !StringUtils.hasText(String.valueOf(val))) {
            return new BigDecimal("25.00");
        }
        try {
            BigDecimal bd = new BigDecimal(String.valueOf(val));
            if (bd.compareTo(BigDecimal.valueOf(5)) < 0 || bd.compareTo(BigDecimal.valueOf(80)) > 0) {
                return new BigDecimal("25.00");
            }
            return bd;
        } catch (Exception ex) {
            return new BigDecimal("25.00");
        }
    }

    private String getStr(Map<String, Object> req, String key) {
        Object val = req.get(key);
        return val == null ? "" : String.valueOf(val).trim();
    }
}
