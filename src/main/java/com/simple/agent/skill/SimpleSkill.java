package com.simple.agent.skill;

import lombok.extern.slf4j.Slf4j;

import java.util.*;

/**
 * 技能定义，参考 agentscope-java AgentSkill。
 * <p>
 * 一个 Skill 由以下部分组成：
 * <ul>
 *   <li>name — 技能名称</li>
 *   <li>description — 技能描述（告诉模型什么时候该用这个技能）</li>
 *   <li>skillContent — 技能内容/指令（加载后注入到系统提示中）</li>
 *   <li>resources — 附带资源文件（如脚本、配置、模板等）</li>
 *   <li>tools — 技能关联的工具（加载后注册到 agent）</li>
 * </ul>
 * <p>
 * Skill 的生命周期：
 * <ol>
 *   <li>注册到 SkillBox</li>
 *   <li>模型通过 load_skill 工具加载技能</li>
 *   <li>加载后：技能内容注入系统提示 + 关联工具注册到 agent</li>
 *   <li>模型使用技能提供的工具完成任务</li>
 * </ol>
 */
@Slf4j
public class SimpleSkill {

    private final String name;
    private final String description;
    private final String skillContent;
    private final Map<String, String> resources;
    private final List<com.simple.agent.SimpleTool> tools;
    private volatile boolean active = false;

    public SimpleSkill(String name, String description, String skillContent) {
        this(name, description, skillContent, null, null);
    }

    public SimpleSkill(String name, String description, String skillContent,
                       Map<String, String> resources, List<com.simple.agent.SimpleTool> tools) {
        if (name == null || name.isEmpty()) throw new IllegalArgumentException("技能名称不能为空");
        if (description == null || description.isEmpty()) throw new IllegalArgumentException("技能描述不能为空");
        if (skillContent == null || skillContent.isEmpty()) throw new IllegalArgumentException("技能内容不能为空");
        this.name = name;
        this.description = description;
        this.skillContent = skillContent;
        this.resources = resources != null ? new HashMap<>(resources) : new HashMap<>();
        this.tools = tools != null ? new ArrayList<>(tools) : new ArrayList<>();
    }

    public String getName() { return name; }
    public String getDescription() { return description; }
    public String getSkillContent() { return skillContent; }
    public Map<String, String> getResources() { return new HashMap<>(resources); }
    public List<com.simple.agent.SimpleTool> getTools() { return new ArrayList<>(tools); }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }

    /**
     * 获取技能 ID（name 作为唯一标识）
     */
    public String getSkillId() { return name; }

    /**
     * 获取资源路径列表
     */
    public Set<String> getResourcePaths() { return Collections.unmodifiableSet(resources.keySet()); }

    /**
     * 获取指定资源内容
     */
    public String getResource(String path) { return resources.get(path); }

    /**
     * 添加关联工具
     */
    public void addTool(com.simple.agent.SimpleTool tool) { this.tools.add(tool); }

    @Override
    public String toString() {
        return "SimpleSkill{name='" + name + "', description='" + description
                + "', resources=" + resources.keySet() + ", tools=" + tools.size() + "}";
    }

    /**
     * Builder 模式
     */
    public static Builder builder() { return new Builder(); }

    public static class Builder {
        private String name;
        private String description;
        private String skillContent;
        private final Map<String, String> resources = new HashMap<>();
        private final List<com.simple.agent.SimpleTool> tools = new ArrayList<>();

        public Builder name(String name) { this.name = name; return this; }
        public Builder description(String description) { this.description = description; return this; }
        public Builder skillContent(String skillContent) { this.skillContent = skillContent; return this; }
        public Builder addResource(String path, String content) { this.resources.put(path, content); return this; }
        public Builder addTool(com.simple.agent.SimpleTool tool) { this.tools.add(tool); return this; }
        public SimpleSkill build() {
            return new SimpleSkill(name, description, skillContent, resources, tools);
        }
    }
}
