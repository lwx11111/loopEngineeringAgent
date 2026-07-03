package com.harness.agent;

import com.harness.agent.model.ModelConfig;
import com.harness.agent.react.HarnessReActAgent;
import com.harness.agent.skill.Skill;
import com.harness.agent.skill.SkillBox;
import com.harness.agent.tool.ShellCommandTool;

/**
 * 带 Python 脚本的 SKILL 执行环境测试。
 * <p>
 * 演示完整流程：
 * 1. 定义带 Python 脚本资源的技能
 * 2. 加载技能时，脚本自动写入磁盘（workDir/skillId/scripts/）
 * 3. 模型通过 execute_shell_command 执行 Python 脚本
 * 4. 脚本结果返回给模型，模型基于结果回答用户
 * <p>
 * 参考框架 SkillBox.uploadSkillFiles() + ShellCommandTool 的执行模式。
 */
public class SkillExecutionDemo {

    private static final String WORK_DIR = "/tmp/loopAgent-skills";

    private static final ModelConfig config = new ModelConfig();

    private static HarnessChatModel createModel() {
        return config.createModel();
    }

    // ==================== 测试1: 数据分析技能（Python 脚本） ====================

    /**
     * 场景：用户要分析一组数据，技能提供 Python 脚本来计算统计信息。
     * <p>
     * 流程：
     * 1. 定义 data_analyzer 技能，附带 Python 脚本 analyze.py
     * 2. 模型加载技能 → 脚本写入 /tmp/loopAgent-skills/data_analyzer/scripts/analyze.py
     * 3. 模型通过 execute_shell_command 执行 python3 analyze.py
     * 4. 脚本输出统计结果 → 模型基于结果回答用户
     */
    private static void testDataAnalysisSkill() throws InterruptedException {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试1: 数据分析技能（Python 脚本执行）");
        System.out.println("=".repeat(60));

        HarnessChatModel model = createModel();

        // 定义 Python 分析脚本
        String analyzeScript = """
                #!/usr/bin/env python3
                import json
                import sys

                def analyze_data(data_str):
                    numbers = [float(x.strip()) for x in data_str.split(',') if x.strip()]
                    if not numbers:
                        return {"error": "No valid numbers found"}

                    numbers.sort()
                    n = len(numbers)

                    result = {
                        "count": n,
                        "sum": round(sum(numbers), 2),
                        "mean": round(sum(numbers) / n, 2),
                        "median": round(numbers[n // 2] if n % 2 == 1
                                        else (numbers[n // 2 - 1] + numbers[n // 2]) / 2, 2),
                        "min": round(min(numbers), 2),
                        "max": round(max(numbers), 2),
                        "range": round(max(numbers) - min(numbers), 2)
                    }
                    return result

                if __name__ == "__main__":
                    data = sys.argv[1] if len(sys.argv) > 1 else "1,2,3,4,5"
                    result = analyze_data(data)
                    print(json.dumps(result, ensure_ascii=False, indent=2))
                """;

        // 定义数据可视化脚本
        String visualizeScript = """
                #!/usr/bin/env python3
                import json
                import sys

                def generate_bar_chart(data_str):
                    numbers = [float(x.strip()) for x in data_str.split(',') if x.strip()]
                    if not numbers:
                        return "No data to visualize"

                    max_val = max(numbers)
                    lines = []
                    for i, num in enumerate(numbers):
                        bar_len = int((num / max_val) * 40) if max_val > 0 else 0
                        bar = '█' * bar_len
                        line = "  [" + str(i+1).rjust(2) + "] " + str(round(num,2)).rjust(8) + " |" + bar
                        lines.append(line)

                    return '\\n'.join(lines)

                if __name__ == "__main__":
                    data = sys.argv[1] if len(sys.argv) > 1 else "1,2,3,4,5"
                    print(generate_bar_chart(data))
                """;

        // 创建数据分析技能
        Skill dataAnalysisSkill = Skill.builder()
                .name("data_analyzer")
                .description("数据分析技能，可以计算统计信息、生成图表。提供 Python 脚本分析数据。")
                .skillContent("你是一个数据分析专家。请按以下步骤分析数据：\n"
                        + "1. 使用 execute_shell_command 执行 Python 脚本\n"
                        + "2. 脚本路径在文件根目录下的 scripts/ 子目录中\n"
                        + "   - analyze.py: 计算统计信息（均值、中位数、范围等）\n"
                        + "     用法: python3 <files-root>/scripts/analyze.py \"1,2,3,4,5\"\n"
                        + "   - visualize.py: 生成文本柱状图\n"
                        + "     用法: python3 <files-root>/scripts/visualize.py \"1,2,3,4,5\"\n"
                        + "3. 基于脚本输出，用自然语言解释分析结果\n"
                        + "4. 如有需要，可以多次调用不同脚本")
                .addResource("scripts/analyze.py", analyzeScript)
                .addResource("scripts/visualize.py", visualizeScript)
                .addTool(new ShellCommandTool())  // 技能关联 shell 命令执行工具
                .build();

        // 创建 SkillBox
        SkillBox skillBox = new SkillBox();
        skillBox.setWorkDir(WORK_DIR);  // 设置工作目录，脚本将写入此处
        skillBox.registerSkill(dataAnalysisSkill);

        // 创建 Agent
        HarnessReActAgent agent = HarnessReActAgent.builder()
                .model(model)
                .systemPrompt("你是一个有用的助手。如果需要分析数据，请先加载 data_analyzer 技能。"
                        + "加载后，使用 execute_shell_command 执行技能提供的 Python 脚本。请使用中文回复。")
                .maxIters(10)
                .skillBox(skillBox)
                .tool(skillBox.createLoadSkillTool())
                .tool(skillBox.createReadSkillResourceTool())
                .build();

        // 让模型分析一组数据
        System.out.println("\n--- 请模型分析数据 ---");
        String result = agent.run("请帮我分析这组数据：12.5, 8.3, 15.7, 6.2, 20.1, 11.8, 9.4, 17.6, 3.8, 14.2");
        System.out.println("Agent: " + result);
    }

    // ==================== 测试2: 文件处理技能（Python 脚本） ====================

    /**
     * 场景：技能提供 Python 脚本来处理文件，如 JSON 格式化、CSV 转换等。
     */
    private static void testFileProcessingSkill() throws InterruptedException {
        System.out.println("\n" + "=".repeat(60));
        System.out.println("测试2: 文件处理技能（Python 脚本执行）");
        System.out.println("=".repeat(60));

        HarnessChatModel model = createModel();

        // 定义 JSON 格式化脚本
        String jsonFormatScript = """
                #!/usr/bin/env python3
                import json
                import sys

                def format_json(file_path):
                    try:
                        with open(file_path, 'r', encoding='utf-8') as f:
                            data = json.load(f)
                        return json.dumps(data, ensure_ascii=False, indent=2)
                    except Exception as e:
                        return "Error: " + str(e)

                if __name__ == "__main__":
                    path = sys.argv[1] if len(sys.argv) > 1 else ""
                    print(format_json(path))
                """;

        // 定义文本统计脚本
        String textStatScript = """
                #!/usr/bin/env python3
                import sys

                def text_stats(file_path):
                    try:
                        with open(file_path, 'r', encoding='utf-8') as f:
                            content = f.read()

                        lines = content.split('\\n')
                        words = content.split()
                        chars = len(content)
                        chinese_chars = sum(1 for c in content if '\\u4e00' <= c <= '\\u9fff')
                        non_empty = sum(1 for l in lines if l.strip())

                        result = "文件统计信息:\\n"
                        result += "- 总行数: " + str(len(lines)) + "\\n"
                        result += "- 非空行数: " + str(non_empty) + "\\n"
                        result += "- 总词数: " + str(len(words)) + "\\n"
                        result += "- 总字符数: " + str(chars) + "\\n"
                        result += "- 中文字符数: " + str(chinese_chars)
                        return result
                    except Exception as e:
                        return "Error: " + str(e)

                if __name__ == "__main__":
                    path = sys.argv[1] if len(sys.argv) > 1 else ""
                    print(text_stats(path))
                """;

        // 创建文件处理技能
        Skill fileProcessSkill = Skill.builder()
                .name("file_processor")
                .description("文件处理技能，可以格式化 JSON、统计文本信息等。提供 Python 脚本处理文件。")
                .skillContent("你是一个文件处理专家。请按以下步骤处理文件：\n"
                        + "1. 使用 execute_shell_command 执行 Python 脚本\n"
                        + "2. 脚本路径在文件根目录下的 scripts/ 子目录中\n"
                        + "   - json_format.py: 格式化 JSON 文件\n"
                        + "     用法: python3 <files-root>/scripts/json_format.py /path/to/file.json\n"
                        + "   - text_stat.py: 统计文本文件信息\n"
                        + "     用法: python3 <files-root>/scripts/text_stat.py /path/to/file.txt\n"
                        + "3. 基于脚本输出，回答用户问题")
                .addResource("scripts/json_format.py", jsonFormatScript)
                .addResource("scripts/text_stat.py", textStatScript)
                .addTool(new ShellCommandTool())
                .build();

        // 创建 SkillBox
        SkillBox skillBox = new SkillBox();
        skillBox.setWorkDir(WORK_DIR);
        skillBox.registerSkill(fileProcessSkill);

        // 创建 Agent
        HarnessReActAgent agent = HarnessReActAgent.builder()
                .model(model)
                .systemPrompt("你是一个有用的助手。如果需要处理文件，请先加载 file_processor 技能。请使用中文回复。")
                .maxIters(10)
                .skillBox(skillBox)
                .tool(skillBox.createLoadSkillTool())
                .tool(skillBox.createReadSkillResourceTool())
                .build();

        // 先创建一个测试文件
        try {
            java.nio.file.Files.writeString(java.nio.file.Path.of("/tmp/test_data.json"),
                    "{\"name\":\"张三\",\"age\":30,\"hobbies\":[\"篮球\",\"游泳\"],\"address\":{\"city\":\"北京\"}}");
        } catch (Exception e) {
            // ignore
        }

        System.out.println("\n--- 请模型格式化 JSON 文件 ---");
        String result = agent.run("请帮我格式化 /tmp/test_data.json 这个 JSON 文件，让它更易读");
        System.out.println("Agent: " + result);
    }

    // ==================== 主入口 ====================

    public static void main(String[] args) throws InterruptedException {
        System.out.println("SKILL 执行环境测试（Python 脚本）");
        System.out.println("工作目录: " + WORK_DIR);

        String test = args.length > 0 ? args[0] : "1";

        switch (test) {
            case "1" -> testDataAnalysisSkill();
            case "2" -> testFileProcessingSkill();
            case "all" -> {
                testDataAnalysisSkill();
                testFileProcessingSkill();
            }
            default -> System.out.println("用法: java ... SkillExecutionDemo [1|2|all]");
        }
    }
}
