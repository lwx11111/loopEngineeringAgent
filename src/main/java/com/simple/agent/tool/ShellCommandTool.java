package com.simple.agent.tool;

import com.simple.agent.SimpleTool;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

/**
 * Shell 命令执行工具，参考 agentscope-java ShellCommandTool。
 * <p>
 * 功能：
 * <ul>
 *   <li>执行 shell 命令并返回 stdout/stderr/returncode</li>
 *   <li>支持工作目录（baseDir）</li>
 *   <li>支持超时（默认 60 秒）</li>
 *   <li>concurrencySafe=false（命令执行有副作用）</li>
 * </ul>
 * <p>
 * 安全警告：此工具允许执行任意命令，生产环境应加白名单。
 */
@Slf4j
public class ShellCommandTool implements SimpleTool {

    private final String baseDir;
    private final int defaultTimeout;

    public ShellCommandTool() {
        this(null, 60);
    }

    public ShellCommandTool(String baseDir) {
        this(baseDir, 60);
    }

    public ShellCommandTool(String baseDir, int defaultTimeout) {
        this.baseDir = baseDir;
        this.defaultTimeout = defaultTimeout;
    }

    @Override
    public String name() {
        return "execute_shell_command";
    }

    @Override
    public String description() {
        String desc = "Execute a shell command and return the result.";
        if (baseDir != null) {
            desc += " WORKING DIRECTORY: " + baseDir + ".";
        }
        desc += " Returns output in format: <returncode>N</returncode><stdout>...</stdout><stderr>...</stderr>";
        return desc;
    }

    @Override
    public boolean concurrencySafe() {
        return false;
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "command", Map.of("type", "string",
                                "description", "The shell command to execute"),
                        "timeout", Map.of("type", "integer",
                                "description", "Timeout in seconds (default: " + defaultTimeout + ")")
                ),
                "required", List.of("command")
        );
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        String command = (String) arguments.getOrDefault("command", "");
        if (command.isEmpty()) return "Error: command is required";

        int timeout = arguments.containsKey("timeout")
                ? ((Number) arguments.get("timeout")).intValue()
                : defaultTimeout;

        try {
            log.info("[ShellCommand] 执行: {} (timeout={}s)", command, timeout);

            ProcessBuilder pb;
            String os = System.getProperty("os.name").toLowerCase();
            if (os.contains("win")) {
                pb = new ProcessBuilder("cmd.exe", "/c", command);
            } else {
                pb = new ProcessBuilder("sh", "-c", command);
            }

            if (baseDir != null) {
                pb.directory(Path.of(baseDir).toFile());
            }

            pb.redirectErrorStream(false);
            Process process = pb.start();

            // 异步读取 stdout 和 stderr
            StringBuilder stdout = new StringBuilder();
            StringBuilder stderr = new StringBuilder();

            try (BufferedReader stdoutReader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
                 BufferedReader stderrReader = new BufferedReader(
                    new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {

                // 读取 stdout
                String line;
                while ((line = stdoutReader.readLine()) != null) {
                    stdout.append(line).append("\n");
                }

                // 读取 stderr
                while ((line = stderrReader.readLine()) != null) {
                    stderr.append(line).append("\n");
                }
            }

            boolean completed = process.waitFor(timeout, java.util.concurrent.TimeUnit.SECONDS);
            if (!completed) {
                process.destroyForcibly();
                return "<returncode>-1</returncode><stdout></stdout>"
                        + "<stderr>TimeoutError: Command exceeded " + timeout + " seconds</stderr>";
            }

            int returnCode = process.exitValue();
            String result = String.format(
                    "<returncode>%d</returncode><stdout>%s</stdout><stderr>%s</stderr>",
                    returnCode,
                    stdout.toString().trim(),
                    stderr.toString().trim());

            log.info("[ShellCommand] 完成: returnCode={}", returnCode);
            return result;

        } catch (Exception e) {
            log.error("[ShellCommand] 执行失败: {}", e.getMessage());
            return "<returncode>-1</returncode><stdout></stdout>"
                    + "<stderr>Error: " + e.getMessage() + "</stderr>";
        }
    }
}
