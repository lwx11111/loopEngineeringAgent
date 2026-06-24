package com.simple.agent.loop;

import com.simple.agent.SimpleChatModel;
import com.simple.agent.SimpleReActAgent;
import com.simple.agent.SimpleTool;
import com.simple.agent.event.AgentEvent;
import com.simple.agent.skill.SimpleSkillBox;
import lombok.extern.slf4j.Slf4j;

import java.util.*;

/**
 * Loop Engine — Loop Engineering 核心引擎。
 * <p>
 * 协调所有 Loop 原语，实现自动发现工作、分配、验证、持久化状态的闭环。
 * <p>
 * 核心流程（参考 Loop Engineering 解剖图）：
 * <pre>
 * Schedule → Triage → Read/Write STATE → Worktree → Implementer → Verifier → MCP/Git → HumanGate → Commit/PR
 * </pre>
 * <p>
 * 使用方式：
 * <pre>{@code
 * LoopEngine engine = LoopEngine.builder()
 *     .model(model)
 *     .pattern(LoopPattern.dailyTriage())
 *     .stateDir("/tmp/loop-state")
 *     .build();
 *
 * // 手动触发一次
 * LoopResult result = engine.run("扫描项目状态");
 *
 * // 定时调度
 * engine.scheduleAtFixedRate(Duration.ofDays(1));
 * }</pre>
 */
@Slf4j
public class LoopEngine {

    private final SimpleChatModel model;
    private final LoopPattern pattern;
    private final LoopState state;
    private final LoopBudget budget;
    private final HumanGate gate;
    private final WorktreeManager worktreeManager;
    private final LoopScheduler scheduler;
    private final SimpleSkillBox skillBox;
    private final List<SimpleTool> tools;

    // 运行时
    private SimpleReActAgent triageAgent;
    private SimpleReActAgent implementAgent;
    private SimpleReActAgent verifyAgent;

    private LoopEngine(Builder builder) {
        this.model = builder.model;
        this.pattern = builder.pattern;
        this.state = new LoopState(pattern.getId(), builder.stateDir);
        this.budget = builder.budget != null ? builder.budget : LoopBudget.low();
        this.gate = builder.gate != null ? builder.gate : new HumanGate();
        this.worktreeManager = builder.worktreeManager != null ? builder.worktreeManager : null;
        this.scheduler = new LoopScheduler();
        this.skillBox = builder.skillBox != null ? builder.skillBox : new SimpleSkillBox();
        this.tools = builder.tools != null ? builder.tools : new ArrayList<>();

        // 初始化 Agent
        initAgents();
    }

    private void initAgents() {
        // Triage Agent — 负责发现和分类
        String triagePrompt = pattern.getTriagePrompt() != null ? pattern.getTriagePrompt() :
                "你是一个项目巡检助手。请分析给定的信息，按优先级排序，给出建议。请使用中文回复。";
        triageAgent = SimpleReActAgent.builder()
                .model(model)
                .systemPrompt(triagePrompt)
                .maxIters(5)
                .build();
        for (SimpleTool tool : tools) triageAgent.addTool(tool);

        // Implement Agent — 负责实现/修复
        String implementPrompt = pattern.getImplementPrompt() != null ? pattern.getImplementPrompt() :
                "你是一个实现助手。请根据任务要求进行最小修改。请使用中文回复。";
        implementAgent = SimpleReActAgent.builder()
                .model(model)
                .systemPrompt(implementPrompt)
                .maxIters(8)
                .build();
        for (SimpleTool tool : tools) implementAgent.addTool(tool);

        // Verify Agent — 负责验证
        String verifyPrompt = pattern.getVerifyPrompt() != null ? pattern.getVerifyPrompt() :
                "你是一个验证助手。请独立审查实现结果，给出 PASS 或 FAIL。请使用中文回复。";
        verifyAgent = SimpleReActAgent.builder()
                .model(model)
                .systemPrompt(verifyPrompt)
                .maxIters(5)
                .build();
        for (SimpleTool tool : tools) verifyAgent.addTool(tool);
    }

    // ==================== 核心执行 ====================

    /**
     * 执行一次 Loop 循环。
     * <p>
     * 按 pattern 定义的 phases 依次执行。
     *
     * @param task 任务描述
     * @return 执行结果
     */
    public LoopResult run(String task) {
        log.info("[LoopEngine] 开始运行: pattern={}, task={}", pattern.getName(), task);
        state.markRunStart();
        budget.startRun();

        LoopResult result = new LoopResult(pattern.getId(), task);
        String currentWorktree = null;

        try {
            for (String phase : pattern.getPhases()) {
                if (!budget.canContinue()) {
                    log.warn("[LoopEngine] 预算不足，提前退出: {}", budget.getStatus());
                    result.addPhaseResult(phase, "预算不足，提前退出: " + budget.getStatus(), false);
                    break;
                }

                log.info("[LoopEngine] 阶段: {}", phase);
                String phaseResult = executePhase(phase, task, currentWorktree);
                boolean phasePassed = !phaseResult.toLowerCase().contains("fail")
                        && !phaseResult.toLowerCase().contains("错误")
                        && !phaseResult.toLowerCase().contains("失败");

                result.addPhaseResult(phase, phaseResult, phasePassed);

                // 阶段间检查人工门控
                if (!phasePassed && pattern.requiresHumanGate(phase)) {
                    String gateCheck = checkHumanGate(phase, phaseResult);
                    if (gateCheck != null) {
                        result.setEscalated(true);
                        result.setEscalationReason(gateCheck);
                        state.addEscalated(gateCheck);
                        break;
                    }
                }

                budget.recordUsage(phaseResult.length() / 4); // 粗略估算 token
            }

            // 更新状态
            state.addOutcome(result.getSummary());
            result.setSuccess(true);

        } catch (Exception e) {
            log.error("[LoopEngine] 运行异常: {}", e.getMessage());
            result.setError(e.getMessage());
            state.addOutcome("运行异常: " + e.getMessage());
        } finally {
            budget.endRun();
            if (currentWorktree != null && worktreeManager != null) {
                worktreeManager.cleanup(currentWorktree);
            }
        }

        log.info("[LoopEngine] 运行完成: success={}, escalated={}", result.isSuccess(), result.isEscalated());
        return result;
    }

    /**
     * 执行单个阶段
     */
    private String executePhase(String phase, String task, String worktree) {
        return switch (phase) {
            case "discover" -> {
                String discoverTask = "请扫描并发现需要关注的项目信息：\n" + task;
                yield triageAgent.run(discoverTask);
            }
            case "triage" -> {
                String stateContext = state.toMarkdown();
                String triageTask = "当前状态：\n" + stateContext + "\n\n请分析并分类：\n" + task;
                yield triageAgent.run(triageTask);
            }
            case "report" -> {
                String reportTask = "请生成巡检报告：\n" + task;
                yield triageAgent.run(reportTask);
            }
            case "fix", "implement" -> {
                // 检查人工门控
                HumanGate.GateResult gateResult = gate.check(phase, task);
                if (gateResult != HumanGate.GateResult.ALLOW) {
                    yield "需要人工审批 (" + gateResult + ")，跳过自动实现";
                }

                // 创建 worktree（如果可用）
                String worktreePath = worktree;
                if (worktreeManager != null && worktree == null) {
                    worktreePath = worktreeManager.create(phase);
                }

                String implementTask = "请在" + (worktreePath != null ? "隔离环境 " + worktreePath + " 中" : "")
                        + "实现以下任务（只做最小修改）：\n" + task;
                yield implementAgent.run(implementTask);
            }
            case "verify" -> {
                String verifyTask = "请独立验证以下任务是否正确完成：\n" + task;
                yield verifyAgent.run(verifyTask);
            }
            case "escalate" -> {
                String escalateTask = "请分析以下问题是否需要升级给人工处理：\n" + task;
                String escalateResult = triageAgent.run(escalateTask);
                if (escalateResult.contains("需要升级") || escalateResult.contains("需要人工")) {
                    state.addEscalated(task);
                }
                yield escalateResult;
            }
            case "notify" -> {
                yield "通知阶段：结果已记录到 STATE.md";
            }
            case "scan-merges" -> {
                String scanTask = "请扫描最近的合并记录：\n" + task;
                yield triageAgent.run(scanTask);
            }
            case "categorize" -> {
                String catTask = "请按类别分组：\n" + task;
                yield triageAgent.run(catTask);
            }
            case "draft" -> {
                String draftTask = "请生成草稿：\n" + task;
                yield implementAgent.run(draftTask);
            }
            case "review" -> {
                String reviewTask = "请审查以下草稿：\n" + task;
                yield verifyAgent.run(reviewTask);
            }
            default -> {
                log.warn("[LoopEngine] 未知阶段: {}", phase);
                yield "未知阶段: " + phase;
            }
        };
    }

    /**
     * 检查人工门控
     */
    private String checkHumanGate(String phase, String phaseResult) {
        HumanGate.GateResult result = gate.check(phase, phaseResult);
        return switch (result) {
            case ALLOW -> null;
            case DENY -> "操作在 denylist 中，需要人工审批: " + phase;
            case REQUIRE_APPROVAL -> "需要人工审批: " + phase;
            case MAX_ATTEMPTS_EXCEEDED -> "超出最大尝试次数，需要人工介入: " + phase;
        };
    }

    // ==================== 调度 ====================

    /**
     * 按固定间隔调度
     */
    public void scheduleAtFixedRate(java.time.Duration period) {
        scheduler.registerLoop(pattern.getId(), () -> run(pattern.getDescription()));
        scheduler.scheduleAtFixedRate(pattern.getId(), period, java.time.Duration.ofSeconds(10));
        log.info("[LoopEngine] 已调度: pattern={}, 间隔={}", pattern.getName(), period);
    }

    /**
     * 手动触发一次
     */
    public LoopResult trigger() {
        return run(pattern.getDescription());
    }

    /**
     * 取消调度
     */
    public void cancelSchedule() {
        scheduler.cancel(pattern.getId());
    }

    /**
     * 关闭引擎
     */
    public void shutdown() {
        scheduler.shutdown();
        log.info("[LoopEngine] 已关闭");
    }

    // ==================== 状态 ====================

    public LoopState getState() { return state; }
    public LoopBudget getBudget() { return budget; }
    public HumanGate getGate() { return gate; }
    public LoopPattern getPattern() { return pattern; }

    // ==================== Builder ====================

    public static Builder builder() { return new Builder(); }

    public static class Builder {
        private SimpleChatModel model;
        private LoopPattern pattern;
        private String stateDir = "/tmp/loop-state";
        private LoopBudget budget;
        private HumanGate gate;
        private WorktreeManager worktreeManager;
        private SimpleSkillBox skillBox;
        private List<SimpleTool> tools;

        public Builder model(SimpleChatModel v) { this.model = v; return this; }
        public Builder pattern(LoopPattern v) { this.pattern = v; return this; }
        public Builder stateDir(String v) { this.stateDir = v; return this; }
        public Builder budget(LoopBudget v) { this.budget = v; return this; }
        public Builder gate(HumanGate v) { this.gate = v; return this; }
        public Builder worktreeManager(WorktreeManager v) { this.worktreeManager = v; return this; }
        public Builder skillBox(SimpleSkillBox v) { this.skillBox = v; return this; }
        public Builder tools(List<SimpleTool> v) { this.tools = v; return this; }
        public LoopEngine build() { return new LoopEngine(this); }
    }

    /**
     * Loop 运行结果
     */
    public static class LoopResult {
        private final String loopId;
        private final String task;
        private final List<PhaseResult> phaseResults = new ArrayList<>();
        private boolean success;
        private boolean escalated;
        private String escalationReason;
        private String error;

        public LoopResult(String loopId, String task) {
            this.loopId = loopId;
            this.task = task;
        }

        public void addPhaseResult(String phase, String result, boolean passed) {
            phaseResults.add(new PhaseResult(phase, result, passed));
        }

        public String getSummary() {
            StringBuilder sb = new StringBuilder();
            sb.append("Loop: ").append(loopId).append("\n");
            for (PhaseResult pr : phaseResults) {
                sb.append("  [").append(pr.phase).append("] ")
                        .append(pr.passed ? "PASS" : "FAIL").append("\n");
            }
            if (escalated) sb.append("  [ESCALATED] ").append(escalationReason).append("\n");
            return sb.toString();
        }

        public boolean isSuccess() { return success; }
        public void setSuccess(boolean v) { this.success = v; }
        public boolean isEscalated() { return escalated; }
        public void setEscalated(boolean v) { this.escalated = v; }
        public String getEscalationReason() { return escalationReason; }
        public void setEscalationReason(String v) { this.escalationReason = v; }
        public String getError() { return error; }
        public void setError(String v) { this.error = v; }
        public List<PhaseResult> getPhaseResults() { return phaseResults; }
    }

    public static class PhaseResult {
        public final String phase;
        public final String result;
        public final boolean passed;
        public PhaseResult(String phase, String result, boolean passed) {
            this.phase = phase; this.result = result; this.passed = passed;
        }
    }
}
