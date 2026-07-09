package com.harness.agent.state;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.harness.agent.message.Message;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-session 代理状态，对标 agentscope-java AgentState。
 * <p>
 * Agent 实例本身只持有不可变配置（model、tools、system prompt），
 * 而所有 per-session 的可变数据都放在 AgentState 里，以 (userId, sessionId) 为索引。
 * <p>
 * 一个 agent 实例可以同时服务多个用户和会话，每次 call() 时传入不同的
 * {@link RuntimeContext} 即可路由到正确的 AgentState 槽位。
 * <p>
 * <b>字段说明</b>：
 * <ul>
 *   <li>{@code sessionId} — 会话标识（必填）</li>
 *   <li>{@code userId} — 用户标识（可选，null 表示匿名会话）</li>
 *   <li>{@code messages} — 当前对话历史（用户输入、assistant 回复、工具调用、工具结果）</li>
 *   <li>{@code summary} — 压缩后的摘要（如果开了压缩）</li>
 *   <li>{@code metadata} — 扩展元数据（不参与序列化，仅运行时使用）</li>
 * </ul>
 */
@Data
public class AgentState {

    private static final ObjectMapper JSON = new ObjectMapper();

    private String sessionId;
    private String userId;
    private List<Message> messages;
    private String summary;

    @JsonIgnore
    private final Map<String, Object> metadata = new ConcurrentHashMap<>();

    public AgentState() {
        this.messages = new ArrayList<>();
    }

    public AgentState(String sessionId, String userId) {
        this();
        this.sessionId = sessionId;
        this.userId = userId;
    }

    // ==================== 便捷方法 ====================

    /** 添加消息 */
    public void addMessage(Message msg) {
        if (msg != null) {
            messages.add(msg);
        }
    }

    /** 消息数量 */
    public int messageCount() {
        return messages.size() + (summary != null && !summary.isEmpty() ? 1 : 0);
    }

    /** 清空上下文 */
    public void clear() {
        messages.clear();
        summary = null;
        metadata.clear();
    }

    /** 是否有摘要 */
    @JsonIgnore
    public boolean hasSummary() {
        return summary != null && !summary.isEmpty();
    }

    // ==================== 序列化 ====================

    /** 序列化到 JSON */
    public String toJson() {
        try {
            return JSON.writeValueAsString(this);
        } catch (Exception e) {
            throw new RuntimeException("序列化 AgentState 失败: " + sessionId, e);
        }
    }

    /** 从 JSON 反序列化 */
    public static AgentState fromJson(String json) {
        try {
            return JSON.readValue(json, AgentState.class);
        } catch (Exception e) {
            throw new RuntimeException("反序列化 AgentState 失败", e);
        }
    }

    /**
     * 状态键：用于存储路由。
     */
    public static String key(String userId, String sessionId) {
        if (userId != null && !userId.isEmpty()) {
            return userId + "/" + sessionId;
        }
        return sessionId;
    }
}