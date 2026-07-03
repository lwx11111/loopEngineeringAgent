package com.harness.agent.model;

import com.harness.agent.HarnessChatModel;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

/**
 * 模型配置管理，从环境变量或配置文件读取敏感信息。
 * <p>
 * 优先级（从高到低）：
 * <ol>
 *   <li>环境变量（LOOP_AGENT_API_KEY, LOOP_AGENT_API_URL, LOOP_AGENT_MODEL_NAME）</li>
 *   <li>配置文件（loop-agent.properties 或 loop-agent.env）</li>
 *   <li>默认值</li>
 * </ol>
 * <p>
 * 配置文件搜索路径：
 * <ul>
 *   <li>当前目录: ./loop-agent.properties</li>
 *   <li>用户目录: ~/.loop-agent.properties</li>
 * </ul>
 * <p>
 * 本地开发：在项目根目录创建 loop-agent.properties 文件（已在 .gitignore 中），
 * 填入你的 API Key，不会提交到 Git。
 */
@Slf4j
public class ModelConfig {

    private static final String ENV_API_KEY = "LOOP_AGENT_API_KEY";
    private static final String ENV_API_URL = "LOOP_AGENT_API_URL";
    private static final String ENV_MODEL_NAME = "LOOP_AGENT_MODEL_NAME";
    private static final String ENV_TEMPERATURE = "LOOP_AGENT_TEMPERATURE";

    private static final String CONFIG_FILE = "loop-agent.properties";
    private static final String HOME_CONFIG_FILE = ".loop-agent.properties";

    private String apiKey;
    private String apiUrl;
    private String modelName;
    private Double temperature = 0.1;
    private boolean stream = false;

    public ModelConfig() {
        load();
    }

    /**
     * 加载配置
     */
    private void load() {
        // 1. 从配置文件加载
        Properties props = loadProperties();

        // 2. 从环境变量覆盖
        this.apiUrl = getEnvOrProp(ENV_API_URL, "api.url", props, null);
        this.apiKey = getEnvOrProp(ENV_API_KEY, "api.key", props, null);
        this.modelName = getEnvOrProp(ENV_MODEL_NAME, "model.name", props, null);

        String tempStr = getEnvOrProp(ENV_TEMPERATURE, "model.temperature", props, "0.1");
        if (tempStr != null) {
            try { this.temperature = Double.parseDouble(tempStr); } catch (NumberFormatException e) { /* ignore */ }
        }

        log.debug("[ModelConfig] apiUrl={}, modelName={}, apiKey={}",
                apiUrl, modelName, apiKey != null ? "***" + apiKey.substring(Math.max(0, apiKey.length() - 4)) : "(未设置)");
    }

    /**
     * 创建 HarnessChatModel 实例
     */
    public HarnessChatModel createModel() {
        if (apiUrl == null || apiKey == null || modelName == null) {
            throw new IllegalStateException(
                    "模型配置不完整。请通过环境变量或配置文件设置 API Key。\n"
                    + "环境变量: LOOP_AGENT_API_KEY, LOOP_AGENT_API_URL, LOOP_AGENT_MODEL_NAME\n"
                    + "配置文件: ./loop-agent.properties (api.key=xxx, api.url=xxx, model.name=xxx)");
        }

        return HarnessChatModel.builder()
                .apiUrl(apiUrl)
                .apiKey(apiKey)
                .modelName(modelName)
                .temperature(temperature)
                .stream(stream)
                .build();
    }

    /**
     * 使用 OpenAI 官方模型
     */
    public HarnessChatModel createOpenAI(String model) {
        String key = getRequiredKey();
        return OpenAIModel.custom("https://api.openai.com/v1/chat/completions", model, key, temperature, stream);
    }

    /**
     * 使用 DeepSeek 模型
     */
    public HarnessChatModel createDeepSeek() {
        String key = getRequiredKey();
        return OpenAIModel.deepseek(key, stream);
    }

    public boolean isConfigured() {
        return apiKey != null && apiUrl != null && modelName != null;
    }

    public String getApiKey() { return apiKey; }
    public String getApiUrl() { return apiUrl; }
    public String getModelName() { return modelName; }

    private String getRequiredKey() {
        if (apiKey == null) {
            throw new IllegalStateException("API Key 未设置。请通过环境变量 LOOP_AGENT_API_KEY 或配置文件设置。");
        }
        return apiKey;
    }

    private String getEnvOrProp(String envKey, String propKey, Properties props, String defaultValue) {
        // 优先环境变量
        String envValue = System.getenv(envKey);
        if (envValue != null && !envValue.isEmpty()) return envValue;

        // 其次配置文件
        if (props != null && props.getProperty(propKey) != null) return props.getProperty(propKey);

        return defaultValue;
    }

    private Properties loadProperties() {
        Properties props = new Properties();

        // 当前目录
        Path localConfig = Path.of(CONFIG_FILE);
        if (Files.exists(localConfig)) {
            try (var is = Files.newInputStream(localConfig)) {
                props.load(is);
                log.info("[ModelConfig] 加载配置文件: {}", localConfig.toAbsolutePath());
            } catch (IOException e) {
                log.warn("[ModelConfig] 加载配置文件失败: {}", localConfig, e);
            }
        }

        // 用户目录
        Path homeConfig = Path.of(System.getProperty("user.home"), HOME_CONFIG_FILE);
        if (Files.exists(homeConfig)) {
            try (var is = Files.newInputStream(homeConfig)) {
                props.load(is);
                log.info("[ModelConfig] 加载配置文件: {}", homeConfig.toAbsolutePath());
            } catch (IOException e) {
                log.warn("[ModelConfig] 加载配置文件失败: {}", homeConfig, e);
            }
        }

        return props;
    }
}
