package com.smartshop.auth;

import cn.hutool.crypto.digest.BCrypt;
import cn.hutool.jwt.JWT;
import cn.hutool.jwt.signers.JWTSignerUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartshop.config.SmartShopProperties;
import com.smartshop.entity.StoreInfo;
import com.smartshop.entity.SysUser;
import com.smartshop.mapper.StoreInfoMapper;
import com.smartshop.mapper.SysUserMapper;
import com.smartshop.service.AdminService;
import com.smartshop.service.AuthService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * JWT 鉴权、算法固定校验、多租户上下文与密码哈希单元测试。
 */
class AuthSecurityTest {

    @Test
    void shouldGenerateAndVerifyJwtToken() {
        SmartShopProperties props = new SmartShopProperties();
        JwtTokenService jwtService = new JwtTokenService(props);

        String token = jwtService.generateToken(1L, "demo");
        assertNotNull(token);

        JwtTokenService.TokenPayload payload = jwtService.parseAndVerify(token);
        assertNotNull(payload);
        assertEquals(1L, payload.userId());
        assertEquals("demo", payload.username());

        assertNull(jwtService.parseAndVerify(token + "tampered"));
        assertNull(jwtService.parseAndVerify(""));
    }

    @Test
    void shouldRejectNonHs256JwtTokens() {
        SmartShopProperties props = new SmartShopProperties();
        JwtTokenService jwtService = new JwtTokenService(props);
        long exp = System.currentTimeMillis() / 1000L + 3600L;

        // 1. 伪造 alg=none 无签名 Token
        String noneHeader = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String body = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("{\"uid\":1,\"username\":\"demo\",\"exp\":" + exp + "}").getBytes(StandardCharsets.UTF_8));
        assertNull(jwtService.parseAndVerify(noneHeader + "." + body + "."));

        // 2. 使用 HS512 签发但非固定 HS256 算法的 Token
        props.getJwt().setSecret("test-strong-secret-key-for-hs256-unit-test-2026");
        JwtTokenService fixedService = new JwtTokenService(props);
        byte[] secret = props.getJwt().getSecret().getBytes(StandardCharsets.UTF_8);
        String hs512Token = JWT.create()
                .setPayload("uid", 1L)
                .setPayload("username", "demo")
                .setPayload("exp", exp)
                .setSigner(JWTSignerUtil.hs512(secret))
                .sign();
        assertNull(fixedService.parseAndVerify(hs512Token));
    }

    @Test
    void shouldFailFastWhenProdMissingOrWeakJwtSecret() {
        MockEnvironment prodEnv = new MockEnvironment().withProperty("spring.datasource.url", "jdbc:mysql://rds.huaweicloud.com:3306/smart_shop_copilot");
        prodEnv.setActiveProfiles("prod");

        SmartShopProperties emptyProps = new SmartShopProperties();
        emptyProps.getJwt().setSecret("");
        JwtTokenService emptySecretService = new JwtTokenService(emptyProps, prodEnv);
        assertThrows(IllegalStateException.class, emptySecretService::validateAndInitializeSecret);

        SmartShopProperties weakProps = new SmartShopProperties();
        weakProps.getJwt().setSecret("too-short-secret");
        JwtTokenService weakSecretService = new JwtTokenService(weakProps, prodEnv);
        assertThrows(IllegalStateException.class, weakSecretService::validateAndInitializeSecret);

        SmartShopProperties placeholderProps = new SmartShopProperties();
        placeholderProps.getJwt().setSecret("请替换为至少32字节的强随机生产JWT密钥_例如使用openssl_rand_hex_32生成");
        JwtTokenService placeholderSecretService = new JwtTokenService(placeholderProps, prodEnv);
        assertThrows(IllegalStateException.class, placeholderSecretService::validateAndInitializeSecret);

        SmartShopProperties strongProps = new SmartShopProperties();
        strongProps.getJwt().setSecret("prod-unique-random-jwt-secret-key-at-least-32-bytes");
        JwtTokenService strongSecretService = new JwtTokenService(strongProps, prodEnv);
        strongSecretService.validateAndInitializeSecret();
        assertNotNull(strongSecretService.generateToken(1L, "owner"));
    }

    @Test
    void shouldRejectMissingStoreContextInsteadOfFallingBack() {
        UserContext.clear();
        assertThrows(IllegalStateException.class, UserContext::getStoreId);

        UserContext.set(99L, "nostore", null);
        try {
            assertThrows(IllegalStateException.class, UserContext::getStoreId);
        } finally {
            UserContext.clear();
        }
    }

    @Test
    void shouldVerifyDemoPasswordBcryptHash() {
        // 与 init.sql 中预置的 demo 账号（密码 123456）哈希保持严格一致
        String initSqlDemoHash = "$2a$10$zzQstqsUZNGa2Hw7.o2nqOi/R5w./lIim.KafdeaRlOwaj4CsLOvS";
        assertTrue(BCrypt.checkpw("123456", initSqlDemoHash));
    }

    @Test
    void shouldEnforceAdminRoleCheckInUserContext() {
        UserContext.set(2L, "owner", 1L, UserContext.ROLE_OWNER);
        try {
            assertThrows(IllegalStateException.class, UserContext::requireAdmin);
        } finally {
            UserContext.clear();
        }

        UserContext.set(1L, "admin", null, UserContext.ROLE_ADMIN);
        try {
            assertTrue(UserContext.isAdmin());
            UserContext.requireAdmin();
            assertNull(UserContext.getStoreIdOrNull());
        } finally {
            UserContext.clear();
        }
    }

    @Test
    void shouldRequireExplicitStrongAdminBootstrapAndNeverAutoPromoteOwner() {
        SysUserMapper userMapper = mock(SysUserMapper.class);
        StoreInfoMapper storeMapper = mock(StoreInfoMapper.class);
        MockEnvironment prodEnv = new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:mysql://rds.huaweicloud.com:3306/smart_shop_copilot");
        prodEnv.setActiveProfiles("prod");

        // 1. 默认未开启 bootstrapEnabled：绝不自动创建超级管理员
        SmartShopProperties disabledProps = new SmartShopProperties();
        disabledProps.getJwt().setSecret("prod-unique-random-jwt-secret-key-at-least-32-bytes");
        JwtTokenService prodJwtService = new JwtTokenService(disabledProps, prodEnv);
        AuthService disabledAuthService = new AuthService(userMapper, storeMapper, prodJwtService, null, disabledProps);
        disabledAuthService.bootstrapAdminIfConfigured();
        verify(userMapper, never()).insert(any(SysUser.class));

        // 2. 开启但使用公开固定弱口令 admin123 或不足 12 位：生产环境直接快速失败
        SmartShopProperties weakProps = new SmartShopProperties();
        weakProps.getJwt().setSecret("prod-unique-random-jwt-secret-key-at-least-32-bytes");
        weakProps.getAdmin().setBootstrapEnabled(true);
        weakProps.getAdmin().setUsername("admin");
        weakProps.getAdmin().setPassword("admin123");
        AuthService weakAuthService = new AuthService(userMapper, storeMapper, new JwtTokenService(weakProps, prodEnv), null, weakProps);
        assertThrows(IllegalStateException.class, weakAuthService::bootstrapAdminIfConfigured);

        weakProps.getAdmin().setPassword("Short#123");
        assertThrows(IllegalStateException.class, weakAuthService::bootstrapAdminIfConfigured);

        // 3. 用户名已被普通 OWNER 账号占用：绝不自动提权，直接抛出安全拦截异常
        SmartShopProperties strongProps = new SmartShopProperties();
        strongProps.getJwt().setSecret("prod-unique-random-jwt-secret-key-at-least-32-bytes");
        strongProps.getAdmin().setBootstrapEnabled(true);
        strongProps.getAdmin().setUsername("admin");
        strongProps.getAdmin().setPassword("Prod#Admin!948271");
        AuthService strongAuthService = new AuthService(userMapper, storeMapper, new JwtTokenService(strongProps, prodEnv), null, strongProps);

        SysUser existingOwner = new SysUser();
        existingOwner.setId(5L);
        existingOwner.setUsername("admin");
        existingOwner.setRoleCode(UserContext.ROLE_OWNER);
        when(userMapper.selectOne(any())).thenReturn(existingOwner);
        assertThrows(IllegalStateException.class, strongAuthService::bootstrapAdminIfConfigured);
        verify(userMapper, never()).updateById(any(SysUser.class));

        // 4. 目标用户名未占用且注入独立强口令：正常创建 ADMIN 账号与示范门店
        when(userMapper.selectOne(any())).thenReturn(null);
        when(userMapper.insert(any(SysUser.class))).thenAnswer(inv -> {
            SysUser u = inv.getArgument(0);
            u.setId(100L);
            return 1;
        });
        strongAuthService.bootstrapAdminIfConfigured();

        ArgumentCaptor<SysUser> insertedUserCaptor = ArgumentCaptor.forClass(SysUser.class);
        verify(userMapper).insert(insertedUserCaptor.capture());
        assertEquals(UserContext.ROLE_ADMIN, insertedUserCaptor.getValue().getRoleCode());
        assertTrue(BCrypt.checkpw("Prod#Admin!948271", insertedUserCaptor.getValue().getPasswordHash()));
        verify(storeMapper).insert(any(StoreInfo.class));
    }

    @Test
    void shouldRejectDefaultPasswordOnAdminResetAndRevokeExistingSessions() throws Exception {
        SysUserMapper userMapper = mock(SysUserMapper.class);
        StoreInfoMapper storeMapper = mock(StoreInfoMapper.class);
        AdminService adminService = new AdminService(userMapper, storeMapper, null, null, null, null, null, null);

        SysUser target = new SysUser();
        target.setId(20L);
        target.setUsername("owner_zhang");
        target.setRoleCode(UserContext.ROLE_OWNER);
        target.setStatus(1);
        target.setTokenVersion(1);
        target.setPasswordHash(BCrypt.hashpw("OldPass#2026"));
        when(userMapper.selectById(20L)).thenReturn(target);

        SmartShopProperties props = new SmartShopProperties();
        JwtTokenService jwtService = new JwtTokenService(props);
        String oldToken = jwtService.generateToken(20L, "owner_zhang", 1);

        UserContext.set(1L, "super_admin", null, UserContext.ROLE_ADMIN);
        try {
            // 禁止留空或使用公开默认弱口令
            assertThrows(IllegalArgumentException.class, () -> adminService.resetUserPassword(20L, ""));
            assertThrows(IllegalArgumentException.class, () -> adminService.resetUserPassword(20L, null));
            assertThrows(IllegalArgumentException.class, () -> adminService.resetUserPassword(20L, "123456"));
            assertThrows(IllegalArgumentException.class, () -> adminService.resetUserPassword(20L, "admin123"));

            // 显式设置独立强临时密码：密码更新且 tokenVersion 自增撤销既有会话
            Map<String, Object> res = adminService.resetUserPassword(20L, "Temp#Reset9921");
            assertEquals(true, res.get("sessionsRevoked"));
            assertEquals(2, target.getTokenVersion());
            assertTrue(BCrypt.checkpw("Temp#Reset9921", target.getPasswordHash()));
        } finally {
            UserContext.clear();
        }

        // 使用重置前签发的旧 Token 请求接口，应被 AuthInterceptor 立即以 401 拒绝
        AuthInterceptor interceptor = new AuthInterceptor(jwtService, userMapper, storeMapper, new ObjectMapper());
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/user/profile");
        req.addHeader("Authorization", "Bearer " + oldToken);
        MockHttpServletResponse resp = new MockHttpServletResponse();
        boolean allowed = interceptor.preHandle(req, resp, new Object());
        assertFalse(allowed);
        assertEquals(401, resp.getStatus());
        assertTrue(resp.getContentAsString().contains("登录凭据已失效"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldFilterBatchesBeforeApplyingSqlLimit() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());
        AdminService adminService = new AdminService(null, null, null, null, null, null, null, jdbcTemplate);

        UserContext.set(1L, "super_admin", null, UserContext.ROLE_ADMIN);
        try {
            adminService.listBatches("old_bill_2025", 1, 100);
        } finally {
            UserContext.clear();
        }

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), any(RowMapper.class), any(Object[].class));
        String sql = sqlCaptor.getValue();
        int likeIdx = sql.indexOf("b.file_name LIKE ?");
        int limitIdx = sql.indexOf("LIMIT ?");
        assertTrue(likeIdx > 0 && limitIdx > likeIdx, "SQL 必须先按关键词与状态筛选，再应用 LIMIT 限制行数");
    }

    @Test
    void shouldUpdateProfileWithTargetedColumnsInsteadOfFullEntityOverwrite() {
        SysUserMapper userMapper = mock(SysUserMapper.class);
        StoreInfoMapper storeMapper = mock(StoreInfoMapper.class);
        com.smartshop.mapper.AiChatLogMapper chatLogMapper = mock(com.smartshop.mapper.AiChatLogMapper.class);
        com.smartshop.service.UserProfileService profileService =
                new com.smartshop.service.UserProfileService(userMapper, storeMapper, chatLogMapper);

        SysUser existing = new SysUser();
        existing.setId(30L);
        existing.setUsername("owner_li");
        existing.setNickname("旧昵称");
        existing.setPasswordHash(BCrypt.hashpw("Strong#Pass2026"));
        existing.setTokenVersion(3);
        existing.setStatus(1);
        when(userMapper.selectById(30L)).thenReturn(existing);
        when(storeMapper.selectList(any())).thenReturn(List.of());

        UserContext.set(30L, "owner_li", 1L, UserContext.ROLE_OWNER);
        try {
            profileService.updateProfile(Map.of("nickname", "新昵称", "bio", "新简介"));
            // 必须走定向条件更新 update(null, wrapper)，严禁整行 updateById 回写旧密码或旧 tokenVersion
            verify(userMapper, never()).updateById(any(SysUser.class));
            verify(userMapper).update(org.mockito.ArgumentMatchers.isNull(), any());

            profileService.changePassword("Strong#Pass2026", "NewStrong#2026");
            verify(userMapper, never()).updateById(any(SysUser.class));
            verify(userMapper, org.mockito.Mockito.times(2)).update(org.mockito.ArgumentMatchers.isNull(), any());
        } finally {
            UserContext.clear();
        }
    }

    @Test
    void shouldRejectPrivilegedAccountOnDemoLoginAndReserveDemoUsername() {
        SysUserMapper userMapper = mock(SysUserMapper.class);
        StoreInfoMapper storeMapper = mock(StoreInfoMapper.class);
        SmartShopProperties props = new SmartShopProperties();
        props.getJwt().setSecret("test-strong-secret-key-for-demo-guard-2026");
        JwtTokenService jwtService = new JwtTokenService(props);
        AuthService authService = new AuthService(userMapper, storeMapper, jwtService, null, props);

        // 1. 注册接口必须拒绝占用系统保留演示用户名 demo
        assertThrows(IllegalArgumentException.class, () -> authService.register(Map.of(
                "username", "demo",
                "password", "Strong#Pass2026",
                "storeName", "伪装门店"
        )));

        // 2. 管理员引导配置必须拒绝占用系统保留演示用户名 demo
        props.getAdmin().setBootstrapEnabled(true);
        props.getAdmin().setUsername("demo");
        props.getAdmin().setPassword("Prod#Admin!948271");
        assertThrows(IllegalStateException.class, authService::bootstrapAdminIfConfigured);

        // 3. 若库中 demo 账号被篡改为 ADMIN 特权角色，免密演示登录必须拒绝签发会话
        SysUser tamperedAdmin = new SysUser();
        tamperedAdmin.setId(1L);
        tamperedAdmin.setUsername("demo");
        tamperedAdmin.setRoleCode(UserContext.ROLE_ADMIN);
        tamperedAdmin.setStatus(1);
        when(userMapper.selectOne(any())).thenReturn(tamperedAdmin);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, authService::demoLogin);
        assertTrue(ex.getMessage().contains("安全拦截"));
    }
}
