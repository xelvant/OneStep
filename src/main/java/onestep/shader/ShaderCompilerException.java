package onestep.shader;

import onestep.core.GameException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Thrown when a shader cannot be compiled into usable SPIR-V. */
public final class ShaderCompilerException extends GameException {
    private final List<Diagnostic> diagnostics;

    public ShaderCompilerException(String message) {
        this(message, List.of(), null);
    }

    public ShaderCompilerException(String message, List<Diagnostic> diagnostics) {
        this(message, diagnostics, null);
    }

    public ShaderCompilerException(String message, List<Diagnostic> diagnostics, Throwable cause) {
        super(message, cause);
        this.diagnostics = diagnostics == null
                ? List.of()
                : Collections.unmodifiableList(new ArrayList<>(diagnostics));
    }

    public List<Diagnostic> diagnostics() { return diagnostics; }
}
