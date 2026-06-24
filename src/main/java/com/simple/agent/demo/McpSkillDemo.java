package com.simple.agent.demo;

import com.simple.agent.SimpleChatModel;
import com.simple.agent.SimpleReActAgent;
import com.simple.agent.SimpleTool;
import com.simple.agent.mcp.McpToolBridge;
import com.simple.agent.mcp.SimpleMcpClient;
import com.simple.agent.model.ModelConfig;
import com.simple.agent.skill.SimpleSkill;
import com.simple.agent.skill.SimpleSkillBox;
import com.simple.agent.tool.ReadFileTool;

import java.util.List;

/**
 * MCP 和 SKILL 能力测试 Demo。
 * <p>
 * 演示：
 * 1. MCP：连接远端 MCP Server，发现工具，通过 McpToolBridge 注册到 Agent
 * 2. SKILL：定义技能，通过 SkillBox 管理，模型按需加载技能
 * 3. MCP + SKILL：技能关联 MCP 工具，加载技能后 MCP 工具变为可用
 */
public class McpSkillDemo {

    private static final ModelConfig config = new ModelConfig();

    private static SimpleChatModel createModel() {
        return config.createModel();
    }

    // ==================== 测试1: SKILL 技能管理 ====================

    /**
     * 演示技能的注册、发现、加载流程。
     * <p>
     * 流程：
     * 1. 定义两个技能：代码审查、文档生成
     * 2. 注册到 SkillBox
     * 3. Agent 系统提示中自动列出可用技能
     * 4. 模型通过 load_skill 工具按需加载技能
     * 5. 加载后技能指令注入上下文，关联工具变为可用
     */
    private static void testSkill() throws InterruptedException {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试1: SKILL 技能管理");
        System.out.println("=".repeat(60));

        SimpleChatModel model = createModel();

        // 定义技能1：代码审查
        SimpleSkill codeReviewSkill = SimpleSkill.builder()
                .name("code_review")
                .description("代码审查技能，帮助审查代码质量、发现潜在问题")
                .skillContent("你是一个代码审查专家。请按以下步骤审查代码：\n"
                        + "1. 检查代码风格和命名规范\n"
                        + "2. 检查潜在的性能问题\n"
                        + "3. 检查安全漏洞\n"
                        + "4. 检查异常处理\n"
                        + "5. 给出改进建议\n\n"
                        + "使用 read_file 工具读取代码文件进行审查。")
                .addResource("checklist.md", "# 代码审查清单\n- [ ] 命名规范\n- [ ] 性能\n- [ ] 安全\n- [ ] 异常处理")
                .addTool(new ReadFileTool())  // 技能关联工具
                .build();

        // 定义技能2：文档生成
        SimpleSkill docGenSkill = SimpleSkill.builder()
                .name("doc_generator")
                .description("文档生成技能，帮助生成 API 文档、README 等")
                .skillContent("你是一个技术文档专家。请按以下格式生成文档：\n"
                        + "1. 概述\n"
                        + "2. 快速开始\n"
                        + "3. API 参考\n"
                        + "4. 示例\n"
                        + "5. FAQ\n\n"
                        + "使用 read_file 工具读取源代码来生成文档。")
                .addResource("template.md", "# 文档模板\n## 概述\n## 快速开始\n## API\n## 示例")
                .build();

        // 创建 SkillBox 并注册技能
        SimpleSkillBox skillBox = new SimpleSkillBox();
        skillBox.registerSkill(codeReviewSkill);
        skillBox.registerSkill(docGenSkill);

        // 创建 Agent，注册 load_skill 和 read_skill_resource 工具
        SimpleReActAgent agent = SimpleReActAgent.builder()
                .model(model)
                .systemPrompt("你是一个有用的助手。如果需要使用特定能力，请先加载对应的技能。请使用中文回复。")
                .maxIters(8)
                .skillBox(skillBox)
                .tool(skillBox.createLoadSkillTool())
                .tool(skillBox.createReadSkillResourceTool())
                .build();

        // 让模型自己决定加载哪个技能
        System.out.println("\n--- 请模型审查一段代码 ---");
        String result = agent.run("请帮我审查一下 /tmp/test_code.java 这个文件的代码质量");
        System.out.println("Agent: " + result);

        System.out.println("\n[结论] 模型通过 load_skill 工具按需加载技能，"
                + "加载后技能指令注入上下文，关联工具变为可用");
    }

    // ==================== 测试2: MCP 工具集成 ====================

    /**
     * 演示 MCP 工具的连接、发现和调用。
     * <p>
     * 前提：需要启动一个 MCP Server，如 npx @anthropic/mcp-server-filesystem
     * <p>
     * 流程：
     * 1. 创建 SimpleMcpClient，连接 MCP Server
     * 2. 初始化：发现远端工具
     * 3. 通过 McpToolBridge 将远端工具适配为 SimpleTool
     * 4. 注册到 Agent，模型可直接调用远端工具
     */
    private static void testMcp() throws InterruptedException {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试2: MCP 工具集成");
        System.out.println("=".repeat(60));

        // MCP Server URL（需要先启动 MCP Server）
        String mcpSseUrl = "http://localhost:3000/sse";

        System.out.println("\n请确保 MCP Server 已启动: " + mcpSseUrl);
        System.out.println("例如: npx @anthropic/mcp-server-filesystem /tmp\n");

        SimpleChatModel model = createModel();

        try {
            // Step 1: 创建 MCP 客户端并初始化
            SimpleMcpClient mcpClient = new SimpleMcpClient("filesystem-server", mcpSseUrl);
            mcpClient.initialize();

            // Step 2: 查看发现的工具
            System.out.println("\n--- 发现的 MCP 工具 ---");
            for (SimpleMcpClient.McpToolInfo tool : mcpClient.getTools()) {
                System.out.println("  - " + tool.name + ": " + tool.description);
            }

            // Step 3: 通过 McpToolBridge 适配为 SimpleTool
            List<SimpleTool> mcpTools = McpToolBridge.registerAll(mcpClient);
            System.out.println("\n已适配 " + mcpTools.size() + " 个 MCP 工具为 SimpleTool");

            // Step 4: 创建 Agent，注册 MCP 工具
            SimpleReActAgent agent = SimpleReActAgent.builder()
                    .model(model)
                    .systemPrompt("你是一个有用的助手。你可以使用文件系统工具来操作文件。请使用中文回复。")
                    .maxIters(8)
                    .parallelToolExecution(false)  // MCP 工具 concurrencySafe=false，串行执行
                    .build();

            for (SimpleTool tool : mcpTools) {
                agent.addTool(tool);
            }

            // Step 5: 使用 MCP 工具
            System.out.println("\n--- 让模型使用 MCP 工具 ---");
            String result = agent.run("请列出 /tmp 目录下的文件");
            System.out.println("Agent: " + result);

            mcpClient.close();

        } catch (Exception e) {
            System.out.println("\n[MCP 连接失败] " + e.getMessage());
            System.out.println("请确保 MCP Server 已启动，跳过 MCP 测试");
            System.out.println("\n[模拟演示] MCP 工具集成流程：");
            System.out.println("1. SimpleMcpClient 连接 MCP Server (SSE)");
            System.out.println("2. initialize() → 发现远端工具");
            System.out.println("3. McpToolBridge.registerAll() → 适配为 SimpleTool");
            System.out.println("4. 注册到 Agent → 模型可直接调用远端工具");
            System.out.println("5. MCP 工具默认 concurrencySafe=false，串行执行");
        }
    }

    // ==================== 测试3: MCP + SKILL 联合 ====================

    /**
     * 演示技能关联 MCP 工具：加载技能后，MCP 工具变为可用。
     * <p>
     * 场景：文件管理技能，关联 MCP 文件系统工具。
     * 模型先加载技能，然后通过 MCP 工具操作文件。
     */
    private static void testMcpWithSkill() throws InterruptedException {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试3: MCP + SKILL 联合");
        System.out.println("=".repeat(60));

        String mcpSseUrl = "http://localhost:3000/sse";

        SimpleChatModel model = createModel();

        try {
            // 创建 MCP 客户端
            SimpleMcpClient mcpClient = new SimpleMcpClient("filesystem-server", mcpSseUrl);
            mcpClient.initialize();

            // 适配 MCP 工具
            List<SimpleTool> mcpTools = McpToolBridge.registerAll(mcpClient);

            // 定义技能，关联 MCP 工具
            SimpleSkill fileManageSkill = SimpleSkill.builder()
                    .name("file_manager")
                    .description("文件管理技能，可以读写文件、列出目录等。通过 MCP 文件系统工具操作。")
                    .skillContent("你是一个文件管理专家。请使用 MCP 文件系统工具帮助用户管理文件。\n"
                            + "注意：所有文件操作通过远端 MCP 工具执行，默认串行执行。")
                    .build();

            // 将 MCP 工具关联到技能
            for (SimpleTool mcpTool : mcpTools) {
                fileManageSkill.addTool(mcpTool);  // 关联工具到技能
            }

            // 创建 SkillBox
            SimpleSkillBox skillBox = new SimpleSkillBox();
            skillBox.registerSkill(fileManageSkill);

            // 创建 Agent
            SimpleReActAgent agent = SimpleReActAgent.builder()
                    .model(model)
                    .systemPrompt("你是一个有用的助手。如果需要操作文件，请先加载 file_manager 技能。请使用中文回复。")
                    .maxIters(10)
                    .skillBox(skillBox)
                    .tool(skillBox.createLoadSkillTool())
                    .tool(skillBox.createReadSkillResourceTool())
                    .build();

            System.out.println("\n--- 让模型通过技能使用 MCP 工具 ---");
            String result = agent.run("请帮我查看 /tmp 目录下有哪些文件");
            System.out.println("Agent: " + result);

            mcpClient.close();

        } catch (Exception e) {
            System.out.println("\n[MCP 连接失败] " + e.getMessage());
            System.out.println("\n[模拟演示] MCP + SKILL 联合流程：");
            System.out.println("1. 创建 MCP 客户端，连接远端 MCP Server");
            System.out.println("2. McpToolBridge.registerAll() → 适配 MCP 工具");
            System.out.println("3. 定义技能，关联 MCP 工具（skill.addTool(mcpTool)）");
            System.out.println("4. 注册技能到 SkillBox");
            System.out.println("5. 模型通过 load_skill 加载技能 → MCP 工具变为可用");
            System.out.println("6. 模型调用 MCP 工具操作远端服务");
        }
    }

    // ==================== 测试4: 纯本地 SKILL（无需 MCP Server） ====================

    /**
     * 演示纯本地技能，不需要 MCP Server。
     * <p>
     * 场景：数据分析技能，使用本地 read_file 工具。
     */
    private static void testLocalSkill() throws InterruptedException {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试4: 纯本地 SKILL（无需 MCP Server）");
        System.out.println("=".repeat(60));

        SimpleChatModel model = createModel();

        // 定义数据分析技能
        SimpleSkill dataAnalysisSkill = SimpleSkill.builder()
                .name("data_analyst")
                .description("数据分析技能，帮助分析数据文件、生成报告")
                .skillContent("你是一个数据分析专家。请按以下步骤分析数据：\n"
                        + "1. 使用 read_file 工具读取数据文件\n"
                        + "2. 分析数据特征和趋势\n"
                        + "3. 给出关键发现和建议\n"
                        + "4. 如有需要，生成分析报告")
                .addResource("report_template.md", "# 数据分析报告模板\n## 数据概览\n## 关键发现\n## 趋势分析\n## 建议")
                .addTool(new ReadFileTool())
                .build();

        // 定义翻译技能
        SimpleSkill translateSkill = SimpleSkill.builder()
                .name("translator")
                .description("翻译技能，支持中英文互译")
                .skillContent("你是一个专业翻译。请根据用户需求进行中英文互译。\n"
                        + "规则：\n"
                        + "- 保持原文的语气和风格\n"
                        + "- 专业术语保留原文并加注释\n"
                        + "- 翻译后进行校对")
                .build();

        // 创建 SkillBox
        SimpleSkillBox skillBox = new SimpleSkillBox();
        skillBox.registerSkill(dataAnalysisSkill);
        skillBox.registerSkill(translateSkill);

        // 创建 Agent
        SimpleReActAgent agent = SimpleReActAgent.builder()
                .model(model)
                .systemPrompt("你是一个有用的助手。如果需要使用特定能力，请先加载对应的技能。请使用中文回复。")
                .maxIters(8)
                .skillBox(skillBox)
                .tool(skillBox.createLoadSkillTool())
                .tool(skillBox.createReadSkillResourceTool())
                .build();

        // 测试1：需要数据分析技能的任务
        System.out.println("\n--- 测试数据分析技能 ---");
        String result1 = agent.run("请帮我分析一下 /tmp/data.csv 文件中的数据");
        System.out.println("Agent: " + result1);

        // 测试2：需要翻译技能的任务
        System.out.println("\n--- 测试翻译技能 ---");
        agent.clearContext();
        String result2 = agent.run("请把 'Hello World, this is a test of the translation skill.' 翻译成中文");
        System.out.println("Agent: " + result2);

        System.out.println("\n[结论] 模型根据任务需求自动选择加载不同技能，"
                + "加载后技能指令注入上下文，关联工具变为可用");
    }

    // ==================== 主入口 ====================

    public static void main(String[] args) throws InterruptedException {
        System.out.println("SimpleAgent MCP & SKILL 能力测试");

        String test = args.length > 0 ? args[0] : "4";

        switch (test) {
            case "1" -> testSkill();
            case "2" -> testMcp();
            case "3" -> testMcpWithSkill();
            case "4" -> testLocalSkill();
            case "all" -> {
                testSkill();
                testMcp();
                testMcpWithSkill();
                testLocalSkill();
            }
            default -> System.out.println("用法: java ... McpSkillDemo [1|2|3|4|all]");
        }
    }
}
