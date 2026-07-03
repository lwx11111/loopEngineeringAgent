package com.harness.agent.demo;

import com.harness.agent.HarnessChatModel;
import com.harness.agent.react.HarnessReActAgent;
import com.harness.agent.memory.CompactionMemory;
import com.harness.agent.model.ModelConfig;
import com.harness.agent.tool.MemoryGetTool;
import com.harness.agent.tool.MemorySearchTool;
import com.harness.agent.workspace.WorkspaceManager;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.stream.Stream;

/**
 * WorkspaceManager 功能测试 Demo。
 * <p>
 * 参考 agentscope-java 工作区概念，测试：
 * 1. 工作区初始化 — 自动创建目录结构和默认文件
 * 2. 静态资产读写 — AGENTS.md / KNOWLEDGE.md
 * 3. 长期记忆读写 — MEMORY.md + 每日账本
 * 4. 记忆搜索 — searchMemory / readFileLines
 * 5. 合并 — consolidate（每日账本 → MEMORY.md）
 * 6. Offload — 保存原始消息到 offload/
 * 7. 系统提示注入 — buildWorkspaceContext()
 * 8. Agent 集成 — workspace + CompactionMemory + memory_search 完整流程
 * <p>
 * 工作区路径：项目根目录下的 .loopAgent/workspace/
 */
public class WorkspaceDemo {

    private static final ModelConfig config = new ModelConfig();

    /** 使用项目默认工作区 */
    private static final WorkspaceManager workspace = new WorkspaceManager();

    private static HarnessChatModel createModel() {
        return config.createModel();
    }

    // ==================== 测试1: 工作区初始化 ====================

    private static void testInit() {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试1: 工作区初始化");
        System.out.println("=".repeat(60));

        System.out.println("\n--- 工作区根目录 ---");
        System.out.println(workspace.getWorkspace());

        System.out.println("\n--- 目录结构 ---");
        printTree(workspace.getWorkspace(), "");

        System.out.println("\n--- 默认文件内容 ---");
        System.out.println("AGENTS.md:\n" + workspace.readAgentsMd());
        System.out.println("\nMEMORY.md:\n" + workspace.readMemoryMd());
        System.out.println("\nKNOWLEDGE.md:\n" + workspace.readKnowledgeMd());

        // 验证目录都存在
        assert Files.isDirectory(workspace.getMemoryDir()) : "memory/ 不存在";
        assert Files.isDirectory(workspace.getKnowledgeDir()) : "knowledge/ 不存在";
        assert Files.isDirectory(workspace.getSkillsDir()) : "skills/ 不存在";
        assert Files.isDirectory(workspace.getPlansDir()) : "plans/ 不存在";
        assert Files.isDirectory(workspace.getAgentsDir()) : "agents/ 不存在";
        assert Files.isDirectory(workspace.getStateDir()) : "state/ 不存在";
        assert Files.isDirectory(workspace.getOffloadDir()) : "offload/ 不存在";

        System.out.println("\n[PASS] 工作区初始化完成，所有目录和默认文件已创建");
    }

    // ==================== 测试2: 静态资产读写 ====================

    private static void testStaticAssets() {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试2: 静态资产读写 — AGENTS.md / KNOWLEDGE.md");
        System.out.println("=".repeat(60));

        // 自定义 AGENTS.md（模拟工程师编辑）
        String customPersona = "# AI 助手\n\n"
                + "你是一个专业的 Java 开发助手。\n\n"
                + "## 行为约定\n"
                + "- 使用中文回复\n"
                + "- 代码示例使用 Java\n"
                + "- 优先推荐 Spring Boot 方案\n";
        try {
            Files.writeString(workspace.getWorkspace().resolve("AGENTS.md"), customPersona);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }

        // 自定义 KNOWLEDGE.md
        String customKnowledge = "# 项目知识\n\n"
                + "## 技术栈\n"
                + "- Java 17 + Spring Boot 3.x\n"
                + "- Maven 构建\n"
                + "- MySQL + Redis\n\n"
                + "## 编码规范\n"
                + "- 使用 Lombok 减少样板代码\n"
                + "- RESTful API 设计\n";
        try {
            Files.writeString(workspace.getKnowledgeDir().resolve("KNOWLEDGE.md"), customKnowledge);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }

        // 读取验证
        String readPersona = workspace.readAgentsMd();
        String readKnowledge = workspace.readKnowledgeMd();

        System.out.println("AGENTS.md (读取):\n" + readPersona);
        System.out.println("\nKNOWLEDGE.md (读取):\n" + readKnowledge);

        assert readPersona.contains("Java 开发助手") : "AGENTS.md 内容不正确";
        assert readKnowledge.contains("Spring Boot 3.x") : "KNOWLEDGE.md 内容不正确";

        System.out.println("\n[PASS] 静态资产读写正常");
    }

    // ==================== 测试3: 长期记忆读写 ====================

    private static void testMemory() {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试3: 长期记忆读写 — MEMORY.md + 每日账本");
        System.out.println("=".repeat(60));

        // 写入 MEMORY.md
        workspace.writeMemoryMd("- 用户名叫张三\n- 用户喜欢打篮球\n- 项目使用 Spring Boot 3.x\n");

        // 追加每日账本
        workspace.appendTodayDailyMemory("\n## Flush — test1\n- 用户今天心情不错\n- 用户正在学习 AI Agent\n");
        workspace.appendTodayDailyMemory("\n## Flush — test2\n- 用户偏好深色主题\n");

        // 读取验证
        System.out.println("--- MEMORY.md ---");
        System.out.println(workspace.readMemoryMd());

        System.out.println("--- 今日账本 ---");
        System.out.println(workspace.readDailyMemory(LocalDate.now()));

        System.out.println("--- 记忆文件列表 ---");
        for (String p : workspace.listMemoryFilePaths()) {
            System.out.println("  " + p);
        }

        // 读取指定行范围
        System.out.println("\n--- MEMORY.md 第1-2行 ---");
        System.out.println(workspace.readFileLines("MEMORY.md", 1, 2));

        System.out.println("[PASS] 长期记忆读写正常");
    }

    // ==================== 测试4: 记忆搜索 ====================

    private static void testSearch() {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试4: 记忆搜索 — searchMemory");
        System.out.println("=".repeat(60));

        // 搜索 "张三"
        System.out.println("\n--- 搜索 '张三' ---");
        var results1 = workspace.searchMemory("张三");
        for (var r : results1) {
            System.out.println(r);
        }

        // 搜索 "Spring Boot"
        System.out.println("--- 搜索 'Spring Boot' ---");
        var results2 = workspace.searchMemory("Spring Boot");
        for (var r : results2) {
            System.out.println(r);
        }

        // 搜索不存在的关键词
        System.out.println("--- 搜索 '不存在' ---");
        var results3 = workspace.searchMemory("不存在");
        System.out.println("结果数: " + results3.size());

        assert !results1.isEmpty() : "搜索'张三'应该有结果";
        assert !results2.isEmpty() : "搜索'Spring Boot'应该有结果";
        assert results3.isEmpty() : "搜索'不存在'应该无结果";

        System.out.println("\n[PASS] 记忆搜索正常");
    }

    // ==================== 测试5: 合并 (Consolidation) ====================

    private static void testConsolidate() {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试5: 合并 — 每日账本 → MEMORY.md");
        System.out.println("=".repeat(60));

        System.out.println("--- 合并前 MEMORY.md ---");
        System.out.println(workspace.readMemoryMd());

        System.out.println("--- 合并前每日账本 ---");
        System.out.println(workspace.readDailyMemory(LocalDate.now()));

        // 执行合并
        workspace.consolidate();

        System.out.println("--- 合并后 MEMORY.md ---");
        String merged = workspace.readMemoryMd();
        System.out.println(merged);

        // 验证合并后包含每日账本中的新条目
        assert merged.contains("心情不错") || merged.contains("深色主题")
                : "合并后 MEMORY.md 应包含每日账本中的新条目";

        System.out.println("\n[PASS] 合并正常");
    }

    // ==================== 测试6: Offload ====================

    private static void testOffload() {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试6: Offload — 保存原始消息");
        System.out.println("=".repeat(60));

        String content = "# Conversation Offload\n\n"
                + "[USER]: 我叫张三\n"
                + "[ASSISTANT]: 好的，我记住了\n";

        String path = workspace.offloadMessages(content);
        System.out.println("Offload 路径: " + path);

        // 验证文件存在
        assert path != null : "Offload 应该返回路径";
        assert Files.exists(workspace.getWorkspace().resolve(path)) : "Offload 文件应该存在";

        // 读取 offload 文件
        String offloadContent = workspace.readFileLines(path, 1, 5);
        System.out.println("Offload 内容:\n" + offloadContent);

        System.out.println("\n[PASS] Offload 正常");
    }

    // ==================== 测试7: 系统提示注入 ====================

    private static void testBuildContext() {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试7: 系统提示注入 — buildWorkspaceContext()");
        System.out.println("=".repeat(60));

        String context = workspace.buildWorkspaceContext();
        System.out.println(context);

        // 验证包含三部分
        assert context.contains("Persona (AGENTS.md)") : "应包含 Persona 部分";
        assert context.contains("Domain Knowledge") : "应包含 Knowledge 部分";
        assert context.contains("Long-term Memory") : "应包含 Memory 部分";
        assert context.contains("Java 开发助手") : "应包含 AGENTS.md 内容";
        assert context.contains("Spring Boot 3.x") : "应包含 KNOWLEDGE.md 内容";

        System.out.println("[PASS] 系统提示注入正常，包含 AGENTS.md + KNOWLEDGE.md + MEMORY.md");
    }

    // ==================== 测试8: Agent 集成 ====================

    private static void testAgentIntegration() throws InterruptedException {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试8: Agent 集成 — workspace + CompactionMemory + memory_search");
        System.out.println("=".repeat(60));

        // 自定义 AGENTS.md
        try {
            Files.writeString(workspace.getWorkspace().resolve("AGENTS.md"),
                    "# 贴心助手\n\n你是一个贴心的个人助手，善于记住用户的偏好和信息。\n\n"
                            + "## 约定\n- 使用中文回复\n- 主动回忆用户信息\n");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }

        HarnessChatModel model = createModel();

        // CompactionMemory + workspace
        CompactionMemory memory = new CompactionMemory(model, 8, 4, workspace, true, false);

        HarnessReActAgent agent = HarnessReActAgent.builder()
                .model(model)
                .systemPrompt("你是一个贴心的助手。")
                .maxIters(5)
                .memory(memory)
                .workspace(workspace)
                .tool(new MemorySearchTool(workspace))
                .tool(new MemoryGetTool(workspace))
                .build();

        System.out.println("\n--- 第1轮: 告诉个人信息 ---");
        String r1 = agent.run("我叫王五，我喜欢编程和打乒乓球，我在做 AI Agent 开发");
        System.out.println("Agent: " + r1);

        System.out.println("\n--- 第2轮: 填充上下文 ---");
        String r2 = agent.run("给我讲一个关于编程的笑话");
        System.out.println("Agent: " + r2);

        System.out.println("\n--- 第3轮: 继续填充 ---");
        String r3 = agent.run("再讲一个关于乒乓球的笑话");
        System.out.println("Agent: " + r3);

        System.out.println("\n--- 第4轮: 问个人信息（可能已压缩） ---");
        String r4 = agent.run("你还记得我的名字和爱好吗？如果不记得，请用 memory_search 搜索");
        System.out.println("Agent: " + r4);

        // 查看工作区状态
        System.out.println("\n--- 工作区状态 ---");
        System.out.println("MEMORY.md:\n" + workspace.readMemoryMd());
        String daily = workspace.readDailyMemory(LocalDate.now());
        System.out.println("今日账本: " + (daily.isEmpty() ? "(空)" : "\n" + daily));
        System.out.println("摘要: " + (memory.getSummary().isEmpty() ? "(无)"
                : memory.getSummary().substring(0, Math.min(150, memory.getSummary().length())) + "..."));

        System.out.println("\n--- 目录结构 ---");
        printTree(workspace.getWorkspace(), "");

        System.out.println("\n[PASS] Agent 集成测试完成");
    }

    // ==================== 工具方法 ====================

    private static void printTree(Path dir, String prefix) {
        System.out.println(prefix + dir.getFileName() + "/");
        try (Stream<Path> stream = Files.list(dir)) {
            stream.sorted().forEach(p -> {
                if (Files.isDirectory(p)) {
                    printTree(p, prefix + "  ");
                } else {
                    System.out.println(prefix + "  " + p.getFileName());
                }
            });
        } catch (Exception e) {
            // ignore
        }
    }

    // ==================== 主入口 ====================

    public static void main(String[] args) throws InterruptedException {
        System.out.println("WorkspaceManager 功能测试");
        System.out.println("参考 agentscope-java 工作区概念");
        System.out.println("工作区路径: " + workspace.getWorkspace());

        String test = args.length > 0 ? args[0] : "all";

        switch (test) {
            case "1" -> testInit();
            case "2" -> testStaticAssets();
            case "3" -> testMemory();
            case "4" -> testSearch();
            case "5" -> testConsolidate();
            case "6" -> testOffload();
            case "7" -> testBuildContext();
            case "8" -> testAgentIntegration();
            case "local" -> {
                // 本地测试（不调模型），1-7
                testInit();
                testStaticAssets();
                testMemory();
                testSearch();
                testConsolidate();
                testOffload();
                testBuildContext();
            }
            case "all" -> {
                testInit();
                testStaticAssets();
                testMemory();
                testSearch();
                testConsolidate();
                testOffload();
                testBuildContext();
                testAgentIntegration();
            }
            default -> System.out.println("用法: java ... WorkspaceDemo [1-8|local|all]");
        }
    }
}
