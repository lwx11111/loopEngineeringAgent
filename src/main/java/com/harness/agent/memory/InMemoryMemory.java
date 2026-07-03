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

    @Override
    public int size() {
        return messages.size();
    }
}
