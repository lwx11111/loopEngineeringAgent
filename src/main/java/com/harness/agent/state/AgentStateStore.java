package com.harness.agent.state;

/**
 * 代理状态持久化接口，对标 agentscope-java AgentStateStore。
 * <p>
 * 负责 AgentState 的加载、保存和删除。不同的实现对应不同的部署场景：
 * <ul>
 *   <li>{@link InMemoryAgentStateStore} — 单元测试 / 单进程演示，进程退出全部丢失</li>
 *   <li>{@link JsonFileAgentStateStore} — 单机开发，文件落盘即可恢复，不能跨节点共享</li>
 * </ul>
 * <p>
 * 使用方式：在 HarnessReActAgent.Builder 上通过 {@code .stateStore(...)} 设置。
 */
public interface AgentStateStore {

    /**
     * 加载指定会话的 AgentState。
     * <p>
     * 如果该会话的状态不存在，返回 null（调用方自行创建新状态）。
     *
     * @param userId    用户标识（可为 null 表示匿名）
     * @param sessionId 会话标识
     * @return AgentState 或 null
     */
    AgentState load(String userId, String sessionId);

    /**
     * 保存 AgentState。
     * <p>
     * 每次 call() 结束时调用，状态变更会整体写入。
     *
     * @param state 要保存的状态
     */
    void save(AgentState state);

    /**
     * 删除指定会话的 AgentState。
     *
     * @param userId    用户标识
     * @param sessionId 会话标识
     */
    void delete(String userId, String sessionId);

    /**
     * 检查指定会话的状态是否存在。
     */
    default boolean exists(String userId, String sessionId) {
        return load(userId, sessionId) != null;
    }
}