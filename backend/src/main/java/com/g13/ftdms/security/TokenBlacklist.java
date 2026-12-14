package com.g13.ftdms.security;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;

/** 持久化已验证 JWT 的签名输入摘要，数据库不保存令牌原文。 */
@Component
public class TokenBlacklist {
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public TokenBlacklist(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    private static String fingerprint(String token) {
        // 使用已验签的 header.payload，签名的等价编码对应同一条记录。
        String signed = token.substring(0, token.lastIndexOf('.'));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(signed.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public void revoke(String token, long expireAt) {
        if (expireAt <= clock.millis()) return;
        try {
            jdbc.update("INSERT INTO revoked_token (token_hash, expires_at) VALUES (?, ?)",
                    fingerprint(token), expireAt);
        } catch (DuplicateKeyException alreadyRevoked) {
            // 相同的签名输入包含相同的过期时间，并发登出无需重复写入。
        }
    }

    public boolean isRevoked(String token) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM revoked_token WHERE token_hash = ? AND expires_at > ?",
                Integer.class, fingerprint(token), clock.millis()) > 0;
    }

    @Scheduled(fixedDelay = 60_000L)
    public void purgeExpired() {
        jdbc.update("DELETE FROM revoked_token WHERE expires_at <= ?", clock.millis());
    }
}
