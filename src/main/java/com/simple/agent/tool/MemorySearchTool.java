package com.simple.agent.tool;

import com.simple.agent.SimpleTool;
import com.simple.agent.memory.FileBasedLongTermMemory;

import java.util.List;
import java.util.Map;

/**
 * 记忆搜索工具，参考 agentscope-java MemorySearchTool。
 * <p>
 * 在 MEMORY.md + memory/*.md 中搜索关键词，返回匹配的条目。
 * 模型通过此工具访问长期记忆中的信息。
 */
public class MemorySearchTool implements SimpleTool {

    private final FileBasedLongTermMemory longTermMemory;

    public MemorySearchTool(FileBasedLongTermMemory longTermMemory) {
        this.longTermMemory = longTermMemory;
    }

    @Override
    public String name() {
        return "memory_search";
    }

    @Override
    public String description() {
        return "在长期记忆文件 (MEMORY.md + memory/*.md) 中搜索关键词。"
                + "当你需要回忆之前对话中的重要信息（用户偏好、决策、个人信息等）时使用此工具。";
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
                        "keyword", Map.of("type", "string", "description", "搜索关键词")
                ),
                "required", List.of("keyword")
        );
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        String keyword = (String) arguments.getOrDefault("keyword", "");
        if (keyword.isEmpty()) {
            return "请提供搜索关键词";
        }

        List<FileBasedLongTermMemory.MemorySearchResult> results = longTermMemory.search(keyword);
        if (results.isEmpty()) {
            return "未找到与 \"" + keyword + "\" 相关的记忆";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("找到 ").append(results.size()).append(" 个相关记忆文件:\n\n");
        for (FileBasedLongTermMemory.MemorySearchResult r : results) {
            sb.append(r.toString()).append("\n");
        }
        return sb.toString();
    }
}
