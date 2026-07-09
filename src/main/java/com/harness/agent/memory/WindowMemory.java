package com.harness.agent.memory;

import com.harness.agent.message.Message;
import com.harness.agent.message.Role;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 滑动窗口记忆实现。
 * <p>
 * 只保留最近 N 条消息，超出的旧消息自动丢弃。
 * 适用于长对话场景，防止 token 爆炸。
 * <p>
 * 注意：会保留 system 消息（如果有），不参与窗口计数。
 * 如果一条 assistant 消息包含 tool_calls，对应的 tool 结果消息会一起保留，
 * 不会出现 tool_calls 在窗口内但 tool 结果被丢弃的情况。
 */
@Slf4j
public class WindowMemory implements Memory {

    private final int windowSize;
    private final List<Message> messages = new CopyOnWriteArrayList<>();

    /**
     * @param windowSize 窗口大小（保留最近多少条非 system 消息）
     */
    public WindowMemory(int windowSize) {
        if (windowSize < 1) throw new IllegalArgumentException("windowSize 必须 >= 1");
        this.windowSize = windowSize;
    }

    @Override
    public void addMessage(Message message) {
        if (message != null) {
            messages.add(message);
            trim();
        }
    }

    @Override
    public List<Message> getMessages() {
        return new ArrayList<>(messages);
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
    }

    /**
     * 从持久化状态恢复消息。
     */
    public void restoreFrom(List<Message> savedMessages) {
        messages.clear();
        if (savedMessages != null) {
            messages.addAll(savedMessages);
        }
    }

    /** 导出当前消息列表（用于持久化）。 */
    public List<Message> exportMessages() {
        return new ArrayList<>(messages);
    }

    /** 获取摘要（WindowMemory 无摘要）。 */
    public String getSummary() {
        return "";
    }

    @Override
    public int size() {
        return messages.size();
    }

    /**
     * 裁剪消息列表，保留最近 windowSize 条非 system 消息。
     * <p>
     * 关键：不能把 tool_calls 和对应的 tool 结果拆开，否则 LLM 会报错。
     * 如果裁剪后第一条是 tool 结果（没有对应的 tool_calls），继续往前裁掉。
     */
    private void trim() {
        // 统计非 system 消息数量
        long nonSystemCount = messages.stream()
                .filter(m -> m.getRole() != Role.SYSTEM)
                .count();

        if (nonSystemCount <= windowSize) return;

        // 从头开始删除，直到非 system 消息数 <= windowSize
        while (messages.size() > 1) {
            // 不删 system 消息
            if (messages.get(0).getRole() == Role.SYSTEM) {
                // 找到第一个非 system 消息的位置
                int firstNonSystem = -1;
                for (int i = 0; i < messages.size(); i++) {
                    if (messages.get(i).getRole() != Role.SYSTEM) {
                        firstNonSystem = i;
                        break;
                    }
                }
                if (firstNonSystem == -1) break;
                messages.remove(firstNonSystem);
            } else {
                messages.remove(0);
            }

            // 检查裁剪后第一条非 system 消息是否是孤立的 tool 结果
            // （没有对应的 tool_calls），如果是则继续删
            for (int i = 0; i < messages.size(); i++) {
                Message m = messages.get(i);
                if (m.getRole() == Role.SYSTEM) continue;
                if (m.getRole() == Role.TOOL) {
                    // 孤立的 tool 结果，删掉
                    messages.remove(i);
                    continue;
                }
                break;
            }

            nonSystemCount = messages.stream()
                    .filter(m -> m.getRole() != Role.SYSTEM)
                    .count();
            if (nonSystemCount <= windowSize) break;
        }

        log.debug("[WindowMemory] 裁剪后消息数: {}", messages.size());
    }
}
