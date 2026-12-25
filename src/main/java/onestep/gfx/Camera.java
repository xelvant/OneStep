package onestep.gfx;

import onestep.core.Log;
import onestep.internal.CameraState;
import onestep.math.Aabb;
import onestep.math.Frustum;
import onestep.math.Mat4;
import onestep.math.Mathf;
import onestep.math.Ray;
import onestep.math.Spline;
import onestep.math.Vec2;
import onestep.math.Vec3;
import onestep.math.Vec4;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Public game camera.
 *
 * <p>The renderer still owns the legacy {@code core.Camera} used by its Vulkan matrices.
 * This class is the public, code-facing view of that camera: callers move it directly,
 * attach it to a target, or use the composable controllers. Screen helpers use the
 * engine's {@link CameraState} snapshot and refresh it for this camera; the renderer
 * republishes its own snapshot once per frame.</p>
 */
public final class Camera {
    /** Easing callback used by zoom and transition controllers (no boxing). */
    public interface Ease { float apply(float t); }

    public enum Mode { EDITOR, FPS, GAME }
    public enum Plane { XY, ZY, XZ }
    public enum Projection { PERSPECTIVE, ORTHO, ORTHO_PIXEL }

    private static Camera active = new Camera(new core.Camera());
    /** Renderer-bound editor (J) camera; never overwritten by drone/game cameras. */
    private static Camera editorCamera;
    /** Independent drone/fly (K) camera; created lazily with its own backend camera. */
    private static Camera droneCamera;
    /** Camera created by game code and used by game (L) mode. */
    private static Camera userCamera;

    private final core.Camera target;
    private Mode mode = Mode.EDITOR;
    private Plane plane = Plane.XY;
    private float planeDepth;
    private boolean planeDepthExplicit;

    // Legacy follow state (also used by the composable follow controller).
    private final Vec3 followTarget = new Vec3();
    private final Vec3 followOffset = new Vec3(0f, 2.5f, 8f);
    private final Vec3 deadzoneCenter = new Vec3();
    private final Vec3 lookahead = new Vec3();
    private final Vec3 desired = new Vec3();
    private boolean hasFollowTarget;
    private float followSmoothing = 12f;
    private float deadzoneW, deadzoneH;
    private Aabb bounds;

    // Projection and viewport state.
    private Projection projection = Projection.PERSPECTIVE;
    private float orthoSize = 5f;
    private float pixelsPerUnit = 32f;
    private float viewportX, viewportY, viewportW = 1f, viewportH = 1f;
    private float viewportWidth, viewportHeight;
    private int screenW = 1, screenH = 1;
    private int layerMask = -1;
    private float roll; // radians

    // Composable controllers.
    private boolean orbitEnabled;
    private final Vec3 orbitTarget = new Vec3();
    private float orbitDistance = 10f, orbitYaw, orbitPitch;
    private boolean flyEnabled;
    private float flySpeed = 5f, flyForward, flyStrafe, flyUp;
    private Spline railSpline;
    private float railDistance, railSpeed;
    private boolean railEnabled;

    // Transient effects.
    private int shakeSeed = 0x5EED;
    private float shakeTrauma, shakeStartTrauma, shakeIntensity;
    private float shakeDuration = 0.5f, shakeTime, shakeFrequency = 18f;
    private final Vec3 shakeOffset = new Vec3();
    private final Vec3 punchOffset = new Vec3();
    private final Vec3 punchDir = new Vec3(0f, 1f, 0f);
    private float punchStrength, punchTime, punchDecay = 8f;

    // Zoom and transitions.
    private boolean zoomActive;
    private float zoomStartFov, zoomEndFov, zoomTime, zoomDuration;
    private Ease zoomEasing;
    private Camera transitionTo;
    private float transitionDuration, transitionTime;
    private Ease transitionEasing;
    private final Vec3 transitionFromPos = new Vec3();
    private float transitionFromYaw, transitionFromPitch, transitionFromRoll;
    private float transitionFromFov, transitionFromNear, transitionFromFar;

    // Reused math scratch (update and screen helpers never allocate).
    private final Vec3 scratchF = new Vec3(), scratchR = new Vec3(), scratchU = new Vec3();
    private final Vec3 scratchA = new Vec3(), scratchB = new Vec3();
    private final Mat4 scratchView = new Mat4(), scratchProj = new Mat4(), scratchVP = new Mat4();
    private final Ray scratchRay = new Ray();
    private final Matrix4f jomlView = new Matrix4f(), jomlProj = new Matrix4f();
    private final Vector3f jomlEye = new Vector3f();

    /** Public cameras are user-defined cameras, so L/game mode can adopt one. */
    public Camera() { this(new core.Camera(), true); }

    private Camera(core.Camera target) { this(target, false); }

    private Camera(core.Camera target, boolean userDefined) {
        this.target = Objects.requireNonNull(target, "target");
        if (userDefined) userCamera = this;
    }

    /** The camera used by {@code Frame.camera()} and the renderer's controller modes. */
    public static Camera current() { return active; }
    public static void setActive(Camera camera) { active = Objects.requireNonNull(camera, "camera"); }

    /** The user-defined camera used by L/game mode, or {@code null} when none exists. */
    public static Camera userCamera() { return userCamera; }
    public static boolean hasUserCamera() { return userCamera != null; }

    /** Explicitly chooses which user camera game mode adopts. */
    public static Camera setUserCamera(Camera camera) {
        userCamera = Objects.requireNonNull(camera, "camera");
        return userCamera;
    }

    /** Clears the user camera; useful when rebuilding a scene. */
    public static void clearUserCamera() { userCamera = null; }

    /** Renderer-bound editor (J) camera, or {@code null} before the renderer binds one. */
    public static Camera editorCamera() { return editorCamera; }

    /** Independent drone/fly (K) camera. This is never registered as the user camera. */
    public static Camera droneCamera() {
        if (droneCamera == null) droneCamera = new Camera(new core.Camera());
        return droneCamera;
    }

    /** User-defined game (L) camera, or {@code null} when the game has not created one. */
    public static Camera gameCamera() { return userCamera; }

    public static Camera create() { return new Camera(); }

    public static Camera create(float x, float y, float z) { return new Camera().position(x, y, z); }
    public static Camera create(Vec3 position) { return new Camera().position(position); }
    public static Camera create(float x, float y, float z, float fovDegrees) {
        return new Camera().position(x, y, z).fov(fovDegrees);
    }

    /** Binds this camera to the renderer's live matrix camera. Library use only. */
    public static Camera bind(core.Camera backend) {
        editorCamera = new Camera(backend);
        active = editorCamera;
        return active;
    }

    public Camera activate(){ setActive(this); return this; }

    // ---------------------------------------------------------------- transform

    public Vec3 position() { return new Vec3(target.position.x, target.position.y, target.position.z); }

    /** Allocation-free position read. */
    public void positionInto(Vec3 out) { out.set(target.position.x, target.position.y, target.position.z); }

    public Camera position(float x, float y, float z) {
        target.position.set(x, y, z);
        return this;
    }

    public Camera position(Vec3 p) { return position(p.x, p.y, p.z); }

    public Camera move(float dx, float dy, float dz) {
        target.position.x += dx;
        target.position.y += dy;
        target.position.z += dz;
        return this;
    }

    public Camera move(Vec3 delta) { return move(delta.x, delta.y, delta.z); }

    /** Yaw/pitch/roll are degrees; roll is retained for camera-local screen shake. */
    public Camera rotation(float yawDegrees, float pitchDegrees, float rollDegrees) {
        target.yaw = (float) Math.toRadians(yawDegrees);
        target.pitch = (float) Math.toRadians(Math.max(-85f, Math.min(85f, pitchDegrees)));
        roll = (float) Math.toRadians(rollDegrees);
        return this;
    }

    public Camera rotation(float yawDegrees, float pitchDegrees) { return rotation(yawDegrees, pitchDegrees, 0f); }

    public Vec2 rotation() {
        return new Vec2((float) Math.toDegrees(target.yaw), (float) Math.toDegrees(target.pitch));
    }

    /** Yaw/pitch/roll in degrees (x = yaw, y = pitch, z = roll). */
    public Vec3 rotationEuler(){
        return new Vec3((float)Math.toDegrees(target.yaw),
                (float)Math.toDegrees(target.pitch), (float)Math.toDegrees(roll));
    }

    /** Yaw and pitch in radians, without allocating a Vec2 each frame. */
    public float yaw() { return target.yaw; }
    public float pitch() { return target.pitch; }
    public float roll() { return (float)Math.toDegrees(roll); }
    public float rollRad() { return roll; }

    public Camera rollDegrees(float degrees){ roll=(float)Math.toRadians(degrees); return this; }

    /** Fills {@code out} with the camera's world-space forward/right/up axes. */
    public void forward(Vec3 out) { basis(out, null, null); }

    public void right(Vec3 out) { basis(null, out, null); }

    public void up(Vec3 out) { basis(null, null, out); }

    private void basis(Vec3 f, Vec3 r, Vec3 u){
        float cy=(float)Math.cos(target.yaw), sy=(float)Math.sin(target.yaw);
        float cp=(float)Math.cos(target.pitch), sp=(float)Math.sin(target.pitch);
        float cr=(float)Math.cos(roll), sr=(float)Math.sin(roll);
        if (f!=null) f.set(-sy*cp, sp, -cy*cp);
        float rx=cy, ry=0f, rz=-sy;
        float ux=sy*sp, uy=cp, uz=cy*sp;
        if (r!=null) r.set(rx*cr+ux*sr, ry*cr+uy*sr, rz*cr+uz*sr);
        if (u!=null) u.set(ux*cr-rx*sr, uy*cr-ry*sr, uz*cr-rz*sr);
    }

    /** Whether this view wraps the renderer's live matrix camera. */
    public boolean boundTo(core.Camera backend) { return target == backend; }

    public Camera lookAt(Vec3 point) {
        return lookAt(point.x, point.y, point.z);
    }

    public Camera lookAt(float x, float y, float z) {
        float dx = x - target.position.x;
        float dy = y - target.position.y;
        float dz = z - target.position.z;
        float len = (float) Math.sqrt(dx*dx+dy*dy+dz*dz);
        if (len < 1e-6f) return this;
        target.yaw = (float) Math.atan2(-dx, -dz);
        target.pitch = (float) Math.asin(Mathf.clamp(dy/len, -1f, 1f));
        return this;
    }

    public Camera fov(float degrees) {
        target.fovDegrees = Math.max(1f, Math.min(170f, degrees));
        if (zoomActive) { zoomActive=false; zoomEasing=null; }
        return this;
    }

    public float fov() { return target.fovDegrees; }

    public Camera near(float value) { target.nearPlane = Math.max(0.001f, value); return this; }
    public float near() { return target.nearPlane; }
    public Camera far(float value) { target.farPlane = Math.max(target.nearPlane + 0.01f, value); return this; }
    public float far() { return target.farPlane; }

    // -------------------------------------------------------- projection / view

    public Camera perspective(){ projection=Projection.PERSPECTIVE; return this; }
    public Projection projection(){ return projection; }

    /** Half-height of the orthographic view in world units. */
    public Camera ortho(float size){ orthoSize=Math.max(0.01f, size); projection=Projection.ORTHO; return this; }
    public float orthoSize(){ return orthoSize; }

    /** Orthographic view sized so one world unit spans {@code pixelsPerUnit} pixels vertically. */
    public Camera orthoPixelPerfect(float pixelsPerUnit){
        this.pixelsPerUnit=Math.max(1f, pixelsPerUnit);
        projection=Projection.ORTHO_PIXEL;
        return this;
    }
    public float pixelsPerUnit(){ return pixelsPerUnit; }

    /** Normalized rect when all arguments are <= 1; otherwise framebuffer pixels. */
    public Camera viewport(float x,float y,float w,float h){
        if (Math.max(Math.max(x,y),Math.max(w,h))<=1f) {
            viewportX=x; viewportY=y; viewportW=w; viewportH=h;
        } else {
            float width=effectiveWidth(), height=effectiveHeight();
            viewportX=x/width; viewportY=y/height;
            viewportW=w/width; viewportH=h/height;
        }
        viewportX=Mathf.clamp(viewportX,0f,1f);
        viewportY=Mathf.clamp(viewportY,0f,1f);
        viewportW=Mathf.clamp(viewportW,0.001f,1f-viewportX);
        viewportH=Mathf.clamp(viewportH,0.001f,1f-viewportY);
        return this;
    }

    /** Explicit framebuffer size for headless screen math; 0 follows CameraState. */
    public Camera viewportSize(float width,float height){
        viewportWidth=Math.max(0f,width);
        viewportHeight=Math.max(0f,height);
        return this;
    }
    public Vec2 viewportSize(){
        return new Vec2(effectiveWidth(), effectiveHeight());
    }
    public Vec4 viewport(){ return new Vec4(viewportX,viewportY,viewportW,viewportH); }

    public Camera layerMask(int mask){ layerMask=mask; return this; }
    public int layerMask(){ return layerMask; }

    // ------------------------------------------------------------- saved state

    /**
     * Writes this camera's gameplay-visible state into a plain map suitable for JSON or
     * serializer export. Renderer-internal matrix state is intentionally excluded.
     */
    public void writeState(Map<String, Object> out) {
        Objects.requireNonNull(out, "out");
        Vec3 p = position(), r = rotationEuler();
        Vec4 vp = viewport();
        Vec2 size = viewportSize();
        out.put("position", new double[]{p.x, p.y, p.z});
        out.put("rotationDegrees", new double[]{r.x, r.y, r.z});
        out.put("fov", fov());
        out.put("near", near());
        out.put("far", far());
        out.put("projection", projection.name());
        out.put("orthoSize", orthoSize);
        out.put("pixelsPerUnit", pixelsPerUnit);
        out.put("viewport", new double[]{vp.x, vp.y, vp.z, vp.w});
        out.put("viewportSize", new double[]{size.x, size.y});
        out.put("layerMask", layerMask);
        out.put("mode", mode.name());
        out.put("plane", plane.name());
        out.put("planeDepth", planeDepth);
        out.put("planeDepthExplicit", planeDepthExplicit);
    }

    /** Restores state written by {@link #writeState(Map)}. Unknown keys are ignored. */
    public Camera readState(Map<String, Object> state) {
        if (state == null) return this;
        Vec3 p = vec3(state.get("position"), new Vec3());
        Vec3 r = vec3(state.get("rotationDegrees"), new Vec3());
        position(p);
        rotation(r.x, r.y, r.z);
        fov(number(state.get("fov"), fov()));
        near(number(state.get("near"), near()));
        far(number(state.get("far"), far()));
        projection = parse(state.get("projection"), Projection.class, projection);
        orthoSize = Math.max(0.01f, number(state.get("orthoSize"), orthoSize));
        pixelsPerUnit = Math.max(1f, number(state.get("pixelsPerUnit"), pixelsPerUnit));
        double[] vp = array(state.get("viewport"), 4);
        if (vp != null) viewport((float) vp[0], (float) vp[1], (float) vp[2], (float) vp[3]);
        double[] size = array(state.get("viewportSize"), 2);
        if (size != null) viewportSize((float) size[0], (float) size[1]);
        layerMask(intNumber(state.get("layerMask"), layerMask));
        Plane savedPlane = parse(state.get("plane"), Plane.class, plane);
        boolean explicit = bool(state.get("planeDepthExplicit"), false);
        plane(savedPlane); // re-captures depth from the restored position
        if (explicit) planeDepth(number(state.get("planeDepth"), planeDepth));
        mode(parse(state.get("mode"), Mode.class, mode));
        return this;
    }

    private static double[] array(Object value, int expected) {
        if (value instanceof double[] a && a.length >= expected) return a;
        if (value instanceof float[] a && a.length >= expected) {
            double[] out = new double[expected];
            for (int i = 0; i < expected; i++) out[i] = a[i];
            return out;
        }
        List<?> list = asList(value);
        if (list == null || list.size() < expected) return null;
        double[] out = new double[expected];
        for (int i = 0; i < expected; i++) out[i] = number(list.get(i), 0f);
        return out;
    }

    private static List<?> asList(Object value) {
        if (value instanceof List<?> list) return list;
        if (value instanceof Object[] a) return java.util.Arrays.asList(a);
        return null;
    }

    private static Vec3 vec3(Object value, Vec3 fallback) {
        double[] a = array(value, 3);
        return a == null ? fallback : new Vec3((float) a[0], (float) a[1], (float) a[2]);
    }

    private static float number(Object value, float fallback) {
        return value instanceof Number n ? n.floatValue() : fallback;
    }

    private static int intNumber(Object value, int fallback) {
        return value instanceof Number n ? n.intValue() : fallback;
    }

    private static boolean bool(Object value, boolean fallback) {
        return value instanceof Boolean b ? b : fallback;
    }

    private static <E extends Enum<E>> E parse(Object value, Class<E> type, E fallback) {
        if (type.isInstance(value)) return type.cast(value);
        if (value == null) return fallback;
        try { return Enum.valueOf(type, value.toString()); }
        catch (IllegalArgumentException e) { return fallback; }
    }

    private float effectiveWidth(){
        return viewportWidth>0f?viewportWidth:Math.max(1,CameraState.current().viewportWidth);
    }
    private float effectiveHeight(){
        return viewportHeight>0f?viewportHeight:Math.max(1,CameraState.current().viewportHeight);
    }

    public Mat4 viewMatrix() { return viewMatrix(new Mat4()); }

    /** View matrix including roll, written into {@code out}. */
    public Mat4 viewMatrix(Mat4 out) {
        basis(scratchF, null, scratchU);
        scratchA.set(target.position.x+scratchF.x, target.position.y+scratchF.y, target.position.z+scratchF.z);
        Vec3 eye=scratchB.set(target.position.x,target.position.y,target.position.z);
        return Mat4.lookAt(eye, scratchA, scratchU, out);
    }

    /** Projection matching the renderer's Vulkan convention (0..1 depth, flipped Y). */
    public Mat4 projMatrix(){ return projMatrix(new Mat4()); }
    public Mat4 projMatrix(Mat4 out){ return projMatrix(out, (int)effectiveWidth(), (int)effectiveHeight()); }

    public Mat4 projMatrix(Mat4 out, int width, int height){
        float w=Math.max(1,width)*viewportW, h=Math.max(1,height)*viewportH;
        float aspect=w/Math.max(1f,h);
        if (projection==Projection.PERSPECTIVE) {
            return Mat4.perspective((float)Math.toRadians(fov()), aspect,
                    near(), far(), true, true, out);
        }
        float halfH=projection==Projection.ORTHO_PIXEL ? h/(2f*pixelsPerUnit) : orthoSize;
        float halfW=halfH*aspect;
        return Mat4.ortho(-halfW,halfW,-halfH,halfH,near(),far(),true,true,out);
    }

    /** Legacy renderer projection for an explicit aspect (kept for compatibility). */
    public Mat4 projectionMatrix(float aspect) {
        Matrix4f m=target.projection(new Matrix4f(), aspect);
        Mat4 out=new Mat4();
        fromJoml(m,out);
        return out;
    }

    private static void fromJoml(Matrix4f s,Mat4 out){
        // JOML accessor mCR means column C, row R, matching Mat4's m[col*4+row].
        float[] d=out.m;
        d[0]=s.m00(); d[1]=s.m01(); d[2]=s.m02();  d[3]=s.m03();
        d[4]=s.m10(); d[5]=s.m11(); d[6]=s.m12();  d[7]=s.m13();
        d[8]=s.m20(); d[9]=s.m21(); d[10]=s.m22(); d[11]=s.m23();
        d[12]=s.m30(); d[13]=s.m31(); d[14]=s.m32(); d[15]=s.m33();
    }

    private static void toJoml(Mat4 s,Matrix4f d){
        float[] m=s.m;
        d.m00(m[0]);  d.m01(m[1]);  d.m02(m[2]);  d.m03(m[3]);
        d.m10(m[4]);  d.m11(m[5]);  d.m12(m[6]);  d.m13(m[7]);
        d.m20(m[8]);  d.m21(m[9]);  d.m22(m[10]); d.m23(m[11]);
        d.m30(m[12]); d.m31(m[13]); d.m32(m[14]); d.m33(m[15]);
    }

    private void syncScreenState(){
        screenW=Math.max(1,(int)Math.floor(effectiveWidth()));
        screenH=Math.max(1,(int)Math.floor(effectiveHeight()));
        viewMatrix(scratchView);
        projMatrix(scratchProj,screenW,screenH);
        toJoml(scratchView,jomlView);
        toJoml(scratchProj,jomlProj);
        jomlEye.set(target.position.x,target.position.y,target.position.z);
        CameraState.current().update(jomlView,jomlProj,jomlEye,
                near(),far(),(float)Math.toRadians(fov()),screenW,screenH);
    }

    // -------------------------------------------------------------- screen math

    public Vec2 worldToScreen(Vec3 world){ return worldToScreen(world,new Vec2()); }

    public Vec2 worldToScreen(Vec3 world,Vec2 out){
        Objects.requireNonNull(out,"out");
        syncScreenState();
        CameraState.current().worldToScreen(world,out);
        out.set(viewportX*screenW+out.x*viewportW,
                viewportY*screenH+out.y*viewportH);
        return out;
    }

    public Vec3 screenToWorld(float x,float y,float depth){
        return screenToWorld(x,y,depth,new Vec3());
    }

    public Vec3 screenToWorld(float x,float y,float depth,Vec3 out){
        Objects.requireNonNull(out,"out");
        if (!tryScreenRay(x,y,scratchRay)) {
            return out.set(target.position.x,target.position.y,target.position.z);
        }
        float t=Math.max(0f,depth);
        return out.set(scratchRay.origin.x+scratchRay.direction.x*t,
                scratchRay.origin.y+scratchRay.direction.y*t,
                scratchRay.origin.z+scratchRay.direction.z*t);
    }

    public Ray screenRay(float x,float y){ return screenRay(x,y,new Ray()); }

    /** Builds a world-space ray through a framebuffer pixel into {@code out}. */
    public Ray screenRay(float x,float y,Ray out){
        if (!tryScreenRay(x,y,out)) {
            basis(out.direction,null,null);
            out.origin.set(target.position.x,target.position.y,target.position.z);
        }
        return out;
    }

    /** Same as {@link #screenRay(float, float, Ray)} but reports unprojection failure. */
    public boolean tryScreenRay(float x,float y,Ray out){
        Objects.requireNonNull(out,"out");
        syncScreenState();
        // CameraState expects framebuffer pixels; convert public pixels to the
        // full-framebuffer coordinate space, accounting for the viewport rect.
        float localX=(x-viewportX*screenW)/Math.max(1e-6f,viewportW);
        float localY=(y-viewportY*screenH)/Math.max(1e-6f,viewportH);
        if (!CameraState.current().screenToRay(localX,localY,out)) return false;
        // Public rays start at the eye, so callers can use depth as distance from camera.
        out.origin.set(target.position.x,target.position.y,target.position.z);
        return true;
    }

    public Frustum frustum(){ return frustum(new Frustum()); }

    public Frustum frustum(Frustum out){
        Objects.requireNonNull(out,"out");
        viewMatrix(scratchView);
        projMatrix(scratchProj);
        scratchProj.mul(scratchView,scratchVP);
        return out.set(scratchVP,true);
    }

    // ------------------------------------------------------------------ modes

    public Camera mode(Mode value) {
        Mode next = value == null ? Mode.EDITOR : value;
        // A custom camera already sits on its gameplay plane. Capturing the depth on entry
        // stops the XY/ZY/XZ lock from snapping it back to the default value of zero.
        if (next == Mode.GAME && mode != Mode.GAME && !planeDepthExplicit) captureGamePlaneDepth();
        mode = next;
        return this;
    }
    public Mode mode() { return mode; }

    /**
     * Switches to the renderer-bound editor camera. Its transform is preserved across
     * drone/game sessions because external cameras never copy themselves back into it.
     */
    public static boolean enterEditorMode() {
        Camera editor = editorCamera;
        if (editor == null) return false;
        editor.mode(Mode.EDITOR);
        setActive(editor);
        return true;
    }

    /**
     * Switches to the independent drone/fly camera. It owns a separate backend camera,
     * so its transform is not affected by editor or game camera interaction.
     */
    public static boolean enterDroneMode() {
        Camera drone = droneCamera();
        drone.mode(Mode.FPS);
        setActive(drone);
        return true;
    }

    /**
     * Enters game mode by switching the active camera to the user-defined camera.
     * Called by the renderer when L is pressed; returns {@code false} and logs when the
     * game has not created a camera of its own. Once active, the camera is controlled
     * entirely by game code — the renderer applies no built-in movement or look input.
     */
    public static boolean enterGameMode() {
        Camera user = userCamera;
        if (user == null) {
            Log.warn("Required User Defined Camera instance to go into Game Mode");
            return false;
        }
        user.mode(Mode.GAME);
        setActive(user);
        return true;
    }

    /** Backward-compatible alias for {@link #enterGameMode()}. */
    public static boolean enterPlatformerMode() { return enterGameMode(); }

    public Camera plane(Plane value) {
        plane = value == null ? Plane.XY : value;
        planeDepth = planeDepthFor(target.position);
        planeDepthExplicit = false;
        return this;
    }

    public Plane plane() { return plane; }

    /** Depth of the gameplay plane. XY locks Z, ZY locks X, XZ locks Y. */
    public Camera planeDepth(float value) { planeDepth = value; planeDepthExplicit = true; return this; }
    public float planeDepth() { return planeDepth; }

    // --------------------------------------------------------------- controllers

    public Camera follow(Vec3 targetPoint, float smoothing) {
        if (!hasFollowTarget) {
            followOffset.set(target.position.x - targetPoint.x,
                    target.position.y - targetPoint.y,
                    target.position.z - targetPoint.z);
            deadzoneCenter.set(targetPoint);
            hasFollowTarget = true;
        }
        followTarget.set(targetPoint);
        this.followSmoothing = Math.max(0f, smoothing);
        return this;
    }

    public Camera follow(Vec3 targetPoint) { return follow(targetPoint, 12f); }
    public Camera stopFollow() { hasFollowTarget = false; return this; }
    public Vec3 followTarget() { return new Vec3(followTarget); }

    public Camera followOffset(Vec3 offset) {
        followOffset.set(offset);
        return this;
    }

    public Camera followOffset(float x,float y,float z){ followOffset.set(x,y,z); return this; }
    public Vec3 followOffset() { return new Vec3(followOffset); }

    /** Extra offset applied on top of follow/followOffset (e.g. movement lookahead). */
    public Camera lookahead(Vec3 offset){ lookahead.set(offset); return this; }
    public Camera lookahead(float x,float y,float z){ lookahead.set(x,y,z); return this; }
    public Vec3 lookahead(){ return new Vec3(lookahead); }

    /** Screen-space follow deadzone (full width/height). Zero disables it. */
    public Camera deadzone(float width,float height){
        deadzoneW=Math.max(0f,width); deadzoneH=Math.max(0f,height);
        if (hasFollowTarget) deadzoneCenter.set(followTarget);
        return this;
    }
    public Vec2 deadzone(){ return new Vec2(deadzoneW,deadzoneH); }

    /** Optional world-space clamp applied after every controller step. */
    public Camera bounds(Aabb box){ bounds=box; return this; }
    public Aabb bounds(){ return bounds; }

    /** Starts a decaying shake. Intensity is world units at full trauma. */
    public Camera shake(float intensity,float duration){
        shakeIntensity=Math.max(0f,intensity);
        shakeDuration=Math.max(1e-4f,duration);
        shakeStartTrauma=1f; shakeTrauma=1f; shakeTime=0f;
        return this;
    }

    /** Sets trauma directly (0..1); displacement scales with trauma squared. */
    public Camera shakeTrauma(float trauma){
        shakeStartTrauma=Mathf.clamp(trauma,0f,1f);
        shakeTrauma=shakeStartTrauma;
        shakeTime=0f;
        if (shakeIntensity<=0f) shakeIntensity=1f;
        if (shakeDuration<=0f) shakeDuration=0.5f;
        return this;
    }

    public Camera shakeSeed(int seed){ shakeSeed=seed; return this; }
    public float trauma(){ return shakeTrauma; }
    public Vec3 shakeOffset(){ return new Vec3(shakeOffset); }
    public void shakeOffset(Vec3 out){ out.set(shakeOffset); }

    /** One-shot positional kick that decays exponentially. */
    public Camera punch(Vec3 direction,float strength){
        float l=(float)Math.sqrt(direction.x*direction.x+direction.y*direction.y+direction.z*direction.z);
        if (l>1e-8f) punchDir.set(direction.x/l,direction.y/l,direction.z/l);
        punchStrength=strength; punchTime=0f;
        return this;
    }
    public Camera punch(float x,float y,float z,float strength){
        return punch(scratchA.set(x,y,z),strength);
    }

    public Vec3 punchOffset(){ return new Vec3(punchOffset); }

    /** Smoothly animates the field of view to {@code degrees}. */
    public Camera zoomTo(float degrees,float duration){ return zoomTo(degrees,duration,t->t*t*(3f-2f*t)); }

    public Camera zoomTo(float degrees,float duration,Ease easing){
        zoomStartFov=fov();
        zoomEndFov=Math.max(1f,Math.min(170f,degrees));
        zoomDuration=Math.max(0f,duration);
        zoomTime=0f;
        zoomEasing=easing==null?(t)->t:easing;
        zoomActive=true;
        if (zoomDuration<=0f) { fov(zoomEndFov); zoomActive=false; }
        return this;
    }

    /** Orbit controller. Yaw/pitch are degrees and update the camera's own rotation. */
    public Camera orbit(Vec3 target,float distance,float yawDegrees,float pitchDegrees){
        orbitTarget.set(target);
        orbitDistance=Math.max(0f,distance);
        orbitYaw=(float)Math.toRadians(yawDegrees);
        orbitPitch=(float)Math.toRadians(Mathf.clamp(pitchDegrees,-85f,85f));
        orbitEnabled=true;
        return this;
    }

    /** Mouse helper: apply pixel deltas to the active orbit angles. */
    public Camera orbitMouse(float dx,float dy,float sensitivity){
        float yawDeg=(float)Math.toDegrees(orbitYaw)-dx*sensitivity;
        float pitchDeg=(float)Math.toDegrees(orbitPitch)-dy*sensitivity;
        orbitYaw=(float)Math.toRadians(yawDeg);
        orbitPitch=(float)Math.toRadians(Mathf.clamp(pitchDeg,-85f,85f));
        if (orbitEnabled) {
            target.yaw=orbitYaw;
            target.pitch=orbitPitch;
        }
        return this;
    }

    public Camera clearOrbit(){ orbitEnabled=false; return this; }

    /** Fly controller at world units per second; feed axes with {@link #flyAxes}. */
    public Camera flyController(float speed){ flySpeed=speed; flyEnabled=true; return this; }
    public Camera flyAxes(float forward,float strafe,float up){
        flyForward=forward; flyStrafe=strafe; flyUp=up; return this;
    }
    public Camera clearFly(){ flyEnabled=false; flyForward=flyStrafe=flyUp=0f; return this; }

    /** Constant world-space speed along a spline using its arc-length table. */
    public Camera railTrack(Spline spline,float speed){
        railSpline=Objects.requireNonNull(spline,"spline");
        railSpeed=speed;
        railEnabled=true;
        railDistance=nearestRailDistance(spline, target.position.x,target.position.y,target.position.z);
        return this;
    }

    private float nearestRailDistance(Spline spline,float x,float y,float z){
        float total=spline.length();
        if (total<=1e-8f) return 0f;
        float best=0f, bestDist=Float.POSITIVE_INFINITY;
        for (int i=0;i<=64;i++) {
            float d=i/64f;
            spline.sample(spline.arcLengthParam(d),scratchA);
            float dx=scratchA.x-x, dy=scratchA.y-y, dz=scratchA.z-z;
            float dist=dx*dx+dy*dy+dz*dz;
            if (dist<bestDist) { bestDist=dist; best=d*total; }
        }
        return best;
    }

    public Camera clearRail(){ railEnabled=false; return this; }
    public float railDistance(){ return railDistance; }

    /** Blends position, rotation and lens to {@code other} over {@code duration} seconds. */
    public Camera transitionTo(Camera other,float duration){
        return transitionTo(other,duration,t->t*t*(3f-2f*t));
    }

    public Camera transitionTo(Camera other,float duration,Ease easing){
        transitionTo=Objects.requireNonNull(other,"other");
        transitionDuration=Math.max(0f,duration);
        transitionTime=0f;
        transitionEasing=easing==null?(t)->t:easing;
        positionInto(transitionFromPos);
        transitionFromYaw=yaw();
        transitionFromPitch=pitch();
        transitionFromRoll=roll;
        transitionFromFov=fov();
        transitionFromNear=near();
        transitionFromFar=far();
        return this;
    }

    public boolean transitioning(){ return transitionTo!=null; }

    // -------------------------------------------------------------- update loop

    /** Called once per frame; all controller effects are frame-rate independent. */
    public void update(float dt) {
        float step=Math.max(0f,dt);

        // Transient offsets are applied to the shared position only for one frame.
        target.position.x-=shakeOffset.x+punchOffset.x;
        target.position.y-=shakeOffset.y+punchOffset.y;
        target.position.z-=shakeOffset.z+punchOffset.z;

        if (transitionTo!=null) {
            updateTransition(step);
            shakeOffset.set(0f,0f,0f);
            punchOffset.set(0f,0f,0f);
            applyPlaneLock();
            clampToBounds();
            return;
        }

        if (hasFollowTarget) updateFollow(step);
        if (orbitEnabled) updateOrbit();
        if (flyEnabled) updateFly(step);
        if (railEnabled) updateRail(step);
        if (zoomActive) updateZoom(step);
        updateTransient(step);
        applyPlaneLock();
        clampToBounds();
    }

    private void updateFollow(float dt){
        float dx=followTarget.x-deadzoneCenter.x;
        float dy=followTarget.y-deadzoneCenter.y;
        if (deadzoneW>0f && Math.abs(dx)>deadzoneW*0.5f) {
            deadzoneCenter.x=followTarget.x-Mathf.sign(dx)*deadzoneW*0.5f;
        } else if (deadzoneW<=0f) deadzoneCenter.x=followTarget.x;
        if (deadzoneH>0f && Math.abs(dy)>deadzoneH*0.5f) {
            deadzoneCenter.y=followTarget.y-Mathf.sign(dy)*deadzoneH*0.5f;
        } else if (deadzoneH<=0f) deadzoneCenter.y=followTarget.y;
        deadzoneCenter.z=followTarget.z;

        desired.set(deadzoneCenter.x+followOffset.x+lookahead.x,
                deadzoneCenter.y+followOffset.y+lookahead.y,
                deadzoneCenter.z+followOffset.z+lookahead.z);
        float t=followSmoothing<=0f?1f:1f-(float)Math.exp(-followSmoothing*dt);
        target.position.x+=(desired.x-target.position.x)*t;
        target.position.y+=(desired.y-target.position.y)*t;
        target.position.z+=(desired.z-target.position.z)*t;
    }

    private void updateOrbit(){
        float cy=(float)Math.cos(orbitYaw), sy=(float)Math.sin(orbitYaw);
        float cp=(float)Math.cos(orbitPitch), sp=(float)Math.sin(orbitPitch);
        scratchF.set(-sy*cp,sp,-cy*cp);
        target.position.set(orbitTarget.x-scratchF.x*orbitDistance,
                orbitTarget.y-scratchF.y*orbitDistance,
                orbitTarget.z-scratchF.z*orbitDistance);
        target.yaw=orbitYaw;
        target.pitch=orbitPitch;
    }

    private void updateFly(float dt){
        if (flyForward==0f && flyStrafe==0f && flyUp==0f) return;
        basis(null,scratchR,scratchU);
        forward(scratchF);
        float s=flySpeed*dt;
        target.position.x+=(scratchF.x*flyForward+scratchR.x*flyStrafe)*s;
        target.position.y+=(scratchF.y*flyForward+scratchR.y*flyStrafe+flyUp)*s;
        target.position.z+=(scratchF.z*flyForward+scratchR.z*flyStrafe)*s;
    }

    private void updateRail(float dt){
        float total=railSpline.length();
        if (total<=1e-8f || railSpeed==0f) return;
        railDistance+=railSpeed*dt;
        railDistance=Mathf.wrap(railDistance,total);
        float t=railSpline.arcLengthParam(railDistance/total);
        railSpline.sample(t,scratchA);
        target.position.set(scratchA.x,scratchA.y,scratchA.z);
        railSpline.tangent(t,scratchB);
        scratchA.set(scratchA.x+scratchB.x,scratchA.y+scratchB.y,scratchA.z+scratchB.z);
        lookAt(scratchA);
    }

    private void updateZoom(float dt){
        zoomTime+=dt;
        float u=zoomDuration<=0f?1f:Mathf.clamp(zoomTime/zoomDuration,0f,1f);
        float e=zoomEasing==null?u:Mathf.clamp(zoomEasing.apply(u),0f,1f);
        target.fovDegrees=Mathf.lerp(zoomStartFov,zoomEndFov,e);
        if (u>=1f) { target.fovDegrees=zoomEndFov; zoomActive=false; zoomEasing=null; }
    }

    private void updateTransition(float dt){
        transitionTime+=dt;
        float u=transitionDuration<=0f?1f:Mathf.clamp(transitionTime/transitionDuration,0f,1f);
        float e=transitionEasing==null?u:transitionEasing.apply(u);
        Camera to=transitionTo;
        to.positionInto(scratchA);
        target.position.set(Mathf.lerp(transitionFromPos.x,scratchA.x,e),
                Mathf.lerp(transitionFromPos.y,scratchA.y,e),
                Mathf.lerp(transitionFromPos.z,scratchA.z,e));
        target.yaw=Mathf.lerpAngle(transitionFromYaw,to.yaw(),e);
        target.pitch=Mathf.lerp(transitionFromPitch,to.pitch(),e);
        roll=Mathf.lerp(transitionFromRoll,to.rollRad(),e);
        target.fovDegrees=Mathf.lerp(transitionFromFov,to.fov(),e);
        target.nearPlane=Mathf.lerp(transitionFromNear,to.near(),e);
        target.farPlane=Mathf.lerp(transitionFromFar,to.far(),e);
        if (u>=1f) {
            to.positionInto(scratchA);
            target.position.set(scratchA.x,scratchA.y,scratchA.z);
            target.yaw=to.yaw();
            target.pitch=to.pitch();
            roll=to.rollRad();
            target.fovDegrees=to.fov();
            target.nearPlane=to.near();
            target.farPlane=to.far();
            transitionTo=null;
            transitionEasing=null;
        }
    }

    private void updateTransient(float dt){
        if (shakeTrauma>0f && shakeDuration>0f) {
            shakeTime+=dt;
            shakeTrauma=shakeStartTrauma*Math.max(0f,1f-shakeTime/shakeDuration);
            float amp=shakeIntensity*shakeTrauma*shakeTrauma;
            float time=shakeTime*shakeFrequency;
            shakeOffset.set(noise1(time,shakeSeed)*amp,
                    noise1(time+37.1f,shakeSeed)*amp,
                    noise1(time+91.7f,shakeSeed)*amp);
        } else {
            shakeOffset.set(0f,0f,0f);
        }
        if (punchStrength!=0f) {
            punchTime+=dt;
            float amp=punchStrength*(float)Math.exp(-punchDecay*punchTime);
            punchOffset.set(punchDir.x*amp,punchDir.y*amp,punchDir.z*amp);
            if (Math.abs(amp)<1e-5f) { punchStrength=0f; punchOffset.set(0f,0f,0f); }
        } else {
            punchOffset.set(0f,0f,0f);
        }
        target.position.x+=shakeOffset.x+punchOffset.x;
        target.position.y+=shakeOffset.y+punchOffset.y;
        target.position.z+=shakeOffset.z+punchOffset.z;
    }

    private static float hashNoise(int n,int seed){
        int h=n*374761393+seed*668265263;
        h=(h^(h>>>13))*1274126177;
        return (((h^(h>>>16))&0xFFFF)/(float)0xFFFF)*2f-1f;
    }

    private static float noise1(float x,int seed){
        int i=(int)Math.floor(x);
        float f=x-i;
        float u=f*f*(3f-2f*f);
        return Mathf.lerp(hashNoise(i,seed),hashNoise(i+1,seed),u);
    }

    private void applyPlaneLock(){
        if (mode!=Mode.GAME) return;
        if (plane==Plane.XY) target.position.z=planeDepth;
        else if (plane==Plane.ZY) target.position.x=planeDepth;
        else target.position.y=planeDepth;
    }

    private void clampToBounds(){
        if (bounds==null) return;
        target.position.x=Mathf.clamp(target.position.x,bounds.minX,bounds.maxX);
        target.position.y=Mathf.clamp(target.position.y,bounds.minY,bounds.maxY);
        target.position.z=Mathf.clamp(target.position.z,bounds.minZ,bounds.maxZ);
    }

    private float planeDepthFor(org.joml.Vector3f p){
        return plane==Plane.XY?p.z:plane==Plane.ZY?p.x:p.y;
    }

    /** Captures the gameplay plane from the camera's current position. */
    private void captureGamePlaneDepth() { planeDepth = planeDepthFor(target.position); }

    /** Copies public camera state into the renderer's matrix camera. */
    public void applyTo(core.Camera backend) {
        Objects.requireNonNull(backend, "backend");
        backend.position.set(target.position);
        backend.yaw = target.yaw;
        backend.pitch = target.pitch;
        backend.fovDegrees = target.fovDegrees;
        backend.nearPlane = target.nearPlane;
        backend.farPlane = target.farPlane;
    }

    /** Copies legacy editor camera state back into the public view. */
    public void syncFrom(core.Camera backend) {
        Objects.requireNonNull(backend, "backend");
        target.position.set(backend.position);
        target.yaw = backend.yaw;
        target.pitch = backend.pitch;
        target.fovDegrees = backend.fovDegrees;
        target.nearPlane = backend.nearPlane;
        target.farPlane = backend.farPlane;
        if (!planeDepthExplicit) captureGamePlaneDepth();
    }
}
