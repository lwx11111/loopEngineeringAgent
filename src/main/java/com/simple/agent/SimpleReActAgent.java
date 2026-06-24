package com.simple.agent;

import com.simple.agent.event.AgentEvent;
import com.simple.agent.memory.CompactionMemory;
import com.simple.agent.memory.InMemoryMemory;
import com.simple.agent.memory.Memory;
import com.simple.agent.message.ContentBlock;
import com.simple.agent.message.Message;
import com.simple.agent.message.Role;
import com.simple.agent.skill.SimpleSkillBox;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.publisher.Mono;

import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;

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
public class SimpleReActAgent {

    private final SimpleChatModel model;
    private final Message systemMessage;
    private final int maxIters;
    private final boolean parallelToolExecution;
    private final ExecutorService toolExecutor;
    private final Map<String, SimpleTool> toolMap;
    private final List<SimpleChatModel.ToolDef> toolDefs;

    // 对话上下文，通过 Memory 接口管理，支持不同记忆策略
    private final Memory memory;

    // 技能管理器（可选）
    private final SimpleSkillBox skillBox;

    private SimpleReActAgent(Builder builder) {
        this.model = builder.model;
        this.systemMessage = builder.systemPrompt != null
                ? Message.system(builder.systemPrompt) : null;
        this.maxIters = builder.maxIters;
        this.parallelToolExecution = builder.parallelToolExecution;
        this.toolMap = new LinkedHashMap<>();
        this.toolDefs = new ArrayList<>();
        this.memory = builder.memory != null ? builder.memory : new InMemoryMemory();
        this.skillBox = builder.skillBox;

        this.toolExecutor = parallelToolExecution
                ? Executors.newCachedThreadPool(r -> {
                    Thread t = new Thread(r, "simple-react-tool");
                    t.setDaemon(true);
                    return t;
                })
                : null;

        for (SimpleTool tool : builder.tools) {
            toolMap.put(tool.name(), tool);
            toolDefs.add(new SimpleChatModel.ToolDef(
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
            sink.next(new AgentEvent.AgentStart("SimpleReActAgent"));

            try {
                memory.addMessage(Message.user(userMessage));

                for (int iter = 0; iter < maxIters; iter++) {
                    // 推理前：如果使用 CompactionMemory，手动触发压缩
                    // 参考框架 CompactionMiddleware.onReasoning()，只在推理前触发
                    // 此时上一轮的 tool call + tool result 配对完整，可以安全压缩
                    if (memory instanceof CompactionMemory cm) {
                        cm.maybeCompress();
                    }

                    log.info("[ReAct] 迭代 {}/{}, 上下文消息数={}", iter + 1, maxIters, memory.size());

                    // ===== Reasoning =====
                    sink.next(new AgentEvent.ReasoningStart(iter + 1));
                    Message assistantMsg = doReasoning(sink);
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
     * 推理阶段：调 LLM，支持流式推送文本增量
     */
    private Message doReasoning(FluxSink<AgentEvent> eventSink) {
        List<Message> messages = buildMessages();

        // 动态合并技能工具到 toolDefs
        List<SimpleChatModel.ToolDef> currentToolDefs = new ArrayList<>(toolDefs);
        if (skillBox != null) {
            for (SimpleTool skillTool : skillBox.getActiveTools()) {
                if (!toolMap.containsKey(skillTool.name())) {
                    currentToolDefs.add(new SimpleChatModel.ToolDef(
                            skillTool.name(), skillTool.description(), skillTool.parameters()));
                    // 同时注册到 toolMap 以便执行
                    toolMap.put(skillTool.name(), skillTool);
                }
            }
        }

        SimpleChatModel.ChatResult result;
        if (model.isStream()) {
            result = model.chatStreamCollect(messages, currentToolDefs, eventSink).block();
        } else {
            result = model.chat(messages, currentToolDefs);
        }

        // 构建助手消息
        if (result.hasToolCalls()) {
            List<ContentBlock.ToolUseContent> toolUseBlocks = new ArrayList<>();
            for (SimpleChatModel.ToolCall tc : result.toolCalls) {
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
            SimpleTool tool = toolMap.get(tc.getName());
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
        SimpleTool tool = toolMap.get(name);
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
    public void addTool(SimpleTool tool) {
        if (!toolMap.containsKey(tool.name())) {
            toolMap.put(tool.name(), tool);
            toolDefs.add(new SimpleChatModel.ToolDef(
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

    // ==================== Builder ====================

    public static Builder builder() {
        return new Builder();
    }

    public static class Builder {
        private SimpleChatModel model;
        private String systemPrompt;
        private int maxIters = 10;
        private boolean parallelToolExecution = false;
        private Memory memory;
        private SimpleSkillBox skillBox;
        private final List<SimpleTool> tools = new ArrayList<>();

        public Builder model(SimpleChatModel v) { this.model = v; return this; }
        public Builder systemPrompt(String v) { this.systemPrompt = v; return this; }
        public Builder maxIters(int v) { this.maxIters = v; return this; }
        public Builder parallelToolExecution(boolean v) { this.parallelToolExecution = v; return this; }
        /** 设置记忆策略，默认 InMemoryMemory。可选 WindowMemory、SummaryMemory 等。 */
        public Builder memory(Memory v) { this.memory = v; return this; }
        /** 设置技能管理器 */
        public Builder skillBox(SimpleSkillBox v) { this.skillBox = v; return this; }
        public Builder tool(SimpleTool v) { this.tools.add(v); return this; }

        public SimpleReActAgent build() {
            if (model == null) throw new IllegalArgumentException("model 不能为空");
            return new SimpleReActAgent(this);
        }
    }
}
