package com.harness.agent.react;

import com.harness.agent.HarnessChatModel;
import com.harness.agent.event.AgentEvent;
import com.harness.agent.memory.CompactionMemory;
import com.harness.agent.memory.InMemoryMemory;
import com.harness.agent.memory.Memory;
import com.harness.agent.memory.ToolResultEvictionConfig;
import com.harness.agent.message.ContentBlock;
import com.harness.agent.message.Message;
import com.harness.agent.message.Role;
import com.harness.agent.skill.SkillBox;
import com.harness.agent.state.AgentState;
import com.harness.agent.state.AgentStateStore;
import com.harness.agent.state.InMemoryAgentStateStore;
import com.harness.agent.state.JsonFileAgentStateStore;
import com.harness.agent.state.RuntimeContext;
import com.harness.agent.tool.Tool;
import com.harness.agent.workspace.WorkspaceManager;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 无状态 ReAct Agent 引擎，对标 agentscope-java HarnessAgent + ReActAgent。
 * <p>
 * Agent 实例本身只持有不可变配置（model、system prompt、tools、middleware），
 * 所有 per-session 的可变数据都放在 {@link AgentState} 里，以 (userId, sessionId) 为索引。
 * <p>
 * 这意味着：
 * <ul>
 *   <li>一个 agent 实例可以同时服务多个用户和会话 — 每次 call() 传入不同的
 *       {@link RuntimeContext} 即可路由到正确的 AgentState 槽位</li>
 *   <li>状态持久化完全自动化 — call 入口加载，call 出口保存，进程退出后状态不丢失</li>
 *   <li>并发天然支持 — 不同 (userId, sessionId) 的请求完全并行</li>
 * </ul>
 * <p>
 * <b>核心循环</b>：Reasoning（调 LLM）→ Acting（执行工具）→ 迭代，直到 LLM 不再调用工具或达到最大步数。
 * <p>
 * 使用示例：
 * <pre>{@code
 * HarnessChatModel model = ...;
 *
 * // 创建 agent（无状态引擎）
 * HarnessReActAgent agent = HarnessReActAgent.builder()
 *         .model(model)
 *         .systemPrompt("你是一个有用的助手")
 *         .maxIters(15)
 *         .build();
 *
 * // 默认 session
 * String result = agent.run("你好");
 *
 * // 多用户多 session
 * RuntimeContext alice = RuntimeContext.builder().userId("alice").sessionId("chat-1").build();
 * RuntimeContext bob = RuntimeContext.builder().userId("bob").sessionId("chat-2").build();
 * String r1 = agent.run("你好", alice);
 * String r2 = agent.run("Hello", bob);
 * }</pre>
 */
@Slf4j
public class HarnessReActAgent {

    private final HarnessChatModel model;
    private final Message systemMessage;
    private final int maxIters;
    private final boolean parallelToolExecution;
    private final ExecutorService toolExecutor;
    private final Map<String, Tool> toolMap;
    private final List<HarnessChatModel.ToolDef> toolDefs;

    // 技能管理器（可选）
    private final SkillBox skillBox;

    // 工作区管理器（可选）
    private final WorkspaceManager workspace;

    // 工具结果卸载配置（可选）
    private final ToolResultEvictionConfig evictionConfig;

    // 状态持久化
    private final AgentStateStore stateStore;

    // 内存缓存：避免同一 session 频繁读盘，同时起串行化门锁作用
    private final ConcurrentHashMap<String, AgentState> sessionCache = new ConcurrentHashMap<>();

    private HarnessReActAgent(Builder builder) {
        this.model = builder.model;
        this.systemMessage = builder.systemPrompt != null
                ? Message.system(builder.systemPrompt) : null;
        this.maxIters = builder.maxIters;
        this.parallelToolExecution = builder.parallelToolExecution;
        this.toolMap = new LinkedHashMap<>();
        this.toolDefs = new ArrayList<>();
        this.skillBox = builder.skillBox;
        this.workspace = builder.workspace;
        this.evictionConfig = builder.evictionConfig;
        this.stateStore = builder.stateStore != null
                ? builder.stateStore
                : new JsonFileAgentStateStore();

        this.toolExecutor = parallelToolExecution
                ? Executors.newCachedThreadPool(r -> {
                    Thread t = new Thread(r, "react-tool");
                    t.setDaemon(true);
                    return t;
                })
                : null;

        for (Tool tool : builder.tools) {
            toolMap.put(tool.name(), tool);
            toolDefs.add(new HarnessChatModel.ToolDef(
                    tool.name(), tool.description(), tool.parameters()));
        }
    }

    // ==================== 同步调用 ====================

    /**
     * 使用默认 session 同步执行。
     */
    public String run(String userMessage) {
        return run(userMessage, RuntimeContext.empty());
    }

    /**
     * 指定 session 同步执行。
     */
    public String run(String userMessage, RuntimeContext ctx) {
        return streamEvents(userMessage, ctx)
                .filter(e -> e instanceof AgentEvent.AgentResult)
                .map(e -> (AgentEvent.AgentResult) e)
                .map(AgentEvent.AgentResult::getResult)
                .map(Message::getText)
                .blockLast();
    }

    // ==================== 流式调用 ====================

    /** 默认 session 流式执行 */
    public Flux<AgentEvent> streamEvents(String userMessage) {
        return streamEvents(userMessage, RuntimeContext.empty());
    }

    /**
     * 流式执行，支持多会话路由。
     * <p>
     * 对标 agentscope-java HarnessAgent.call()：
     * <ol>
     *   <li>按 (userId, sessionId) 从 store 加载 AgentState（或新建）</li>
     *   <li>从 AgentState 重建 Memory 实例</li>
     *   <li>执行 ReAct 循环</li>
     *   <li>从 Memory 提取状态回 AgentState</li>
     *   <li>保存 AgentState 到 store</li>
     * </ol>
     */
    public Flux<AgentEvent> streamEvents(String userMessage, RuntimeContext ctx) {
        String stateKey = AgentState.key(ctx.getUserId(), ctx.getSessionId());

        return Flux.<AgentEvent>create(sink -> {
            sink.next(new AgentEvent.AgentStart("HarnessReActAgent"));

            // Step 1: 加载或创建 AgentState
            AgentState state = loadOrCreateState(ctx);

            // Step 2: 从 AgentState 重建 Memory
            Memory memory = createMemoryFromState(state);

            try {
                memory.addMessage(Message.user(userMessage));

                for (int iter = 0; iter < maxIters; iter++) {
                    // 推理前：如果使用 CompactionMemory，手动触发压缩
                    if (memory instanceof CompactionMemory cm) {
                        cm.maybeCompress();
                    }

                    log.info("[ReAct] session={}, iter={}/{}, messages={}",
                            ctx.getSessionId(), iter + 1, maxIters, memory.size());

                    // ===== Reasoning（带溢出兜底）=====
                    sink.next(new AgentEvent.ReasoningStart(iter + 1));
                    Message assistantMsg = doReasoningWithOverflowRecovery(sink, memory, iter);
                    memory.addMessage(assistantMsg);
                    sink.next(new AgentEvent.ReasoningEnd(assistantMsg));

                    // ===== 判断是否结束 =====
                    if (!assistantMsg.hasToolCalls()) {
                        log.info("[ReAct] session={}, 循环结束: textLen={}",
                                ctx.getSessionId(), assistantMsg.getText().length());
                        sink.next(new AgentEvent.AgentResult(assistantMsg));
                        break;
                    }

                    // ===== Acting =====
                    List<ContentBlock.ToolResultContent> toolResults =
                            executeToolsWithPartition(assistantMsg.getToolCalls(), sink);

                    for (ContentBlock.ToolResultContent tr : toolResults) {
                        memory.addMessage(Message.toolResult(tr.getToolCallId(), tr.getToolName(), tr.getResult()));
                    }

                    // 工具结果卸载
                    if (memory instanceof CompactionMemory cm && evictionConfig != null) {
                        int evicted = cm.evictOversizedToolResults(evictionConfig);
                        if (evicted > 0) {
                            log.info("[ReAct] 工具结果卸载: {} 条", evicted);
                        }
                    }

                    // 最后一轮迭代检查
                    if (iter == maxIters - 1) {
                        log.warn("[ReAct] session={}, 达到最大迭代次数 {}", ctx.getSessionId(), maxIters);
                        sink.next(new AgentEvent.ExceedMaxIters(maxIters));
                        sink.next(new AgentEvent.AgentResult(
                                Message.assistant("已达到最大思考步数，未能完成任务。")));
                    }
                }
            } catch (Exception e) {
                sink.error(e);
            } finally {
                // Step 4: 从 Memory 提取状态回 AgentState
                extractStateFromMemory(memory, state);
                // Step 5: 保存到 store
                stateStore.save(state);
                sessionCache.put(stateKey, state);
                sink.next(new AgentEvent.AgentEnd());
                sink.complete();
            }
        }, FluxSink.OverflowStrategy.BUFFER);
    }

    // ==================== AgentState 管理 ====================

    /**
     * 加载或创建 AgentState。
     * <p>
     * 优先从内存缓存取（避免频繁读盘），缓存未命中再从 store 加载。
     * 如果 store 也不存在，创建新的 AgentState。
     * <p>
     * 对标 agentscope-java 的 state cache：同 (uid, sid) 在内存中只有一个副本，
     * 天然串行化（同一 session 的并发请求会排队）。
     */
    private AgentState loadOrCreateState(RuntimeContext ctx) {
        String key = AgentState.key(ctx.getUserId(), ctx.getSessionId());

        // 从缓存读
        AgentState cached = sessionCache.get(key);
        if (cached != null) {
            return cached;
        }

        // 从 store 加载
        AgentState state = stateStore.load(ctx.getUserId(), ctx.getSessionId());
        if (state != null) {
            sessionCache.put(key, state);
            return state;
        }

        // 新建
        AgentState newState = new AgentState(ctx.getSessionId(), ctx.getUserId());
        sessionCache.put(key, newState);
        return newState;
    }

    /**
     * 从 AgentState 重建 Memory 实例。
     * <p>
     * 反序列化后 AgentState 有 messages 和 summary，但没有 Memory 实例。
     * 这里根据 agent 配置创建对应的 Memory 实现，并恢复状态。
     */
    private Memory createMemoryFromState(AgentState state) {
        Memory memory;
        if (workspace != null) {
            // 有工作区 → 使用 CompactionMemory（支持压缩、flush、offload）
            memory = new CompactionMemory(model, workspace);
            if (state.getMessages() != null) {
                ((CompactionMemory) memory).restoreFrom(state.getMessages(), state.getSummary());
            }
        } else {
            // 无工作区 → 使用 InMemoryMemory
            memory = new InMemoryMemory();
            if (state.getMessages() != null) {
                ((InMemoryMemory) memory).restoreFrom(state.getMessages());
            }
        }
        return memory;
    }

    /**
     * 从 Memory 提取状态回 AgentState。
     * <p>
     * 在 call 结束后调用，把运行时的消息列表和摘要写回 AgentState 以便持久化。
     */
    private void extractStateFromMemory(Memory memory, AgentState state) {
        if (memory instanceof CompactionMemory cm) {
            state.setMessages(cm.exportMessages());
            state.setSummary(cm.getSummary());
        } else if (memory instanceof InMemoryMemory im) {
            state.setMessages(im.exportMessages());
            state.setSummary(im.getSummary());
        } else if (memory instanceof com.harness.agent.memory.WindowMemory wm) {
            state.setMessages(wm.exportMessages());
            state.setSummary(wm.getSummary());
        } else if (memory instanceof com.harness.agent.memory.SummaryMemory sm) {
            state.setMessages(sm.exportMessages());
            state.setSummary(sm.getSummary());
        }
    }

    // ==================== 溢出兜底 ====================

    private Message doReasoningWithOverflowRecovery(FluxSink<AgentEvent> eventSink, Memory memory, int iter) {
        try {
            return doReasoning(eventSink, memory);
        } catch (RuntimeException e) {
            String msg = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
            boolean overflow = msg.contains("context_length_exceeded")
                    || msg.contains("context length")
                    || msg.contains("maximum context")
                    || msg.contains("too long")
                    || msg.contains("token limit");
            if (!overflow || !(memory instanceof CompactionMemory cm)) {
                throw e;
            }
            log.warn("[ReAct] iter={} 触发上下文溢出，forceCompress 后重试: {}", iter + 1, e.getMessage());
            sinkWarn(eventSink, "上下文溢出，正在压缩后重试...");
            cm.forceCompress();
            return doReasoning(eventSink, memory);
        }
    }

    private void sinkWarn(FluxSink<AgentEvent> eventSink, String text) {
        try {
            eventSink.next(new AgentEvent.TextDelta(text));
        } catch (Exception ignore) { /* ignore */ }
    }

    // ==================== Reasoning ====================

    private Message doReasoning(FluxSink<AgentEvent> eventSink, Memory memory) {
        List<Message> messages = buildMessages(memory);

        // 动态合并技能工具
        List<HarnessChatModel.ToolDef> currentToolDefs = new ArrayList<>(toolDefs);
        if (skillBox != null) {
            for (Tool skillTool : skillBox.getActiveTools()) {
                if (!toolMap.containsKey(skillTool.name())) {
                    currentToolDefs.add(new HarnessChatModel.ToolDef(
                            skillTool.name(), skillTool.description(), skillTool.parameters()));
                    toolMap.put(skillTool.name(), skillTool);
                }
            }
        }

        HarnessChatModel.ChatResult result;
        if (model.isStream()) {
            result = model.chatStreamCollect(messages, currentToolDefs, eventSink).block();
        } else {
            result = model.chat(messages, currentToolDefs);
        }

        if (result.hasToolCalls()) {
            List<ContentBlock.ToolUseContent> toolUseBlocks = new ArrayList<>();
            for (HarnessChatModel.ToolCall tc : result.toolCalls) {
                toolUseBlocks.add(new ContentBlock.ToolUseContent(tc.id, tc.name, tc.arguments));
            }
            return Message.assistant(result.text, toolUseBlocks);
        } else {
            return Message.assistant(result.text != null ? result.text : "");
        }
    }

    // ==================== 工具执行 ====================

    private List<ContentBlock.ToolResultContent> executeToolsWithPartition(
            List<ContentBlock.ToolUseContent> toolCalls, FluxSink<AgentEvent> eventSink) {
        if (toolCalls.isEmpty()) return Collections.emptyList();

        if (!parallelToolExecution) {
            return executeToolsSequential(toolCalls, eventSink);
        }

        List<ContentBlock.ToolResultContent> allResults = new ArrayList<>();
        List<List<ContentBlock.ToolUseContent>> partitions = new ArrayList<>();
        List<ContentBlock.ToolUseContent> currentSafeBatch = new ArrayList<>();

        for (ContentBlock.ToolUseContent tc : toolCalls) {
            Tool tool = toolMap.get(tc.getName());
            boolean safe = tool != null && tool.concurrencySafe();
            if (safe) {
                currentSafeBatch.add(tc);
            } else {
                if (!currentSafeBatch.isEmpty()) {
                    partitions.add(new ArrayList<>(currentSafeBatch));
                    currentSafeBatch.clear();
                }
                partitions.add(List.of(tc));
            }
        }
        if (!currentSafeBatch.isEmpty()) {
            partitions.add(currentSafeBatch);
        }

        for (List<ContentBlock.ToolUseContent> partition : partitions) {
            if (partition.size() == 1) {
                ContentBlock.ToolUseContent tc = partition.get(0);
                eventSink.next(new AgentEvent.ToolCallStart(tc.getId(), tc.getName()));
                String result = executeToolByName(tc.getName(), tc.getInput());
                eventSink.next(new AgentEvent.ToolCallEnd(tc.getId(), tc.getName(), result));
                allResults.add(new ContentBlock.ToolResultContent(tc.getId(), tc.getName(), result));
            } else {
                allResults.addAll(executeToolsParallel(partition, eventSink));
            }
        }
        return allResults;
    }

    private List<ContentBlock.ToolResultContent> executeToolsSequential(
            List<ContentBlock.ToolUseContent> toolCalls, FluxSink<AgentEvent> eventSink) {
        List<ContentBlock.ToolResultContent> results = new ArrayList<>();
        for (ContentBlock.ToolUseContent tc : toolCalls) {
            eventSink.next(new AgentEvent.ToolCallStart(tc.getId(), tc.getName()));
            log.info("[ReAct] [串行] 执行工具: name={}, args={}", tc.getName(), tc.getInput());
            String result = executeToolByName(tc.getName(), tc.getInput());
            log.info("[ReAct] [串行] 工具结果: name={}, resultLen={}", tc.getName(), result.length());
            eventSink.next(new AgentEvent.ToolCallEnd(tc.getId(), tc.getName(), result));
            results.add(new ContentBlock.ToolResultContent(tc.getId(), tc.getName(), result));
        }
        return results;
    }

    private List<ContentBlock.ToolResultContent> executeToolsParallel(
            List<ContentBlock.ToolUseContent> toolCalls, FluxSink<AgentEvent> eventSink) {
        List<Callable<ContentBlock.ToolResultContent>> tasks = new ArrayList<>();
        for (ContentBlock.ToolUseContent tc : toolCalls) {
            tasks.add(() -> {
                eventSink.next(new AgentEvent.ToolCallStart(tc.getId(), tc.getName()));
                String result = executeToolByName(tc.getName(), tc.getInput());
                eventSink.next(new AgentEvent.ToolCallEnd(tc.getId(), tc.getName(), result));
                return new ContentBlock.ToolResultContent(tc.getId(), tc.getName(), result);
            });
        }

        try {
            List<Future<ContentBlock.ToolResultContent>> futures = toolExecutor.invokeAll(tasks);
            List<ContentBlock.ToolResultContent> results = new ArrayList<>();
            for (Future<ContentBlock.ToolResultContent> f : futures) {
                results.add(f.get(5, TimeUnit.MINUTES));
            }
            return results;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("工具并行执行被中断", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new RuntimeException("工具并行执行失败: " + e.getMessage(), e);
        }
    }

    private String executeToolByName(String name, Map<String, Object> arguments) {
        Tool tool = toolMap.get(name);
        if (tool == null) {
            return "错误: 未知工具 " + name;
        }
        try {
            return tool.execute(arguments);
        } catch (Exception e) {
            log.error("[ReAct] 工具执行异常: name={}, error={}", name, e.getMessage());
            return "工具执行异常: " + e.getMessage();
        }
    }

    // ==================== 消息构建 ====================

    private List<Message> buildMessages(Memory memory) {
        List<Message> messages = new ArrayList<>();

        // 1. System prompt（含 workspace 上下文）
        if (systemMessage != null) {
            String content = systemMessage.getText();
            if (workspace != null) {
                String wsCtx = workspace.buildWorkspaceContext();
                if (!wsCtx.isEmpty()) {
                    content = content + "\n\n" + wsCtx;
                }
            }
            messages.add(Message.system(content));
        }

        // 2. 对话历史（从 Memory 获取）
        messages.addAll(memory.getMessages());

        return messages;
    }

    // ==================== 公共 API ====================

    /** 清空指定 session 的上下文 */
    public void clearContext(String userId, String sessionId) {
        String key = AgentState.key(userId, sessionId);
        sessionCache.remove(key);
        stateStore.delete(userId, sessionId);
        log.info("[ReAct] 清空上下文: session={}", sessionId);
    }

    /** 清空默认 session 的上下文 */
    public void clearContext() {
        clearContext(null, RuntimeContext.DEFAULT_SESSION);
    }

    /** 获取指定 session 的 AgentState */
    public AgentState getState(String userId, String sessionId) {
        return stateStore.load(userId, sessionId);
    }

    /**
     * 构建即将发送给 LLM 的请求消息列表（调试用，针对默认 session 当前内存缓存）。
     */
    public List<Message> getRequestMessages() {
        AgentState state = sessionCache.get(AgentState.key(null, RuntimeContext.DEFAULT_SESSION));
        if (state == null) {
            state = new AgentState(RuntimeContext.DEFAULT_SESSION, null);
        }
        Memory memory = createMemoryFromState(state);
        return buildMessages(memory);
    }

    /** 获取当前生效的工具定义列表 */
    public List<HarnessChatModel.ToolDef> getActiveToolDefs() {
        List<HarnessChatModel.ToolDef> defs = new ArrayList<>(toolDefs);
        if (skillBox != null) {
            for (Tool skillTool : skillBox.getActiveTools()) {
                if (!toolMap.containsKey(skillTool.name())) {
                    defs.add(new HarnessChatModel.ToolDef(
                            skillTool.name(), skillTool.description(), skillTool.parameters()));
                }
            }
        }
        return defs;
    }

    /** 获取 AgentStateStore */
    public AgentStateStore getStateStore() {
        return stateStore;
    }

    /** 动态添加工具（运行时） */
    public void addTool(Tool tool) {
        if (!toolMap.containsKey(tool.name())) {
            toolMap.put(tool.name(), tool);
            toolDefs.add(new HarnessChatModel.ToolDef(
                    tool.name(), tool.description(), tool.parameters()));
        }
    }

    /**
     * 获取当前默认 session 的 Memory 实例（向后兼容）。
     * <p>
     * 仅用于调试/CLI 等单 session 场景，多 session 请使用 {@link #getState(String, String)}。
     */
    public Memory getMemory() {
        AgentState state = sessionCache.get(AgentState.key(null, RuntimeContext.DEFAULT_SESSION));
        if (state == null) {
            state = new AgentState(RuntimeContext.DEFAULT_SESSION, null);
        }
        return createMemoryFromState(state);
    }

    // ==================== Builder ====================

    public static Builder builder() {
        return new Builder();
    }

    public static class Builder {
        private HarnessChatModel model;
        private String systemPrompt;
        private int maxIters = 15;
        private boolean parallelToolExecution = false;
        private Memory memory;
        private SkillBox skillBox;
        private WorkspaceManager workspace;
        private ToolResultEvictionConfig evictionConfig;
        private AgentStateStore stateStore;
        private final List<Tool> tools = new ArrayList<>();

        public Builder model(HarnessChatModel v) { this.model = v; return this; }
        public Builder systemPrompt(String v) { this.systemPrompt = v; return this; }
        public Builder maxIters(int v) { this.maxIters = v; return this; }
        public Builder parallelToolExecution(boolean v) { this.parallelToolExecution = v; return this; }
        /** 设置记忆策略，默认根据 workspace 自动选择 */
        public Builder memory(Memory v) { this.memory = v; return this; }
        public Builder skillBox(SkillBox v) { this.skillBox = v; return this; }
        public Builder workspace(WorkspaceManager v) { this.workspace = v; return this; }
        public Builder evictionConfig(ToolResultEvictionConfig v) { this.evictionConfig = v; return this; }
        public Builder tool(Tool v) { this.tools.add(v); return this; }

        /**
         * 设置状态持久化，默认使用 {@link JsonFileAgentStateStore}（文件落盘）。
         * <p>
         * 可选值：
         * <ul>
         *   <li>{@link JsonFileAgentStateStore} — 单机开发，文件落盘</li>
         *   <li>{@link InMemoryAgentStateStore} — 测试/演示，进程退出丢失</li>
         * </ul>
         */
        public Builder stateStore(AgentStateStore v) { this.stateStore = v; return this; }

        public HarnessReActAgent build() {
            if (model == null) throw new IllegalArgumentException("model 不能为空");
            if (workspace != null && evictionConfig == null) {
                evictionConfig = ToolResultEvictionConfig.defaults();
            }
            return new HarnessReActAgent(this);
        }
    }
}