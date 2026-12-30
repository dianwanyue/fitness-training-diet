package com.g13.ftdms.service.ai;

import com.g13.ftdms.common.exception.BizException;
import com.g13.ftdms.config.AiProperties;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 运行态模式热切换：无需重启、校验 API 密钥、记录切换审计信息。 */
class AiRuntimeConfigTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-29T15:00:00Z"), ZoneId.of("Asia/Shanghai"));

    @Test
    void switchesHotBetweenLocalAndApiWithoutRestart() {
        AiProperties properties = new AiProperties();
        properties.getApi().setApiKey("test-key");
        AiRuntimeConfig runtime = new AiRuntimeConfig(properties, CLOCK);

        assertEquals(AiMode.LOCAL, runtime.mode());
        assertTrue(runtime.apiConfigured());
        assertNull(runtime.snapshot().switchedAt());

        AiRuntimeConfig.Snapshot toApi = runtime.switchTo(AiMode.API, "admin");
        assertEquals(AiMode.API, runtime.mode());
        assertEquals("admin", toApi.switchedBy());
        assertEquals("2026-12-29T23:00", toApi.switchedAt().toString());

        AiRuntimeConfig.Snapshot toLocal = runtime.switchTo(AiMode.LOCAL, "admin2");
        assertEquals(AiMode.LOCAL, runtime.mode());
        assertEquals("admin2", toLocal.switchedBy());
    }

    @Test
    void refusesApiWhenKeyMissingAndInvalidInitialModeFallsBackToLocal() {
        AiProperties noKey = new AiProperties();
        noKey.setMode("api");
        AiRuntimeConfig runtime = new AiRuntimeConfig(noKey, CLOCK);
        assertEquals(AiMode.API, runtime.mode());
        assertFalse(runtime.apiConfigured());
        assertThrows(BizException.class, () -> runtime.switchTo(AiMode.API, "admin"));

        AiProperties invalid = new AiProperties();
        invalid.setMode("cloud");
        assertEquals(AiMode.LOCAL, new AiRuntimeConfig(invalid, CLOCK).mode());
    }
}
