package com.harness.agent.mcp;

import com.harness.agent.tool.Tool;

import java.util.List;
import java.util.Map;

/**
 * MCP 工具桥接器，将远端 MCP 工具适配为本地 Tool。
 * <p>
 * 参考 agentscope-java McpTool：
 * <ul>
 *   <li>concurrencySafe=false（MCP 工具默认不安全，因为框架无法知道远端服务是否有状态）</li>
 *   <li>参数 schema 从 MCP 工具的 inputSchema 直接透传</li>
 *   <li>执行时通过 McpClient 调用远端工具</li>
 * </ul>
 */
public class McpToolBridge implements Tool {

    private final McpClient client;
    private final McpClient.McpToolInfo toolInfo;

    public McpToolBridge(McpClient client, McpClient.McpToolInfo toolInfo) {
        this.client = client;
        this.toolInfo = toolInfo;
    }

    @Override
    public String name() {
        return toolInfo.name;
    }

    @Override
    public String description() {
        return "[MCP:" + client.getName() + "] " + toolInfo.description;
    }

    @Override
    public boolean concurrencySafe() {
        // MCP 工具默认不安全，参考 agentscope-java McpTool.concurrencySafe = false
        return false;
    }

    @Override
    public Map<String, Object> parameters() {
        return toolInfo.parameters;
    }

    @Override
    @SuppressWarnings("unchecked")
    public String execute(Map<String, Object> arguments) {
        try {
            return client.callTool(toolInfo.name, arguments);
        } catch (Exception e) {
            return "MCP 工具调用失败: " + e.getMessage();
        }
    }

    /**
     * 批量注册 MCP 客户端的所有工具为 Tool。
     * <p>
     * 用法：
     * <pre>{@code
     * McpClient client = new McpClient("my-server", "http://localhost:3000/sse");
     * client.initialize();
     * List<Tool> mcpTools = McpToolBridge.registerAll(client);
     * // 然后添加到 agent 的工具列表中
     * }</pre>
     */
    public static List<Tool> registerAll(McpClient client) {
        return client.getTools().stream()
                .map(toolInfo -> (Tool) new McpToolBridge(client, toolInfo))
                .toList();
    }
}
