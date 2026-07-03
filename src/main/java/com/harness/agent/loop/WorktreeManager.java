package com.harness.agent.loop;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Git Worktree 管理器，参考 Loop Engineering 的 Worktree 隔离模式。
 * <p>
 * 核心原则：当两个 Agent 同时编辑同一文件时会产生合并冲突。
 * Git worktree 给每个 Agent 自己的工作目录，共享历史但不共享工作树。
 * <p>
 * 生命周期：
 * <ol>
 *   <li>create() — 创建隔离的 worktree</li>
 *   <li>使用 worktree 执行任务</li>
 *   <li>cleanup() — 任务完成后清理 worktree</li>
 * </ol>
 */
@Slf4j
public class WorktreeManager {

    private final String repoRoot;
    private final String worktreesDir;
    private final List<String> activeWorktrees = new ArrayList<>();

    public WorktreeManager(String repoRoot) {
        this.repoRoot = repoRoot;
        this.worktreesDir = repoRoot + "/.worktrees";
    }

    /**
     * 创建隔离的 worktree。
     * <p>
     * 执行: git worktree add <path> -b <branch-name> HEAD
     *
     * @param taskName 任务名称（用于分支命名）
     * @return worktree 路径
     */
    public String create(String taskName) {
        String branchName = "loop/" + sanitize(taskName) + "-" + UUID.randomUUID().toString().substring(0, 8);
        String worktreePath = worktreesDir + "/" + sanitize(taskName) + "-" + System.currentTimeMillis();

        try {
            // 确保目录存在
            Files.createDirectories(Path.of(worktreesDir));

            // 创建 worktree
            ProcessBuilder pb = new ProcessBuilder(
                    "git", "worktree", "add", worktreePath, "-b", branchName, "HEAD");
            pb.directory(Path.of(repoRoot).toFile());
            pb.redirectErrorStream(true);
            Process process = pb.start();
            int exitCode = process.waitFor();

            if (exitCode != 0) {
                String output = new String(process.getInputStream().readAllBytes());
                log.error("[Worktree] 创建失败: {}", output);
                // fallback：创建普通目录
                Files.createDirectories(Path.of(worktreePath));
                log.info("[Worktree] 使用普通目录作为 fallback: {}", worktreePath);
            } else {
                log.info("[Worktree] 创建成功: branch={}, path={}", branchName, worktreePath);
            }

            activeWorktrees.add(worktreePath);
            return worktreePath;

        } catch (Exception e) {
            log.error("[Worktree] 创建失败: {}", e.getMessage());
            // fallback：创建普通目录
            try {
                Files.createDirectories(Path.of(worktreePath));
                activeWorktrees.add(worktreePath);
                return worktreePath;
            } catch (IOException ex) {
                throw new RuntimeException("创建 worktree 目录失败", ex);
            }
        }
    }

    /**
     * 清理 worktree
     */
    public void cleanup(String worktreePath) {
        try {
            // 尝试 git worktree remove
            ProcessBuilder pb = new ProcessBuilder("git", "worktree", "remove", worktreePath, "--force");
            pb.directory(Path.of(repoRoot).toFile());
            pb.redirectErrorStream(true);
            Process process = pb.start();
            int exitCode = process.waitFor();

            if (exitCode != 0) {
                // fallback：直接删除目录
                deleteDirectory(Path.of(worktreePath));
            }

            activeWorktrees.remove(worktreePath);
            log.info("[Worktree] 清理完成: {}", worktreePath);

        } catch (Exception e) {
            log.error("[Worktree] 清理失败: {}", e.getMessage());
            // 尝试直接删除
            try {
                deleteDirectory(Path.of(worktreePath));
                activeWorktrees.remove(worktreePath);
            } catch (IOException ex) {
                log.error("[Worktree] 直接删除也失败: {}", ex.getMessage());
            }
        }
    }

    /**
     * 清理所有活跃的 worktree
     */
    public void cleanupAll() {
        for (String wt : new ArrayList<>(activeWorktrees)) {
            cleanup(wt);
        }
    }

    /**
     * 获取活跃的 worktree 列表
     */
    public List<String> getActiveWorktrees() {
        return new ArrayList<>(activeWorktrees);
    }

    private String sanitize(String name) {
        return name.replaceAll("[^a-zA-Z0-9_-]", "-").toLowerCase();
    }

    private void deleteDirectory(Path path) throws IOException {
        if (Files.exists(path)) {
            Files.walk(path)
                    .sorted(java.util.Comparator.reverseOrder())
                    .forEach(p -> {
                        try { Files.delete(p); } catch (IOException e) { /* ignore */ }
                    });
        }
    }
}
