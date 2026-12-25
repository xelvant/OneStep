# OneStep Game Library: API Specification

A Java API on top of the existing Vulkan engine. Strictly a Java library: no scripting layer, no raw Vulkan or GLSL in game code unless the developer asks for it.
This document is the contract. Signatures are the target API; the implementer may adjust parameter types, but names and semantics should stay.

---

## 0. Conventions (read first)

### 0.1 Coordinates and units
- **Game space is Y-up, right-handed, Minecraft-style:** +X east, +Y up, +Z south (so -Z is north). `Coords` converts to and from whatever the engine uses internally; game code never sees engine space.
- **1 world unit = 1 block = 64 voxels per axis.** The placement grid is the voxel grid: `World.VOXELS_PER_UNIT = 64`.
  - A 1x1x1 block is 64x64x64 voxels. A slab (1x0.5x1) is 64x32x64 voxels.
  - Positions come in two flavours: **unit coordinates** (float, world units) and **voxel coordinates** (int, 1/64 unit). Methods that take ints are voxel-grid methods unless the name says `Block`/`Unit`.
- Angles are radians unless the method name ends in `Deg`.
- Screen space: origin top-left, +Y down, pixels. `Canvas` uses screen space.

### 0.2 Style
- Static factories: `X.create(...)`, `X.load(path)`. No public constructors for GPU-backed objects.
- Builders are fluent: every setter returns `this`. Getters have no `get` prefix (`tex.width()`).
- GPU-backed objects implement `AutoCloseable`; `Resources.scope()` frees everything created inside it. A leak detector warns at shutdown.
- All handles are cheap value objects (`TextureHandle`, `MeshHandle`...). Real data lives in engine-side pools.
- Errors: programmer errors throw `GameException` with a useful message. Asset errors return a visible placeholder (pink checker texture, beep sound) and log a warning, so a missing file never crashes the game.

### 0.3 Threading
- The render thread owns Vulkan. Asset decoding, chunk meshing, audio streaming and world saving run on worker threads.
- `Game.runOnRenderThread(Runnable)` and `Game.runAsync(Supplier<T>)` returning `Future<T>`.
- Game code is called from the main loop thread only; the API is not thread-safe unless a method says so.

### 0.4 Frame model
```java
Game game = Game.create(Config.defaults().title("One Step At A Time").size(1920, 1080));
game.fixedUpdate(60, (dt) -> { /* physics, gameplay */ });
game.loop((frame, dt) -> {
    frame.world();      // voxel world
    frame.scene();      // entities, sprites, models
    frame.canvas();     // 2D overlay
    frame.camera();
});
```

---

## 1. Core, window, input, time

```java
// Game / Config / Window
Game.create(Config)                     Game.run() / Game.quit()
Game.loop(FrameCallback)                Game.fixedUpdate(hz, FixedCallback)
Game.runOnRenderThread(Runnable)        Game.runAsync(Supplier<T>)  // Future<T>
Game.onResize(cb)  Game.onFocus(cb)  Game.onClose(cb)
Config.defaults().title(s).size(w,h).fullscreen(b).vsync(b).msaa(n).renderScale(f)
        // vsync(true) = FIFO (monitor refresh cap); vsync(false) = IMMEDIATE when available
        // Game.vsync(bool) / Game.presentMode() / Window.refreshRate() expose the live state
        // Runtime toggling rebuilds the swapchain on the next frame
       .targetFps(n).backend(Backend.VULKAN).validation(b).assetRoot(path)
Window.size() / Window.framebufferSize() / Window.dpiScale()
Window.setTitle(s) / setIcon(Texture) / setFullscreen(b) / toggleFullscreen()
Window.setBorderless(b) / setResizable(b) / setCursor(Cursor) / setCursorMode(NORMAL|HIDDEN|LOCKED)
Window.monitors() / Window.moveToMonitor(i) / Window.setVideoMode(mode)
Window.clipboardText() / Window.setClipboardText(s)

// Time
Time.delta() / Time.unscaledDelta() / Time.elapsed() / Time.frame() / Time.fps() / Time.fpsAvg()
Time.scale(f) / Time.setScale(f) / Time.pause() / Time.resume()
Time.fixedStep() / Time.alpha()          // interpolation factor between fixed steps
Time.slowMotion(scale, durationSeconds)  // hit-stop and slow-mo helper
Stopwatch.start() / elapsedMs() / lap()  // CPU profiling helper

// Keyboard / mouse / gamepad
Input.isKeyDown(Key) / wasKeyPressed(Key) / wasKeyReleased(Key) / heldTime(Key)
Input.typedChars() / Input.textInput(on)           // text entry mode
Input.mouseX() / mouseY() / mouseDX() / mouseDY() / scroll() / scrollX()
Input.cursorVisible(on) / cursorLocked(on)   // hidden vs pointer-locked mouse look
Input.isMouseDown(Button) / wasMousePressed(Button) / wasMouseReleased(Button)
Input.mouseWorldRay() / mouseWorldPoint(planeY) / mouseBlock()  // pick helpers
Input.gamepads() / pad.axis(Axis) / pad.isDown(Btn) / pad.rumble(strength, ms) / pad.deadzone(f)
Input.touch ... (not required)

// Action mapping (rebindable)
Input.action("jump").bind(Key.SPACE).bind(Btn.A)
Input.action("move").bindAxis2D(Key.W, Key.S, Key.A, Key.D).bindStick(Stick.LEFT)
Input.down("jump") / pressed("jump") / released("jump") / value("move")  // float or Vec2
Input.saveBindings(path) / Input.loadBindings(path) / Input.rebind("jump", listener)
Input.buffer("jump", 0.12f)             // input buffering for platformers
Input.coyote(...)                       // see Gameplay helpers
```

---

## 2. Math

```java
Vec2 / Vec3 / Vec4 / Vec2i / Vec3i      // add, sub, mul, div, dot, cross, len, lenSq, norm, lerp, rotate, abs, min, max,
                                        // floor, ceil, round, distance, angleTo, project, reflect, withX/Y/Z
Mat3 / Mat4 / Quat                      // translate, rotate, scale, perspective, ortho, lookAt, invert, transpose, mul,
                                        // Quat.fromEuler/fromAxis/slerp/lookRotation/toEuler
Transform { position, rotation, scale; matrix(); forward(); right(); up(); lookAt(v); parent }
Color.rgb(r,g,b) / rgba / hex("#rrggbb") / hsv(h,s,v) / lerp / mul / withAlpha / toLinear / toSrgb / premultiply
Color.WHITE / BLACK / RED ... / Palette.load(path) / Palette.sample(t)
Rect / Rectf / AABB / OBB / Sphere / Capsule / Ray / Plane / Frustum / Triangle / Segment
Aabb.intersects / contains / expand / merge / closestPoint / sweep(movement, other) / overlap(other)
Ray.hitAabb / hitSphere / hitPlane / hitTriangle / at(t)
Mathf.lerp / inverseLerp / remap / clamp / saturate / smoothstep / smootherstep / wrap / pingPong / approach
Mathf.damp(current, target, lambda, dt)        // frame-rate independent smoothing
Mathf.springDamp(...)                          // critically damped spring
Mathf.angleDiff / lerpAngle / moveTowards / sign / snap(v, step) / isNear(a, b, eps)
Mathf.PI / TAU / DEG2RAD / RAD2DEG / EPS
Easing.linear / inQuad / outQuad / inOutQuad / ... / outBounce / outElastic / inBack / custom(cubicBezier)
Curve.of(points) / Spline.catmullRom(pts) / Spline.bezier(...)  // sample(t), tangent(t), length(), arcLengthParam(s)
Random.create(seed) / next() / range(a,b) / intRange(a,b) / chance(p) / pick(list) / shuffle(list) / inUnitSphere()
Random.inCircle() / onSphere() / gaussian(mean, sd) / weighted(map) / hash(x,y,z,seed)
Noise.value / perlin / simplex / worley / ridged / fbm / curl2 / curl3   // 1D, 2D, 3D, seedable
Noise.domainWarp(...) / Noise.fractal(opts)
Hash.int2(x,y) / Hash.float3(x,y,z)            // stateless, for world generation
```

---

## 3. Assets and resources

```java
Assets.root(path)
Assets.texture(path)                    // goes into the shared atlas or texture array automatically
Assets.texture(path, TextureOptions)    // filter, wrap, srgb, mipmaps, anisotropy, compress, pixelArt()
Assets.textureArray(List<String>) / Assets.cubemap(px,nx,py,ny,pz,nz) / Assets.cubemapFromEquirect(path)
Assets.spriteSheet(path, tileW, tileH) / Assets.spriteSheetFromJson(path)   // Aseprite, TexturePacker
Assets.atlas(name).add(path).pack() / Assets.packFolder(path)
Assets.font(path, size) / Assets.sdfFont(path) / Assets.bitmapFont(fntPath)
Assets.material(jsonPath) / Assets.model(path) / Assets.mesh(path)
Assets.sound(path) / Assets.music(path)          // music loads real bytes now; musicAsync(path) loads in background
Assets.shader(name) / Assets.json(path) / Assets.text(path) / Assets.bytes(path)
Assets.tilemap(path)                    // Tiled .tmx/.json
Assets.preload(listOfPaths, progressCb) / Assets.loadAsync(path) -> Future<T>
Assets.load(path, Class<T>) / Assets.loadAsync(path, Class<T>)  // dispatch through IO registry
Assets.exists(path) / Assets.unload(handle) / Assets.unloadAll() / Assets.reload(handle) / Assets.memoryUsage()
Assets.hotReload(bool)                  // file watcher; textures, shaders, materials, sounds reload on change
Assets.placeholder(Type)                // checker texture, beep sound, cube model
Assets.mount(zipOrFolder) / unmount(zipOrFolder)  // last mount wins; zip-slip paths rejected
Assets.generateTexture(w, h, (x,y)->Color)    // procedural textures
Assets.fromImage(BufferedImage|bytes) / Assets.fromPixels(w,h,ByteBuffer)

Texture.width() / height() / format() / handle()
Texture.region(x,y,w,h) -> TextureRegion      // sub-rectangles, atlas aware
Texture.split(columns,rows) -> TextureRegion[]                  // row-major, covers whole image
Texture.splitGrid(columns,rows) -> TextureRegion[][]            // [row][column]
Texture.splitTiles(tileW,tileH) -> TextureRegion[]              // fixed tiles, remainder ignored
Texture.splitTilesGrid(tileW,tileH) -> TextureRegion[][]        // [row][column]
Texture.setFilter(NEAREST|LINEAR) / setWrap(...) / generateMipmaps()
Texture.readPixels() / writePixels(ByteBuffer) / update(x,y,w,h,data)   // dynamic textures
Texture.createDynamic(w, h) / Texture.createSolid(Color) / Texture.createGradient(...)
TextureRegion.u0/v0/u1/v1 / flipX() / flipY() / sub(x,y,w,h)
// split()/splitGrid() use near-equal cells covering the image; splitTiles()* uses fixed tiles and drops the remainder.
SpriteSheet.frame(i) / frame(col,row) / grid(cols,rows) / animation(name) / frameCount()
Font.measure(text) / lineHeight() / ascent() / descent() / glyph(c) / kerning(a,b)
Resources.scope() / Resources.track(obj) / Resources.stats()    // GPU memory, handle counts, leak report
```

---

## 4. 3D rendering

M4 completes the code-facing 3D surface on top of the M3x batch. Everything
listed below is a **real public method** in `src/main/java`; names from the
original contract that have no M4 method are labelled `contract-only`. Setters
that exist but only retain state are real API too — their limits are detailed
in §4.8.

### 4.1 Draw3D/Debug (M3x, still valid)

```java
// onestep.gfx.Draw3D — immediate-mode geometry, frame-scoped state
Draw3D.BLEND_NONE / BLEND_ALPHA / BLEND_ADD
Draw3D.CULL_NONE / CULL_BACK / CULL_FRONT
Draw3D.setLayer(int) / setBlend(int) / setDepthTest(boolean) / setCull(int)
Draw3D.setUnlit(boolean) / setLineWidth(float) / resetState()
// setLineWidth(float) is the world-space cylinder diameter; text strokes stay flat
// solid primitives use a neutral lit material; setUnlit(true) bypasses scene lights
Draw3D.line(Vec3, Vec3, Color) / line(Vec3, Vec3, Color, float)
Draw3D.ray(Vec3, Vec3, float, Color)
Draw3D.triangle(Vec3, Vec3, Vec3, Color) / quad(Vec3, Vec3, Vec3, Vec3, Color)
Draw3D.polygon(Vec3[], int, Color)
Draw3D.box(Aabb, Color) / box(Aabb, Material) / wireBox(Aabb, Color)
Draw3D.sphere(Vec3, float, int, Color) / wireSphere(Vec3, float, int, Color)
Draw3D.disc(Vec3, Vec3, float, int, Color)
Draw3D.axes(Vec3, float) / arrow(Vec3, Vec3, Color) / arrow(Vec3, Vec3, Color, float)
Draw3D.point(Vec3, Color, float) / text(String, Vec3, Color, float)
Draw3D.grid(Vec3, float, int, Color)
Draw3D.frustum(Vec3, Vec3, Vec3, float, float, float, float, Color)
Draw3D.stats() -> String

// Additional real Draw3D overloads
Draw3D.line(float ax, float ay, float az, float bx, float by, float bz, Color, float)
Draw3D.point(float x, float y, float z, Color, float)
Draw3D.point(float x, float y, float z, float r, float g, float b, float a, float)
Draw3D.text(String, Vec3, Object font, float)    // font argument accepted but ignored
Draw3D.mesh(...) / model(...) / instanced(...) / sprite(...)  // see §4.4

// onestep.gfx.Debug — helpers are no-ops when their category is disabled
Debug.line(Vec3, Vec3, Color) / line(Vec3, Vec3, Color, float)
Debug.ray(Vec3, Vec3, float, Color)
Debug.box(Aabb, Color) / sphere(Vec3, float, Color) / axes(Vec3, float)
Debug.arrow(Vec3, Vec3, Color) / point(Vec3, float, Color)
Debug.text3d(Vec3, String) / text3d(Vec3, String, Color, float)
Debug.grid(float) / grid(Vec3, float, int, Color)
Debug.frustum(Vec3, Vec3, Vec3, float, float, float, float, Color) / path(Vec3[], Color)
Debug.setLineWidth(float)
Debug.category(String) -> Debug.Category   // enabled(boolean)/enabled()/begin()/end()/timing()
Debug.wireframe(boolean) / showNormals(boolean) / showChunks(boolean)
Debug.showBounds(boolean) / showLights(boolean) / overlay(boolean)
Debug.console(boolean) / freezeCulling(boolean)
Debug.normal(Vec3, Vec3, float) / bounds(Aabb, Color) / chunk(Aabb, Color) / light(Vec3, Color, float)
Debug.begin(String) / end(String) / timing(String) -> float
Debug.graph(String, float) / graphLast(String) -> float / graphAverage(String) -> float
Debug.stats() -> String / gpuTimings() -> String
Debug.command(String, Consumer<String[]>) / execute(String) -> boolean
Debug.captureFrame(String)
// contract-only: Debug.axes(Transform), Debug.frustum(Camera), Debug.captureFrame() (no-arg)
```

### 4.2 Camera

```java
// onestep.gfx.Camera — public view over a camera; three renderer-mode cameras are independent
Camera.create() / create(float,float,float) / create(Vec3) / create(float,float,float,float)
                                                // each public Camera registers as the user camera
Camera.current() / setActive(Camera) / activate() / bind(core.Camera)  // bind: library use only
Camera.userCamera() / setUserCamera(Camera) / clearUserCamera() / hasUserCamera()
Camera.editorCamera() / droneCamera() / gameCamera()  // J / K / L states, never shared
Camera.enterEditorMode() / enterDroneMode() / enterGameMode()
Camera.enterGameMode()  // L gate; logs when no user camera exists
Camera.enterPlatformerMode()  // backward-compatible alias
Camera.boundTo(core.Camera)
Camera.position() / position(float,float,float) / position(Vec3) / move(float,float,float) / move(Vec3) / positionInto(Vec3)
Camera.rotation(float,float,float) / rotation(float,float) / rotation() / rotationEuler()
Camera.rollDegrees(float) / yaw() / pitch() / roll() / rollRad()
Camera.lookAt(float,float,float) / lookAt(Vec3)
Camera.forward(Vec3) / right(Vec3) / up(Vec3)
Camera.fov(float) / fov() / near(float) / near() / far(float) / far()
Camera.perspective() / projection() / ortho(float) / orthoSize() / orthoPixelPerfect(float) / pixelsPerUnit()
Camera.projectionMatrix(float)
Camera.viewMatrix() / viewMatrix(Mat4) / projMatrix() / projMatrix(Mat4) / projMatrix(Mat4,int,int)
Camera.viewport(float x,float y,float w,float h) / viewport() / viewportSize(float,float) / viewportSize()
Camera.layerMask(int) / layerMask()
Camera.worldToScreen(Vec3) / worldToScreen(Vec3,Vec2)
Camera.screenToWorld(float,float,float) / screenToWorld(float,float,float,Vec3)
Camera.screenRay(float,float) / screenRay(float,float,Ray) / tryScreenRay(float,float,Ray)
Camera.frustum() / frustum(Frustum)
Camera.mode(Mode) / mode()  // Mode.GAME is user-controlled game mode; renderer applies no input
Camera.plane(Plane) / plane() / planeDepth(float) / planeDepth()
Camera.writeState(Map<String,Object>) / readState(Map<String,Object>)  // saved with Scene.save/load
Camera.follow(Vec3,float) / follow(Vec3) / stopFollow() / followTarget()
Camera.followOffset(Vec3) / followOffset(float,float,float) / followOffset()
Camera.lookahead(Vec3) / lookahead(float,float,float) / lookahead()
Camera.deadzone(float,float) / deadzone() / bounds(Aabb) / bounds()
Camera.shake(float,float) / shakeTrauma(float) / shakeSeed(int) / trauma() / shakeOffset() / shakeOffset(Vec3)
Camera.punch(Vec3,float) / punch(float,float,float,float) / punchOffset()
Camera.zoomTo(float,float) / zoomTo(float,float,Ease)
Camera.transitionTo(Camera,float) / transitionTo(Camera,float,Ease) / transitioning()
Camera.orbit(Vec3,float,float,float) / orbitMouse(float,float,float) / clearOrbit()
Camera.flyController(float) / flyAxes(float,float,float) / clearFly()
Camera.railTrack(Spline,float) / clearRail() / railDistance()
Camera.update(float) / applyTo(core.Camera) / syncFrom(core.Camera)
// contract-only: Camera.setViewport(x,y,w,h) — use Camera.viewport(...)
```

### 4.3 Scene/Entity/Prefab

```java
// onestep.gfx.Scene
Scene.create() / create(String) / current() / setActive(Scene) / bind(game.ecs.Scene,String)
Scene.name() / backend() / clear() / entityCount() / lightCount() / entities() / particles() / elapsed()
Scene.add(Entity) / add(Model) / add(Light) / add(Particles) / add(Decal) / add(Trail) / add(Beam) / add(Lightning)
Scene.add(onestep.sprite.Sprite) / add(onestep.sprite.Decal)
Scene.remove(Object) / remove(Entity) / remove(Light) / remove(Particles) / remove(Decal)
Scene.remove(Trail) / remove(Beam) / remove(Lightning) / remove(int entityId)
Scene.contains(Entity) / find(String) / findByTag(String) / query(Predicate<Entity>)
Scene.raycast(Ray,float) -> SceneQuery / overlapAabb(Aabb) -> List<Entity>
Scene.addBox(Vec3) / addBox(Vec3,Vec3) / move(int,Vec3)
Scene.pointLight(Vec3,Color) / pointLight(Vec3,Color,float,float)
Scene.spotLight(Vec3,Vec3,Color,float,float) / sun(Color,float) / sun(Color,float,Vec3)
Scene.load(String) / save(String) / update(float) / fixedUpdate(float) / draw()

// onestep.gfx.Entity
Entity.create() / create(String) / id() / uid() / name() / name(String)
Entity.tag() / tag(String) / prefab() / layer() / layer(int)
Entity.visible() / visible(boolean) / enabled() / enabled(boolean) / destroyed() / life() / lifetime(float)
Entity.transform() / position() / velocity() / parent() / parent(Entity) / child(Entity) / child(String) / children()
Entity.scene() / add(Component) / get(Class<T>) / has(Class<T>) / remove(Class<T>) / components()
Entity.onUpdate(UpdateCallback) / onFixedUpdate(FixedCallback) / onCollision(CollisionCallback) / onDestroy(DestroyCallback)
Entity.mesh(Mesh) / mesh() / material(Material) / material() / model(Model) / model() / modelInstance()
Entity.update(float) / fixedUpdate(float) / collision(Entity) / destroy() / toData() / fromData(Map)

// onestep.gfx.Prefab
Prefab.define(String,Function<Vec3,Entity>) / spawn(String,Vec3) / find(String) / clear() / name() / spawn(Vec3)
```

### 4.4 Mesh/Model/Material

```java
// onestep.gfx.Mesh / MeshBuilder — CPU geometry, 12 floats per vertex (pos3/normal3/uv2/color4)
Mesh.VERTEX_FLOATS
Mesh.create() / dynamic(int maxVerts) / primitive(Primitive)
Mesh.vertices(float...) / vertices(Vec3...) / indices(int...) / bounds(Aabb) / update(float[])
Mesh.face(TextureRegion, Vec3 topLeft, Vec3 topRight, Vec3 bottomLeft, Vec3 bottomRight)
Mesh.face(TextureRegion, Color tint, Vec3 topLeft, Vec3 topRight, Vec3 bottomLeft, Vec3 bottomRight)
Mesh.build() / buildDynamic(int maxVerts)
Mesh.vertices() / indices() / tangents() / faces() / vertexCount() / indexCount() / isDynamic() / bounds() / triangleCount()
Mesh.Face.transformed(Transform)
MeshBuilder.begin()
MeshBuilder.uv(float,float) / uv(Vec2) / normal(float,float,float) / normal(Vec3)
MeshBuilder.tangent(float,float,float) / tangent(float,float,float,float) / tangent(Vec3) / tangent(Vec4)
MeshBuilder.color(Color) / color(float,float,float) / color(float,float,float,float) / bounds(Aabb)
MeshBuilder.vertices(float...) / vertices(Vec3...) / indices(int...)
MeshBuilder.addTriangle(Vec3,Vec3,Vec3) / addTriangle(int,int,int) / addQuad(Vec3,Vec3,Vec3,Vec3) / addQuad(Vec3,Vec3,Vec3,Vec3,Color)
MeshBuilder.addFace(TextureRegion, Vec3,Vec3,Vec3,Vec3) / addFace(TextureRegion, Color, Vec3,Vec3,Vec3,Vec3)
MeshBuilder.addBox(Aabb) / addBox(Vec3,Vec3) / addPlane(Vec3,float,float)
MeshBuilder.addSphere(Vec3,float,int,int) / addSphere(Vec3,float) / addCylinder(Vec3,float,float,int) / addCylinder(Vec3,float,float)
MeshBuilder.addCone(Vec3,float,float,int) / addCone(Vec3,float,float) / addCapsule(Vec3,float,float,int,int) / addCapsule(Vec3,float,float)
MeshBuilder.calculateNormals() / calculateTangents() / merge(Mesh) / merge(Mesh,Transform) / flipWinding()
MeshBuilder.build() / buildDynamic()
Primitive.CUBE|SPHERE|PLANE|CYLINDER|CAPSULE|CONE|TORUS|QUAD

// onestep.gfx.Model / ModelInstance
Model.load(String) / create(String) / name() / meshes() / nodeNames() / materials() / bounds() / animations()
Model.addMesh(String,Mesh) / addMaterial(Material) / addAnimation(String) / node(String) / mesh(int)
Model.material(int) / material(int,Material) / recomputeBounds() / instance()
ModelInstance.model() / transform() / worldMatrix() / material(int) / material(int,Material)
ModelInstance.animation() / animationTime() / playing() / play(String) / stop() / update(float) / draw()
// Model.load resolves paths through Assets.root() and also accepts classpath/mounted assets.

// onestep.gfx.Material — CPU descriptor; no custom shader stage in M4
Material.create() / create(String) / name() / name(String)
Material.albedo(Color) / albedo(Texture) / normal(Texture) / roughness(float) / roughness(Texture)
Material.metallic(float) / metallic(Texture) / ao(Texture) / emissive(Color,float) / emissive(Texture,float)
Material.alpha(float) / alphaMode(AlphaMode) / cutoff(float) / doubleSided(boolean) / uvScale(float,float) / uvOffset(float,float)
Material.shader(Object) / set(String,Object) / get(String) / preset(Preset) / load(String) / save(String) / clone()
Material.albedoColor() / emissiveColor() / roughness() / metallic() / ao() / emissiveIntensity() / alpha() / cutoff()
Material.alphaMode() / doubleSided() / uvScale() / uvOffset()
Material.AlphaMode.OPAQUE|CUTOUT|BLEND|ADDITIVE
Material.Preset.MATTE|GLOSSY|METAL|GLASS|WATER|FOLIAGE|SKIN|EMISSIVE|HOLOGRAM
// contract-only: Material.shader(ShaderBuilder|Shader) with a compiled custom surface shader (M5)
// contract-only: Model.play(name) — the real method is ModelInstance.play(name)

// draw entry points into the shared HDR batch
Draw3D.mesh(Mesh,Material,Mat4) / mesh(Mesh,Material,Transform) / mesh(Mesh,Material)
Draw3D.model(Model,Mat4) / model(Model,Transform)
Draw3D.instanced(Mesh,Material,List<Transform>)
Draw3D.sprite(Texture,Vec3,Vec2,int billboardMode) / text(String,Vec3,Object font,float)
```

### 4.5 Lights/Shadows

```java
// onestep.gfx.Light
Light.point(float,float,float,Color,float,float) / point(Vec3,Color,float,float)
Light.spot(Vec3,Vec3,float,float,Color,float,float)
Light.sun(Vec3,Color,float) / ambient(Color,float) / hemisphere(Color,Color,float)
Light.area(Vec3,Vec3,Color,float)              // accepted, approximated as a point light
Light.maxActive(int) / maxActive()
Light.type() / name() / name(String) / color() / position() / direction()
Light.intensity() / intensity(float) / radius() / innerDeg() / outerDeg() / enabled() / enabled(boolean)
Light.backend() / castShadows(boolean) / shadowBias(float) / shadowResolution(float)
Light.flicker(float,float) / cookie(Texture) / volumetric(boolean) / animate(Curve)
Light.update(float dt,float time)

// Lights never flicker on their own: intensity is constant unless flicker(...) or
// animate(Curve) is explicitly configured. Moving lights are uploaded only after the
// frame slot's fence is signalled, so a moving point light cannot flicker from a
// CPU/GPU buffer race.

// Game/blank scenes have no implicit sun: create one with Light.sun(...) if wanted.
// Imported scenes only get a sun when their saved scene data contains one.

// onestep.gfx.Shadows
Shadows.enabled(boolean)
Shadows.setSunCascades(int,float) / setSoftness(float) / setMaxDistance(float) / staticBake(boolean)
Shadows.sunCascades() / sunDistance() / softness() / maxDistance() / staticBake()
// contract-only: Light.area(...) with a true rectangular/area-light evaluation
```

### 4.6 Environment/Effects

```java
// onestep.gfx.Sky
Sky.color(Color,Color) / cubemap(Texture) / procedural(Vec3,float) / clouds(float,float) / stars(boolean)
Sky.timeOfDay(float) / autoSun(boolean)
Sky.top() / horizonColor() / cubemap() / turbidity() / clouds() / cloudSpeed() / stars() / timeOfDay() / sunDirection()

// onestep.gfx.Fog
Fog.linear(float,float,Color) / exp(float,Color) / height(float,float) / volumetric(boolean,float,float)
Fog.color() / start() / end() / density() / heightBase() / heightFalloff() / volumetricEnabled() / enabled()

// onestep.gfx.Environment
Environment.ambient(Color) / hemisphere(Color,Color,float) / reflectionProbe(Vec3,float) / ibl(Texture) / exposure(float)
Environment.ambientColor() / hemisphereSky() / hemisphereGround() / iblCubemap() / probePosition() / probeSize() / probeEnabled() / exposure()

// onestep.gfx.Weather / Water
Weather.rain(float) / snow(float) / wind(Vec3,float) / lightning(float) / update(float,Random)
Weather.rain() / snow() / windDirection() / windStrength() / lightning() / lightningColor()
Water.create(float,float) / color(float,float,float) / waves(float,float,float) / reflectivity(float) / opacity(float)
Water.foam(boolean) / planarReflection(boolean) / refraction(boolean) / depthColor(Color,Color)
Water.caustics(boolean) / underwaterFx(boolean) / heightAt(float,float) / splash(Vec3,float) / ripple(Vec3,float)
Water.level() / size()

// onestep.gfx.Effects
Effects.bloom(boolean) / bloomIntensity(float) / bloomThreshold(float)
Effects.volumetric(boolean) / ssao(boolean) / ssr(boolean) / dof(boolean,float,float) / motionBlur(boolean,float)
        // camera-motion blur; depth reprojection also covers Draw3D/chunk/sprite geometry
        // (no per-object motion history; blur radius cap is 512 px)
Effects.tonemap(Tonemap) / exposure(float) / gamma(float) / saturation(float) / contrast(float) / lut(Texture) / vignette(float)
Effects.chromaticAberration(float) / filmGrain(float) / sharpen(float) / fxaa(boolean) / taa(boolean)
Effects.pixelate(float) / scanlines(float) / crt(boolean) / outline(Color,float)
Effects.colorGrade(Color,float,float) / fade(Color,float) / flash(Color,float) / custom(PostShader) / stack()
Effects.setRenderScale(float) / dynamicResolution(boolean,float) / update(float,float)
Effects.bloom() / exposureValue() / renderScale() / fade() / flash() / fadeColor() / flashColor()
Effects.outlineColor() / outlineThickness() / outlineEnabled() / tonemap() / lut() / ssr() / dof() / fxaa() / crt() / pixelate()
Effects.PostStack.add(Object) / remove(Object) / size() / get(int)
Effects.Tonemap.AGX|ACES|REINHARD|NONE
// contract-only: Effects.custom(...) compiling a real PostShader (M5); here PostShader is a marker interface
```

### 4.7 Particles/Decals/Trails/Beams/Lightning

```java
// onestep.gfx.Particles — fixed-capacity CPU simulator
Particles.Shape.POINT|SPHERE|BOX|CIRCLE|CONE|EDGE
Particles.Preset.FIRE|SMOKE|SPARKS|DUST|MAGIC|BLOOD|SPLASH|RAIN
Particles.SortMode.NONE|BACK_TO_FRONT|FRONT_TO_BACK
Particles.create() / create(String) / preset(Preset)
Particles.emitter(Shape) / emitter(Vec3) / rate(float) / burst(int) / burst(int,Vec3)
Particles.lifetime(float,float) / speed(float,float) / gravity(float) / drag(float)
Particles.color(Color...) / color(List<Color>) / size(Curve) / size(float) / texture(Texture) / animate(float)
Particles.blend(int) / collide(boolean) / lightsEmission(boolean) / inheritVelocity(float) / worldSpace(boolean)
Particles.softParticles(boolean) / sort(SortMode) / maxCount(int) / gpu(boolean) / position(Vec3) / attachTo(Entity)
Particles.play() / stop() / applyPreset(Preset) / update(float) / draw(Color tint)
Particles.name() / count() / playing() / shape() / sheet() / gpu() / soft() / lightsEmission() / position()

// onestep.gfx.Decal / Trail / Beam / Lightning
Decal.create(Texture,Vec3,Vec3,Vec3) / fadeOut(float) / color(Color) / angle(float) / position(Vec3)
Decal.texture() / position() / size() / normal() / expired() / update(float) / draw()
Trail.create(Entity) / width(Curve) / width(float) / color(Color...) / length(float) / texture(Texture)
Trail.update(float) / draw() / pointCount() / texture()
Lightning.bolt(Vec3,Vec3,int,float) / color(Color) / width(float) / life(float) / update(float) / expired() / draw()
Beam.create(Vec3,Vec3) / width(float) / color(Color) / scroll(float) / texture(Texture) / life(float)
Beam.update(float) / expired() / texture() / scroll() / draw()
```

### 4.8 M4 deviations and limits

- **Materials are colour/scalar only in the solid batch.** `Material` retains all
  texture slots (`albedo`, `normal`, `roughness`, `metallic`, `ao`, `emissive`),
  and `Draw3D.mesh` forwards colour factors, roughness/metallic/AO, emissive
  intensity and UV scale/offset. Generic material slots are still not sampled by
  the solid shader; normal/roughness/metallic/AO/emissive textures need a later
  stage. Textured mesh faces are the exception: `MeshBuilder.addFace(...)` /
  `Mesh.face(...)` attach a `TextureRegion` quad in local space, and `Draw3D.mesh`
  queues it with the same transform, descriptor set and lighting path as the mesh.
  Sampled face RGB is used as albedo by the lit shader; `Draw3D.setUnlit(true)`
  applies to faces too. Face corners are top-left, top-right, bottom-left, bottom-right as seen from
  outside; that winding culls back-facing decals. Place them a small distance
  along the surface normal (as the sample does) to avoid depth fighting with the
  base geometry. Atlas UVs are resolved in the render pass, so the texture's
  filter/wrap/mipmap options still apply.
- **`Draw3D.instanced` is not hardware instancing.** It loops over the supplied
  `List<Transform>` and appends one queued mesh copy per transform into the
  shared HDR batch; the GPU still sees one draw per material variant, not one
  instanced draw call.
- **Sky and environment are mostly retained state.** `Sky.cubemap`,
  `Sky.procedural`, `Sky.clouds`, `Sky.stars`, `Environment.ambient`,
  `Environment.hemisphere`, `Environment.exposure` and reflection-probe state
  are stored but there is no full GPU skybox/composite pass in M4.
  `Sky.timeOfDay(hours)` with `autoSun` enabled does drive the legacy renderer
  sun; `Environment.ibl(cubemap)` and `reflectionProbe(...)` flip existing
  renderer flags.
- **Fog is partial.** `Fog.linear` and `Fog.height` keep their extra
  start/end/base/falloff values as state. Only density (`fogDensity`),
  volumetric switch and scatter strength (`fogStrength`) reach the existing
  renderer settings; the `LIGHTING_ENABLE_FOG` branch in `lighting.glsl` is not
  enabled in any M4 pipeline. The volumetric pass integrates point and spot lights
  analytically, so local-light scattering has no per-pixel jitter grain; the remaining
  ray-march jitter only breaks up sun shadow sampling.
- **Effects are selectively live.** `bloom(boolean)`, `bloomIntensity`,
  `bloomThreshold`, `volumetric`, `ssao`, `motionBlur` and `taa` are wired to
  `RenderSettings`/`BloomPass`; `Effects.bloom(boolean)` now stores and applies
  the flag correctly. `tonemap`, `gamma`, `saturation`, `contrast`, `vignette`,
  `chromaticAberration`, `filmGrain`, `sharpen`, `fxaa`, `pixelate`, `scanlines`,
  `crt`, `outline`, `colorGrade`, `fade`, `flash`, `custom`, `stack`,
  `setRenderScale` and `dynamicResolution` are state-only in M4. `exposure(f)`
  currently writes `iblIntensity`, not a composite exposure uniform.
  ShaderBuilder is M5 and out of scope, so `custom`/`stack` cannot compile a
  post shader.
- **Shadows.** Point-light cube-array shadows, spotlight 2D-array shadows and a
  single sun shadow map are active. `Shadows.setSunCascades`,
  `setSoftness`, `setMaxDistance` and `staticBake` are retained state, not true
  cascaded or soft-shadow controls. Both the chunk world and `Draw3D` solids are
  automatic shadow casters; arbitrary scene meshes/entities still are not.
  Point shadows also attenuate volumetric point-light scattering in both the
  analytic and ray-march paths. Cube-face depth is sampled along the selected
  face axis, matching the stored perspective depth instead of radial distance.
- **Particles are CPU-side.** Capacity is fixed (8192 slots, default `maxCount`
  2048); `gpu(true)` is accepted but ignored. `texture`, `animate`,
  `softParticles` and `lightsEmission` are retained state, not GPU features.
  `collide(true)` bounces only against the `y = 0` plane.
- **Models.** Loading is Assimp-backed (glTF/GLB, OBJ, FBX, DAE, STL, PLY, 3DS),
  but no model assets ship in resources — `models/manifest.json` is empty.
  `animations()`/`play()` only track names and time; there is no skinning.
  Imported-material Albedo/Normal/Roughness/Metallic/AO textures are packed into
  atlases; albedo is stored as sRGB while the other four are linear/UNORM. Normal
  mapping rebuilds its tangent frame from screen-space derivatives so mirrored UV
  islands do not split point/spot light falloff.
- **Cameras.** Multiple `Camera` objects, `layerMask` and the viewport rect are
  public state/headless screen-math aids. `Renderer.update()` advances the
  active camera controllers and copies them into one legacy matrix camera;
  screen helpers refresh a `CameraState` snapshot. There is no multi-camera
  render pass or true viewport scissor in M4. Creating a public `Camera`
  registers it as the user camera; L/game mode adopts that camera and logs
  instead of switching when no such camera exists. In game mode the renderer
  applies no camera input: game code must move/rotate the camera explicitly.
- **`Draw3D.sprite` / `text` simplifications.** `sprite` draws an untextured,
  axis-aligned white quad and ignores the texture and billboard mode; the
  `text(..., Object font, ...)` overload ignores the font argument.
- **`RenderTexture.recordAll(Object)` is internal.** It lives in a public
  package but is a render-thread hook called by `FrameGpu`; game code must not
  call it.
- **Contract-only names with no exact M4 method:** `Camera.setViewport` (use
  `viewport`), `Model.play` (use `ModelInstance.play`), `Debug.axes(Transform)`,
  `Debug.frustum(Camera)`, no-arg `Debug.captureFrame()`,
  `Sky.cubemap(Cubemap)` (use `Texture`), `Material.shader(ShaderBuilder|Shader)`
  (only `shader(Object)` state hook), and compiled `Effects.custom`/`PostShader`
  chains. The separate M4 2D addition `Canvas.drawImageFit`,
  `drawImageCover` and `drawImageStretch` is listed in §7; `docs/M4.md` §7
  labels it explicitly as an M4 addition.

---

## 5. Voxel world (64 voxels per unit, grid-based)

```java
// Block definitions
BlockType.create(name).size(w,h,d)                 // world units; rounded to the 1/64 voxel grid
BlockType.sizeVoxels(vx,vy,vz)
BlockType.texture(tex) / faces(top,bottom,sides) / faces(px,nx,py,ny,pz,nz)
BlockType.material(m) / tint(color) / uvMode(WORLD|FACE|TILE) / textureScale(f) / randomRotateUv(b)
BlockType.solid(b) / transparent(b) / opaque(b) / climbable(b) / liquid(b) / friction(f) / bounce(f) / hardness(f)
BlockType.emissive(color, intensity) / lightLevel(n) / castsShadow(b) / collisionBox(Aabb) / collisionShape(Shape)
BlockType.shape(BlockShape.CUBE|SLAB|STAIRS|SLOPE|CORNER|FENCE|PILLAR|CUSTOM(mesh))
BlockType.rotatable(RotationMode.NONE|YAW4|FACING6|FULL24) / connected(ConnectMode) / variants(n) / randomVariant(b)
BlockType.animated(sheet, fps) / onPlace(cb) / onBreak(cb) / onInteract(cb) / onNeighborChange(cb) / onTick(rate, cb)
BlockType.tag(t) / drops(item, chance) / sound(placeSnd, breakSnd, stepSnd) / particlesOnBreak(preset)
BlockType.register() / BlockType.byName(name) / BlockType.all() / BlockType.AIR
BlockState.of(type).rotation(r).variant(i).data(key, value)

// Grid helpers
Grid.VOXELS_PER_UNIT / Grid.toVoxel(float) / Grid.toUnit(int)
Grid.snap(v, step) / Grid.snapVec(v, step) / Grid.snapToBlock(v) / Grid.snapToHalf(v) / Grid.snapToVoxel(v)
Grid.cellOf(pos) / Grid.cellCenter(cell) / Grid.chunkOf(pos) / Grid.localInChunk(pos) / Grid.neighbors6(cell) / neighbors26(cell)
Grid.rayCells(origin, dir, maxDist)               // DDA cell traversal iterator
Grid.setSnapSize(voxels)                          // editor-style snapping; defaults to 1 voxel (1/64 unit)

// Placing and querying (voxel coordinates, ints)
World.place(type, vx, vy, vz) / place(state, vx, vy, vz) / placeBlock(type, bx, by, bz)     // block coords = vx/64
World.placeUnit(type, ux, uy, uz)                  // float world units, snapped
World.remove(vx, vy, vz) / removeAt(point) / removeIn(aabb) / clear()
World.at(vx, vy, vz) -> PlacedBlock | null / isSolid(point) / isEmpty(aabb) / canPlace(type, vx, vy, vz)
World.overlap(aabb) -> List<PlacedBlock> / World.blocksInRadius(center, r) / World.count() / World.bounds()
World.replace(vx,vy,vz,type) / swap(a, b) / move(block, dv) / rotate(block, rotation) / setState(block, key, value)
World.overlapRule(REJECT|REPLACE|ALLOW)          // what to do when a new block intersects existing ones
World.setBounds(Aabb) / World.setSize(vx, vy, vz)

// Bulk operations (batched, one dirty-mark per chunk)
World.fill(type, x1,y1,z1, x2,y2,z2) / fillHollow(...) / fillWalls(...) / fillFloor(type, x1,z1,x2,z2, y)
World.fillSphere(type, center, r) / fillCylinder(...) / fillCone(...) / fillEllipsoid(...) / fillLine(type, a, b, thickness)
World.fillPattern(PatternFn)                    // (x,y,z) -> BlockType|null
World.tile(type, x1,z1, nx, nz, y)              // "3x3x1 floor": tile(slab, 0,0, 3,3, 0)
World.replaceAll(from, to) / replaceIn(aabb, from, to) / carve(aabb) / carveSphere(c, r)
World.floodFill(start, type, limit) / World.extrude(face, length) / World.mirror(aabb, axis) / World.hollow(aabb)
World.stamp(Structure, origin, rotation, mirror) / World.copy(aabb) -> Clipboard / World.paste(clip, origin)
World.batch(() -> { ... })                      // defer meshing and events until the lambda ends
World.beginEdit() / commitEdit()               // explicit transaction, undo-friendly
World.undo() / redo() / history(limit) / checkpoint(name) / revert(name)

// Raycasts and spatial queries
World.raycast(origin, dir, maxDist) -> RayHit { block, face, point, normal, distance, cell }
World.raycastAll(origin, dir, maxDist) -> List<RayHit>
World.sweepAabb(aabb, motion) -> SweepResult { time, normal, hit }
World.shapeCast(...) / World.lineOfSight(a, b) / World.groundBelow(pos, maxDist) / World.ceilingAbove(pos, maxDist)
World.findPath(start, goal, PathOptions) -> List<Vec3>         // A* over the occupancy grid
World.nearest(pos, predicate, maxDist) / World.queryTag(tag, aabb)
World.surfaceHeight(x, z) / World.topBlock(x, z) / World.columnSolid(x, z)

// Chunks (internal sparse grid; chunk edge = 16 blocks = 1024 voxels)
World.chunk(cx, cy, cz) / chunksInView() / chunksDirty() / chunkCount()
Chunk.markDirty() / isMeshed() / blockCount() / bounds() / lock() / forEachBlock(cb) / compact()
Chunk.setLayer(n) / Chunk.hasTransparent() / Chunk.lightLevel(x,y,z)
World.setChunkLoadRadius(r) / World.setStreamer(ChunkStreamer) / World.unloadFar(distance)
World.setMeshBudgetPerFrame(ms) / World.remeshAll() / World.meshStats()

// Lighting inside the world
World.lighting(LightingMode.FLAT|AO|PROPAGATED) / World.bakeAo(on) / World.propagateLight(on)
World.setBlockLight(vx,vy,vz, level) / World.skyLight(x,y,z) / World.blockLight(x,y,z)

// Fine detail (P2): sub-block sculpting
Voxels.sculpt(block).set(x,y,z, material) / clear(x,y,z) / fillBox(...) / fillSphere(...) / sculptMesh() / toBlockType(name)
Voxels.fromImage3D / Voxels.toMesh(opts) / Voxels.greedyMesh(opts)

// World generation
WorldGen.create(seed).layer(GeneratorFn).biome(Biome).structure(Structure, frequency).caves(opts).ores(opts).water(level)
WorldGen.heightmap(Noise, scale, amplitude) / WorldGen.terraces(n) / WorldGen.generate(aabb) / generateChunk(cx,cy,cz)
WorldGen.populate(aabb, PopulatorFn) / WorldGen.decorate(...) / WorldGen.biomeAt(x,z)
Structure.create(name).block(type, rel).fill(...).door(...) / Structure.fromWorld(aabb) / Structure.load(path) / save(path)
Structure.rotate(r) / mirror(axis) / connectors() / Structure.randomVariant(...)
Prefab3D / Room.generate(...) / Dungeon.generate(...) / Maze.generate(w, h, seed)    // labyrinth helpers for the game

// Persistence
World.save(path) / World.load(path) / World.saveRegion(aabb, path) / World.autosave(seconds) / World.exportChunk(c)
World.onBlockChanged(cb) / onChunkLoaded(cb) / onChunkUnloaded(cb) / onChunkMeshed(cb)
```

---

## 6. Sprites and billboards (transparent planes)

```java
Sprite.create(texture|region) / Sprite.create(sheet, frame)
sprite.position(x,y,z) / size(w,h) / sizeInPixels(w,h, pixelsPerUnit) / pivot(px,py) / rotation(rad) / scale(s)
sprite.tint(Color) / alpha(f) / flipX(b) / flipY(b) / uv(x,y,w,h) / color(Color)
sprite.billboard(BillboardMode.FULL | Y_AXIS | CAMERA_FACING_FLAT | NONE | FIXED_AXIS(v))
sprite.lit(b) / shadows(b) / receivesShadows(b) / normalMap(tex) / emissive(tex) / material(Material)
sprite.depthTest(b) / depthWrite(b) / sortLayer(int) / sortOffset(f) / blend(BlendMode) / cutout(f)
sprite.frame(i) / animation(name) / play(name) / playOnce(name, cb) / stop() / speed(f) / onFrame(cb) / onFinish(cb)
sprite.visible(b) / layer(n) / parent(entity) / tag(t) / outline(color, width) / dissolve(f) / hitFlash(color, duration)
sprite.wobble(amp, freq) / squashStretch(x, y) / shadowBlob(on, size) / pixelSnap(b) / parallax(f)
SpriteAnimation.create(name).frames(from, to).fps(n).loop(b).pingPong(b).events(frame, name)
SpriteAnimation.fromSheet(sheet, tagName)        // Aseprite tags
AnimatedSprite.create(sheet).add(anim).state("walk") / transition(from, to, condition) / update(dt)
SpriteBatch.begin(camera, material) / draw(region, x,y,z, w,h, color) / drawRotated(...) / drawBillboard(...) / end()
SpriteBatch.drawFace(region|texture, topLeft, topRight, bottomLeft, bottomRight, color)  // one-off world-space face overlay; prefer Mesh.addFace for mesh-attached images
SpriteBatch.setBlend(mode) / setSort(mode) / setShader(shader) / flush() / stats()
SpriteGroup.create(...) / add(sprite) / setLayer(n) / hideAll()
NineSlice.create(tex, l, r, t, b) / draw(canvas, rect)
Decal.sprite(tex, pos, normal, size)             // projects a sprite onto world geometry
Impostor.fromModel(model, angles) / Impostor.bake(...)   // billboard LODs for distant 3D objects
Imposter alias: Impostor
```

---

## 7. 2D drawing: `Canvas` (Graphics2D, vulkanized)

All calls are batched. They draw to a screen-space overlay by default, or to any `RenderTexture`.

```java
Canvas c = frame.canvas();                      // screen overlay
Canvas c = Canvas.of(renderTexture);            // offscreen
Canvas c = Canvas.world(camera, layer);         // 2D drawing positioned in world space

// State
c.setColor(r,g,b,a) / setColor(Color) / setGradient(Gradient) / setPaint(Paint)
c.setStroke(width) / setStroke(width, cap, join) / setDash(float[] pattern, phase)
c.setFont(font) / setFontSize(px) / setTextAlign(LEFT|CENTER|RIGHT) / setBaseline(...)
c.setBlend(BlendMode.ALPHA | ADD | MULTIPLY | SCREEN | NONE | PREMULTIPLIED)
c.setAlpha(f) / setAntialias(b) / setFilter(NEAREST|LINEAR) / setShader(shader) / setLayer(int)
c.pushState() / popState()                       // like Graphics2D.create() / dispose()
c.reset()

// Transform
c.translate(x,y) / rotate(rad) / rotate(rad, cx, cy) / scale(sx,sy) / shear(sx,sy) / setTransform(Mat3) / transform()
c.resetTransform() / c.setPixelPerfect(b) / c.setOrigin(Origin.TOP_LEFT|CENTER|BOTTOM_LEFT)

// Clipping
c.setClip(x,y,w,h) / setClipShape(Shape) / clearClip() / intersectClip(x,y,w,h)
c.beginMask() / endMask() / useMask(b)           // stencil-style masks

// Shapes
c.drawLine(x1,y1,x2,y2) / drawLines(float[] pts) / drawPolyline(xs, ys) / drawCurve(...) / drawQuad(...)
c.drawRect(x,y,w,h) / fillRect(x,y,w,h) / fillRectGradient(x,y,w,h, c1,c2,c3,c4)
c.drawRoundRect(x,y,w,h,r) / fillRoundRect(x,y,w,h,r)
c.drawOval(x,y,w,h) / fillOval(x,y,w,h) / drawCircle(cx,cy,r) / fillCircle(cx,cy,r)
c.drawArc(x,y,w,h,start,extent) / fillArc(...) / drawPie(...) / drawRing(cx,cy,r1,r2)
c.drawPolygon(xs, ys) / fillPolygon(xs, ys) / fillPolygonConvex(...) / drawTriangle(...) / fillTriangle(...)
c.draw(Shape) / fill(Shape) / Path.create().moveTo().lineTo().quadTo().cubicTo().arcTo().close() / c.fill(path)
c.drawBezier(...) / drawSpline(pts) / drawGrid(x,y,w,h, cell) / drawPoint(x,y,size) / drawPoints(...)
c.fillRectShadow(x,y,w,h, blur, offset, color) / drawGlow(...) / drawBlurRect(...)    // cheap soft effects

// Images
c.drawImage(tex, x, y) / drawImage(tex, x, y, w, h) / drawImage(region, x, y)
c.drawImageRegion(tex, sx,sy,sw,sh, dx,dy,dw,dh) / drawImageRotated(tex, x,y, rad, ox, oy)
c.drawImageTinted(tex, x, y, color) / drawImageFlipped(tex, x,y, flipX, flipY) / drawImageTiled(tex, rect, scale)
c.drawImageFit(tex, x,y,w,h) / drawImageCover(tex, x,y,w,h) / drawImageStretch(tex, x,y,w,h)
c.drawNineSlice(nine, x,y,w,h) / drawSprite(sprite, x, y) / drawFrame(sheet, i, x, y)
c.drawRenderTexture(rt, x, y, w, h) / drawMinimap(...) / drawVideo(...) (P2)

// Text
c.drawString(text, x, y) / drawStringCentered(text, x, y) / drawStringRight(...) / drawStringOutlined(text,x,y, outline, thick)
c.drawStringShadow(text, x, y, shadowColor, dx, dy) / drawStringWrapped(text, x, y, maxWidth) / drawStringRich(markup, x, y)
c.drawTextBox(text, rect, align, valign) / measureString(text) -> Vec2 / measureWrapped(text, w) / fitText(...)
Font.sdf(path) / Font.fallback(font2) / Text.typewriter(text, cps) / Text.gradient(...) / Text.wave(...)   // effects

// Render textures
RenderTexture.create(w, h) / RenderTexture.createDepth(w, h) / rt.canvas() / rt.clear(color) / rt.resize(w,h) / rt.asTexture()
RenderTexture.screenshot() / rt.readPixels() / rt.save(path) / rt.generateMipmaps() / rt.blit(other)
```

---

## 8. UI toolkit (immediate-mode, built on Canvas)

```java
Ui.begin(canvas, input) / Ui.end()
Ui.label(text) / button(text) -> bool / checkbox(label, ref) / slider(label, ref, min, max) / sliderInt(...)
Ui.textField(ref) / textArea(ref) / dropdown(label, ref, options) / toggle(...) / radio(...) / progressBar(f, label)
Ui.image(tex, size) / imageButton(tex) / separator() / spacer(px) / tooltip(text) / tabs(names, ref)
Ui.panel(title, rect, () -> { ... }) / window(title, ref, () -> { ... }) / scroll(rect, () -> { ... }) / group(...)
Ui.row(() -> ...) / column(() -> ...) / grid(cols, () -> ...) / align(h, v) / pad(px) / fill() / width(px) / height(px)
Ui.colorPicker(ref) / vec3Field(ref) / inspector(Object)    // reflection-based property editor
Ui.menu(...) / contextMenu(...) / modal(...) / toast(text, seconds) / dialog(title, text, buttons)
Ui.hotkey(Key, cb) / Ui.focus() / Ui.isHovered() / Ui.wantsMouse() / Ui.wantsKeyboard()   // block game input when UI is hot
Ui.theme(Theme.dark()) / Theme.create().font(f).colors(...).rounding(px).spacing(px)
Ui.dpiScale(f) / Ui.anchor(Anchor.TOP_LEFT, offset)
HUD.healthBar(...) / HUD.hotbar(...) / HUD.crosshair(style) / HUD.compass(...) / HUD.minimap(...) / HUD.notification(...)
Dialogue.create().line(speaker, text).choice(text, cb).start() / Dialogue.typewriter(cps)
```

---

## 9. Audio

Backend: OpenAL through LWJGL, with a Null fallback for headless/failed devices. Game code
calls the public API from the main thread; WAV/OGG/MP3 decoding and stream buffer recycling run
on workers. See `docs/M6.md` for threading, voice, bus and extension limits. The library owns no
game sounds, named buses (other than master), presets, layers or automatic environment behavior.

```java
// Init and basic playback (Game.run() already calls update/shutdown)
Audio.init(AudioConfig) / Audio.initNull(AudioConfig) / Audio.shutdown() / Audio.update(dt) / Audio.debug(b)
AudioConfig.defaults().device(name).maxVoices(n).auxSends(n).streamBuffers(n).streamBufferFrames(n)
        .debug(b).hrtf(OFF|AUTO|ON).masterVolume(f).muteOnFocusLoss(b).lowpassOnFocusLoss(b)
Audio.masterVolume(f) / pauseAll() / resumeAll() / stopAll() / focus(b) / focused() / stats()
Sound s = Assets.sound(path);  Music m = Assets.music(path);   // bytes now; missing file -> placeholder beep
Music lazy = Assets.musicAsync(path);                           // handle now, bytes arrive on worker
Music m = Assets.music(path).init();                            // bus named after the file on first play
m.play();
Sound.fromPcm(samples, channels, rate) / Sound.fromPcm(name, short[], channels, rate)
s.play() -> SoundInstance / s.play(volume, pitch, pan) / s.playAt(Vec3, volume) / s.playLooping()
s.volume(f) / pitch(f) / pitchRange(a, b) / volumeRange(a, b) / variants(s2, s3) / cooldown(seconds)
s.maxInstances(n) / priority(n) / setBus(Bus) / subtitle(text) / speaker(text) / resample(hz) / toMono()
SoundInstance.stop() / pause() / resume() / volume(f) / pitch(f) / pan(f) / position(v) / velocity(v)
SoundInstance.direction(v) / cone(innerDeg, outerDeg, outerGain) / loop(b) / isPlaying() / seek(t)
SoundInstance.fadeIn(sec) / fadeOut(sec) / setBus(Bus) / priority(n) / follow(entity) / onFinish(cb)
Audio.playOneShot(sound, volume) / Audio.playRandom(sounds...) / Audio.playDelayed(sound, seconds)

// Streaming music (game owns all tracks, layer names and state names)
Music.fromBytes(name, bytes) / init() / setBus(bus) / volume(f) / play() / stop() / pause() / resume()
Music.fadeIn(sec) / fadeOut(sec) / crossfadeTo(other, sec) / loop(b) / loopPoints(startSec, endSec)
Music.seek(t) / position() / duration() / tempo(f) / onBeat(bpm, cb) / stepMain(dt)
Playlist.create().add(m1).add(m2).shuffle(b).crossfade(sec) / play() / stop() / next() / previous()
MusicLayers.create().layer(nameA, m1).layer(nameB, m2).setLayerVolume(nameA, f).fadeLayer(nameB, f, sec)
MusicState.create().state(nameA, layers) / MusicState.define(nameA, layers).transitionTo(nameB, sec) / step(dt)

// 3D audio and explicit world hooks
Audio.listener(position, forward, up) / listenerFromCamera(camera) / listenerVelocity(v)
Audio.distanceModel(INVERSE|LINEAR|EXPONENT|INVERSE_CLAMPED|LINEAR_CLAMPED|EXPONENT_CLAMPED)
Audio.rolloff(f) / refDistance(f) / maxDistance(f) / doppler(f)
AudioSource.create().sound(s).position(v).loop(b).spatial(b).cone(inner, outer, gain).attach(entity).start()
AudioListener.create().velocityFromEntity(b) / AudioOcclusion.create(world) / AudioReverbZone.create()
Audio.occlusion(b) / Audio.occlusion(provider) / Audio.occlusionRaycast(world)
Audio.reverbZone(aabb, ReverbPreset.CAVE|ROOM|DAMP) / clearReverbZones() / autoReverb(b)
Audio.surfaceSounds(map) / Audio.footstep(surfaceKey, position, speed)

// Mixing and effects (send effects need EFX and are capped by ALC_MAX_AUXILIARY_SENDS; one direct filter per voice)
Bus.create(name) / Bus.master() / bus.volume(f) / mute(b) / solo(b) / pitch(f) / parent(bus) / filter(lowHz, highHz)
bus.addEffect(Effect.lowpass(hz)|highpass(hz)|reverb(preset)|echo(delay, feedback)|chorus()|flanger())
bus.addEffect(Effect.distortion(amount)|compressor(threshold)|eq(bands)|pitchShift(st)|ringMod(hz)|autoWah())
bus.removeEffect(effect) / effects() / duck(triggerBus, amount, attack, release) / ducks()
bus.fadeTo(volume, seconds) / snapshot(name) / Audio.saveSnapshot(name) / Audio.applySnapshot(name, sec)
Audio.setLowpassOnFocusLoss(b) / Audio.setMuteOnFocusLoss(b)

// Procedural generation and transforms (no built-in presets)
Synth.create().wave(SINE|SQUARE|SAW|TRIANGLE|NOISE).frequency(hz).detune(cents).envelope(a,d,s,r)
        .filter(cutoffHz, resonance).lfo(rateHz, depth).sampleRate(hz).seeded(seed).render(seconds)
SfxParams.Kind.TONE|SWEEP|BURST / new SfxParams(kind).wave(w).frequency(hz).endFrequency(hz)
        .duration(sec).envelope(a,d,s,r).noise(amount).filter(hz,res).jitter(amount).seeded(seed)
Sfx.generate(params) / Sfx.mutate(sound, seed) / Sfx.randomize(seed)
Sequence.create().sampleRate(hz).note(time, hz, duration, wave, volume).render()
Audio.tone(hz, sec) / noise(sec) / silence(sec) / mix(a, b) / concat(a, b) / reverse(sound)
Audio.trim(sound, from, to) / normalize(sound) / fade(sound, in, out) / resample(sound, hz)
Audio.toMono(sound) / pitchShift(sound, semitones)
Audio.offsetMillis(sound, ms) -> Sound    // positive prepends silence, negative skips samples
Audio.offsetSeconds(sound, wholeSeconds) -> Sound
Audio.offsetMillis(music|instance, ms) / Audio.offsetSeconds(music|instance, wholeSeconds)
Sound.offsetMillis(ms) / Sound.offsetSeconds(wholeSeconds) / Music.offsetMillis(ms) / Music.offsetSeconds(wholeSeconds)
SoundInstance.offsetMillis(ms) / SoundInstance.offsetSeconds(wholeSeconds)

// Analysis, devices and accessibility
Audio.analysisSound(sound) / spectrum(bins) / waveform(samples) / rms() / peak(bus) / beatDetect(sound)
Audio.devices() / setDevice(index) / onDeviceChange(cb) / latency() / sampleRate() / hrtfEnabled()
Audio.record(seconds)   // declared but throws; recording deferred to a later work item
Subtitles.show(text, speaker, seconds) / fromCue(cue) / text() / speaker() / remaining() / draw(canvas, x, y)
```

---

## 10. Import and export

All M7 parsers are bounded: malformed, truncated, over-large, or hostile input becomes a
`GameException` naming the source and problem. There are no foreign block-name tables, default
palettes, bundled asset packs, default Settings keys, save schemas, or fixed slot names. Format-level
empty tokens (`air`, `cave_air`, `void_air`) are documented I/O semantics, not game content.
No Vulkan, STB, or platform image types appear in these public signatures.

`IO.supported()` lists registered formats. Blocking `load`/`save` helpers are for tools/tests and
startup; `loadAsync`/`saveAsync` return `CompletableFuture` and finish callbacks on the main thread.

```java
// Registry, bytes and paths
IO.registerLoader(ext, Loader) / registerExporter(ext, Exporter) / supported() -> List<Format>
IO.load(path|string|InputStream|byte[], name, Class<T>) / save(value, path|OutputStream, name)
IO.loadAsync(...) / saveAsync(...) / onMain(future, ok, error) / completeOnMain(Runnable) / workerPool()
ByteWriter.create() / bigEndian() / writeInt/Float/String/Varint/Zigzag/Vec3/Color/... / toBytes()
ByteReader.of(bytes, source) / bigEndian() / readInt/Float/String/Varint/Zigzag/Vec3/Color/... / remaining()
IoPaths.safeRelative(path, source)          // rejects .., absolute paths, Windows drives, traversal
IoLimits.maxImageDimension / maxDecodedBytes / maxInflateBytes / maxElements / maxNestingDepth

// File transport
Files.watch(path, cb) -> AutoCloseable / userDataDir(app) / tempDir() / listRecursive(dir, glob)
Files.hash(path) / atomicWrite(path, bytes[, keepBackup]) / readBytes(path) / writeBytes(path, bytes)
Compress.deflate/inflate/gzip/gunzip(bytes) + deflateAsync/inflateAsync/gzipAsync(bytes) / supported()
Zip.read(path) -> Map<String,byte[]> / write(path, entries) / stream(path, BiConsumer) / ZipData
Http.get(url) / post(url, body) / fetch(url) -> CompletableFuture<Response>   // http(s) only, async only
Http.maxResponseBytes / Http.Response(status, headers, body) / bodyAsString() / header(name)
Clipboard.text() / setText(s) / image() / setImage(img)   // image(): NOT DONE, throws GameException
FileDialog.open(filters) / save(defaultName, filters) / pickFolder()        // null when cancelled/absent
Window.onFileDrop(cb) / setFileDropCallback(cb) / pollDroppedFiles() / consumeDroppedFiles()

// Images and textures
ImageIO2.load(path|string|InputStream) -> Image / save(image, path|stream[, format]) / saveJpg(...)
ImageIO2.supported() / readAllBounded(in, source)          // PNG, JPG, BMP, TGA, HDR
Image.create/fromRgba/fromArgb/fromColor / width() / height() / pixels() / toRgba() / toArgb()
Image.resize/crop/flip/flipX/flipY/rotate/tint/premultiply/toSrgb/toLinear/blur/pad/mipChain/copy
Image.pack(images[, padding]) / Atlas.pack(images[, padding]) / Atlas.save(png, json) / Atlas.load(json)
Screenshot.take() / rect(x,y,w,h) / save(path) / saveAsync(path) / source(RenderTexture) / clipboard()
Recorder.frameSequence(dir, fps) / stop() / recording()
Texture.save(path) / saveAsPng(path) / saveAsJpg(path[, quality]) / saveAsHdr(path)
Texture.fromDds(path)                                      // uncompressed 24/32-bit DDS only
Texture.saveAsKtx2(path) / fromKtx2(path)                  // NOT DONE, clear GameException

// 3D models
ModelIO.load(path) -> Model / loadAnimations(path) / merge(models...) / optimize(mesh)
ModelIO.exportObj(model|mesh, path) / exportGltf(model, path, binary) / exportStl(mesh, path) / exportPly(mesh, path)
ModelIO.bake(model, MaterialBakeOptions) / ModelIO.MaterialBakeOptions (nested value type)

// Voxels, structures and world regions
VoxIO.importVox(path) -> Voxels / importVox(path, Map<Integer,BlockType>) -> Structure / exportVox(...)
VoxIO.importQb/exportQb / importBinvox                      // MagicaVoxel, Qubicle, binvox
Schematic.blockMap(Map<String,BlockType>) / importSponge(path[, map]) / importNbt(path[, map])
Schematic.exportSponge(aabb[, world], path) / exportNbt(aabb[, world], path)
WorldIO.exportMesh(aabb, path, MeshFormat[, MeshOptions]) / buildMesh(...)
WorldIO.exportHeightmap(aabb, path, voxelsPerCell) / exportSlices(aabb, dir, cell, every)
WorldIO.exportMinimap(aabb, path, cell, colors) / exportStats(aabb, path)
WorldIO.importHeightmap(path, scale, BlockType) / importImageStack(dir, palette)

// Audio (WAV read/write; OGG and MP3 read; no FLAC decoder, no MP3 writer)
AudioIO.supported() / read(bytes|path, name) -> Sound / info(bytes, name) / writeWav(sound, path|OutputStream)
Assets.sound(path) / music(path) / musicAsync(path) / load(path, Class<T>) / loadAsync(path, Class<T>)
Assets.mount(zipOrFolder) / unmount(zipOrFolder)           // last mount wins; zip-slip paths rejected

// Fonts, sprites and tilemaps
FontIO.load(path, size) / loadSdf(path, size) / bakeSdf(...) / bakeBitmap(...)
FontIO.importBmfont(fnt) / exportBmfont(BmFont|BakedFont, ...)
SpriteIO.importAseprite(jsonPath) / importTexturePacker(path) / importLibGdx(path)
SpriteIO.exportSheet(sprites|set, png, json) / exportGif(animation, path)   // GIF export: NOT DONE
TilemapIO.importTiled(tmxOrJson) / exportTiled(map, path)  // XXE-safe XML; importLdtk: NOT DONE

// Data and persistence
Data.json(path[, Class]) / writeJson / toml / yaml / csv -> Table / properties / ini / binary
Json.parse(text|bytes, source) / write(obj) / pretty(obj) / fromObject(obj) / toObject(value, Class)
Table.parse/read / rows() / getInt/getLong/getFloat/getDouble/getBool / column(name) / save(path)
Serializer.register(type[, version], codec) / toBytes(obj) / fromBytes(bytes, Class) / autoFor(type)
Save.slot(n).write(key,obj) / read(key,Class) / exists/delete/list/metadata / writeAsync/readAsync
Save.compress(on) / encrypt(passphrase) / versioning(n, steps) / backups(count) / cloudSync() // cloudSync: NOT DONE
Settings.load/reload / has / get / set / reset / onChange / save / snapshot
AssetPack.build(dir,out) / open(path[,mount]) / openAsync / mounted() / diff / sign / verify / generateKeys()
```

### 10.1 Camera state in exports

`Camera.writeState(Map<String,Object>)` and `Camera.readState(Map<String,Object>)` carry position,
rotation, projection, clipping, viewport, layer mask, mode and plane state. `Scene.save/load` embeds
that map under `"camera"`. Binary/image world formats cannot carry it without changing their file
contracts, so every implemented `WorldIO` export writes a sibling `<name>.camera.json` (or
`camera.json` inside a slice directory). This preserves camera state without changing external
formats or adding a save schema.

### 10.2 Deviations with reasons

- `WorldIO.export...` is used instead of adding methods to `onestep.world.World`; the world class
  stays independent of file formats and GPU-adjacent IO.
- `ImageIO2` avoids a name collision with `javax.imageio.ImageIO`.
- `VoxIO.Voxels` and `ModelIO.MaterialBakeOptions` are nested because this build has no top-level
  types of those names.
- `Atlas.Rect` is a final class with public fields and record-style accessors for compatibility.
- `AudioFormats` bridges the existing M6 `AudioIO` into the generic registry.
- `FileDialog` uses optional `lwjgl-tinyfd` reflectively; no new dependency was added.
- `Window` file-drop listeners are notified when dropped paths are polled, preserving the existing
  single GLFW drop-callback owner.
- `Assets.loadAsync(String)` still returns the legacy `Future<Texture>`; the generic
  `Assets.loadAsync(path, Class)` returns `CompletableFuture<T>`.
- `Http` is async-only, and generic loaders do not accept URLs; `Http.get/post/fetch` covers P2 HTTP.

### 10.3 NOT DONE

`Compress.lz4`, native GIF/MP4 encoding, KTX2 encode/transcode, raw Aseprite `.ase`/`.aseprite`,
LDtk maps, standalone TSX map import, Litematic import, world mesh-to-block import, PNG heightmap
export, colour-mapped TGA, block-compressed DDS, clipboard images, `Save.cloudSync()`, and
`Audio.record(float)`. The older spec names `Image.fromColorAndAlpha`, `normalFromHeight`,
`heightFromColor`, `roughnessFromColor`, `tileable`, and several `Mesh` simplify/weld/Lod/UV2 helpers;
those are not present in this build. These features throw explicit `GameException`s or are documented
as absent; none is presented as implemented.

---

## 11. ShaderBuilder: shaders without raw GLSL

Goal: write shaders in Java by composing typed nodes. `ShaderBuilder` emits GLSL, `Shader.compileFromBuilder` compiles it to SPIR-V through a shaderc-first `ShaderCompiler` (external `glslc` only on a real toolchain failure), and the result is cached by generated GLSL + recursive include contents + compiler identity + options. Frame uniforms are read from set 0/binding 18 (`FrameUniforms`); per-material parameters are read from a `UNIFORM_BUFFER_DYNAMIC` block at **set 1/binding 0** (`M5Params`, std140, 256-byte slots). A *surface* shader describes material properties; the engine owns lighting and tonemapping.

**Implementation status:** see `docs/M5.md` for the verified descriptor/UBO contract, stage-by-stage report, API deviations, `NOT DONE` items and the `PENDING FINAL RUN` verification table. Runtime effects not proven by a final run are marked `STATUS TO CONFIRM` there.

### 11.1 Shader kinds
```java
ShaderBuilder.surface(String name)     // SURFACE: material outputs; engine does lighting
ShaderBuilder.unlit(String name)       // UNLIT: final color output
ShaderBuilder.sprite(String name)      // SPRITE: sprites and Canvas draws
ShaderBuilder.post(String name)        // POST: fullscreen, reads scene color/depth
ShaderBuilder.particle(String name)    // PARTICLE
ShaderBuilder.vertex(String name)      // VERTEX: displacement graph
ShaderBuilder.compute(String name, int groupX, int groupY, int groupZ)  // COMPUTE graph only
ShaderBuilder.fromGlsl(String path)    // FROM_GLSL escape hatch: reads a GLSL file path
// ShaderKind = SURFACE, UNLIT, SPRITE, POST, PARTICLE, VERTEX, COMPUTE, FROM_GLSL
```

### 11.2 Node types and operations
```java
Node.Type = FLOAT, VEC2, VEC3, VEC4, INT, BOOL, MAT3, MAT4, SAMPLER2D, SAMPLERCUBE
// constants / parameters (Node)
sb.f(float) / v2(x,y) / v3(x,y,z) / v4(x,y,z,w) / color(float,float,float) / color(Color) / i(int) / bool(boolean)
sb.mat4(float...) / sb.mat3(float...)
sb.paramFloat(String,float).range(float,float).label(String).name(String)   // also paramVec2/Vec3/Color/Int/Bool
sb.paramTexture(String,Texture) / sb.texture(Texture)  // TextureNode: sample(Node), sampleLod, sampleBias, sampleGrad, size
// built-in inputs (builtinExpr maps these to frame.*/os* GLSL)
sb.time() / deltaTime() / frame() / resolution() / random(float seed)
sb.uv() / uv2() / worldPos() / localPos() / viewPos() / normal() / tangent() / bitangent() / vertexColor() / viewDir() / cameraPos()
sb.screenUv() / screenPos() / depth() / linearDepth() / fragCoord() / objectPos() / objectScale() / instanceId() / materialId()
sb.sceneColor(Node uv) / sceneDepth(Node uv) / prevFrame(Node uv) / gbufferNormal(Node uv)
sb.lightDir() / lightColor() / shadowFactor() / ambient() / fogFactor() / sunDir()
sb.isFrontFace() / faceIndex() / blockId() / blockLight() / voxelPos() / faceNormal()
// Node math (real methods; most also have float/int overloads)
a.add(b) / sub / mul / div / mod / pow / min / max / clamp(lo,hi) / saturate() / abs() / sign() / neg()
a.mix(b,t) / step(x) / smoothstep(e1,e2) / floor() / ceil() / fract() / round() / sqrt() / inverseSqrt() / exp() / log()
a.sin() / cos() / tan() / asin() / acos() / atan() / atan2(b) / radians() / degrees()
a.dot(b) / cross(b) / length() / normalize() / distance(b) / reflect(n) / refract(n,eta) / faceForward(i,nref)
a.x() / y() / z() / w() / xy() / xyz() / rgb() / swizzle("zyx") / append(b) / splat() / vec3() / vec4(w)
a.eq(b) / ne / lt / gt / le / ge / and(b) / or(b) / not() / select(ifTrue,ifFalse)
a.remap(a0,a1,b0,b1) / inverseLerp(a,b) / lerp(b,t) / pingPong() / wrap() / quantize(steps) / dither(seed)
a.toFloat() / toInt() / inverse() / transpose()
sb.mul(Node,Node) / inverse(Node) / transpose(Node) / transformPoint(Node,Node) / transformDir(Node,Node)
// control flow / GLSL escape hatches
sb.ifElse(Node cond, Node a, Node b)
sb.forLoop(int count, IntFunction<Node> body)
FunctionNode fn = sb.fn(String name, int argCount, Function<Node[],Node> body)   // also 1-arg and 2-arg overloads
sb.rawGlsl(String snippet) / sb.rawCall(String fn, Node.Type resultType, Node... args) / sb.include(String path)
sb.name(Node,String) / comment(Node,String) / group(String,Runnable)
```

### 11.3 Node library (the "so I don't write math" part)
```java
// Noise / patterns: valueNoise, perlin, simplex, worley, fbm(p[,octaves,lacunarity,gain]),
// ridged, billow, curl, domainWarp, whiteNoise, blueNoise, hash, checker, stripes, grid,
// bricks, hexagons, dots, gradient, cellular, marble, wood, clouds, lava, caustics,
// waves, ripples, scanlines                         // all Nodes.<name>(Node... or Node,float/int)
Nodes.Voronoi voronoi(Node p) / cellular(Node p)     // .distance() .cellId() .edge()
// UV: tile, offset, rotate, scale, polar, spherical, flipbook, parallax, parallaxOcclusion,
// flow, distort, triplanarUv, worldUv, pixelate, mirror, kaleidoscope, swirl
// Colour: rgbToHsv, hsvToRgb, hueShift, saturation, contrast, brightness, levels, invert,
// desaturate, grayscale, posterize, threshold, tint, colorize, gradientMap, palette, lut,
// toLinear, toSrgb, temperature, tonemapAgx, tonemapAces,
Nodes.blend(Node a, Node b, BlendMode mode)          // or int mode (MULTIPLY=0 .. DARKEN=11)
// Lighting/surface: fresnel, rim, lambert, halfLambert, phong, blinn, ggx, toon,
// toonRamp, matcap, fakeSss, translucency, anisotropic, normalFromHeight, normalBlend,
// unpackNormal, worldNormalFromTangent, snowCover, moss, dirtAtBase, edgeWear, ao,
// heightBlend, triplanarBlend, layerBlend
Nodes.Wetness wetness(Node albedo, Node roughness, Node amount)  // .albedo() .roughness()
Nodes.tbn(Node normal, Node tangent)                 // Nodes.tbn() throws GameException
// Depth/screen: depthFade, softParticle, refraction, chromaticRefraction, underwaterTint,
// screenOutline, edgeDetect, blur, bloomMask, vignette, chromaticAberration, filmGrain,
// crt, lensDistortion, glitch, ssao, depthToWorld, reconstructNormal
// Vertex: windSway, waveDisplace, billboardVertex, bendAlong, scaleByDistance,
// vertexAnim, jelly, squash, explode
// Misc: hologram, dissolve, forceField, energyShield, outline, pulse, flicker,
// sawtooth, triangleWave, square, easing
```

### 11.4 Outputs
```java
ShaderOutput out = sb.output();   // all methods return ShaderOutput for chaining
// SURFACE
out.albedo(Node) / alpha(Node) / normal(Node) / roughness(Node) / metallic(Node) / ao(Node)
out.emissive(Node) / emissive(Node, float intensity)
out.alphaClip(Node mask, float cutoff) / vertexOffset(Node) / worldPositionOffset(Node) / subsurface(Node)
out.specularTint(Node) / clearcoat(Node) / clearcoat(Node,float roughness) / sheen(Node)
out.anisotropy(Node strength, Node direction) / opacityMask(Node)
// UNLIT / SPRITE / PARTICLE / POST
out.color(Node)                  // vec4; POST reads the previous stage via sb.sceneColor(uv)
out.vertex(Node)                 // "vertexOutput"
// render state (real enums)
sb.blend(Blend.OPAQUE|ALPHA|ADD|MULTIPLY|PREMULT) / sb.cull(Cull.NONE|BACK|FRONT)
sb.depthTest(boolean) / depthWrite(boolean) / depthBias(float bias, float slope) / twoSided(boolean)
sb.queue(Queue.OPAQUE|CUTOUT|TRANSPARENT|OVERLAY) / sb.lit(boolean)
sb.receivesShadows(boolean) / castsShadows(boolean) / stencil(int)
sb.variant(String key, boolean value)   // compile-time permutation via injected defines
sb.readScene(boolean) / resolutionScale(float)
```

### 11.5 Using and managing shaders
```java
Shader sh = sb.build();                     // toGlsl() -> compile -> SpirvCache + PipelineCacheStore
sb.buildAsync(shader -> { /* called on the M5 build worker */ });  // never blocks the caller
Material m = Material.create("wet_brick").shader(sh).set("wetness", 0.7f);
ShaderBuilder preset = Shaders.preset("wet_stone");   // ready-made, see 11.6
String glsl = sb.toGlsl();                  // sb.toSpirv() delegates to build()
sb.dump(String|Path) / sb.graphDot(String|Path)       // GLSL and Graphviz DOT (parents created)
List<Diagnostic> d = sb.validate();         // ERROR/WARNING/INFO with node name + Java location
sb.debugLocations(boolean) / sb.hotReload(boolean) / sb.cache(Path) / sb.warmup()
// warmup() only calls toGlsl(); it does not precompile Vulkan pipelines
ShaderLibrary.register(String,Shader) / register(String,Supplier<ShaderBuilder>)
ShaderLibrary.get(String) / all() / reload(String) / warmupAll() / clear()
sh.name() / kind() / glsl() / spirv() / spirvBytes() / spirvDirect() / params() / variants()
sh.stats() / sourceHash() / layout() / hasVariant(String) / withVariant(String,boolean)
sh.reload() / reloadAsync(Consumer<Shader>) / setParam(String,Object) / paramValue(String) // runtime values, no recompile
CanvasShader cs = CanvasShader.fromShader(sh);       // or CanvasShader.fromGlsl(String path)
frame.canvas().setShader(cs);                         // accepts Shader/CanvasShader/opaque legacy handles
SpriteBatch.setShader(sh);                            // static hook for subsequent SpriteBatch draws
Particles.preset(Particles.Preset.MAGIC).setShader(sh);
PostChain chain = Effects.postChain();     // or new PostChain()
chain.add(String name, Shader sh) / add(String name, Shader sh, PostChain.Stage stage)
chain.remove(String) / setOrder(String...) / enabled(String,boolean) / resolutionScale(String,float)
chain.clear() / entries() / activeEntries() / isEmpty() / size()
// Renderer hooks: m5FrameBuffer(), m5ParamBuffer(), m5ParamSlotCount(), m5ParamStride(),
// allocateM5ParamSet(), m5ParamLayout(), setShaderProofMode(), captureNextFrame(String)
```

### 11.6 Presets (so common effects are one line)
```java
Shaders.pbr() / unlit() / lit() / vertexColor()
Shaders.toon(int steps, boolean outline) / hologram(Color color, float scan)
Shaders.dissolve(Texture noiseTex, Color edgeColor) / forceField(Color color) / glass(float ior, Color tint)
Shaders.water(float level, float waveAmp, float speed) / lava(float speed, Color hot, Color cool)
Shaders.foliage(float windStrength) / grass(float windStrength)
Shaders.emissivePulse(Color color, float speed) / xray(Color color) / ghost(Color color, float amount)
Shaders.snowOnTop(Color snow, float height, float softness) / mossOnTop(Texture mossTex, float amount)
Shaders.wetStone(float wetness) / glowingCrystal(Color color, float pulse) / forceShield(Color color)
Shaders.portal(Color color, float speed) / mossyWetBrick()
Shaders.spriteOutline(Color color) / spriteFlash(Color color) / spritePalette(Texture lut)
Shaders.spriteDissolve(Texture noise, float amount) / spriteWobble(float amp, float freq)
Shaders.postBlur() / postVignette() / postCrt() / postPixelate() / postGrade(Texture lut)
Shaders.postChromatic() / postGlitch() / postEdgeOutline() / postOldFilm()
Shaders.registerAll() / Shaders.get(String name) / Shaders.preset(String name)
```
Post presets are **methods, not fields**: Java has no property values, and a method keeps shader construction lazy (no shader is built at class init). No fields with those names exist.

### 11.7 Example
```java
// Shaders.mossyWetBrick(): the §11.7 wet moss brick graph, verbatim from the preset library
ShaderBuilder sb = ShaderBuilder.surface("mossy_wet_brick");
var uv       = sb.uv().mul(sb.f(2));
var brick    = sb.texture(Assets.texture("tiles/bricks/diffuse.png")).sample(uv).rgb();
var n        = Nodes.unpackNormal(sb.texture(Assets.texture("tiles/bricks/normal.png")).sample(uv));
var mossMask = Nodes.fbm(sb.worldPos().mul(sb.f(0.8f)), 4, 2f, 0.5f)
                    .mul(sb.normal().y().saturate())
                    .smoothstep(0.55f, 0.75f);
var wet      = sb.paramFloat("wetness", 0.4f).range(0f, 1f);
var moss     = Nodes.tint(sb.color(0.15f, 0.30f, 0.08f), brick);
var base     = brick.mix(moss, mossMask);
var wetOut   = Nodes.wetness(base, sb.f(0.8f), wet);
sb.output().albedo(wetOut.albedo()).roughness(wetOut.roughness())
           .normal(n).ao(sb.f(1f)).emissive(sb.f(0f), 0);
sb.queue(Queue.OPAQUE);
sb.castsShadows(true).receivesShadows(true);
Shader shader = sb.build();   // not called above: factories return the unbuilt builder
```

---

## 12. Physics, collision and gameplay helpers

```java
// Collision
Collider.box(size) / sphere(r) / capsule(r, h) / voxel() / mesh(mesh) / compound(...)
Body.create(Collider).type(STATIC|KINEMATIC|DYNAMIC).mass(f).friction(f).restitution(f).gravityScale(f).layer(n).mask(m)
Body.velocity(v) / addForce(v) / addImpulse(v) / angularVelocity(v) / lockAxes(...) / sleep() / wake() / isGrounded()
Body.onCollision(cb) / onTriggerEnter(cb) / onTriggerExit(cb) / trigger(b) / oneWay(b, dir) / continuous(b)
Physics.gravity(v) / Physics.step(dt) / Physics.raycast(o, d, maxDist, mask) / overlapBox(...) / overlapSphere(...) / sweep(...)
Physics.collideWorld(on)     // collision against World voxels, using the 1/64 grid
Physics.layers("player", "enemy", "world").collide("player","world") / Physics.debugDraw(on)
Physics.createJoint(a, b, JointType.DISTANCE|HINGE|SPRING|FIXED|ROPE|SLIDER) / destroyJoint(j)

// Character controller (voxel aware)
CharacterController.create(capsule).speed(f).acceleration(f).airControl(f).jumpHeight(f).gravity(f).stepHeight(f).slopeLimit(deg)
CC.move(input, dt) / jump() / dash(dir, speed, duration) / isGrounded() / wallSliding() / wallJump() / crouch(b) / swim(b) / climb(b)
CC.coyoteTime(sec) / jumpBuffer(sec) / variableJump(true) / fallMultiplier(f) / terminalVelocity(f) / platformCarry(b)
CC.onLand(cb) / onJump(cb) / onWallHit(cb) / snapToGround(b) / ledgeGrab(b) / ceilingStick(b)         // spider-friendly

// Rope, web, swing
Rope.create(anchor, target, length).segments(n).stiffness(f).damping(f).gravity(f) / Rope.simulate(dt) / render(material)
Rope.cut(index) / retract(speed) / extend(speed) / attachBody(body) / Rope.verlet(...) / Rope.constraint(...)
WebShot.aim(from, dir, maxDist, world) -> Hit / attach(point) / swing(player, input) / release(boost) / pull(strength)
Swing.pendulum(anchor, bob, length, gravity) / Swing.energyConserving(...) / Swing.releaseVelocity()
Grapple.create().range(f).pullSpeed(f).reelSpeed(f).onAttach(cb).onRelease(cb) / Grapple.fire(from, dir)

// Procedural animation
Ik.twoBone(root, target, lengthA, lengthB, poleVector) / Ik.fabrik(chain, target, iterations) / Ik.lookAt(bone, target, limits)
LegRig.create(bodyTransform, legCount).stepDistance(f).stepHeight(f).stepDuration(f).raycastTo(world)    // procedural spider legs
Skeleton.create().bone(...).constraint(...) / Skeleton.pose(name) / blend(a, b, t) / play(clip) / attach(entity)
AnimationState.create().state(name, clip).transition(a, b, cond).blendTime(f) / update(dt) / param("speed", f)
Tween.to(target, "prop", value, duration).ease(Easing).delay(f).loop(n).onComplete(cb) / Tween.sequence(...) / parallel(...)
Timeline.create().at(t, cb).tween(...) / play() / pause() / seek(t) / reverse()
Spring.create(stiffness, damping).target(v) / update(dt) / value()

// AI and pathing
Path.find(world, start, goal, opts) / Path.followWith(entity, speed) / Path.smooth(points) / NavGrid.bake(world, agentSize) / NavGrid.update(aabb)
Steering.seek / flee / arrive / pursue / evade / wander / separate / align / cohesion / avoidObstacles(world)
StateMachine.create().state(name, enter, update, exit).transition(a, b, cond) / Behavior.tree(...) / Utility.ai(...)
Perception.sight(entity, fov, range, world) / hearing(entity, radius) / Memory.remember(target, seconds)
FlowField.build(world, goal) / Flow.query(pos)

// Gameplay utilities
Timer.after(sec, cb) / every(sec, cb) / cooldown(sec) / Scheduler.runLater(...) / Coroutine.start(gen) / yield(wait)
EventBus.on(Type, cb) / emit(event) / once(...) / off(...)
Pool.of(factory, reset, max) / acquire() / release(obj) / prewarm(n)
Health.create(max).damage(n, source).heal(n).onDeath(cb).invincible(seconds) / Stats.create(...).modifier(...) / Inventory.create(slots)
Cooldown.create(sec).ready() / use() / Resource.create(max).regen(rate) / Combo.create(window).step(...) / Hitbox.create(...)
Loot.table(...).roll() / Drops.spawn(world, pos, table) / Quests.create(...) / Achievements.unlock(id)
Cutscene.create().cameraTo(...).dialogue(...).wait(sec).fadeOut(sec).onEnd(cb).play()
Localization.load(path) / tr("key") / setLanguage("en") / format("key", args)
Console.registerCommand(name, handler) / Cheats.enable() / Profiler.begin("tag") / end("tag") / Profiler.report()
Log.info/warn/error(fmt, args) / Assert.that(cond, msg) / Debug.break()
```

---

## 13. GPU performance contract (required internals)

Target hardware: AMD Vega 11 iGPU (shared system memory, bandwidth limited, no hardware ray tracing). Vulkan 1.0 core + `VK_KHR_swapchain`; use optional extensions only after a capability check with a fallback.
The public API above must never expose these; they are how it stays fast.

```java
BatchRenderer       // sorts draw calls by (pass, layer, pipeline, material, texture); merges compatible draws; one flush per batch
InstanceBuffer      // sprites, particles and repeated blocks drawn with instanced calls; per-instance data in a ring buffer
ChunkMesher         // per-chunk mesh build on worker threads; hidden-face culling; greedy merging of coplanar faces;
                    // only dirty chunks rebuild; mesh upload through the staging ring; a time budget per frame
ChunkRenderer       // frustum culling per chunk; optional distance and occlusion culling; drawn with indirect draws where supported
TextureArray/Atlas  // many textures behind few bindings; per-face layer index in the vertex; mip-safe padding in atlases
StagingRing         // persistently mapped upload ring, buffered per frame in flight, no vkMapMemory per frame
GpuAllocator        // sub-allocates large VkDeviceMemory blocks (like VMA); defragments rarely; budget tracking
DescriptorCache     // per-material descriptor sets cached; dynamic UBO offsets for per-draw data; push constants for tiny data
PipelineCache       // VkPipelineCache persisted to disk; pipelines created off the render thread; warm-up at load
RenderGraph         // declares passes and resources; inserts barriers and layout transitions; aliases transient targets; culls unused passes
Canvas2DBatcher     // vertex stream with texture switch merging; scissor and clip changes batched; text via glyph atlas or SDF
LodSystem           // mesh LODs and impostors; chunk LODs (far chunks use simplified meshes)
FrustumCuller       // cached per frame, SIMD-friendly layout (structure of arrays)
Streaming           // texture mip streaming; async asset upload on a transfer queue when one exists
CommandRecording    // secondary command buffers for large scenes, recorded in parallel, one primary per frame
Compression         // BCn textures when supported (KTX2/DDS); half-float vertex formats where precision allows; packed normals
Counters            // draw calls, triangles, batches, chunk meshes, upload bytes, GPU time per pass (timestamp queries) in the debug overlay
Budgets             // configurable: Chunk mesh ms/frame, upload MB/frame, shadow-casting lights, particle counts; adaptive quality hook
```

Rules of thumb for the implementer:
- Aim for the fewest draw calls and pipeline switches possible; sort before submitting.
- No per-frame heap allocation in the hot path (reuse arrays and buffers).
- Never block the render thread on file IO, meshing, or compilation.
- Any feature that costs more than 1 ms on the iGPU gets a quality toggle.

---

## 14. Package layout (suggested)

```
onestep.core      Game, Config, Window, Input, Time, Events, Log, Resources
onestep.math      Vec*, Mat*, Quat, Color, Aabb, Ray, Mathf, Easing, Noise, Random
onestep.assets    Assets, Texture, TextureRegion, SpriteSheet, Font, Material
onestep.gfx       Camera, Scene, Entity, Mesh, MeshBuilder, Model, Light, Sky, Fog, Water, Effects, Particles, Debug
onestep.gfx2d     Canvas, RenderTexture, Path, Paint, Gradient, Ui, HUD
onestep.sprite    Sprite, SpriteBatch, SpriteAnimation, AnimatedSprite, NineSlice, Impostor
onestep.world     BlockType, BlockState, World, Chunk, Grid, WorldGen, Structure, Voxels
onestep.audio     Audio, Sound, Music, Bus, Effect, Synth, Sfx, Playlist
onestep.io        ImageIO2, ModelIO, VoxIO, Schematic, AudioIO, FontIO, SpriteIO, TilemapIO, Data, Save, Zip, Screenshot, Recorder
onestep.shader    ShaderBuilder, Node, Nodes, Shader, Shaders, ShaderLibrary, PostChain
onestep.physics   Body, Collider, Physics, CharacterController, Rope, Grapple, Ik, LegRig
onestep.ai        Path, NavGrid, Steering, StateMachine
onestep.util      Timer, Scheduler, Pool, EventBus, Tween, Timeline, Localization
onestep.internal  BatchRenderer, ChunkMesher, StagingRing, GpuAllocator, RenderGraph ... (package-private)
```

---

## 15. Build order (milestones)

| # | Milestone | Sections | Done when |
|---|-----------|----------|-----------|
| M1 | Core loop, window, input, time, math, assets (textures, fonts) | 0-3 | Window opens, input works, textures load, hot reload works |
| M2 | Canvas 2D, SpriteBatch, text, UI basics | 6, 7, 8 | HUD and sprites draw in a handful of draw calls |
| M3 | Voxel world, block types, chunk mesher, raycasts, collisions | 5, 12 (collision) | A floor of 3x3x1 slabs batches into chunk meshes and is walkable |
| M4 | Camera, lights, shadows, materials, post FX wrapped as API | 4 | The existing renderer is exposed through the new API |
| M5 | ShaderBuilder (graph, GLSL emission, shaderc, presets) | 11 | Wet moss brick example renders |
| M6 | Audio | 9 | 3D sounds, buses, music crossfade work |
| M7 | Import/export | 10 | glTF, OBJ, .vox, .schem, Aseprite, PNG/KTX2 import; mesh and screenshot export |
| M8 | Gameplay (character controller, rope and web swing, IK legs, AI) | 12 | The spider swings and its legs step on blocks |
| M9 | Performance pass: indirect draw, streaming, parallel recording, budgets | 13 | 1080p, 60 fps stable on Vega 11 with the demo scene |

Every milestone must end with zero validation errors, a working sample in `samples/`, and documentation in `docs/`.

---

## 16. Legacy editor gizmos (no editor panels)

Editor mode (`J`) selects real engine objects directly by clicking them in the viewport:
`game.ecs.Entity` boxes/models, `game.ecs.LightEntity` point and spot lights (including the
spotlight focus), and `core.StructureGizmo` regions. There is no scene tree, left HUD, render
settings panel, or structure context menu. The viewport shows only selection outlines, transform
handles, light handles, and the RGB colour panel. Use `G`/`R`/`S` to pick a mode and drag an axis
handle; right-click or `ESC` cancels a drag.

### 16.1 Spotlight specifics

A spotlight shows two filled source/focus circles and an outer focus ring:

- left-drag the source circle to move the light (`position`);
- left-drag the focus circle to move the target (`locator`) at full precision;
- left-drag the outer ring to change `locatorRadius`, which recomputes the cone;
- right-click either circle centre to open the in-engine RGB colour panel;
- drag the panel's R/G/B bars to change `colorR`/`colorG`/`colorB`; `X`, right-click, `ESC` or an
  outside click closes it.

Point lights also expose a draggable intensity ring. There is no selected-object HUD readout.

### 16.2 Free placement and final-position log

Objects stay exactly where code or a drag puts them: transform-gizmo and light-marker drags do not
snap to the voxel grid. When a translate drag finishes, the renderer logs the final position once
in copyable form, for example:

```text
Moved entity #4 to new Vec3(1.2500f, 0.5000f, -2.0000f)
```

Spotlight source and focus each log their own final position. Cancelled drags do not log.
Structure regions remain voxel-aligned because their data model stores integer voxel coordinates.

### 16.3 Editor camera pan

`Shift` + middle-drag pans in editor mode. Panning is inverse to zoom: scrolling down zooms out and
increases the world units moved per mouse pixel, while scrolling up zooms in and reduces it. This
keeps panning slow at close distances. Pan is per mouse pixel, not per frame, so it is independent
of refresh rate.

### 16.4 Volumetric light integration

`frame.features()` controls volumetric integration per light family:

```java
frame.features()
        .enableRaymarch(false)      // convenience: sets all three families
        .directionalRaymarch(false)
        .pointRaymarch(false)
        .spotRaymarch(false);
```

`false` (the default) uses the analytic integral for that family; `true` uses deterministic
mid-step ray marching. The three flags are independent, so a scene can ray-march sun shafts while
keeping point and spot scattering analytic. Analytic spotlights restrict the radial integral to the
ray interval inside the world-space cone, so the cone stays attached to the spotlight axis and does
not change shape as the camera moves. Ray-marched lights sample the same world-space cone at each
step. Neither path uses per-pixel hash jitter.

### 16.5 Public `Light` descriptors

`Light.point(...)` and `Light.spot(...)` register with the active `Scene` and create backend
`LightEntity` objects, so the viewport gizmo edits them directly. During every editor light or
gizmo mutation, `Light.of(LightEntity)` resolves the owning descriptor and
`Light.syncFromBackend()` copies the new position, colour, intensity, radius and cone back before
the next `Scene.update()` can restore stale public fields. Spotlight focus drags also preserve
their focus distance, so the cone does not snap back to the default eight-unit throw.

### 16.6 Deviations and limits

- The camera itself is controller-driven and is not a selectable gizmo object; game mode applies no
  built-in camera movement.
- Light markers keep screen-space drag priority over the transform gizmo. Once a light is selected,
  the G/R/S handles operate on its source or spotlight focus.
- Structure regions translate and scale with the transform gizmo; rotation is accepted but has no
  visual effect.
- The included sample creates one spotlight as an ordinary scene object; enabling
  `frame.features().editor(true).ui(true)` makes it immediately editable without adding any HUD text.
