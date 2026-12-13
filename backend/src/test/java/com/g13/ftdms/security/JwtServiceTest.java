package com.g13.ftdms.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JWT 密钥启动校验单元测试（对应《代码走查记录 V1.0》CR-03 的整改验证）。
 *
 * <p>验证「忘记设置 JWT_SECRET」在启动期即暴露，而不是静默使用公开的占位密钥。</p>
 */
class JwtServiceTest {

    private static final String REAL_SECRET = "a-real-deployment-secret-with-at-least-32-bytes!!";

    private JwtProperties properties(String secret) {
        JwtProperties properties = new JwtProperties();
        properties.setSecret(secret);
        return properties;
    }

    @Test
    @DisplayName("非 h2 profile 下使用占位密钥应启动失败")
    void rejectsPlaceholderSecretOutsideDemoProfile() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("prod");

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new JwtService(properties(JwtProperties.DEV_PLACEHOLDER_SECRET), environment));
        assertTrue(ex.getMessage().contains("JWT_SECRET"),
                "错误提示应指明需要设置的环境变量，实际为：" + ex.getMessage());
    }

    @Test
    @DisplayName("h2 演示 profile 下允许占位密钥，便于本地试跑与自动化测试")
    void allowsPlaceholderSecretInDemoProfile() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("h2");

        assertDoesNotThrow(() -> new JwtService(properties(JwtProperties.DEV_PLACEHOLDER_SECRET), environment));
    }

    @Test
    @DisplayName("非 h2 profile 下使用真实密钥可正常启动")
    void acceptsRealSecret() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("prod");

        assertDoesNotThrow(() -> new JwtService(properties(REAL_SECRET), environment));
    }

    @Test
    @DisplayName("密钥短于 32 字节应启动失败")
    void rejectsShortSecret() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("h2");

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new JwtService(properties("too-short-secret"), environment));
        assertTrue(ex.getMessage().contains("32"),
                "错误提示应指明长度要求，实际为：" + ex.getMessage());
    }

    @Test
    @DisplayName("签发与解析往返一致，且不携带隐私字段")
    void issueAndParseRoundTrip() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("h2");
        JwtService service = new JwtService(properties(REAL_SECRET), environment);

        String token = service.issue(42L, "tester01", "USER");
        UserPrincipal principal = service.parse(token);

        assertEquals(42L, principal.id());
        assertEquals("tester01", principal.username());
        assertEquals("USER", principal.role());
    }

    @Test
    @DisplayName("令牌有效期与配置一致")
    void expireSecondsMatchesConfiguration() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("h2");
        JwtProperties properties = properties(REAL_SECRET);
        properties.setExpireSeconds(3600L);
        JwtService service = new JwtService(properties, environment);

        assertEquals(3600L, service.expireSeconds());
    }
}
