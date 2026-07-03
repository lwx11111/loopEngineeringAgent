package com.harness.agent.memory;

import java.util.Set;

/**
 * 大工具结果卸载配置，参考 agentscope-java ToolResultEvictionConfig。
 * <p>
 * 与摘要压缩独立。当某条工具结果文本超过阈值（默认 80K 字符 ≈ 20K tokens），
 * 把全文写到工作区 offload 目录，上下文里只保留首尾各约 2K 字符 + 一个文件路径提示。
 * agent 想看全文就自己 read_file。
 * <p>
 * 默认排除 read_file / write_file / edit_file / grep / glob / list / memory_* 等工具——
 * 这些工具要么自带分页、要么返回值很小。Shell execute 默认不排除（输出可能非常大）。
 */
public class ToolResultEvictionConfig {

    private final int maxChars;
    private final int previewChars;
    private final Set<String> excludedTools;

    private ToolResultEvictionConfig(Builder b) {
        this.maxChars = b.maxChars;
        this.previewChars = b.previewChars;
        this.excludedTools = b.excludedTools;
    }

    /** 超过此字符数触发卸载（默认 80_000）。 */
    public int getMaxChars() { return maxChars; }

    /** 上下文中保留的首/尾字符数（默认 2_000）。 */
    public int getPreviewChars() { return previewChars; }

    /** 不参与卸载的工具名集合。 */
    public Set<String> getExcludedTools() { return excludedTools; }

    /** 指定工具是否被排除。 */
    public boolean isExcluded(String toolName) {
        if (toolName == null) return false;
        if (excludedTools.contains(toolName)) return true;
        // 通配匹配 memory_* / session_*
        for (String prefix : Set.of("memory_", "session_")) {
            if (toolName.startsWith(prefix)) return true;
        }
        return false;
    }

    public static Builder builder() { return new Builder(); }

    /** 默认配置：80K 触发，首尾各 2K 预览，排除常用小结果工具。 */
    public static ToolResultEvictionConfig defaults() {
        return builder().build();
    }

    public static class Builder {
        private int maxChars = 80_000;
        private int previewChars = 2_000;
        private Set<String> excludedTools = Set.of(
                "read_file", "write_file", "edit_file",
                "grep_files", "glob_files", "list_files"
        );

        public Builder maxChars(int v) { this.maxChars = v; return this; }
        public Builder previewChars(int v) { this.previewChars = v; return this; }
        public Builder excludedTools(Set<String> v) { this.excludedTools = v; return this; }
        public ToolResultEvictionConfig build() { return new ToolResultEvictionConfig(this); }
    }
}
