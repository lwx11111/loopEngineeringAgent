package com.harness.agent.message;

import java.util.*;

/**
 * 消息类，参考 agentscope 框架 Msg 设计。
 * <p>
 * 消息是 Agent 间通信的核心载体，每条消息包含：
 * - role: 角色（USER/ASSISTANT/SYSTEM/TOOL）
 * - contentBlocks: 内容块列表（文本、工具调用、工具结果）
 * - metadata: 可选元数据
 * <p>
 * 与直接用 Map 相比，Message 提供了类型安全和结构化访问：
 * - 不用记住 "role"/"content"/"tool_calls" 这些字符串 key
 * - 工具调用和工具结果有独立类型，不会混淆
 * - 支持一条消息同时包含文本和工具调用（这是 ReAct 的核心需求）
 * <p>
 * 使用示例：
 * <pre>{@code
 * // 用户消息
 * Message userMsg = Message.user("北京天气怎么样？");
 *
 * // 助手回复（文本 + 工具调用）
 * Message assistantMsg = Message.assistant("我来查一下", List.of(
 *     new ContentBlock.ToolUseContent("call_1", "get_weather", Map.of("city", "北京"))
 * ));
 *
 * // 工具结果
 * Message toolMsg = Message.toolResult("call_1", "get_weather", "北京今天晴，25°C");
 * }</pre>
 */
public class Message {

    private final Role role;
    private final List<ContentBlock> contentBlocks;
    private final Map<String, Object> metadata;

    public Message(Role role, List<ContentBlock> contentBlocks) {
        this(role, contentBlocks, null);
    }

    public Message(Role role, List<ContentBlock> contentBlocks, Map<String, Object> metadata) {
        this.role = role;
        this.contentBlocks = contentBlocks != null
                ? Collections.unmodifiableList(new ArrayList<>(contentBlocks))
                : Collections.emptyList();
        this.metadata = metadata != null
                ? Collections.unmodifiableMap(new HashMap<>(metadata))
                : Collections.emptyMap();
    }

    // ==================== 工厂方法 ====================

    /**
     * 创建系统消息
     */
    public static Message system(String content) {
        return new Message(Role.SYSTEM, List.of(new ContentBlock.TextContent(content)));
    }

    /**
     * 创建用户消息
     */
    public static Message user(String content) {
        return new Message(Role.USER, List.of(new ContentBlock.TextContent(content)));
    }

    /**
     * 创建助手消息（纯文本，无工具调用）
     */
    public static Message assistant(String content) {
        return new Message(Role.ASSISTANT, List.of(new ContentBlock.TextContent(content)));
    }

    /**
     * 创建助手消息（文本 + 工具调用）
     */
    public static Message assistant(String content, List<ContentBlock.ToolUseContent> toolCalls) {
        List<ContentBlock> blocks = new ArrayList<>();
        if (content != null && !content.isEmpty()) {
            blocks.add(new ContentBlock.TextContent(content));
        }
        if (toolCalls != null) {
            blocks.addAll(toolCalls);
        }
        return new Message(Role.ASSISTANT, blocks);
    }

    /**
     * 创建助手消息（仅工具调用，无文本）
     */
    public static Message assistantWithTools(List<ContentBlock.ToolUseContent> toolCalls) {
        return assistant(null, toolCalls);
    }

    /**
     * 创建工具结果消息
     */
    public static Message toolResult(String toolCallId, String toolName, String result) {
        return new Message(Role.TOOL, List.of(
                new ContentBlock.ToolResultContent(toolCallId, toolName, result)
        ));
    }

    // ==================== 访问方法 ====================

    public Role getRole() {
        return role;
    }

    public List<ContentBlock> getContentBlocks() {
        return contentBlocks;
    }

    public Map<String, Object> getMetadata() {
        return metadata;
    }

    /**
     * 获取文本内容（拼接所有 TextContent）
     */
    public String getText() {
        StringBuilder sb = new StringBuilder();
        for (ContentBlock block : contentBlocks) {
            if (block instanceof ContentBlock.TextContent tc) {
                if (!sb.isEmpty()) sb.append("\n");
                sb.append(tc.getText());
            }
        }
        return sb.toString();
    }

    /**
     * 获取所有工具调用
     */
    public List<ContentBlock.ToolUseContent> getToolCalls() {
        List<ContentBlock.ToolUseContent> calls = new ArrayList<>();
        for (ContentBlock block : contentBlocks) {
            if (block instanceof ContentBlock.ToolUseContent tc) {
                calls.add(tc);
            }
        }
        return calls;
    }

    /**
     * 获取所有工具结果
     */
    public List<ContentBlock.ToolResultContent> getToolResults() {
        List<ContentBlock.ToolResultContent> results = new ArrayList<>();
        for (ContentBlock block : contentBlocks) {
            if (block instanceof ContentBlock.ToolResultContent tr) {
                results.add(tr);
            }
        }
        return results;
    }

    /**
     * 是否包含工具调用
     */
    public boolean hasToolCalls() {
        return !getToolCalls().isEmpty();
    }

    /**
     * 获取第一个工具结果（便捷方法，TOOL 角色消息通常只有一个）
     */
    public ContentBlock.ToolResultContent getToolResult() {
        List<ContentBlock.ToolResultContent> results = getToolResults();
        return results.isEmpty() ? null : results.get(0);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append("Message{role=").append(role);
        for (ContentBlock block : contentBlocks) {
            sb.append(", ").append(block.asText());
        }
        sb.append("}");
        return sb.toString();
    }
}
