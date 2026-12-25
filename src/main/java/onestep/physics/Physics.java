package onestep.physics;

import onestep.gfx.Debug;
import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Vec3;
import onestep.world.PlacedBlock;
import onestep.world.RayHit;
import onestep.world.SweepResult;
import onestep.world.World;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

/**
 * Fixed-step rigid body solver for the M3c milestone. The render thread only calls
 * {@link #step(float)}; world collision uses the voxel sweep, and broad-phase pairs come
 * from a reusable spatial hash. No Vulkan types appear in this API.
 */
public final class Physics {
    private static final Physics INSTANCE = new Physics();
    private static final float CELL = 4f;
    private static final int[] AXIS = {0, 1, 2};

    /** Result of {@link #raycast(Vec3, Vec3, float, int)}. */
    public static final class Hit {
        public boolean hit;
        public float distance;
        public final Vec3 point = new Vec3();
        public final Vec3 normal = new Vec3();
        public Body body;
        public PlacedBlock block = new PlacedBlock();
        public boolean hit() { return hit; }
    }

    /** Result of {@link #sweep(Aabb, Vec3, int)}. */
    public static final class SweepHit {
        public boolean hit;
        public float time = 1f;
        public final Vec3 normal = new Vec3();
        public final Vec3 point = new Vec3();
        public Body body;
        public boolean hit() { return hit; }
    }

    /** Named collision layers; defaults to every pair enabled. */
    public static final class LayerTable {
        private static final int MAX = 32;
        private final String[] names = new String[MAX];
        private final boolean[][] allow = new boolean[MAX][MAX];
        private int count;
        private boolean explicit;

        LayerTable() {
            names[0] = "default"; names[1] = "world"; names[2] = "player"; names[3] = "enemy";
            count = 4;
            for (int i = 0; i < MAX; i++) Arrays.fill(allow[i], true);
        }

        public int index(String name) {
            if (name == null) return 0;
            for (int i = 0; i < count; i++) if (name.equals(names[i])) return i;
            if (count >= MAX) return 0;
            names[count] = name;
            for (int i = 0; i < MAX; i++) allow[count][i] = allow[i][count] = !explicit;
            return count++;
        }

        /** Enables exactly the listed pairs on first use, then adds more pairs. */
        public LayerTable collide(String a, String b) {
            if (!explicit) {
                explicit = true;
                for (int i = 0; i < MAX; i++) Arrays.fill(allow[i], false);
                allow[0][0] = true;
            }
            int ia = index(a), ib = index(b);
            allow[ia][ib] = true;
            allow[ib][ia] = true;
            return this;
        }

        public int mask(String... names) {
            if (names == null || names.length == 0) return -1;
            int bits = 0;
            for (String n : names) bits |= 1 << index(n);
            return bits;
        }

        public boolean can(int a, int b) {
            if (a < 0 || b < 0 || a >= MAX || b >= MAX) return false;
            return allow[a][b];
        }

        public String name(int bit) { return bit >= 0 && bit < count ? names[bit] : "default"; }
        public String[] names() { return Arrays.copyOf(names, count); }
    }

    private static final class Bucket {
        final ArrayList<Body> bodies = new ArrayList<>();
        void clear() { bodies.clear(); }
    }

    private final Vec3 gravity = new Vec3(0f, -9.81f, 0f);
    private final List<Body> bodies = new ArrayList<>();
    private final List<Joint> joints = new ArrayList<>();
    private final LayerTable layers = new LayerTable();
    private final HashMap<Long, Bucket> buckets = new HashMap<>();
    private final ArrayList<Bucket> bucketPool = new ArrayList<>();
    private final Aabb scratchBox = new Aabb();
    private final Aabb otherBox = new Aabb();
    private final Vec3 motion = new Vec3();
    private final Vec3 normal = new Vec3();
    private final Vec3 contact = new Vec3();
    private final Vec3 rayDir = new Vec3();
    private final SweepResult worldSweep = new SweepResult();
    private final RayHit worldRay = new RayHit();
    private final Color debugColor = Color.rgb(0.2f, 0.9f, 0.5f);
    private long[] pairKeys = new long[512];
    private int pairCount;
    private float fixedDt = 1f / 60f;
    private double accumulator;
    private int maxSubSteps = 5;
    private int solverIterations = 4;
    private boolean collideWorld = true, debugDraw;

    private Physics() { }

    public static Physics instance() { return INSTANCE; }

    // ------------------------------------------------------------ global config

    public static Vec3 gravity() { return INSTANCE.gravity; }
    public static void gravity(Vec3 value) { if (value != null) INSTANCE.gravity.set(value); }
    public static void gravity(float x, float y, float z) { INSTANCE.gravity.set(x, y, z); }

    /** Sets the fixed timestep used by {@link #step(float)}. */
    public static void fixedStep(float dt) { INSTANCE.fixedDt = Math.max(1f / 240f, Math.min(0.25f, dt)); }
    public static float fixedStep() { return INSTANCE.fixedDt; }
    public static void maxSubSteps(int value) { INSTANCE.maxSubSteps = Math.max(1, value); }
    /** Number of sequential impulse passes per fixed step. Defaults to four. */
    public static void solverIterations(int value) { INSTANCE.solverIterations = Math.max(1, value); }

    public static void collideWorld(boolean value) { INSTANCE.collideWorld = value; }
    public static boolean collideWorld() { return INSTANCE.collideWorld; }
    public static void debugDraw(boolean value) { INSTANCE.debugDraw = value; }
    public static boolean debugDraw() { return INSTANCE.debugDraw; }

    public static LayerTable layers() { return INSTANCE.layers; }
    public static LayerTable layers(String... names) {
        for (String n : names) INSTANCE.layers.index(n);
        return INSTANCE.layers;
    }

    // ------------------------------------------------------------ body registry

    public static void add(Body body) { if (body != null && !INSTANCE.bodies.contains(body)) INSTANCE.bodies.add(body); }
    public static void remove(Body body) {
        if (body == null) return;
        body.markDestroyed();
        INSTANCE.bodies.remove(body);
    }
    public static void addJoint(Joint joint) {
        if (joint != null && !INSTANCE.joints.contains(joint)) INSTANCE.joints.add(joint);
    }
    public static void removeJoint(Joint joint) { if (joint != null) INSTANCE.joints.remove(joint); }

    public static void clear() {
        INSTANCE.bodies.clear();
        INSTANCE.joints.clear();
        INSTANCE.clearBuckets();
    }
    public static List<Body> bodies() { return INSTANCE.bodies; }
    public static int bodyCount() { return INSTANCE.bodies.size(); }
    public static List<Joint> joints() { return INSTANCE.joints; }

    // ------------------------------------------------------------ stepping

    /** Accumulates real time and runs whole fixed steps; never blocks on workers. */
    public static void step(float dt) {
        if (dt <= 0f) return;
        INSTANCE.accumulator += Math.min(0.25f, dt);
        int steps = 0;
        while (INSTANCE.accumulator >= INSTANCE.fixedDt && steps < INSTANCE.maxSubSteps) {
            INSTANCE.accumulator -= INSTANCE.fixedDt;
            INSTANCE.fixed();
            steps++;
        }
        if (INSTANCE.accumulator > INSTANCE.fixedDt * INSTANCE.maxSubSteps)
            INSTANCE.accumulator = INSTANCE.fixedDt * INSTANCE.maxSubSteps;
        syncSprites();
        if (INSTANCE.debugDraw) INSTANCE.draw();
    }

    /** Runs exactly one fixed substep; useful for deterministic headless tests. */
    public static void stepFixed(float dt) {
        if (dt <= 0f) return;
        fixedStep(dt);
        INSTANCE.fixed();
        syncSprites();
    }

    private void fixed() {
        for (int i = 0; i < bodies.size(); i++) {
            Body b = bodies.get(i);
            b.beginStepGrounding();
            b.beginTriggerStep();
        }
        for (int i = 0; i < joints.size(); i++) {
            Joint j = joints.get(i);
            if (!j.isDestroyed()) j.solve(fixedDt);
        }
        for (int i = 0; i < bodies.size(); i++) {
            Body b = bodies.get(i);
            b.integrate(fixedDt, gravity);
            moveBody(b);
        }
        applyPlatformCarry();
        buildBuckets();
        for (int iteration = 0; iteration < solverIterations; iteration++)
            resolvePairs(iteration == 0);
        for (int i = 0; i < bodies.size(); i++) {
            Body b = bodies.get(i);
            b.endStepGrounding();
            b.endTriggerStep();
            b.updateSleep(fixedDt);
        }
        clearBuckets();
        for (int i = joints.size() - 1; i >= 0; i--) if (joints.get(i).isDestroyed()) joints.remove(i);
        for (int i = bodies.size() - 1; i >= 0; i--) if (bodies.get(i).isDestroyed()) bodies.remove(i);
    }

    private void moveBody(Body body) {
        if (body.isStatic() || body.isSleeping()) return;
        Vec3 v = body.velocity();
        motion.set(v.x * fixedDt, v.y * fixedDt, v.z * fixedDt);
        float dx = motion.x, dy = motion.y, dz = motion.z;
        World world = collideWorld ? World.current() : null;
        boolean kinematicManual = body.isKinematic() && motion.lenSq() < 1e-10f;
        if (world != null && world.sweepAabb(body.bounds(), motion, worldSweep)) {
            dx = motion.x * worldSweep.time;
            dy = motion.y * worldSweep.time;
            dz = motion.z * worldSweep.time;
            if (worldSweep.normal.y > 0.5f) body.setGrounded(true, null);
            float vn = v.x * worldSweep.normal.x + v.y * worldSweep.normal.y + v.z * worldSweep.normal.z;
            if (vn < 0f) {
                float bounce = 1f + (body.isKinematic() ? 0f : body.restitution());
                v.x -= bounce * vn * worldSweep.normal.x;
                v.y -= bounce * vn * worldSweep.normal.y;
                v.z -= bounce * vn * worldSweep.normal.z;
            }
        }
        if (kinematicManual) {
            // A kinematic platform moved explicitly through position(...) keeps its delta.
            body.updateBounds();
            return;
        }
        body.position().x += dx; body.position().y += dy; body.position().z += dz;
        body.lastDelta().set(dx, dy, dz);
        body.updateBounds();
    }

    private void applyPlatformCarry() {
        for (int i = 0; i < bodies.size(); i++) {
            Body rider = bodies.get(i);
            if (!rider.isDynamic()) continue;
            Body platform = rider.platform();
            if (platform == null || platform == rider || !platform.isKinematic()) continue;
            Vec3 d = platform.lastDelta();
            if (d.lenSq() < 1e-10f) continue;
            rider.position().x += d.x;
            rider.position().y += d.y;
            rider.position().z += d.z;
            rider.updateBounds();
        }
        // Manually positioned kinematic platforms expose their delta only for this step.
        for (int i = 0; i < bodies.size(); i++) {
            Body b = bodies.get(i);
            if (b.isKinematic() && b.velocity().lenSq() < 1e-10f) b.lastDelta().set(0f, 0f, 0f);
        }
    }

    private void buildBuckets() {
        for (int i = 0; i < bodies.size(); i++) {
            Body b = bodies.get(i);
            Aabb box = b.bounds();
            int x0 = cell(box.minX), x1 = cell(box.maxX);
            int y0 = cell(box.minY), y1 = cell(box.maxY);
            int z0 = cell(box.minZ), z1 = cell(box.maxZ);
            for (int y = y0; y <= y1; y++)
                for (int z = z0; z <= z1; z++)
                    for (int x = x0; x <= x1; x++) {
                        long key = key(x, y, z);
                        Bucket bucket = buckets.get(key);
                        if (bucket == null) {
                            bucket = bucketPool.isEmpty() ? new Bucket() : bucketPool.remove(bucketPool.size() - 1);
                            buckets.put(key, bucket);
                        }
                        bucket.bodies.add(b);
                    }
        }
    }

    private void resolvePairs(boolean fireCallbacks) {
        Arrays.fill(pairKeys, 0L);
        pairCount = 0;
        for (Bucket bucket : buckets.values()) {
            ArrayList<Body> list = bucket.bodies;
            for (int i = 0; i < list.size(); i++) {
                Body a = list.get(i);
                if (a.isDestroyed()) continue;
                for (int j = i + 1; j < list.size(); j++) {
                    Body b = list.get(j);
                    if (b.isDestroyed()) continue;
                    if (!markPair(a.id(), b.id())) continue;
                    resolve(a, b, fireCallbacks);
                }
            }
        }
    }

    private void resolve(Body a, Body b, boolean fireCallbacks) {
        if (a.isStatic() && b.isStatic()) return;
        if (!layers.can(a.layer(), b.layer())) return;
        if (!a.canCollide(b.layer(), b.mask()) || !b.canCollide(a.layer(), a.mask())) return;
        Aabb ab = a.bounds(), bb = b.bounds();
        if (!ab.intersects(bb)) return;
        if (a.isTrigger() || b.isTrigger()) {
            if (fireCallbacks) {
                a.observeTrigger(b);
                b.observeTrigger(a);
            }
            return;
        }
        float ox = Math.min(ab.maxX, bb.maxX) - Math.max(ab.minX, bb.minX);
        float oy = Math.min(ab.maxY, bb.maxY) - Math.max(ab.minY, bb.minY);
        float oz = Math.min(ab.maxZ, bb.maxZ) - Math.max(ab.minZ, bb.minZ);
        if (ox <= 0f || oy <= 0f || oz <= 0f) return;
        float acx = (ab.minX + ab.maxX) * 0.5f, acy = (ab.minY + ab.maxY) * 0.5f, acz = (ab.minZ + ab.maxZ) * 0.5f;
        float bcx = (bb.minX + bb.maxX) * 0.5f, bcy = (bb.minY + bb.maxY) * 0.5f, bcz = (bb.minZ + bb.maxZ) * 0.5f;
        int axis = ox <= oy && ox <= oz ? 0 : (oy <= oz ? 1 : 2);
        float sign = axis == 0 ? (acx <= bcx ? 1f : -1f)
                : (axis == 1 ? (acy <= bcy ? 1f : -1f) : (acz <= bcz ? 1f : -1f));
        normal.set(axis == 0 ? sign : 0f, axis == 1 ? sign : 0f, axis == 2 ? sign : 0f);
        if (a.isOneWay() && normal.y < 0.5f) return;
        if (b.isOneWay() && normal.y < 0.5f) return;
        if (normal.y < -0.5f) a.setGrounded(true, b);
        else if (normal.y > 0.5f) b.setGrounded(true, a);

        float invA = a.invMass(), invB = b.invMass();
        float invSum = invA + invB;
        if (invSum <= 0f) return;
        Vec3 va = a.velocity(), vb = b.velocity();
        float rvx = vb.x - va.x, rvy = vb.y - va.y, rvz = vb.z - va.z;
        float vn = rvx * normal.x + rvy * normal.y + rvz * normal.z;
        float penetration = axis == 0 ? ox : (axis == 1 ? oy : oz);
        float correction = Math.max(penetration - 0.001f, 0f) * 0.8f / invSum;
        a.position().x -= normal.x * correction * invA;
        a.position().y -= normal.y * correction * invA;
        a.position().z -= normal.z * correction * invA;
        b.position().x += normal.x * correction * invB;
        b.position().y += normal.y * correction * invB;
        b.position().z += normal.z * correction * invB;
        a.updateBounds(); b.updateBounds();

        if (vn < 0f) {
            float e = Math.max(a.restitution(), b.restitution());
            float j = -(1f + e) * vn / invSum;
            apply(a, b, normal.x * j, normal.y * j, normal.z * j, invA, invB);
            float tx = rvx - normal.x * vn, ty = rvy - normal.y * vn, tz = rvz - normal.z * vn;
            float tl = (float) Math.sqrt(tx * tx + ty * ty + tz * tz);
            if (tl > 1e-6f) {
                tx /= tl; ty /= tl; tz /= tl;
                float jt = -(rvx * tx + rvy * ty + rvz * tz) / invSum;
                float mu = (float) Math.sqrt(a.friction() * b.friction());
                jt = Math.max(-j * mu, Math.min(j * mu, jt));
                apply(a, b, tx * jt, ty * jt, tz * jt, invA, invB);
            }
        }
        contact.set((Math.max(ab.minX, bb.minX) + Math.min(ab.maxX, bb.maxX)) * 0.5f,
                (Math.max(ab.minY, bb.minY) + Math.min(ab.maxY, bb.maxY)) * 0.5f,
                (Math.max(ab.minZ, bb.minZ) + Math.min(ab.maxZ, bb.maxZ)) * 0.5f);
        if (fireCallbacks) {
            a.fireCollision(b, normal);
            b.fireCollision(a, normal);
        }
    }

    private static void apply(Body a, Body b, float ix, float iy, float iz, float invA, float invB) {
        a.velocity().x -= ix * invA; a.velocity().y -= iy * invA; a.velocity().z -= iz * invA;
        b.velocity().x += ix * invB; b.velocity().y += iy * invB; b.velocity().z += iz * invB;
        a.wake(); b.wake();
    }

    /** Adds an unordered body pair to the reused stamp set; false means it was already present. */
    private boolean markPair(int aId, int bId) {
        if (aId == bId) return false;
        if ((pairCount + 1) * 2 >= pairKeys.length) growPairKeys();
        long key = ((long) Math.min(aId, bId) << 32) | (Integer.toUnsignedLong(Math.max(aId, bId)));
        int mask = pairKeys.length - 1;
        int slot = (int) mix64(key) & mask;
        while (pairKeys[slot] != 0L) {
            if (pairKeys[slot] == key) return false;
            slot = (slot + 1) & mask;
        }
        pairKeys[slot] = key;
        pairCount++;
        return true;
    }

    private void growPairKeys() {
        long[] old = pairKeys;
        pairKeys = new long[old.length * 2];
        int mask = pairKeys.length - 1;
        for (long key : old) {
            if (key == 0L) continue;
            int slot = (int) mix64(key) & mask;
            while (pairKeys[slot] != 0L) slot = (slot + 1) & mask;
            pairKeys[slot] = key;
        }
    }

    private static long mix64(long value) {
        value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
        value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
        return value ^ (value >>> 31);
    }

    private void clearBuckets() {
        for (Bucket bucket : buckets.values()) { bucket.clear(); bucketPool.add(bucket); }
        buckets.clear();
    }

    // ------------------------------------------------------------ queries

    public static Hit raycast(Vec3 origin, Vec3 direction, float maxDist) {
        return raycast(origin, direction, maxDist, -1);
    }

    public static Hit raycast(Vec3 origin, Vec3 direction, float maxDist, int mask) {
        Hit hit = new Hit();
        if (origin == null || direction == null || maxDist <= 0f) return hit;
        Vec3 dir = new Vec3(direction);
        float len = dir.len();
        if (len < 1e-6f) return hit;
        dir.set(dir.x / len, dir.y / len, dir.z / len);
        Vec3 hitNormal = new Vec3();
        hit.distance = maxDist;
        for (int i = 0; i < INSTANCE.bodies.size(); i++) {
            Body b = INSTANCE.bodies.get(i);
            if ((mask & (1 << b.layer())) == 0) continue;
            float t = rayBox(b.bounds(), origin, dir, hit.distance, hitNormal);
            if (t >= 0f && t < hit.distance) {
                hit.hit = true; hit.distance = t; hit.body = b; hit.block = null;
                hit.point.set(origin.x + dir.x * t, origin.y + dir.y * t, origin.z + dir.z * t);
                hit.normal.set(hitNormal);
            }
        }
        World world = World.current();
        if (world != null && world.raycast(origin, dir, hit.distance, INSTANCE.worldRay)) {
            float t = INSTANCE.worldRay.distance;
            if (t < hit.distance) {
                hit.hit = true; hit.distance = t; hit.body = null; hit.block.copyFrom(INSTANCE.worldRay.block);
                hit.point.set(INSTANCE.worldRay.point);
                hit.normal.set(INSTANCE.worldRay.normal);
            }
        }
        return hit;
    }

    private static float rayBox(Aabb box, Vec3 o, Vec3 d, float maxDist, Vec3 outNormal) {
        float tmin = 0f, tmax = maxDist;
        int axis = -1;
        float sign = 1f;
        for (int i = 0; i < 3; i++) {
            float origin = i == 0 ? o.x : (i == 1 ? o.y : o.z);
            float dir = i == 0 ? d.x : (i == 1 ? d.y : d.z);
            float mn = i == 0 ? box.minX : (i == 1 ? box.minY : box.minZ);
            float mx = i == 0 ? box.maxX : (i == 1 ? box.maxY : box.maxZ);
            if (Math.abs(dir) < 1e-8f) {
                if (origin < mn || origin > mx) return -1f;
                continue;
            }
            float inv = 1f / dir;
            float t0 = (mn - origin) * inv;
            float t1 = (mx - origin) * inv;
            float s = -1f;
            if (t0 > t1) { float tmp = t0; t0 = t1; t1 = tmp; s = 1f; }
            if (t0 > tmin) { tmin = t0; axis = i; sign = s; }
            if (t1 < tmax) tmax = t1;
            if (tmin > tmax) return -1f;
        }
        outNormal.set(axis == 0 ? sign : 0f, axis == 1 ? sign : 0f, axis == 2 ? sign : 0f);
        return tmin;
    }

    public static List<Body> overlapBox(Aabb box, int mask) {
        List<Body> out = new ArrayList<>();
        for (int i = 0; i < INSTANCE.bodies.size(); i++) {
            Body b = INSTANCE.bodies.get(i);
            if ((mask & (1 << b.layer())) != 0 && b.bounds().intersects(box)) out.add(b);
        }
        return out;
    }

    public static List<Body> overlapBox(Vec3 center, Vec3 size, int mask) {
        return overlapBox(Aabb.fromCenterSize(center, size), mask);
    }

    public static List<Body> overlapSphere(Vec3 center, float radius, int mask) {
        List<Body> out = new ArrayList<>();
        float r2 = radius * radius;
        for (int i = 0; i < INSTANCE.bodies.size(); i++) {
            Body b = INSTANCE.bodies.get(i);
            if ((mask & (1 << b.layer())) == 0) continue;
            Vec3 p = b.bounds().closestPoint(center);
            float dx = p.x - center.x, dy = p.y - center.y, dz = p.z - center.z;
            if (dx * dx + dy * dy + dz * dz <= r2) out.add(b);
        }
        return out;
    }

    /** Sweeps a box through bodies using slab tests against expanded target boxes. */
    public static SweepHit sweep(Aabb box, Vec3 motion, int mask) {
        SweepHit hit = new SweepHit();
        if (box == null || motion == null) return hit;
        hit.time = 1f;
        for (int i = 0; i < INSTANCE.bodies.size(); i++) {
            Body b = INSTANCE.bodies.get(i);
            if ((mask & (1 << b.layer())) == 0) continue;
            INSTANCE.otherBox.set(b.bounds().minX - box.maxX + box.minX,
                    b.bounds().minY - box.maxY + box.minY,
                    b.bounds().minZ - box.maxZ + box.minZ,
                    b.bounds().maxX - box.minX + box.maxX,
                    b.bounds().maxY - box.minY + box.maxY,
                    b.bounds().maxZ - box.minZ + box.maxZ);
            float t = rayBox(INSTANCE.otherBox, box.center(), motion, 1f, INSTANCE.normal);
            if (t >= 0f && t < hit.time) {
                hit.hit = true; hit.time = t; hit.body = b;
                hit.normal.set(INSTANCE.normal);
                hit.point.set(box.center().x + motion.x * t,
                        box.center().y + motion.y * t,
                        box.center().z + motion.z * t);
            }
        }
        return hit;
    }

    /** Copies the motion delta of the closest support body under a character's feet. */
    public static boolean platformDeltaFor(Aabb feet, Vec3 out) {
        if (out == null) return false;
        out.set(0f, 0f, 0f);
        boolean found = false;
        for (int i = 0; i < INSTANCE.bodies.size(); i++) {
            Body b = INSTANCE.bodies.get(i);
            if (b.isStatic() || b.isSleeping()) continue;
            Aabb box = b.bounds();
            if (box.maxX <= feet.minX || box.minX >= feet.maxX
                    || box.maxZ <= feet.minZ || box.minZ >= feet.maxZ) continue;
            float top = box.maxY;
            if (Math.abs(top - feet.minY) > 0.15f) continue;
            Vec3 d = b.lastDelta();
            if (d.lenSq() < 1e-10f) continue;
            out.set(d); found = true;
        }
        return found;
    }

    /** Explicit body→sprite synchronization for the current frame. */
    public static void syncSprites() {
        for (int i = 0; i < INSTANCE.bodies.size(); i++) {
            Body b = INSTANCE.bodies.get(i);
            if (b.sprite() == null) continue;
            Vec3 p = b.position();
            b.sprite().position(p.x, p.y, p.z);
        }
    }

    public static void debugDraw(boolean enabled, Aabb box) { if (enabled) Debug.box(box, INSTANCE.debugColor); }

    private void draw() {
        if (!Debug.category("physics").enabled()) return;
        for (int i = 0; i < bodies.size(); i++) {
            Body b = bodies.get(i);
            Aabb box = b.bounds();
            Debug.box(box, b.isTrigger() ? Color.rgb(1f, 0.75f, 0.2f) : debugColor);
            Debug.point(b.position(), 0.08f, Color.WHITE);
        }
        for (int i = 0; i < joints.size(); i++) {
            Joint j = joints.get(i);
            if (!j.isDestroyed()) Debug.line(j.bodyA().position(), j.bodyB().position(), Color.rgb(0.4f, 0.8f, 1f));
        }
    }

    // ------------------------------------------------------------ joints

    public static Joint createJoint(Body a, Body b, JointType type) { return Joint.create(a, b, type); }
    public static Joint createJoint(Body a, Body b, Joint.Type type) { return Joint.create(a, b, type); }
    public static void destroyJoint(Joint joint) { if (joint != null) joint.destroy(); }

    private static int cell(float v) { return Math.floorDiv((int) Math.floor(v), (int) CELL); }
    private static long key(int x, int y, int z) {
        return (((long) x & 0x1FFFFFL) << 42) | (((long) y & 0x1FFFFFL) << 21) | ((long) z & 0x1FFFFFL);
    }
}
