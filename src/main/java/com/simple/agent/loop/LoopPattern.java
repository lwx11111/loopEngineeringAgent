package com.simple.agent.loop;

import com.simple.agent.SimpleTool;
import com.simple.agent.skill.SimpleSkill;
import lombok.Builder;
import lombok.extern.slf4j.Slf4j;

import java.util.*;

/**
 * Loop 模式定义，参考 Loop Engineering 的 7 种生产模式。
 * <p>
 * 每个模式定义：
 * <ul>
 *   <li>phases — 执行阶段（如 discover → triage → fix → verify → notify）</li>
 *   <li>gates — 人工门控点（高风险操作需要人工审批）</li>
 *   <li>skills — 需要加载的技能</li>
 *   <li>tools — 需要注册的工具</li>
 *   <li>cadence — 执行频率</li>
 *   <li>level — 运行级别（L1 报告 / L2 辅助修复 / L3 无人值守）</li>
 * </ul>
 * <p>
 * 内置模式：
 * <ul>
 *   <li>DAILY_TRIAGE — 每日巡检，扫描 CI/issue/commit，报告优先级</li>
 *   <li>PR_BABYSITTER — PR 看护，辅助 review/rebase/merge</li>
 *   <li>CI_SWEEPER — CI 清道夫，自动修复失败的 CI</li>
 *   <li>DEPENDENCY_SWEEPER — 依赖更新，安全补丁</li>
 *   <li>CHANGELOG_DRAFTER — 变更日志草稿</li>
 * </ul>
 */
@Slf4j
public class LoopPattern {

    public enum Level {
        L1_REPORT("报告模式，只生成报告，不自动修改"),
        L2_ASSISTED("辅助修复，在隔离环境中修复，人工审批"),
        L3_UNATTENDED("无人值守，低风险自动执行，高风险升级人工");

        public final String description;
        Level(String description) { this.description = description; }
    }

    private final String id;
    private final String name;
    private final String description;
    private final List<String> phases;
    private final List<String> humanGates;
    private final Level level;
    private final String cadence;
    private final String triagePrompt;
    private final String implementPrompt;
    private final String verifyPrompt;

    @Builder
    public LoopPattern(String id, String name, String description,
                       List<String> phases, List<String> humanGates,
                       Level level, String cadence,
                       String triagePrompt, String implementPrompt, String verifyPrompt) {
        this.id = id;
        this.name = name;
        this.description = description;
        this.phases = phases != null ? phases : List.of("discover", "triage", "implement", "verify", "notify");
        this.humanGates = humanGates != null ? humanGates : List.of();
        this.level = level != null ? level : Level.L1_REPORT;
        this.cadence = cadence != null ? cadence : "1d";
        this.triagePrompt = triagePrompt;
        this.implementPrompt = implementPrompt;
        this.verifyPrompt = verifyPrompt;
    }

    public String getId() { return id; }
    public String getName() { return name; }
    public String getDescription() { return description; }
    public List<String> getPhases() { return phases; }
    public List<String> getHumanGates() { return humanGates; }
    public Level getLevel() { return level; }
    public String getCadence() { return cadence; }
    public String getTriagePrompt() { return triagePrompt; }
    public String getImplementPrompt() { return implementPrompt; }
    public String getVerifyPrompt() { return verifyPrompt; }

    public boolean requiresHumanGate(String action) {
        return humanGates.stream().anyMatch(gate -> action.toLowerCase().contains(gate.toLowerCase()));
    }

    // ==================== 内置模式 ====================

    public static LoopPattern dailyTriage() {
        return LoopPattern.builder()
                .id("daily-triage")
                .name("Daily Triage")
                .description("每日巡检：扫描 CI 状态、新 issue、最近 commit，生成优先级报告")
                .phases(List.of("discover", "triage", "report", "escalate"))
                .humanGates(List.of("design-decisions", "multi-file-refactors"))
                .level(Level.L1_REPORT)
                .cadence("1d")
                .triagePrompt("你是一个项目巡检助手。请扫描以下信息，按优先级排序，并给出建议：\n"
                        + "1. CI 状态：是否有失败的构建？\n"
                        + "2. 新 issue：是否有需要关注的问题？\n"
                        + "3. 最近 commit：是否有异常变更？\n"
                        + "4. 依赖状态：是否有安全更新？\n\n"
                        + "请用中文回复，按优先级排列，给出具体建议。")
                .build();
    }

    public static LoopPattern prBabysitter() {
        return LoopPattern.builder()
                .id("pr-babysitter")
                .name("PR Babysitter")
                .description("PR 看护：辅助 review、rebase、修复 CI、merge")
                .phases(List.of("discover", "triage", "fix", "verify", "notify"))
                .humanGates(List.of("security", "payments", "auth", "max-fix-attempts"))
                .level(Level.L2_ASSISTED)
                .cadence("15m")
                .triagePrompt("你是一个 PR 看护助手。请检查以下 PR：\n"
                        + "1. CI 状态是否通过？\n"
                        + "2. 是否有 review comment 需要处理？\n"
                        + "3. 是否需要 rebase？\n"
                        + "4. 是否可以安全 merge？\n\n"
                        + "对于简单的修复（如 lint 错误、小冲突），请在 worktree 中修复。\n"
                        + "对于涉及安全、支付、认证的修改，请升级给人工处理。")
                .implementPrompt("请在 worktree 中修复此 PR 的问题。只做最小修改，不要重构。")
                .verifyPrompt("请验证以下修复是否正确：\n"
                        + "1. 修改是否解决了原始问题？\n"
                        + "2. 是否引入了新问题？\n"
                        + "3. CI 是否通过？\n"
                        + "4. 代码风格是否一致？")
                .build();
    }

    public static LoopPattern ciSweeper() {
        return LoopPattern.builder()
                .id("ci-sweeper")
                .name("CI Sweeper")
                .description("CI 清道夫：检测 CI 失败，自动修复或升级")
                .phases(List.of("detect", "classify", "fix", "verify", "escalate"))
                .humanGates(List.of("infra-failures", "max-attempts", "security-tests"))
                .level(Level.L2_ASSISTED)
                .cadence("15m")
                .triagePrompt("你是一个 CI 修复助手。请分析 CI 失败原因：\n"
                        + "1. 是代码问题还是基础设施问题？\n"
                        + "2. 是否可以用最小修改修复？\n"
                        + "3. 是否需要升级给人工？\n\n"
                        + "对于代码问题，请在 worktree 中修复。\n"
                        + "对于基础设施问题或安全测试失败，请升级给人工。")
                .implementPrompt("请在 worktree 中修复 CI 失败。只做最小修改。")
                .verifyPrompt("请验证 CI 修复是否正确：\n"
                        + "1. 修复是否解决了 CI 失败？\n"
                        + "2. 是否引入了新问题？\n"
                        + "3. 所有测试是否通过？")
                .build();
    }

    public static LoopPattern changelogDrafter() {
        return LoopPattern.builder()
                .id("changelog-drafter")
                .name("Changelog Drafter")
                .description("变更日志草稿：扫描合并的 PR 和 commit，生成变更日志草稿")
                .phases(List.of("scan-merges", "categorize", "draft", "review"))
                .humanGates(List.of("breaking-changes", "security", "major-features"))
                .level(Level.L1_REPORT)
                .cadence("1d")
                .triagePrompt("你是一个变更日志助手。请扫描最近的合并 PR 和 commit：\n"
                        + "1. 按类别分组（新功能、修复、改进、文档等）\n"
                        + "2. 标记破坏性变更\n"
                        + "3. 标记安全相关修复\n"
                        + "4. 生成变更日志草稿\n\n"
                        + "请用中文回复。")
                .build();
    }

    @Override
    public String toString() {
        return "LoopPattern{id='" + id + "', name='" + name + "', level=" + level + ", cadence='" + cadence + "'}";
    }
}
