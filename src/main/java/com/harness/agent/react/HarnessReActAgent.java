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
import com.harness.agent.tool.Tool;
import com.harness.agent.workspace.WorkspaceManager;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;

import java.util.*;
import java.util.concurrent.*;

/**
 * 简单的 ReAct Agent 实现。
 * <p>
 * 核心循环：Reasoning（调 LLM）→ Acting（执行工具）→ 迭代，直到 LLM 不再调用工具或达到最大步数。
 * <p>
 * 支持两种调用方式：
 * - {@link #run(String)}: 同步阻塞，返回最终文本
 * - {@link #streamEvents(String)}: Reactor 流式，实时推送 AgentEvent
 *
 * <pre>{@code
 * // 同步调用
 * String result = agent.run("请读取文件");
 *
 * // 流式调用
 * agent.streamEvents("请读取文件")
 *     .filter(e -> e instanceof AgentEvent.TextDelta)
 *     .subscribe(e -> System.out.print(((AgentEvent.TextDelta) e).getDelta()));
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

    // 对话上下文，通过 Memory 接口管理，支持不同记忆策略
    private final Memory memory;

    // 技能管理器（可选）
    private final SkillBox skillBox;

    // 工作区管理器（可选，注入 AGENTS.md + KNOWLEDGE.md + MEMORY.md）
    private final WorkspaceManager workspace;

    // 工具结果卸载配置（可选，仅在 memory 为 CompactionMemory 时生效）
    private final ToolResultEvictionConfig evictionConfig;

    private HarnessReActAgent(Builder builder) {
        this.model = builder.model;
        this.systemMessage = builder.systemPrompt != null
                ? Message.system(builder.systemPrompt) : null;
        this.maxIters = builder.maxIters;
        this.parallelToolExecution = builder.parallelToolExecution;
        this.toolMap = new LinkedHashMap<>();
        this.toolDefs = new ArrayList<>();
        this.memory = builder.memory != null ? builder.memory : new InMemoryMemory();
        this.skillBox = builder.skillBox;
        this.workspace = builder.workspace;
        this.evictionConfig = builder.evictionConfig;

        this.toolExecutor = parallelToolExecution
                ? Executors.newCachedThreadPool(r -> {
                    Thread t = new Thread(r, "simple-react-tool");
                    t.setDaemon(true);
                    return t;
                })
                : null;

        for (Tool tool : builder.tools) {
            toolMap.put(tool.name(), tool);
            toolDefs.add(new HarnessChatModel.ToolDef(
                    tool.name(),
                    tool.description(),
                    tool.parameters()
            ));
        }
    }

    // ==================== 同步调用 ====================

    /**
     * 同步执行，返回最终文本回复。
     */
    public String run(String userMessage) {
        return streamEvents(userMessage)
                .filter(e -> e instanceof AgentEvent.AgentResult)
                .map(e -> (AgentEvent.AgentResult) e)
                .map(AgentEvent.AgentResult::getResult)
                .map(Message::getText)
                .blockLast();
    }

    // ==================== 流式调用 ====================

    /**
     * 流式执行，返回 Flux<AgentEvent>，实时推送执行过程。
     * <p>
     * 与 agentscope 框架的 ReActAgent.streamEvents() 一致，通过 FluxSink 推送事件：
     * - AGENT_START: Agent 开始
     * - REASONING_START/END: 每轮推理
     * - TEXT_DELTA: 文本增量（流式输出时实时推送）
     * - TOOL_CALL_START/END: 工具调用
     * - AGENT_RESULT: 最终结果
     * - AGENT_END: Agent 结束
     */
    public Flux<AgentEvent> streamEvents(String userMessage) {
        return Flux.<AgentEvent>create(sink -> {
            sink.next(new AgentEvent.AgentStart("HarnessReActAgent"));

            try {
                memory.addMessage(Message.user(userMessage));

                for (int iter = 0; iter < maxIters; iter++) {
                    // 推理前：如果使用 CompactionMemory，手动触发压缩
                    // 对标 agentscope-java CompactionMiddleware.onReasoning()，只在推理前触发
                    // 此时上一轮的 tool call + tool result 配对完整，可以安全压缩
                    if (memory instanceof CompactionMemory cm) {
                        cm.maybeCompress();
                    }

                    log.info("[ReAct] 迭代 {}/{}, 上下文消息数={}", iter + 1, maxIters, memory.size());

                    // ===== Reasoning（带溢出兜底）=====
                    // 对标 agentscope-java recoverFromOverflow：
                    // 如果 LLM 返回 context_length_exceeded，先 forceCompress 一次再重试
                    sink.next(new AgentEvent.ReasoningStart(iter + 1));
                    Message assistantMsg = doReasoningWithOverflowRecovery(sink, iter);
                    memory.addMessage(assistantMsg);
                    sink.next(new AgentEvent.ReasoningEnd(assistantMsg));

                    // ===== 判断是否结束 =====
                    if (!assistantMsg.hasToolCalls()) {
                        log.info("[ReAct] 循环结束: textLen={}", assistantMsg.getText().length());
                        sink.next(new AgentEvent.AgentResult(assistantMsg));
                        break;
                    }

                    // ===== Acting =====
                    List<ContentBlock.ToolResultContent> toolResults =
                            executeToolsWithPartition(assistantMsg.getToolCalls(), sink);

                    for (ContentBlock.ToolResultContent tr : toolResults) {
                        memory.addMessage(Message.toolResult(tr.getToolCallId(), tr.getToolName(), tr.getResult()));
                    }

                    // 工具结果卸载：对大结果做 offload，保留首尾预览 + 路径
                    // 对标 agentscope-java ToolResultEvictionMiddleware（在工具执行后触发）
                    if (memory instanceof CompactionMemory cm && evictionConfig != null) {
                        int evicted = cm.evictOversizedToolResults(evictionConfig);
                        if (evicted > 0) {
                            log.info("[ReAct] 工具结果卸载: {} 条", evicted);
                        }
                    }

                    // 最后一轮迭代检查
                    if (iter == maxIters - 1) {
                        log.warn("[ReAct] 达到最大迭代次数 {}", maxIters);
                        sink.next(new AgentEvent.ExceedMaxIters(maxIters));
                        sink.next(new AgentEvent.AgentResult(Message.assistant("已达到最大思考步数，未能完成任务。")));
                    }
                }
            } catch (Exception e) {
                sink.error(e);
            } finally {
                sink.next(new AgentEvent.AgentEnd());
                sink.complete();
            }
        }, FluxSink.OverflowStrategy.BUFFER);
    }

    /**
     * 推理 + 溢出兜底：捕获 context_length_exceeded 后调 forceCompress 重试一次。
     * <p>
     * 对标 agentscope-java recoverFromOverflow：
     * <ol>
     *   <li>第一次推理，正常路径</li>
     *   <li>如果抛出 context_length_exceeded 异常，调 {@link CompactionMemory#forceCompress()}</li>
     *   <li>重试一次推理</li>
     * </ol>
     * 第二次仍失败则抛出，agent 循环终止。
     */
    private Message doReasoningWithOverflowRecovery(FluxSink<AgentEvent> eventSink, int iter) {
        try {
            return doReasoning(eventSink);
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
            log.warn("[ReAct] 迭代 {} 触发上下文溢出，调用 forceCompress 后重试一次: {}", iter + 1, e.getMessage());
            sinkWarn(eventSink, "上下文溢出，正在压缩后重试...");
            cm.forceCompress();
            // 重试一次
            return doReasoning(eventSink);
        }
    }

    /** 向 eventSink 推送一条文本提示（不进 memory，仅用于 UI 反馈） */
    private void sinkWarn(FluxSink<AgentEvent> eventSink, String text) {
        try {
            eventSink.next(new AgentEvent.TextDelta(text));
        } catch (Exception ignore) {
            // ignore
        }
    }

    /**
     * 推理阶段：调 LLM，支持流式推送文本增量
     */
    private Message doReasoning(FluxSink<AgentEvent> eventSink) {
        List<Message> messages = buildMessages();

        // 动态合并技能工具到 toolDefs
        List<HarnessChatModel.ToolDef> currentToolDefs = new ArrayList<>(toolDefs);
        if (skillBox != null) {
            for (Tool skillTool : skillBox.getActiveTools()) {
                if (!toolMap.containsKey(skillTool.name())) {
                    currentToolDefs.add(new HarnessChatModel.ToolDef(
                            skillTool.name(), skillTool.description(), skillTool.parameters()));
                    // 同时注册到 toolMap 以便执行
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

        // 构建助手消息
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

    /**
     * 按并发安全性分区执行工具，推送事件
     */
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
                List<ContentBlock.ToolResultContent> batchResults = executeToolsParallel(partition, eventSink);
                allResults.addAll(batchResults);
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
                log.info("[ReAct] [并行] 执行工具: name={}, args={}", tc.getName(), tc.getInput());
                String result = executeToolByName(tc.getName(), tc.getInput());
                log.info("[ReAct] [并行] 工具完成: name={}, resultLen={}", tc.getName(), result.length());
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
            String error = "工具不存在: " + name;
            log.error("[ReAct] {}", error);
            return error;
        }
        try {
            return tool.execute(arguments);
        } catch (Exception e) {
            String error = "工具执行失败: " + e.getMessage();
            log.error("[ReAct] {}", error, e);
            return error;
        }
    }

    private List<Message> buildMessages() {
        List<Message> memoryMessages = memory.getMessages();

        // 将 memory 中的 system 消息合并到 agent 的 system prompt 中
        // 避免 system 消息出现在对话中间导致 API 报错
        StringBuilder systemContent = new StringBuilder();
        if (systemMessage != null) {
            systemContent.append(systemMessage.getText());
        }

        // 注入 WorkspaceManager 上下文（AGENTS.md + KNOWLEDGE.md + MEMORY.md）
        if (workspace != null) {
            String workspaceContext = workspace.buildWorkspaceContext();
            if (!workspaceContext.isBlank()) {
                if (!systemContent.isEmpty()) systemContent.append("\n\n");
                systemContent.append(workspaceContext);
            }
        }

        for (Message m : memoryMessages) {
            if (m.getRole() == Role.SYSTEM) {
                if (!systemContent.isEmpty()) systemContent.append("\n\n");
                systemContent.append(m.getText());
            }
        }
        // 注入技能系统提示
        if (skillBox != null) {
            String skillPrompt = skillBox.getSkillSystemPrompt();
            if (!skillPrompt.isEmpty()) {
                if (!systemContent.isEmpty()) systemContent.append("\n\n");
                systemContent.append(skillPrompt);
            }
        }

        List<Message> messages = new ArrayList<>();
        if (!systemContent.isEmpty()) {
            messages.add(Message.system(systemContent.toString()));
        }
        // 只添加非 system 消息
        for (Message m : memoryMessages) {
            if (m.getRole() != Role.SYSTEM) {
                messages.add(m);
            }
        }
        return messages;
    }

    public void clearContext() {
        memory.clear();
    }

    /**
     * 动态添加工具（运行时注册）
     */
    public void addTool(Tool tool) {
        if (!toolMap.containsKey(tool.name())) {
            toolMap.put(tool.name(), tool);
            toolDefs.add(new HarnessChatModel.ToolDef(
                    tool.name(), tool.description(), tool.parameters()));
        }
    }

    public List<Message> getContext() {
        return memory.getMessages();
    }

    /**
     * 获取 Memory 实例（可用于检查类型或直接操作）
     */
    public Memory getMemory() {
        return memory;
    }

    /**
     * 构建即将发送给 LLM 的请求消息列表（含合并后的 system prompt）。
     * <p>
     * 用于 CLI/调试场景：在 ReasoningStart 事件后调用此方法，可获取与
     * {@link HarnessChatModel#chat} 实际入参一致的消息列表，便于序列化为 JSON 观察。
     */
    public List<Message> getRequestMessages() {
        return buildMessages();
    }

    /**
     * 获取当前生效的工具定义列表（含动态加载的技能工具）。
     */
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

    // ==================== Builder ====================

    public static Builder builder() {
        return new Builder();
    }

    public static class Builder {
        private HarnessChatModel model;
        private String systemPrompt;
        private int maxIters = 10;
        private boolean parallelToolExecution = false;
        private Memory memory;
        private SkillBox skillBox;
        private WorkspaceManager workspace;
        private ToolResultEvictionConfig evictionConfig;
        private final List<Tool> tools = new ArrayList<>();

        public Builder model(HarnessChatModel v) { this.model = v; return this; }
        public Builder systemPrompt(String v) { this.systemPrompt = v; return this; }
        public Builder maxIters(int v) { this.maxIters = v; return this; }
        public Builder parallelToolExecution(boolean v) { this.parallelToolExecution = v; return this; }
        /** 设置记忆策略，默认 InMemoryMemory。可选 WindowMemory、SummaryMemory 等。 */
        public Builder memory(Memory v) { this.memory = v; return this; }
        /** 设置技能管理器 */
        public Builder skillBox(SkillBox v) { this.skillBox = v; return this; }
        /** 设置工作区管理器，自动注入 AGENTS.md + KNOWLEDGE.md + MEMORY.md */
        public Builder workspace(WorkspaceManager v) { this.workspace = v; return this; }
        /**
         * 设置工具结果卸载配置（仅在 memory 为 CompactionMemory 时生效）。
         * <p>
         * 对标 agentscope-java ToolResultEvictionMiddleware：工具结果超过 maxChars 时，
         * 全文写入 offload 目录，上下文中只保留首尾预览 + 路径。
         * 不调用此方法时默认使用 {@link ToolResultEvictionConfig#defaults()}。
         */
        public Builder evictionConfig(ToolResultEvictionConfig v) { this.evictionConfig = v; return this; }
        public Builder tool(Tool v) { this.tools.add(v); return this; }

        public HarnessReActAgent build() {
            if (model == null) throw new IllegalArgumentException("model 不能为空");
            // 默认行为：如果设置了 workspace 但没设 memory，自动构造一个默认 CompactionMemory
            if (memory == null && workspace != null) {
                memory = new CompactionMemory(model, workspace);
                if (evictionConfig == null) {
                    evictionConfig = ToolResultEvictionConfig.defaults();
                }
            }
            return new HarnessReActAgent(this);
        }
    }
}
