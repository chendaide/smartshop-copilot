package com.smartshop.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 系统用户实体，对应表 sys_user。
 */
@Data
@TableName("sys_user")
public class SysUser {

    /** 主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 登录用户名（全局唯一）。 */
    private String username;

    /** BCrypt 加密后的密码哈希。 */
    private String passwordHash;

    /** 展示昵称。 */
    private String nickname;

    /** 手机号（支持脱敏展示）。 */
    private String phone;

    /** 电子邮箱。 */
    private String email;

    /** 门店角色/职位（默认“门店老板”）。 */
    private String role;

    /** 头像标识键。 */
    private String avatarKey;

    /** 个人简介。 */
    private String bio;

    /** 状态（1正常 0禁用）。 */
    private Integer status;

    /** 创建时间。 */
    private LocalDateTime createdAt;

    /** 更新时间。 */
    private LocalDateTime updatedAt;
}
