package com.harness.agent.loop;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 结构化状态管理，参考 Loop Engineering 的 STATE.md 模式。
 * <p>
 * STATE.md 是 Loop 最重要的产物，回答三个核心问题：
 * <ul>
 *   <li>当前在做什么？</li>
 *   <li>上次尝试了什么，结果如何？</li>
 *   <li>什么在等待人工处理？</li>
 * </ul>
 * <p>
 * 状态结构：
 * <pre>
 * # Loop State — {loopName}
 * Last run: 2026-06-22T10:00:00Z
 *
 * ## High Priority
 * - [acting] 修复登录页面的 CSS 问题 (#123)
 * - [waiting] 等待人工审批：数据库迁移方案
 *
 * ## Watch List
 * - 监控 CI 失败率
 *
 * ## Recent Outcomes
 * - [2026-06-22] daily-triage: 发现 3 个新 issue，已自动标记优先级
 * - [2026-06-21] daily-triage: 修复了 README 链接问题
 *
 * ## Paused / Escalated
 * - [escalated] 安全漏洞修复需要人工确认
 * </pre>
 */
@Slf4j
public class LoopState {

    private final Path stateFile;
    private final String loopName;
    private volatile Instant lastRunTime;
    private final List<String> highPriority = new ArrayList<>();
    private final List<String> watchList = new ArrayList<>();
    private final List<String> recentOutcomes = new ArrayList<>();
    private final List<String> pausedEscalated = new ArrayList<>();
    private final Map<String, Object> metadata = new ConcurrentHashMap<>();

    public LoopState(String loopName, String stateDir) {
        this.loopName = loopName;
        this.stateFile = Path.of(stateDir, loopName + "-state.md");
        load();
    }

    // ==================== 读取状态 ====================

    public Instant getLastRunTime() { return lastRunTime; }
    public List<String> getHighPriority() { return new ArrayList<>(highPriority); }
    public List<String> getWatchList() { return new ArrayList<>(watchList); }
    public List<String> getRecentOutcomes() { return new ArrayList<>(recentOutcomes); }
    public List<String> getPausedEscalated() { return new ArrayList<>(pausedEscalated); }
    public Map<String, Object> getMetadata() { return new HashMap<>(metadata); }

    public boolean isPaused() {
        return highPriority.stream().anyMatch(s -> s.contains("[paused]"));
    }

    public boolean hasWaitingForHuman() {
        return highPriority.stream().anyMatch(s -> s.contains("[waiting]") || s.contains("[escalated]"))
                || !pausedEscalated.isEmpty();
    }

    // ==================== 更新状态 ====================

    /**
     * 记录本次运行开始
     */
    public void markRunStart() {
        this.lastRunTime = Instant.now();
        save();
    }

    /**
     * 添加高优先级条目
     */
    public void addHighPriority(String item) {
        highPriority.add(0, item); // 最新的在前面
        save();
    }

    /**
     * 移除高优先级条目
     */
    public void removeHighPriority(String item) {
        highPriority.removeIf(s -> s.equals(item));
        save();
    }

    /**
     * 添加观察项
     */
    public void addWatchItem(String item) {
        watchList.add(item);
        save();
    }

    /**
     * 记录运行结果
     */
    public void addOutcome(String outcome) {
        String entry = "[" + Instant.now().toString().substring(0, 10) + "] " + loopName + ": " + outcome;
        recentOutcomes.add(0, entry);
        // 只保留最近 20 条
        while (recentOutcomes.size() > 20) recentOutcomes.remove(recentOutcomes.size() - 1);
        save();
    }

    /**
     * 添加升级/暂停项
     */
    public void addEscalated(String item) {
        pausedEscalated.add(0, item);
        save();
    }

    /**
     * 清除升级项
     */
    public void resolveEscalated(String item) {
        pausedEscalated.removeIf(s -> s.equals(item));
        save();
    }

    /**
     * 设置元数据
     */
    public void setMeta(String key, Object value) {
        metadata.put(key, value);
        save();
    }

    public Object getMeta(String key) {
        return metadata.get(key);
    }

    // ==================== 持久化 ====================

    /**
     * 保存状态到 STATE.md 文件
     */
    public synchronized void save() {
        try {
            Files.createDirectories(stateFile.getParent());
            Files.writeString(stateFile, toMarkdown());
            log.debug("[LoopState] 保存状态到 {}", stateFile);
        } catch (IOException e) {
            log.error("[LoopState] 保存状态失败: {}", e.getMessage());
        }
    }

    /**
     * 从 STATE.md 文件加载状态
     */
    public synchronized void load() {
        if (!Files.exists(stateFile)) {
            log.info("[LoopState] 状态文件不存在，使用空状态: {}", stateFile);
            return;
        }

        try {
            String content = Files.readString(stateFile);
            parseMarkdown(content);
            log.info("[LoopState] 加载状态: {}", stateFile);
        } catch (IOException e) {
            log.error("[LoopState] 加载状态失败: {}", e.getMessage());
        }
    }

    // ==================== 序列化 ====================

    public String toMarkdown() {
        StringBuilder sb = new StringBuilder();
        sb.append("# Loop State — ").append(loopName).append("\n");
        sb.append("Last run: ").append(lastRunTime != null ? lastRunTime.toString() : "never").append("\n\n");

        sb.append("## High Priority\n");
        for (String item : highPriority) sb.append("- ").append(item).append("\n");
        if (highPriority.isEmpty()) sb.append("—\n");
        sb.append("\n");

        sb.append("## Watch List\n");
        for (String item : watchList) sb.append("- ").append(item).append("\n");
        if (watchList.isEmpty()) sb.append("—\n");
        sb.append("\n");

        sb.append("## Recent Outcomes\n");
        for (String item : recentOutcomes) sb.append("- ").append(item).append("\n");
        if (recentOutcomes.isEmpty()) sb.append("—\n");
        sb.append("\n");

        sb.append("## Paused / Escalated\n");
        for (String item : pausedEscalated) sb.append("- ").append(item).append("\n");
        if (pausedEscalated.isEmpty()) sb.append("—\n");

        if (!metadata.isEmpty()) {
            sb.append("\n## Metadata\n");
            for (Map.Entry<String, Object> e : metadata.entrySet()) {
                sb.append("- ").append(e.getKey()).append(": ").append(e.getValue()).append("\n");
            }
        }

        return sb.toString();
    }

    private void parseMarkdown(String content) {
        highPriority.clear();
        watchList.clear();
        recentOutcomes.clear();
        pausedEscalated.clear();

        String currentSection = "";
        for (String line : content.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("# Loop State")) continue;
            if (trimmed.startsWith("Last run:")) {
                String timeStr = trimmed.substring("Last run:".length()).trim();
                if (!"never".equals(timeStr)) {
                    try { lastRunTime = Instant.parse(timeStr); } catch (Exception e) { /* ignore */ }
                }
                continue;
            }
            if (trimmed.startsWith("## High Priority")) { currentSection = "high"; continue; }
            if (trimmed.startsWith("## Watch List")) { currentSection = "watch"; continue; }
            if (trimmed.startsWith("## Recent Outcomes")) { currentSection = "outcomes"; continue; }
            if (trimmed.startsWith("## Paused / Escalated")) { currentSection = "escalated"; continue; }
            if (trimmed.startsWith("## Metadata")) { currentSection = "metadata"; continue; }
            if (trimmed.startsWith("##")) { currentSection = ""; continue; }

            if (trimmed.startsWith("- ")) {
                String item = trimmed.substring(2);
                switch (currentSection) {
                    case "high" -> highPriority.add(item);
                    case "watch" -> watchList.add(item);
                    case "outcomes" -> recentOutcomes.add(item);
                    case "escalated" -> pausedEscalated.add(item);
                    case "metadata" -> {
                        int idx = item.indexOf(':');
                        if (idx > 0) metadata.put(item.substring(0, idx).trim(), item.substring(idx + 1).trim());
                    }
                }
            }
        }
    }

    @Override
    public String toString() {
        return "LoopState{loop='" + loopName + "', highPriority=" + highPriority.size()
                + ", outcomes=" + recentOutcomes.size() + ", escalated=" + pausedEscalated.size() + "}";
    }
}
