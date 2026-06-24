package com.simple.agent.loop;

import com.simple.agent.SimpleChatModel;
import com.simple.agent.SimpleReActAgent;
import com.simple.agent.SimpleTool;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;

/**
 * 子 Agent 编排，实现 Loop Engineering 的 Maker/Checker 分离模式。
 * <p>
 * 核心原则：实现代码的 Agent 不是自己工作的好评审。
 * <p>
 * 支持的编排模式：
 * <ul>
 *   <li>Maker/Checker — 实现者 + 验证者分离</li>
 *   <li>Explorer/Implementer/Verifier — 三阶段</li>
 *   <li>Implementer/SecurityReviewer — 代码 + 安全审查</li>
 * </ul>
 * <p>
 * 每个 SubAgent 是一个独立的 SimpleReActAgent 实例，
 * 有自己的系统提示、工具集和记忆。
 */
@Slf4j
public class SubAgent {

    private final String name;
    private final String role;
    private final SimpleReActAgent agent;

    private SubAgent(String name, String role, SimpleReActAgent agent) {
        this.name = name;
        this.role = role;
        this.agent = agent;
    }

    public String getName() { return name; }
    public String getRole() { return role; }
    public SimpleReActAgent getAgent() { return agent; }

    /**
     * 执行子 Agent
     */
    public String execute(String task) {
        log.info("[SubAgent:{}] 执行任务: {}", name, truncate(task, 100));
        String result = agent.run(task);
        log.info("[SubAgent:{}] 完成, 结果长度={}", name, result.length());
        return result;
    }

    /**
     * 清除子 Agent 上下文
     */
    public void clearContext() {
        agent.clearContext();
    }

    // ==================== 工厂方法 ====================

    /**
     * 创建 Maker（实现者）子 Agent
     */
    public static SubAgent maker(SimpleChatModel model, String systemPrompt,
                                 List<SimpleTool> tools, int maxIters) {
        String prompt = (systemPrompt != null ? systemPrompt : "") +
                "\n\n你是一个实现者（Maker）。你的职责是：\n" +
                "- 根据任务要求实现代码或修复\n" +
                "- 只做最小修改，不要重构\n" +
                "- 完成后说明你做了什么修改\n" +
                "请使用中文回复。";

        SimpleReActAgent agent = SimpleReActAgent.builder()
                .model(model)
                .systemPrompt(prompt)
                .maxIters(maxIters)
                .build();

        for (SimpleTool tool : tools) {
            agent.addTool(tool);
        }

        return new SubAgent("maker", "implementer", agent);
    }

    /**
     * 创建 Checker（验证者）子 Agent
     * <p>
     * 验证者使用不同的系统提示，强调独立审查。
     * 可以使用更强的模型（生产环境中）。
     */
    public static SubAgent checker(SimpleChatModel model, String systemPrompt,
                                    List<SimpleTool> tools, int maxIters) {
        String prompt = (systemPrompt != null ? systemPrompt : "") +
                "\n\n你是一个验证者（Checker）。你的职责是：\n" +
                "- 独立审查实现者的工作\n" +
                "- 检查是否解决了原始问题\n" +
                "- 检查是否引入了新问题\n" +
                "- 检查代码风格和安全性\n" +
                "- 给出 PASS 或 FAIL 结论，以及具体原因\n" +
                "请使用中文回复。";

        SimpleReActAgent agent = SimpleReActAgent.builder()
                .model(model)
                .systemPrompt(prompt)
                .maxIters(maxIters)
                .build();

        for (SimpleTool tool : tools) {
            agent.addTool(tool);
        }

        return new SubAgent("checker", "verifier", agent);
    }

    /**
     * 创建 Explorer（探索者）子 Agent
     */
    public static SubAgent explorer(SimpleChatModel model, List<SimpleTool> tools) {
        String prompt = "你是一个探索者（Explorer）。你的职责是：\n" +
                "- 收集信息和上下文\n" +
                "- 分析问题根因\n" +
                "- 给出发现和建议\n" +
                "请使用中文回复。";

        SimpleReActAgent agent = SimpleReActAgent.builder()
                .model(model)
                .systemPrompt(prompt)
                .maxIters(5)
                .build();

        for (SimpleTool tool : tools) {
            agent.addTool(tool);
        }

        return new SubAgent("explorer", "discoverer", agent);
    }

    // ==================== 编排执行 ====================

    /**
     * Maker/Checker 编排执行
     * <p>
     * 流程：
     * 1. Maker 实现任务
     * 2. Checker 验证结果
     * 3. 如果 Checker 不通过，Maker 重新实现（最多 maxRounds 轮）
     */
    public static MakerCheckerResult executeMakerChecker(
            SubAgent maker, SubAgent checker, String task, int maxRounds) {

        log.info("[MakerChecker] 开始, task={}, maxRounds={}", truncate(task, 80), maxRounds);

        String makerResult = null;
        String checkerResult = null;
        boolean passed = false;

        for (int round = 1; round <= maxRounds; round++) {
            log.info("[MakerChecker] 第 {} 轮", round);

            // Maker 实现
            if (round == 1) {
                makerResult = maker.execute(task);
            } else {
                makerResult = maker.execute(
                        "上次的验证结果未通过，请修复以下问题：\n" + checkerResult
                        + "\n\n原始任务：" + task);
            }

            // Checker 验证
            checkerResult = checker.execute(
                    "请验证以下实现是否正确：\n\n原始任务：" + task
                    + "\n\n实现结果：" + makerResult
                    + "\n\n请给出 PASS 或 FAIL 结论。");

            // 检查是否通过
            if (checkerResult.toUpperCase().contains("PASS")) {
                passed = true;
                log.info("[MakerChecker] 第 {} 轮通过", round);
                break;
            } else {
                log.info("[MakerChecker] 第 {} 轮未通过", round);
            }
        }

        MakerCheckerResult result = new MakerCheckerResult(makerResult, checkerResult, passed);
        log.info("[MakerChecker] 完成, passed={}", passed);
        return result;
    }

    private static String truncate(String s, int maxLen) {
        return s != null && s.length() > maxLen ? s.substring(0, maxLen) + "..." : s;
    }

    /**
     * Maker/Checker 执行结果
     */
    public static class MakerCheckerResult {
        public final String makerOutput;
        public final String checkerOutput;
        public final boolean passed;

        public MakerCheckerResult(String makerOutput, String checkerOutput, boolean passed) {
            this.makerOutput = makerOutput;
            this.checkerOutput = checkerOutput;
            this.passed = passed;
        }
    }
}
