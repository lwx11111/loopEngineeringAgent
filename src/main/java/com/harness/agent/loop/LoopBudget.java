package com.harness.agent.loop;

import lombok.extern.slf4j.Slf4j;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Token 预算控制，参考 Loop Engineering 的 loop-budget.md。
 * <p>
 * 核心功能：
 * <ul>
 *   <li>单次运行 token 上限（perRunCap）</li>
 *   <li>每日 token 上限（dailyCap）</li>
 *   <li>Early exit：当 token 消耗接近上限时提前退出</li>
 *   <li>运行日志：记录每次运行的 token 消耗</li>
 * </ul>
 * <p>
 * 预算级别参考：
 * <ul>
 *   <li>Low: dailyCap=100K, perRun=50K</li>
 *   <li>Medium: dailyCap=500K, perRun=200K</li>
 *   <li>High: dailyCap=2M, perRun=500K</li>
 * </ul>
 */
@Slf4j
public class LoopBudget {

    private final long perRunCap;
    private final long dailyCap;
    private final boolean earlyExitEnabled;

    private final AtomicLong currentRunTokens = new AtomicLong(0);
    private final AtomicLong dailyTokens = new AtomicLong(0);
    private volatile Instant dailyResetTime;

    public LoopBudget(long perRunCap, long dailyCap) {
        this(perRunCap, dailyCap, true);
    }

    public LoopBudget(long perRunCap, long dailyCap, boolean earlyExitEnabled) {
        this.perRunCap = perRunCap;
        this.dailyCap = dailyCap;
        this.earlyExitEnabled = earlyExitEnabled;
        this.dailyResetTime = Instant.now();
    }

    // ==================== 预算检查 ====================

    /**
     * 记录 token 消耗
     */
    public void recordUsage(long tokens) {
        checkDailyReset();
        currentRunTokens.addAndGet(tokens);
        dailyTokens.addAndGet(tokens);
    }

    /**
     * 当前运行是否超过预算
     */
    public boolean isRunOverBudget() {
        return currentRunTokens.get() >= perRunCap;
    }

    /**
     * 今日是否超过预算
     */
    public boolean isDailyOverBudget() {
        checkDailyReset();
        return dailyTokens.get() >= dailyCap;
    }

    /**
     * 是否应该 early exit（剩余预算不足 20%）
     */
    public boolean shouldEarlyExit() {
        if (!earlyExitEnabled) return false;
        long remaining = perRunCap - currentRunTokens.get();
        return remaining < perRunCap * 0.2;
    }

    /**
     * 是否允许继续执行（综合检查）
     */
    public boolean canContinue() {
        return !isRunOverBudget() && !isDailyOverBudget();
    }

    // ==================== 运行管理 ====================

    /**
     * 开始新一次运行，重置单次计数
     */
    public void startRun() {
        currentRunTokens.set(0);
        checkDailyReset();
        log.info("[LoopBudget] 开始运行, 单次上限={}, 今日已用={}/{}", perRunCap, dailyTokens.get(), dailyCap);
    }

    /**
     * 结束运行
     */
    public void endRun() {
        log.info("[LoopBudget] 运行结束, 本次消耗={}, 今日总消耗={}/{}",
                currentRunTokens.get(), dailyTokens.get(), dailyCap);
    }

    // ==================== 状态 ====================

    public long getCurrentRunTokens() { return currentRunTokens.get(); }
    public long getDailyTokens() { return dailyTokens.get(); }
    public long getPerRunCap() { return perRunCap; }
    public long getDailyCap() { return dailyCap; }

    public String getStatus() {
        return String.format("本次: %d/%d, 今日: %d/%d, 状态: %s",
                currentRunTokens.get(), perRunCap,
                dailyTokens.get(), dailyCap,
                canContinue() ? "正常" : "超预算");
    }

    private void checkDailyReset() {
        Instant now = Instant.now();
        // 简单判断：如果距离上次重置超过 24 小时，重置每日计数
        if (now.isAfter(dailyResetTime.plusSeconds(86400))) {
            dailyTokens.set(0);
            dailyResetTime = now;
            log.info("[LoopBudget] 每日预算已重置");
        }
    }

    // ==================== 预设 ====================

    public static LoopBudget low() {
        return new LoopBudget(50_000, 100_000);
    }

    public static LoopBudget medium() {
        return new LoopBudget(200_000, 500_000);
    }

    public static LoopBudget high() {
        return new LoopBudget(500_000, 2_000_000);
    }
}
