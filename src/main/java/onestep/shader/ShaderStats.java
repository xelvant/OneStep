package onestep.shader;

/** Immutable snapshot of graph size and simplification results. */
public final class ShaderStats {
    private final int nodeCount;
    private final int optimizedNodeCount;
    private final int instructionEstimate;
    private final double compileMs;
    private final boolean cacheHit;

    private final int rawNodeCount;
    private final int cseHits;
    private final int foldedCount;

    ShaderStats(int nodeCount, int optimizedNodeCount, int instructionEstimate,
                double compileMs, boolean cacheHit,
                int rawNodeCount, int cseHits, int foldedCount) {
        this.nodeCount = nodeCount;
        this.optimizedNodeCount = optimizedNodeCount;
        this.instructionEstimate = instructionEstimate;
        this.compileMs = compileMs;
        this.cacheHit = cacheHit;
        this.rawNodeCount = rawNodeCount;
        this.cseHits = cseHits;
        this.foldedCount = foldedCount;
    }

    /** Number of structurally distinct nodes created by the builder. */
    public int nodeCount() { return nodeCount; }

    /** Number of nodes still reachable from the shader outputs after dead-node elimination. */
    public int optimizedNodeCount() { return optimizedNodeCount; }

    /** Rough number of emitted GLSL statements (excludes inlined constants). */
    public int instructionEstimate() { return instructionEstimate; }

    public double compileMs() { return compileMs; }
    public boolean cacheHit() { return cacheHit; }

    /** Number of make() calls before common-subexpression elimination. */
    public int rawNodeCount() { return rawNodeCount; }
    public int cseHits() { return cseHits; }
    public int foldedCount() { return foldedCount; }

    @Override
    public String toString() {
        return "ShaderStats{nodes=" + nodeCount + ", reachable=" + optimizedNodeCount
                + ", instructions=" + instructionEstimate + ", folded=" + foldedCount
                + ", cse=" + cseHits + ", compileMs=" + compileMs + ", cacheHit=" + cacheHit + '}';
    }
}
