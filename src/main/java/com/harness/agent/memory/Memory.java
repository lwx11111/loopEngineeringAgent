package com.harness.agent.memory;

import com.harness.agent.message.Message;

import java.util.List;

/**
 * 对话上下文（记忆）接口，参考 agentscope 框架 Memory 设计。
 * <p>
 * 负责存储和管理 Agent 的对话历史。不同实现提供不同策略：
 * - {@link InMemoryMemory}: 无限内存存储（最简单）
 * - {@link WindowMemory}: 滑动窗口，只保留最近 N 条消息
 * - {@link SummaryMemory}: 摘要压缩，超限时自动总结早期对话
 * <p>
 * Agent 不再直接持有 List<Message>，而是通过 Memory 间接管理上下文，
 * 这样可以灵活切换记忆策略而不改动 Agent 逻辑。
 */
public interface Memory {

    /**
     * 添加一条消息到记忆
     */
    void addMessage(Message message);

    /**
     * 获取当前记忆中的所有消息（用于发给 LLM）
     * <p>
     * 不同实现返回的内容不同：
     * - InMemoryMemory: 返回全部历史
     * - WindowMemory: 返回最近 N 条
     * - SummaryMemory: 返回摘要 + 最近 N 条
     */
    List<Message> getMessages();

    /**
     * 删除指定位置的消息（0-based）
     */
    void deleteMessage(int index);

    /**
     * 清空所有记忆
     */
    void clear();

    /**
     * 当前记忆中的消息数量
     */
    int size();
}
