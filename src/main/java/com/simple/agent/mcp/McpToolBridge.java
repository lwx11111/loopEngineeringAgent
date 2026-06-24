package com.simple.agent.mcp;

import com.simple.agent.SimpleTool;

import java.util.List;
import java.util.Map;

/**
 * MCP 工具桥接器，将远端 MCP 工具适配为本地 SimpleTool。
 * <p>
 * 参考 agentscope-java McpTool：
 * <ul>
 *   <li>concurrencySafe=false（MCP 工具默认不安全，因为框架无法知道远端服务是否有状态）</li>
 *   <li>参数 schema 从 MCP 工具的 inputSchema 直接透传</li>
 *   <li>执行时通过 SimpleMcpClient 调用远端工具</li>
 * </ul>
 */
public class McpToolBridge implements SimpleTool {

    private final SimpleMcpClient client;
    private final SimpleMcpClient.McpToolInfo toolInfo;

    public McpToolBridge(SimpleMcpClient client, SimpleMcpClient.McpToolInfo toolInfo) {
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
     * 批量注册 MCP 客户端的所有工具为 SimpleTool。
     * <p>
     * 用法：
     * <pre>{@code
     * SimpleMcpClient client = new SimpleMcpClient("my-server", "http://localhost:3000/sse");
     * client.initialize();
     * List<SimpleTool> mcpTools = McpToolBridge.registerAll(client);
     * // 然后添加到 agent 的工具列表中
     * }</pre>
     */
    public static List<SimpleTool> registerAll(SimpleMcpClient client) {
        return client.getTools().stream()
                .map(toolInfo -> (SimpleTool) new McpToolBridge(client, toolInfo))
                .toList();
    }
}
