package com.harness.agent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.harness.agent.message.ContentBlock;
import com.harness.agent.message.Message;
import lombok.extern.slf4j.Slf4j;
import okhttp3.*;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.publisher.Mono;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 简单的 LLM 调用封装，基于 OkHttp + OpenAI 兼容接口。
 * <p>
 * 支持流式(stream=true)和非流式(stream=false)两种模式，与 agentscope 框架一致。
 * 流式模式通过 Reactor Flux 实时推送文本增量，非流式模式一次性返回完整结果。
 * <p>
 * 无论流式还是非流式，模型完整响应都会打印到日志。
 */
@Slf4j
public class HarnessChatModel {

    private static final MediaType JSON_MEDIA = MediaType.parse("application/json; charset=utf-8");

    private final OkHttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final String apiUrl;
    private final String apiKey;
    private final String modelName;
    private final Double temperature;
    private final boolean stream;

    private HarnessChatModel(Builder builder) {
        this.httpClient = builder.httpClient != null ? builder.httpClient : new OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .build();
        this.objectMapper = new ObjectMapper();
        this.apiUrl = builder.apiUrl;
        this.apiKey = builder.apiKey;
        this.modelName = builder.modelName;
        this.temperature = builder.temperature;
        this.stream = builder.stream;
    }

    public boolean isStream() {
        return stream;
    }

    public String getModelName() {
        return modelName;
    }

    // ==================== 非流式调用 ====================

    /**
     * 非流式调用 LLM，返回完整结果。
     * <p>
     * 内部仍然使用 SSE 请求，但会累积完整响应后一次性返回。
     * 完整响应会打印到 INFO 日志。
     */
    public ChatResult chat(List<Message> messages, List<ToolDef> tools) {
        List<Map<String, Object>> apiMessages = messagesToApiFormat(messages);
        Map<String, Object> requestBody = buildRequestBody(apiMessages, tools, stream);
        String jsonBody = toJson(requestBody);

        log.info("[HarnessChatModel] 请求: model={}, stream={}, msgCount={}, toolsCount={}",
                modelName, stream, messages.size(), tools != null ? tools.size() : 0);
        log.debug("[HarnessChatModel] 请求体: {}", jsonBody);

        Request httpRequest = buildHttpRequest(jsonBody);

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<ChatResult> resultRef = new AtomicReference<>();
        AtomicReference<Exception> errorRef = new AtomicReference<>();

        httpClient.newCall(httpRequest).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                errorRef.set(e);
                latch.countDown();
            }

            @Override
            public void onResponse(Call call, Response response) {
                try {
                    if (!response.isSuccessful()) {
                        String errorBody = response.body() != null ? response.body().string() : "";
                        errorRef.set(new IOException("HTTP error: " + response.code() + " - " + errorBody));
                        latch.countDown();
                        return;
                    }

                    if (stream) {
                        ChatResult result = parseStreamResponse(response);
                        resultRef.set(result);
                    } else {
                        ChatResult result = parseNonStreamResponse(response);
                        resultRef.set(result);
                    }
                } catch (Exception e) {
                    errorRef.set(e);
                } finally {
                    latch.countDown();
                }
            }
        });

        try {
            if (!latch.await(5, TimeUnit.MINUTES)) {
                throw new RuntimeException("LLM 调用超时");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("LLM 调用被中断", e);
        }

        if (errorRef.get() != null) {
            throw new RuntimeException("LLM 调用失败: " + errorRef.get().getMessage(), errorRef.get());
        }

        ChatResult result = resultRef.get();
        logModelResponse(result);
        return result;
    }

    // ==================== 流式调用 ====================

    /**
     * 流式调用 LLM，返回 Flux<ChatChunk> 实时推送增量文本。
     * <p>
     * 流式模式下，每个 chunk 包含一小段文本增量，调用者可以实时展示。
     * 流结束后，完整响应会打印到 INFO 日志。
     *
     * @param messages 消息列表
     * @param tools    工具定义
     * @return Flux<ChatChunk> 流式增量
     */
    public Flux<ChatChunk> chatStream(List<Message> messages, List<ToolDef> tools) {
        List<Map<String, Object>> apiMessages = messagesToApiFormat(messages);
        Map<String, Object> requestBody = buildRequestBody(apiMessages, tools, true);
        String jsonBody = toJson(requestBody);

        log.info("[HarnessChatModel] 流式请求: model={}, msgCount={}, toolsCount={}",
                modelName, messages.size(), tools != null ? tools.size() : 0);

        Request httpRequest = buildHttpRequest(jsonBody);

        return Flux.<ChatChunk>create(sink -> {
            httpClient.newCall(httpRequest).enqueue(new Callback() {
                @Override
                public void onFailure(Call call, IOException e) {
                    sink.error(e);
                }

                @Override
                public void onResponse(Call call, Response response) {
                    try {
                        if (!response.isSuccessful()) {
                            String errorBody = response.body() != null ? response.body().string() : "";
                            sink.error(new IOException("HTTP error: " + response.code() + " - " + errorBody));
                            return;
                        }
                        parseStreamToSink(response, sink);
                    } catch (Exception e) {
                        sink.error(e);
                    }
                }
            });
        });
    }

    /**
     * 将流式 chunk 累积为完整的 ChatResult（用于 Agent 内部 ReAct 循环）。
     * <p>
     * 同时推送 TextDelta 事件给调用者，实现"边推理边展示"。
     */
    public Mono<ChatResult> chatStreamCollect(List<Message> messages, List<ToolDef> tools,
                                              FluxSink<com.harness.agent.event.AgentEvent> eventSink) {
        return chatStream(messages, tools)
                .doOnNext(chunk -> {
                    // 推送文本增量事件
                    if (chunk.textDelta != null && !chunk.textDelta.isEmpty()) {
                        eventSink.next(new com.harness.agent.event.AgentEvent.TextDelta(chunk.textDelta));
                    }
                })
                .collectList()
                .map(this::accumulateChunks);
    }

    // ==================== 解析方法 ====================

    /**
     * 流式解析 SSE 响应，累积为完整 ChatResult
     */
    private ChatResult parseStreamResponse(Response response) throws IOException {
        List<ChatChunk> chunks = new ArrayList<>();

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.body().byteStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() || line.trim().equals("[DONE]")) continue;
                String data = line.startsWith("data:") ? line.substring(5).trim() : line.trim();
                if (data.isEmpty()) continue;

                ChatChunk chunk = parseChunk(data);
                if (chunk != null) chunks.add(chunk);
            }
        } finally {
            response.close();
        }

        return accumulateChunks(chunks);
    }

    /**
     * 流式解析 SSE 响应，推送到 FluxSink
     */
    private void parseStreamToSink(Response response, FluxSink<ChatChunk> sink) throws IOException {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.body().byteStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() || line.trim().equals("[DONE]")) continue;
                String data = line.startsWith("data:") ? line.substring(5).trim() : line.trim();
                if (data.isEmpty()) continue;

                ChatChunk chunk = parseChunk(data);
                if (chunk != null) sink.next(chunk);
            }
        } finally {
            response.close();
            sink.complete();
        }
    }

    /**
     * 非流式解析 JSON 响应
     */
    private ChatResult parseNonStreamResponse(Response response) throws IOException {
        String body = response.body() != null ? response.body().string() : "";
        response.close();

        try {
            Map<String, Object> resp = objectMapper.readValue(body, new TypeReference<>() {});
            Integer code = resp.get("code") != null ? ((Number) resp.get("code")).intValue() : null;
            if (code != null && code != 200) {
                throw new IOException("API error: " + code + " - " + resp.get("message"));
            }

            List<Map<String, Object>> choices = safeCastList(resp.get("choices"));
            if (choices == null || choices.isEmpty()) {
                return new ChatResult("", Collections.emptyList(), "empty");
            }

            Map<String, Object> choice = choices.get(0);
            Map<String, Object> message = safeCastMap(choice.get("message"));
            String finishReason = choice.get("finish_reason") != null
                    ? String.valueOf(choice.get("finish_reason")) : null;

            String text = "";
            List<ToolCall> toolCalls = new ArrayList<>();

            if (message != null) {
                if (message.get("content") != null) {
                    text = String.valueOf(message.get("content"));
                }
                List<Map<String, Object>> tcList = safeCastList(message.get("tool_calls"));
                if (tcList != null) {
                    for (Map<String, Object> tc : tcList) {
                        String id = String.valueOf(tc.get("id"));
                        Map<String, Object> func = safeCastMap(tc.get("function"));
                        String name = func != null ? String.valueOf(func.get("name")) : "";
                        Map<String, Object> args = func != null && func.get("arguments") != null
                                ? parseArguments(String.valueOf(func.get("arguments")))
                                : Collections.emptyMap();
                        toolCalls.add(new ToolCall(id, name, args));
                    }
                }
            }

            return new ChatResult(text, toolCalls, finishReason);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("解析非流式响应失败: " + e.getMessage(), e);
        }
    }

    /**
     * 解析单行 SSE chunk
     */
    private ChatChunk parseChunk(String data) {
        try {
            Map<String, Object> resp = tryParseAsMap(data);
            if (resp == null) return null;

            Integer code = resp.get("code") != null ? ((Number) resp.get("code")).intValue() : null;
            if (code != null && code != 200) {
                return new ChatChunk(null, null, null, null, String.valueOf(resp.get("message")));
            }

            List<Map<String, Object>> choices = safeCastList(resp.get("choices"));
            if (choices == null || choices.isEmpty()) return null;

            Map<String, Object> choice = choices.get(0);
            Map<String, Object> delta = safeCastMap(choice.get("delta"));
            Map<String, Object> msg = safeCastMap(choice.get("message"));
            Map<String, Object> contentSource = delta != null ? delta : msg;
            if (contentSource == null) return null;

            String textDelta = null;
            if (contentSource.get("content") != null) {
                String c = String.valueOf(contentSource.get("content"));
                if (!c.isEmpty()) textDelta = c;
            }

            String toolCallId = null;
            String toolCallName = null;
            String toolCallArgs = null;
            Integer toolCallIndex = null;

            if (contentSource.get("tool_calls") != null) {
                List<Map<String, Object>> toolCalls = safeCastList(contentSource.get("tool_calls"));
                if (toolCalls != null && !toolCalls.isEmpty()) {
                    Map<String, Object> tc = toolCalls.get(0);
                    toolCallIndex = tc.get("index") != null ? ((Number) tc.get("index")).intValue() : 0;
                    if (tc.get("id") != null) toolCallId = String.valueOf(tc.get("id"));
                    Map<String, Object> func = safeCastMap(tc.get("function"));
                    if (func != null) {
                        if (func.get("name") != null) toolCallName = String.valueOf(func.get("name"));
                        if (func.get("arguments") != null) toolCallArgs = String.valueOf(func.get("arguments"));
                    }
                }
            }

            String finishReason = choice.get("finish_reason") != null
                    ? String.valueOf(choice.get("finish_reason")) : null;
            if ("null".equals(finishReason)) finishReason = null;

            return new ChatChunk(textDelta, toolCallId, toolCallName, toolCallArgs, toolCallIndex, finishReason, null);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 累积 chunks 为完整 ChatResult
     */
    private ChatResult accumulateChunks(List<ChatChunk> chunks) {
        StringBuilder textContent = new StringBuilder();
        Map<Integer, ToolCallAccumulator> toolCallAccumulators = new LinkedHashMap<>();
        String finishReason = null;

        for (ChatChunk chunk : chunks) {
            if (chunk.textDelta != null) textContent.append(chunk.textDelta);
            if (chunk.finishReason != null) finishReason = chunk.finishReason;

            if (chunk.toolCallIndex != null) {
                ToolCallAccumulator acc = toolCallAccumulators.computeIfAbsent(
                        chunk.toolCallIndex, k -> new ToolCallAccumulator());
                if (chunk.toolCallId != null) acc.id = chunk.toolCallId;
                if (chunk.toolCallName != null) acc.name = chunk.toolCallName;
                if (chunk.toolCallArgs != null) acc.arguments.append(chunk.toolCallArgs);
            }
        }

        List<ToolCall> toolCalls = new ArrayList<>();
        for (ToolCallAccumulator acc : toolCallAccumulators.values()) {
            Map<String, Object> input = parseArguments(acc.arguments.toString());
            toolCalls.add(new ToolCall(acc.id, acc.name, input));
        }

        return new ChatResult(textContent.toString(), toolCalls, finishReason);
    }

    /**
     * 打印模型完整响应到日志
     */
    private void logModelResponse(ChatResult result) {
        log.info("[HarnessChatModel] 模型响应 [model={}]: text=\"{}\", toolCalls={}, finishReason={}",
                modelName,
                result.text != null ? (result.text.length() > 500
                        ? result.text.substring(0, 500) + "...(truncated)"
                        : result.text) : "",
                result.toolCalls.stream()
                        .map(tc -> tc.name + "(" + tc.arguments + ")")
                        .toList(),
                result.finishReason);
    }

    // ==================== 工具方法 ====================

    private Request buildHttpRequest(String jsonBody) {
        return new Request.Builder()
                .url(apiUrl)
                .post(RequestBody.create(JSON_MEDIA, jsonBody))
                .addHeader("Content-Type", "application/json; charset=utf-8")
                .addHeader("Accept", "application/json")
                .addHeader("Connection", "keep-alive")
                .addHeader("Authorization", "Bearer " + apiKey)
                .build();
    }

    private Map<String, Object> buildRequestBody(List<Map<String, Object>> messages, List<ToolDef> tools, boolean useStream) {
        Map<String, Object> body = new HashMap<>();
        body.put("model", modelName);
        body.put("stream", useStream);
        if (temperature != null) body.put("temperature", temperature);
        body.put("messages", messages);

        if (tools != null && !tools.isEmpty()) {
            List<Map<String, Object>> toolsList = new ArrayList<>();
            for (ToolDef tool : tools) {
                Map<String, Object> toolDef = new HashMap<>();
                toolDef.put("type", "function");
                Map<String, Object> function = new HashMap<>();
                function.put("name", tool.name);
                function.put("description", tool.description);
                function.put("parameters", tool.parameters);
                toolDef.put("function", function);
                toolsList.add(toolDef);
            }
            body.put("tools", toolsList);
        }
        return body;
    }

    private List<Map<String, Object>> messagesToApiFormat(List<Message> messages) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Message msg : messages) {
            Map<String, Object> apiMsg = new LinkedHashMap<>();
            apiMsg.put("role", msg.getRole().name().toLowerCase());

            switch (msg.getRole()) {
                case SYSTEM, USER -> apiMsg.put("content", msg.getText());
                case ASSISTANT -> {
                    String text = msg.getText();
                    apiMsg.put("content", text.isEmpty() ? null : text);
                    List<ContentBlock.ToolUseContent> toolCalls = msg.getToolCalls();
                    if (!toolCalls.isEmpty()) {
                        List<Map<String, Object>> apiToolCalls = new ArrayList<>();
                        for (ContentBlock.ToolUseContent tc : toolCalls) {
                            Map<String, Object> tcMap = new LinkedHashMap<>();
                            tcMap.put("id", tc.getId());
                            tcMap.put("type", "function");
                            Map<String, Object> fn = new LinkedHashMap<>();
                            fn.put("name", tc.getName());
                            fn.put("arguments", toJsonString(tc.getInput()));
                            tcMap.put("function", fn);
                            apiToolCalls.add(tcMap);
                        }
                        apiMsg.put("tool_calls", apiToolCalls);
                    }
                }
                case TOOL -> {
                    ContentBlock.ToolResultContent tr = msg.getToolResult();
                    if (tr != null) {
                        apiMsg.put("tool_call_id", tr.getToolCallId());
                        apiMsg.put("content", tr.getResult());
                    }
                }
            }
            result.add(apiMsg);
        }
        return result;
    }

    private Map<String, Object> parseArguments(String argumentsStr) {
        if (argumentsStr == null || argumentsStr.trim().isEmpty()) return new HashMap<>();
        try {
            Object parsed = objectMapper.readValue(argumentsStr, Object.class);
            if (parsed instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> map = (Map<String, Object>) parsed;
                return map;
            } else if (parsed instanceof List) {
                Map<String, Object> map = new HashMap<>();
                map.put("_raw_list", parsed);
                return map;
            } else {
                Map<String, Object> map = new HashMap<>();
                map.put("_raw", String.valueOf(parsed));
                return map;
            }
        } catch (Exception e) {
            Map<String, Object> map = new HashMap<>();
            map.put("_raw", argumentsStr);
            return map;
        }
    }

    private Map<String, Object> tryParseAsMap(String data) {
        try {
            Object parsed = objectMapper.readValue(data, Object.class);
            if (parsed instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> map = (Map<String, Object>) parsed;
                return map;
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> safeCastList(Object obj) {
        if (obj instanceof List) return (List<Map<String, Object>>) obj;
        return null;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> safeCastMap(Object obj) {
        if (obj instanceof Map) return (Map<String, Object>) obj;
        return null;
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            throw new RuntimeException("序列化失败", e);
        }
    }

    private static String toJsonString(Map<String, Object> map) {
        try {
            return new ObjectMapper().writeValueAsString(map);
        } catch (Exception e) {
            return "{}";
        }
    }

    // ==================== 内部类 ====================

    private static class ToolCallAccumulator {
        String id;
        String name;
        StringBuilder arguments = new StringBuilder();
    }

    /**
     * LLM 调用结果
     */
    public static class ChatResult {
        public final String text;
        public final List<ToolCall> toolCalls;
        public final String finishReason;

        public ChatResult(String text, List<ToolCall> toolCalls, String finishReason) {
            this.text = text;
            this.toolCalls = toolCalls != null ? toolCalls : Collections.emptyList();
            this.finishReason = finishReason;
        }

        public boolean hasToolCalls() {
            return !toolCalls.isEmpty();
        }
    }

    /**
     * 工具调用
     */
    public static class ToolCall {
        public final String id;
        public final String name;
        public final Map<String, Object> arguments;

        public ToolCall(String id, String name, Map<String, Object> arguments) {
            this.id = id;
            this.name = name;
            this.arguments = arguments;
        }
    }

    /**
     * 工具定义
     */
    public static class ToolDef {
        public final String name;
        public final String description;
        public final Map<String, Object> parameters;

        public ToolDef(String name, String description, Map<String, Object> parameters) {
            this.name = name;
            this.description = description;
            this.parameters = parameters;
        }
    }

    /**
     * 流式增量 chunk
     */
    public static class ChatChunk {
        public final String textDelta;
        public final String toolCallId;
        public final String toolCallName;
        public final String toolCallArgs;
        public final Integer toolCallIndex;
        public final String finishReason;
        public final String error;

        public ChatChunk(String textDelta, String toolCallId, String toolCallName,
                         String toolCallArgs, Integer toolCallIndex,
                         String finishReason, String error) {
            this.textDelta = textDelta;
            this.toolCallId = toolCallId;
            this.toolCallName = toolCallName;
            this.toolCallArgs = toolCallArgs;
            this.toolCallIndex = toolCallIndex;
            this.finishReason = finishReason;
            this.error = error;
        }

        // 兼容旧构造
        public ChatChunk(String textDelta, String toolCallId, String toolCallName,
                         String toolCallArgs, String error) {
            this(textDelta, toolCallId, toolCallName, toolCallArgs, null, null, error);
        }
    }

    // ==================== Builder ====================

    public static Builder builder() {
        return new Builder();
    }

    public static class Builder {
        private OkHttpClient httpClient;
        private String apiUrl;
        private String apiKey;
        private String modelName;
        private Double temperature;
        private boolean stream = true;  // 默认流式，与 agentscope 框架一致

        public Builder httpClient(OkHttpClient v) { this.httpClient = v; return this; }
        public Builder apiUrl(String v) { this.apiUrl = v; return this; }
        public Builder apiKey(String v) { this.apiKey = v; return this; }
        public Builder modelName(String v) { this.modelName = v; return this; }
        public Builder temperature(Double v) { this.temperature = v; return this; }
        /** 是否流式输出，默认 true。与 agentscope 框架 OpenAIChatModel.Builder.stream() 一致。 */
        public Builder stream(boolean v) { this.stream = v; return this; }

        public HarnessChatModel build() {
            if (apiUrl == null || apiUrl.isEmpty()) throw new IllegalArgumentException("apiUrl 不能为空");
            if (apiKey == null || apiKey.isEmpty()) throw new IllegalArgumentException("apiKey 不能为空");
            if (modelName == null || modelName.isEmpty()) throw new IllegalArgumentException("modelName 不能为空");
            return new HarnessChatModel(this);
        }
    }
}
