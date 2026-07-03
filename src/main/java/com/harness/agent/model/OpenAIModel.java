package com.harness.agent.model;

import com.harness.agent.HarnessChatModel;

/**
 * OpenAI 兼容模型工厂。
 * <p>
 * 支持所有 OpenAI 兼容的模型提供商：
 * <ul>
 *   <li>OpenAI — gpt-4o, gpt-4o-mini, o1, o3 等</li>
 *   <li>DeepSeek — deepseek-chat, deepseek-reasoner</li>
 *   <li>月之暗面 — moonshot-v1-8k, moonshot-v1-32k</li>
 *   <li>智谱 — glm-4, glm-4-flash</li>
 *   <li>阿里 — qwen-turbo, qwen-plus, qwen-max</li>
 *   <li>Azure OpenAI — 通过 baseUrl 自定义</li>
 *   <li>任何 OpenAI 兼容 API</li>
 * </ul>
 * <p>
 * 用法：
 * <pre>{@code
 * // OpenAI 官方
 * HarnessChatModel model = OpenAIModel.gpt4o(System.getenv("OPENAI_API_KEY"));
 *
 * // DeepSeek
 * HarnessChatModel model = OpenAIModel.deepseek(System.getenv("DEEPSEEK_API_KEY"));
 *
 * // 自定义 OpenAI 兼容 API
 * HarnessChatModel model = OpenAIModel.custom(
 *     "https://my-api.example.com/v1/chat/completions",
 *     "my-model-name",
 *     System.getenv("MY_API_KEY"));
 * }</pre>
 */
public class OpenAIModel {

    // ==================== OpenAI 官方 ====================

    public static HarnessChatModel gpt4o(String apiKey) {
        return gpt4o(apiKey, false);
    }

    public static HarnessChatModel gpt4o(String apiKey, boolean stream) {
        return HarnessChatModel.builder()
                .apiUrl("https://api.openai.com/v1/chat/completions")
                .apiKey(apiKey)
                .modelName("gpt-4o")
                .temperature(0.1)
                .stream(stream)
                .build();
    }

    public static HarnessChatModel gpt4oMini(String apiKey) {
        return HarnessChatModel.builder()
                .apiUrl("https://api.openai.com/v1/chat/completions")
                .apiKey(apiKey)
                .modelName("gpt-4o-mini")
                .temperature(0.1)
                .stream(false)
                .build();
    }

    public static HarnessChatModel o3(String apiKey) {
        return HarnessChatModel.builder()
                .apiUrl("https://api.openai.com/v1/chat/completions")
                .apiKey(apiKey)
                .modelName("o3")
                .stream(false)
                .build();
    }

    // ==================== DeepSeek ====================

    public static HarnessChatModel deepseek(String apiKey) {
        return deepseek(apiKey, false);
    }

    public static HarnessChatModel deepseek(String apiKey, boolean stream) {
        return HarnessChatModel.builder()
                .apiUrl("https://api.deepseek.com/v1/chat/completions")
                .apiKey(apiKey)
                .modelName("deepseek-chat")
                .temperature(0.1)
                .stream(stream)
                .build();
    }

    public static HarnessChatModel deepseekReasoner(String apiKey) {
        return HarnessChatModel.builder()
                .apiUrl("https://api.deepseek.com/v1/chat/completions")
                .apiKey(apiKey)
                .modelName("deepseek-reasoner")
                .stream(false)
                .build();
    }

    // ==================== 月之暗面 (Moonshot) ====================

    public static HarnessChatModel moonshot(String apiKey) {
        return HarnessChatModel.builder()
                .apiUrl("https://api.moonshot.cn/v1/chat/completions")
                .apiKey(apiKey)
                .modelName("moonshot-v1-8k")
                .temperature(0.1)
                .stream(false)
                .build();
    }

    // ==================== 智谱 (GLM) ====================

    public static HarnessChatModel glm4(String apiKey) {
        return HarnessChatModel.builder()
                .apiUrl("https://open.bigmodel.cn/api/paas/v4/chat/completions")
                .apiKey(apiKey)
                .modelName("glm-4")
                .temperature(0.1)
                .stream(false)
                .build();
    }

    public static HarnessChatModel glm4Flash(String apiKey) {
        return HarnessChatModel.builder()
                .apiUrl("https://open.bigmodel.cn/api/paas/v4/chat/completions")
                .apiKey(apiKey)
                .modelName("glm-4-flash")
                .temperature(0.1)
                .stream(false)
                .build();
    }

    // ==================== 阿里 (Qwen) ====================

    public static HarnessChatModel qwenPlus(String apiKey) {
        return HarnessChatModel.builder()
                .apiUrl("https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions")
                .apiKey(apiKey)
                .modelName("qwen-plus")
                .temperature(0.1)
                .stream(false)
                .build();
    }

    // ==================== Azure OpenAI ====================

    /**
     * Azure OpenAI 需要不同的 URL 格式：
     * https://{resource-name}.openai.azure.com/openai/deployments/{deployment-id}/chat/completions?api-version=2024-02-01
     */
    public static HarnessChatModel azure(String resourceName, String deploymentId, String apiKey, String apiVersion) {
        String url = String.format(
                "https://%s.openai.azure.com/openai/deployments/%s/chat/completions?api-version=%s",
                resourceName, deploymentId, apiVersion);
        return HarnessChatModel.builder()
                .apiUrl(url)
                .apiKey(apiKey)
                .modelName(deploymentId)
                .temperature(0.1)
                .stream(false)
                .build();
    }

    // ==================== 自定义 ====================

    /**
     * 自定义 OpenAI 兼容 API
     *
     * @param apiUrl   API 端点 URL
     * @param model    模型名称
     * @param apiKey   API Key
     */
    public static HarnessChatModel custom(String apiUrl, String model, String apiKey) {
        return HarnessChatModel.builder()
                .apiUrl(apiUrl)
                .apiKey(apiKey)
                .modelName(model)
                .temperature(0.1)
                .stream(false)
                .build();
    }

    /**
     * 自定义 OpenAI 兼容 API（带完整参数）
     */
    public static HarnessChatModel custom(String apiUrl, String model, String apiKey,
                                          Double temperature, boolean stream) {
        return HarnessChatModel.builder()
                .apiUrl(apiUrl)
                .apiKey(apiKey)
                .modelName(model)
                .temperature(temperature)
                .stream(stream)
                .build();
    }
}
