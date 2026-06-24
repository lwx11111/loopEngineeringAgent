package com.simple.agent.tool;

import com.simple.agent.SimpleTool;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

/**
 * 文件读取工具，参考 agentscope 框架的 ReadFileTool 实现。
 * <p>
 * 功能：
 * - 读取文件全部内容（带行号）
 * - 读取指定行范围
 * - 支持负数索引（如 -100,-1 表示最后100行）
 * - 安全：可配置 baseDir 限制访问范围，防止路径穿越
 * <p>
 * 只读工具，concurrencySafe=true。
 */
@Slf4j
public class ReadFileTool implements SimpleTool {

    private final String baseDir;

    public ReadFileTool() {
        this(null);
    }

    public ReadFileTool(String baseDir) {
        this.baseDir = baseDir != null ? Paths.get(baseDir).toAbsolutePath().normalize().toString() : null;
        if (this.baseDir != null) {
            log.info("[ReadFileTool] baseDir={}", this.baseDir);
        }
    }

    @Override
    public String name() {
        return "read_file";
    }

    @Override
    public String description() {
        return "Read the content of a text file with line numbers. "
                + "Supports reading specific line ranges (e.g., '1,100') and negative indices "
                + "(e.g., '-100,-1' for last 100 lines). "
                + "If ranges is not provided, the entire file will be returned.";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "file_path", Map.of(
                                "type", "string",
                                "description", "The path of the file to read"
                        ),
                        "ranges", Map.of(
                                "type", "string",
                                "description", "Line range to read, e.g., '1,100' or '-100,-1'. "
                                        + "If not provided, the entire file is returned."
                        )
                ),
                "required", List.of("file_path")
        );
    }

    @Override
    public boolean concurrencySafe() {
        return true;
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        String filePath = (String) arguments.get("file_path");
        String ranges = arguments.get("ranges") != null ? String.valueOf(arguments.get("ranges")) : null;

        Path path;
        try {
            path = validatePath(filePath);
        } catch (Exception e) {
            return "Error: " + e.getMessage();
        }

        if (!Files.exists(path)) {
            return "Error: File does not exist: " + filePath;
        }
        if (!Files.isRegularFile(path)) {
            return "Error: Path is not a file: " + filePath;
        }

        try {
            List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);

            if (ranges == null || ranges.trim().isEmpty()) {
                String content = formatLinesWithNumbers(lines, 1, lines.size());
                return "Content of " + filePath + ":\n" + content;
            }

            int[] range = parseRanges(ranges);
            if (range == null) {
                return "Error: Invalid range format: " + ranges + ". Expected 'start,end' like '1,100'.";
            }

            int start = range[0];
            int end = range[1];

            if (start < 0) start = lines.size() + start + 1;
            if (end < 0) end = lines.size() + end + 1;

            start = Math.max(1, start);
            end = Math.min(lines.size(), end);

            if (start > end) {
                return "Error: Invalid range: start=" + start + " > end=" + end;
            }

            String content = formatLinesWithNumbers(lines, start, end);
            return "Content of " + filePath + " (lines " + start + "-" + end + "):\n" + content;

        } catch (Exception e) {
            log.error("[ReadFileTool] 读取文件失败: {}", filePath, e);
            return "Error reading file: " + e.getMessage();
        }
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

    private String formatLinesWithNumbers(List<String> lines, int start, int end) {
        StringBuilder sb = new StringBuilder();
        for (int i = start - 1; i <= end - 1 && i < lines.size(); i++) {
            sb.append(String.format("%6d→%s\n", i + 1, lines.get(i)));
        }
        return sb.toString();
    }
}
