package com.simple.agent.tool;

import com.simple.agent.SimpleTool;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 文件写入工具，参考 agentscope 框架的 WriteFileTool 实现。
 * <p>
 * 功能：
 * - 创建新文件
 * - 覆盖整个文件
 * - 替换指定行范围的内容
 * - 安全：可配置 baseDir 限制访问范围，防止路径穿越
 * <p>
 * 写操作工具，concurrencySafe=false。
 */
@Slf4j
public class WriteFileTool implements SimpleTool {

    private final String baseDir;

    public WriteFileTool() {
        this(null);
    }

    public WriteFileTool(String baseDir) {
        this.baseDir = baseDir != null ? Paths.get(baseDir).toAbsolutePath().normalize().toString() : null;
        if (this.baseDir != null) {
            log.info("[WriteFileTool] baseDir={}", this.baseDir);
        }
    }

    @Override
    public String name() {
        return "write_file";
    }

    @Override
    public String description() {
        return "Write content to a text file. "
                + "If the file does not exist, it will be created (including parent directories). "
                + "If ranges is provided, only the specified lines will be replaced; "
                + "otherwise, the entire file will be overwritten. "
                + "Range format: 'start,end' (1-based, inclusive), e.g., '1,5'.";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "file_path", Map.of(
                                "type", "string",
                                "description", "The path of the file to write"
                        ),
                        "content", Map.of(
                                "type", "string",
                                "description", "The content to write to the file"
                        ),
                        "ranges", Map.of(
                                "type", "string",
                                "description", "Line range to replace, e.g., '1,5'. "
                                        + "If not provided, the entire file will be overwritten."
                        )
                ),
                "required", List.of("file_path", "content")
        );
    }

    @Override
    public boolean concurrencySafe() {
        return false;
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        String filePath = (String) arguments.get("file_path");
        String content = (String) arguments.get("content");
        String ranges = arguments.get("ranges") != null ? String.valueOf(arguments.get("ranges")) : null;

        if (content == null) content = "";

        Path path;
        try {
            path = validatePath(filePath);
        } catch (Exception e) {
            return "Error: " + e.getMessage();
        }

        try {
            if (!Files.exists(path)) {
                Path parentDir = path.getParent();
                if (parentDir != null && !Files.exists(parentDir)) {
                    Files.createDirectories(parentDir);
                }
                Files.writeString(path, content, StandardCharsets.UTF_8);
                log.info("[WriteFileTool] 创建新文件: {}", filePath);
                return "Successfully created and wrote to " + filePath;
            }

            if (ranges != null && !ranges.trim().isEmpty()) {
                return replaceLines(path, filePath, content, ranges);
            }

            Files.writeString(path, content, StandardCharsets.UTF_8);
            log.info("[WriteFileTool] 覆盖文件: {}", filePath);
            return "Successfully overwrote " + filePath;

        } catch (Exception e) {
            log.error("[WriteFileTool] 写入文件失败: {}", filePath, e);
            return "Error writing file: " + e.getMessage();
        }
    }

    private String replaceLines(Path path, String filePath, String content, String ranges) throws Exception {
        int[] range = parseRanges(ranges);
        if (range == null) {
            return "Error: Invalid range format: " + ranges + ". Expected 'start,end' like '1,5'.";
        }

        int start = range[0];
        int end = range[1];

        List<String> originalLines = Files.readAllLines(path, StandardCharsets.UTF_8);

        if (start > originalLines.size()) {
            return "Error: Start line " + start + " exceeds file length " + originalLines.size();
        }

        List<String> newLines = new ArrayList<>();
        if (start > 1) {
            newLines.addAll(originalLines.subList(0, start - 1));
        }
        newLines.add(content);
        if (end < originalLines.size()) {
            newLines.addAll(originalLines.subList(end, originalLines.size()));
        }

        String joinedContent = String.join("\n", newLines);
        Files.writeString(path, joinedContent, StandardCharsets.UTF_8);
        log.info("[WriteFileTool] 替换文件 {} 的第 {}-{} 行", filePath, start, end);
        return "Successfully replaced lines " + start + "-" + end + " in " + filePath;
    }

    private Path validatePath(String filePath) throws Exception {
        Path path = Paths.get(filePath).toAbsolutePath().normalize();
        if (baseDir != null) {
            Path basePath = Paths.get(baseDir);
            if (!path.startsWith(basePath)) {
                throw new Exception("Access denied: path is outside base directory. baseDir=" + baseDir);
            }
        }
        return path;
    }

    private int[] parseRanges(String ranges) {
        try {
            String cleaned = ranges.replace("[", "").replace("]", "").trim();
            String[] parts = cleaned.split(",");
            if (parts.length != 2) return null;
            return new int[]{Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim())};
        } catch (Exception e) {
            return null;
        }
    }
}
