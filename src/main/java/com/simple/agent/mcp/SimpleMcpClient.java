package com.simple.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 简化版 MCP 客户端，参考 agentscope-java McpClientWrapper。
 * <p>
 * 通过 SSE 连接 MCP Server，支持：
 * <ul>
 *   <li>工具发现：listTools() 获取远端工具列表</li>
 *   <li>工具调用：callTool() 调用远端工具</li>
 * </ul>
 * <p>
 * MCP 协议核心流程：
 * <ol>
 *   <li>客户端发送 initialize 请求 → 服务端返回能力信息</ol>
 *   <li>客户端发送 tools/list 请求 → 服务端返回工具列表</ol>
 *   <li>客户端发送 tools/call 请求 → 服务端执行工具并返回结果</ol>
 * </ol>
 * <p>
 * 传输方式：SSE (Server-Sent Events) + HTTP POST
 * <ul>
 *   <li>GET /sse → 建立 SSE 连接，接收服务端事件</li>
 *   <li>POST /messages → 发送 JSON-RPC 请求</li>
 * </ul>
 */
@Slf4j
public class SimpleMcpClient {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String JSON_RPC_VERSION = "2.0";

    private final String name;
    private final String sseUrl;
    private final Map<String, McpToolInfo> cachedTools = new ConcurrentHashMap<>();
    private volatile boolean initialized = false;
    private String postUrl; // 从 SSE 事件中获取的消息发送 URL
    private int requestId = 0;

    /**
     * @param name   MCP 客户端名称（标识用）
     * @param sseUrl MCP Server 的 SSE 端点 URL，如 http://localhost:3000/sse
     */
    public SimpleMcpClient(String name, String sseUrl) {
        this.name = name;
        this.sseUrl = sseUrl;
    }

    public String getName() {
        return name;
    }

    public boolean isInitialized() {
        return initialized;
    }

    /**
     * 初始化 MCP 客户端：建立 SSE 连接，获取消息发送 URL，然后 initialize + listTools。
     */
    public void initialize() throws Exception {
        log.info("[McpClient:{}] 连接 MCP Server: {}", name, sseUrl);

        // Step 1: 建立 SSE 连接，获取 postUrl
        this.postUrl = discoverPostUrl();

        // Step 2: 发送 initialize 请求
        Map<String, Object> initParams = Map.of(
                "protocolVersion", "2024-11-05",
                "capabilities", Map.of(),
                "clientInfo", Map.of("name", name, "version", "1.0.0")
        );
        JsonNode initResult = sendRequest("initialize", initParams);
        log.info("[McpClient:{}] 初始化成功: {}", name,
                initResult.has("serverInfo") ? initResult.get("serverInfo") : initResult);

        // Step 3: 发送 initialized 通知
        sendNotification("notifications/initialized", Map.of());

        // Step 4: 发现工具
        discoverTools();

        this.initialized = true;
        log.info("[McpClient:{}] 初始化完成, 发现 {} 个工具", name, cachedTools.size());
    }

    /**
     * 获取所有已发现的工具信息
     */
    public List<McpToolInfo> getTools() {
        return new ArrayList<>(cachedTools.values());
    }

    /**
     * 获取指定工具信息
     */
    public McpToolInfo getTool(String toolName) {
        return cachedTools.get(toolName);
    }

    /**
     * 调用远端工具
     *
     * @param toolName  工具名称
     * @param arguments 工具参数
     * @return 工具执行结果（文本）
     */
    public String callTool(String toolName, Map<String, Object> arguments) throws Exception {
        if (!initialized) {
            throw new IllegalStateException("MCP 客户端未初始化，请先调用 initialize()");
        }
        if (!cachedTools.containsKey(toolName)) {
            throw new IllegalArgumentException("工具不存在: " + toolName);
        }

        Map<String, Object> params = new HashMap<>();
        params.put("name", toolName);
        params.put("arguments", arguments != null ? arguments : Map.of());

        log.info("[McpClient:{}] 调用工具: {}({})", name, toolName, arguments);
        JsonNode result = sendRequest("tools/call", params);

        // 解析结果：MCP 返回 { content: [{ type: "text", text: "..." }] }
        if (result.has("content") && result.get("content").isArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode content : result.get("content")) {
                if (content.has("text")) {
                    sb.append(content.get("text").asText());
                }
            }
            return sb.toString();
        }
        return result.toString();
    }

    /**
     * 关闭 MCP 客户端
     */
    public void close() {
        initialized = false;
        cachedTools.clear();
        log.info("[McpClient:{}] 已关闭", name);
    }

    // ==================== 内部方法 ====================

    /**
     * 建立 SSE 连接，从 endpoint 事件中获取消息发送 URL
     */
    private String discoverPostUrl() throws Exception {
        log.info("[McpClient:{}] 建立 SSE 连接获取 postUrl...", name);

        URI uri = new URI(sseUrl);
        HttpURLConnection conn = (HttpURLConnection) uri.toURL().openConnection();
        conn.setRequestMethod("GET");
        conn.setRequestProperty("Accept", "text/event-stream");
        conn.setRequestProperty("Cache-Control", "no-cache");
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000); // 15秒超时等 endpoint 事件
        conn.setDoInput(true);

        int responseCode = conn.getResponseCode();
        if (responseCode != 200) {
            throw new RuntimeException("SSE 连接失败: HTTP " + responseCode);
        }

        BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream()));
        String eventType = null;
        String discoveredUrl = null;
        String line;

        while ((line = reader.readLine()) != null) {
            if (line.startsWith("event:")) {
                eventType = line.substring(6).trim();
            } else if (line.startsWith("data:") && "endpoint".equals(eventType)) {
                String data = line.substring(5).trim();
                // endpoint 数据是相对路径，需要拼接成完整 URL
                if (data.startsWith("/")) {
                    String base = sseUrl.substring(0, sseUrl.lastIndexOf("/"));
                    // 如果 sseUrl 是 http://host:port/sse，base 就是 http://host:port
                    // 但 data 可能是 /messages?sessionId=xxx
                    String scheme = uri.getScheme() + "://" + uri.getHost();
                    if (uri.getPort() != -1) scheme += ":" + uri.getPort();
                    discoveredUrl = scheme + data;
                } else {
                    discoveredUrl = data;
                }
                break;
            } else if (line.isEmpty()) {
                eventType = null;
            }
        }
        reader.close();
        conn.disconnect();

        if (discoveredUrl == null) {
            throw new RuntimeException("未能从 SSE 连接中获取 endpoint URL");
        }

        log.info("[McpClient:{}] 发现 postUrl: {}", name, discoveredUrl);
        return discoveredUrl;
    }

    /**
     * 发现远端工具
     */
    private void discoverTools() throws Exception {
        JsonNode result = sendRequest("tools/list", Map.of());
        if (result.has("tools") && result.get("tools").isArray()) {
            for (JsonNode toolNode : result.get("tools")) {
                McpToolInfo toolInfo = parseToolInfo(toolNode);
                cachedTools.put(toolInfo.name, toolInfo);
                log.info("[McpClient:{}] 发现工具: {} - {}", name, toolInfo.name, toolInfo.description);
            }
        }
    }

    /**
     * 解析工具信息
     */
    private McpToolInfo parseToolInfo(JsonNode toolNode) {
        String toolName = toolNode.has("name") ? toolNode.get("name").asText() : "unknown";
        String description = toolNode.has("description") ? toolNode.get("description").asText() : "";

        Map<String, Object> parameters = new HashMap<>();
        if (toolNode.has("inputSchema")) {
            parameters = MAPPER.convertValue(toolNode.get("inputSchema"), Map.class);
        }

        return new McpToolInfo(toolName, description, parameters);
    }

    /**
     * 发送 JSON-RPC 请求
     */
    private JsonNode sendRequest(String method, Map<String, Object> params) throws Exception {
        if (postUrl == null) {
            throw new IllegalStateException("postUrl 未设置，请先调用 initialize()");
        }

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("jsonrpc", JSON_RPC_VERSION);
        request.put("id", ++requestId);
        request.put("method", method);
        if (params != null && !params.isEmpty()) {
            request.put("params", params);
        }

        String jsonBody = MAPPER.writeValueAsString(request);
        log.debug("[McpClient:{}] 发送请求: {}", name, jsonBody);

        HttpURLConnection conn = (HttpURLConnection) new URI(postUrl).toURL().openConnection();
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("Accept", "application/json");
        conn.setConnectTimeout(30000);
        conn.setReadTimeout(60000);
        conn.setDoOutput(true);

        conn.getOutputStream().write(jsonBody.getBytes("UTF-8"));
        conn.getOutputStream().flush();

        int responseCode = conn.getResponseCode();
        if (responseCode != 200 && responseCode != 202) {
            String errorBody = "";
            try (var es = conn.getErrorStream()) {
                if (es != null) errorBody = new String(es.readAllBytes());
            }
            throw new RuntimeException("MCP 请求失败: HTTP " + responseCode + " - " + errorBody);
        }

        String responseBody = new String(conn.getInputStream().readAllBytes());
        conn.disconnect();

        if (responseBody.isEmpty()) {
            return MAPPER.createObjectNode();
        }

        JsonNode response = MAPPER.readTree(responseBody);

        // 检查 JSON-RPC 错误
        if (response.has("error")) {
            JsonNode error = response.get("error");
            throw new RuntimeException("MCP 错误: " + error.get("message").asText());
        }

        return response.has("result") ? response.get("result") : response;
    }

    /**
     * 发送 JSON-RPC 通知（无 id，不期望响应）
     */
    private void sendNotification(String method, Map<String, Object> params) throws Exception {
        if (postUrl == null) return;

        Map<String, Object> notification = new LinkedHashMap<>();
        notification.put("jsonrpc", JSON_RPC_VERSION);
        notification.put("method", method);
        if (params != null && !params.isEmpty()) {
            notification.put("params", params);
        }

        String jsonBody = MAPPER.writeValueAsString(notification);
        log.debug("[McpClient:{}] 发送通知: {}", name, jsonBody);

        HttpURLConnection conn = (HttpURLConnection) new URI(postUrl).toURL().openConnection();
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(10000);
        conn.setDoOutput(true);

        conn.getOutputStream().write(jsonBody.getBytes("UTF-8"));
        conn.getOutputStream().flush();
        conn.disconnect();
    }

    /**
     * MCP 工具信息
     */
    public static class McpToolInfo {
        public final String name;
        public final String description;
        public final Map<String, Object> parameters;

        public McpToolInfo(String name, String description, Map<String, Object> parameters) {
            this.name = name;
            this.description = description;
            this.parameters = parameters != null ? parameters : Map.of();
        }

        @Override
        public String toString() {
            return "McpToolInfo{name='" + name + "', description='" + description + "'}";
        }
    }
}
