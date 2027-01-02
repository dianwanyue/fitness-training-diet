package com.g13.ftdms.repository;

import com.g13.ftdms.entity.UserFitnessProfile;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * 用户健身目标绑定仓储。
 *
 * <p>以 userId 为主键读写，天然按当前登录用户隔离。</p>
 */
public interface UserFitnessProfileRepository extends JpaRepository<UserFitnessProfile, Long> {
}
