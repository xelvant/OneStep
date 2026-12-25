package game.ecs;

/** Small mutable 3D float vector, dependency-free so it can be used anywhere in the game layer. */
public final class Vec3f {
    public float x, y, z;

    public Vec3f() {
        this(0f, 0f, 0f);
    }

    public Vec3f(float x, float y, float z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public Vec3f(Vec3f o) {
        this(o.x, o.y, o.z);
    }

    public Vec3f set(float x, float y, float z) {
        this.x = x;
        this.y = y;
        this.z = z;
        return this;
    }

    public Vec3f set(Vec3f o) {
        return set(o.x, o.y, o.z);
    }

    public Vec3f copy() {
        return new Vec3f(this);
    }

    public Vec3f add(Vec3f o) {
        x += o.x;
        y += o.y;
        z += o.z;
        return this;
    }

    public Vec3f sub(Vec3f o) {
        x -= o.x;
        y -= o.y;
        z -= o.z;
        return this;
    }

    public Vec3f scale(float s) {
        x *= s;
        y *= s;
        z *= s;
        return this;
    }

    public float lengthSq() {
        return x * x + y * y + z * z;
    }

    public float length() {
        return (float) Math.sqrt(lengthSq());
    }

    public Vec3f normalize() {
        float len = length();
        if (len > 1e-8f) scale(1f / len);
        return this;
    }

    public float distanceSq(Vec3f o) {
        float dx = x - o.x, dy = y - o.y, dz = z - o.z;
        return dx * dx + dy * dy + dz * dz;
    }

    @Override
    public String toString() {
        return "(" + x + ", " + y + ", " + z + ")";
    }
}
