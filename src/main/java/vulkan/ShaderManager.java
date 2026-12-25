package vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.shaderc.Shaderc;

import java.io.*;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.lwjgl.util.shaderc.Shaderc.*;

public class ShaderManager {
    private static final Pattern INCLUDE = Pattern.compile("^\\s*#\\s*include\\s*[<\"]([^>\"]+)[>\"]");

    public static ByteBuffer loadSpv(String resourcePath) {
        // Prefer freshly compiled shaders on disk so ShaderAutoCompiler output
        // is used immediately (avoids stale classpath copies).
        String fileName = resourcePath.contains("/") ? resourcePath.substring(resourcePath.lastIndexOf('/') + 1) : resourcePath;
        String[] candidates = new String[] {
            "src/main/resources/" + resourcePath,
            "src\\main\\resources\\" + resourcePath.replace("/", "\\"),
            "shaders/" + fileName,
            "shaders\\" + fileName
        };
        for (String c : candidates) {
            File f = new File(c);
            if (f.exists()) {
                try {
                    byte[] bytes = java.nio.file.Files.readAllBytes(f.toPath());
                    ByteBuffer bb = ByteBuffer.allocateDirect(bytes.length);
                    bb.put(bytes).flip();
                    return bb;
                } catch (IOException e) {
                    // fall through
                }
            }
        }
        // Fallback to classpath resource
        try (InputStream is = ShaderManager.class.getClassLoader().getResourceAsStream(resourcePath)) {
            if (is == null) throw new RuntimeException("Shader not found: " + resourcePath);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
            byte[] bytes = bos.toByteArray();
            ByteBuffer bb = ByteBuffer.allocateDirect(bytes.length);
            bb.put(bytes);
            bb.flip();
            return bb;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public static ByteBuffer compileGlsl(String source, int shaderKind) {
        return compileGlsl(source, shaderKind, "shader", null);
    }

    /**
     * Shaderc fallback used when a checked-in .spv is missing. The primary compiler is glslc
     * with GL_GOOGLE_include_directive; this path expands the same #include lines from
     * shaders_src/include so a source-only checkout still compiles.
     */
    public static ByteBuffer compileGlsl(String source, int shaderKind, String sourceName, Path sourcePath) {
        String expanded = expandIncludes(source, sourcePath, new HashSet<>());
        long compiler = shaderc_compiler_initialize();
        long options = shaderc_compile_options_initialize();
        shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_0);
        long result = shaderc_compile_into_spv(compiler, expanded, shaderKind, sourceName, "main", options);
        try {
            if (shaderc_result_get_compilation_status(result) != shaderc_compilation_status_success) {
                String msg = shaderc_result_get_error_message(result);
                if (msg == null || msg.isEmpty()) {
                    ByteBuffer bytes = shaderc_result_get_bytes(result);
                    msg = bytes != null ? new String(bytes.array(), StandardCharsets.UTF_8) : "compile failed";
                }
                throw new RuntimeException("Shader compile failed (" + sourceName + "): " + msg);
            }
            ByteBuffer bytes = shaderc_result_get_bytes(result);
            ByteBuffer copy = ByteBuffer.allocateDirect(bytes.remaining());
            copy.put(bytes).flip();
            return copy;
        } finally {
            shaderc_result_release(result);
            shaderc_compile_options_release(options);
            shaderc_compiler_release(compiler);
        }
    }

    /** Recursively expands #include lines; #line directives keep diagnostics file-relative. */
    private static String expandIncludes(String source, Path sourcePath, Set<Path> seen) {
        StringBuilder out = new StringBuilder(source.length() + 256);
        String[] lines = source.split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            Matcher m = INCLUDE.matcher(line);
            if (!m.find()) {
                out.append(line).append('\n');
                continue;
            }
            String name = m.group(1).replace('\\', '/');
            Path resolved = null;
            if (sourcePath != null && sourcePath.getParent() != null) {
                Path candidate = sourcePath.getParent().resolve(name).normalize();
                if (Files.isRegularFile(candidate)) resolved = candidate;
            }
            if (resolved == null) {
                Path candidate = Path.of("shaders_src/include", name).toAbsolutePath().normalize();
                if (Files.isRegularFile(candidate)) resolved = candidate;
            }
            if (resolved == null || !seen.add(resolved.toAbsolutePath().normalize())) {
                out.append("#error Unable to resolve shader include ").append(name).append('\n');
                continue;
            }
            try {
                String included = Files.readString(resolved, StandardCharsets.UTF_8);
                out.append("#line 1 \"").append(resolved.toAbsolutePath().normalize().toString().replace('\\', '/')).append("\"\n");
                out.append(expandIncludes(included, resolved, seen));
                out.append("#line ").append(i + 2).append('\n');
            } catch (IOException e) {
                out.append("#error Unable to read shader include ").append(name).append('\n');
            }
        }
        return out.toString();
    }
}
