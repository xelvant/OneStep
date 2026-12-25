package onestep.ai;

/** Baking options for {@link NavGrid}. All distances are world units (1 unit = 64 voxels). */
public final class NavOptions {
    private float agentRadius = 0.35f;
    private float agentHeight = 1.6f;
    private float stepHeight = 0.55f;
    private float maxSlope = 50f;
    private boolean allowDiagonal = true;
    private boolean allowVertical = true;
    private boolean avoidLiquids = true;

    public static NavOptions defaults() { return new NavOptions(); }

    public NavOptions agentRadius(float v) { agentRadius = Math.max(0f, v); return this; }
    public NavOptions agentHeight(float v) { agentHeight = Math.max(0.01f, v); return this; }
    public NavOptions stepHeight(float v) { stepHeight = Math.max(0f, v); return this; }
    public NavOptions maxSlope(float degrees) { maxSlope = Math.max(0f, Math.min(89f, degrees)); return this; }
    public NavOptions allowDiagonal(boolean v) { allowDiagonal = v; return this; }
    public NavOptions allowVertical(boolean v) { allowVertical = v; return this; }
    public NavOptions avoidLiquids(boolean v) { avoidLiquids = v; return this; }

    public float agentRadius() { return agentRadius; }
    public float agentHeight() { return agentHeight; }
    public float stepHeight() { return stepHeight; }
    public float maxSlope() { return maxSlope; }
    public boolean allowDiagonal() { return allowDiagonal; }
    public boolean allowVertical() { return allowVertical; }
    public boolean avoidLiquids() { return avoidLiquids; }

    public NavOptions copy() {
        NavOptions o = new NavOptions();
        o.agentRadius = agentRadius; o.agentHeight = agentHeight; o.stepHeight = stepHeight;
        o.maxSlope = maxSlope; o.allowDiagonal = allowDiagonal; o.allowVertical = allowVertical;
        o.avoidLiquids = avoidLiquids;
        return o;
    }
}
