package com.g13.ftdms.security;

import com.g13.ftdms.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 登录失败限流器（对应 application.yml 的 {@code app.login-guard.*}）。
 *
 * <p>规则：同一用户名在 {@code windowSeconds} 秒内连续失败达到 {@code maxFailures} 次后，
 * 暂时拒绝该用户名的登录尝试，直到窗口到期或登录成功。</p>
 *
 * <p>设计取舍：
 * <ol>
 *   <li><b>按用户名而非 IP 计数</b>：演示服务器与反向代理环境下多用户可能共用出口 IP，
 *       按 IP 限流会相互误伤；用户名维度的暴力破解防护已满足本项目威胁模型。</li>
 *   <li><b>内存实现</b>：与 {@link TokenBlacklist} 一致，单实例部署足够；
 *       多实例部署时应替换为 Redis，调用方无需改动。</li>
 *   <li><b>窗口内不累计成功</b>：登录成功后立即清空该用户名的计数，避免正常用户偶发输错后被锁。</li>
 *   <li><b>不区分失败原因</b>：账号不存在与口令错误都计数，避免通过响应时间差异枚举账号。</li>
 * </ol></p>
 *
 * <p>清理策略：{@link #purgeExpired()} 每分钟清理一次过期条目，Map 规模上限 ≈ 窗口内失败过的用户名数。</p>
 */
@Component
public class LoginGuardService {

    private static final Logger log = LoggerFactory.getLogger(LoginGuardService.class);

    private final AppProperties properties;
    private final Clock clock;

    /** key=用户名（已 trim），value=窗口内的失败记录 */
    private final Map<String, Attempt> attempts = new ConcurrentHashMap<>();

    public LoginGuardService(AppProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * 判断该用户名当前是否已被限流拒绝。
     *
     * @param username 登录用户名
     * @return true 表示窗口内失败次数已达上限，应拒绝本次登录
     */
    public boolean isBlocked(String username) {
        AppProperties.LoginGuard guard = properties.getLoginGuard();
        if (!guard.isEnabled() || username == null) {
            return false;
        }
        Attempt attempt = attempts.get(username);
        if (attempt == null) {
            return false;
        }
        long now = clock.millis();
        if (now - attempt.windowStart >= guard.getWindowSeconds() * 1000L) {
            // 窗口已过期，视为全新计数
            attempts.remove(username);
            return false;
        }
        return attempt.failures >= guard.getMaxFailures();
    }

    /**
     * 记录一次登录失败。
     *
     * @param username 登录用户名
     * @return 记录后的窗口内失败次数
     */
    public int recordFailure(String username) {
        AppProperties.LoginGuard guard = properties.getLoginGuard();
        if (!guard.isEnabled() || username == null) {
            return 0;
        }
        long now = clock.millis();
        long windowMillis = guard.getWindowSeconds() * 1000L;
        Attempt updated = attempts.compute(username, (key, existing) -> {
            if (existing == null || now - existing.windowStart >= windowMillis) {
                return new Attempt(now, 1);
            }
            return new Attempt(existing.windowStart, existing.failures + 1);
        });
        if (updated.failures >= guard.getMaxFailures()) {
            log.warn("登录失败次数达到上限，账号暂时锁定 username={} failures={} windowSeconds={}",
                    username, updated.failures, guard.getWindowSeconds());
        }
        return updated.failures;
    }

    /** 登录成功后清空该用户名的失败计数。 */
    public void reset(String username) {
        if (username != null) {
            attempts.remove(username);
        }
    }

    /** 当前剩余可尝试次数（用于错误提示，不泄露具体已失败次数）。 */
    public int remainingAttempts(String username) {
        AppProperties.LoginGuard guard = properties.getLoginGuard();
        Attempt attempt = attempts.get(username);
        if (!guard.isEnabled() || attempt == null) {
            return guard.getMaxFailures();
        }
        return Math.max(guard.getMaxFailures() - attempt.failures, 0);
    }

    /** 每分钟清理一次窗口已过期的条目；fixedDelay 保证上次执行完才计时。 */
    @Scheduled(fixedDelay = 60_000L)
    public void purgeExpired() {
        AppProperties.LoginGuard guard = properties.getLoginGuard();
        long now = clock.millis();
        long windowMillis = guard.getWindowSeconds() * 1000L;
        attempts.entrySet().removeIf(e -> now - e.getValue().windowStart >= windowMillis);
    }

    /** 当前跟踪的用户名数量，仅用于日志与自测观察。 */
    public int size() {
        return attempts.size();
    }

    /** 一次窗口内的失败记录：窗口起点（毫秒）与累计失败次数。 */
    private record Attempt(long windowStart, int failures) {
    }
}
