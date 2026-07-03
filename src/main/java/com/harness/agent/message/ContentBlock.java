package com.harness.agent.message;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * 消息内容块基类，参考 agentscope 框架 ContentBlock 设计。
 * <p>
 * 一条消息可以包含多种类型的内容块：
 * - {@link TextContent}: 纯文本
 * - {@link ToolUseContent}: 工具调用请求（LLM 发起）
 * - {@link ToolResultContent}: 工具执行结果
 * <p>
 * 这种多内容块设计是一条消息可同时包含文本和工具调用的关键。
 * 例如 LLM 回复 "我来查一下天气" + tool_calls=[get_weather]，
 * 对应一条 Assistant 消息包含 TextContent + ToolUseContent。
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = ContentBlock.TextContent.class, name = "text"),
        @JsonSubTypes.Type(value = ContentBlock.ToolUseContent.class, name = "tool_use"),
        @JsonSubTypes.Type(value = ContentBlock.ToolResultContent.class, name = "tool_result")
})
public abstract class ContentBlock {

    /**
     * 获取内容块的文本表示（用于日志、展示等）
     */
    public abstract String asText();

    // ==================== 具体内容块 ====================

    /**
     * 纯文本内容块
     */
    public static final class TextContent extends ContentBlock {
        private final String text;

        public TextContent(String text) {
            this.text = text != null ? text : "";
        }

        public String getText() {
            return text;
        }

        @Override
        public String asText() {
            return text;
        }
    }

    /**
     * 工具调用请求内容块（LLM 发起）
     * <p>
     * 对应 OpenAI API 中的 tool_calls[].function
     */
    public static final class ToolUseContent extends ContentBlock {
        private final String id;
        private final String name;
        private final Map<String, Object> input;

        public ToolUseContent(String id, String name, Map<String, Object> input) {
            this.id = id;
            this.name = name;
            this.input = input != null
                    ? Collections.unmodifiableMap(new HashMap<>(input))
                    : Collections.emptyMap();
        }

        public String getId() {
            return id;
        }

        public String getName() {
            return name;
        }

        public Map<String, Object> getInput() {
            return input;
        }

        @Override
        public String asText() {
            return "ToolCall: " + name + "(" + input + ")";
        }
    }

    /**
     * 工具执行结果内容块
     * <p>
     * 对应 OpenAI API 中的 role=tool 消息
     */
    public static final class ToolResultContent extends ContentBlock {
        private final String toolCallId;
        private final String toolName;
        private final String result;

        public ToolResultContent(String toolCallId, String toolName, String result) {
            this.toolCallId = toolCallId;
            this.toolName = toolName;
            this.result = result != null ? result : "";
        }

        public String getToolCallId() {
            return toolCallId;
        }

        public String getToolName() {
            return toolName;
        }

        public String getResult() {
            return result;
        }

        @Override
        public String asText() {
            return result;
        }
    }
}
