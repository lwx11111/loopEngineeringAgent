package com.simple.agent.tool;

import com.simple.agent.SimpleTool;
import com.simple.agent.memory.FileBasedLongTermMemory;

import java.util.List;
import java.util.Map;

/**
 * 记忆读取工具，参考 agentscope-java MemoryGetTool。
 * <p>
 * 读取指定记忆文件的内容（支持行范围），通常在 memory_search 后使用。
 */
public class MemoryGetTool implements SimpleTool {

    private final FileBasedLongTermMemory longTermMemory;

    public MemoryGetTool(FileBasedLongTermMemory longTermMemory) {
        this.longTermMemory = longTermMemory;
    }

    @Override
    public String name() {
        return "memory_get";
    }

    @Override
    public String description() {
        return "读取指定记忆文件的内容。在 memory_search 后使用此工具获取完整内容。"
                + "可指定行范围，不指定则返回全部内容。";
    }

    @Override
    public boolean concurrencySafe() {
        return true;
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "file_path", Map.of("type", "string",
                                "description", "记忆文件路径，如 MEMORY.md 或 memory/2026-06-22.md"),
                        "start_line", Map.of("type", "integer",
                                "description", "起始行号（从1开始），不指定则从头开始"),
                        "end_line", Map.of("type", "integer",
                                "description", "结束行号，不指定则到文件末尾")
                ),
                "required", List.of("file_path")
        );
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        String filePath = (String) arguments.getOrDefault("file_path", "");
        if (filePath.isEmpty()) {
            return "请提供文件路径";
        }

        int startLine = arguments.containsKey("start_line")
                ? ((Number) arguments.get("start_line")).intValue() : 1;
        int endLine = arguments.containsKey("end_line")
                ? ((Number) arguments.get("end_line")).intValue() : Integer.MAX_VALUE;

        // 如果不指定行范围，直接返回全部内容
        if (!arguments.containsKey("start_line") && !arguments.containsKey("end_line")) {
            String content;
            if (filePath.equals("MEMORY.md")) {
                content = longTermMemory.readMemoryMd();
            } else {
                content = longTermMemory.readFileLines(filePath, 1, Integer.MAX_VALUE);
            }
            if (content.isEmpty()) {
                return "文件为空或不存在: " + filePath;
            }
            return content;
        }

        String content = longTermMemory.readFileLines(filePath, startLine, endLine);
        if (content.isEmpty()) {
            return "文件为空或行范围无效: " + filePath;
        }
        return content;
    }
}
