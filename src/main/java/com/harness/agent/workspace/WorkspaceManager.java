package com.harness.agent.workspace;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Stream;

/**
 * 工作区管理器，参考 agentscope-java WorkspaceManager。
 * <p>
 * 设计理念（三条线索）：
 * <ol>
 *   <li>一切以目录与文件为准 — 能用 cat 读，能 git diff 比对，能让人工 review</li>
 *   <li>内容按生命周期分三类，互不混淆</li>
 *   <li>默认工作区在项目路径下，开箱即用</li>
 * </ol>
 * <p>
 * 目录布局：
 * <pre>
 * .loopAgent/workspace/
 * ├── AGENTS.md                    ← 静态：人格 + 行为约定（工程师编辑）
 * ├── MEMORY.md                    ← 长期记忆：合并后的精选事实
 * ├── tools.json                   ← 静态：MCP server + 工具白名单（可选）
 * ├── memory/                      ← 长期记忆：每天追加的事实流水账
 * │   └── YYYY-MM-DD.md
 * ├── knowledge/                   ← 静态：领域知识（工程师编辑）
 * │   └── KNOWLEDGE.md
 * ├── skills/                      ← 静态 + 运行时：技能定义
 * │   └── &lt;skill-name&gt;/SKILL.md
 * ├── plans/                       ← 运行时：计划文件
 * ├── agents/                      ← 运行时：子 agent 运行数据
 * │   └── &lt;agentId&gt;/
 * │       ├── sessions/
 * │       └── tasks/
 * ├── state/                       ← 运行时：Loop 状态文件
 * │   └── &lt;loopId&gt;-state.md
 * └── offload/                     ← 运行时：压缩时保存的原始消息
 * </pre>
 * <p>
 * 内容按生命周期分三类：
 * <table>
 *   <tr><th>类型</th><th>谁写</th><th>谁读</th><th>例子</th></tr>
 *   <tr><td>静态资产</td><td>工程师</td><td>框架每轮注入 system prompt</td><td>AGENTS.md、knowledge/、skills/</td></tr>
 *   <tr><td>运行时状态</td><td>框架/agent</td><td>框架下次 call 还原</td><td>agents/、state/、plans/</td></tr>
 *   <tr><td>长期记忆</td><td>agent + 后台任务</td><td>框架注入 + agent 工具查询</td><td>MEMORY.md、memory/</td></tr>
 * </table>
 */
@Slf4j
public class WorkspaceManager {

    /** 默认工作区根目录（相对于项目根目录） */
    public static final String DEFAULT_WORKSPACE_ROOT = ".loopAgent/workspace";

    // ==================== 路径常量 ====================
    public static final String AGENTS_MD = "AGENTS.md";
    public static final String MEMORY_MD = "MEMORY.md";
    public static final String TOOLS_JSON = "tools.json";
    public static final String MEMORY_DIR = "memory";
    public static final String SKILLS_DIR = "skills";
    public static final String KNOWLEDGE_DIR = "knowledge";
    public static final String KNOWLEDGE_MD = "KNOWLEDGE.md";
    public static final String PLANS_DIR = "plans";
    public static final String AGENTS_DIR = "agents";
    public static final String SESSIONS_DIR = "sessions";
    public static final String TASKS_DIR = "tasks";
    public static final String STATE_DIR = "state";
    public static final String OFFLOAD_DIR = "offload";

    private final Path workspace;

    public WorkspaceManager() {
        this(Path.of(DEFAULT_WORKSPACE_ROOT));
    }

    public WorkspaceManager(String workspacePath) {
        this(Path.of(workspacePath));
    }

    public WorkspaceManager(Path workspacePath) {
        this.workspace = workspacePath.toAbsolutePath().normalize();
        initDirectoryStructure();
    }

    /**
     * 初始化目录结构（创建必要的目录和初始文件）
     */
    private void initDirectoryStructure() {
        try {
            Files.createDirectories(workspace);
            Files.createDirectories(workspace.resolve(MEMORY_DIR));
            Files.createDirectories(workspace.resolve(KNOWLEDGE_DIR));
            Files.createDirectories(workspace.resolve(SKILLS_DIR));
            Files.createDirectories(workspace.resolve(PLANS_DIR));
            Files.createDirectories(workspace.resolve(AGENTS_DIR));
            Files.createDirectories(workspace.resolve(STATE_DIR));
            Files.createDirectories(workspace.resolve(OFFLOAD_DIR));

            // 创建 AGENTS.md 如果不存在
            Path agentsMd = workspace.resolve(AGENTS_MD);
            if (!Files.exists(agentsMd)) {
                String defaultContent = "# Agent Persona\n\n"
                        + "Define your agent's persona and behavior conventions here.\n\n"
                        + "## Conventions\n- Use Chinese for responses\n- Be concise and helpful\n";
                Files.writeString(agentsMd, defaultContent);
                log.info("[Workspace] 创建默认 {}", AGENTS_MD);
            }

            // 创建 MEMORY.md 如果不存在
            Path memoryMd = workspace.resolve(MEMORY_MD);
            if (!Files.exists(memoryMd)) {
                Files.writeString(memoryMd, "# Long-term Memory\n\nFacts and preferences consolidated from daily journals.\n");
                log.info("[Workspace] 创建默认 {}", MEMORY_MD);
            }

            // 创建 knowledge/KNOWLEDGE.md 如果不存在
            Path knowledgeMd = workspace.resolve(KNOWLEDGE_DIR).resolve(KNOWLEDGE_MD);
            if (!Files.exists(knowledgeMd)) {
                Files.writeString(knowledgeMd, "# Domain Knowledge\n\nProject-specific knowledge and conventions.\n");
                log.info("[Workspace] 创建默认 {}/{}", KNOWLEDGE_DIR, KNOWLEDGE_MD);
            }

            log.info("[Workspace] 工作区初始化完成: {}", workspace);
        } catch (IOException e) {
            throw new RuntimeException("初始化工作区失败: " + workspace, e);
        }
    }

    // ==================== 基础路径获取 ====================

    public Path getWorkspace() { return workspace; }
    public Path getMemoryDir() { return workspace.resolve(MEMORY_DIR); }
    public Path getSkillsDir() { return workspace.resolve(SKILLS_DIR); }
    public Path getKnowledgeDir() { return workspace.resolve(KNOWLEDGE_DIR); }
    public Path getPlansDir() { return workspace.resolve(PLANS_DIR); }
    public Path getAgentsDir() { return workspace.resolve(AGENTS_DIR); }
    public Path getStateDir() { return workspace.resolve(STATE_DIR); }
    public Path getOffloadDir() { return workspace.resolve(OFFLOAD_DIR); }

    // ==================== 静态资产读取（注入 system prompt） ====================

    /**
     * 读取 AGENTS.md — 人格 + 行为约定
     */
    public String readAgentsMd() {
        return readFile(workspace.resolve(AGENTS_MD));
    }

    /**
     * 读取 MEMORY.md — 精选长期记忆
     */
    public String readMemoryMd() {
        return readFile(workspace.resolve(MEMORY_MD));
    }

    /**
     * 写入 MEMORY.md（覆盖）
     */
    public void writeMemoryMd(String content) {
        writeFile(workspace.resolve(MEMORY_MD), content);
        log.info("[Workspace] 写入 {}, 长度={}", MEMORY_MD, content.length());
    }

    /**
     * 读取 knowledge/KNOWLEDGE.md — 领域知识
     */
    public String readKnowledgeMd() {
        return readFile(workspace.resolve(KNOWLEDGE_DIR).resolve(KNOWLEDGE_MD));
    }

    /**
     * 列出 knowledge/ 目录下所有文件
     */
    public List<Path> listKnowledgeFiles() {
        return listFiles(workspace.resolve(KNOWLEDGE_DIR));
    }

    // ==================== 长期记忆（memory/） ====================

    /**
     * 读取指定日期的每日账本
     */
    public String readDailyMemory(LocalDate date) {
        return readFile(getDailyMemoryPath(date));
    }

    /**
     * 追加内容到今日的每日账本
     */
    public void appendTodayDailyMemory(String content) {
        appendDailyMemory(LocalDate.now(), content);
    }

    /**
     * 追加内容到指定日期的每日账本
     */
    public void appendDailyMemory(LocalDate date, String content) {
        Path dailyFile = getDailyMemoryPath(date);
        appendFile(dailyFile, content);
        log.info("[Workspace] 追加每日账本 {}, 长度={}", dailyFile.getFileName(), content.length());
    }

    /**
     * 列出所有每日账本文件（按日期排序）
     */
    public List<Path> listDailyMemoryFiles() {
        return listFiles(workspace.resolve(MEMORY_DIR));
    }

    /**
     * 列出所有记忆文件路径（MEMORY.md + memory/*.md）
     */
    public List<String> listMemoryFilePaths() {
        List<String> paths = new ArrayList<>();
        if (Files.isRegularFile(workspace.resolve(MEMORY_MD))) {
            paths.add(MEMORY_MD);
        }
        for (Path p : listDailyMemoryFiles()) {
            paths.add(MEMORY_DIR + "/" + p.getFileName());
        }
        return paths;
    }

    private Path getDailyMemoryPath(LocalDate date) {
        String fileName = date.format(DateTimeFormatter.ISO_LOCAL_DATE) + ".md";
        return workspace.resolve(MEMORY_DIR).resolve(fileName);
    }

    // ==================== 记忆搜索 ====================

    /**
     * 在所有记忆文件中搜索关键词
     */
    public List<MemorySearchResult> searchMemory(String keyword) {
        List<MemorySearchResult> results = new ArrayList<>();

        // 搜索 MEMORY.md
        String memoryMdContent = readMemoryMd();
        if (!memoryMdContent.isEmpty()) {
            List<String> matchedLines = searchInText(memoryMdContent, keyword);
            if (!matchedLines.isEmpty()) {
                results.add(new MemorySearchResult(MEMORY_MD, matchedLines));
            }
        }

        // 搜索每日账本
        for (Path dailyFile : listDailyMemoryFiles()) {
            String content = readFile(dailyFile);
            if (!content.isEmpty()) {
                List<String> matchedLines = searchInText(content, keyword);
                if (!matchedLines.isEmpty()) {
                    results.add(new MemorySearchResult(
                            workspace.relativize(dailyFile).toString(), matchedLines));
                }
            }
        }

        return results;
    }

    /**
     * 读取指定记忆文件的指定行范围
     */
    public String readFileLines(String relativePath, int startLine, int endLine) {
        Path filePath = workspace.resolve(relativePath);
        String content = readFile(filePath);
        if (content.isEmpty()) return "";

        String[] lines = content.split("\n");
        int start = Math.max(0, startLine - 1);
        int end = Math.min(lines.length, endLine);

        StringBuilder sb = new StringBuilder();
        for (int i = start; i < end; i++) {
            sb.append(i + 1).append(": ").append(lines[i]).append("\n");
        }
        return sb.toString();
    }

    // ==================== 合并（Consolidation） ====================

    /**
     * 将每日账本合并到 MEMORY.md（简单去重版）
     */
    public void consolidate() {
        String existingMemory = readMemoryMd();
        StringBuilder newEntries = new StringBuilder();

        for (Path dailyFile : listDailyMemoryFiles()) {
            String dailyContent = readFile(dailyFile);
            if (dailyContent.isEmpty()) continue;

            for (String line : dailyContent.split("\n")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                if (!existingMemory.contains(trimmed)) {
                    newEntries.append(trimmed).append("\n");
                }
            }
        }

        if (newEntries.length() > 0) {
            String updated = existingMemory.isEmpty()
                    ? newEntries.toString()
                    : existingMemory + "\n" + newEntries;
            writeMemoryMd(updated);
            log.info("[Workspace] 合并完成, MEMORY.md 长度={}", updated.length());
        } else {
            log.info("[Workspace] 无新条目需要合并");
        }
    }

    /**
     * 用 LLM 合并每日账本到 MEMORY.md
     */
    public void consolidateWithLLM(com.harness.agent.HarnessChatModel model) {
        String existingMemory = readMemoryMd();
        StringBuilder dailyContent = new StringBuilder();

        for (Path dailyFile : listDailyMemoryFiles()) {
            String content = readFile(dailyFile);
            if (!content.isEmpty()) {
                dailyContent.append("### ").append(dailyFile.getFileName()).append("\n");
                dailyContent.append(content).append("\n\n");
            }
        }

        if (dailyContent.isEmpty()) {
            log.info("[Workspace] 无每日账本需要合并");
            return;
        }

        String prompt = "你是一个记忆合并助手。请将以下每日记忆条目合并到长期记忆 MEMORY.md 中。\n"
                + "规则：\n1. 保留所有重要信息，去除重复\n2. 用简洁的 markdown 列表格式\n"
                + "3. 按类别分组（个人信息、偏好、项目决策等）\n4. 不要丢失任何关键事实\n\n"
                + "当前 MEMORY.md 内容：\n" + (existingMemory.isEmpty() ? "(空)" : existingMemory)
                + "\n\n需要合并的每日账本：\n" + dailyContent;

        try {
            com.harness.agent.HarnessChatModel.ChatResult result =
                    model.chat(List.of(com.harness.agent.message.Message.user(prompt)), null);
            if (result.text != null && !result.text.trim().isEmpty()) {
                writeMemoryMd(result.text.trim());
            }
        } catch (Exception e) {
            log.error("[Workspace] LLM 合并失败: {}", e.getMessage());
        }
    }

    // ==================== Offload ====================

    /**
     * 保存原始消息到 offload 目录
     */
    public String offloadMessages(String content) {
        try {
            String today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE);
            String fileName = "conversation_" + today + "_" + System.currentTimeMillis() + ".md";
            Path offloadFile = workspace.resolve(OFFLOAD_DIR).resolve(fileName);
            writeFile(offloadFile, content);
            String relativePath = OFFLOAD_DIR + "/" + fileName;
            log.info("[Workspace] Offload 完成: {}", relativePath);
            return relativePath;
        } catch (Exception e) {
            log.error("[Workspace] Offload 失败: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 保存单个工具结果全文到 offload 目录（用于 ToolResultEviction）。
     * <p>
     * 与 {@link #offloadMessages} 不同：文件名带工具名前缀，便于后续按工具筛选。
     * 返回相对工作区根目录的路径（如 "offload/tool_get_weather_xxx.txt"）。
     */
    public String offloadToolResult(String toolName, String resultText) {
        try {
            String safeName = toolName == null ? "tool" : toolName.replaceAll("[^a-zA-Z0-9_-]", "_");
            String fileName = "tool_" + safeName + "_" + System.currentTimeMillis() + ".txt";
            Path offloadFile = workspace.resolve(OFFLOAD_DIR).resolve(fileName);
            writeFile(offloadFile, resultText);
            String relativePath = OFFLOAD_DIR + "/" + fileName;
            log.info("[Workspace] 工具结果 offload: tool={}, len={}, path={}",
                    toolName, resultText.length(), relativePath);
            return relativePath;
        } catch (Exception e) {
            log.error("[Workspace] 工具结果 offload 失败: {}", e.getMessage());
            return null;
        }
    }

    // ==================== 后台维护 ====================

    /**
     * 归档超过指定天数的每日账本到归档子目录。
     * <p>
     * 参考 agentscope-java 的后台维护：旧账本移到 memory/archive/，
     * 不再被 memory_search 默认扫描，但仍可通过显式路径访问。
     *
     * @param days 超过此天数的每日账本会被归档（默认 90）
     * @return 归档的文件数
     */
    public int archiveOldDailyMemories(int days) {
        Path archiveDir = workspace.resolve(MEMORY_DIR).resolve("archive");
        LocalDate cutoff = LocalDate.now().minusDays(days);
        int archived = 0;
        try {
            Files.createDirectories(archiveDir);
            for (Path dailyFile : listDailyMemoryFiles()) {
                String name = dailyFile.getFileName().toString();
                if (!name.matches("\\d{4}-\\d{2}-\\d{2}\\.md")) continue;
                LocalDate date = LocalDate.parse(name.substring(0, name.length() - 3));
                if (date.isBefore(cutoff)) {
                    Files.move(dailyFile, archiveDir.resolve(dailyFile.getFileName()),
                            StandardCopyOption.REPLACE_EXISTING);
                    archived++;
                }
            }
            if (archived > 0) {
                log.info("[Workspace] 归档 {} 个旧每日账本（>{}天）到 {}", archived, days, archiveDir);
            }
        } catch (IOException e) {
            log.warn("[Workspace] 归档每日账本失败: {}", e.getMessage());
        }
        return archived;
    }

    /**
     * 清理超过指定天数的 offload 文件。
     * <p>
     * offload 文件是压缩时保存的原始消息，长期不访问可清理。
     *
     * @param days 超过此天数的 offload 文件会被删除（默认 30）
     * @return 清理的文件数
     */
    public int cleanOldOffloadFiles(int days) {
        Path dir = getOffloadDir();
        if (!Files.isDirectory(dir)) return 0;
        long cutoffMs = System.currentTimeMillis() - (long) days * 24 * 3600 * 1000;
        int cleaned = 0;
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path p : (Iterable<Path>) stream::iterator) {
                if (!Files.isRegularFile(p)) continue;
                try {
                    if (Files.getLastModifiedTime(p).toMillis() < cutoffMs) {
                        Files.deleteIfExists(p);
                        cleaned++;
                    }
                } catch (IOException ignore) {
                    // 单个文件删除失败不影响整体
                }
            }
            if (cleaned > 0) {
                log.info("[Workspace] 清理 {} 个旧 offload 文件（>{}天）", cleaned, days);
            }
        } catch (IOException e) {
            log.warn("[Workspace] 清理 offload 失败: {}", e.getMessage());
        }
        return cleaned;
    }

    // ==================== 构建系统提示 ====================

    /**
     * 构建完整的系统提示上下文（参考 WorkspaceContextMiddleware）。
     * <p>
     * 将工作区中的静态资产和长期记忆注入到系统提示中：
     * <ul>
     *   <li>AGENTS.md — 人格和行为约定</li>
     *   <li>KNOWLEDGE.md — 领域知识</li>
     *   <li>MEMORY.md — 精选长期记忆</li>
     * </ul>
     */
    public String buildWorkspaceContext() {
        StringBuilder sb = new StringBuilder();

        // AGENTS.md — 人格
        String agentsMd = readAgentsMd();
        if (!agentsMd.isBlank()) {
            sb.append("## Persona (AGENTS.md)\n").append(agentsMd).append("\n\n");
        }

        // KNOWLEDGE.md — 领域知识
        String knowledgeMd = readKnowledgeMd();
        if (!knowledgeMd.isBlank()) {
            sb.append("## Domain Knowledge (knowledge/KNOWLEDGE.md)\n").append(knowledgeMd).append("\n\n");
        }

        // MEMORY.md — 长期记忆
        String memoryMd = readMemoryMd();
        if (!memoryMd.isBlank()) {
            sb.append("## Long-term Memory (MEMORY.md)\n").append(memoryMd)
                    .append("\n\n(Use memory_search tool to search for more information in memory/*.md)\n\n");
        }

        return sb.toString();
    }

    // ==================== 工具方法 ====================

    private String readFile(Path path) {
        try {
            if (Files.exists(path)) return Files.readString(path, StandardCharsets.UTF_8);
            return "";
        } catch (IOException e) {
            log.debug("[Workspace] 读取文件失败 {}: {}", path, e.getMessage());
            return "";
        }
    }

    private void writeFile(Path path, String content) {
        try {
            Files.createDirectories(path.getParent());
            // 原子写入：先写临时文件再 rename
            Path temp = path.resolveSibling(path.getFileName() + ".tmp." + UUID.randomUUID());
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            try {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            log.error("[Workspace] 写入文件失败 {}: {}", path, e.getMessage());
        }
    }

    private void appendFile(Path path, String content) {
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, content, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            log.error("[Workspace] 追加文件失败 {}: {}", path, e.getMessage());
        }
    }

    private List<Path> listFiles(Path dir) {
        if (!Files.isDirectory(dir)) return Collections.emptyList();
        try (Stream<Path> stream = Files.list(dir)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".md"))
                    .filter(p -> !p.getFileName().toString().startsWith("."))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            log.warn("[Workspace] 列出文件失败 {}: {}", dir, e.getMessage());
            return Collections.emptyList();
        }
    }

    private List<String> searchInText(String text, String keyword) {
        String lowerKeyword = keyword.toLowerCase();
        List<String> matched = new ArrayList<>();
        for (String line : text.split("\n")) {
            if (line.toLowerCase().contains(lowerKeyword)) {
                matched.add(line.trim());
            }
        }
        return matched;
    }

    /**
     * 搜索结果
     */
    public static class MemorySearchResult {
        public final String filePath;
        public final List<String> matchedLines;

        public MemorySearchResult(String filePath, List<String> matchedLines) {
            this.filePath = filePath;
            this.matchedLines = matchedLines;
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder();
            sb.append("### ").append(filePath).append("\n");
            for (String line : matchedLines) sb.append("- ").append(line).append("\n");
            return sb.toString();
        }
    }
}
