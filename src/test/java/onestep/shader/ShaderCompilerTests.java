package onestep.shader;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ShaderCompilerTests {

    private static final String VALID_FRAG = """
            #version 450
            layout(location = 0) out vec4 fragColor;
            void main() { fragColor = vec4(1.0); }
            """;

    private static final String BAD_FRAG = """
            #version 450
            // M5NODE:42|badNode|TestNode.java:123
            layout(location = 0) out vec4 fragColor;
            void main() { fragColor = ; }
            """;

    @Test
    void selectedCompilerProducesSpirv() {
        ShaderCompiler compiler = ShaderCompiler.selected();
        assertNotNull(compiler, "a shader compiler strategy is always selected");
        boolean shaderc = compiler.available();
        org.junit.jupiter.api.Assumptions.assumeTrue(shaderc,
                "neither shaderc nor glslc is available in this environment");

        ShaderCompiler.Result result = compiler.compile(VALID_FRAG, ShaderKind.FROM_GLSL, "valid.frag");
        assertTrue(ShaderCompiler.Result.hasSpirvMagic(result.spirv()),
                "expected SPIR-V magic, got " + result.spirv().length + " bytes; diagnostics="
                        + result.diagnostics());
        assertTrue(result.nanos() >= 0L);
    }

    @Test
    void syntaxErrorDiagnosticsMapToNodeMarker() {
        ShaderCompiler compiler = ShaderCompiler.selected();
        org.junit.jupiter.api.Assumptions.assumeTrue(compiler.available(),
                "neither shaderc nor glslc is available in this environment");

        ShaderCompiler.Result result = compiler.compile(BAD_FRAG, ShaderKind.FROM_GLSL, "bad.frag");
        assertFalse(result.success(), "invalid GLSL must not produce a SPIR-V module");
        List<Diagnostic> diagnostics = result.diagnostics();
        assertFalse(diagnostics.isEmpty(), "compiler should report the syntax error");
        assertTrue(diagnostics.stream().anyMatch(d ->
                        "badNode".equals(onestep.internal.shader.ShaderDiagnostics.nodeName(d))
                                && "TestNode.java:123".equals(onestep.internal.shader.ShaderDiagnostics.javaLocation(d))),
                "expected M5NODE mapping, got " + diagnostics);
    }

    @Test
    void selectionReportsExactlyOneCompiler() {
        ShaderCompiler selected = ShaderCompiler.selected();
        assertNotNull(selected.name());
        assertFalse(selected.name().isBlank());
        assertNotNull(selected.version());
        assertNotNull(ShaderCompiler.active());
    }
}
