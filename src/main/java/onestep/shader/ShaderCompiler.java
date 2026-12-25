package onestep.shader;

import onestep.core.Log;
import onestep.internal.shader.GlslcCompiler;
import onestep.internal.shader.ShadercCompiler;
import onestep.internal.shader.ShaderDiagnostics;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Strategy for turning generated GLSL into SPIR-V.
 *
 * <p>Selection is shaderc-first (through {@code vulkan.ShaderManager}) with an
 * external {@code glslc} process as the fallback. The selected instance logs
 * itself exactly once. A syntax error is a normal compile failure and does not
 * trigger fallback; only a native/toolchain failure does.</p>
 */
public interface ShaderCompiler {

    String name();

    String version();

    Result compile(String glsl, ShaderKind kind, String sourceName);

    /** Extra capability hook used by the selector; not part of the compile contract. */
    default boolean available() { return true; }

    /** Immutable result of one compile attempt. */
    final class Result {
        private static final int SPIRV_MAGIC = 0x07230203;

        private final byte[] spirv;
        private final long nanos;
        private final List<Diagnostic> diagnostics;
        private final boolean toolchainFailure;

        public Result(byte[] spirv, long nanos, List<Diagnostic> diagnostics) {
            this(spirv, nanos, diagnostics, false);
        }

        public Result(byte[] spirv, long nanos, List<Diagnostic> diagnostics, boolean toolchainFailure) {
            this.spirv = spirv == null ? new byte[0] : spirv.clone();
            this.nanos = Math.max(0L, nanos);
            this.diagnostics = diagnostics == null
                    ? List.of()
                    : Collections.unmodifiableList(new ArrayList<>(diagnostics));
            this.toolchainFailure = toolchainFailure;
        }

        public byte[] spirv() { return spirv.clone(); }

        public long nanos() { return nanos; }

        public List<Diagnostic> diagnostics() { return diagnostics; }

        /** True only when the compiler itself could not run, not for shader syntax errors. */
        public boolean toolchainFailure() { return toolchainFailure; }

        public boolean success() { return hasSpirvMagic(spirv); }

        public static boolean hasSpirvMagic(byte[] bytes) {
            if (bytes == null || bytes.length < 4) return false;
            int magic = (bytes[0] & 0xFF)
                    | ((bytes[1] & 0xFF) << 8)
                    | ((bytes[2] & 0xFF) << 16)
                    | ((bytes[3] & 0xFF) << 24);
            return magic == SPIRV_MAGIC;
        }

        public static Result success(byte[] spirv, long nanos) {
            return new Result(spirv, nanos, List.of(), false);
        }

        public static Result failure(long nanos, List<Diagnostic> diagnostics, boolean toolchainFailure) {
            return new Result(new byte[0], nanos, diagnostics, toolchainFailure);
        }
    }

    /** Lazily selected singleton. */
    static ShaderCompiler selected() { return Holder.INSTANCE; }

    /** Rebuilds the selection (useful only for tests that simulate a missing toolchain). */
    static void resetSelection() { Holder.reset(); }

    /** The compiler currently doing the work, without the selection wrapper. */
    static ShaderCompiler active() { return Holder.INSTANCE.delegate(); }

    /** Stable description for cache keys. */
    static String cacheIdentity() {
        ShaderCompiler c = active();
        return c.name() + " " + c.version();
    }

    /** Selection wrapper: shaderc first, glslc only on a real toolchain failure. */
    final class Selected implements ShaderCompiler {
        private final ShadercCompiler shaderc = new ShadercCompiler();
        private final GlslcCompiler glslc = new GlslcCompiler();
        private final AtomicBoolean logged = new AtomicBoolean();
        private volatile ShaderCompiler delegate;

        Selected() {
            ShaderCompiler initial;
            try {
                initial = shaderc.available() ? shaderc : (glslc.available() ? glslc : shaderc);
            } catch (Throwable ignored) {
                initial = glslc.available() ? glslc : shaderc;
            }
            delegate = Objects.requireNonNull(initial, "shader compiler");
            logOnce(delegate);
        }

        private void logOnce(ShaderCompiler compiler) {
            if (logged.compareAndSet(false, true)) {
                Log.info("ShaderCompiler: using %s (%s)", compiler.name(), compiler.version());
            }
        }

        public ShaderCompiler delegate() { return delegate; }

        @Override public String name() { return delegate.name(); }

        @Override public String version() { return delegate.version(); }

        @Override public boolean available() { return delegate.available(); }

        @Override
        public Result compile(String glsl, ShaderKind kind, String sourceName) {
            ShaderCompiler current = delegate;
            Result result;
            try {
                result = current.compile(glsl, kind, sourceName);
            } catch (Throwable t) {
                result = Result.failure(0L,
                        ShaderDiagnostics.parse(String.valueOf(t.getMessage()), glsl, sourceName),
                        true);
            }
            if (result.success() || current != shaderc || !glslc.available()) return result;
            if (!result.toolchainFailure()) return result;
            synchronized (this) {
                if (delegate == shaderc) {
                    delegate = glslc;
                }
            }
            return delegate.compile(glsl, kind, sourceName);
        }
    }

    final class Holder {
        private static volatile Selected INSTANCE = new Selected();

        private Holder() {}

        static void reset() {
            synchronized (Holder.class) {
                INSTANCE = new Selected();
            }
        }
    }
}
