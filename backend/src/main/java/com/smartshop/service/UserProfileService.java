package com.smartshop.service;

import cn.hutool.crypto.digest.BCrypt;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.smartshop.auth.UserContext;
import com.smartshop.entity.AiChatLog;
import com.smartshop.entity.StoreInfo;
import com.smartshop.entity.SysUser;
import com.smartshop.mapper.AiChatLogMapper;
import com.smartshop.mapper.StoreInfoMapper;
import com.smartshop.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 用户个人中心与安全设置服务。
 */
@Service
@RequiredArgsConstructor
public class UserProfileService {

    private final SysUserMapper sysUserMapper;
    private final StoreInfoMapper storeInfoMapper;
    private final AiChatLogMapper aiChatLogMapper;

    /**
     * 获取当前登录用户的个人资料及统计数据（名下门店数、累计 AI 分析次数）。
     */
    public Map<String, Object> getProfile() {
        Long userId = UserContext.requireUserId();
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null) {
            throw new IllegalArgumentException("用户不存在");
        }
        List<StoreInfo> stores = storeInfoMapper.selectList(
                new LambdaQueryWrapper<StoreInfo>()
                        .eq(StoreInfo::getOwnerUserId, userId)
                        .eq(StoreInfo::getStatus, 1)
        );
        List<Long> storeIds = stores.stream().map(StoreInfo::getId).toList();
        Long totalAiQuestions = storeIds.isEmpty()
                ? 0L
                : aiChatLogMapper.selectCount(new LambdaQueryWrapper<AiChatLog>().in(AiChatLog::getStoreId, storeIds));

        Map<String, Object> profile = new LinkedHashMap<>(AuthService.toSafeUserMap(user));
        profile.put("storeCount", stores.size());
        profile.put("totalAiQuestions", totalAiQuestions == null ? 0L : totalAiQuestions);
        return profile;
    }

    /**
     * 更新当前登录用户的个人资料（仅定向更新允许编辑的资料列，绝不触碰密码哈希、状态、角色编码与会话版本号）。
     */
    public Map<String, Object> updateProfile(Map<String, Object> req) {
        Long userId = UserContext.requireUserId();
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null) {
            throw new IllegalArgumentException("用户不存在");
        }
        UpdateWrapper<SysUser> updateWrapper = new UpdateWrapper<SysUser>()
                .eq("id", userId);
        boolean hasChanges = false;

        if (req.containsKey("nickname")) {
            String nickname = req.get("nickname") == null ? "" : String.valueOf(req.get("nickname")).trim();
            if (!StringUtils.hasText(nickname)) {
                throw new IllegalArgumentException("昵称不能为空");
            }
            updateWrapper.set("nickname", nickname);
            hasChanges = true;
        }
        if (req.containsKey("phone")) {
            updateWrapper.set("phone", req.get("phone") == null ? null : String.valueOf(req.get("phone")).trim());
            hasChanges = true;
        }
        if (req.containsKey("email")) {
            updateWrapper.set("email", req.get("email") == null ? null : String.valueOf(req.get("email")).trim());
            hasChanges = true;
        }
        if (req.containsKey("role")) {
            String role = req.get("role") == null ? "" : String.valueOf(req.get("role")).trim();
            if (StringUtils.hasText(role)) {
                updateWrapper.set("role", role);
                hasChanges = true;
            }
        }
        if (req.containsKey("bio")) {
            updateWrapper.set("bio", req.get("bio") == null ? null : String.valueOf(req.get("bio")).trim());
            hasChanges = true;
        }
        if (req.containsKey("avatarKey")) {
            String avatarKey = req.get("avatarKey") == null ? "" : String.valueOf(req.get("avatarKey")).trim();
            if (StringUtils.hasText(avatarKey)) {
                updateWrapper.set("avatar_key", avatarKey);
                hasChanges = true;
            }
        }
        if (hasChanges) {
            sysUserMapper.update(null, updateWrapper);
        }
        return getProfile();
    }

    /**
     * 修改当前用户登录密码（校验旧密码正确后定向更新密码哈希并原子递增会话版本号，避免并发覆盖）。
     */
    public void changePassword(String oldPassword, String newPassword) {
        Long userId = UserContext.requireUserId();
        if (!StringUtils.hasText(oldPassword) || !StringUtils.hasText(newPassword)) {
            throw new IllegalArgumentException("请输入原密码和新密码");
        }
        if (newPassword.length() < 6) {
            throw new IllegalArgumentException("新密码长度不能少于 6 位");
        }
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null) {
            throw new IllegalArgumentException("用户不存在");
        }
        if (!BCrypt.checkpw(oldPassword, user.getPasswordHash())) {
            throw new IllegalArgumentException("原密码输入不正确");
        }
        String newHash = BCrypt.hashpw(newPassword);
        // 在同一条 UPDATE 语句中定向更新密码哈希并原子递增 token_version，立即撤销历史 JWT 会话
        sysUserMapper.update(
                null,
                new UpdateWrapper<SysUser>()
                        .eq("id", userId)
                        .set("password_hash", newHash)
                        .setSql("token_version = COALESCE(token_version, 1) + 1")
        );
    }
}
