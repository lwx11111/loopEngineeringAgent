package com.harness.agent.loop;

import lombok.extern.slf4j.Slf4j;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 人工门控，参考 Loop Engineering 的 Human Gate 模式。
 * <p>
 * 核心原则：
 * <ul>
 *   <li>低风险操作 → 自动执行</li>
 *   <li>高风险操作 → 升级给人工审批</li>
 *   <li>超出最大尝试次数 → 升级给人工</li>
 * </ul>
 * <p>
 * 门控规则：
 * <ul>
 *   <li>denylist — 绝对不允许自动执行的关键词（如 security、payment、auth）</li>
 *   <li>allowlist — 允许自动执行的操作（如 lint-fix、readme-update）</li>
 *   <li>maxAttempts — 同一问题最多自动尝试次数</li>
 * </ul>
 */
@Slf4j
public class HumanGate {

    private final Set<String> denylist;
    private final Set<String> allowlist;
    private final int maxAttempts;
    private final Map<String, Integer> attemptCount = new ConcurrentHashMap<>();
    private final List<String> pendingApprovals = new ArrayList<>();

    public HumanGate() {
        this(List.of("security", "payment", "auth", "database-migration"),
             List.of("lint-fix", "readme-update", "typo-fix", "dependency-patch"),
             3);
    }

    public HumanGate(List<String> denylist, List<String> allowlist, int maxAttempts) {
        this.denylist = new HashSet<>(denylist);
        this.allowlist = new HashSet<>(allowlist);
        this.maxAttempts = maxAttempts;
    }

    /**
     * 检查操作是否需要人工审批。
     * <p>
     * 返回结果：
     * <ul>
     *   <li>ALLOW — 允许自动执行</li>
     *   <li>DENY — 拒绝执行（在 denylist 中）</li>
     *   <li>REQUIRE_APPROVAL — 需要人工审批</li>
     *   <li>MAX_ATTEMPTS_EXCEEDED — 超出最大尝试次数</li>
     * </ul>
     */
    public GateResult check(String action, String context) {
        // 1. 检查 allowlist
        for (String allowed : allowlist) {
            if (action.toLowerCase().contains(allowed.toLowerCase())) {
                log.debug("[HumanGate] ALLOW (allowlist): {}", action);
                return GateResult.ALLOW;
            }
        }

        // 2. 检查 denylist
        for (String denied : denylist) {
            if (action.toLowerCase().contains(denied.toLowerCase())) {
                log.info("[HumanGate] DENY (denylist): {} — 需要人工审批", action);
                return GateResult.DENY;
            }
        }

        // 3. 检查尝试次数
        int attempts = attemptCount.merge(action, 1, Integer::sum);
        if (attempts > maxAttempts) {
            log.info("[HumanGate] MAX_ATTEMPTS_EXCEEDED: {} (已尝试 {} 次)", action, attempts);
            return GateResult.MAX_ATTEMPTS_EXCEEDED;
        }

        // 4. 根据 Level 决定
        // L1: 只报告，不自动执行 → REQUIRE_APPROVAL
        // L2: 小修改自动执行，大的需要审批
        // L3: 低风险自动执行
        log.debug("[HumanGate] REQUIRE_APPROVAL: {}", action);
        return GateResult.REQUIRE_APPROVAL;
    }

    /**
     * 提交审批请求
     */
    public void submitForApproval(String action, String reason, String context) {
        String request = "[" + action + "] " + reason + " (context: " + truncate(context, 200) + ")";
        pendingApprovals.add(request);
        log.info("[HumanGate] 提交审批: {}", request);
    }

    /**
     * 获取待审批列表
     */
    public List<String> getPendingApprovals() {
        return new ArrayList<>(pendingApprovals);
    }

    /**
     * 批准操作
     */
    public void approve(String action) {
        pendingApprovals.removeIf(s -> s.contains("[" + action + "]"));
        attemptCount.remove(action);
        log.info("[HumanGate] 已批准: {}", action);
    }

    /**
     * 重置尝试计数
     */
    public void resetAttempts(String action) {
        attemptCount.remove(action);
    }

    private String truncate(String s, int maxLen) {
        return s != null && s.length() > maxLen ? s.substring(0, maxLen) + "..." : s;
    }

    public enum GateResult {
        ALLOW("允许自动执行"),
        DENY("拒绝执行（在 denylist 中）"),
        REQUIRE_APPROVAL("需要人工审批"),
        MAX_ATTEMPTS_EXCEEDED("超出最大尝试次数");

        public final String description;
        GateResult(String description) { this.description = description; }
    }
}
