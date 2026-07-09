# LoopAgent — Loop Engineering Agent Framework

A Java framework that implements **Loop Engineering** patterns on top of a ReAct Agent, with memory, skills, MCP, and scheduling capabilities.

> "You shouldn't be prompting coding agents anymore. You should be designing loops that prompt your agents." — Peter Steinberger

## Core Concepts

```
Harness = single session setup (Agent + Tools + Context)
Loop    = Harness + Schedule + State + Verification Chain
```

LoopAgent implements the **Five Primitives + Memory** from Loop Engineering:

| Primitive | Implementation | Description |
|---|---|---|
| **Automations / Scheduling** | `LoopScheduler` | Cron-based scheduling, manual trigger, delayed execution |
| **Worktrees** | `WorktreeManager` | Git worktree isolation for safe parallel execution |
| **Skills** | `Skill` / `SkillBox` | Persistent project knowledge (SKILL.md + scripts + tools) |
| **Plugins & Connectors (MCP)** | `McpClient` / `McpToolBridge` | Connect to external tools via MCP protocol |
| **Sub-agents (Maker/Checker)** | `SubAgent` | Implementer/Verifier split for reliable loops |
| **+ Memory / State** | `LoopState` / `CompactionMemory` / `WorkspaceManager` | Durable state across sessions (STATE.md + MEMORY.md) |

## Architecture

代码按职责清晰分包，ReAct 核心与 Loop Engine 分离：

```
loopAgent/
├── com.harness.agent                   (根包：模型 + 入口)
│   ├── HarnessChatModel                — LLM API 客户端（OpenAI 兼容）
│   ├── LoopEngineDemo                  — Loop Engine 演示
│   └── SkillExecutionDemo              — 技能执行演示
│
├── com.harness.agent.react             (ReAct 核心层)
│   └── HarnessReActAgent               — 无状态引擎：Reasoning → Acting → Iteration
│                                          call(RuntimeContext) 多会话路由
│                                          含溢出兜底 + 工具结果卸载钩子
│
├── com.harness.agent.state             (会话状态层，对标 agentscope-java AgentState)
│   ├── AgentState                       — per-session 状态（messages + summary）
│   ├── AgentStateStore                  — 持久化接口（load/save/delete）
│   ├── JsonFileAgentStateStore          — 文件落盘存储（默认）
│   ├── InMemoryAgentStateStore          — 内存存储（测试用）
│   └── RuntimeContext                   — per-call 元数据（userId + sessionId）
│
├── com.harness.agent.loop              (Loop Engine 层)
│   ├── LoopEngine                       — 核心引擎，编排所有原语
│   ├── LoopPattern                      — 模式定义（daily-triage, pr-babysitter, ...）
│   ├── LoopState                        — 结构化状态管理（STATE.md）
│   ├── LoopBudget                       — Token 预算控制
│   ├── SubAgent                         — Maker/Checker 子 agent 编排
│   ├── WorktreeManager                  — Git worktree 隔离
│   ├── HumanGate                        — 人工门禁
│   └── LoopScheduler                    — 调度（fixed-rate, delayed, manual）
│
├── com.harness.agent.memory             (记忆 + 压缩层)
│   ├── Memory                           — 记忆接口
│   ├── InMemoryMemory                   — 简单内存实现
│   ├── WindowMemory                     — 滑动窗口
│   ├── SummaryMemory                    — 摘要记忆
│   ├── CompactionMemory                 — 摘要压缩（对标 agentscope-java）
│   ├── CompactionConfig                 — 压缩配置（双触发线 + truncateArgs）
│   ├── ToolResultEvictionConfig         — 工具结果卸载配置
│   └── MemoryMaintenance                — 后台维护（归档/清理/合并）
│
├── com.harness.agent.workspace          (工作区管理)
│   └── WorkspaceManager                 — AGENTS.md + MEMORY.md + memory/*.md
│                                          + offload/ + archive/ 维护
│
├── com.harness.agent.message            (消息系统)
│   ├── Message / ContentBlock / Role
│
├── com.harness.agent.event              (事件系统，Reactor Flux)
│   └── AgentEvent                       — 9 种事件类型
│
├── com.harness.agent.skill              (技能系统)
│   ├── Skill / SkillBox
│
├── com.harness.agent.mcp                (MCP 协议)
│   ├── McpClient / McpToolBridge
│
├── com.harness.agent.model              (模型工厂 + 配置)
│   ├── OpenAIModel / ModelConfig
│
├── com.harness.agent.tool               (内置工具)
│   ├── ReadFileTool / WriteFileTool / ShellCommandTool
│   └── MemorySearchTool / MemoryGetTool
│
└── com.harness.agent.demo               (演示 + CLI)
    ├── ChatCli                          — 交互式 CLI（可见模型入参/出参 JSON）
    ├── HarnessReActAgentDemo            — ReAct + Memory 演示
    ├── McpSkillDemo / WorkspaceDemo
```

## Quick Start

### 1. Prerequisites

- Java 17+
- Maven 3.8+
- An OpenAI-compatible LLM API

### 2. Configure API Key

Copy the example config and fill in your API key:

```bash
cp loop-agent.properties.example loop-agent.properties
```

Edit `loop-agent.properties`:

```properties
api.key=sk-your-api-key-here
api.url=https://api.openai.com/v1/chat/completions
model.name=gpt-4o
```

> `loop-agent.properties` is in `.gitignore` — your key won't be committed.

Alternatively, use environment variables:

```bash
export LOOP_AGENT_API_KEY=sk-your-api-key-here
export LOOP_AGENT_API_URL=https://api.openai.com/v1/chat/completions
export LOOP_AGENT_MODEL_NAME=gpt-4o
```

### 3. Build

```bash
cd loopAgent
mvn compile
```

### 4. Run Demos

```bash
# ReAct Agent + Memory demos
mvn exec:java -Dexec.mainClass="com.harness.agent.demo.HarnessReActAgentDemo" -Dexec.args="2"

# MCP + Skill demos
mvn exec:java -Dexec.mainClass="com.harness.agent.demo.McpSkillDemo" -Dexec.args="4"

# Skill execution (Python scripts)
mvn exec:java -Dexec.mainClass="com.harness.agent.SkillExecutionDemo" -Dexec.args="1"

# Loop Engine demos
mvn exec:java -Dexec.mainClass="com.harness.agent.LoopEngineDemo" -Dexec.args="1"
```

### 5. Interactive CLI (Chat with the Agent)

```bash
# 默认（无工作区，无压缩记忆）
mvn exec:java -Dexec.mainClass="com.harness.agent.demo.ChatCli"

# 启用工作区 + 压缩记忆（推荐，可观察记忆/压缩效果）
mvn exec:java -Dexec.mainClass="com.harness.agent.demo.ChatCli" -Dcli.workspace=true

# 自定义工作区路径 + 关闭 JSON 打印
mvn exec:java -Dexec.mainClass="com.harness.agent.demo.ChatCli" \
    -Dcli.workspace=true -Dcli.workspacePath=/tmp/my-ws -Dcli.json=false
```

CLI 内置命令：
- `/exit` `/quit` — 退出
- `/clear` — 清空上下文
- `/memory` — 打印 MEMORY.md
- `/context` — 打印上下文状态（消息数、摘要、压缩配置）
- `/json on|off` — 开关 JSON 打印

每轮对话会打印：
- **请求 JSON**：即将发给 LLM 的 messages + tools（在 ReasoningStart 后）
- **响应 JSON**：LLM 返回的 assistant 消息（在 ReasoningEnd 后）
- **工具调用**：每次工具执行的入参和结果预览
- **流式文本**：模型实时输出的文本增量

## Usage Examples

### ReAct Agent with Tools

```java
HarnessChatModel model = new ModelConfig().createModel();

HarnessReActAgent agent = HarnessReActAgent.builder()
        .model(model)
        .systemPrompt("You are a helpful assistant.")
        .maxIters(15)
        .tool(new ReadFileTool())
        .tool(new WriteFileTool())
        .build();

String result = agent.run("Read /tmp/hello.txt and summarize it");
```

### ReAct Agent with Workspace + Compaction Memory

```java
HarnessChatModel model = new ModelConfig().createModel();
WorkspaceManager workspace = new WorkspaceManager(".loopAgent/workspace");

// 自定义压缩配置（对标 agentscope-java CompactionConfig）
CompactionConfig config = CompactionConfig.builder()
        .triggerMessages(50)        // 50 条触发
        .triggerTokens(80_000)      // 或 80K tokens 触发
        .keepMessages(20)          // 保留最近 20 条
        .flushBeforeCompact(true)  // 压缩前 flush 重要事实到每日账本
        .offloadBeforeCompact(true) // 压缩前保存原始消息到 offload/
        .truncateArgs(CompactionConfig.TruncateArgsConfig.builder()
                .triggerMessages(25)
                .maxArgLength(2_000)
                .build())
        .build();

CompactionMemory memory = new CompactionMemory(model, config, workspace,
        ToolResultEvictionConfig.defaults());

HarnessReActAgent agent = HarnessReActAgent.builder()
        .model(model)
        .workspace(workspace)            // 自动注入 AGENTS.md + MEMORY.md
        .maxIters(15)
        .tool(new MemorySearchTool(workspace))
        .tool(new MemoryGetTool(workspace))
        .build();
```

### Multi-Session with AgentState (对标 agentscope-java)

```java
HarnessChatModel model = new ModelConfig().createModel();

// 创建 agent（无状态引擎，可服务多个用户/会话）
HarnessReActAgent agent = HarnessReActAgent.builder()
        .model(model)
        .systemPrompt("你是一个有用的助手")
        .maxIters(15)
        .stateStore(new JsonFileAgentStateStore("my-agent"))  // 状态落盘到 ~/.harness-agent/state/my-agent/
        .build();

// 默认 session
String result = agent.run("你好");

// 多用户多 session — 同一个 agent 实例同时服务多个会话
RuntimeContext alice = RuntimeContext.builder()
        .userId("alice").sessionId("chat-1").build();
RuntimeContext bob = RuntimeContext.builder()
        .userId("bob").sessionId("chat-2").build();

// 两个会话的状态完全隔离，各自有独立的对话历史和压缩上下文
String r1 = agent.run("你好", alice);   // Alice 的 session
String r2 = agent.run("Hello", bob);    // Bob 的 session
// Alice 的上下文继续
String r3 = agent.run("还记得我吗？", alice);  // 能记住第一次对话

// 清空指定 session
agent.clearContext("alice", "chat-1");
```

### Loop Engine — Daily Triage

```java
HarnessChatModel model = new ModelConfig().createModel();

LoopEngine engine = LoopEngine.builder()
        .model(model)
        .pattern(LoopPattern.dailyTriage())
        .stateDir("/tmp/loop-state")
        .budget(LoopBudget.low())
        .tools(List.of(new ShellCommandTool()))
        .build();

LoopEngine.LoopResult result = engine.run("Scan project for issues");
engine.scheduleAtFixedRate(Duration.ofDays(1));
```

### Maker/Checker Sub-Agents

```java
SubAgent maker = SubAgent.maker(model, null, List.of(new ShellCommandTool()), 5);
SubAgent checker = SubAgent.checker(model, null, List.of(new ShellCommandTool()), 5);

SubAgent.MakerCheckerResult result =
        SubAgent.executeMakerChecker(maker, checker, "Fix the CSS bug", 2);
```

### MCP Tool Integration

```java
McpClient mcpClient = new McpClient("filesystem", "http://localhost:3000/sse");
mcpClient.initialize();

List<Tool> mcpTools = McpToolBridge.registerAll(mcpClient);

HarnessReActAgent agent = HarnessReActAgent.builder()
        .model(model)
        .maxIters(8)
        .parallelToolExecution(false)
        .build();

for (Tool tool : mcpTools) agent.addTool(tool);
```

### Background Memory Maintenance

```java
// 一次性运行维护（归档 90 天前的账本 + 清理 30 天前的 offload + 合并账本）
MemoryMaintenance.runOnce(workspace, model);

// 启动定时维护（每天一次）
MemoryMaintenance maintenance = new MemoryMaintenance(workspace, model);
maintenance.startScheduled(24, TimeUnit.HOURS);
// ... 用完
maintenance.stop();
```

### Supported Models

```java
// OpenAI / DeepSeek / Moonshot / GLM / Qwen / Azure / Any OpenAI-compatible
HarnessChatModel model = OpenAIModel.gpt4o(apiKey);
HarnessChatModel model = OpenAIModel.deepseek(apiKey);
HarnessChatModel model = OpenAIModel.custom(apiUrl, modelName, apiKey);
```

## Loop Patterns

Built-in patterns following Loop Engineering reference:

| Pattern | Level | Cadence | Description |
|---|---|---|---|
| `dailyTriage()` | L1 Report | 1d | Scan CI, issues, commits — report only |
| `prBabysitter()` | L2 Assisted | 15m | Shepherd PRs through review/CI/merge |
| `ciSweeper()` | L2 Assisted | 15m | Auto-fix CI failures with verification |
| `changelogDrafter()` | L1 Report | 1d | Draft changelog from merged PRs |

**Levels:**
- **L1 Report** — Only generates reports, no auto-modification
- **L2 Assisted** — Fixes in isolated worktree, human approval required
- **L3 Unattended** — Low-risk auto-execute, high-risk escalate to human

---

# 对标 agentscope-java 的实现总结

本项目的 **记忆系统** 和 **上下文压缩机制** 全面对标 [agentscope-java v2](https://java.agentscope.io/v2/zh/docs/harness/memory.html)，可以不用那么复杂，但核心功能都已完成。

参考文档：
- [二层记忆 + 三层机制](https://java.agentscope.io/v2/zh/docs/harness/memory.html)
- [上下文压缩四策略](https://java.agentscope.io/v2/zh/docs/harness/compaction.html)

## 一、二层记忆模型

```
对话上下文 → [压缩触发] → flush(重要事实) → memory/YYYY-MM-DD.md (Layer 1 每日账本)
                                                       ↓ [consolidate (LLM 合并)]
                                                 MEMORY.md (Layer 2 精选长期记忆)
                                                       ↓ [auto-inject system prompt]
                                                 Model Context
```

| 层 | 文件 | 谁写 | 谁读 | 特点 |
|---|---|---|---|---|
| **Layer 1 每日账本** | `memory/YYYY-MM-DD.md` | flush（压缩时提取） | memory_search 工具 | append-only，按天分文件 |
| **Layer 2 精选记忆** | `MEMORY.md` | consolidate（LLM 合并） | 自动注入 system prompt | 去重后的稳定事实 |

**实现位置**：
- 工作区管理：`WorkspaceManager`（[readMemoryMd](file:///Users/a58/HarnessAgent/loopAgent/src/main/java/com/harness/agent/workspace/WorkspaceManager.java)、appendTodayDailyMemory、consolidateWithLLM、searchMemory）
- 记忆工具：`MemorySearchTool` / `MemoryGetTool`（agent 主动查询 Layer 1）
- 注入逻辑：`CompactionMemory.getMessages()` 自动把 MEMORY.md 作为 system 消息注入

## 二、三层机制（对标 agentscope-java）

| 机制 | 触发时机 | 实现方法 | 对应 agentscope-java |
|---|---|---|---|
| **1. 摘要压缩** | 推理前（消息数/token 超阈值） | `CompactionMemory.maybeCompress()` | CompactionMiddleware |
| **2. 工具结果卸载** | 工具执行后（单条结果过大） | `CompactionMemory.evictOversizedToolResults()` | ToolResultEvictionMiddleware |
| **3. 后台维护** | 定时（默认每天） | `MemoryMaintenance.runOnce()` | BackgroundMaintenanceTask |

### 机制 1：摘要压缩（推理前）

**触发条件**（两条线，任一满足即触发）：
- `triggerMessages`：消息条数 > 阈值（默认 50）
- `triggerTokens`：token 估算 > 阈值（默认 80_000，估算公式 `字符数 / 4`）

**压缩流程**（[CompactionMemory.compact()](file:///Users/a58/HarnessAgent/loopAgent/src/main/java/com/harness/agent/memory/CompactionMemory.java)）：
1. **truncateArgs 预处理**：不走 LLM，截断 prefix 中大工具入参到 `maxArgLength`（默认 2000 字符）
2. **找安全裁剪点**：`findSafeCutoffPoint()` 保证不拆开 ASSISTANT(tool_calls) + TOOL(result) 消息对
3. **flushBeforeCompact**：LLM 提取重要事实到 `memory/YYYY-MM-DD.md`（去重，已有内容不重复）
4. **offloadBeforeCompact**：原始消息全文写到 `offload/conversation_*.md`，agent 可通过 read_file 重读
5. **生成摘要**：用 `CompactionConfig.summaryPrompt`（结构化为 SESSION INTENT / SUMMARY / ARTIFACTS / NEXT STEPS 四节）
6. **重建消息列表**：`[summaryMsg (USER 角色)] + preservedTail`

**关键约束**：
- 压缩只在推理前触发（对标 `CompactionMiddleware.onReasoning()`），此时上一轮的 tool_call + tool_result 配对完整
- 摘要消息用 **USER 角色**（不是 SYSTEM），避免多条 system 消息
- 摘要中引用 offload 文件路径，agent 想看全文自己 read_file

### 机制 2：工具结果卸载（工具执行后）

**触发条件**：
- 工具结果长度 > `maxChars`（默认 80_000 字符 ≈ 20K tokens）
- 工具未被排除（默认排除 read_file/write_file/edit_file/grep/glob/list/memory_*/session_*）

**处理方式**（[evictToolResult()](file:///Users/a58/HarnessAgent/loopAgent/src/main/java/com/harness/agent/memory/CompactionMemory.java)）：
1. 把完整结果写入 `offload/tool_<name>_<timestamp>.txt`
2. 上下文中的结果替换为：首尾各 `previewChars`（默认 2000）字符 + offload 文件路径提示
3. agent 想看完整结果时，自己用 read_file 读取 offload 路径

**集成位置**：`HarnessReActAgent.streamEvents()` 在每轮工具执行后自动调用 `evictOversizedToolResults()`。

### 机制 3：后台维护（定时）

**三件事**（[MemoryMaintenance](file:///Users/a58/HarnessAgent/loopAgent/src/main/java/com/harness/agent/memory/MemoryMaintenance.java)）：
1. **归档旧账本**：> 90 天的 `memory/YYYY-MM-DD.md` 移到 `memory/archive/`（不再被 memory_search 默认扫描）
2. **清理旧 offload**：> 30 天的 `offload/*.md` 和 `offload/*.txt` 删除
3. **合并账本**：当每日账本数 ≥ 7 时，触发 LLM 合并到 MEMORY.md（去重、分组）

**使用方式**：
```java
// 一次性
MemoryMaintenance.runOnce(workspace, model);

// 定时（每天一次）
MemoryMaintenance maintenance = new MemoryMaintenance(workspace, model);
maintenance.startScheduled(24, TimeUnit.HOURS);
```

设计原则：不抛异常、幂等、daemon 线程不阻止 JVM 退出。

## 三、上下文压缩四策略（对标 agentscope-java）

[agentscope-java 文档](https://java.agentscope.io/v2/zh/docs/harness/compaction.html) 定义了四种压缩策略，本项目全部实现：

| 策略 | 触发场景 | 实现 | 默认阈值 |
|---|---|---|---|
| **1. 对话摘要压缩** | 推理前，消息数/token 超阈值 | `CompactionMemory.maybeCompress()` | 50 条 / 80K tokens |
| **2. 大工具结果卸载** | 工具执行后，单条结果过大 | `evictOversizedToolResults()` | 80K 字符 |
| **3. 上下文溢出兜底** | LLM 返回 context_length_exceeded | `forceCompress()` + 重试一次 | 见 `doReasoningWithOverflowRecovery` |
| **4. 预压缩参数截断** | 压缩前，截短大工具入参 | `truncateArgs()` | 25 条触发，截到 2000 字符 |

### 策略 3：溢出兜底（recoverFromOverflow）

当 LLM 返回 `context_length_exceeded` 错误时：

```
doReasoning() 抛 context_length_exceeded
    ↓
doReasoningWithOverflowRecovery 捕获
    ↓
调用 cm.forceCompress() 立即压缩一次（无视阈值）
    ↓
重试一次 doReasoning()
```

**实现**：[HarnessReActAgent.doReasoningWithOverflowRecovery()](file:///Users/a58/HarnessAgent/loopAgent/src/main/java/com/harness/agent/react/HarnessReActAgent.java)

只重试一次，第二次仍失败则抛出异常终止循环。

### 策略 4：预压缩参数截断（TruncateArgsConfig）

在 LLM 摘要之前，先做一个 **不走 LLM 的纯字符串截断**：

- 扫描 prefix（即将被摘要的部分）中的 `ToolUseContent.input`
- 字符串值长度 > `maxArgLength`（默认 2000）时，截断为 `前 2000 字符 + "...(参数已截断)"`
- tail 部分不动，保证推理上下文完整

**目的**：write_file/edit_file 这类工具入参体量大但后期没人看，截断后大幅降低触发摘要的频率，几乎零成本。

## 四、CompactionConfig API

完全对标 agentscope-java 的 [CompactionConfig](file:///Users/a58/HarnessAgent/loopAgent/src/main/java/com/harness/agent/memory/CompactionConfig.java)：

```java
CompactionConfig.builder()
    .triggerMessages(50)          // 消息数触发线（0=关闭）
    .triggerTokens(80_000)        // token 触发线（0=关闭）
    .keepMessages(20)             // 压缩后保留消息数
    .keepTokens(0)                // 非 0 时按 token 预算从尾部算，覆盖 keepMessages
    .summaryPrompt(DEFAULT_PROMPT) // 摘要 prompt（支持 {messages} 占位符）
    .flushBeforeCompact(true)     // 压缩前 flush 到每日账本
    .offloadBeforeCompact(true)   // 压缩前保存原始消息到 offload/
    .truncateArgs(TruncateArgsConfig.builder()
            .triggerMessages(25)
            .keepMessages(20)
            .maxArgLength(2_000)
            .truncationText("...(参数已截断)")
            .build())
    .model(null)                  // 压缩专用模型（null=用 agent 主模型）
    .build();
```

**默认值与 agentscope-java 一致**：
- triggerMessages = 50
- triggerTokens = 80_000
- keepMessages = 20
- maxArgLength = 2_000
- eviction maxChars = 80_000
- eviction previewChars = 2_000

## 五、本次重构完成的工作

### 1. 分包清晰化
- ReAct 核心代码移到 `react/` 子包：[HarnessReActAgent](file:///Users/a58/HarnessAgent/loopAgent/src/main/java/com/harness/agent/react/HarnessReActAgent.java)
- Loop Engine 保留在 `loop/` 子包
- 记忆系统在 `memory/` 子包
- 工作区在 `workspace/` 子包

### 2. 全面改名 SimpleAgent → HarnessAgent
所有类、包名、引用统一改名：
- `SimpleReActAgent` → `HarnessReActAgent`
- `SimpleChatModel` → `HarnessChatModel`
- `SimpleMcpClient` → `McpClient`
- `SimpleSkill` / `SimpleSkillBox` → `Skill` / `SkillBox`
- `SimpleTool` → `Tool`
- 包名 `com.simple.agent` → `com.harness.agent`

### 3. 命令行测试类
[ChatCli](file:///Users/a58/HarnessAgent/loopAgent/src/main/java/com/harness/agent/demo/ChatCli.java) 提供交互式聊天，每轮打印：
- 请求 JSON（messages + tools）
- 响应 JSON（assistant 消息）
- 工具调用入参和结果
- 流式文本增量

### 4. 记忆系统对标 agentscope-java
- 实现 **二层记忆模型**：每日账本 + MEMORY.md
- 实现 **三层机制**：摘要压缩 + 工具结果卸载 + 后台维护
- 新增 [CompactionConfig](file:///Users/a58/HarnessAgent/loopAgent/src/main/java/com/harness/agent/memory/CompactionConfig.java)（双触发线 + TruncateArgsConfig）
- 新增 [ToolResultEvictionConfig](file:///Users/a58/HarnessAgent/loopAgent/src/main/java/com/harness/agent/memory/ToolResultEvictionConfig.java)
- 新增 [MemoryMaintenance](file:///Users/a58/HarnessAgent/loopAgent/src/main/java/com/harness/agent/memory/MemoryMaintenance.java)（后台维护）

### 5. 上下文压缩对标 agentscope-java
实现 **四种压缩策略**：
1. 对话摘要压缩（`maybeCompress`）
2. 大工具结果卸载（`evictOversizedToolResults`）
3. 上下文溢出兜底（`forceCompress` + 重试）
4. 预压缩参数截断（`truncateArgs`）

### 6. WorkspaceManager 增强
- 新增 `offloadToolResult()` — 单条工具结果 offload
- 新增 `archiveOldDailyMemories(days)` — 归档旧账本到 `memory/archive/`
- 新增 `cleanOldOffloadFiles(days)` — 清理旧 offload 文件

### 7. 上下文与 AgentState（对标 agentscope-java）

**核心设计**：Agent 本身是**无状态引擎**，只持有不可变配置（model、tools、system prompt），
所有 per-session 的可变数据都放在 `AgentState` 里，以 (userId, sessionId) 为索引。

```
┌──────────────────────────────────────────────────────────────┐
│ HarnessReActAgent (无状态引擎)                                  │
│ 不可变配置: model, systemPrompt, toolkit, maxIters             │
│                                                              │
│ ┌─ sessionCache + stateStore ─────────────────────────────┐  │
│ │ ("alice","chat-1") → AgentState ← call("你好", alice)   │  │
│ │ ("bob","chat-2")   → AgentState ← call("Hello", bob)    │  │
│ └────────────────────────────────────────────────────────┘  │
│                                                              │
│ 每次 call 入口：load → createMemory → 循环 → extract → save   │
└──────────────────────────────────────────────────────────────┘
```

**新增组件**：
- [AgentState](file:///Users/a58/HarnessAgent/loopAgent/src/main/java/com/harness/agent/state/AgentState.java) — per-session 状态（messages + summary + metadata）
- [AgentStateStore](file:///Users/a58/HarnessAgent/loopAgent/src/main/java/com/harness/agent/state/AgentStateStore.java) — 持久化接口（load/save/delete）
- [JsonFileAgentStateStore](file:///Users/a58/HarnessAgent/loopAgent/src/main/java/com/harness/agent/state/JsonFileAgentStateStore.java) — 文件落盘存储（默认，`~/.harness-agent/state/`）
- [InMemoryAgentStateStore](file:///Users/a58/HarnessAgent/loopAgent/src/main/java/com/harness/agent/state/InMemoryAgentStateStore.java) — 内存存储（测试用）
- [RuntimeContext](file:///Users/a58/HarnessAgent/loopAgent/src/main/java/com/harness/agent/state/RuntimeContext.java) — per-call 元数据（userId + sessionId + extra 属性）

**关键特性**：
- 一个 agent 实例可同时服务多个用户和会话 — 每次 call() 传入不同的 `RuntimeContext` 即可路由
- 状态持久化完全自动化 — call 入口加载，call 出口保存，进程退出后状态不丢失
- 同 session 串行（缓存保证），不同 session 并行
- 向后兼容：`agent.run("你好")` 使用默认 session，无需显式传入 RuntimeContext
- 默认 stateStore 为 `JsonFileAgentStateStore`（文件落盘），不设置也能直接用

## Key Design Decisions

### Compaction Safety (from agentscope-java)

- Compaction only triggers **before reasoning** (not during `addMessage`), ensuring tool_call + tool_result pairs are never split
- `findSafeCutoffPoint()` prevents cutting inside ASSISTANT(tool_calls) + TOOL(result) pairs
- Summary messages use **USER role** (not SYSTEM), avoiding multiple system messages
- Token estimation uses simple `length / 4` (no tokenizer dependency), matching agentscope-java

### MCP Tool Safety (from agentscope-java)

- MCP tools default `concurrencySafe=false` — the framework cannot know if the remote service has state
- Unsafe tools execute serially, safe tools execute in parallel

## Project Structure

```
loopAgent/
├── pom.xml
├── loop-agent.properties.example    # Config template
├── .gitignore
├── src/main/java/com/harness/agent/
│   ├── HarnessChatModel.java         # LLM API client
│   ├── LoopEngineDemo.java
│   ├── SkillExecutionDemo.java
│   ├── react/                       # ReAct 核心层
│   │   └── HarnessReActAgent.java
│   ├── loop/                        # Loop Engine 核心层
│   ├── memory/                      # 记忆 + 压缩（对标 agentscope-java）
│   │   ├── CompactionConfig.java
│   │   ├── CompactionMemory.java
│   │   ├── ToolResultEvictionConfig.java
│   │   └── MemoryMaintenance.java
│   ├── state/                       # 会话状态层（对标 agentscope-java AgentState）
│   │   ├── AgentState.java
│   │   ├── AgentStateStore.java
│   │   ├── JsonFileAgentStateStore.java
│   │   ├── InMemoryAgentStateStore.java
│   │   └── RuntimeContext.java
│   ├── workspace/                   # 工作区管理
│   ├── message/                     # 消息系统
│   ├── event/                       # 事件系统（Reactor Flux）
│   ├── skill/                       # 技能系统
│   ├── mcp/                         # MCP 协议
│   ├── model/                       # 模型工厂 + 配置
│   ├── tool/                        # 内置工具
│   └── demo/                        # 含 ChatCli（交互式 CLI）
└── src/main/resources/
    └── logback.xml
```

## Dependencies

| Library | Version | Purpose |
|---|---|---|
| OkHttp | 4.12 | HTTP client for LLM API |
| Jackson | 2.17 | JSON serialization |
| Reactor | 3.6.8 | Reactive streams (Flux/Mono) |
| Lombok | 1.18 | Boilerplate reduction |
| SLF4J/Logback | 1.4/1.4 | Logging |

## References

- [Loop Engineering](https://github.com/cobusgreyling/loop-engineering) — Canonical reference by Cobus Greyling
- [Loop Engineering Essay](https://addyo.substack.com/p/loop-engineering) — Addy Osmani's essay
- [agentscope-java v2 — Memory](https://java.agentscope.io/v2/zh/docs/harness/memory.html) — 二层记忆 + 三层机制参考
- [agentscope-java v2 — Compaction](https://java.agentscope.io/v2/zh/docs/harness/compaction.html) — 上下文压缩四策略参考
- [agentscope-java](https://github.com/agentscope-java/agentscope-java) — Inspiration for core abstractions

## License

MIT
