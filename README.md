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
| **Skills** | `SimpleSkill` / `SimpleSkillBox` | Persistent project knowledge (SKILL.md + scripts + tools) |
| **Plugins & Connectors (MCP)** | `SimpleMcpClient` / `McpToolBridge` | Connect to external tools via MCP protocol |
| **Sub-agents (Maker/Checker)** | `SubAgent` | Implementer/Verifier split for reliable loops |
| **+ Memory / State** | `LoopState` / `CompactionMemory` / `FileBasedLongTermMemory` | Durable state across sessions (STATE.md + MEMORY.md) |

## Architecture

```
loopAgent/
├── com.simple.agent              (ReAct Agent Layer)
│   ├── SimpleReActAgent          — ReAct loop: Reasoning → Acting → Iteration
│   ├── SimpleChatModel           — LLM API client (OpenAI-compatible)
│   ├── message/                  — Message, ContentBlock, Role
│   ├── event/                    — AgentEvent (9 types, Reactor Flux)
│   ├── memory/                   — Memory, WindowMemory, SummaryMemory,
│   │                               CompactionMemory, FileBasedLongTermMemory
│   ├── skill/                    — SimpleSkill, SimpleSkillBox
│   ├── mcp/                      — SimpleMcpClient, McpToolBridge
│   ├── model/                    — OpenAIModel, ModelConfig
│   └── tool/                     — ReadFileTool, WriteFileTool, ShellCommandTool,
│                                   MemorySearchTool, MemoryGetTool
│
└── com.simple.agent.loop        (Loop Engine Layer)
    ├── LoopEngine                — Core engine, orchestrates all primitives
    ├── LoopPattern               — Pattern definitions (daily-triage, pr-babysitter, etc.)
    ├── LoopState                 — Structured state management (STATE.md)
    ├── LoopBudget                — Token budget control (per-run, daily cap, early exit)
    ├── SubAgent                  — Maker/Checker sub-agent orchestration
    ├── WorktreeManager           — Git worktree isolation
    ├── HumanGate                 — Human gate (denylist/allowlist, approval)
    └── LoopScheduler             — Scheduling (fixed-rate, delayed, manual)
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
mvn exec:java -Dexec.mainClass="com.simple.agent.demo.SimpleReActAgentDemo" -Dexec.args="2"

# MCP + Skill demos
mvn exec:java -Dexec.mainClass="com.simple.agent.demo.McpSkillDemo" -Dexec.args="4"

# Skill execution (Python scripts)
mvn exec:java -Dexec.mainClass="com.simple.agent.SkillExecutionDemo" -Dexec.args="1"

# Loop Engine demos
mvn exec:java -Dexec.mainClass="com.simple.agent.LoopEngineDemo" -Dexec.args="1"
```

## Usage Examples

### ReAct Agent with Tools

```java
SimpleChatModel model = new ModelConfig().createModel();

SimpleReActAgent agent = SimpleReActAgent.builder()
        .model(model)
        .systemPrompt("You are a helpful assistant.")
        .maxIters(10)
        .tool(new ReadFileTool())
        .tool(new WriteFileTool())
        .build();

String result = agent.run("Read /tmp/hello.txt and summarize it");
```

### Loop Engine — Daily Triage

```java
SimpleChatModel model = new ModelConfig().createModel();

LoopEngine engine = LoopEngine.builder()
        .model(model)
        .pattern(LoopPattern.dailyTriage())
        .stateDir("/tmp/loop-state")
        .budget(LoopBudget.low())
        .tools(List.of(new ShellCommandTool()))
        .build();

// Run once
LoopEngine.LoopResult result = engine.run("Scan project for issues");

// Schedule daily
engine.scheduleAtFixedRate(Duration.ofDays(1));
```

### Maker/Checker Sub-Agents

```java
SimpleChatModel model = new ModelConfig().createModel();

SubAgent maker = SubAgent.maker(model, null,
        List.of(new ShellCommandTool()), 5);
SubAgent checker = SubAgent.checker(model, null,
        List.of(new ShellCommandTool()), 5);

SubAgent.MakerCheckerResult result =
        SubAgent.executeMakerChecker(maker, checker, "Fix the CSS bug", 2);
```

### MCP Tool Integration

```java
SimpleMcpClient mcpClient = new SimpleMcpClient("filesystem", "http://localhost:3000/sse");
mcpClient.initialize();

// Adapt MCP tools as SimpleTool
List<SimpleTool> mcpTools = McpToolBridge.registerAll(mcpClient);

SimpleReActAgent agent = SimpleReActAgent.builder()
        .model(model)
        .maxIters(8)
        .parallelToolExecution(false)  // MCP tools: concurrencySafe=false
        .build();

for (SimpleTool tool : mcpTools) agent.addTool(tool);
```

### Skill with Python Scripts

```java
SimpleSkill dataSkill = SimpleSkill.builder()
        .name("data_analyzer")
        .description("Data analysis skill with Python scripts")
        .skillContent("Use execute_shell_command to run Python scripts...")
        .addResource("scripts/analyze.py", pythonScript)
        .addTool(new ShellCommandTool())
        .build();

SimpleSkillBox skillBox = new SimpleSkillBox();
skillBox.setWorkDir("/tmp/loop-skills");
skillBox.registerSkill(dataSkill);

SimpleReActAgent agent = SimpleReActAgent.builder()
        .model(model)
        .skillBox(skillBox)
        .tool(skillBox.createLoadSkillTool())
        .tool(skillBox.createReadSkillResourceTool())
        .build();
```

### Memory — Two-Layer Model

```
Conversation → [Compaction triggers] → flush(facts) → memory/YYYY-MM-DD.md (Layer 1)
                                                    ↓ [consolidate]
                                              MEMORY.md (Layer 2)
                                                    ↓ [auto-inject system prompt]
                                              Model Context
```

```java
FileBasedLongTermMemory longTermMemory = new FileBasedLongTermMemory("/tmp/loop-memory");

CompactionMemory memory = new CompactionMemory(
        model, 8, 4, longTermMemory,
        true,   // flushBeforeCompact
        false); // offloadBeforeCompact

SimpleReActAgent agent = SimpleReActAgent.builder()
        .model(model)
        .memory(memory)
        .tool(new MemorySearchTool(longTermMemory))
        .tool(new MemoryGetTool(longTermMemory))
        .build();
```

### Supported Models

```java
ModelConfig config = new ModelConfig();

// OpenAI
SimpleChatModel model = OpenAIModel.gpt4o(apiKey);
SimpleChatModel model = OpenAIModel.gpt4oMini(apiKey);

// DeepSeek
SimpleChatModel model = OpenAIModel.deepseek(apiKey);

// Moonshot (月之暗面)
SimpleChatModel model = OpenAIModel.moonshot(apiKey);

// GLM (智谱)
SimpleChatModel model = OpenAIModel.glm4(apiKey);

// Qwen (阿里)
SimpleChatModel model = OpenAIModel.qwenPlus(apiKey);

// Azure OpenAI
SimpleChatModel model = OpenAIModel.azure("resource", "deployment", apiKey, "2024-02-01");

// Any OpenAI-compatible API
SimpleChatModel model = OpenAIModel.custom(apiUrl, modelName, apiKey);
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

## Key Design Decisions

### Compaction Safety (from agentscope-java)

- Compaction only triggers **before reasoning** (not during `addMessage`), ensuring tool_call + tool_result pairs are never split
- `findSafeCutoffPoint()` prevents cutting inside ASSISTANT(tool_calls) + TOOL(result) pairs
- Summary messages use **USER role** (not SYSTEM), avoiding multiple system messages

### MCP Tool Safety (from agentscope-java)

- MCP tools default `concurrencySafe=false` — the framework cannot know if the remote service has state
- Unsafe tools execute serially, safe tools execute in parallel

### Two-Layer Memory (from agentscope-java)

- **Layer 1** (daily journal): `memory/YYYY-MM-DD.md` — append-only, written by flush
- **Layer 2** (curated memory): `MEMORY.md` — merged by consolidate, auto-injected into system prompt
- Model can access Layer 1 via `memory_search` tool, Layer 2 is always visible

## Project Structure

```
loopAgent/
├── pom.xml
├── loop-agent.properties.example    # Config template (copy to loop-agent.properties)
├── .gitignore
├── src/main/java/com/simple/agent/
│   ├── SimpleReActAgent.java         # ReAct Agent core
│   ├── SimpleChatModel.java          # LLM API client
│   ├── SimpleTool.java              # Tool interface
│   ├── LoopEngineDemo.java          # Loop Engine demo
│   ├── SkillExecutionDemo.java      # Skill execution demo
│   ├── message/                     # Message system
│   ├── event/                       # Event system (Reactor Flux)
│   ├── memory/                      # Memory system
│   ├── skill/                       # Skill system
│   ├── mcp/                         # MCP protocol
│   ├── model/                       # Model factories & config
│   ├── loop/                        # Loop Engine core
│   ├── tool/                        # Built-in tools
│   └── demo/                        # ReAct Agent demos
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
- [agentscope-java](https://github.com/agentscope-java/agentscope-java) — Inspiration for core abstractions

## License

MIT
