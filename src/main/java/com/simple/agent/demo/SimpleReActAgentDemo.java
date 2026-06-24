package com.simple.agent.demo;

import com.simple.agent.SimpleChatModel;
import com.simple.agent.SimpleReActAgent;
import com.simple.agent.memory.CompactionMemory;
import com.simple.agent.memory.FileBasedLongTermMemory;
import com.simple.agent.memory.InMemoryMemory;
import com.simple.agent.memory.WindowMemory;
import com.simple.agent.model.ModelConfig;
import com.simple.agent.tool.MemoryGetTool;
import com.simple.agent.tool.MemorySearchTool;

/**
 * 上下文与记忆能力测试 Demo。
 * <p>
 * 参考 agentscope-java 两层记忆模型，演示：
 * 1. 短期记忆：WindowMemory（滑动窗口）
 * 2. 长期记忆：CompactionMemory + FileBasedLongTermMemory（flush + 摘要压缩）
 * 3. 上下文压缩：超过阈值自动压缩，flush 重要信息到每日账本
 * 4. 记忆搜索：memory_search / memory_get 工具访问长期记忆
 * 5. 合并：将每日账本合并到 MEMORY.md（自动注入系统提示）
 */
public class SimpleReActAgentDemo {

    // ===== 模型配置 =====
    private static final ModelConfig config = new ModelConfig();
    private static final String MEMORY_BASE_DIR = "/tmp/loopAgent-memory";

    private static SimpleChatModel createModel(boolean stream) {
        return SimpleChatModel.builder()
                .apiUrl(config.getApiUrl())
                .apiKey(config.getApiKey())
                .modelName(config.getModelName())
                .temperature(0.1)
                .stream(stream)
                .build();
    }

    // ==================== 测试1: 短期记忆 — WindowMemory ====================

    /**
     * 演示滑动窗口记忆：只保留最近 N 条消息，超出的旧消息自动丢弃。
     * <p>
     * 对话流程：
     * 1. 告诉 agent 我的名字和爱好（第1-2轮）
     * 2. 继续聊其他话题（第3-4轮，把名字挤出窗口）
     * 3. 问 agent 我的名字 → 应该不记得了（已被窗口裁掉）
     */
    private static void testWindowMemory() throws InterruptedException {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试1: 短期记忆 — WindowMemory (窗口大小=6)");
        System.out.println("=".repeat(60));

        SimpleChatModel model = createModel(false);

        SimpleReActAgent agent = SimpleReActAgent.builder()
                .model(model)
                .systemPrompt("你是一个有用的助手。请使用中文回复。")
                .maxIters(3)
                .memory(new WindowMemory(6))  // 只保留最近6条消息
                .build();

        // 第1轮：告诉名字
        System.out.println("\n--- 第1轮: 告诉名字 ---");
        String r1 = agent.run("我叫张三，记住我的名字");
        System.out.println("Agent: " + r1);
        System.out.println("上下文消息数: " + agent.getMemory().size());

        // 第2轮：告诉爱好
        System.out.println("\n--- 第2轮: 告诉爱好 ---");
        String r2 = agent.run("我喜欢打篮球");
        System.out.println("Agent: " + r2);
        System.out.println("上下文消息数: " + agent.getMemory().size());

        // 第3轮：聊其他话题
        System.out.println("\n--- 第3轮: 聊其他话题 ---");
        String r3 = agent.run("今天天气怎么样？");
        System.out.println("Agent: " + r3);
        System.out.println("上下文消息数: " + agent.getMemory().size());

        // 第4轮：问名字 → 窗口可能已裁掉
        System.out.println("\n--- 第4轮: 问名字（可能已不记得） ---");
        String r4 = agent.run("你还记得我的名字吗？");
        System.out.println("Agent: " + r4);
        System.out.println("上下文消息数: " + agent.getMemory().size());

        System.out.println("\n[结论] WindowMemory 只保留最近N条，旧消息被丢弃，无法回忆");
    }

    // ==================== 测试2: 长期记忆 — CompactionMemory + flush ====================

    /**
     * 演示带长期记忆的压缩：超过阈值时自动压缩，flush 重要信息到每日账本。
     * <p>
     * 对话流程：
     * 1. 告诉 agent 个人信息（名字、爱好、工作）
     * 2. 继续聊其他话题，触发压缩
     * 3. 问 agent 个人信息 → 摘要中可能丢失细节
     * 4. 让 agent 用 memory_search 搜索 → 能找到
     */
    private static void testCompactionMemory() throws InterruptedException {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试2: 长期记忆 — CompactionMemory (flush=true)");
        System.out.println("=".repeat(60));

        SimpleChatModel model = createModel(false);

        // 长期记忆管理器
        FileBasedLongTermMemory longTermMemory = new FileBasedLongTermMemory(MEMORY_BASE_DIR);

        // CompactionMemory: 超过8条触发压缩，保留最近4条，flush=true
        CompactionMemory compactionMemory = new CompactionMemory(
                model, 8, 4, longTermMemory, true, false);

        // 创建带 memory_search / memory_get 工具的 agent
        SimpleReActAgent agent = SimpleReActAgent.builder()
                .model(model)
                .systemPrompt("你是一个有用的助手。如果需要回忆之前的信息，请使用 memory_search 工具搜索。请使用中文回复。")
                .maxIters(5)
                .memory(compactionMemory)
                .tool(new MemorySearchTool(longTermMemory))
                .tool(new MemoryGetTool(longTermMemory))
                .build();

        // 第1轮：告诉名字
        System.out.println("\n--- 第1轮: 告诉名字 ---");
        String r1 = agent.run("我叫张三，请记住我的名字");
        System.out.println("Agent: " + r1);
        System.out.println("上下文消息数: " + compactionMemory.size());

        // 第2轮：告诉爱好
        System.out.println("\n--- 第2轮: 告诉爱好 ---");
        String r2 = agent.run("我喜欢打篮球和游泳");
        System.out.println("Agent: " + r2);
        System.out.println("上下文消息数: " + compactionMemory.size());

        // 第3轮：告诉工作
        System.out.println("\n--- 第3轮: 告诉工作 ---");
        String r3 = agent.run("我在一家互联网公司做Java开发");
        System.out.println("Agent: " + r3);
        System.out.println("上下文消息数: " + compactionMemory.size());

        // 第4轮：聊其他话题（填充上下文，触发压缩）
        System.out.println("\n--- 第4轮: 聊其他话题 ---");
        String r4 = agent.run("给我讲一个有趣的故事");
        System.out.println("Agent: " + r4);
        System.out.println("上下文消息数: " + compactionMemory.size());

        // 检查是否已压缩
        String summary = compactionMemory.getSummary();
        System.out.println("当前摘要: " + (summary.isEmpty() ? "(无)" : summary.substring(0, Math.min(100, summary.length())) + "..."));

        // 如果还没压缩，再聊一轮
        if (summary.isEmpty()) {
            System.out.println("\n--- 第5轮: 继续填充 ---");
            String r5 = agent.run("再给我讲一个笑话");
            System.out.println("Agent: " + r5);
            System.out.println("上下文消息数: " + compactionMemory.size());
            summary = compactionMemory.getSummary();
            System.out.println("当前摘要: " + (summary.isEmpty() ? "(无)" : summary.substring(0, Math.min(100, summary.length())) + "..."));
        }

        // 第6轮：问个人信息（压缩后可能不记得细节）
        System.out.println("\n--- 最后一轮: 问个人信息 ---");
        String r6 = agent.run("你还记得我的名字、爱好和工作吗？如果不记得，请用 memory_search 搜索");
        System.out.println("Agent: " + r6);

        // 查看每日账本内容
        System.out.println("\n--- 每日账本内容 ---");
        String dailyContent = longTermMemory.readDailyMemory(java.time.LocalDate.now());
        if (!dailyContent.isEmpty()) {
            System.out.println("memory/" + java.time.LocalDate.now() + ".md:");
            System.out.println(dailyContent.length() > 500 ? dailyContent.substring(0, 500) + "..." : dailyContent);
        } else {
            System.out.println("(每日账本为空，flush 未触发或无新记忆)");
        }

        System.out.println("\n[结论] CompactionMemory 压缩前 flush 重要信息到每日账本，"
                + "模型可通过 memory_search 工具搜索到");
    }

    // ==================== 测试3: 长期记忆合并 — consolidate ====================

    /**
     * 演示将每日账本合并到 MEMORY.md，然后新对话自动注入。
     * <p>
     * 流程：
     * 1. 上一轮对话的 flush 已写入每日账本
     * 2. 调用 consolidate 将每日账本合并到 MEMORY.md
     * 3. 新对话中，MEMORY.md 内容自动注入系统提示，模型直接知道用户信息
     */
    private static void testConsolidate() throws InterruptedException {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试3: 长期记忆合并 — consolidate → MEMORY.md 自动注入");
        System.out.println("=".repeat(60));

        SimpleChatModel model = createModel(false);
        FileBasedLongTermMemory longTermMemory = new FileBasedLongTermMemory(MEMORY_BASE_DIR);

        // 先查看当前状态
        String memoryMd = longTermMemory.readMemoryMd();
        String dailyContent = longTermMemory.readDailyMemory(java.time.LocalDate.now());

        System.out.println("\n--- 合并前 ---");
        System.out.println("MEMORY.md: " + (memoryMd.isEmpty() ? "(空)" : memoryMd.substring(0, Math.min(200, memoryMd.length())) + "..."));
        System.out.println("每日账本: " + (dailyContent.isEmpty() ? "(空)" : "有内容，长度=" + dailyContent.length()));

        // 合并
        System.out.println("\n--- 执行合并 (consolidate) ---");
        longTermMemory.consolidate();

        // 查看合并后
        String memoryMdAfter = longTermMemory.readMemoryMd();
        System.out.println("\n--- 合并后 ---");
        System.out.println("MEMORY.md: " + (memoryMdAfter.isEmpty() ? "(空)" : memoryMdAfter.substring(0, Math.min(300, memoryMdAfter.length())) + "..."));

        // 新对话，使用 CompactionMemory（MEMORY.md 自动注入）
        if (!memoryMdAfter.isEmpty()) {
            System.out.println("\n--- 新对话（MEMORY.md 自动注入） ---");
            CompactionMemory newMemory = new CompactionMemory(
                    model, 20, 10, longTermMemory, false, false);

            SimpleReActAgent newAgent = SimpleReActAgent.builder()
                    .model(model)
                    .systemPrompt("你是一个有用的助手。请使用中文回复。")
                    .maxIters(3)
                    .memory(newMemory)
                    .build();

            String result = newAgent.run("你知道我的名字和爱好吗？");
            System.out.println("Agent: " + result);

            System.out.println("\n[结论] MEMORY.md 合并后自动注入系统提示，模型无需调用工具即可回忆");
        } else {
            System.out.println("\n[跳过] MEMORY.md 为空，请先运行测试2生成每日账本");
        }
    }

    // ==================== 测试4: 记忆搜索工具 ====================

    /**
     * 演示 memory_search / memory_get 工具的使用。
     */
    private static void testMemorySearch() throws InterruptedException {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试4: 记忆搜索工具 — memory_search / memory_get");
        System.out.println("=".repeat(60));

        SimpleChatModel model = createModel(false);
        FileBasedLongTermMemory longTermMemory = new FileBasedLongTermMemory(MEMORY_BASE_DIR);

        // 先写入一些测试数据到 MEMORY.md
        longTermMemory.writeMemoryMd(
                "- 用户名叫张三\n"
                        + "- 用户喜欢打篮球和游泳\n"
                        + "- 用户在一家互联网公司做Java开发\n"
                        + "- 用户偏好深色主题\n"
                        + "- 项目使用 Spring Boot 3.x\n");

        // 写入一些测试数据到每日账本
        longTermMemory.appendTodayDailyMemory(
                "\n## Memory Flush — test\n- 用户今天心情不错\n- 用户正在学习 AI Agent 开发\n");

        SimpleReActAgent agent = SimpleReActAgent.builder()
                .model(model)
                .systemPrompt("你是一个有用的助手。如果需要查找用户信息，请使用 memory_search 工具。请使用中文回复。")
                .maxIters(5)
                .memory(new InMemoryMemory())
                .tool(new MemorySearchTool(longTermMemory))
                .tool(new MemoryGetTool(longTermMemory))
                .build();

        // 问一个需要搜索记忆的问题
        System.out.println("\n--- 问个人信息（需要 memory_search） ---");
        String r1 = agent.run("你还记得我的爱好是什么吗？请用 memory_search 搜索一下");
        System.out.println("Agent: " + r1);

        // 问一个需要搜索每日账本的问题
        System.out.println("\n--- 问今日信息（搜索每日账本） ---");
        agent.clearContext();
        String r2 = agent.run("我今天在学什么？请用 memory_search 搜索");
        System.out.println("Agent: " + r2);

        System.out.println("\n[结论] memory_search 可搜索 MEMORY.md 和每日账本，"
                + "模型通过工具调用访问长期记忆");
    }

    // ==================== 测试5: 对比 — 有/无 flush 的压缩效果 ====================

    /**
     * 对比有无 flush 时压缩后的记忆保留效果。
     */
    private static void testFlushComparison() throws InterruptedException {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试5: 对比 — 有/无 flush 的压缩效果");
        System.out.println("=".repeat(60));

        SimpleChatModel model = createModel(false);

        // ---- 无 flush ----
        System.out.println("\n--- 场景A: 无 flush (flushBeforeCompact=false) ---");
        FileBasedLongTermMemory ltmA = new FileBasedLongTermMemory("/tmp/loopAgent-memory-no-flush");
        CompactionMemory memoryA = new CompactionMemory(model, 8, 4, ltmA, false, false);

        SimpleReActAgent agentA = SimpleReActAgent.builder()
                .model(model)
                .systemPrompt("你是一个有用的助手。请使用中文回复。")
                .maxIters(3)
                .memory(memoryA)
                .build();

        // 告诉名字
        agentA.run("我叫李四，请记住");
        // 填充上下文触发压缩
        agentA.run("给我讲一个故事");
        agentA.run("再讲一个笑话");
        // 问名字
        String resultA = agentA.run("你还记得我的名字吗？");
        System.out.println("Agent(无flush): " + resultA);
        System.out.println("每日账本: " + (ltmA.readDailyMemory(java.time.LocalDate.now()).isEmpty() ? "(空)" : "有内容"));

        // ---- 有 flush ----
        System.out.println("\n--- 场景B: 有 flush (flushBeforeCompact=true) ---");
        FileBasedLongTermMemory ltmB = new FileBasedLongTermMemory("/tmp/loopAgent-memory-with-flush");
        CompactionMemory memoryB = new CompactionMemory(model, 8, 4, ltmB, true, false);

        SimpleReActAgent agentB = SimpleReActAgent.builder()
                .model(model)
                .systemPrompt("你是一个有用的助手。如果需要回忆之前的信息，请使用 memory_search 工具搜索。请使用中文回复。")
                .maxIters(5)
                .memory(memoryB)
                .tool(new MemorySearchTool(ltmB))
                .tool(new MemoryGetTool(ltmB))
                .build();

        // 告诉名字
        agentB.run("我叫李四，请记住");
        // 填充上下文触发压缩
        agentB.run("给我讲一个故事");
        agentB.run("再讲一个笑话");
        // 问名字（可以让模型用 memory_search）
        String resultB = agentB.run("你还记得我的名字吗？如果不记得，请用 memory_search 搜索");
        System.out.println("Agent(有flush): " + resultB);
        String dailyB = ltmB.readDailyMemory(java.time.LocalDate.now());
        System.out.println("每日账本: " + (dailyB.isEmpty() ? "(空)" : "有内容，长度=" + dailyB.length()));

        System.out.println("\n[结论] 无 flush 时压缩后信息可能丢失；"
                + "有 flush 时重要信息保存到每日账本，可通过 memory_search 找回");
    }

    // ==================== 主入口 ====================

    public static void main(String[] args) throws InterruptedException {
        System.out.println("SimpleAgent 上下文与记忆能力测试");
        System.out.println("参考 agentscope-java 两层记忆模型");

        // 选择要运行的测试
        String test = args.length > 0 ? args[0] : "all";

        switch (test) {
            case "1" -> testWindowMemory();
            case "2" -> testCompactionMemory();
            case "3" -> testConsolidate();
            case "4" -> testMemorySearch();
            case "5" -> testFlushComparison();
            case "all" -> {
                testWindowMemory();
                testCompactionMemory();
                testConsolidate();
                testMemorySearch();
                testFlushComparison();
            }
            default -> System.out.println("用法: java ... SimpleReActAgentDemo [1|2|3|4|5|all]");
        }
    }
}
