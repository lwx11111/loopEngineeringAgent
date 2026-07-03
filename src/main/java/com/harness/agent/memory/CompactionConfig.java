package com.harness.agent.memory;

import com.harness.agent.HarnessChatModel;

/**
 * 对话压缩配置，参考 agentscope-java CompactionConfig。
 * <p>
 * 两条触发线（任一满足即触发）：
 * <ul>
 *   <li>{@link #triggerMessages} — 按消息条数触发（0 表示关闭）</li>
 *   <li>{@link #triggerTokens} — 按 token 估算触发（0 表示关闭）</li>
 * </ul>
 * 保留策略：
 * <ul>
 *   <li>{@link #keepMessages} — 压缩后保留最近 N 条原文</li>
 *   <li>{@link #keepTokens} — 非 0 时按 token 预算从尾部往前算，覆盖 keepMessages</li>
 * </ul>
 * <p>
 * 默认值与 agentscope-java 一致：50 条触发 / 80K tokens 触发 / 保留 20 条。
 */
public class CompactionConfig {

    /** 默认摘要 prompt，结构化为四个小节，适合工程/编排类 agent。 */
    public static final String DEFAULT_SUMMARY_PROMPT =
            "你是一个上下文提取助手。你即将达到输入 token 上限，需要从对话历史中提取最高质量/最相关的信息。\n"
            + "提取的上下文将覆盖下面的对话历史，因此请确保只保留最重要的信息。\n\n"
            + "请用以下结构组织摘要（每节有内容则填写，无则写 \"无\"）：\n\n"
            + "## SESSION INTENT\n用户的 primary goal 或请求是什么？\n\n"
            + "## SUMMARY\n最重要的上下文、决策、推理过程和被否决的方案。\n\n"
            + "## ARTIFACTS\n创建、修改或访问的文件/资源（含具体路径和变更）。\n\n"
            + "## NEXT STEPS\n为达成 session intent 还需完成的具体任务。\n\n"
            + "请仔细阅读下面的对话历史，只回复提取的上下文。\n\n"
            + "<messages>\n{messages}\n</messages>";

    private final int triggerMessages;
    private final int triggerTokens;
    private final int keepMessages;
    private final int keepTokens;
    private final String summaryPrompt;
    private final boolean flushBeforeCompact;
    private final boolean offloadBeforeCompact;
    private final TruncateArgsConfig truncateArgsConfig;
    private final HarnessChatModel model;

    private CompactionConfig(Builder b) {
        this.triggerMessages = b.triggerMessages;
        this.triggerTokens = b.triggerTokens;
        this.keepMessages = b.keepMessages;
        this.keepTokens = b.keepTokens;
        this.summaryPrompt = b.summaryPrompt;
        this.flushBeforeCompact = b.flushBeforeCompact;
        this.offloadBeforeCompact = b.offloadBeforeCompact;
        this.truncateArgsConfig = b.truncateArgsConfig;
        this.model = b.model;
    }

    public int getTriggerMessages() { return triggerMessages; }
    public int getTriggerTokens() { return triggerTokens; }
    public int getKeepMessages() { return keepMessages; }
    public int getKeepTokens() { return keepTokens; }
    public String getSummaryPrompt() { return summaryPrompt; }
    public boolean isFlushBeforeCompact() { return flushBeforeCompact; }
    public boolean isOffloadBeforeCompact() { return offloadBeforeCompact; }
    public TruncateArgsConfig getTruncateArgsConfig() { return truncateArgsConfig; }

    /** 压缩专用模型（可选），null 则用 agent 主模型。 */
    public HarnessChatModel getModel() { return model; }

    /** 是否启用压缩（至少一条触发线 > 0）。 */
    public boolean isEnabled() {
        return triggerMessages > 0 || triggerTokens > 0;
    }

    /**
     * 粗略估算 token 数（≈ 字符数 / 4）。
     * 与 agentscope-java 一样用简单估算，不依赖 tokenizer。
     */
    public static int estimateTokens(String text) {
        return text == null ? 0 : text.length() / 4;
    }

    public static Builder builder() { return new Builder(); }

    public static class Builder {
        private int triggerMessages = 50;
        private int triggerTokens = 80_000;
        private int keepMessages = 20;
        private int keepTokens = 0;
        private String summaryPrompt = DEFAULT_SUMMARY_PROMPT;
        private boolean flushBeforeCompact = true;
        private boolean offloadBeforeCompact = true;
        private TruncateArgsConfig truncateArgsConfig = null;
        private HarnessChatModel model = null;

        public Builder triggerMessages(int v) { this.triggerMessages = v; return this; }
        public Builder triggerTokens(int v) { this.triggerTokens = v; return this; }
        public Builder keepMessages(int v) { this.keepMessages = v; return this; }
        public Builder keepTokens(int v) { this.keepTokens = v; return this; }
        public Builder summaryPrompt(String v) { this.summaryPrompt = v; return this; }
        public Builder flushBeforeCompact(boolean v) { this.flushBeforeCompact = v; return this; }
        public Builder offloadBeforeCompact(boolean v) { this.offloadBeforeCompact = v; return this; }
        public Builder truncateArgs(TruncateArgsConfig v) { this.truncateArgsConfig = v; return this; }
        public Builder model(HarnessChatModel v) { this.model = v; return this; }
        public CompactionConfig build() { return new CompactionConfig(this); }
    }

    // =====================================================================
    // TruncateArgsConfig — 预压缩参数截断
    // =====================================================================

    /**
     * 预压缩参数截断配置，参考 agentscope-java TruncateArgsConfig。
     * <p>
     * 在 LLM 摘要之前，先做一个不走 LLM 的字符串截断：
     * write_file、edit_file 这类工具的入参体量大但后期没人看，
     * 截断后可以大幅降低触发摘要的频率，几乎零成本。
     */
    public static class TruncateArgsConfig {
        private final int triggerMessages;
        private final int keepMessages;
        private final int maxArgLength;
        private final String truncationText;

        private TruncateArgsConfig(TruncateArgsBuilder b) {
            this.triggerMessages = b.triggerMessages;
            this.keepMessages = b.keepMessages;
            this.maxArgLength = b.maxArgLength;
            this.truncationText = b.truncationText;
        }

        public int getTriggerMessages() { return triggerMessages; }
        public int getKeepMessages() { return keepMessages; }
        public int getMaxArgLength() { return maxArgLength; }
        public String getTruncationText() { return truncationText; }

        public static TruncateArgsBuilder builder() { return new TruncateArgsBuilder(); }

        public static class TruncateArgsBuilder {
            private int triggerMessages = 25;
            private int keepMessages = 20;
            private int maxArgLength = 2_000;
            private String truncationText = "...(参数已截断)";

            public TruncateArgsBuilder triggerMessages(int v) { this.triggerMessages = v; return this; }
            public TruncateArgsBuilder keepMessages(int v) { this.keepMessages = v; return this; }
            public TruncateArgsBuilder maxArgLength(int v) { this.maxArgLength = v; return this; }
            public TruncateArgsBuilder truncationText(String v) { this.truncationText = v; return this; }
            public TruncateArgsConfig build() { return new TruncateArgsConfig(this); }
        }
    }
}
