package onestep.internal.shader;

import onestep.shader.Diagnostic;
import onestep.shader.ShaderCompiler;
import onestep.shader.ShaderKind;
import vulkan.ShaderManager;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.lwjgl.util.shaderc.Shaderc.*;

/**
 * shaderc-backed compiler. It delegates include expansion and SPIR-V generation
 * to the existing {@link ShaderManager} so generated shaders see the same
 * {@code shaders_src/include} search path as the legacy pipeline.
 *
 * <p>Stage convention: generated files are stage-specific. Every kind except
 * {@link ShaderKind#VERTEX} and {@link ShaderKind#COMPUTE} is emitted as a
 * fragment shader (surface/unlit/sprite/post/particle include their own vertex
 * source only when the emitter needs one).</p>
 */
public final class ShadercCompiler implements ShaderCompiler {

    private static final String VERSION = "Vulkan 1.0 / LWJGL shaderc";

    @Override public String name() { return "shaderc"; }

    @Override
    public String version() { return VERSION; }

    @Override
    public boolean available() {
        try {
            long compiler = shaderc_compiler_initialize();
            if (compiler == 0L) return false;
            shaderc_compiler_release(compiler);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** ShaderKind -> shaderc stage constant. */
    public static int stage(ShaderKind kind) {
        if (kind == ShaderKind.VERTEX) return shaderc_glsl_vertex_shader;
        if (kind == ShaderKind.COMPUTE) return shaderc_glsl_compute_shader;
        return shaderc_glsl_fragment_shader;
    }

    @Override
    public Result compile(String glsl, ShaderKind kind, String sourceName) {
        long start = System.nanoTime();
        String name = sourceName == null || sourceName.isBlank() ? "generated.frag" : sourceName;
        Path sourcePath = null;
        try {
            Path candidate = Path.of(name);
            if (Files.isRegularFile(candidate)) sourcePath = candidate.toAbsolutePath().normalize();
        } catch (Throwable ignored) {
            // An in-memory source name is the common case.
        }
        if (sourcePath == null) {
            // Graph emitters request node includes by basename (screen.glsl, noise.glsl...).
            // Give ShaderManager a source path in that directory so its include resolver finds
            // them, while shaders_src/include remains the fallback for globals.glsl/lighting.glsl.
            Path generated = Path.of("shaders_src", "include", "nodes", "generated.frag")
                    .toAbsolutePath().normalize();
            if (Files.isDirectory(generated.getParent())) sourcePath = generated;
        }
        try {
            ByteBuffer bytes = ShaderManager.compileGlsl(glsl, stage(kind), name, sourcePath);
            byte[] spirv = new byte[bytes.remaining()];
            bytes.get(spirv);
            return Result.success(spirv, System.nanoTime() - start);
        } catch (Throwable t) {
            String message = String.valueOf(t.getMessage());
            List<Diagnostic> diagnostics = ShaderDiagnostics.parse(message, glsl, name);
            boolean toolchainFailure = isToolchainFailure(t, message);
            return Result.failure(System.nanoTime() - start, diagnostics, toolchainFailure);
        }
    }

    private static boolean isToolchainFailure(Throwable t, String message) {
        if (t instanceof LinkageError || t instanceof ExceptionInInitializerError) return true;
        String m = message == null ? "" : message.toLowerCase();
        return m.contains("native") || m.contains("failed to load")
                || m.contains("nounsatisfiedlinkerror") || m.contains("noclassdeffounderror");
    }
}
