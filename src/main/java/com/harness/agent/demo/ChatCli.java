package com.harness.agent.demo;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.harness.agent.HarnessChatModel;
import com.harness.agent.event.AgentEvent;
import com.harness.agent.message.Message;
import com.harness.agent.model.ModelConfig;
import com.harness.agent.react.HarnessReActAgent;
import com.harness.agent.workspace.WorkspaceManager;

import java.util.List;
import java.util.Scanner;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 命令行聊天测试类，用于和 HarnessReActAgent 交互式对话。
 * <p>
 * 每轮对话会打印：
 * <ul>
 *   <li><b>请求 JSON</b>：即将发给 LLM 的消息列表 + 工具定义（在 ReasoningStart 后打印）</li>
 *   <li><b>响应 JSON</b>：LLM 返回的助手消息（在 ReasoningEnd 后打印）</li>
 *   <li><b>工具调用</b>：每次工具执行的入参和结果</li>
 *   <li><b>流式文本</b>：模型实时输出的文本增量</li>
 * </ul>
 * <p>
 * 用法：
 * <pre>
 * # 默认（无工作区，无压缩记忆）
 * mvn compile exec:java -Dexec.mainClass=com.harness.agent.demo.ChatCli
 *
 * # 启用工作区 + 压缩记忆（推荐，可观察记忆/压缩效果）
 * mvn compile exec:java -Dexec.mainClass=com.harness.agent.demo.ChatCli -Dcli.workspace=true
 *
 * # 自定义工作区路径
 * mvn compile exec:java -Dexec.mainClass=com.harness.agent.demo.ChatCli -Dcli.workspace=true -Dcli.workspacePath=/tmp/my-ws
 * </pre>
 * <p>
 * 配置模型 API Key：参考 {@link ModelConfig}，通过环境变量或 loop-agent.properties 设置。
 * <p>
 * 交互命令：
 * <ul>
 *   <li>{@code /exit} 或 {@code /quit} — 退出</li>
 *   <li>{@code /clear} — 清空对话上下文</li>
 *   <li>{@code /memory} — 打印当前 MEMORY.md 内容</li>
 *   <li>{@code /context} — 打印当前上下文消息数和摘要状态</li>
 *   <li>{@code /json off} / {@code /json on} — 关闭/开启 JSON 打印（默认开启）</li>
 * </ul>
 */
public class ChatCli {

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);

    static {
        // 用 mixin 屏蔽 Message 的便捷 getter（toolCalls/toolResults/toolResult/text），
        // 让 JSON 只保留 role + contentBlocks，与 OpenAI API 格式接近，输出更干净。
        JSON.addMixIn(Message.class, MessageMixin.class);
    }

    /** Mixin：忽略 Message 上冗余的便捷方法，只保留 role + contentBlocks + metadata。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties({"toolCalls", "toolResults", "toolResult", "text", "empty"})
    public interface MessageMixin {
        @JsonIgnore
        List<?> getToolCalls();
        @JsonIgnore
        List<?> getToolResults();
        @JsonIgnore
        Object getToolResult();
        @JsonIgnore
        String getText();
    }

    private final HarnessReActAgent agent;
    private final WorkspaceManager workspace;
    private final boolean jsonVisible;

    private ChatCli(HarnessReActAgent agent, WorkspaceManager workspace, boolean jsonVisible) {
        this.agent = agent;
        this.workspace = workspace;
        this.jsonVisible = jsonVisible;
    }

    // ==================== 主循环 ====================

    private void run() {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("HarnessReActAgent CLI  (输入 /exit 退出, /help 查看命令)");
        System.out.println("JSON 打印: " + (jsonVisible ? "ON" : "OFF"));
        if (workspace != null) {
            System.out.println("工作区: " + workspace.getWorkspace());
        }
        System.out.println("=".repeat(60));

        Scanner scanner = new Scanner(System.in);
        boolean jsonOn = jsonVisible;

        while (true) {
            System.out.print("\n你> ");
            if (!scanner.hasNextLine()) break;
            String line = scanner.nextLine().trim();

            if (line.isEmpty()) continue;
            if (line.equals("/exit") || line.equals("/quit")) {
                System.out.println("再见");
                break;
            }
            if (line.equals("/help")) {
                printHelp();
                continue;
            }
            if (line.equals("/clear")) {
                agent.clearContext();
                System.out.println("(上下文已清空)");
                continue;
            }
            if (line.equals("/memory")) {
                printMemory();
                continue;
            }
            if (line.equals("/context")) {
                printContext();
                continue;
            }
            if (line.startsWith("/json ")) {
                jsonOn = line.substring(6).trim().equalsIgnoreCase("on");
                System.out.println("(JSON 打印: " + (jsonOn ? "ON" : "OFF") + ")");
                continue;
            }

            // 跑一轮 agent
            try {
                runOneTurn(line, jsonOn);
            } catch (Exception e) {
                System.err.println("错误: " + e.getMessage());
                e.printStackTrace();
            }
        }
        scanner.close();
    }

    /**
     * 跑一轮对话：订阅 AgentEvent 流，打印 JSON、工具调用、流式文本。
     */
    private void runOneTurn(String userInput, boolean jsonOn) throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        final boolean printJson = jsonOn;

        // 用于累积流式文本
        StringBuilder streamText = new StringBuilder();

        agent.streamEvents(userInput).subscribe(
                event -> {
                    try {
                        if (event instanceof AgentEvent.AgentStart) {
                            // skip
                        } else if (event instanceof AgentEvent.ReasoningStart rs) {
                            System.out.println("\n--- 推理 #" + rs.getIteration() + " ---");
                            if (printJson) {
                                printRequestJson();
                            }
                        } else if (event instanceof AgentEvent.TextDelta td) {
                            System.out.print(td.getDelta());
                            streamText.append(td.getDelta());
                        } else if (event instanceof AgentEvent.ReasoningEnd re) {
                            if (!streamText.isEmpty()) {
                                System.out.println(); // 流式文本换行
                                streamText.setLength(0);
                            }
                            Message assistantMsg = re.getAssistantMessage();
                            if (printJson) {
                                printResponseJson(assistantMsg);
                            }
                            if (!assistantMsg.hasToolCalls()) {
                                // 终止轮：直接展示文本
                                System.out.println("\nAgent> " + assistantMsg.getText());
                            }
                        } else if (event instanceof AgentEvent.ToolCallStart tcs) {
                            System.out.println("\n[工具调用] " + tcs.getToolName());
                        } else if (event instanceof AgentEvent.ToolCallEnd tce) {
                            String r = tce.getResult();
                            String preview = r.length() > 200 ? r.substring(0, 200) + "...(" + r.length() + " chars)" : r;
                            System.out.println("[工具结果] " + tce.getToolName() + ": " + preview);
                        } else if (event instanceof AgentEvent.ExceedMaxIters) {
                            System.out.println("\n(已达到最大迭代次数)");
                        } else if (event instanceof AgentEvent.AgentResult) {
                            // 已经在 ReasoningEnd 里打印了
                        } else if (event instanceof AgentEvent.AgentEnd) {
                            latch.countDown();
                        }
                    } catch (Exception e) {
                        error.set(e);
                        latch.countDown();
                    }
                },
                err -> {
                    error.set(err);
                    latch.countDown();
                },
                latch::countDown
        );

        // 等待完成（最长 5 分钟）
        if (!latch.await(5, TimeUnit.MINUTES)) {
            System.err.println("(超时)");
        }
        if (error.get() != null) {
            throw new RuntimeException(error.get());
        }
    }

    // ==================== JSON 打印 ====================

    /** 打印请求 JSON：messages + tools */
    private void printRequestJson() {
        try {
            List<Message> msgs = agent.getRequestMessages();
            List<HarnessChatModel.ToolDef> tools = agent.getActiveToolDefs();

            System.out.println("\n▼▼▼ 请求 JSON ▼▼▼");
            System.out.println("messages (" + msgs.size() + " 条):");
            System.out.println(JSON.writeValueAsString(msgs));
            if (tools != null && !tools.isEmpty()) {
                System.out.println("tools (" + tools.size() + " 个):");
                System.out.println(JSON.writeValueAsString(tools));
            }
            System.out.println("▲▲▲ 请求 JSON ▲▲▲\n");
        } catch (Exception e) {
            System.err.println("序列化请求 JSON 失败: " + e.getMessage());
        }
    }

    /** 打印响应 JSON：assistant 消息（含 tool_calls 如果有） */
    private void printResponseJson(Message assistantMsg) {
        try {
            System.out.println("\n▼▼▼ 响应 JSON ▼▼▼");
            System.out.println(JSON.writeValueAsString(assistantMsg));
            System.out.println("▲▲▲ 响应 JSON ▲▲▲\n");
        } catch (Exception e) {
            System.err.println("序列化响应 JSON 失败: " + e.getMessage());
        }
    }

    // ==================== 辅助命令 ====================

    private void printHelp() {
        System.out.println("命令:");
        System.out.println("  /exit, /quit  退出");
        System.out.println("  /clear        清空上下文");
        System.out.println("  /memory       打印 MEMORY.md");
        System.out.println("  /context      打印上下文状态");
        System.out.println("  /json on|off  开关 JSON 打印");
    }

    private void printMemory() {
        if (workspace == null) {
            System.out.println("(未启用工作区，无 MEMORY.md)");
            return;
        }
        String md = workspace.readMemoryMd();
        System.out.println("\n--- MEMORY.md ---");
        System.out.println(md.isEmpty() ? "(空)" : md);
        System.out.println("--- end ---\n");
    }

    private void printContext() {
        System.out.println("\n--- 上下文状态 ---");
        System.out.println("消息数: " + agent.getMemory().size());
        if (agent.getMemory() instanceof com.harness.agent.memory.CompactionMemory cm) {
            String summary = cm.getSummary();
            System.out.println("摘要: " + (summary.isEmpty() ? "(无)" : summary.substring(0, Math.min(100, summary.length())) + "..."));
            System.out.println("压缩配置: triggerMsg=" + cm.getConfig().getTriggerMessages()
                    + ", triggerToken=" + cm.getConfig().getTriggerTokens()
                    + ", keepMsg=" + cm.getConfig().getKeepMessages());
        }
        System.out.println("--- end ---\n");
    }

    // ==================== 启动 ====================

    public static void main(String[] args) {
        ModelConfig config = new ModelConfig();
        if (!config.isConfigured()) {
            System.err.println("模型未配置。请通过环境变量或 loop-agent.properties 设置 API Key。");
            System.err.println("  环境变量: LOOP_AGENT_API_KEY, LOOP_AGENT_API_URL, LOOP_AGENT_MODEL_NAME");
            System.err.println("  配置文件: ./loop-agent.properties (api.key=xxx, api.url=xxx, model.name=xxx)");
            System.exit(1);
        }

        HarnessChatModel model = config.createModel();
        boolean useWorkspace = Boolean.parseBoolean(System.getProperty("cli.workspace", "false"));
        boolean jsonVisible = !"false".equals(System.getProperty("cli.json", "true"));

        HarnessReActAgent.Builder builder = HarnessReActAgent.builder()
                .model(model)
                .systemPrompt("你是一个有用的助手。请使用中文回复，回答简洁清晰。")
                .maxIters(15);

        WorkspaceManager workspace = null;
        if (useWorkspace) {
            String wsPath = System.getProperty("cli.workspacePath", WorkspaceManager.DEFAULT_WORKSPACE_ROOT);
            workspace = new WorkspaceManager(wsPath);
            builder.workspace(workspace);
            System.out.println("启用工作区: " + workspace.getWorkspace());
        }

        HarnessReActAgent agent = builder.build();
        new ChatCli(agent, workspace, jsonVisible).run();
    }
}
