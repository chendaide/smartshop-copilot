package com.smartshop.service;

import cn.hutool.crypto.digest.BCrypt;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smartshop.auth.JwtTokenService;
import com.smartshop.entity.StoreInfo;
import com.smartshop.entity.SysUser;
import com.smartshop.mapper.StoreInfoMapper;
import com.smartshop.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 用户认证服务（注册、登录、演示账号一键免密登录）。
 */
@Service
@RequiredArgsConstructor
public class AuthService {

    private final SysUserMapper sysUserMapper;
    private final StoreInfoMapper storeInfoMapper;
    private final JwtTokenService jwtTokenService;
    private final DataImportService dataImportService;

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
        boolean seedDemo = Boolean.parseBoolean(String.valueOf(req.getOrDefault("seedDemo", true)));

        if (!StringUtils.hasText(username) || username.length() < 3 || username.length() > 32) {
            throw new IllegalArgumentException("用户名长度需在 3~32 位之间");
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
        user.setAvatarKey("store-default");
        user.setBio("欢迎使用智店副驾，开启 AI 驱动的门店精细化经营。");
        user.setStatus(1);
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
     * 用户名 + 密码登录校验。
     */
    public Map<String, Object> login(String username, String password) {
        if (!StringUtils.hasText(username) || !StringUtils.hasText(password)) {
            throw new IllegalArgumentException("请输入用户名和密码");
        }
        SysUser user = sysUserMapper.selectOne(
                new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getUsername, username.trim())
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
            demo.setAvatarKey("store-default");
            demo.setBio("专注社区轻食与精品茶咖数字化经营，用 AI 副驾提升单店毛利与周转。");
            demo.setStatus(1);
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
        return buildAuthPayload(demo, null);
    }

    private Map<String, Object> buildAuthPayload(SysUser user, Long preferredStoreId) {
        String token = jwtTokenService.generateToken(user.getId(), user.getUsername());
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
        map.put("avatarKey", user.getAvatarKey());
        map.put("bio", user.getBio());
        map.put("status", user.getStatus());
        map.put("createdAt", user.getCreatedAt());
        return map;
    }

    private String getStr(Map<String, Object> req, String key) {
        Object val = req.get(key);
        return val == null ? "" : String.valueOf(val).trim();
    }
}
