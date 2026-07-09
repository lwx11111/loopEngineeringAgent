package com.harness.agent.memory;

import com.harness.agent.HarnessChatModel;
import com.harness.agent.message.Message;
import com.harness.agent.message.Role;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 摘要压缩记忆实现，参考 agentscope 框架 AgentState.summary 的设计思路。
 * <p>
 * 当消息数量超过阈值时，自动将早期对话总结为一条摘要消息（role=system），
 * 只保留摘要 + 最近 N 条消息。这样既控制了 token 数量，又保留了长期上下文。
 * <p>
 * 工作流程：
 * 1. 消息数 > maxMessages 时触发压缩
 * 2. 取前 keepRecent 条之外的消息，调 LLM 生成摘要
 * 3. 用摘要消息替换早期消息
 * 4. 摘要 + 最近 keepRecent 条消息 = 新的上下文
 * <p>
 * 示例：maxMessages=20, keepRecent=10
 * - 消息 1-20 → 摘要消息(1-10) + 消息 11-20
 * - 消息 1-30 → 摘要消息(1-20) + 消息 21-30
 */
@Slf4j
public class SummaryMemory implements Memory {

    private final int maxMessages;
    private final int keepRecent;
    private final HarnessChatModel model;
    private final List<Message> messages = new CopyOnWriteArrayList<>();
    private final AtomicReference<String> summary = new AtomicReference<>("");

    /**
     * @param model        用于生成摘要的 LLM
     * @param maxMessages  触发压缩的消息阈值
     * @param keepRecent   压缩后保留最近多少条消息
     */
    public SummaryMemory(HarnessChatModel model, int maxMessages, int keepRecent) {
        if (model == null) throw new IllegalArgumentException("model 不能为空");
        if (maxMessages < keepRecent + 2) throw new IllegalArgumentException("maxMessages 必须 >= keepRecent + 2");
        this.model = model;
        this.maxMessages = maxMessages;
        this.keepRecent = keepRecent;
    }

    @Override
    public void addMessage(Message message) {
        if (message != null) {
            messages.add(message);
            if (messages.size() > maxMessages) {
                compress();
            }
        }
    }

    @Override
    public List<Message> getMessages() {
        List<Message> result = new ArrayList<>();

        // 如果有摘要，加到最前面（在 system 之后）
        String currentSummary = summary.get();
        if (!currentSummary.isEmpty()) {
            result.add(Message.system("以下是之前对话的摘要：\n" + currentSummary));
        }

        result.addAll(messages);
        return result;
    }

    @Override
    public void deleteMessage(int index) {
        // 摘要消息不计入 index
        if (index >= 0 && index < messages.size()) {
            messages.remove(index);
        }
    }

    @Override
    public void clear() {
        messages.clear();
        summary.set("");
    }

    /**
     * 从持久化状态恢复消息。
     */
    public void restoreFrom(List<Message> savedMessages, String savedSummary) {
        messages.clear();
        if (savedMessages != null) {
            messages.addAll(savedMessages);
        }
        summary.set(savedSummary != null ? savedSummary : "");
    }

    /** 导出当前消息列表（用于持久化）。 */
    public List<Message> exportMessages() {
        return new ArrayList<>(messages);
    }

    /** 获取当前摘要内容。 */
    public String getSummary() {
        return summary.get();
    }

    @Override
    public int size() {
        return messages.size() + (summary.get().isEmpty() ? 0 : 1);
    }

    /**
     * 压缩早期消息为摘要
     */
    private void compress() {
        int toCompress = messages.size() - keepRecent;
        if (toCompress <= 0) return;

        log.info("[SummaryMemory] 触发压缩: 总消息数={}, 压缩前{}条, 保留最近{}条",
                messages.size(), toCompress, keepRecent);

        // 取需要压缩的消息
        List<Message> toSummarize = new ArrayList<>();
        for (int i = 0; i < toCompress; i++) {
            Message m = messages.get(i);
            if (m.getRole() != Role.SYSTEM) {  // 跳过 system 消息
                toSummarize.add(m);
            }
        }

        if (toSummarize.isEmpty()) {
            // 全是 system 消息，无需压缩
            return;
        }

        // 调 LLM 生成摘要
        String newSummary = generateSummary(toSummarize);
        if (newSummary != null && !newSummary.isEmpty()) {
            String oldSummary = summary.get();
            String combined = oldSummary.isEmpty()
                    ? newSummary
                    : oldSummary + "\n\n" + newSummary;
            summary.set(combined);

            // 删除已压缩的消息（保留 system 消息和最近 keepRecent 条）
            int removed = 0;
            for (int i = 0; i < messages.size() && removed < toCompress; ) {
                if (messages.get(i).getRole() == Role.SYSTEM) {
                    i++;
                    continue;
                }
                messages.remove(i);
                removed++;
            }

            log.info("[SummaryMemory] 压缩完成: 摘要长度={}, 剩余消息数={}",
                    newSummary.length(), messages.size());
        }
    }

    /**
     * 调 LLM 生成对话摘要
     */
    private String generateSummary(List<Message> messagesToSummarize) {
        StringBuilder conversationText = new StringBuilder();
        for (Message m : messagesToSummarize) {
            conversationText.append(m.getRole()).append(": ").append(m.getText());
            if (m.hasToolCalls()) {
                conversationText.append(" [调用了工具: ")
                        .append(m.getToolCalls().stream()
                                .map(tc -> tc.getName())
                                .reduce((a, b) -> a + ", " + b)
                                .orElse(""))
                        .append("]");
            }
            conversationText.append("\n");
        }

        Message summaryRequest = Message.user(
                "请将以下对话总结为简洁的摘要，保留关键信息（用户意图、已完成的操作、重要结论）。"
                        + "用中文回复，不超过 300 字。\n\n"
                        + conversationText.toString()
        );

        try {
            HarnessChatModel.ChatResult result = model.chat(List.of(summaryRequest), null);
            return result.text;
        } catch (Exception e) {
            log.error("[SummaryMemory] 生成摘要失败: {}", e.getMessage());
            return null;
        }
    }
}
