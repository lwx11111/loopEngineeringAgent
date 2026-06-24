package com.simple.agent.skill;

import com.simple.agent.SimpleTool;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 技能管理器，参考 agentscope-java SkillBox。
 * <p>
 * 核心功能：
 * <ul>
 *   <li>注册/注销技能</li>
 *   <li>生成技能系统提示（告诉模型有哪些可用技能）</li>
 *   <li>加载技能（激活工具 + 注入技能内容）</li>
 *   <li>提供 load_skill 工具供模型动态加载技能</li>
 * </ul>
 * <p>
 * 与框架一致的设计：
 * <ul>
 *   <li>技能默认不激活，模型通过 load_skill 工具按需加载</li>
 *   <li>加载后技能关联的工具才注册到 agent</li>
 *   <li>技能内容注入到系统提示中</li>
 * </ul>
 */
@Slf4j
public class SimpleSkillBox {

    private final Map<String, SimpleSkill> skills = new ConcurrentHashMap<>();
    private final List<SimpleTool> activeTools = new ArrayList<>();
    private Path workDir; // 技能工作目录，脚本文件写入此处

    /**
     * 注册技能
     */
    public void registerSkill(SimpleSkill skill) {
        if (skill == null) throw new IllegalArgumentException("技能不能为空");
        skills.put(skill.getSkillId(), skill);
        log.info("[SkillBox] 注册技能: {}", skill.getSkillId());
    }

    /**
     * 注销技能
     */
    public void removeSkill(String skillId) {
        skills.remove(skillId);
        activeTools.removeIf(t -> false); // 不需要移除，工具是按引用的
        log.info("[SkillBox] 注销技能: {}", skillId);
    }

    /**
     * 获取技能
     */
    public SimpleSkill getSkill(String skillId) {
        return skills.get(skillId);
    }

    /**
     * 获取所有技能 ID
     */
    public Set<String> getAllSkillIds() {
        return Collections.unmodifiableSet(skills.keySet());
    }

    /**
     * 生成技能系统提示，告诉模型有哪些可用技能。
     * <p>
     * 参考框架 AgentSkillPromptProvider，只列出技能名称和描述，
     * 不暴露技能内容（需要模型通过 load_skill 加载）。
     */
    public String getSkillSystemPrompt() {
        if (skills.isEmpty()) return "";

        StringBuilder sb = new StringBuilder();
        sb.append("## 可用技能\n\n");
        sb.append("你可以使用 `load_skill` 工具加载以下技能。加载后，技能的指令和工具将变为可用。\n\n");

        for (SimpleSkill skill : skills.values()) {
            sb.append("- **").append(skill.getName()).append("**: ")
                    .append(skill.getDescription());
            if (!skill.getResources().isEmpty()) {
                sb.append(" (资源: ").append(String.join(", ", skill.getResourcePaths())).append(")");
            }
            if (!skill.getTools().isEmpty()) {
                sb.append(" (工具: ").append(skill.getTools().stream()
                        .map(SimpleTool::name).reduce((a, b) -> a + ", " + b).orElse(""))
                        .append(")");
            }
            sb.append("\n");
        }

        return sb.toString();
    }

    /**
     * 加载技能：激活技能 + 注册关联工具 + 返回技能内容。
     * <p>
     * 参考框架 SkillToolFactory.loadSkillResourceImpl()
     *
     * @param skillId 技能 ID
     * @return 加载结果（技能内容 + 可用资源列表）
     */
    public String loadSkill(String skillId) {
        SimpleSkill skill = skills.get(skillId);
        if (skill == null) {
            return "技能不存在: " + skillId + "\n可用技能: " + String.join(", ", skills.keySet());
        }

        // 激活技能
        skill.setActive(true);

        // 注册关联工具
        for (SimpleTool tool : skill.getTools()) {
            if (!activeTools.contains(tool)) {
                activeTools.add(tool);
            }
        }

        // 将技能资源写入磁盘（参考框架 SkillBox.uploadSkillFiles）
        String filesRoot = uploadSkillFiles(skill);

        // 构建加载结果
        StringBuilder result = new StringBuilder();
        result.append("成功加载技能: ").append(skillId).append("\n\n");
        result.append("### 技能指令\n---\n").append(skill.getSkillContent()).append("\n---\n\n");

        if (filesRoot != null) {
            result.append("### 文件根目录\n").append(filesRoot).append("\n\n");
        }

        if (!skill.getResources().isEmpty()) {
            result.append("### 可用资源\n");
            for (String path : skill.getResourcePaths()) {
                result.append("- ").append(path).append("\n");
            }
            result.append("\n使用 `read_skill_resource` 工具读取资源内容。\n");
        }

        if (!skill.getTools().isEmpty()) {
            result.append("\n### 已激活工具\n");
            for (SimpleTool tool : skill.getTools()) {
                result.append("- **").append(tool.name()).append("**: ").append(tool.description()).append("\n");
            }
        }

        log.info("[SkillBox] 加载技能: {}, 工具数={}", skillId, skill.getTools().size());
        return result.toString();
    }

    /**
     * 读取技能资源内容
     */
    public String readSkillResource(String skillId, String resourcePath) {
        SimpleSkill skill = skills.get(skillId);
        if (skill == null) {
            return "技能不存在: " + skillId;
        }

        // 特殊路径 SKILL.md → 返回技能内容
        if ("SKILL.md".equals(resourcePath)) {
            return "# " + skill.getName() + "\n\n" + skill.getDescription() + "\n\n" + skill.getSkillContent();
        }

        String content = skill.getResource(resourcePath);
        if (content == null) {
            return "资源不存在: " + resourcePath + "\n可用资源: " + String.join(", ", skill.getResourcePaths());
        }
        return content;
    }

    /**
     * 获取所有已激活的工具（供 Agent 使用）
     */
    public List<SimpleTool> getActiveTools() {
        return new ArrayList<>(activeTools);
    }

    /**
     * 停用所有技能
     */
    public void deactivateAll() {
        for (SimpleSkill skill : skills.values()) {
            skill.setActive(false);
        }
        activeTools.clear();
    }

    /**
     * 创建 load_skill 工具
     */
    public SimpleTool createLoadSkillTool() {
        return new SimpleTool() {
            @Override public String name() { return "load_skill"; }
            @Override public String description() {
                return "加载指定技能。加载后，技能的指令和工具将变为可用。"
                        + "可用技能: " + String.join(", ", skills.keySet());
            }
            @Override public boolean concurrencySafe() { return true; }
            @Override public Map<String, Object> parameters() {
                return Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "skill_id", Map.of("type", "string",
                                        "description", "要加载的技能 ID",
                                        "enum", new ArrayList<>(skills.keySet()))
                        ),
                        "required", List.of("skill_id")
                );
            }
            @Override public String execute(Map<String, Object> arguments) {
                String skillId = (String) arguments.getOrDefault("skill_id", "");
                return loadSkill(skillId);
            }
        };
    }

    /**
     * 创建 read_skill_resource 工具
     */
    public SimpleTool createReadSkillResourceTool() {
        return new SimpleTool() {
            @Override public String name() { return "read_skill_resource"; }
            @Override public String description() {
                return "读取技能资源文件内容。使用 load_skill 加载技能后，"
                        + "用此工具读取技能附带的脚本、配置等资源文件。";
            }
            @Override public boolean concurrencySafe() { return true; }
            @Override public Map<String, Object> parameters() {
                return Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "skill_id", Map.of("type", "string", "description", "技能 ID"),
                                "resource_path", Map.of("type", "string",
                                        "description", "资源路径，如 'scripts/run.sh' 或 'SKILL.md'")
                        ),
                        "required", List.of("skill_id", "resource_path")
                );
            }
            @Override public String execute(Map<String, Object> arguments) {
                String skillId = (String) arguments.getOrDefault("skill_id", "");
                String resourcePath = (String) arguments.getOrDefault("resource_path", "");
                return readSkillResource(skillId, resourcePath);
            }
        };
    }

    // ==================== 执行环境 ====================

    /**
     * 设置技能工作目录。脚本文件将写入此目录。
     * <p>
     * 参考框架 SkillBox.setWorkDir()
     */
    public void setWorkDir(String dir) {
        this.workDir = Paths.get(dir);
        try {
            Files.createDirectories(this.workDir);
        } catch (IOException e) {
            throw new RuntimeException("创建工作目录失败: " + dir, e);
        }
    }

    public String getWorkDir() {
        return workDir != null ? workDir.toAbsolutePath().toString() : null;
    }

    /**
     * 将技能资源文件写入磁盘。
     * <p>
     * 参考框架 SkillBox.uploadSkillFiles()：
     * <ul>
     *   <li>每个技能一个子目录: workDir/skillId/</li>
     *   <li>资源按路径写入: workDir/skillId/scripts/run.py</li>
     *   <li>脚本文件自动设置可执行权限</li>
     * </ul>
     *
     * @return 文件根目录路径，或 null（无资源或无 workDir）
     */
    private String uploadSkillFiles(SimpleSkill skill) {
        if (workDir == null || skill.getResources().isEmpty()) {
            return null;
        }

        Path skillDir = workDir.resolve(skill.getSkillId());
        try {
            Files.createDirectories(skillDir);
        } catch (IOException e) {
            log.error("[SkillBox] 创建技能目录失败: {}", skillDir, e);
            return null;
        }

        int fileCount = 0;
        for (Map.Entry<String, String> entry : skill.getResources().entrySet()) {
            String resourcePath = entry.getKey();
            String content = entry.getValue();

            Path targetPath = skillDir.resolve(resourcePath).normalize();

            // 安全检查：防止路径遍历
            if (!targetPath.startsWith(skillDir)) {
                log.warn("[SkillBox] 跳过无效路径: {}", resourcePath);
                continue;
            }

            try {
                Files.createDirectories(targetPath.getParent());
                Files.writeString(targetPath, content);

                // 脚本文件设置可执行权限
                if (resourcePath.endsWith(".py") || resourcePath.endsWith(".sh")) {
                    targetPath.toFile().setExecutable(true);
                }

                fileCount++;
                log.debug("[SkillBox] 写入资源文件: {}", targetPath);
            } catch (IOException e) {
                log.error("[SkillBox] 写入资源文件失败: {}", targetPath, e);
            }
        }

        log.info("[SkillBox] 写入 {} 个资源文件到: {}", fileCount, skillDir);
        return skillDir.toAbsolutePath().toString();
    }
}
