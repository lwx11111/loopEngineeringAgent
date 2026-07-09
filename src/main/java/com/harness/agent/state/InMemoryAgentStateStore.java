package com.harness.agent.state;

import lombok.extern.slf4j.Slf4j;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存中的 AgentState 存储，适合单元测试或单进程演示。
 * <p>
 * 进程退出后所有状态丢失。生产环境请使用 {@link JsonFileAgentStateStore} 或自行实现
 * 基于 Redis/MySQL 的分布式版本。
 */
@Slf4j
public class InMemoryAgentStateStore implements AgentStateStore {

    private final Map<String, AgentState> store = new ConcurrentHashMap<>();

    @Override
    public AgentState load(String userId, String sessionId) {
        String key = AgentState.key(userId, sessionId);
        AgentState state = store.get(key);
        if (state != null) {
            log.debug("[InMemoryStore] 加载状态: key={}, messages={}", key, state.messageCount());
        }
        return state;
    }

    @Override
    public void save(AgentState state) {
        if (state == null || state.getSessionId() == null) return;
        String key = AgentState.key(state.getUserId(), state.getSessionId());
        store.put(key, state);
        log.debug("[InMemoryStore] 保存状态: key={}, messages={}", key, state.messageCount());
    }

    @Override
    public void delete(String userId, String sessionId) {
        String key = AgentState.key(userId, sessionId);
        store.remove(key);
        log.debug("[InMemoryStore] 删除状态: key={}", key);
    }

    public int size() {
        return store.size();
    }
}