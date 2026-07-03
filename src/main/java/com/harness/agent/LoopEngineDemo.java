package com.harness.agent;

import com.harness.agent.loop.*;
import com.harness.agent.model.ModelConfig;
import com.harness.agent.tool.ShellCommandTool;
import com.harness.agent.workspace.WorkspaceManager;

import java.time.Duration;
import java.util.List;

/**
 * Loop Engine 能力测试 Demo。
 * <p>
 * 演示 Loop Engineering 的核心能力：
 * 1. Daily Triage — 每日巡检（L1 报告模式）
 * 2. Maker/Checker — 实现者/验证者分离
 * 3. 预算控制 — Token 消耗上限
 * 4. 人工门控 — 高风险操作审批
 * 5. 定时调度 — 自动循环执行
 */
public class LoopEngineDemo {

    private static final String STATE_DIR = "/tmp/loopAgent-state";

    private static final ModelConfig config = new ModelConfig();

    private static HarnessChatModel createModel() {
        return config.createModel();
    }

    // ==================== 测试1: Daily Triage（L1 报告模式） ====================

    /**
     * 演示最基础的 Loop：每日巡检。
     * <p>
     * 流程：discover → triage → report → escalate
     * 只生成报告，不自动修改（L1 模式）。
     */
    private static void testDailyTriage() throws InterruptedException {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试1: Daily Triage（L1 报告模式）");
        System.out.println("=".repeat(60));

        HarnessChatModel model = createModel();

        LoopEngine engine = LoopEngine.builder()
                .model(model)
                .pattern(LoopPattern.dailyTriage())
                .stateDir(STATE_DIR)
                .budget(LoopBudget.low())
                .tools(List.of(new ShellCommandTool()))
                .build();

        // 执行一次巡检
        System.out.println("\n--- 执行每日巡检 ---");
        LoopEngine.LoopResult result = engine.run(
                "扫描项目目录 /tmp/loopAgent-state，检查是否有异常文件、过期文件、大文件等");

        System.out.println("\n--- 巡检结果 ---");
        for (LoopEngine.PhaseResult pr : result.getPhaseResults()) {
            System.out.println("  [" + pr.phase + "] " + (pr.passed ? "PASS" : "FAIL"));
            System.out.println("    " + (pr.result.length() > 200 ? pr.result.substring(0, 200) + "..." : pr.result));
        }

        // 查看状态
        System.out.println("\n--- Loop 状态 ---");
        System.out.println(engine.getState().toMarkdown());

        System.out.println("\n--- 预算状态 ---");
        System.out.println(engine.getBudget().getStatus());

        engine.shutdown();
    }

    // ==================== 测试2: Maker/Checker 分离 ====================

    /**
     * 演示 Maker/Checker 模式：实现者和验证者分离。
     * <p>
     * 核心原则：实现代码的 Agent 不是自己工作的好评审。
     */
    private static void testMakerChecker() throws InterruptedException {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试2: Maker/Checker 分离");
        System.out.println("=".repeat(60));

        HarnessChatModel model = createModel();

        // 创建 Maker 和 Checker
        SubAgent maker = SubAgent.maker(model, null,
                List.of(new ShellCommandTool()), 5);
        SubAgent checker = SubAgent.checker(model, null,
                List.of(new ShellCommandTool()), 5);

        // 执行 Maker/Checker
        String task = "在 /tmp/loopAgent-state/ 目录下创建一个 hello.py 文件，内容是打印 'Hello, Loop Engineering!' 的 Python 脚本";
        System.out.println("\n--- 执行 Maker/Checker ---");
        System.out.println("任务: " + task);

        SubAgent.MakerCheckerResult result = SubAgent.executeMakerChecker(maker, checker, task, 2);

        System.out.println("\n--- Maker 输出 ---");
        System.out.println(result.makerOutput != null && result.makerOutput.length() > 300
                ? result.makerOutput.substring(0, 300) + "..." : result.makerOutput);
        System.out.println("\n--- Checker 输出 ---");
        System.out.println(result.checkerOutput != null && result.checkerOutput.length() > 300
                ? result.checkerOutput.substring(0, 300) + "..." : result.checkerOutput);
        System.out.println("\n--- 最终结果: " + (result.passed ? "PASS" : "FAIL") + " ---");
    }

    // ==================== 测试3: 预算控制 ====================

    /**
     * 演示 Token 预算控制。
     */
    private static void testBudgetControl() throws InterruptedException {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试3: 预算控制");
        System.out.println("=".repeat(60));

        // 创建一个很小的预算
        LoopBudget budget = new LoopBudget(1000, 2000); // 极小预算，用于演示

        System.out.println("\n--- 初始状态 ---");
        System.out.println(budget.getStatus());

        budget.startRun();
        budget.recordUsage(500);
        System.out.println("\n--- 消耗 500 token 后 ---");
        System.out.println(budget.getStatus());
        System.out.println("canContinue: " + budget.canContinue());
        System.out.println("shouldEarlyExit: " + budget.shouldEarlyExit());

        budget.recordUsage(600);
        System.out.println("\n--- 再消耗 600 token 后 ---");
        System.out.println(budget.getStatus());
        System.out.println("isRunOverBudget: " + budget.isRunOverBudget());
        System.out.println("canContinue: " + budget.canContinue());

        // 正常预算
        System.out.println("\n--- 正常预算预设 ---");
        LoopBudget lowBudget = LoopBudget.low();
        LoopBudget medBudget = LoopBudget.medium();
        LoopBudget highBudget = LoopBudget.high();
        System.out.println("Low: perRun=" + lowBudget.getPerRunCap() + ", daily=" + lowBudget.getDailyCap());
        System.out.println("Medium: perRun=" + medBudget.getPerRunCap() + ", daily=" + medBudget.getDailyCap());
        System.out.println("High: perRun=" + highBudget.getPerRunCap() + ", daily=" + highBudget.getDailyCap());
    }

    // ==================== 测试4: 人工门控 ====================

    /**
     * 演示人工门控：低风险自动执行，高风险需要审批。
     */
    private static void testHumanGate() {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试4: 人工门控");
        System.out.println("=".repeat(60));

        HumanGate gate = new HumanGate();

        // 测试不同操作
        String[] actions = {
                "lint-fix: 修复代码风格问题",
                "security: 更新认证逻辑",
                "readme-update: 更新 README 文档",
                "payment: 修改支付流程",
                "typo-fix: 修复拼写错误",
                "database-migration: 数据库迁移"
        };

        System.out.println("\n--- 门控检查 ---");
        for (String action : actions) {
            HumanGate.GateResult result = gate.check(action, "");
            System.out.println("  " + action + " → " + result + " (" + result.description + ")");
        }

        // 测试尝试次数
        System.out.println("\n--- 尝试次数限制 ---");
        for (int i = 1; i <= 4; i++) {
            HumanGate.GateResult result = gate.check("fix-ci-pipeline", "CI 失败");
            System.out.println("  第 " + i + " 次尝试 fix-ci-pipeline → " + result);
        }
    }

    // ==================== 测试5: Loop 状态管理 ====================

    /**
     * 演示 Loop 状态的读写和持久化。
     */
    private static void testLoopState() {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试5: Loop 状态管理");
        System.out.println("=".repeat(60));

        LoopState state = new LoopState("daily-triage", STATE_DIR);

        // 更新状态
        state.markRunStart();
        state.addHighPriority("[acting] 修复登录页面的 CSS 问题 (#123)");
        state.addHighPriority("[waiting] 等待人工审批：数据库迁移方案");
        state.addWatchItem("监控 CI 失败率");
        state.addWatchItem("监控依赖安全更新");
        state.addOutcome("发现 3 个新 issue，已自动标记优先级");
        state.addEscalated("[escalated] 安全漏洞修复需要人工确认");

        // 读取状态
        System.out.println("\n--- 当前状态 ---");
        System.out.println(state.toMarkdown());

        // 检查状态
        System.out.println("\n--- 状态检查 ---");
        System.out.println("是否有等待人工: " + state.hasWaitingForHuman());
        System.out.println("高优先级条目: " + state.getHighPriority().size());
        System.out.println("升级条目: " + state.getPausedEscalated().size());

        // 重新加载（模拟重启后恢复状态）
        LoopState reloaded = new LoopState("daily-triage", STATE_DIR);
        System.out.println("\n--- 重新加载后 ---");
        System.out.println("高优先级条目: " + reloaded.getHighPriority().size());
        System.out.println("升级条目: " + reloaded.getPausedEscalated().size());
    }

    // ==================== 测试6: 定时调度 ====================

    /**
     * 演示定时调度（短间隔，用于测试）。
     */
    private static void testScheduling() throws InterruptedException {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试6: 定时调度（30秒间隔，运行2次）");
        System.out.println("=".repeat(60));

        HarnessChatModel model = createModel();

        LoopEngine engine = LoopEngine.builder()
                .model(model)
                .pattern(LoopPattern.dailyTriage())
                .stateDir(STATE_DIR)
                .budget(LoopBudget.low())
                .tools(List.of(new ShellCommandTool()))
                .build();

        // 注册并调度
        engine.scheduleAtFixedRate(Duration.ofSeconds(30));

        // 等待运行
        System.out.println("\n等待调度执行...");
        Thread.sleep(65000); // 等 65 秒，应该会执行 2 次

        // 查看状态
        System.out.println("\n--- 运行后的状态 ---");
        System.out.println(engine.getState().toMarkdown());

        engine.shutdown();
    }

    // ==================== 主入口 ====================

    public static void main(String[] args) throws InterruptedException {
        System.out.println("Loop Engine 能力测试");
        System.out.println("参考 Loop Engineering 五大原语 + 记忆");

        String test = args.length > 0 ? args[0] : "1";

        switch (test) {
            case "1" -> testDailyTriage();
            case "2" -> testMakerChecker();
            case "3" -> testBudgetControl();
            case "4" -> testHumanGate();
            case "5" -> testLoopState();
            case "6" -> testScheduling();
            case "all" -> {
                testDailyTriage();
                testMakerChecker();
                testBudgetControl();
                testHumanGate();
                testLoopState();
            }
            default -> System.out.println("用法: java ... LoopEngineDemo [1|2|3|4|5|6|all]");
        }
    }
}
