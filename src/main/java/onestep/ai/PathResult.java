package onestep.ai;

import onestep.math.Vec3;
import onestep.world.World;

/** Immutable outcome of a path search. {@code points} are world-unit centre positions. */
public final class PathResult {
    public enum Status { OK, PARTIAL, NO_PATH, BUSY, FAILED }

    private final Status status;
    private final Vec3[] points;
    private final float cost;
    private final int expanded;
    private final long worldRevision;
    private final long searchMs;

    public PathResult(Status status, Vec3[] points, float cost, int expanded,
                      long worldRevision, long searchMs) {
        this.status = status == null ? Status.FAILED : status;
        this.points = points == null ? new Vec3[0] : points.clone();
        this.cost = cost;
        this.expanded = expanded;
        this.worldRevision = worldRevision;
        this.searchMs = searchMs;
    }

    public Status status() { return status; }
    public Vec3[] points() { return points.clone(); }
    public Vec3 point(int i) { return points[Math.max(0, Math.min(points.length - 1, i))]; }
    public int length() { return points.length; }
    public float cost() { return cost; }
    public int expanded() { return expanded; }
    public long worldRevision() { return worldRevision; }
    public long searchMs() { return searchMs; }
    public boolean done() { return status != Status.BUSY; }
    public boolean isDone() { return done(); }
    public boolean success() { return status == Status.OK || status == Status.PARTIAL; }
    public boolean complete() { return status == Status.OK; }
    /** True when the world changed since this result was produced. */
    public boolean needsRepath(World world) { return world != null && world.revision() != worldRevision; }

    @Override public String toString() {
        return "PathResult(" + status + ", points=" + points.length
                + ", cost=" + String.format("%.2f", cost) + ", expanded=" + expanded + ")";
    }
}
