package com.harness.agent.event;

import com.harness.agent.message.ContentBlock;
import com.harness.agent.message.Message;

import java.util.List;

/**
 * Agent 事件基类，参考 agentscope 框架 AgentEvent 设计（精简版）。
 * <p>
 * 事件在 Agent 执行过程中发出，通过 Reactor Flux 流式推送给调用者。
 * 调用者可以实时感知 Agent 的推理过程、工具调用、文本输出等。
 * <p>
 * 事件类型：
 * - AGENT_START: Agent 开始执行
 * - AGENT_END: Agent 执行结束
 * - AGENT_RESULT: Agent 最终结果
 * - REASONING_START: 推理阶段开始（调 LLM 前）
 * - REASONING_END: 推理阶段结束（LLM 响应完成）
 * - TEXT_DELTA: 文本增量（流式输出时逐块推送）
 * - TOOL_CALL_START: 工具调用开始
 * - TOOL_CALL_END: 工具调用结束（含结果）
 * - EXCEED_MAX_ITERS: 超过最大迭代次数
 */
public abstract class AgentEvent {

    private final String type;

    protected AgentEvent(String type) {
        this.type = type;
    }

    public String getType() {
        return type;
    }

    @Override
    public String toString() {
        return "AgentEvent{" + type + "}";
    }

    // ==================== 具体事件 ====================

    /** Agent 开始执行 */
    public static class AgentStart extends AgentEvent {
        private final String agentName;

        public AgentStart(String agentName) {
            super("AGENT_START");
            this.agentName = agentName;
        }

        public String getAgentName() { return agentName; }
    }

    /** Agent 执行结束 */
    public static class AgentEnd extends AgentEvent {
        public AgentEnd() { super("AGENT_END"); }
    }

    /** Agent 最终结果 */
    public static class AgentResult extends AgentEvent {
        private final Message result;

        public AgentResult(Message result) {
            super("AGENT_RESULT");
            this.result = result;
        }

        public Message getResult() { return result; }
    }

    /** 推理阶段开始 */
    public static class ReasoningStart extends AgentEvent {
        private final int iteration;

        public ReasoningStart(int iteration) {
            super("REASONING_START");
            this.iteration = iteration;
        }

        public int getIteration() { return iteration; }
    }

    /** 推理阶段结束 */
    public static class ReasoningEnd extends AgentEvent {
        private final Message assistantMessage;

        public ReasoningEnd(Message assistantMessage) {
            super("REASONING_END");
            this.assistantMessage = assistantMessage;
        }

        public Message getAssistantMessage() { return assistantMessage; }
    }

    /** 文本增量（流式输出） */
    public static class TextDelta extends AgentEvent {
        private final String delta;

        public TextDelta(String delta) {
            super("TEXT_DELTA");
            this.delta = delta;
        }

        public String getDelta() { return delta; }
    }

    /** 工具调用开始 */
    public static class ToolCallStart extends AgentEvent {
        private final String toolName;
        private final String toolCallId;

        public ToolCallStart(String toolCallId, String toolName) {
            super("TOOL_CALL_START");
            this.toolCallId = toolCallId;
            this.toolName = toolName;
        }

        public String getToolName() { return toolName; }
        public String getToolCallId() { return toolCallId; }
    }

    /** 工具调用结束 */
    public static class ToolCallEnd extends AgentEvent {
        private final String toolCallId;
        private final String toolName;
        private final String result;

        public ToolCallEnd(String toolCallId, String toolName, String result) {
            super("TOOL_CALL_END");
            this.toolCallId = toolCallId;
            this.toolName = toolName;
            this.result = result;
        }

        public String getToolCallId() { return toolCallId; }
        public String getToolName() { return toolName; }
        public String getResult() { return result; }
    }

    /** 超过最大迭代次数 */
    public static class ExceedMaxIters extends AgentEvent {
        private final int maxIters;

        public ExceedMaxIters(int maxIters) {
            super("EXCEED_MAX_ITERS");
            this.maxIters = maxIters;
        }

        public int getMaxIters() { return maxIters; }
    }
}
