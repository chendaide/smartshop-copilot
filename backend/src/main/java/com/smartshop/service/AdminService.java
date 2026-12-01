package com.smartshop.service;

import cn.hutool.crypto.digest.BCrypt;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.smartshop.auth.PasswordPolicyValidator;
import com.smartshop.auth.UserContext;
import com.smartshop.entity.ImportBatch;
import com.smartshop.entity.SalesOrder;
import com.smartshop.entity.StoreInfo;
import com.smartshop.entity.StoreProduct;
import com.smartshop.entity.SysUser;
import com.smartshop.mapper.ImportBatchMapper;
import com.smartshop.mapper.SalesOrderMapper;
import com.smartshop.mapper.StoreInfoMapper;
import com.smartshop.mapper.StoreProductMapper;
import com.smartshop.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 平台级超级管理员治理服务（RBAC：仅 ADMIN 可调用）。
 *
 * <p>覆盖全平台概览统计、多用户管理（启停与重置密码）、跨租户门店治理（清空/归档）与全平台导入批次审计回滚。</p>
 */
@Service
@RequiredArgsConstructor
public class AdminService {

    private final SysUserMapper sysUserMapper;
    private final StoreInfoMapper storeInfoMapper;
    private final SalesOrderMapper salesOrderMapper;
    private final StoreProductMapper storeProductMapper;
    private final ImportBatchMapper importBatchMapper;
    private final DataImportService dataImportService;
    private final CacheSupportService cacheSupportService;
    private final JdbcTemplate jdbcTemplate;

    /**
     * 获取全平台治理汇总指标。
     */
    public Map<String, Object> getOverview() {
        UserContext.requireAdmin();

        Long totalUsers = safeCount(sysUserMapper.selectCount(null));
        Long activeUsers = safeCount(sysUserMapper.selectCount(
                new LambdaQueryWrapper<SysUser>().eq(SysUser::getStatus, 1)));
        Long adminUsers = safeCount(sysUserMapper.selectCount(
                new LambdaQueryWrapper<SysUser>().eq(SysUser::getRoleCode, UserContext.ROLE_ADMIN)));

        Long activeStores = safeCount(storeInfoMapper.selectCount(
                new LambdaQueryWrapper<StoreInfo>().eq(StoreInfo::getStatus, 1)));
        Long archivedStores = safeCount(storeInfoMapper.selectCount(
                new LambdaQueryWrapper<StoreInfo>().eq(StoreInfo::getStatus, 0)));

        Long totalOrders = safeCount(salesOrderMapper.selectCount(null));
        Long totalProducts = safeCount(storeProductMapper.selectCount(null));

        Long totalBatches = safeCount(importBatchMapper.selectCount(null));
        Long activeBatches = safeCount(importBatchMapper.selectCount(
                new LambdaQueryWrapper<ImportBatch>().eq(ImportBatch::getStatus, 1)));
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        Long todayBatches = safeCount(importBatchMapper.selectCount(
                new LambdaQueryWrapper<ImportBatch>().ge(ImportBatch::getCreatedAt, todayStart)));

        Map<String, Object> overview = new LinkedHashMap<>();
        overview.put("totalUsers", totalUsers);
        overview.put("activeUsers", activeUsers);
        overview.put("disabledUsers", Math.max(0L, totalUsers - activeUsers));
        overview.put("adminUsers", adminUsers);
        overview.put("totalStores", activeStores);
        overview.put("archivedStores", archivedStores);
        overview.put("totalOrders", totalOrders);
        overview.put("totalProducts", totalProducts);
        overview.put("totalBatches", totalBatches);
        overview.put("activeBatches", activeBatches);
        overview.put("todayBatches", todayBatches);
        overview.put("platformStatus", "RUNNING");
        return overview;
    }

    /**
     * 查询全平台用户列表（脱敏，附带名下门店数与累计订单量，支持关键词过滤）。
     */
    public List<Map<String, Object>> listUsers(String keyword) {
        UserContext.requireAdmin();
        Long currentUserId = UserContext.requireUserId();

        List<SysUser> users = sysUserMapper.selectList(
                new LambdaQueryWrapper<SysUser>().orderByAsc(SysUser::getId));
        List<StoreInfo> allStores = storeInfoMapper.selectList(null);

        Map<Long, Long> storeOrderCountMap = queryCountByStore("SELECT store_id, COUNT(*) AS cnt FROM sales_order GROUP BY store_id");
        Map<Long, Integer> activeStoreCountByUser = new HashMap<>();
        Map<Long, Integer> totalStoreCountByUser = new HashMap<>();
        Map<Long, Long> orderCountByUser = new HashMap<>();

        for (StoreInfo s : allStores) {
            Long uid = s.getOwnerUserId();
            if (uid == null) {
                continue;
            }
            totalStoreCountByUser.merge(uid, 1, Integer::sum);
            if (Integer.valueOf(1).equals(s.getStatus())) {
                activeStoreCountByUser.merge(uid, 1, Integer::sum);
            }
            long sc = storeOrderCountMap.getOrDefault(s.getId(), 0L);
            orderCountByUser.merge(uid, sc, Long::sum);
        }

        String kw = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> result = new ArrayList<>();
        for (SysUser u : users) {
            if (StringUtils.hasText(kw) && !matchesUserKeyword(u, kw)) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>(AuthService.toSafeUserMap(u));
            item.put("storeCount", activeStoreCountByUser.getOrDefault(u.getId(), 0));
            item.put("totalStoreCount", totalStoreCountByUser.getOrDefault(u.getId(), 0));
            item.put("totalOrders", orderCountByUser.getOrDefault(u.getId(), 0L));
            item.put("isCurrentUser", Objects.equals(u.getId(), currentUserId));
            result.add(item);
        }
        return result;
    }

    /**
     * 启用或禁用指定用户（禁止禁用自己，也禁止禁用平台最后一个正常状态的 ADMIN）。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> updateUserStatus(Long targetUserId, Integer status) {
        UserContext.requireAdmin();
        if (targetUserId == null || targetUserId <= 0) {
            throw new IllegalArgumentException("无效的用户 ID");
        }
        if (!Integer.valueOf(0).equals(status) && !Integer.valueOf(1).equals(status)) {
            throw new IllegalArgumentException("状态值仅支持 1（启用）或 0（禁用）");
        }

        SysUser target = sysUserMapper.selectById(targetUserId);
        if (target == null) {
            throw new IllegalArgumentException("目标用户不存在");
        }

        Long currentUserId = UserContext.requireUserId();
        if (Integer.valueOf(0).equals(status)) {
            if (Objects.equals(currentUserId, targetUserId)) {
                throw new IllegalArgumentException("无法禁用当前正在登录的管理员账号");
            }
            if (UserContext.ROLE_ADMIN.equalsIgnoreCase(target.getRoleCode()) && Integer.valueOf(1).equals(target.getStatus())) {
                Long activeAdmins = safeCount(sysUserMapper.selectCount(
                        new LambdaQueryWrapper<SysUser>()
                                .eq(SysUser::getRoleCode, UserContext.ROLE_ADMIN)
                                .eq(SysUser::getStatus, 1)
                ));
                if (activeAdmins <= 1L) {
                    throw new IllegalArgumentException("平台至少需保留一位正常状态的超级管理员，无法禁用最后一个 ADMIN");
                }
            }
        }

        target.setStatus(status);
        // 定向仅更新状态列，避免并发覆写用户个人资料或密码哈希
        sysUserMapper.update(
                null,
                new UpdateWrapper<SysUser>()
                        .eq("id", targetUserId)
                        .set("status", status)
        );

        Map<String, Object> res = new LinkedHashMap<>(AuthService.toSafeUserMap(target));
        res.put("message", Integer.valueOf(1).equals(status)
                ? ("已启用账号「" + target.getUsername() + "」")
                : ("已禁用账号「" + target.getUsername() + "」，其既有登录态将立即失效"));
        return res;
    }

    /**
     * 重置指定用户登录密码（强制要求显式传入独立临时密码，禁止公开默认值，并在重置后原子递增 tokenVersion 立即撤销既有会话）。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> resetUserPassword(Long targetUserId, String newPassword) {
        UserContext.requireAdmin();
        if (targetUserId == null || targetUserId <= 0) {
            throw new IllegalArgumentException("无效的用户 ID");
        }
        SysUser target = sysUserMapper.selectById(targetUserId);
        if (target == null) {
            throw new IllegalArgumentException("目标用户不存在");
        }

        PasswordPolicyValidator.validateStrongPassword(newPassword, target.getUsername(), 8, "临时重置密码");
        String finalPassword = newPassword.trim();
        String newHash = BCrypt.hashpw(finalPassword);

        int nextTokenVersion = (target.getTokenVersion() == null || target.getTokenVersion() < 1)
                ? 2
                : (target.getTokenVersion() + 1);
        // 同步更新内存视图并在数据库层执行单语句原子更新，防止并发资料保存回写旧值
        target.setPasswordHash(newHash);
        target.setTokenVersion(nextTokenVersion);
        sysUserMapper.update(
                null,
                new UpdateWrapper<SysUser>()
                        .eq("id", targetUserId)
                        .set("password_hash", newHash)
                        .setSql("token_version = COALESCE(token_version, 1) + 1")
        );

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("userId", target.getId());
        res.put("username", target.getUsername());
        res.put("sessionsRevoked", true);
        res.put("tokenVersion", nextTokenVersion);
        res.put("message", "已成功重置账号「" + target.getUsername() + "」的临时密码，该账号既有登录会话已全部立即失效");
        return res;
    }

    /**
     * 彻底删除指定用户及其名下全部门店、订单、商品与审计记录（禁止删除当前登录管理员与最后一位 ADMIN）。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> deleteUser(Long targetUserId) {
        UserContext.requireAdmin();
        if (targetUserId == null || targetUserId <= 0) {
            throw new IllegalArgumentException("无效的用户 ID");
        }
        Long currentUserId = UserContext.requireUserId();
        if (Objects.equals(currentUserId, targetUserId)) {
            throw new IllegalArgumentException("无法删除当前正在登录的管理员账号");
        }

        SysUser target = sysUserMapper.selectById(targetUserId);
        if (target == null) {
            throw new IllegalArgumentException("目标用户不存在");
        }
        if (UserContext.ROLE_ADMIN.equalsIgnoreCase(target.getRoleCode())) {
            Long totalAdmins = safeCount(sysUserMapper.selectCount(
                    new LambdaQueryWrapper<SysUser>().eq(SysUser::getRoleCode, UserContext.ROLE_ADMIN)
            ));
            if (totalAdmins <= 1L) {
                throw new IllegalArgumentException("平台至少需保留一位超级管理员，无法删除最后一个 ADMIN");
            }
        }

        List<StoreInfo> ownedStores = storeInfoMapper.selectList(
                new LambdaQueryWrapper<StoreInfo>().eq(StoreInfo::getOwnerUserId, targetUserId));
        long totalDeletedOrders = 0L;
        for (StoreInfo store : ownedStores) {
            Long sid = store.getId();
            Map<String, Object> clearRes = dataImportService.clearStoreBusinessData(sid);
            Object deletedOrderObj = clearRes.get("deletedOrders");
            if (deletedOrderObj instanceof Number n) {
                totalDeletedOrders += n.longValue();
            }
            // 清理门店级导入批次与 AI 问答审计日志，避免留下孤立记录
            jdbcTemplate.update("DELETE FROM import_batch WHERE store_id = ?", sid);
            jdbcTemplate.update("DELETE FROM ai_chat_log WHERE store_id = ?", sid);
            storeInfoMapper.deleteById(sid);
        }

        sysUserMapper.deleteById(targetUserId);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("userId", targetUserId);
        res.put("username", target.getUsername());
        res.put("deletedStores", ownedStores.size());
        res.put("deletedOrders", totalDeletedOrders);
        res.put("message", String.format("已彻底删除用户「%s」，同步清理 %d 家门店与 %d 条订单流水",
                target.getUsername(), ownedStores.size(), totalDeletedOrders));
        return res;
    }

    /**
     * 跨租户查询全平台所有门店（附带归属老板、订单数、SKU 数、最近导入时间与状态）。
     */
    public List<Map<String, Object>> listStores(String keyword, Integer statusFilter) {
        UserContext.requireAdmin();

        LambdaQueryWrapper<StoreInfo> query = new LambdaQueryWrapper<StoreInfo>()
                .orderByDesc(StoreInfo::getStatus)
                .orderByAsc(StoreInfo::getId);
        if (statusFilter != null) {
            query.eq(StoreInfo::getStatus, statusFilter);
        }
        List<StoreInfo> stores = storeInfoMapper.selectList(query);

        Map<Long, SysUser> userMap = new HashMap<>();
        for (SysUser u : sysUserMapper.selectList(null)) {
            userMap.put(u.getId(), u);
        }

        // 统计每位老板当前在营门店数，供前端对最后一家门店做醒目二次提示
        Map<Long, Integer> ownerActiveStoreCountMap = new HashMap<>();
        for (StoreInfo s : storeInfoMapper.selectList(
                new LambdaQueryWrapper<StoreInfo>().eq(StoreInfo::getStatus, 1))) {
            if (s.getOwnerUserId() != null) {
                ownerActiveStoreCountMap.merge(s.getOwnerUserId(), 1, Integer::sum);
            }
        }

        Map<Long, Long> orderCountMap = queryCountByStore("SELECT store_id, COUNT(*) AS cnt FROM sales_order GROUP BY store_id");
        Map<Long, Long> skuCountMap = queryCountByStore("SELECT store_id, COUNT(*) AS cnt FROM store_product GROUP BY store_id");
        Map<Long, LocalDateTime> lastBatchImportMap = queryMaxTimeByStore(
                "SELECT store_id, MAX(created_at) AS latest_at FROM import_batch GROUP BY store_id");
        Map<Long, LocalDateTime> lastOrderTimeMap = queryMaxTimeByStore(
                "SELECT store_id, MAX(created_at) AS latest_at FROM sales_order GROUP BY store_id");

        String kw = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> result = new ArrayList<>();
        for (StoreInfo s : stores) {
            SysUser owner = userMap.get(s.getOwnerUserId());
            if (StringUtils.hasText(kw) && !matchesStoreKeyword(s, owner, kw)) {
                continue;
            }
            LocalDateTime lastImportAt = lastBatchImportMap.getOrDefault(s.getId(), lastOrderTimeMap.get(s.getId()));

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", s.getId());
            item.put("storeName", s.getStoreName());
            item.put("industryType", s.getIndustryType());
            item.put("city", s.getCity());
            item.put("address", s.getAddress());
            item.put("businessHours", s.getBusinessHours());
            item.put("marginThreshold", s.getMarginThreshold());
            item.put("status", s.getStatus());
            item.put("createdAt", s.getCreatedAt());
            item.put("ownerUserId", s.getOwnerUserId());
            item.put("ownerUsername", owner != null ? owner.getUsername() : "未知用户");
            item.put("ownerNickname", owner != null ? owner.getNickname() : "未知");
            item.put("ownerStatus", owner != null ? owner.getStatus() : 0);
            item.put("ownerActiveStoreCount", ownerActiveStoreCountMap.getOrDefault(s.getOwnerUserId(), 0));
            item.put("orderCount", orderCountMap.getOrDefault(s.getId(), 0L));
            item.put("skuCount", skuCountMap.getOrDefault(s.getId(), 0L));
            item.put("lastImportAt", lastImportAt);
            result.add(item);
        }
        return result;
    }

    /**
     * 管理员一键清空任意门店的全部业务数据（恢复空白店并清缓存）。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> clearStoreData(Long storeId) {
        UserContext.requireAdmin();
        StoreInfo store = storeInfoMapper.selectById(storeId);
        if (store == null) {
            throw new IllegalArgumentException("目标门店不存在");
        }
        Map<String, Object> res = dataImportService.clearStoreBusinessData(storeId);
        res.put("storeName", store.getStoreName());
        res.put("ownerUserId", store.getOwnerUserId());
        return res;
    }

    /**
     * 管理员归档清理测试废店（逻辑归档 status=0，保留历史审计记录并提示归属用户剩余在营门店数）。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> archiveStore(Long storeId) {
        UserContext.requireAdmin();
        if (storeId == null || storeId <= 0) {
            throw new IllegalArgumentException("无效的门店 ID");
        }
        StoreInfo store = storeInfoMapper.selectById(storeId);
        if (store == null) {
            throw new IllegalArgumentException("目标门店不存在");
        }
        if (Integer.valueOf(0).equals(store.getStatus())) {
            Map<String, Object> already = new LinkedHashMap<>();
            already.put("storeId", storeId);
            already.put("storeName", store.getStoreName());
            already.put("ownerUserId", store.getOwnerUserId());
            already.put("message", "门店「" + store.getStoreName() + "」此前已归档");
            return already;
        }

        store.setStatus(0);
        storeInfoMapper.updateById(store);
        cacheSupportService.clearDashboardCache(storeId);

        Long remainingActiveStores = safeCount(storeInfoMapper.selectCount(
                new LambdaQueryWrapper<StoreInfo>()
                        .eq(StoreInfo::getOwnerUserId, store.getOwnerUserId())
                        .eq(StoreInfo::getStatus, 1)
        ));

        String msg = remainingActiveStores == 0L
                ? String.format("已归档门店「%s」（提示：该归属账号当前已无在营门店，需重新建店方可查看单店看板）", store.getStoreName())
                : String.format("已归档门店「%s」（归属账号名下仍保留 %d 家在营门店）", store.getStoreName(), remainingActiveStores);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("storeId", storeId);
        res.put("storeName", store.getStoreName());
        res.put("ownerUserId", store.getOwnerUserId());
        res.put("remainingActiveStores", remainingActiveStores);
        res.put("message", msg);
        return res;
    }

    /**
     * 查询全平台账单导入批次审计日志（在 SQL 层先按状态与关键词全量筛选，再按最新倒序 LIMIT 截断，绝不漏搜历史旧批次）。
     */
    public List<Map<String, Object>> listBatches(String keyword, Integer statusFilter, int limit) {
        UserContext.requireAdmin();
        int safeLimit = Math.max(10, Math.min(200, limit <= 0 ? 50 : limit));

        StringBuilder sql = new StringBuilder(
                "SELECT b.id, b.store_id, b.operator_user_id, b.operator_username, b.file_name, "
                        + "b.import_type, b.total_rows, b.imported_rows, b.new_sku_count, b.aligned_date_range, "
                        + "b.status, b.created_at, b.rolled_back_at, "
                        + "s.store_name, s.industry_type, u.username AS owner_username "
                        + "FROM import_batch b "
                        + "LEFT JOIN store_info s ON b.store_id = s.id "
                        + "LEFT JOIN sys_user u ON s.owner_user_id = u.id "
                        + "WHERE 1 = 1 ");
        List<Object> params = new ArrayList<>();

        if (statusFilter != null) {
            sql.append("AND b.status = ? ");
            params.add(statusFilter);
        }
        String kw = keyword == null ? "" : keyword.trim();
        if (StringUtils.hasText(kw)) {
            String escaped = kw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            String pattern = "%" + escaped + "%";
            sql.append("AND (")
                    .append("b.file_name LIKE ? ESCAPE '\\\\' ")
                    .append("OR COALESCE(s.store_name, CONCAT('门店 #', b.store_id)) LIKE ? ESCAPE '\\\\' ")
                    .append("OR COALESCE(b.operator_username, 'system') LIKE ? ESCAPE '\\\\' ")
                    .append("OR b.import_type LIKE ? ESCAPE '\\\\' ")
                    .append("OR COALESCE(u.username, '') LIKE ? ESCAPE '\\\\' ")
                    .append("OR COALESCE(u.nickname, '') LIKE ? ESCAPE '\\\\'")
                    .append(") ");
            for (int i = 0; i < 6; i++) {
                params.add(pattern);
            }
        }
        sql.append("ORDER BY b.id DESC LIMIT ?");
        params.add(safeLimit);

        return jdbcTemplate.query(sql.toString(), (rs, rowNum) -> {
            long storeId = rs.getLong("store_id");
            String storeName = rs.getString("store_name");
            String opName = rs.getString("operator_username");
            Timestamp createdTs = rs.getTimestamp("created_at");
            Timestamp rolledTs = rs.getTimestamp("rolled_back_at");
            long opUserId = rs.getLong("operator_user_id");
            Long opUserIdVal = rs.wasNull() ? null : opUserId;

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", rs.getLong("id"));
            item.put("storeId", storeId);
            item.put("storeName", StringUtils.hasText(storeName) ? storeName : ("门店 #" + storeId));
            item.put("industryType", rs.getString("industry_type") == null ? "" : rs.getString("industry_type"));
            item.put("ownerUsername", rs.getString("owner_username") == null ? "" : rs.getString("owner_username"));
            item.put("operatorUserId", opUserIdVal);
            item.put("operatorUsername", StringUtils.hasText(opName) ? opName : "system");
            item.put("fileName", rs.getString("file_name"));
            item.put("importType", rs.getString("import_type"));
            item.put("totalRows", rs.getInt("total_rows"));
            item.put("importedRows", rs.getInt("imported_rows"));
            item.put("newSkuCount", rs.getInt("new_sku_count"));
            item.put("alignedDateRange", rs.getString("aligned_date_range"));
            item.put("status", rs.getInt("status"));
            item.put("createdAt", createdTs == null ? null : createdTs.toLocalDateTime());
            item.put("rolledBackAt", rolledTs == null ? null : rolledTs.toLocalDateTime());
            return item;
        }, params.toArray());
    }

    /**
     * 管理员跨门店撤销指定导入批次。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> rollbackBatch(Long batchId) {
        UserContext.requireAdmin();
        Map<String, Object> res = dataImportService.rollbackBatchByAdmin(batchId);
        Object sidObj = res.get("storeId");
        if (sidObj instanceof Long sid) {
            StoreInfo store = storeInfoMapper.selectById(sid);
            if (store != null) {
                res.put("storeName", store.getStoreName());
            }
        }
        return res;
    }

    private Map<Long, Long> queryCountByStore(String sql) {
        Map<Long, Long> map = new HashMap<>();
        jdbcTemplate.query(sql, rs -> {
            long storeId = rs.getLong("store_id");
            long cnt = rs.getLong("cnt");
            map.put(storeId, cnt);
        });
        return map;
    }

    private Map<Long, LocalDateTime> queryMaxTimeByStore(String sql) {
        Map<Long, LocalDateTime> map = new HashMap<>();
        jdbcTemplate.query(sql, rs -> {
            long storeId = rs.getLong("store_id");
            Timestamp ts = rs.getTimestamp("latest_at");
            if (ts != null) {
                map.put(storeId, ts.toLocalDateTime());
            }
        });
        return map;
    }

    private boolean matchesUserKeyword(SysUser u, String kw) {
        return containsIgnoreCase(u.getUsername(), kw)
                || containsIgnoreCase(u.getNickname(), kw)
                || containsIgnoreCase(u.getPhone(), kw)
                || containsIgnoreCase(u.getEmail(), kw)
                || containsIgnoreCase(u.getRole(), kw)
                || containsIgnoreCase(u.getRoleCode(), kw);
    }

    private boolean matchesStoreKeyword(StoreInfo s, SysUser owner, String kw) {
        return containsIgnoreCase(s.getStoreName(), kw)
                || containsIgnoreCase(s.getIndustryType(), kw)
                || containsIgnoreCase(s.getCity(), kw)
                || (owner != null && (containsIgnoreCase(owner.getUsername(), kw) || containsIgnoreCase(owner.getNickname(), kw)));
    }

    private boolean containsIgnoreCase(String text, String kwLower) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(kwLower);
    }

    private Long safeCount(Long val) {
        return val == null ? 0L : val;
    }
}
