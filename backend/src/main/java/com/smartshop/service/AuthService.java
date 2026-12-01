package com.smartshop.service;

import cn.hutool.crypto.digest.BCrypt;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smartshop.auth.JwtTokenService;
import com.smartshop.auth.PasswordPolicyValidator;
import com.smartshop.auth.UserContext;
import com.smartshop.config.SmartShopProperties;
import com.smartshop.entity.StoreInfo;
import com.smartshop.entity.SysUser;
import com.smartshop.mapper.StoreInfoMapper;
import com.smartshop.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 用户认证服务（注册、登录、演示账号一键免密登录与显式配置驱动的超级管理员引导）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    /** 系统保留的专用演示与迁移用户名（严禁普通注册或管理员引导占用）。 */
    private static final String DEMO_USERNAME = "demo";
    private static final String LEGACY_OWNER_USERNAME = "legacy_owner";

    private final SysUserMapper sysUserMapper;
    private final StoreInfoMapper storeInfoMapper;
    private final JwtTokenService jwtTokenService;
    private final DataImportService dataImportService;
    private final SmartShopProperties properties;

    /**
     * 注册新用户并自动创建第一家门店（可选是否填充 30 天示例数据），注册后自动签发 Token。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> register(Map<String, Object> req) {
        String username = getStr(req, "username");
        String password = getStr(req, "password");
        String nickname = getStr(req, "nickname");
        String phone = getStr(req, "phone");
        String email = getStr(req, "email");
        String storeName = getStr(req, "storeName");
        String industryType = getStr(req, "industryType");
        boolean seedDemo = Boolean.parseBoolean(String.valueOf(req.getOrDefault("seedDemo", false)));

        if (!StringUtils.hasText(username) || username.length() < 3 || username.length() > 32) {
            throw new IllegalArgumentException("用户名长度需在 3~32 位之间");
        }
        if (isReservedSystemUsername(username)) {
            throw new IllegalArgumentException("该用户名为系统保留演示/迁移账号，请更换其他用户名");
        }
        if (!StringUtils.hasText(password) || password.length() < 6) {
            throw new IllegalArgumentException("密码长度不能少于 6 位");
        }
        Long exists = sysUserMapper.selectCount(new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, username));
        if (exists != null && exists > 0) {
            throw new IllegalArgumentException("该用户名已被注册，请更换用户名");
        }

        SysUser user = new SysUser();
        user.setUsername(username);
        user.setPasswordHash(BCrypt.hashpw(password));
        user.setNickname(StringUtils.hasText(nickname) ? nickname : username);
        user.setPhone(phone);
        user.setEmail(email);
        user.setRole("门店老板");
        user.setRoleCode(UserContext.ROLE_OWNER);
        user.setAvatarKey("store-default");
        user.setBio("欢迎使用智店副驾，开启 AI 驱动的门店精细化经营。");
        user.setStatus(1);
        user.setTokenVersion(1);
        sysUserMapper.insert(user);

        // 自动创建首家门店
        StoreInfo store = new StoreInfo();
        store.setOwnerUserId(user.getId());
        store.setStoreName(StringUtils.hasText(storeName) ? storeName : (user.getNickname() + "的门店"));
        store.setIndustryType(StringUtils.hasText(industryType) ? industryType : "轻食餐吧");
        store.setCity("上海市");
        store.setBusinessHours("09:00-22:00");
        store.setMarginThreshold(new BigDecimal("25.00"));
        store.setStatus(1);
        storeInfoMapper.insert(store);

        if (seedDemo) {
            dataImportService.seedStoreDemoData(store.getId(), store.getIndustryType());
        }

        return buildAuthPayload(user, store.getId());
    }

    /**
     * 用户名 + 密码登录校验（绝不在登录路径隐式创建或提权任何管理员账号）。
     */
    public Map<String, Object> login(String username, String password) {
        if (!StringUtils.hasText(username) || !StringUtils.hasText(password)) {
            throw new IllegalArgumentException("请输入用户名和密码");
        }
        String trimmedUsername = username.trim();
        SysUser user = sysUserMapper.selectOne(
                new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getUsername, trimmedUsername)
                        .last("LIMIT 1")
        );
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
            throw new IllegalArgumentException("账号不存在或已被禁用");
        }
        if (!BCrypt.checkpw(password, user.getPasswordHash())) {
            throw new IllegalArgumentException("用户名或密码不正确");
        }
        return buildAuthPayload(user, null);
    }

    /**
     * 一键免密登录演示账号 demo（方便评委免记密码体验两家差异化门店）。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> demoLogin() {
        SysUser demo = sysUserMapper.selectOne(
                new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getUsername, "demo")
                        .last("LIMIT 1")
        );
        // 若演示账号不存在则兜底自动创建
        if (demo == null) {
            demo = new SysUser();
            demo.setUsername("demo");
            demo.setPasswordHash(BCrypt.hashpw("123456"));
            demo.setNickname("陈店长");
            demo.setPhone("138****8801");
            demo.setEmail("demo@smartshop.ai");
            demo.setRole("连锁门店主理人");
            demo.setRoleCode(UserContext.ROLE_OWNER);
            demo.setAvatarKey("store-default");
            demo.setBio("专注社区轻食与精品茶咖数字化经营，用 AI 副驾提升单店毛利与周转。");
            demo.setStatus(1);
            demo.setTokenVersion(1);
            sysUserMapper.insert(demo);

            StoreInfo s1 = new StoreInfo();
            s1.setOwnerUserId(demo.getId());
            s1.setStoreName("星辰轻食旗舰店");
            s1.setIndustryType("轻食餐吧");
            s1.setCity("上海市");
            s1.setAddress("静安区南京西路 1288 号一层");
            s1.setContactPhone("021-5288****");
            s1.setBusinessHours("09:00-22:00");
            s1.setMarginThreshold(new BigDecimal("25.00"));
            s1.setStatus(1);
            storeInfoMapper.insert(s1);
            dataImportService.seedStoreDemoData(s1.getId(), s1.getIndustryType());

            StoreInfo s2 = new StoreInfo();
            s2.setOwnerUserId(demo.getId());
            s2.setStoreName("云端茶咖体验店");
            s2.setIndustryType("现制茶饮");
            s2.setCity("深圳市");
            s2.setAddress("南山区科苑路 66 号云谷广场 B1");
            s2.setContactPhone("0755-8655****");
            s2.setBusinessHours("08:30-22:30");
            s2.setMarginThreshold(new BigDecimal("28.00"));
            s2.setStatus(1);
            storeInfoMapper.insert(s2);
            dataImportService.seedStoreDemoData(s2.getId(), s2.getIndustryType());
        }
        if (demo != null && !Integer.valueOf(1).equals(demo.getStatus())) {
            throw new IllegalArgumentException("演示账号已被禁用，请使用正式账号登录");
        }
        // 严格拒绝特权或非专用演示角色通过免密演示入口签发会话
        if (demo == null
                || UserContext.ROLE_ADMIN.equalsIgnoreCase(demo.getRoleCode())
                || (!UserContext.ROLE_OWNER.equalsIgnoreCase(demo.getRoleCode())
                && !"DEMO".equalsIgnoreCase(demo.getRoleCode()))) {
            throw new IllegalArgumentException("安全拦截：免密演示入口禁止为特权或非演示身份签发会话");
        }
        return buildAuthPayload(demo, null);
    }

    private Map<String, Object> buildAuthPayload(SysUser user, Long preferredStoreId) {
        int tokenVersion = (user.getTokenVersion() == null || user.getTokenVersion() < 1) ? 1 : user.getTokenVersion();
        String token = jwtTokenService.generateToken(user.getId(), user.getUsername(), tokenVersion);
        List<StoreInfo> stores = storeInfoMapper.selectList(
                new LambdaQueryWrapper<StoreInfo>()
                        .eq(StoreInfo::getOwnerUserId, user.getId())
                        .eq(StoreInfo::getStatus, 1)
                        .orderByAsc(StoreInfo::getId)
        );
        Long currentStoreId = preferredStoreId != null
                ? preferredStoreId
                : (stores.isEmpty() ? null : stores.get(0).getId());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("token", token);
        result.put("user", toSafeUserMap(user));
        result.put("stores", stores);
        result.put("currentStoreId", currentStoreId);
        return result;
    }

    /**
     * 脱敏输出用户信息（绝不返回 passwordHash）。
     */
    public static Map<String, Object> toSafeUserMap(SysUser user) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", user.getId());
        map.put("username", user.getUsername());
        map.put("nickname", user.getNickname());
        map.put("phone", user.getPhone());
        map.put("email", user.getEmail());
        map.put("role", user.getRole());
        map.put("roleCode", StringUtils.hasText(user.getRoleCode()) ? user.getRoleCode() : UserContext.ROLE_OWNER);
        map.put("avatarKey", user.getAvatarKey());
        map.put("bio", user.getBio());
        map.put("status", user.getStatus());
        map.put("createdAt", user.getCreatedAt());
        return map;
    }

    /**
     * 显式配置驱动的平台超级管理员引导初始化：
     * <ol>
     *   <li>默认 {@code smartshop.admin.bootstrap-enabled=false}，绝不自动创建固定密码的超级管理员；</li>
     *   <li>仅当显式开启开关并通过 {@code ADMIN_BOOTSTRAP_PASSWORD} 注入独立强口令时才创建；</li>
     *   <li>严禁对已存在的同名普通用户（OWNER）自动提权，如用户名被普通账号占用直接报错拦截。</li>
     * </ol>
     */
    @Transactional(rollbackFor = Exception.class)
    public void bootstrapAdminIfConfigured() {
        SmartShopProperties.Admin adminCfg = properties.getAdmin();
        if (adminCfg == null || !adminCfg.isBootstrapEnabled()) {
            Long existingAdmins = sysUserMapper.selectCount(
                    new LambdaQueryWrapper<SysUser>().eq(SysUser::getRoleCode, UserContext.ROLE_ADMIN)
            );
            if (existingAdmins == null || existingAdmins == 0L) {
                log.info("未开启管理员引导开关（ADMIN_BOOTSTRAP_ENABLED=false），当前库内尚无平台超级管理员；"
                        + "如需显式初始化，请配置环境变量 ADMIN_BOOTSTRAP_ENABLED=true、ADMIN_BOOTSTRAP_USERNAME 及独立强口令 ADMIN_BOOTSTRAP_PASSWORD 后启动。");
            }
            return;
        }

        String username = adminCfg.getUsername() == null ? "" : adminCfg.getUsername().trim();
        if (!StringUtils.hasText(username) || username.length() < 3 || username.length() > 32) {
            throw new IllegalStateException("安全拦截：ADMIN_BOOTSTRAP_USERNAME 长度必须在 3~32 位之间");
        }
        if (isReservedSystemUsername(username)) {
            throw new IllegalStateException("安全拦截：系统保留演示/迁移用户名（" + username + "）严禁作为平台超级管理员账号");
        }

        String rawPassword = adminCfg.getPassword() == null ? "" : adminCfg.getPassword().trim();
        int minLength = jwtTokenService.isProductionLikeEnvironment() ? 12 : 8;
        try {
            PasswordPolicyValidator.validateStrongPassword(rawPassword, username, minLength, "平台管理员引导密码");
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("安全拦截：" + ex.getMessage(), ex);
        }

        SysUser existing = sysUserMapper.selectOne(
                new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getUsername, username)
                        .last("LIMIT 1")
        );
        if (existing != null) {
            if (!UserContext.ROLE_ADMIN.equalsIgnoreCase(existing.getRoleCode())) {
                throw new IllegalStateException(
                        "安全拦截：用户名「" + username + "」已被普通门店账号占用，系统严禁同名自动提权，请更换 ADMIN_BOOTSTRAP_USERNAME");
            }
            log.info("平台超级管理员账号「{}」已存在，幂等跳过引导初始化（不覆盖现有密码与状态）", username);
            return;
        }

        SysUser admin = new SysUser();
        admin.setUsername(username);
        admin.setPasswordHash(BCrypt.hashpw(rawPassword));
        admin.setNickname("平台超级管理员");
        admin.setRole("系统管理员");
        admin.setRoleCode(UserContext.ROLE_ADMIN);
        admin.setAvatarKey("store-default");
        admin.setBio("智店副驾平台超级管理员，负责多租户用户、门店与全平台账单导入治理。");
        admin.setStatus(1);
        admin.setTokenVersion(1);
        sysUserMapper.insert(admin);
        log.info("已按显式引导配置初始化平台超级管理员账号: username={}, roleCode=ADMIN", username);

        // 为新初始化的管理员附带创建默认示范门店（避免切换普通单店业务页时无 storeId）
        StoreInfo defaultStore = new StoreInfo();
        defaultStore.setOwnerUserId(admin.getId());
        defaultStore.setStoreName("平台总控示范店");
        defaultStore.setIndustryType("轻食餐吧");
        defaultStore.setCity("上海市");
        defaultStore.setAddress("浦东新区云谷数字中心 A 座 1F");
        defaultStore.setContactPhone("021-8000****");
        defaultStore.setBusinessHours("09:00-22:00");
        defaultStore.setMarginThreshold(new BigDecimal("25.00"));
        defaultStore.setStatus(1);
        storeInfoMapper.insert(defaultStore);
    }

    private boolean isReservedSystemUsername(String username) {
        return DEMO_USERNAME.equalsIgnoreCase(username) || LEGACY_OWNER_USERNAME.equalsIgnoreCase(username);
    }

    private String getStr(Map<String, Object> req, String key) {
        Object val = req.get(key);
        return val == null ? "" : String.valueOf(val).trim();
    }
}
