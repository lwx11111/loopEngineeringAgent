package com.harness.agent.memory;

import com.harness.agent.message.Message;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 内存记忆实现，参考 agentscope 框架 InMemoryMemory。
 * <p>
 * 最简单的记忆策略：用 CopyOnWriteArrayList 存储所有消息，无上限。
 * 适用于短对话或测试场景。长对话会导致 token 爆炸。
 * <p>
 * 线程安全：CopyOnWriteArrayList 保证并发读写安全。
 */
public class InMemoryMemory implements Memory {

    private final List<Message> messages = new CopyOnWriteArrayList<>();

    @Override
    public void addMessage(Message message) {
        if (message != null) {
            messages.add(message);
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
     * <p>
     * 用于 AgentState 反序列化后重建 Memory 实例。
     */
    public void restoreFrom(List<Message> savedMessages) {
        messages.clear();
        if (savedMessages != null) {
            messages.addAll(savedMessages);
        }
    }

    /**
     * 导出当前消息列表（用于持久化）。
     */
    public List<Message> exportMessages() {
        return new ArrayList<>(messages);
    }

    /**
     * 获取摘要（InMemoryMemory 无摘要，始终返回空字符串）。
     */
    public String getSummary() {
        return "";
    }

    @Override
    public int size() {
        return messages.size();
    }
}
