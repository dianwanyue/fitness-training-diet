package com.g13.ftdms.security;

import com.g13.ftdms.config.AppProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 登录失败限流单元测试（对应《代码走查记录 V1.0》CR-01 的整改验证）。
 *
 * <p>使用可推进的测试时钟，使「窗口内失败达上限后拒绝」与「窗口到期后恢复」
 * 两个场景都能确定性地断言，不依赖真实时间。</p>
 */
class LoginGuardServiceTest {

    /** 可手动推进的时钟：初始为 2026-12-13 12:00 +08:00。 */
    private static final class MutableClock extends Clock {
        private Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advance(Duration amount) {
            instant = instant.plus(amount);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("Asia/Shanghai");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    private static final String USER = "tester01";

    private AppProperties properties(int maxFailures, int windowSeconds) {
        AppProperties properties = new AppProperties();
        AppProperties.LoginGuard guard = new AppProperties.LoginGuard();
        guard.setEnabled(true);
        guard.setMaxFailures(maxFailures);
        guard.setWindowSeconds(windowSeconds);
        properties.setLoginGuard(guard);
        return properties;
    }

    @Test
    @DisplayName("窗口内失败未达上限时不拒绝，达到上限后拒绝")
    void blocksAfterReachingMaxFailures() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-13T04:00:00Z"));
        LoginGuardService guard = new LoginGuardService(properties(5, 300), clock);

        for (int i = 1; i <= 4; i++) {
            assertFalse(guard.isBlocked(USER), "第 " + i + " 次失败后不应锁定");
            assertEquals(i, guard.recordFailure(USER));
        }
        assertEquals(5, guard.recordFailure(USER));
        assertTrue(guard.isBlocked(USER), "第 5 次失败后应锁定");
    }

    @Test
    @DisplayName("窗口到期后自动解除锁定")
    void unblocksAfterWindowExpires() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-13T04:00:00Z"));
        LoginGuardService guard = new LoginGuardService(properties(5, 300), clock);

        for (int i = 0; i < 5; i++) {
            guard.recordFailure(USER);
        }
        assertTrue(guard.isBlocked(USER));

        // 窗口 300 秒：推进 299 秒仍锁定，推进到 300 秒后解除
        clock.advance(Duration.ofSeconds(299));
        assertTrue(guard.isBlocked(USER), "窗口未到期前应保持锁定");
        clock.advance(Duration.ofSeconds(1));
        assertFalse(guard.isBlocked(USER), "窗口到期后应解除锁定");
    }

    @Test
    @DisplayName("登录成功后清空失败计数")
    void resetClearsFailures() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-13T04:00:00Z"));
        LoginGuardService guard = new LoginGuardService(properties(5, 300), clock);

        for (int i = 0; i < 4; i++) {
            guard.recordFailure(USER);
        }
        assertEquals(1, guard.remainingAttempts(USER));

        guard.reset(USER);
        assertEquals(5, guard.remainingAttempts(USER), "成功后应恢复全部可尝试次数");
        assertFalse(guard.isBlocked(USER));
    }

    @Test
    @DisplayName("不同用户名的计数互不影响")
    void countsAreIsolatedPerUsername() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-13T04:00:00Z"));
        LoginGuardService guard = new LoginGuardService(properties(5, 300), clock);

        for (int i = 0; i < 5; i++) {
            guard.recordFailure(USER);
        }
        assertTrue(guard.isBlocked(USER));
        assertFalse(guard.isBlocked("other01"), "其他用户名不应被牵连");
    }

    @Test
    @DisplayName("关闭限流后不做任何拦截")
    void disabledGuardNeverBlocks() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-13T04:00:00Z"));
        AppProperties properties = properties(5, 300);
        properties.getLoginGuard().setEnabled(false);
        LoginGuardService guard = new LoginGuardService(properties, clock);

        for (int i = 0; i < 20; i++) {
            guard.recordFailure(USER);
        }
        assertFalse(guard.isBlocked(USER), "关闭限流后不应锁定");
    }

    @Test
    @DisplayName("窗口过期后重新计数，而非累加历史失败次数")
    void restartsCountingAfterWindow() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-13T04:00:00Z"));
        LoginGuardService guard = new LoginGuardService(properties(5, 300), clock);

        guard.recordFailure(USER);
        guard.recordFailure(USER);
        clock.advance(Duration.ofSeconds(300));

        assertEquals(1, guard.recordFailure(USER), "新窗口应从 1 重新计数");
        assertEquals(4, guard.remainingAttempts(USER));
    }
}
