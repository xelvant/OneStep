package onestep.ai;

/** Search options for {@link Path} and {@link FlowField}. */
public final class PathOptions {
    private boolean allowDiagonal = true;
    private boolean allowVertical = true;
    private boolean smooth = true;
    private boolean partial = false;
    private int maxNodes = 200_000;
    private float heuristicWeight = 1f;
    private float maxCost = Float.MAX_VALUE;

    public static PathOptions defaults() { return new PathOptions(); }

    public PathOptions allowDiagonal(boolean v) { allowDiagonal = v; return this; }
    public PathOptions allowVertical(boolean v) { allowVertical = v; return this; }
    public PathOptions smooth(boolean v) { smooth = v; return this; }
    /** Return the best partial path when the goal cannot be reached. */
    public PathOptions partial(boolean v) { partial = v; return this; }
    public PathOptions maxNodes(int v) { maxNodes = Math.max(1, v); return this; }
    public PathOptions heuristicWeight(float v) { heuristicWeight = Math.max(0f, v); return this; }
    public PathOptions maxCost(float v) { maxCost = Math.max(0f, v); return this; }

    public boolean allowDiagonal() { return allowDiagonal; }
    public boolean allowVertical() { return allowVertical; }
    public boolean smooth() { return smooth; }
    public boolean partial() { return partial; }
    public int maxNodes() { return maxNodes; }
    public float heuristicWeight() { return heuristicWeight; }
    public float maxCost() { return maxCost; }

    public PathOptions copy() {
        PathOptions o = new PathOptions();
        o.allowDiagonal = allowDiagonal; o.allowVertical = allowVertical; o.smooth = smooth;
        o.partial = partial; o.maxNodes = maxNodes; o.heuristicWeight = heuristicWeight;
        o.maxCost = maxCost;
        return o;
    }
}
