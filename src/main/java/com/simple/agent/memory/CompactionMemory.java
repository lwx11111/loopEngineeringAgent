package com.simple.agent.memory;

import com.simple.agent.SimpleChatModel;
import com.simple.agent.message.ContentBlock;
import com.simple.agent.message.Message;
import com.simple.agent.message.Role;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 带长期记忆的摘要压缩实现，参考 agentscope-java ConversationCompactor + CompactionMiddleware。
 * <p>
 * 与框架一致的关键设计：
 * <ul>
 *   <li>压缩只在 {@link #maybeCompress()} 中触发（推理前），不在 addMessage 中自动触发</li>
 *   <li>裁剪时保证不拆开 ASSISTANT(tool_calls) + TOOL(result) 消息对</li>
 *   <li>摘要消息用 USER 角色（不是 SYSTEM），避免多条 system 消息</li>
 *   <li>offload 保存原始消息到磁盘文件，摘要中引用文件路径</li>
 * </ul>
 * <p>
 * 两层记忆模型：
 * <ul>
 *   <li>短期记忆：对话上下文（messages），超限时压缩为摘要</li>
 *   <li>长期记忆：MEMORY.md + memory/*.md，压缩前 flush 重要信息</li>
 * </ul>
 * <p>
 * getMessages() 返回的内容：
 * <ol>
 *   <li>MEMORY.md 内容（作为 system 消息，自动注入）</li>
 *   <li>摘要消息（USER 角色，如果已压缩）</li>
 *   <li>最近的消息</li>
 * </ol>
 */
@Slf4j
public class CompactionMemory implements Memory {

    private final int maxMessages;
    private final int keepRecent;
    private final SimpleChatModel model;
    private final FileBasedLongTermMemory longTermMemory;
    private final boolean flushBeforeCompact;
    private final boolean offloadBeforeCompact;

    private final List<Message> messages = new CopyOnWriteArrayList<>();
    private final AtomicReference<Message> summaryMessage = new AtomicReference<>();

    /**
     * @param model               用于生成摘要和 flush 的 LLM
     * @param maxMessages         触发压缩的消息阈值
     * @param keepRecent          压缩后保留最近多少条消息
     * @param longTermMemory      长期记忆管理器
     * @param flushBeforeCompact  压缩前是否 flush 重要信息到每日账本
     * @param offloadBeforeCompact 压缩前是否保存原始消息到文件
     */
    public CompactionMemory(SimpleChatModel model, int maxMessages, int keepRecent,
                            FileBasedLongTermMemory longTermMemory,
                            boolean flushBeforeCompact, boolean offloadBeforeCompact) {
        if (model == null) throw new IllegalArgumentException("model 不能为空");
        if (maxMessages < keepRecent + 2)
            throw new IllegalArgumentException("maxMessages 必须 >= keepRecent + 2");
        this.model = model;
        this.maxMessages = maxMessages;
        this.keepRecent = keepRecent;
        this.longTermMemory = longTermMemory;
        this.flushBeforeCompact = flushBeforeCompact;
        this.offloadBeforeCompact = offloadBeforeCompact;
    }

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
        String memoryMd = longTermMemory.readMemoryMd();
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
    }

    @Override
    public int size() {
        return messages.size() + (summaryMessage.get() != null ? 1 : 0);
    }

    /**
     * 获取当前摘要内容
     */
    public String getSummary() {
        Message sm = summaryMessage.get();
        return sm != null ? sm.getText() : "";
    }

    /**
     * 推理前调用：如果消息数超过阈值，执行压缩。
     * <p>
     * 参考框架 CompactionMiddleware.onReasoning()，只在推理前触发压缩，
     * 此时上一轮的 tool call + tool result 配对完整，可以安全压缩。
     */
    public void maybeCompress() {
        if (messages.size() > maxMessages) {
            compact();
        }
    }

    /**
     * 压缩流程，参考 ConversationCompactor.compactIfNeeded()
     * <p>
     * 算法：
     * 1. 确定裁剪点（保证不拆开 ASSISTANT(tool_calls) + TOOL(result) 对）
     * 2. flushBeforeCompact → 提取重要信息到每日账本
     * 3. offloadBeforeCompact → 保存原始消息到磁盘文件
     * 4. 生成摘要，替换 prefix
     * 5. 重建消息列表：[summaryMsg] + preservedTail
     */
    private void compact() {
        // Step 1: 确定安全的裁剪点
        int rawCutoff = messages.size() - keepRecent;
        int safeCutoff = findSafeCutoffPoint(messages, rawCutoff);

        if (safeCutoff <= 0) {
            log.info("[CompactionMemory] 安全裁剪点为0，跳过压缩");
            return;
        }

        List<Message> prefix = new ArrayList<>(messages.subList(0, safeCutoff));
        List<Message> tail = new ArrayList<>(messages.subList(safeCutoff, messages.size()));

        log.info("[CompactionMemory] 触发压缩: 总消息数={}, cutoff={}, prefix={}条, tail={}条, flush={}, offload={}",
                messages.size(), safeCutoff, prefix.size(), tail.size(), flushBeforeCompact, offloadBeforeCompact);

        // Step 2: flushBeforeCompact — 提取重要信息到每日账本
        if (flushBeforeCompact) {
            flushMemories(prefix);
        }

        // Step 3: offloadBeforeCompact — 保存原始消息到磁盘
        String offloadPath = null;
        if (offloadBeforeCompact) {
            offloadPath = offloadMessages(prefix);
        }

        // Step 4: 生成摘要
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
     * 找到安全的裁剪点，保证不拆开 ASSISTANT(tool_calls) + TOOL(result) 消息对。
     * <p>
     * 参考 ConversationCompactor.findSafeCutoffPoint()：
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
            // 没有找到 ID，跳过所有连续的 TOOL 消息
            return idx;
        }

        // 向前查找对应的 ASSISTANT(tool_calls) 消息
        for (int i = cutoffIndex - 1; i >= 0; i--) {
            Message msg = messages.get(i);
            if (msg.getRole() == Role.ASSISTANT && msg.hasToolCalls()) {
                for (ContentBlock.ToolUseContent tu : msg.getToolCalls()) {
                    if (toolCallIds.contains(tu.getId())) {
                        // 将裁剪点移到该 ASSISTANT 消息之前
                        return i;
                    }
                }
            }
        }

        // 没找到对应的 ASSISTANT 消息，跳过所有连续 TOOL 消息
        return idx;
    }

    /**
     * 提取重要信息到每日账本，参考 MemoryFlushManager.flushMemories()
     */
    private void flushMemories(List<Message> messagesToFlush) {
        String conversationText = serializeMessages(messagesToFlush);
        if (conversationText.isBlank()) return;

        String existingMemory = longTermMemory.readMemoryMd();
        String existingDaily = longTermMemory.readDailyMemory(LocalDate.now());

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
            SimpleChatModel.ChatResult result = model.chat(List.of(
                    Message.system(systemPrompt),
                    Message.user(userPrompt.toString())
            ), null);

            if (result.text != null && !result.text.trim().isEmpty()
                    && !result.text.trim().equals("NO_REPLY")) {
                String entry = String.format("\n## Memory Flush — %s\n%s\n",
                        java.time.Instant.now().toString(), result.text.trim());
                longTermMemory.appendTodayDailyMemory(entry);
                log.info("[CompactionMemory] Flush 完成, 写入每日账本, 长度={}", result.text.length());
            } else {
                log.info("[CompactionMemory] Flush 无新记忆需要提取");
            }
        } catch (Exception e) {
            log.error("[CompactionMemory] Flush 失败: {}", e.getMessage());
        }
    }

    /**
     * 保存原始消息到磁盘文件，参考 MemoryFlushManager.offloadMessages()
     * <p>
     * 返回 offload 文件路径，用于在摘要消息中引用。
     */
    private String offloadMessages(List<Message> messagesToOffload) {
        try {
            String today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE);
            String offloadDir = longTermMemory.getBaseDir() + "/offload";
            java.nio.file.Path offloadDirPath = java.nio.file.Paths.get(offloadDir);
            java.nio.file.Files.createDirectories(offloadDirPath);

            String fileName = "conversation_" + today + "_" + System.currentTimeMillis() + ".md";
            java.nio.file.Path offloadFile = offloadDirPath.resolve(fileName);

            StringBuilder sb = new StringBuilder();
            sb.append("# Conversation Offload — ").append(java.time.Instant.now()).append("\n\n");
            sb.append(serializeMessages(messagesToOffload));

            java.nio.file.Files.writeString(offloadFile, sb.toString());

            String relativePath = "offload/" + fileName;
            log.info("[CompactionMemory] Offload 完成, 保存原始消息 {} 条到 {}", messagesToOffload.size(), relativePath);
            return relativePath;
        } catch (Exception e) {
            log.error("[CompactionMemory] Offload 失败: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 生成对话摘要
     */
    private String generateSummary(List<Message> messagesToSummarize) {
        String conversationText = serializeMessages(messagesToSummarize);

        String prompt = "请将以下对话总结为简洁的摘要，保留关键信息（用户意图、已完成的操作、重要结论、个人信息）。"
                + "用中文回复，不超过 300 字。\n\n" + conversationText;

        try {
            SimpleChatModel.ChatResult result = model.chat(List.of(Message.user(prompt)), null);
            return result.text;
        } catch (Exception e) {
            log.error("[CompactionMemory] 生成摘要失败: {}", e.getMessage());
            return null;
        }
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
