package com.harness.agent.state;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Per-call 元数据，对标 agentscope-java RuntimeContext。
 * <p>
 * 在 agent.call() 或 streamEvents() 中传入，用于路由状态槽位和传递 per-call 属性。
 * <ul>
 *   <li>{@code sessionId} — 决定本次调用使用哪个会话的 AgentState</li>
 *   <li>{@code userId} — 决定本次调用归属哪个用户（可选）</li>
 *   <li>{@code extra} — 自由属性，不持久化，仅本次调用内有效</li>
 * </ul>
 * <p>
 * 使用示例：
 * <pre>{@code
 * // 默认 session
 * String result = agent.run("你好");
 *
 * // 指定 session
 * RuntimeContext ctx = RuntimeContext.builder()
 *         .userId("alice")
 *         .sessionId("chat-001")
 *         .put("request_id", "req-123")
 *         .build();
 * String result = agent.run("你好", ctx);
 * }</pre>
 */
public class RuntimeContext {

    /** 默认 session ID */
    public static final String DEFAULT_SESSION = "default";

    private final String sessionId;
    private final String userId;
    private final Map<String, Object> extra;

    private RuntimeContext(Builder builder) {
        this.sessionId = builder.sessionId != null ? builder.sessionId : DEFAULT_SESSION;
        this.userId = builder.userId;
        this.extra = new HashMap<>(builder.extra);
    }

    public String getSessionId() { return sessionId; }
    public String getUserId() { return userId; }

    /** 按字符串 key 获取属性 */
    @SuppressWarnings("unchecked")
    public <T> T get(String key) {
        return (T) extra.get(key);
    }

    /** 按类型获取属性 */
    @SuppressWarnings("unchecked")
    public <T> T get(Class<T> type) {
        for (Object v : extra.values()) {
            if (type.isInstance(v)) return (T) v;
        }
        return null;
    }

    /** 设置属性 */
    public void put(String key, Object value) {
        extra.put(key, value);
    }

    /** 获取整个 extra map（可变视图） */
    public Map<String, Object> getExtra() {
        return extra;
    }

    /** 空上下文（默认 session） */
    public static RuntimeContext empty() {
        return new Builder().build();
    }

    /** 指定 sessionId 的上下文 */
    public static RuntimeContext of(String sessionId) {
        return new Builder().sessionId(sessionId).build();
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof RuntimeContext that)) return false;
        return Objects.equals(sessionId, that.sessionId)
                && Objects.equals(userId, that.userId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(sessionId, userId);
    }

    @Override
    public String toString() {
        return "RuntimeContext{session=" + sessionId + ", user=" + userId + "}";
    }

    public static class Builder {
        private String sessionId;
        private String userId;
        private final Map<String, Object> extra = new HashMap<>();

        public Builder sessionId(String v) { this.sessionId = v; return this; }
        public Builder userId(String v) { this.userId = v; return this; }
        public Builder put(String key, Object value) { this.extra.put(key, value); return this; }
        public RuntimeContext build() { return new RuntimeContext(this); }
    }
}