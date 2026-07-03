package com.harness.agent.message;

/**
 * 消息角色枚举，与 agentscope 框架 MsgRole 一致。
 * <p>
 * 定义了 Agent 对话中四种参与者角色：
 * - USER: 用户消息
 * - ASSISTANT: AI 助手回复
 * - SYSTEM: 系统指令
 * - TOOL: 工具执行结果
 */
public enum Role {
    USER,
    ASSISTANT,
    SYSTEM,
    TOOL
}
