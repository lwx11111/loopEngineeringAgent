package com.simple.agent;

import java.util.Map;

/**
 * 简单的工具接口。
 * <p>
 * 每个工具需要提供名称、描述、参数 schema 和执行逻辑。
 * Agent 会把 schema 传给 LLM，LLM 决定调用时由 Agent 执行并返回结果。
 * <p>
 * 并发安全性说明（与 agentscope 框架一致）：
 * - concurrencySafe=true：工具无状态，可并行调用（如查天气、查数据库）
 * - concurrencySafe=false：工具有状态或副作用，必须串行（如写数据库、调用限流 API）
 * - MCP 工具默认 concurrencySafe=false，因为框架无法知道远端服务是否有状态
 */
public interface SimpleTool {

    /**
     * 工具名称（全局唯一，LLM 通过此名称调用）
     */
    String name();

    /**
     * 工具描述（告诉 LLM 这个工具能做什么，什么时候该用）
     */
    String description();

    /**
     * 参数 JSON Schema（告诉 LLM 需要传什么参数）
     * <p>
     * 示例:
     * <pre>{@code
     * Map.of(
     *     "type", "object",
     *     "properties", Map.of(
     *         "city", Map.of("type", "string", "description", "城市名")
     *     ),
     *     "required", List.of("city")
     * )
     * }</pre>
     */
    Map<String, Object> parameters();

    /**
     * 是否可并发调用。
     * <p>
     * true：工具无状态，多次调用互不影响（如查询类工具），可并行执行
     * false：工具有状态或副作用（如写操作、修改共享资源），必须串行执行
     * <p>
     * 默认 true（与 @Tool 注解一致），MCP 工具应覆盖为 false。
     */
    default boolean concurrencySafe() {
        return true;
    }

    /**
     * 执行工具，返回结果字符串。
     *
     * @param arguments LLM 传来的参数
     * @return 工具执行结果（会回传给 LLM）
     */
    String execute(Map<String, Object> arguments);
}
