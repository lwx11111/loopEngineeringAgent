package com.harness.agent.state;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/**
 * 基于 JSON 文件的 AgentState 存储，适合单机开发。
 * <p>
 * 文件落盘即可恢复，进程退出后状态不丢失，但不能跨节点共享。
 * 是 HarnessReActAgent 的默认 StateStore（当未显式设置时）。
 * <p>
 * 文件布局：
 * <pre>
 * ~/.harness-agent/state/default/
 * ├── default.json               — 默认 session
 * ├── alice/session-001.json     — 用户 alice 的 session-001
 * └── bob/session-002.json       — 用户 bob 的 session-002
 * </pre>
 * <p>
 * 状态根目录可通过系统属性 {@code harness.state.home} 修改，
 * 默认为 {@code ~/.harness-agent/state}。
 */
@Slf4j
public class JsonFileAgentStateStore implements AgentStateStore {

    private static final String DEFAULT_STATE_HOME = System.getProperty("user.home") + "/.harness-agent/state";

    private final Path stateHome;
    private final String agentId;

    public JsonFileAgentStateStore() {
        this("default");
    }

    public JsonFileAgentStateStore(String agentId) {
        this(Path.of(System.getProperty("harness.state.home", DEFAULT_STATE_HOME)), agentId);
    }

    public JsonFileAgentStateStore(Path stateHome, String agentId) {
        this.stateHome = stateHome.toAbsolutePath().normalize();
        this.agentId = agentId != null && !agentId.isEmpty() ? agentId : "default";
        initDirs();
    }

    private void initDirs() {
        try {
            Files.createDirectories(stateHome.resolve(agentId));
        } catch (IOException e) {
            throw new RuntimeException("无法创建状态目录: " + stateHome.resolve(agentId), e);
        }
    }

    /** 获取指定会话的状态文件路径 */
    private Path stateFile(String userId, String sessionId) {
        String safeSession = sessionId.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (userId != null && !userId.isEmpty()) {
            String safeUser = userId.replaceAll("[^a-zA-Z0-9._-]", "_");
            // 确保用户子目录存在
            Path userDir = stateHome.resolve(agentId).resolve(safeUser);
            try {
                Files.createDirectories(userDir);
            } catch (IOException e) {
                throw new RuntimeException("无法创建用户状态目录: " + userDir, e);
            }
            return userDir.resolve(safeSession + ".json");
        }
        return stateHome.resolve(agentId).resolve(safeSession + ".json");
    }

    @Override
    public AgentState load(String userId, String sessionId) {
        Path file = stateFile(userId, sessionId);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            AgentState state = AgentState.fromJson(json);
            // 确保反序列化后的 sessionId/userId 正确
            if (state.getSessionId() == null) {
                state.setSessionId(sessionId);
            }
            if (state.getUserId() == null) {
                state.setUserId(userId);
            }
            log.info("[JsonFileStore] 加载状态: session={}, messages={}, file={}",
                    sessionId, state.messageCount(), file.getFileName());
            return state;
        } catch (Exception e) {
            log.warn("[JsonFileStore] 加载状态失败: {} — {}", file, e.getMessage());
            return null;
        }
    }

    @Override
    public void save(AgentState state) {
        if (state == null || state.getSessionId() == null) return;
        Path file = stateFile(state.getUserId(), state.getSessionId());
        try {
            String json = state.toJson();
            // 原子写入：先写临时文件再 rename
            Path temp = file.resolveSibling(file.getFileName() + ".tmp." + UUID.randomUUID());
            Files.writeString(temp, json, StandardCharsets.UTF_8);
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            log.debug("[JsonFileStore] 保存状态: session={}, messages={}, file={}",
                    state.getSessionId(), state.messageCount(), file.getFileName());
        } catch (IOException e) {
            log.error("[JsonFileStore] 保存状态失败: {}", e.getMessage());
        }
    }

    @Override
    public void delete(String userId, String sessionId) {
        Path file = stateFile(userId, sessionId);
        try {
            Files.deleteIfExists(file);
            log.info("[JsonFileStore] 删除状态: session={}, file={}", sessionId, file.getFileName());
        } catch (IOException e) {
            log.warn("[JsonFileStore] 删除状态失败: {} — {}", file, e.getMessage());
        }
    }

    /** 获取状态根目录 */
    public Path getStateHome() {
        return stateHome;
    }
}