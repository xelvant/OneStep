package onestep.gfx;

import onestep.assets.Texture;
import onestep.math.Color;
import onestep.math.Curve;
import onestep.math.Vec3;
import onestep.shader.Shader;

import java.util.Random;

/**
 * CPU particle system with fixed-capacity, allocation-free buffers. The public GPU flag is
 * accepted for compatibility; M4 always uses the CPU simulator and the shared HDR line batch.
 */
public final class Particles {
    public enum Shape { POINT, SPHERE, BOX, CIRCLE, CONE, EDGE }
    public enum Preset { FIRE, SMOKE, SPARKS, DUST, MAGIC, BLOOD, SPLASH, RAIN }
    public enum SortMode { NONE, BACK_TO_FRONT, FRONT_TO_BACK }

    private static final int MAX = 8192;

    private final String name;
    private final float[] px = new float[MAX], py = new float[MAX], pz = new float[MAX];
    private final float[] vx = new float[MAX], vy = new float[MAX], vz = new float[MAX];
    private final float[] life = new float[MAX], maxLife = new float[MAX], size = new float[MAX];
    private final float[] r = new float[MAX], g = new float[MAX], b = new float[MAX], a = new float[MAX];
    private final int[] index = new int[MAX];
    private final Random random;

    private final Vec3 position = new Vec3();
    private final Vec3 emitterSize = new Vec3(1f, 1f, 1f);
    private final Vec3 inherit = new Vec3();
    private Color[] gradient = {Color.WHITE};
    private Curve sizeCurve;
    private Texture sheet;
    private Shader shader;
    private Curve animation;
    private float rate = 20f, gravity = -2f, drag = 0.1f, animateFps = 12f;
    private float minLife = 0.5f, maxLifeS = 1.5f, minSpeed = 1f, maxSpeed = 2f;
    private float inheritVelocity = 1f, renderSize = 0.08f;
    private int maxCount = 2048, blend = Draw3D.BLEND_ALPHA, shapeSpin;
    private boolean playing, worldSpace = true, soft, collide, lightsEmission, gpu;
    private Shape shape = Shape.POINT;
    private SortMode sort = SortMode.NONE;
    private Entity attached;
    private float spawnAccumulator;
    private int count;

    private Particles(String name) { this.name = name; this.random = new Random(name.hashCode()); }

    public static Particles create(String name) { return new Particles(name); }
    public static Particles create() { return new Particles("particles"); }

    public static Particles preset(Preset preset) { return create(preset.name().toLowerCase()).applyPreset(preset); }

    public Particles emitter(Shape value) { shape = value == null ? Shape.POINT : value; return this; }
    public Particles emitter(Vec3 halfExtents) {
        if (halfExtents != null) emitterSize.set(halfExtents);
        shape = Shape.BOX;
        return this;
    }
    public Particles rate(float value) { rate = Math.max(0f, value); return this; }
    public Particles burst(int n) { burst(n, null); return this; }
    public Particles lifetime(float min, float max) {
        minLife = Math.max(0.01f, min);
        maxLifeS = Math.max(minLife, max);
        return this;
    }
    public Particles speed(float min, float max) {
        minSpeed = Math.max(0f, min);
        maxSpeed = Math.max(minSpeed, max);
        return this;
    }
    public Particles gravity(float value) { gravity = value; return this; }
    public Particles drag(float value) { drag = Math.max(0f, value); return this; }
    public Particles color(Color... colors) {
        if (colors != null && colors.length > 0) gradient = colors.clone();
        return this;
    }
    public Particles color(java.util.List<Color> colors) {
        if (colors != null && !colors.isEmpty()) gradient = colors.toArray(new Color[0]);
        return this;
    }
    public Particles size(Curve curve) { sizeCurve = curve; return this; }
    public Particles size(float value) { renderSize = Math.max(0.001f, value); return this; }
    public Particles texture(Texture value) { sheet = value; return this; }
    /**
     * M5 shader state. Particle draws still use the shared HDR line pipeline; this stores
     * the requested shader for callers but does not claim custom particle fragment execution.
     */
    public Particles setShader(Shader value) { shader = value; return this; }
    /** The shader passed to {@link #setShader(Shader)}, or null when none was set. */
    public Shader shader() { return shader; }
    public Particles animate(float fps) { animateFps = Math.max(0f, fps); return this; }
    public Particles blend(int mode) { blend = mode; return this; }
    public Particles collide(boolean value) { collide = value; return this; }
    public Particles lightsEmission(boolean value) { lightsEmission = value; return this; }
    public Particles inheritVelocity(float value) { inheritVelocity = value; return this; }
    public Particles worldSpace(boolean value) { worldSpace = value; return this; }
    public Particles softParticles(boolean value) { soft = value; return this; }
    public Particles sort(SortMode value) { sort = value == null ? SortMode.NONE : value; return this; }
    public Particles maxCount(int value) { maxCount = Math.max(1, Math.min(MAX, value)); return this; }
    public Particles gpu(boolean value) { gpu = value; return this; }
    public Particles position(Vec3 value) { if (value != null) position.set(value); return this; }
    public Particles attachTo(Entity value) { attached = value; return this; }
    public Particles play() { playing = true; return this; }
    public Particles stop() { playing = false; return this; }

    public Particles burst(int n, Vec3 pos) {
        Vec3 origin = pos == null ? position : pos;
        int spawn = Math.min(n, maxCount - count);
        for (int i = 0; i < spawn; i++) spawnOne(origin);
        return this;
    }

    public Particles applyPreset(Preset value) {
        if (value == null) return this;
        switch (value) {
            case FIRE -> emitter(Shape.CONE).color(Color.rgb(1f, 0.95f, 0.5f), Color.rgb(1f, 0.35f, 0.05f), Color.rgb(0.2f, 0.05f, 0.02f))
                    .lifetime(0.4f, 1.1f).speed(0.8f, 2.4f).gravity(1.4f).drag(0.6f).rate(45f).size(0.12f).blend(Draw3D.BLEND_ADD);
            case SMOKE -> emitter(Shape.CIRCLE).color(Color.rgba(0.4f, 0.4f, 0.45f, 0.5f), Color.rgba(0.15f, 0.15f, 0.17f, 0f))
                    .lifetime(1.5f, 3.5f).speed(0.3f, 0.9f).gravity(0.5f).drag(0.8f).rate(18f).size(0.28f);
            case SPARKS -> emitter(Shape.POINT).color(Color.rgb(1f, 0.85f, 0.25f), Color.rgb(1f, 0.2f, 0.02f))
                    .lifetime(0.15f, 0.6f).speed(3f, 8f).gravity(-6f).rate(30f).size(0.05f).blend(Draw3D.BLEND_ADD);
            case DUST -> emitter(Shape.BOX).color(Color.rgba(0.7f, 0.62f, 0.5f, 0.35f), Color.rgba(0.7f, 0.62f, 0.5f, 0f))
                    .lifetime(2f, 5f).speed(0.05f, 0.3f).gravity(-0.05f).rate(12f).size(0.1f);
            case MAGIC -> emitter(Shape.SPHERE).color(Color.rgb(0.35f, 0.8f, 1f), Color.rgb(0.8f, 0.3f, 1f))
                    .lifetime(0.6f, 1.8f).speed(0.5f, 2f).gravity(0f).rate(28f).size(0.09f).blend(Draw3D.BLEND_ADD);
            case BLOOD -> emitter(Shape.POINT).color(Color.rgb(0.65f, 0.02f, 0.03f), Color.rgb(0.3f, 0f, 0f))
                    .lifetime(0.3f, 0.9f).speed(1f, 4f).gravity(-8f).rate(20f).size(0.07f);
            case SPLASH -> emitter(Shape.CIRCLE).color(Color.rgba(0.6f, 0.85f, 1f, 0.9f), Color.rgba(0.3f, 0.55f, 0.8f, 0f))
                    .lifetime(0.4f, 1.2f).speed(1.5f, 4f).gravity(-9f).rate(25f).size(0.06f);
            case RAIN -> emitter(Shape.BOX).color(Color.rgba(0.65f, 0.78f, 1f, 0.75f))
                    .lifetime(0.6f, 1.4f).speed(8f, 14f).gravity(-20f).drag(0f).rate(90f).size(0.04f);
        }
        return this;
    }

    public void update(float dt) {
        if (attached != null) {
            Vec3 p = attached.position();
            inherit.set(p.x - position.x, p.y - position.y, p.z - position.z);
            position.set(p);
        } else inherit.set(0f, 0f, 0f);
        if (playing) {
            spawnAccumulator += rate * dt;
            int n = (int) spawnAccumulator;
            spawnAccumulator -= n;
            for (int i = 0; i < n && count < maxCount; i++) spawnOne(position);
        }
        float damp = Math.max(0f, 1f - drag * dt);
        int i = 0;
        while (i < count) {
            life[i] -= dt;
            if (life[i] <= 0f) { remove(i); continue; }
            vx[i] = (vx[i] + inherit.x * inheritVelocity / Math.max(dt, 1e-4f) * dt + (worldSpace ? 0f : inherit.x)) * damp;
            vy[i] = (vy[i] + gravity * dt + inherit.y * inheritVelocity) * damp;
            vz[i] = (vz[i] + inherit.z * inheritVelocity) * damp;
            px[i] += vx[i] * dt;
            py[i] += vy[i] * dt;
            pz[i] += vz[i] * dt;
            if (collide && py[i] < 0f) { py[i] = 0f; vy[i] = -vy[i] * 0.35f; vx[i] *= 0.7f; vz[i] *= 0.7f; }
            i++;
        }
        if (sort != SortMode.NONE) sort();
    }

    /** Queues particles into the shared HDR batch. Does not allocate. */
    public void draw(Color tint) {
        if (count == 0) return;
        onestep.internal.gfx3d.Draw3DQueue.FrameData frame = onestep.internal.gfx3d.Draw3DQueue.active();
        int previousBlend = frame.blend();
        boolean previousUnlit = frame.unlit();
        try {
            Draw3D.setBlend(blend);
            Draw3D.setUnlit(true);
            float tr = tint == null ? 1f : tint.r;
            float tg = tint == null ? 1f : tint.g;
            float tb = tint == null ? 1f : tint.b;
            float ta = tint == null ? 1f : tint.a;
            for (int n = 0; n < count; n++) {
                int i = index[n];
                float t = 1f - life[i] / Math.max(0.001f, maxLife[i]);
                float s = sizeCurve != null ? Math.max(0.005f, sizeCurve.sample(Math.min(0.9999f, t))) : renderSize;
                float f = Math.min(0.9999f, Math.max(0f, t)) * (gradient.length - 1);
                int gi = (int) f;
                float u = f - gi;
                Color a0 = gradient[gi];
                Color a1 = gradient.length == 1 ? a0 : gradient[gi + 1];
                float alpha = (a0.a + (a1.a - a0.a) * u) * ta * (gradient.length == 1 ? 1f - t : 1f);
                Draw3D.point(px[i], py[i], pz[i],
                        (a0.r + (a1.r - a0.r) * u) * tr,
                        (a0.g + (a1.g - a0.g) * u) * tg,
                        (a0.b + (a1.b - a0.b) * u) * tb,
                        alpha, s);
            }
        } finally {
            Draw3D.setUnlit(previousUnlit);
            Draw3D.setBlend(previousBlend);
        }
    }

    private float alphaAt(float t) {
        if (gradient.length == 1) return 1f - t;
        return 1f;
    }

    private Color sampleGradient(float t) {
        if (gradient.length == 1) return gradient[0];
        float f = Math.min(0.9999f, Math.max(0f, t)) * (gradient.length - 1);
        int i = (int) f;
        float u = f - i;
        Color a0 = gradient[i], a1 = gradient[i + 1];
        return Color.rgba(a0.r + (a1.r - a0.r) * u, a0.g + (a1.g - a0.g) * u,
                a0.b + (a1.b - a0.b) * u, a0.a + (a1.a - a0.a) * u);
    }

    private void sort() {
        for (int i = 0; i < count; i++) index[i] = i;
        for (int i = 1; i < count; i++) {
            int key = index[i];
            int j = i - 1;
            float dk = pz[key], dj = pz[index[j]];
            boolean before = sort == SortMode.BACK_TO_FRONT ? dk > dj : dk < dj;
            while (j >= 0 && before) {
                index[j + 1] = index[j];
                j--;
                if (j < 0) break;
                dk = pz[key]; dj = pz[index[j]];
                before = sort == SortMode.BACK_TO_FRONT ? dk > dj : dk < dj;
            }
            index[j + 1] = key;
        }
    }

    private void spawnOne(Vec3 origin) {
        int i = count++;
        px[i] = origin.x; py[i] = origin.y; pz[i] = origin.z;
        float a = random.nextFloat() * 6.2831853f;
        float rr = (float) Math.sqrt(random.nextFloat());
        switch (shape) {
            case SPHERE, CIRCLE -> {
                px[i] += (float) Math.cos(a) * rr * emitterSize.x;
                pz[i] += (float) Math.sin(a) * rr * emitterSize.z;
                if (shape == Shape.SPHERE) py[i] += (random.nextFloat() * 2f - 1f) * emitterSize.y;
            }
            case BOX, EDGE -> {
                px[i] += (random.nextFloat() * 2f - 1f) * emitterSize.x;
                py[i] += (random.nextFloat() * 2f - 1f) * emitterSize.y;
                pz[i] += (random.nextFloat() * 2f - 1f) * emitterSize.z;
            }
            case CONE -> {
                px[i] += (random.nextFloat() * 2f - 1f) * emitterSize.x * 0.25f;
                pz[i] += (random.nextFloat() * 2f - 1f) * emitterSize.z * 0.25f;
            }
            default -> { }
        }
        float speed = minSpeed + random.nextFloat() * (maxSpeed - minSpeed);
        float sy = shape == Shape.CONE ? 1f : (float) (random.nextFloat() * 2.0 - 1.0);
        vx[i] = (float) Math.cos(a) * speed;
        vy[i] = sy * speed;
        vz[i] = (float) Math.sin(a) * speed;
        maxLife[i] = minLife + random.nextFloat() * (maxLifeS - minLife);
        life[i] = maxLife[i];
        size[i] = renderSize;
        index[i] = i;
    }

    private void remove(int i) {
        int last = --count;
        if (i != last) {
            px[i] = px[last]; py[i] = py[last]; pz[i] = pz[last];
            vx[i] = vx[last]; vy[i] = vy[last]; vz[i] = vz[last];
            life[i] = life[last]; maxLife[i] = maxLife[last]; size[i] = size[last];
        }
        index[i] = i;
    }

    public String name() { return name; }
    public int count() { return count; }
    public boolean playing() { return playing; }
    public Shape shape() { return shape; }
    public Texture sheet() { return sheet; }
    public boolean gpu() { return gpu; }
    public boolean soft() { return soft; }
    public boolean lightsEmission() { return lightsEmission; }
    public Vec3 position() { return position; }
}
