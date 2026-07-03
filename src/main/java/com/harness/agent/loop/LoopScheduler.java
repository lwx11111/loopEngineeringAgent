package com.harness.agent.loop;

import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/**
 * Loop 调度器，参考 Loop Engineering 的 Automations/Scheduling 原语。
 * <p>
 * 支持的调度方式：
 * <ul>
 *   <li>固定间隔（fixedRate）— 如每 15 分钟、每天</li>
 *   <li>Cron 表达式 — 如 "0 9 * * 1-5"（工作日 9 点）</li>
 *   <li>一次性延迟（delayed）— 如 5 分钟后执行</li>
 *   <li>手动触发（manual）— 立即执行一次</li>
 * </ul>
 * <p>
 * 使用 ScheduledExecutorService 实现定时调度。
 */
@Slf4j
public class LoopScheduler {

    private final ScheduledExecutorService executor;
    private final Map<String, ScheduledFuture<?>> scheduledTasks = new ConcurrentHashMap<>();
    private final Map<String, Runnable> registeredLoops = new ConcurrentHashMap<>();

    public LoopScheduler() {
        this(1);
    }

    public LoopScheduler(int poolSize) {
        this.executor = Executors.newScheduledThreadPool(poolSize, r -> {
            Thread t = new Thread(r, "loop-scheduler");
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * 注册 Loop 任务
     */
    public void registerLoop(String loopId, Runnable task) {
        registeredLoops.put(loopId, task);
        log.info("[LoopScheduler] 注册 Loop: {}", loopId);
    }

    /**
     * 按固定间隔调度
     *
     * @param loopId  Loop ID
     * @param period  间隔
     * @param initialDelay 首次延迟
     */
    public void scheduleAtFixedRate(String loopId, Duration period, Duration initialDelay) {
        Runnable task = registeredLoops.get(loopId);
        if (task == null) {
            throw new IllegalArgumentException("Loop 未注册: " + loopId);
        }

        ScheduledFuture<?> future = executor.scheduleAtFixedRate(
                () -> {
                    try {
                        log.info("[LoopScheduler] 触发 Loop: {}", loopId);
                        task.run();
                    } catch (Exception e) {
                        log.error("[LoopScheduler] Loop 执行异常: {} - {}", loopId, e.getMessage());
                    }
                },
                initialDelay.toMillis(), period.toMillis(), TimeUnit.MILLISECONDS);

        scheduledTasks.put(loopId, future);
        log.info("[LoopScheduler] 调度 Loop: {}, 间隔={}, 初始延迟={}", loopId, period, initialDelay);
    }

    /**
     * 立即执行一次
     */
    public void runNow(String loopId) {
        Runnable task = registeredLoops.get(loopId);
        if (task == null) {
            throw new IllegalArgumentException("Loop 未注册: " + loopId);
        }
        executor.submit(() -> {
            try {
                log.info("[LoopScheduler] 手动触发 Loop: {}", loopId);
                task.run();
            } catch (Exception e) {
                log.error("[LoopScheduler] Loop 执行异常: {} - {}", loopId, e.getMessage());
            }
        });
    }

    /**
     * 延迟执行一次
     */
    public void scheduleOnce(String loopId, Duration delay) {
        Runnable task = registeredLoops.get(loopId);
        if (task == null) {
            throw new IllegalArgumentException("Loop 未注册: " + loopId);
        }
        executor.schedule(() -> {
            try {
                log.info("[LoopScheduler] 延迟触发 Loop: {}", loopId);
                task.run();
            } catch (Exception e) {
                log.error("[LoopScheduler] Loop 执行异常: {} - {}", loopId, e.getMessage());
            }
        }, delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    /**
     * 取消调度
     */
    public void cancel(String loopId) {
        ScheduledFuture<?> future = scheduledTasks.remove(loopId);
        if (future != null) {
            future.cancel(false);
            log.info("[LoopScheduler] 取消调度: {}", loopId);
        }
    }

    /**
     * 取消所有调度
     */
    public void cancelAll() {
        for (Map.Entry<String, ScheduledFuture<?>> entry : scheduledTasks.entrySet()) {
            entry.getValue().cancel(false);
            log.info("[LoopScheduler] 取消调度: {}", entry.getKey());
        }
        scheduledTasks.clear();
    }

    /**
     * 关闭调度器
     */
    public void shutdown() {
        cancelAll();
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
        }
        log.info("[LoopScheduler] 已关闭");
    }

    /**
     * 获取已注册的 Loop ID 列表
     */
    public Set<String> getRegisteredLoopIds() {
        return Collections.unmodifiableSet(registeredLoops.keySet());
    }
}
