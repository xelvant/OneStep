package onestep.internal.shader;

import onestep.shader.Diagnostic;
import onestep.shader.ShaderCompiler;
import onestep.shader.ShaderKind;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** External Vulkan SDK {@code glslc} fallback compiler. */
public final class GlslcCompiler implements ShaderCompiler {

    private volatile String executable;
    private volatile String version;
    private volatile boolean probed;

    @Override public String name() { return "glslc"; }

    @Override
    public String version() {
        String cached = version;
        if (cached != null) return cached;
        String exe = findExecutable();
        if (exe == null) return "unavailable";
        try {
            Process p = new ProcessBuilder(exe, "--version")
                    .redirectErrorStream(true).start();
            String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            p.waitFor();
            String[] lines = output.split("\\R");
            version = lines.length == 0 ? exe : lines[0].trim();
        } catch (Throwable ignored) {
            version = exe;
        }
        return version;
    }

    @Override
    public boolean available() {
        String exe = findExecutable();
        if (exe == null) return false;
        if (!probed) {
            try {
                Process p = new ProcessBuilder(exe, "--version")
                        .redirectErrorStream(true).start();
                p.getInputStream().readAllBytes();
                probed = p.waitFor() == 0;
            } catch (Throwable ignored) {
                probed = false;
            }
        }
        return probed;
    }

    @Override
    public Result compile(String glsl, ShaderKind kind, String sourceName) {
        long start = System.nanoTime();
        String exe = findExecutable();
        if (exe == null) {
            return Result.failure(System.nanoTime() - start,
                    ShaderDiagnostics.parse("ERROR: glslc executable not found", glsl, sourceName), true);
        }
        String stage = stageExtension(kind);
        Path temp = null;
        try {
            temp = Files.createTempDirectory("onestep-glslc-");
            String base = sanitize(sourceName == null || sourceName.isBlank() ? "generated" : sourceName);
            Path source = temp.resolve(base + "." + stage);
            Path binary = temp.resolve(base + ".spv");
            Files.writeString(source, glsl, StandardCharsets.UTF_8);

            List<String> command = new ArrayList<>();
            command.add(exe);
            command.add("--target-env=vulkan1.0");
            command.add("-I");
            command.add(includeDir("include").toString());
            command.add("-I");
            command.add(includeDir("include/nodes").toString());
            command.add("-I");
            command.add(includeDir("").toString());
            command.add("-o");
            command.add(binary.toAbsolutePath().toString());
            command.add(source.toAbsolutePath().toString());

            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int exit = process.waitFor();
            List<Diagnostic> diagnostics = ShaderDiagnostics.parse(output, glsl, sourceName);
            if (exit != 0 || !Files.isRegularFile(binary)) {
                return Result.failure(System.nanoTime() - start, diagnostics, false);
            }
            byte[] spirv = Files.readAllBytes(binary);
            if (!ShaderCompiler.Result.hasSpirvMagic(spirv)) {
                return Result.failure(System.nanoTime() - start,
                        ShaderDiagnostics.parse("ERROR: glslc produced no SPIR-V module", glsl, sourceName), false);
            }
            return new Result(spirv, System.nanoTime() - start, diagnostics, false);
        } catch (Throwable t) {
            String message = String.valueOf(t.getMessage());
            return Result.failure(System.nanoTime() - start,
                    ShaderDiagnostics.parse("ERROR: " + message, glsl, sourceName), true);
        } finally {
            deleteTemp(temp);
        }
    }

    private static String stageExtension(ShaderKind kind) {
        if (kind == ShaderKind.VERTEX) return "vert";
        if (kind == ShaderKind.COMPUTE) return "comp";
        return "frag";
    }

    private static Path includeDir(String child) {
        Path root = Path.of("shaders_src").toAbsolutePath().normalize();
        return child.isEmpty() ? root : root.resolve(child);
    }

    private static String sanitize(String sourceName) {
        String name = sourceName.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        String clean = name.replaceAll("[^A-Za-z0-9_.-]", "_");
        return clean.isEmpty() ? "shader" : clean;
    }

    private static void deleteTemp(Path temp) {
        if (temp == null) return;
        try (Stream<Path> walk = Files.walk(temp)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); }
                catch (Throwable ignored) { }
            });
        } catch (Throwable ignored) { }
    }

    private String findExecutable() {
        String cached = executable;
        if (cached != null) return cached.isBlank() ? null : cached;
        String found = null;
        String sdk = System.getenv("VULKAN_SDK");
        if (sdk != null && !sdk.isBlank()) {
            for (String candidate : new String[]{
                    sdk + File.separator + "Bin" + File.separator + "glslc.exe",
                    sdk + File.separator + "bin" + File.separator + "glslc"}) {
                if (new File(candidate).isFile()) { found = candidate; break; }
            }
        }
        if (found == null) {
            String known = "C:\\VulkanSDK\\1.4.363.0\\Bin\\glslc.exe";
            if (new File(known).isFile()) found = known;
        }
        if (found == null) {
            String path = System.getenv("PATH");
            if (path != null) {
                for (String dir : path.split(File.pathSeparator)) {
                    for (String name : new String[]{"glslc.exe", "glslc"}) {
                        File candidate = new File(dir, name);
                        if (candidate.isFile()) { found = candidate.getAbsolutePath(); break; }
                    }
                    if (found != null) break;
                }
            }
        }
        executable = found == null ? "" : found;
        return found;
    }
}
