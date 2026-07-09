package com.harness.agent.memory;

import com.harness.agent.HarnessChatModel;
import com.harness.agent.message.ContentBlock;
import com.harness.agent.message.Message;
import com.harness.agent.message.Role;
import com.harness.agent.workspace.WorkspaceManager;
import lombok.extern.slf4j.Slf4j;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 带长期记忆的摘要压缩实现，对标 agentscope-java 的 CompactionMemory / CompactionMiddleware。
 * <p>
 * <b>两条触发线</b>（任一满足即触发，参考 {@link CompactionConfig}）：
 * <ul>
 *   <li>{@code triggerMessages} — 消息条数</li>
 *   <li>{@code triggerTokens} — token 估算（字符数 / 4）</li>
 * </ul>
 * <p>
 * <b>压缩前可选三步预处理</b>：
 * <ol>
 *   <li>{@code truncateArgs} — 不走 LLM 的字符串截断，截短大工具入参（参考 TruncateArgsConfig）</li>
 *   <li>{@code flushBeforeCompact} — LLM 提取重要事实到每日账本 memory/YYYY-MM-DD.md</li>
 *   <li>{@code offloadBeforeCompact} — 把原始消息全文写到 offload/ 目录，摘要中只引用路径</li>
 * </ol>
 * <p>
 * <b>关键约束</b>：
 * <ul>
 *   <li>压缩只在 {@link #maybeCompress()}（推理前）触发，与框架 CompactionMiddleware.onReasoning() 一致</li>
 *   <li>裁剪时保证不拆开 ASSISTANT(tool_calls) + TOOL(result) 消息对</li>
 *   <li>摘要消息用 USER 角色（不是 SYSTEM），避免多条 system 消息</li>
 *   <li>offload 文件可被 read_file 读取，agent 想看全文自己读</li>
 * </ul>
 * <p>
 * <b>两层记忆模型</b>：
 * <ul>
 *   <li>短期记忆：对话上下文（messages），超限时压缩为摘要</li>
 *   <li>长期记忆：MEMORY.md + memory/*.md，压缩前 flush 重要信息</li>
 * </ul>
 * <p>
 * getMessages() 返回内容顺序：
 * <ol>
 *   <li>MEMORY.md 内容（作为 system 消息，自动注入）</li>
 *   <li>摘要消息（USER 角色，如果已压缩）</li>
 *   <li>最近的消息</li>
 * </ol>
 * <p>
 * <b>四种触发场景</b>（对标 agentscope-java 的 4 个 compaction strategy）：
 * <ol>
 *   <li>{@link #maybeCompress()} — 推理前常规触发（消息数/token 阈值）</li>
 *   <li>{@link #forceCompress()} — 上下文溢出兜底，被 ReActAgent 在 context_length_exceeded 时调用</li>
 *   <li>{@link #evictToolResult(Message, ToolResultEvictionConfig)} — 单条工具结果太大，卸载到 offload</li>
 *   <li>预压缩参数截断（{@link #truncateArgs(List, CompactionConfig.TruncateArgsConfig)}）</li>
 * </ol>
 */
@Slf4j
public class CompactionMemory implements Memory {

    private final CompactionConfig config;
    private final HarnessChatModel agentModel;
    private final WorkspaceManager workspace;
    private final ToolResultEvictionConfig evictionConfig;

    private final List<Message> messages = new CopyOnWriteArrayList<>();
    private final AtomicReference<Message> summaryMessage = new AtomicReference<>();

    /** forceCompress 一次性触发标志：>0 表示强制触发一次 */
    private volatile int forceTriggerCount = 0;

    // ==================== 构造器 ====================

    /**
     * 完整构造器：传入完整配置。
     *
     * @param agentModel      agent 主模型（用于摘要和 flush；config.model 不为空时优先用 config.model）
     * @param config          压缩配置
     * @param workspace       工作区
     * @param evictionConfig  工具结果卸载配置（可空，null=不卸载）
     */
    public CompactionMemory(HarnessChatModel agentModel, CompactionConfig config,
                            WorkspaceManager workspace, ToolResultEvictionConfig evictionConfig) {
        if (agentModel == null) throw new IllegalArgumentException("agentModel 不能为空");
        if (config == null) throw new IllegalArgumentException("config 不能为空");
        if (workspace == null) throw new IllegalArgumentException("workspace 不能为空");
        this.agentModel = agentModel;
        this.config = config;
        this.workspace = workspace;
        this.evictionConfig = evictionConfig;
    }

    /**
     * 便捷构造器：用默认配置 + 默认卸载策略。
     */
    public CompactionMemory(HarnessChatModel agentModel, WorkspaceManager workspace) {
        this(agentModel, CompactionConfig.builder().build(), workspace, ToolResultEvictionConfig.defaults());
    }

    /**
     * 兼容旧构造器：旧 API (maxMessages, keepRecent, flushBeforeCompact, offloadBeforeCompact) 转换为新 config。
     * <p>
     * 仅用于过渡，新代码请直接使用 {@link CompactionConfig}。
     */
    public CompactionMemory(HarnessChatModel model, int maxMessages, int keepRecent,
                            WorkspaceManager workspace,
                            boolean flushBeforeCompact, boolean offloadBeforeCompact) {
        this(model,
                CompactionConfig.builder()
                        .triggerMessages(maxMessages)
                        .triggerTokens(0)
                        .keepMessages(keepRecent)
                        .flushBeforeCompact(flushBeforeCompact)
                        .offloadBeforeCompact(offloadBeforeCompact)
                        .build(),
                workspace,
                ToolResultEvictionConfig.defaults());
    }

    // ==================== Memory 接口实现 ====================

    @Override
    public void addMessage(Message message) {
        if (message != null) {
            messages.add(message);
        }
    }

    @Override
    public List<Message> getMessages() {
        List<Message> result = new ArrayList<>();

        // 1. 注入 MEMORY.md 内容（参考 WorkspaceContextMiddleware）
        String memoryMd = workspace.readMemoryMd();
        if (!memoryMd.isEmpty()) {
            result.add(Message.system("## 长期记忆 (MEMORY.md)\n" + memoryMd
                    + "\n\n(如需查找更多信息，请使用 memory_search 工具)"));
        }

        // 2. 摘要消息（USER 角色，参考 ConversationCompactor.buildSummaryMessage）
        Message sm = summaryMessage.get();
        if (sm != null) {
            result.add(sm);
        }

        // 3. 最近的消息
        result.addAll(messages);
        return result;
    }

    @Override
    public void deleteMessage(int index) {
        if (index >= 0 && index < messages.size()) {
            messages.remove(index);
        }
    }

    @Override
    public void clear() {
        messages.clear();
        summaryMessage.set(null);
        forceTriggerCount = 0;
    }

    /**
     * 从持久化状态恢复记忆内容。
     * <p>
     * 用于 AgentState 反序列化后重建 Memory 实例。
     */
    public void restoreFrom(List<Message> savedMessages, String savedSummary) {
        clear();
        if (savedMessages != null) {
            messages.addAll(savedMessages);
        }
        if (savedSummary != null && !savedSummary.isEmpty()) {
            summaryMessage.set(Message.user(savedSummary));
        }
    }

    /**
     * 导出当前消息列表（用于持久化）。
     */
    public List<Message> exportMessages() {
        return new ArrayList<>(messages);
    }

    @Override
    public int size() {
        return messages.size() + (summaryMessage.get() != null ? 1 : 0);
    }

    // ==================== 公共 API ====================

    /** 获取当前摘要内容 */
    public String getSummary() {
        Message sm = summaryMessage.get();
        return sm != null ? sm.getText() : "";
    }

    /** 获取配置（不可变） */
    public CompactionConfig getConfig() { return config; }

    /**
     * 推理前调用：如果触发条件满足，执行压缩。
     * <p>
     * 对标 agentscope-java CompactionMiddleware.onReasoning()：
     * <ul>
     *   <li>只在推理前触发，此时上一轮的 tool_call + tool_result 配对完整，可以安全压缩</li>
     *   <li>两条触发线：triggerMessages / triggerTokens，任一满足即触发</li>
     *   <li>forceCompress() 会强制触发一次（用于溢出兜底）</li>
     * </ul>
     */
    public void maybeCompress() {
        if (!config.isEnabled() && forceTriggerCount <= 0) {
            return;
        }

        // 强制触发：消耗一次配额后走 compact()
        if (forceTriggerCount > 0) {
            log.info("[CompactionMemory] forceCompress 触发，立即执行一次压缩（messages={}）", messages.size());
            forceTriggerCount--;
            compact();
            return;
        }

        boolean msgTrigger = config.getTriggerMessages() > 0
                && messages.size() > config.getTriggerMessages();
        boolean tokenTrigger = false;
        if (config.getTriggerTokens() > 0) {
            int est = CompactionConfig.estimateTokens(serializeMessages(messages));
            tokenTrigger = est > config.getTriggerTokens();
        }

        if (msgTrigger || tokenTrigger) {
            log.info("[CompactionMemory] 触发压缩: msgTrigger={} (size={}, threshold={}), tokenTrigger={} (est={})",
                    msgTrigger, messages.size(), config.getTriggerMessages(),
                    tokenTrigger, tokenTrigger ? "over" : "below");
            compact();
        }
    }

    /**
     * 强制压缩一次（用于溢出兜底）。
     * <p>
     * 对标 agentscope-java 的 recoverFromOverflow：当 LLM 返回 context_length_exceeded 时，
     * agent 调用此方法立即压缩上下文，然后重试推理。
     * <p>
     * 实现方式：设置一次性触发标志，下一次 {@link #maybeCompress()} 会无视阈值立即压缩。
     */
    public void forceCompress() {
        if (messages.size() <= 1) {
            log.warn("[CompactionMemory] forceCompress: 消息数过少 ({}), 跳过", messages.size());
            return;
        }
        forceTriggerCount = 1;
        compact();
        forceTriggerCount = 0;
    }

    /**
     * 卸载单个工具结果：把大结果全文写入 offload，上下文中只保留首尾预览 + 文件路径。
     * <p>
     * 对标 agentscope-java ToolResultEvictionMiddleware：
     * <ul>
     *   <li>仅在结果长度 &gt; maxChars 且工具未被排除时触发</li>
     *   <li>用首尾各 previewChars 字符 + offload 路径替换上下文中的结果</li>
     *   <li>原结果不丢，agent 可通过 read_file 重新读取</li>
     * </ul>
     *
     * @param toolMessage 单条 TOOL 角色消息
     * @return true 表示已卸载并替换；false 表示未触发
     */
    public boolean evictToolResult(Message toolMessage, ToolResultEvictionConfig cfg) {
        if (cfg == null) return false;
        ContentBlock.ToolResultContent tr = toolMessage.getToolResult();
        if (tr == null) return false;
        if (cfg.isExcluded(tr.getToolName())) return false;

        String result = tr.getResult();
        if (result == null || result.length() <= cfg.getMaxChars()) {
            return false;
        }

        // 写入 offload
        String offloadPath = workspace.offloadToolResult(tr.getToolName(), result);
        if (offloadPath == null) {
            log.warn("[CompactionMemory] 工具结果 offload 失败: tool={}", tr.getToolName());
            return false;
        }

        // 替换为预览 + 路径
        int preview = cfg.getPreviewChars();
        String head = result.substring(0, Math.min(preview, result.length()));
        String tail = result.length() > preview * 2
                ? result.substring(result.length() - preview) : "";
        String replacement = "[结果过大，已卸载到 " + offloadPath + "]\n"
                + "--- 预览（首 " + preview + " 字符）---\n" + head + "\n"
                + (tail.isEmpty() ? "" : "--- 预览（尾 " + preview + " 字符）---\n" + tail + "\n")
                + "如需查看完整结果，请读取 " + offloadPath;

        Message newMsg = Message.toolResult(tr.getToolCallId(), tr.getToolName(), replacement);
        int idx = messages.indexOf(toolMessage);
        if (idx >= 0) {
            messages.set(idx, newMsg);
            log.info("[CompactionMemory] 工具结果卸载: tool={}, origLen={}, newLen={}, path={}",
                    tr.getToolName(), result.length(), replacement.length(), offloadPath);
            return true;
        }
        return false;
    }

    /**
     * 扫描所有 TOOL 消息，卸载过大的工具结果。
     * <p>
     * 适合在 agent 工具执行后批量调用，等价于 ToolResultEvictionMiddleware 的一次遍历。
     *
     * @return 实际卸载的结果条数
     */
    public int evictOversizedToolResults(ToolResultEvictionConfig cfg) {
        if (cfg == null) return 0;
        int count = 0;
        // 复制一份避免遍历时修改
        for (Message msg : new ArrayList<>(messages)) {
            if (msg.getRole() == Role.TOOL && evictToolResult(msg, cfg)) {
                count++;
            }
        }
        return count;
    }

    // ==================== 压缩主流程 ====================

    /**
     * 压缩流程，对标 agentscope-java ConversationCompactor.compactIfNeeded()。
     * <p>
     * 算法：
     * <ol>
     *   <li>truncateArgs 预处理：截断 prefix 中大工具入参（不走 LLM）</li>
     *   <li>确定裁剪点（保证不拆开 ASSISTANT(tool_calls) + TOOL(result) 对）</li>
     *   <li>flushBeforeCompact → 提取重要信息到每日账本</li>
     *   <li>offloadBeforeCompact → 保存原始消息到磁盘</li>
     *   <li>生成摘要，替换 prefix</li>
     *   <li>重建消息列表：[summaryMsg] + preservedTail</li>
     * </ol>
     */
    private void compact() {
        // Step 0: truncateArgs 预处理（不走 LLM，先降低 prefix 体积）
        if (config.getTruncateArgsConfig() != null) {
            int truncated = truncateArgs(messages, config.getTruncateArgsConfig());
            if (truncated > 0) {
                log.info("[CompactionMemory] truncateArgs 预处理: 截断了 {} 条消息的工具入参", truncated);
            }
        }

        // Step 1: 确定安全的裁剪点
        int keepRecent = resolveKeepCount();
        int rawCutoff = messages.size() - keepRecent;
        int safeCutoff = findSafeCutoffPoint(messages, rawCutoff);

        if (safeCutoff <= 0) {
            log.info("[CompactionMemory] 安全裁剪点为0，跳过压缩");
            return;
        }

        List<Message> prefix = new ArrayList<>(messages.subList(0, safeCutoff));
        List<Message> tail = new ArrayList<>(messages.subList(safeCutoff, messages.size()));

        log.info("[CompactionMemory] 压缩: 总消息数={}, cutoff={}, prefix={}条, tail={}条, flush={}, offload={}",
                messages.size(), safeCutoff, prefix.size(), tail.size(),
                config.isFlushBeforeCompact(), config.isOffloadBeforeCompact());

        // Step 2: flushBeforeCompact — 提取重要信息到每日账本
        if (config.isFlushBeforeCompact()) {
            flushMemories(prefix);
        }

        // Step 3: offloadBeforeCompact — 保存原始消息到磁盘
        String offloadPath = null;
        if (config.isOffloadBeforeCompact()) {
            offloadPath = offloadMessages(prefix);
        }

        // Step 4: 生成摘要（使用 config.summaryPrompt）
        String newSummaryText = generateSummary(prefix);
        if (newSummaryText == null || newSummaryText.isEmpty()) {
            log.warn("[CompactionMemory] 生成摘要失败，跳过压缩");
            return;
        }

        // Step 5: 重建 — [summaryMsg] + preservedTail
        // 摘要消息用 USER 角色（参考 ConversationCompactor.buildSummaryMessage）
        String summaryContent;
        if (offloadPath != null) {
            summaryContent = "你正在一个已被压缩的对话中。\n\n"
                    + "完整的对话历史已保存到 " + offloadPath + "，如需查看详情可以读取该文件。\n\n"
                    + "以下是压缩后的摘要：\n\n<summary>\n" + newSummaryText + "\n</summary>";
        } else {
            String existingSummary = getSummary();
            summaryContent = existingSummary.isEmpty()
                    ? "以下是之前对话的摘要：\n\n" + newSummaryText
                    : existingSummary + "\n\n" + newSummaryText;
        }

        Message newSummaryMsg = Message.user(summaryContent);
        summaryMessage.set(newSummaryMsg);

        // 替换消息列表
        messages.clear();
        messages.addAll(tail);

        log.info("[CompactionMemory] 压缩完成: {} 条消息 → 1 条摘要 + {} 条尾部 = {} 条总计",
                prefix.size(), tail.size(), tail.size() + 1);
    }

    /**
     * 解析实际保留消息数：keepTokens 非 0 时按 token 预算从尾部往前算，覆盖 keepMessages。
     */
    private int resolveKeepCount() {
        if (config.getKeepTokens() <= 0) {
            return config.getKeepMessages();
        }
        // 按 token 预算从尾部往前累加
        int budget = config.getKeepTokens();
        int keep = 0;
        for (int i = messages.size() - 1; i >= 0; i--) {
            int t = CompactionConfig.estimateTokens(serializeMessages(List.of(messages.get(i))));
            if (budget - t < 0 && keep > 0) break;
            budget -= t;
            keep++;
            // 跳过开头的 TOOL 消息（必须和 ASSISTANT 配对）
            if (i > 0 && messages.get(i).getRole() == Role.TOOL) {
                continue;
            }
        }
        return Math.max(keep, 1);
    }

    /**
     * 找到安全的裁剪点，保证不拆开 ASSISTANT(tool_calls) + TOOL(result) 消息对。
     * <p>
     * 对标 ConversationCompactor.findSafeCutoffPoint()：
     * 如果裁剪点落在 TOOL 消息上，向前查找对应的 ASSISTANT(tool_calls) 消息，
     * 将裁剪点移到该 ASSISTANT 消息之前（即把整组 tool_calls + tool_result 保留在 tail 中）。
     */
    private int findSafeCutoffPoint(List<Message> messages, int cutoffIndex) {
        if (cutoffIndex <= 0 || cutoffIndex >= messages.size()) {
            return cutoffIndex;
        }

        Message atCutoff = messages.get(cutoffIndex);
        if (atCutoff.getRole() != Role.TOOL) {
            return cutoffIndex;
        }

        // 收集从 cutoff 开始连续的 TOOL 消息中的 tool_call_id
        List<String> toolCallIds = new ArrayList<>();
        int idx = cutoffIndex;
        while (idx < messages.size() && messages.get(idx).getRole() == Role.TOOL) {
            ContentBlock.ToolResultContent tr = messages.get(idx).getToolResult();
            if (tr != null && tr.getToolCallId() != null) {
                toolCallIds.add(tr.getToolCallId());
            }
            idx++;
        }

        if (toolCallIds.isEmpty()) {
            return idx;
        }

        // 向前查找对应的 ASSISTANT(tool_calls) 消息
        for (int i = cutoffIndex - 1; i >= 0; i--) {
            Message msg = messages.get(i);
            if (msg.getRole() == Role.ASSISTANT && msg.hasToolCalls()) {
                for (ContentBlock.ToolUseContent tu : msg.getToolCalls()) {
                    if (toolCallIds.contains(tu.getId())) {
                        return i;
                    }
                }
            }
        }

        return idx;
    }

    /**
     * 预压缩参数截断：把 prefix 中的 ToolUseContent.input 字符串值截短到 maxArgLength。
     * <p>
     * 对标 agentscope-java TruncateArgsConfig：不走 LLM 的纯字符串截断，
     * write_file/edit_file 这类工具入参体量大但后期没人看，截断后降低触发摘要的频率。
     * <p>
     * 只截 prefix（即将被摘要的部分），tail 不动以保证推理上下文完整。
     */
    private int truncateArgs(List<Message> allMessages, CompactionConfig.TruncateArgsConfig cfg) {
        int trigger = cfg.getTriggerMessages();
        if (trigger <= 0 || allMessages.size() <= trigger) return 0;

        int keep = cfg.getKeepMessages();
        int cutoff = allMessages.size() - keep;
        int maxLen = cfg.getMaxArgLength();
        String marker = cfg.getTruncationText();
        int count = 0;

        for (int i = 0; i < cutoff && i < allMessages.size(); i++) {
            Message msg = allMessages.get(i);
            if (!msg.hasToolCalls()) continue;

            List<ContentBlock.ToolUseContent> oldCalls = msg.getToolCalls();
            boolean changed = false;
            List<ContentBlock.ToolUseContent> newCalls = new ArrayList<>();
            for (ContentBlock.ToolUseContent tu : oldCalls) {
                Map<String, Object> input = tu.getInput();
                Map<String, Object> newInput = new HashMap<>();
                boolean inputChanged = false;
                for (Map.Entry<String, Object> e : input.entrySet()) {
                    Object v = e.getValue();
                    if (v instanceof String s && s.length() > maxLen) {
                        newInput.put(e.getKey(), s.substring(0, maxLen) + marker);
                        inputChanged = true;
                    } else {
                        newInput.put(e.getKey(), v);
                    }
                }
                if (inputChanged) {
                    newCalls.add(new ContentBlock.ToolUseContent(tu.getId(), tu.getName(), newInput));
                    changed = true;
                } else {
                    newCalls.add(tu);
                }
            }

            if (changed) {
                // 用 set 替换原消息（CopyOnWriteArrayList 支持 set）
                Message newMsg = Message.assistant(msg.getText(), newCalls);
                allMessages.set(i, newMsg);
                count++;
            }
        }
        return count;
    }

    /**
     * 提取重要信息到每日账本，对标 agentscope-java MemoryFlushManager.flushMemories()。
     */
    private void flushMemories(List<Message> messagesToFlush) {
        String conversationText = serializeMessages(messagesToFlush);
        if (conversationText.isBlank()) return;

        String existingMemory = workspace.readMemoryMd();
        String existingDaily = workspace.readDailyMemory(LocalDate.now());

        StringBuilder userPrompt = new StringBuilder();
        if (!existingMemory.isBlank()) {
            userPrompt.append("MEMORY.md (只读，不要重复其中的内容):\n")
                    .append(existingMemory).append("\n\n");
        }
        if (!existingDaily.isBlank()) {
            userPrompt.append("今日账本已有内容 (不要重复):\n")
                    .append(existingDaily).append("\n\n");
        }
        userPrompt.append("从以下对话中提取 NEW 记忆 (跳过已有内容):\n\n")
                .append(conversationText);

        String systemPrompt = "你是一个记忆提取助手。从对话中提取重要事实、决策、偏好和上下文信息。\n"
                + "只输出提取的记忆，用 markdown 列表格式。每条简洁、独立。\n"
                + "如果没有值得记住的内容，回复: NO_REPLY\n"
                + "重要：你写入的是每日账本 (memory/YYYY-MM-DD.md)，不是 MEMORY.md。\n"
                + "不要重复 MEMORY.md 或今日账本中已有的内容。";

        try {
            HarnessChatModel.ChatResult result = activeModel().chat(List.of(
                    Message.system(systemPrompt),
                    Message.user(userPrompt.toString())
            ), null);

            if (result.text != null && !result.text.trim().isEmpty()
                    && !result.text.trim().equals("NO_REPLY")) {
                String entry = String.format("\n## Memory Flush — %s\n%s\n",
                        Instant.now().toString(), result.text.trim());
                workspace.appendTodayDailyMemory(entry);
                log.info("[CompactionMemory] Flush 完成, 写入每日账本, 长度={}", result.text.length());
            } else {
                log.info("[CompactionMemory] Flush 无新记忆需要提取");
            }
        } catch (Exception e) {
            log.error("[CompactionMemory] Flush 失败: {}", e.getMessage());
        }
    }

    /**
     * 保存原始消息到磁盘文件，对标 MemoryFlushManager.offloadMessages()。
     */
    private String offloadMessages(List<Message> messagesToOffload) {
        try {
            String conversationText = serializeMessages(messagesToOffload);
            StringBuilder sb = new StringBuilder();
            sb.append("# Conversation Offload — ").append(Instant.now()).append("\n\n");
            sb.append(conversationText);
            return workspace.offloadMessages(sb.toString());
        } catch (Exception e) {
            log.error("[CompactionMemory] Offload 失败: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 生成对话摘要，使用 config.summaryPrompt。
     */
    private String generateSummary(List<Message> messagesToSummarize) {
        String conversationText = serializeMessages(messagesToSummarize);
        String prompt = config.getSummaryPrompt().replace("{messages}", conversationText);

        try {
            HarnessChatModel.ChatResult result = activeModel().chat(
                    List.of(Message.user(prompt)), null);
            return result.text;
        } catch (Exception e) {
            log.error("[CompactionMemory] 生成摘要失败: {}", e.getMessage());
            return null;
        }
    }

    /** 优先用 config 中的 model（压缩专用模型），否则用 agent 主模型。 */
    private HarnessChatModel activeModel() {
        return config.getModel() != null ? config.getModel() : agentModel;
    }

    /**
     * 序列化消息为文本
     */
    private String serializeMessages(List<Message> msgs) {
        StringBuilder sb = new StringBuilder();
        for (Message m : msgs) {
            sb.append("[").append(m.getRole()).append("]: ").append(m.getText());
            if (m.hasToolCalls()) {
                sb.append(" [工具调用: ")
                        .append(m.getToolCalls().stream()
                                .map(ContentBlock.ToolUseContent::getName)
                                .reduce((a, b) -> a + ", " + b)
                                .orElse(""))
                        .append("]");
            }
            sb.append("\n");
        }
        return sb.toString();
    }
}
