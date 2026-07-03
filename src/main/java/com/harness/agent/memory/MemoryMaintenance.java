package com.harness.agent.memory;

import com.harness.agent.HarnessChatModel;
import com.harness.agent.workspace.WorkspaceManager;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 记忆系统后台维护，对标 agentscope-java 的 BackgroundMaintenanceTask。
 * <p>
 * 三件事：
 * <ol>
 *   <li>归档旧每日账本（&gt; archiveDays 天）到 memory/archive/，不再被 memory_search 默认扫描</li>
 *   <li>清理旧 offload 文件（&gt; offloadTtlDays 天）</li>
 *   <li>可选：触发 LLM 合并每日账本到 MEMORY.md（参考 WorkspaceManager.consolidateWithLLM）</li>
 * </ol>
 * <p>
 * 使用方式：
 * <pre>{@code
 * // 一次性运行
 * MemoryMaintenance.runOnce(workspace, model);
 *
 * // 后台定时运行（每天一次）
 * MemoryMaintenance maintenance = new MemoryMaintenance(workspace, model);
 * maintenance.startScheduled(24, TimeUnit.HOURS);
 * // ... 用完后
 * maintenance.stop();
 * }</pre>
 * <p>
 * 设计原则：
 * <ul>
 *   <li>不抛异常 — 单个维护步骤失败不影响其他步骤</li>
 *   <li>幂等 — 重复运行不会出问题</li>
 *   <li>非阻塞 — 后台线程是 daemon，不阻止 JVM 退出</li>
 * </ul>
 */
@Slf4j
public class MemoryMaintenance {

    /** 默认归档账本的天数阈值（90 天） */
    public static final int DEFAULT_ARCHIVE_DAYS = 90;
    /** 默认 offload 文件保留天数（30 天） */
    public static final int DEFAULT_OFFLOAD_TTL_DAYS = 30;
    /** 默认合并触发阈值：每日账本条数 >= 此值时触发 LLM 合并 */
    public static final int DEFAULT_CONSOLIDATE_THRESHOLD = 7;

    private final WorkspaceManager workspace;
    private final HarnessChatModel model;
    private final int archiveDays;
    private final int offloadTtlDays;
    private final int consolidateThreshold;

    private ScheduledExecutorService scheduler;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public MemoryMaintenance(WorkspaceManager workspace, HarnessChatModel model) {
        this(workspace, model, DEFAULT_ARCHIVE_DAYS, DEFAULT_OFFLOAD_TTL_DAYS, DEFAULT_CONSOLIDATE_THRESHOLD);
    }

    public MemoryMaintenance(WorkspaceManager workspace, HarnessChatModel model,
                             int archiveDays, int offloadTtlDays, int consolidateThreshold) {
        this.workspace = workspace;
        this.model = model;
        this.archiveDays = archiveDays;
        this.offloadTtlDays = offloadTtlDays;
        this.consolidateThreshold = consolidateThreshold;
    }

    /**
     * 一次性运行所有维护步骤。
     * <p>
     * 顺序：归档 → 清理 offload → 合并账本（可选）
     */
    public void runOnce() {
        if (!running.compareAndSet(false, true)) {
            log.warn("[Maintenance] 已有维护任务在运行，跳过本次");
            return;
        }
        try {
            log.info("[Maintenance] 开始后台维护 (archiveDays={}, offloadTtlDays={}, consolidateThreshold={})",
                    archiveDays, offloadTtlDays, consolidateThreshold);

            // 1. 归档旧每日账本
            int archived = workspace.archiveOldDailyMemories(archiveDays);

            // 2. 清理旧 offload 文件
            int cleaned = workspace.cleanOldOffloadFiles(offloadTtlDays);

            // 3. 合并每日账本到 MEMORY.md（仅当账本数量超过阈值）
            int consolidated = 0;
            int dailyCount = workspace.listDailyMemoryFiles().size();
            if (model != null && dailyCount >= consolidateThreshold) {
                try {
                    workspace.consolidateWithLLM(model);
                    consolidated = dailyCount;
                    log.info("[Maintenance] 合并 {} 个每日账本到 MEMORY.md", dailyCount);
                } catch (Exception e) {
                    log.warn("[Maintenance] 合并失败: {}", e.getMessage());
                }
            }

            log.info("[Maintenance] 维护完成: 归档 {} 个账本, 清理 {} 个 offload, 合并 {} 个账本",
                    archived, cleaned, consolidated);
        } catch (Exception e) {
            log.error("[Maintenance] 维护异常: {}", e.getMessage(), e);
        } finally {
            running.set(false);
        }
    }

    /**
     * 启动定时维护。重复调用会被忽略。
     *
     * @param period   周期
     * @param unit     时间单位
     */
    public void startScheduled(long period, TimeUnit unit) {
        if (scheduler != null) {
            log.warn("[Maintenance] 定时任务已存在，忽略");
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "memory-maintenance");
            t.setDaemon(true);
            return t;
        });
        // 延迟 1 分钟后开始，避免启动时立即跑
        long initialDelay = Math.min(1, period);
        scheduler.scheduleAtFixedRate(this::runOnce, initialDelay, period, unit);
        log.info("[Maintenance] 启动定时维护: 每 {} {}", period, unit);
    }

    /** 停止定时维护。 */
    public void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
            log.info("[Maintenance] 已停止定时维护");
        }
    }

    /**
     * 便捷静态方法：用默认配置运行一次维护。
     */
    public static void runOnce(WorkspaceManager workspace, HarnessChatModel model) {
        new MemoryMaintenance(workspace, model).runOnce();
    }
}
