package com.simple.agent.memory;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 基于文件的长期记忆管理，参考 agentscope-java 两层记忆模型。
 * <p>
 * Layer 1: memory/YYYY-MM-DD.md — 每日账本，append-only，由 flush 写入
 * Layer 2: MEMORY.md — 精选长期记忆，由 consolidate 合并生成
 * <p>
 * 目录结构：
 * <pre>
 * baseDir/
 * ├── MEMORY.md              (精选长期记忆，自动注入系统提示)
 * └── memory/
 *     ├── 2026-06-22.md       (每日账本)
 *     └── 2026-06-23.md
 * </pre>
 */
@Slf4j
public class FileBasedLongTermMemory {

    private final Path baseDir;
    private final Path memoryDir;

    public FileBasedLongTermMemory(String baseDirPath) {
        this.baseDir = Paths.get(baseDirPath);
        this.memoryDir = this.baseDir.resolve("memory");
        try {
            Files.createDirectories(this.memoryDir);
        } catch (IOException e) {
            throw new RuntimeException("创建记忆目录失败: " + this.memoryDir, e);
        }
    }

    public String getBaseDir() {
        return baseDir.toAbsolutePath().toString();
    }

    // ==================== MEMORY.md (Layer 2) ====================

    /**
     * 读取 MEMORY.md 内容（精选长期记忆）
     */
    public String readMemoryMd() {
        Path memoryMd = baseDir.resolve("MEMORY.md");
        return readFile(memoryMd);
    }

    /**
     * 写入 MEMORY.md（覆盖）
     */
    public void writeMemoryMd(String content) {
        Path memoryMd = baseDir.resolve("MEMORY.md");
        writeFile(memoryMd, content);
        log.info("[LongTermMemory] 写入 MEMORY.md, 长度={}", content.length());
    }

    // ==================== 每日账本 (Layer 1) ====================

    /**
     * 读取指定日期的每日账本
     */
    public String readDailyMemory(LocalDate date) {
        Path dailyFile = getDailyMemoryPath(date);
        return readFile(dailyFile);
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
        log.info("[LongTermMemory] 追加每日账本 {}, 长度={}", dailyFile.getFileName(), content.length());
    }

    /**
     * 列出所有每日账本文件（按日期排序）
     */
    public List<Path> listDailyMemoryFiles() {
        try (Stream<Path> stream = Files.list(memoryDir)) {
            return stream
                    .filter(p -> p.toString().endsWith(".md"))
                    .filter(p -> !p.getFileName().toString().startsWith("."))
                    .sorted()
                    .collect(Collectors.toList());
        } catch (IOException e) {
            log.warn("[LongTermMemory] 列出每日账本失败: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    // ==================== 搜索 ====================

    /**
     * 在所有记忆文件中搜索关键词
     * <p>
     * 搜索范围：MEMORY.md + memory/*.md
     * 返回匹配的文件路径和包含关键词的行
     */
    public List<MemorySearchResult> search(String keyword) {
        List<MemorySearchResult> results = new ArrayList<>();

        // 搜索 MEMORY.md
        String memoryMdContent = readMemoryMd();
        if (!memoryMdContent.isEmpty()) {
            List<String> matchedLines = searchInText(memoryMdContent, keyword);
            if (!matchedLines.isEmpty()) {
                results.add(new MemorySearchResult("MEMORY.md", matchedLines));
            }
        }

        // 搜索每日账本
        for (Path dailyFile : listDailyMemoryFiles()) {
            String content = readFile(dailyFile);
            if (!content.isEmpty()) {
                List<String> matchedLines = searchInText(content, keyword);
                if (!matchedLines.isEmpty()) {
                    results.add(new MemorySearchResult(
                            baseDir.relativize(dailyFile).toString(), matchedLines));
                }
            }
        }

        return results;
    }

    /**
     * 读取指定记忆文件的指定行范围
     */
    public String readFileLines(String relativePath, int startLine, int endLine) {
        Path filePath = baseDir.resolve(relativePath);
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

    // ==================== 合并 (Consolidation) ====================

    /**
     * 将每日账本合并到 MEMORY.md。
     * <p>
     * 简化版：直接把每日账本中不在 MEMORY.md 里的条目追加到 MEMORY.md。
     * 生产版（agentscope-java）会用 LLM 去重和精炼。
     */
    public void consolidate() {
        String existingMemory = readMemoryMd();
        StringBuilder newEntries = new StringBuilder();

        for (Path dailyFile : listDailyMemoryFiles()) {
            String dailyContent = readFile(dailyFile);
            if (dailyContent.isEmpty()) continue;

            // 简单去重：如果 MEMORY.md 中已包含该条目则跳过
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
            log.info("[LongTermMemory] 合并完成, MEMORY.md 长度={}", updated.length());
        } else {
            log.info("[LongTermMemory] 无新条目需要合并");
        }
    }

    /**
     * 用 LLM 合并每日账本到 MEMORY.md（生产版）
     */
    public void consolidateWithLLM(com.simple.agent.SimpleChatModel model) {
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
            log.info("[LongTermMemory] 无每日账本需要合并");
            return;
        }

        String prompt = "你是一个记忆合并助手。请将以下每日记忆条目合并到长期记忆 MEMORY.md 中。\n"
                + "规则：\n"
                + "1. 保留所有重要信息，去除重复\n"
                + "2. 用简洁的 markdown 列表格式\n"
                + "3. 按类别分组（个人信息、偏好、项目决策等）\n"
                + "4. 不要丢失任何关键事实\n\n"
                + "当前 MEMORY.md 内容：\n"
                + (existingMemory.isEmpty() ? "(空)" : existingMemory)
                + "\n\n需要合并的每日账本：\n"
                + dailyContent;

        try {
            com.simple.agent.SimpleChatModel.ChatResult result =
                    model.chat(List.of(com.simple.agent.message.Message.user(prompt)), null);
            if (result.text != null && !result.text.trim().isEmpty()) {
                writeMemoryMd(result.text.trim());
                log.info("[LongTermMemory] LLM 合并完成, MEMORY.md 长度={}", result.text.length());
            }
        } catch (Exception e) {
            log.error("[LongTermMemory] LLM 合并失败: {}", e.getMessage());
        }
    }

    // ==================== 工具方法 ====================

    private Path getDailyMemoryPath(LocalDate date) {
        String fileName = date.format(DateTimeFormatter.ISO_LOCAL_DATE) + ".md";
        return memoryDir.resolve(fileName);
    }

    private String readFile(Path path) {
        try {
            if (Files.exists(path)) {
                return Files.readString(path);
            }
            return "";
        } catch (IOException e) {
            log.debug("[LongTermMemory] 读取文件失败 {}: {}", path, e.getMessage());
            return "";
        }
    }

    private void writeFile(Path path, String content) {
        try {
            Files.writeString(path, content, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        } catch (IOException e) {
            log.error("[LongTermMemory] 写入文件失败 {}: {}", path, e.getMessage());
        }
    }

    private void appendFile(Path path, String content) {
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, content, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            log.error("[LongTermMemory] 追加文件失败 {}: {}", path, e.getMessage());
        }
    }

    private List<String> searchInText(String text, String keyword) {
        String lowerText = text.toLowerCase();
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
            for (String line : matchedLines) {
                sb.append("- ").append(line).append("\n");
            }
            return sb.toString();
        }
    }
}
