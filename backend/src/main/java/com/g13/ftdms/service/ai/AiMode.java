package com.g13.ftdms.service.ai;

import java.util.Locale;

/**
 * AI 模型服务模式。
 *
 * <p>LOCAL 为服务端本地 Ollama；API 为 OpenAI Chat Completions 兼容的云端 API
 * （当前配置为阿里云百炼 DashScope）。模式可在运行期间热切换，无需重启后端。</p>
 */
public enum AiMode {

    /** 本地 Ollama 模型 */
    LOCAL,

    /** 云端 API 模型 */
    API;

    /**
     * 宽松解析模式字符串（忽略大小写与首尾空白）。
     *
     * @param value 配置值或请求值
     * @return 匹配的模式；无法识别时返回 null
     */
    public static AiMode parse(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return AiMode.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
