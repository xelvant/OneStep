package onestep.gfx2d;

import onestep.core.Log;
import onestep.shader.Shader;
import onestep.shader.ShaderBuilder;

import java.nio.ByteBuffer;

/**
 * Public, Vulkan-free handle for a custom Canvas / sprite fragment shader.
 *
 * <p>The handle accepts either an already compiled {@link Shader} or a raw GLSL path.
 * Compiling a GLSL path never happens on the calling (render) thread: {@link #fromGlsl(String)}
 * starts a short-lived daemon worker and leaves the handle unresolved until that worker
 * finishes. Any failure is logged and the handle stays unresolved so the renderer falls
 * back to the built-in Canvas shaders. No Vulkan type is exposed by this class.</p>
 */
public final class CanvasShader {
    private final String name;
    private final Object source;
    private volatile Shader compiled;
    private volatile ByteBuffer spirv;

    private CanvasShader(String name, Object source, Shader compiled) {
        this.name = name;
        this.source = source;
        this.compiled = compiled;
    }

    /** Wraps a shader that has already been compiled by the caller. */
    public static CanvasShader fromShader(Shader shader) {
        if (shader == null) throw new IllegalArgumentException("shader is null");
        return new CanvasShader(shader.name(), shader, shader);
    }

    /**
     * Creates a handle for a raw GLSL file. Compilation runs on a daemon worker;
     * this method only validates the path and returns immediately.
     */
    public static CanvasShader fromGlsl(String path) {
        if (path == null || path.isBlank()) throw new IllegalArgumentException("GLSL path is blank");
        String normalized = path.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        int dot = normalized.lastIndexOf('.');
        String shaderName = normalized.substring(slash + 1, dot > slash ? dot : normalized.length());
        if (shaderName.isEmpty()) shaderName = "canvas-shader";
        CanvasShader handle = new CanvasShader(shaderName, path, null);
        Thread worker = new Thread(() -> {
            try {
                handle.compiled = ShaderBuilder.fromGlsl(path).build();
            } catch (Throwable t) {
                Log.error("[CanvasShader] GLSL compile failed for '%s': %s", path, t.getMessage());
            }
        }, "onestep-canvas-shader-compile");
        worker.setDaemon(true);
        worker.start();
        return handle;
    }

    /**
     * Adapter for the public {@code setShader(Object)} hooks. Returns {@code null} for
     * unrelated objects so callers can keep their previous "opaque state" behaviour.
     */
    public static CanvasShader wrap(Object source) {
        if (source instanceof CanvasShader handle) return handle;
        if (source instanceof Shader shader) return fromShader(shader);
        return null;
    }

    /** Diagnostic name; derived from the file name for {@link #fromGlsl(String)}. */
    public String name() { return name; }

    /**
     * The original source object (a {@link Shader} or a GLSL path {@link String}).
     * Never a Vulkan type.
     */
    public Object source() { return source; }

    /** Resolved shader, or {@code null} while a deferred GLSL compile is pending/failed. */
    public Shader shader() { return compiled; }

    /** True once a shader is available for pipeline creation. */
    public boolean ready() { return compiled != null; }

    /**
     * Internal accessor: a direct, cached SPIR-V view for pipeline creation.
     * Returns a duplicate so callers cannot disturb the cached buffer position.
     */
    public ByteBuffer spirv() {
        Shader shader = compiled;
        if (shader == null) return null;
        ByteBuffer cached = spirv;
        if (cached == null) {
            cached = shader.spirvDirect();
            spirv = cached;
        }
        return cached.duplicate();
    }
}
