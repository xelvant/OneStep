import onestep.assets.Assets;
import onestep.assets.Texture;
import onestep.assets.TextureRegion;
import onestep.audio.Music;
import onestep.core.Config;
import onestep.core.Game;
import onestep.core.Input;
import onestep.core.Time;
import onestep.gfx2d.Canvas;
import onestep.gfx2d.RenderTexture;
import onestep.internal.gpu.FrameGpu;
import onestep.math.Color;
import onestep.shader.Node;
import onestep.shader.Shader;
import onestep.shader.ShaderBuilder;

import java.awt.*;

Texture tileset = Assets.texture("tileset/Tileset.png");
Texture foreground = Assets.texture("tileset/background_2.png");
Texture midground = Assets.texture("tileset/background_1.png");
Texture background = Assets.texture("tileset/background_0.png");
Texture spriteSet = Assets.texture("tileset/SPRITE_SHEET.png");
TextureRegion[][] textures = new TextureRegion[10][6];

TextureRegion[] idle = loadFrames(0, 6);
TextureRegion[] run = loadFrames(1, 8);
TextureRegion[] stop = loadFrames(2, 4);

static final float SPEED = 90f;          // logical pixels per second
static final float SKID_AFTER = 0.6f;    // run this long to get the stopping animation
        static final float IDLE_FPS = 8f, RUN_FPS = 12f, STOP_FPS = 10f;

enum State { IDLE, RUN, STOP }
State state = State.IDLE;
float stateTime = 0f;
float cameraX = 0f;
boolean facingLeft = false;

void main() {
    Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
    Game game = Game.create(Config.defaults()
            .title("An Era for Azazel")
            .titleBarColor(Color.rgb(0.3f, 0.3f, 0.3f))
            .size(screen.width, screen.height-1)
            .logicalSize(640, 360)
            .icon("icon.png")
            .decorated(false)
            .cursorVisible(true));

    int tileSize = tileset.width() / textures.length;
    for (int x = 0; x < textures.length; x++) {
        for (int y = 0; y < textures[0].length; y++) {
            textures[x][y] = tileset.region(x * tileSize, y * tileSize, tileSize, tileSize);
        }
    }

    // Offscreen scene texture: the water shader samples this to reflect blocks above the waterline.
    // (Scaling is handled by logicalSize; this RT is only for the reflection source.)
    RenderTexture[] scene = { null };
    Shader water = buildWaterShader();
    water.setParam("waterY", (360 / 2f + 64f) / 360f); // water from mid+64 downward
    water.setParam("melt", 1.0f);

    boolean[] startup = {false};

    Music music = Assets.music("audio/Revolving-Door.mp3").loop(true).tempo(60);

    game.loop((frame, dt) -> {
        if (!startup[0]) {
            music.play();
        }
        if (scene[0] == null && FrameGpu.isInitialized()) scene[0] = RenderTexture.create(640, 360);
        update((float) dt);
        Canvas c = frame.canvas().reset();
        if (scene[0] == null || !scene[0].ready()) {
            drawScene(c);
            return;
        }

        drawScene(scene[0].canvas().reset());

        water.setParam("time", Time.elapsed());
        water.setParam("camX", Math.round(cameraX) / 640f / 0.08f);
        c.setShader(water);
        c.drawRenderTexture(scene[0], 0, 0);
        c.setShader(null);
    });
    game.run();
}

TextureRegion[] loadFrames(int row, int columns) {
    TextureRegion[] frames = new TextureRegion[columns];
    for (int i = 0; i < columns; i++) {
        TextureRegion tex = spriteSet.region(i*32, row*32, 32, 32);
        frames[i] = tex;
    }
    return frames;
}

void update(float dt) {
    int dir = 0;
    if (Input.isKeyDown(Input.Key.A)) dir--;
    if (Input.isKeyDown(Input.Key.D)) dir++;
    stateTime += dt;

    if (dir != 0) {
        if (state != State.RUN) setState(State.RUN);
        facingLeft = dir < 0;
        cameraX += dir * SPEED * dt;
    } else if (state == State.RUN) {
        setState(stateTime >= SKID_AFTER ? State.STOP : State.IDLE);
    } else if (state == State.STOP) {
        float duration = stop.length / STOP_FPS;
        float slow = Math.max(0f, 1f - stateTime / duration);
        cameraX += (facingLeft ? -1 : 1) * SPEED * 0.5f * slow * dt;
        if (stateTime >= duration) setState(State.IDLE);
    }
}

void setState(State next) {
    state = next;
    stateTime = 0f;
}

void drawScene(Canvas c) {
    int cam = Math.round(cameraX); // whole pixels, no shimmering
    float groundY = c.height() / 2f + 32;

    // back to front: smaller factor = further away = slower
    drawLooping(c, background, cam, 0.2f, groundY - background.height() - 32);
    drawLooping(c, midground, cam, 0.4f, groundY - midground.height() - 12);
    drawLooping(c, foreground, cam, 0.7f, groundY - foreground.height());

    for (int x = -Math.floorMod(cam, 32); x < c.width(); x += 32) {
        c.drawImage(textures[1][0], x, groundY);
    }

    drawPlayer(c, groundY);
}

void drawLooping(Canvas c, Texture tex, int cam, float factor, float y) {
    int width = tex.width();
    for (int x = -Math.floorMod((int) Math.floor(cam * factor), width); x < c.width(); x += width) {
        c.drawImage(tex, x, y);
    }
}

void drawPlayer(Canvas c, float groundY) {
    TextureRegion frame = switch (state) {
        case IDLE -> idle[(int) (stateTime * IDLE_FPS) % idle.length];
        case RUN -> run[(int) (stateTime * RUN_FPS) % run.length];
        case STOP -> stop[Math.min((int) (stateTime * STOP_FPS), stop.length - 1)];
    };
    // the body sits left of centre in its 32x32 cell, so shift when mirrored
    float x = c.width() / 2f - (facingLeft ? 18 : 14);
    float y = groundY - 27; // feet are 27px down the cell
    c.drawImageFlipped(frame, x, y, facingLeft, false);
}

/**
 * Water/ice reflection shader applied to the scene texture.
 * Samples the scene (which contains the blocks) so the area below waterY mirrors
 * the blocks above it. Uses vUV so it works at any logical/window resolution.
 */
Shader buildWaterShader() {
    ShaderBuilder sb = ShaderBuilder.sprite("water_reflection");
    var waterY = sb.paramFloat("waterY", 0.75f); // 0 = top of screen
    var melt = sb.paramFloat("melt", 1.0f);      // 0 = ice, 1 = water
    var time = sb.paramFloat("time", 0f);        // seconds
    var camX = sb.paramFloat("camX", 0f);        // cameraPixelX / 640.0 / 0.08

    // rawGlsl key is taken from the first "name(" in the snippet, so the function we call
    // must appear first; the sampler uniform follows (both are emitted as-is).
    sb.rawGlsl("""
            vec4 waterEffect(vec2 uv, float waterY, float melt, float time, float camX);
            layout(set = 0, binding = 0) uniform sampler2D sceneTex;
            float wrand(vec2 p){ return fract(sin(dot(p, vec2(127.1,311.7))) * 43758.5453123); }
            float wnoise(vec2 p){
                vec2 i=floor(p), f=fract(p);
                float a=wrand(i), b=wrand(i+vec2(1.0,0.0)), c=wrand(i+vec2(0.0,1.0)), d=wrand(i+vec2(1.0,1.0));
                vec2 u=f*f*(3.0-2.0*f);
                return mix(a,b,u.x)+(c-a)*u.y*(1.0-u.x)+(d-b)*u.x*u.y;
            }
            vec2 wnoise2(vec2 p){ return vec2(wnoise(p), wnoise(p+vec2(17.3,9.2))); }
            vec4 waterEffect(vec2 rawUv, float waterY, float melt, float time, float camX) {
                // snap to logical pixels so everything moves in whole-pixel steps
                const vec2 SIZE = vec2(640.0, 360.0);
                vec2 uv = (floor(rawUv * SIZE) + 0.5) / SIZE;
                vec3 scene = texture(sceneTex, uv).rgb;
                if (uv.y < waterY) return vec4(scene, 1.0);

                // fake perspective
                float d = max(uv.y - waterY, 0.0);   // 0 at the shore
                float z = 1.0 / (d + 0.08);             // depth
                vec2 world = vec2((uv.x - 0.5) * z + camX, z);

                // screen position that scrolls with the ground
                vec2 ground = uv + vec2(camX * 0.08, 0.0);

                // patchy thaw
                float n = wnoise(ground * vec2(3.0, 8.0));
                float m = smoothstep(n - 0.1, n + 0.1, melt * 1.2 - 0.1);

                // static grain for ice, moving ripples for water
                vec2 frost  = (wnoise2(ground * vec2(320.0, 180.0)) - 0.5) * 0.015;
                vec2 ripple = (wnoise2(world * vec2(12.8, 20.0) + time * vec2(2.5, 5.0)) - 0.5)
                               * mix(0.004, 0.02, smoothstep(0.0, 0.25, d));

                // rolling waves, horizontal and vertical
                float strength = smoothstep(0.0, 0.3, d) * m;
                vec2 offset = mix(frost, ripple, m);
                offset.x += sin(z * 10.0 + time * 2.0 + sin(world.x * 1.5) * 1.5)
                            * 3.0 * strength / SIZE.x;
                offset.y += sin(z * 7.0 + time * 1.3 + world.x * 2.0)
                            * 1.5 * strength / SIZE.y;

                // mirrored reflection, distortion rounded to whole pixels
                vec2 r = vec2(uv.x, 2.0 * waterY - uv.y) + round(offset * SIZE) / SIZE;
                r.y = min(r.y, waterY - 0.5 / SIZE.y);

                vec3 refl = texture(sceneTex, clamp(r, vec2(0.0), vec2(1.0))).rgb;
                vec3 tint = mix(vec3(0.75, 0.85, 0.95), vec3(0.25, 0.4, 0.5), m);
                vec3 col = mix(refl, tint, mix(0.6, 0.25, m));

                // foam streaks, only on water
                float s = wnoise(world * vec2(18.0, 28.0) + vec2(time * 2.5, 0.0));
                float foam = step(0.85, s) * smoothstep(0.02, 0.08, d) * m;
                col = mix(col, vec3(0.9, 0.85, 1.0), foam * 0.6);

                return vec4(col, 1.0);
            }
            """);

    Node color = sb.rawCall("waterEffect", Node.Type.VEC4, sb.uv(), waterY, melt, time, camX);
    sb.output().color(color);
    sb.blend(onestep.shader.Blend.ALPHA);
    return sb.build();
}