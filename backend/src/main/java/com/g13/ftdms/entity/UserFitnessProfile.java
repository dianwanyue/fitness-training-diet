package com.g13.ftdms.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 用户健身目标与预设训练计划绑定（表 {@code user_fitness_profile}）。
 *
 * <p>新用户注册后选择健身目标（增肌 / 减脂减重 / 简单锻炼增强体质），
 * 服务端按目标匹配一款入门级预设训练计划并落成若干条可执行计划；
 * 每个用户仅保留一条当前绑定记录，同一目标重复提交保持幂等。</p>
 */
@Entity
@Table(name = "user_fitness_profile")
@Getter
@Setter
@NoArgsConstructor
public class UserFitnessProfile {

    /** 用户编号，同时作为主键（一人一条） */
    @Id
    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** 健身目标：MUSCLE_GAIN / FAT_LOSS / GENERAL_FITNESS */
    @Column(nullable = false, length = 24)
    private String goal;

    /** 绑定的预设训练计划标识 */
    @Column(name = "preset_key", nullable = false, length = 64)
    private String presetKey;

    /** 首次绑定时间 */
    @Column(name = "bound_at", nullable = false, updatable = false)
    private LocalDateTime boundAt;

    /** 最近更新时间 */
    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist
    public void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        if (boundAt == null) {
            boundAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    public void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
