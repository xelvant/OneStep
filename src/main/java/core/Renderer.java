package core;

import game.BlockBenchLoader;
import game.BlockDefinition;
import game.ecs.AABB;
import game.ecs.Entity;
import game.ecs.EntityKind;
import game.ecs.LightEntity;
import game.ecs.Model;
import game.ecs.Scene;
import game.ecs.Vec3f;
import onestep.core.Config;
import onestep.core.Log;
import onestep.gfx.Light;
import onestep.internal.ShadowCasters;
import onestep.internal.gpu.GpuBuffer;
import onestep.internal.shader.PostChainRuntime;
import onestep.shader.PostChain;
import vulkan.BloomPass;
import vulkan.Buffer;
import vulkan.DescriptorSet;
import vulkan.DescriptorSetsLayout;
import vulkan.GraphicsPipeline;
import vulkan.IblBaker;
import vulkan.ImageBarrier;
import vulkan.LocalShadowMaps;
import vulkan.PlanarReflection;
import vulkan.PostProcessPass;
import vulkan.RenderTarget;
import vulkan.ReflectionProbe;
import vulkan.ShaderManager;
import vulkan.ShadowMap;
import vulkan.TextureAtlas;
import vulkan.VolumetricPass;
import vulkan.WaterPass;
import vulkan.VulkanContext;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.vulkan.KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
import static org.lwjgl.vulkan.VK10.*;

/** Draws the scene from entities; the occupancy grid is never read for rendering. */
public class Renderer {
    private static final int MAX_LIGHTS = 8;
    private static final int MAX_SPOT_LIGHTS = 16;
    private static final int MAX_INSTANCES = 1024;
    private static final int MAX_MATERIALS = 256;
    private static final int CAMERA_UBO_SIZE = 320;
    /** M5 FrameUniforms (globals.glsl). 304 bytes of active data, 320-byte padded allocation. */
    private static final int FRAME_UBO_SIZE = 320;
    /** Dynamic per-material parameter slots (set 1, binding 0), 256-byte aligned. */
    private static final int M5_PARAM_SLOTS = 256;
    private static final int M5_PARAM_STRIDE = 256;
    private static final int VISIBLE_CHUNK_RADIUS = 6;
    private static final Matrix4f CAMERA_UBO_INV_VP_SCRATCH = new Matrix4f();
    private static final float DEFAULT_MOVE_SPEED = 3.5f;
    private static final float MIN_MOVE_SPEED = 0.5f;
    private static final float MAX_MOVE_SPEED = 30f;
    private static final float MOVE_SPEED_PER_WHEEL = 0.5f;
    private static final float MOUSE_LOOK_DEGREES_PER_PIXEL = 0.172f;
    private static final double MAX_WHEEL_STEP = 4.0;
    private static final float EDITOR_PAN_WORLD_PER_PIXEL = 0.01f;
    private static final float EDITOR_PAN_PER_WHEEL = 0.25f;
    private static final float MIN_EDITOR_PAN = 0.25f;
    private static final float MAX_EDITOR_PAN = 8f;
    /** Reused when a local shadow matrix is unavailable; avoids per-frame allocation. */
    private static final Matrix4f IDENTITY_SPOT_MATRIX = new Matrix4f();
    /** Read-only stand-in for unused material slots in writeMaterialData(). */
    private static final Material EMPTY_MATERIAL = new Material();

    private static final float PICKER_W = 300f;
    private static final float PICKER_H = 196f;

    private static Renderer current;

    private Window window;
    private VulkanContext ctx;
    private Camera camera;
    private Input input;
    private Scene scene;
    private Config config = Config.defaults().editorScene();
    private onestep.gfx.Camera publicCamera;

    private final List<GpuModel> models = new ArrayList<>();
    private final Map<String, GpuModel> modelsById = new HashMap<>();
    private final List<Material> materials = new ArrayList<>();
    /** Per-entity transparent draws, sorted back-to-front each frame. model == null means water. */
    private final List<TransparentDraw> transparentDraws = new ArrayList<>();

    // Render-loop scratch. Vulkan copies these arrays during the call, so they are reused.
    private final List<Entity> visibleEntities = new ArrayList<>();
    private final List<String> droppedFilesScratch = new ArrayList<>();
    private final Vec3f cameraPositionScratch = new Vec3f();
    private final long[] descriptorBind = new long[1];
    private final long[] vertexBufferBind = new long[1];
    private static final long[] ZERO_BUFFER_OFFSET = {0};

    private record TransparentDraw(GpuModel model, int instanceIndex,
                                   boolean billboard, float distance) {}

    // Atlases
    private TextureAtlas albedoAtlas;
    private TextureAtlas normalAtlas;
    private TextureAtlas roughnessAtlas;
    private TextureAtlas metallicAtlas;
    private TextureAtlas aoAtlas;
    private static final int ATLAS_TILE_SIZE = 256;

    private final List<Loader.ImageData> albedoImages = new ArrayList<>();
    private final List<Loader.ImageData> normalImages = new ArrayList<>();
    private final List<Loader.ImageData> roughnessImages = new ArrayList<>();
    private final List<Loader.ImageData> metallicImages = new ArrayList<>();
    private final List<Loader.ImageData> aoImages = new ArrayList<>();
    private final Map<String, Integer> albedoPathToTile = new LinkedHashMap<>();
    private final Map<String, Integer> normalPathToTile = new LinkedHashMap<>();
    private final Map<String, Integer> roughnessPathToTile = new LinkedHashMap<>();
    private final Map<String, Integer> metallicPathToTile = new LinkedHashMap<>();
    private final Map<String, Integer> aoPathToTile = new LinkedHashMap<>();

    private enum TextureKind { ALBEDO, NORMAL, ROUGHNESS, METALLIC, AO }

    private ModelManifest modelManifest;
    private final Map<Integer, ModelManifest.Entry> entityToManifestEntry = new HashMap<>();
    private final Map<Integer, float[]> lastManifestTransforms = new HashMap<>();
    private boolean manifestDirty;
    private float lastManifestSave;
    private String importStatus = "";

    // Editor history / clipboard / light marker dragging
    private final EditorHistory history = new EditorHistory();
    private EditorHistory.EntityData clipboardEntity;
    private LightEntity clipboardLight;
    private LightEntity dragLight;
    private int dragMode; // 0 none, 1 source, 2 locator, 3 radius, 4 point intensity
    private Vec3f dragStartWorld;
    private final Vec3f lightDragScratch = new Vec3f();
    private float dragStartRadius;
    private float[] dragStartScreen;
    private float dragWorldPerPixel;
    private boolean dragHistoryActive;
    private Object gizmoLogTarget;
    private Vec3f gizmoLogStart;

    /** Sun intensity; game scenes start at 0 so no implicit sun lights geometry. */
    private float directionalIntensity = 0f;

    /** WASD/space movement speed in world units per second; mouse wheel adjusts it. */
    private float moveSpeed = DEFAULT_MOVE_SPEED;

    /** Inverse-zoom multiplier for Shift+middle editor panning; scrolling out increases it. */
    private float editorPanMultiplier = 1f;

    // Right-click colour picker state
    private boolean colorPickerOpen;
    private LightEntity colorPickerLight;
    private float colorPickerX, colorPickerY;
    private int colorPickerChannel; // 0 none, 1 R, 2 G, 3 B

    // Advanced rendering: shadows, volumetric lighting, water
    private final RenderSettings renderSettings = new RenderSettings();
    private boolean editorInteractionsActive = true;
    private boolean fpsCursorLocked;
    private final onestep.math.Vec3 cameraAxisA = new onestep.math.Vec3();
    private final onestep.math.Vec3 cameraAxisB = new onestep.math.Vec3();
    private boolean probeInitialized;
    private boolean iblReady;
    private int probeFace;

    private IblBaker iblBaker;
    private long iblSampler;

    private ShadowMap shadowMap;
    private GraphicsPipeline shadowPipeline;
    private DescriptorSetsLayout shadowDescLayout;
    private long shadowDescPool;
    private DescriptorSet shadowDescSet;
    private LocalShadowMaps localShadows;
    private int activePointCount;
    private int activeSpotCount;

    private VolumetricPass volumetricPass;
    private ReflectionProbe reflectionProbe;
    private WaterPass waterPass;
    private final DescriptorSet[] probeDescSets = new DescriptorSet[ReflectionProbe.FACES];

    // Planar water reflection: one mirrored camera, one offscreen HDR target.
    private PlanarReflection planarReflection;
    private DescriptorSet reflectionDescSet;
    private final Matrix4f mirrorMatrix = new Matrix4f();
    private final Matrix4f reflectionView = new Matrix4f();
    private final Matrix4f reflectionViewProj = new Matrix4f();
    private final Vector3f mirroredEye = new Vector3f();

    private final Matrix4f lightView = new Matrix4f();
    private final Matrix4f lightProj = new Matrix4f();
    private final Matrix4f lightViewProj = new Matrix4f();
    private final Matrix4f invViewProj = new Matrix4f();
    private final Matrix4f instanceMatrixScratch = new Matrix4f();
    private final Vector3f sunDir = new Vector3f(0.38f, 0.86f, 0.34f).normalize();
    private final Vector3f sunColor = new Vector3f(1f, 1f, 1f);

    // Buffers
    private Buffer cameraUbo;
    /** M5 frame uniforms shared by generated ShaderBuilder shaders (set 0, binding 18). */
    private Buffer frameUbo;
    /** M5 per-material parameters, bound with dynamic offsets at set 1 binding 0. */
    private Buffer m5ParamUbo;

    /** Single owner mapping for m5ParamUbo; Draw3D, Canvas and post stages all write here. */
    private ByteBuffer m5ParamMapped;
    private long m5FrameCounter;
    private Buffer lightUbo;
    private Buffer spotLightSsbo;
    private Buffer instanceSsbo;
    private Buffer materialSsbo;

    // PBR descriptors
    private DescriptorSetsLayout descLayout;
    /** Dedicated dynamic material-parameter layout (set 1) for generated shaders. */
    private DescriptorSetsLayout m5ParamLayout;
    private long descPool;
    private long m5ParamPool;
    private DescriptorSet descSet;

    // Pipelines
    private GraphicsPipeline pipeline;
    private GraphicsPipeline transparentPipeline;
    private GraphicsPipeline billboardTransparentPipeline;
    private GraphicsPipeline compositePipeline;
    private BloomPass bloomPass;
    private PostProcessPass postProcess;
    private final PostProcessPass.Params postParams = new PostProcessPass.Params();
    private EditorUIRenderer ui;
    private GizmoRenderer gizmo;
    private StructureEditor structureEditor;

    // Composite descriptors
    private DescriptorSetsLayout compositeDescLayout;
    private long compositeDescPool;
    private DescriptorSet compositeDescSet;
    private long compositeSampler;
    /** Camera-history UBO for the composite pass's depth-derived motion-blur fallback. */
    private Buffer compositeVelocityUbo;

    /** M5 custom post chain: ping-pong targets + async shader pipelines. */
    private PostChainRuntime postChainRuntime;
    private List<PostChain.Entry> postChainEntries = List.of();
    private boolean postChainActive;

    // Render passes (survive resize)
    private long hdrRenderPass;
    private long glassRenderPass;
    private long compositeRenderPass;

    // Screen-space frosted glass: separate copy of the opaque HDR scene, sampled by
    // the glass pass while the original HDR image is the active colour attachment.
    private DescriptorSetsLayout glassDescLayout;
    private long glassDescPool;
    private DescriptorSet glassDescSet;
    private long glassSampler;

    // Size-dependent
    private RenderTarget hdrTarget;
    private RenderTarget sceneColorTarget;
    private long hdrFramebuffer;
    private long glassFramebuffer;
    private final List<Long> compositeFramebuffers = new ArrayList<>();

    private final Matrix4f viewMatrix = new Matrix4f();
    private final Matrix4f projMatrix = new Matrix4f();
    /** projMatrix with optional TAA sub-pixel jitter; used only for scene rendering. */
    private final Matrix4f renderProjMatrix = new Matrix4f();
    /** Tracks the composite HDR source so toggling TAA rebinds descriptors safely. */
    private boolean compositeTaaInput;
    private final Matrix4f compositeInvViewProj = new Matrix4f();
    private final Matrix4f compositePrevView = new Matrix4f();
    private final Matrix4f compositePrevProj = new Matrix4f();
    private final Matrix4f compositePrevViewProj = new Matrix4f();
    private float time = 0f;

    // One-shot fixed-camera frame capture used by shader behaviour proofs.
    private String captureRequested;
    private GpuBuffer captureBuffer;
    private String capturePath;
    private int captureWidth, captureHeight, captureFence;

    // ------------------------------------------------------------------ setup

    /** Direct/legacy entry point keeps the historical demo editor scene. */
    public void init(Window w) {
        init(w, Config.defaults().editorScene());
    }

    public void init(Window w, Config cfg) {
        current = this;
        this.window = w;
        this.config = cfg == null ? Config.defaults().editorScene() : cfg;
        ctx = new VulkanContext();
        ctx.init(w.handle, config.vsync);

        camera = new Camera();
        // One GLFW callback owner. Game reuses this Input instead of installing a
        // second one that used to overwrite the renderer's callbacks.
        input = new Input(window);
        input.showCursor(config.cursorVisible);
        publicCamera = onestep.gfx.Camera.bind(camera);

        if (config.sceneMode == Config.SceneMode.EDITOR) {
            buildScene();
            onestep.gfx.Scene.bind(scene, "editor_scene");
            new onestep.gfx.RenderFeatures(this).editorDefaults().cursor(config.cursorVisible);
        } else {
            // Blank and imported scenes start empty; nothing is added implicitly.
            // In particular there is no starter sun: explicit Light.sun(...), or a
            // sun stored in an imported scene, is the only way to get directional light.
            directionalIntensity = 0f;
            scene = new Scene();
            onestep.gfx.Scene.bind(scene, config.sceneName);
            if (config.sceneMode == Config.SceneMode.IMPORTED
                    && config.scenePath != null && !config.scenePath.isBlank()) {
                onestep.gfx.Scene.current().load(config.scenePath);
            }
            new onestep.gfx.RenderFeatures(this).minimal().cursor(config.cursorVisible);
        }

        // ---------------------------------------------------------- textures
        // Demo art is only loaded for the legacy editor scene. Blank scenes use
        // neutral atlas tiles so code-created content has something to sample.
        boolean editorAssets = config.sceneMode == Config.SceneMode.EDITOR;
        BlockDefinition blockDef = editorAssets ? BlockDefinition.load("jsons/bricks.json") : null;
        Model treeModel = editorAssets ? BlockBenchLoader.load("jsons/tree.json") : null;
        if (blockDef != null) {
            addBaseTexture(TextureKind.ALBEDO, blockDef.matAlbedoPath, loadOrWhite(blockDef.matAlbedoPath));
            addBaseTexture(TextureKind.NORMAL, blockDef.matNormalPath, loadOrWhite(blockDef.matNormalPath));
            addBaseTexture(TextureKind.ROUGHNESS, blockDef.matRoughnessPath, loadOrWhite(blockDef.matRoughnessPath));
            addBaseTexture(TextureKind.METALLIC, blockDef.matMetallicPath, loadOrWhite(blockDef.matMetallicPath));
            addBaseTexture(TextureKind.AO, blockDef.matAoPath, loadOrWhite(blockDef.matAoPath));
        } else {
            for (TextureKind kind : TextureKind.values()) ensureBlankTile(kind);
        }
        if (treeModel != null) {
            for (String path : treeModel.textures) {
                if (path == null || path.isEmpty()) continue; // blank tile 0 already registered
                if (!albedoPathToTile.containsKey(path)) {
                    albedoPathToTile.put(path, albedoImages.size());
                    albedoImages.add(Loader.loadImage(path));
                }
            }
        }
        rebuildAtlases();

        // ---------------------------------------------------------- materials
        Material brick;
        if (blockDef != null) {
            brick = parseBrickMaterial(blockDef);
        } else {
            brick = new Material();
            brick.name = "neutral";
            brick.albedo = 0;
            brick.normal = 0;
            brick.roughness = 0;
            brick.metallic = 0;
            brick.ao = 0;
            brick.roughnessFactor = 1f;
            brick.albedoFactor = new float[]{1f, 1f, 1f, 1f};
        }
        materials.add(brick); // slot 0

        int[] varToSlot = new int[treeModel == null ? 0 : Math.max(1, treeModel.textureCount())];
        for (int var = 0; var < varToSlot.length; var++) {
            String path = var < treeModel.textures.size() ? treeModel.textures.get(var) : null;
            Material m = new Material();
            m.albedo = tileIndex(TextureKind.ALBEDO, path);
            m.normal = -1;
            m.roughness = 0;
            m.metallic = 0;
            m.ao = 0;
            m.albedoPath = path;
            m.roughnessFactor = 1f;
            m.albedoFactor = var % 2 == 0
                    ? new float[]{0.65f, 0.45f, 0.28f, 1f}
                    : new float[]{0.22f, 0.55f, 0.20f, 1f};
            if (m.albedo >= 0 && m.albedo < albedoImages.size()
                    && imageHasTransparency(albedoImages.get(m.albedo))) {
                m.alphaMode = Material.ALPHA_BLEND;
            }
            varToSlot[var] = materials.size();
            if (materials.size() < MAX_MATERIALS) materials.add(m);
            else varToSlot[var] = 0;
        }

        // ---------------------------------------------------------- models
        String mt = (blockDef != null) ? blockDef.meshType : "block";
        Mesh blockMesh;
        if ("slab".equals(mt)) blockMesh = MeshFactory.createSlab();
        else if ("slope".equals(mt)) blockMesh = MeshFactory.createSlope();
        else if ("sphere".equals(mt)) blockMesh = MeshFactory.createSphere();
        else blockMesh = MeshFactory.createBox(1f, 1f, 1f, 0.5f, 0.5f, 0.5f);

        addModel(GpuModel.fromMesh(ctx.device, ctx.physicalDevice, ctx.commandPool, ctx.graphicsQueue,
                "block", blockMesh));
        if (treeModel != null) {
            GpuModel treeGpu = GpuModel.fromModel(ctx.device, ctx.physicalDevice, ctx.commandPool, ctx.graphicsQueue,
                    "tree", treeModel, varToSlot);
            for (int slot : varToSlot) {
                if (materials.get(slot).alphaMode == Material.ALPHA_BLEND) {
                    treeGpu.transparent = true;
                    break;
                }
            }
            addModel(treeGpu);
        }

        int hostProps = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
        cameraUbo = Buffer.create(ctx.device, ctx.physicalDevice, CAMERA_UBO_SIZE,
                VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, hostProps);
        frameUbo = Buffer.create(ctx.device, ctx.physicalDevice, FRAME_UBO_SIZE,
                VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, hostProps);
        m5ParamUbo = Buffer.create(ctx.device, ctx.physicalDevice,
                (long) M5_PARAM_SLOTS * M5_PARAM_STRIDE,
                VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, hostProps);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.PointerBuffer pp = stack.mallocPointer(1);
            if (vkMapMemory(ctx.device, m5ParamUbo.memory, 0L, m5ParamUbo.size, 0, pp) == VK_SUCCESS) {
                m5ParamMapped = MemoryUtil.memByteBuffer(pp.get(0), (int) Math.min(m5ParamUbo.size, Integer.MAX_VALUE));
            }
        }
        lightUbo = Buffer.create(ctx.device, ctx.physicalDevice, 512, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, hostProps);
        // 128 bytes per spot: 48 bytes of light data + mat4 view-projection + shadow params.
        spotLightSsbo = Buffer.create(ctx.device, ctx.physicalDevice, 128L * MAX_SPOT_LIGHTS,
                VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, hostProps);
        instanceSsbo = Buffer.create(ctx.device, ctx.physicalDevice, 80L * MAX_INSTANCES,
                VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, hostProps);
        materialSsbo = Buffer.create(ctx.device, ctx.physicalDevice, 64L * MAX_MATERIALS,
                VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, hostProps);

        writeMaterialData();
        writeLightData();

        // ---------------------------------------------------------- descriptors
        // One set layout is shared by the PBR, water and reflection-probe draws.
        // Bindings 0/8/11 are UBOs, 1/2/9 are SSBOs, the rest are images.
        descLayout = DescriptorSetsLayout.create(ctx.device, new int[]{
                VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,                  // 0 camera
                VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,                  // 1 instances
                VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,                  // 2 materials
                VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,          // 3 albedo
                VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,          // 4 normal
                VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,          // 5 roughness
                VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,          // 6 metallic
                VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,          // 7 ao
                VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,                  // 8 lights
                VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,                  // 9 spots
                VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,          // 10 shadow map
                VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,                  // 11 water settings
                VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,           // 12 planar reflection
                VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,           // 13 spot shadow array
                VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,           // 14 point shadow cube array
                VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,           // 15 irradiance cube
                VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,           // 16 prefiltered environment
                VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,           // 17 BRDF LUT
                VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER                     // 18 M5 frame uniforms
        }, new int[]{
                VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT,
                VK_SHADER_STAGE_VERTEX_BIT,
                VK_SHADER_STAGE_FRAGMENT_BIT,
                VK_SHADER_STAGE_FRAGMENT_BIT,
                VK_SHADER_STAGE_FRAGMENT_BIT,
                VK_SHADER_STAGE_FRAGMENT_BIT,
                VK_SHADER_STAGE_FRAGMENT_BIT,
                VK_SHADER_STAGE_FRAGMENT_BIT,
                VK_SHADER_STAGE_FRAGMENT_BIT,
                VK_SHADER_STAGE_FRAGMENT_BIT,
                VK_SHADER_STAGE_FRAGMENT_BIT,
                VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT,
                VK_SHADER_STAGE_FRAGMENT_BIT,
                VK_SHADER_STAGE_FRAGMENT_BIT,
                VK_SHADER_STAGE_FRAGMENT_BIT,
                VK_SHADER_STAGE_FRAGMENT_BIT,
                VK_SHADER_STAGE_FRAGMENT_BIT,
                VK_SHADER_STAGE_FRAGMENT_BIT,
                VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT  // 18 frame uniforms
        });

        m5ParamLayout = DescriptorSetsLayout.create(ctx.device, new int[]{
                VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC
        }, new int[]{
                VK_SHADER_STAGE_FRAGMENT_BIT
        });

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(3, stack);
            poolSizes.get(0).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(32);
            poolSizes.get(1).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(32);
            poolSizes.get(2).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(128);
            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .pPoolSizes(poolSizes).maxSets(2 + ReflectionProbe.FACES);
            LongBuffer pPool = stack.mallocLong(1);
            vkCreateDescriptorPool(ctx.device, poolInfo, null, pPool);
            descPool = pPool.get(0);

            VkDescriptorPoolSize.Buffer m5Sizes = VkDescriptorPoolSize.calloc(1, stack);
            m5Sizes.get(0).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC).descriptorCount(M5_PARAM_SLOTS);
            VkDescriptorPoolCreateInfo m5PoolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .pPoolSizes(m5Sizes).maxSets(M5_PARAM_SLOTS);
            LongBuffer pM5Pool = stack.mallocLong(1);
            vkCreateDescriptorPool(ctx.device, m5PoolInfo, null, pM5Pool);
            m5ParamPool = pM5Pool.get(0);
        }

        descSet = DescriptorSet.allocate(ctx.device, descPool, descLayout.layout);
        for (int i = 0; i < ReflectionProbe.FACES; i++) {
            probeDescSets[i] = DescriptorSet.allocate(ctx.device, descPool, descLayout.layout);
        }
        reflectionDescSet = DescriptorSet.allocate(ctx.device, descPool, descLayout.layout);

        createRenderPasses();
        createSizeDependentTargets();

        // M5 custom post chain; a missing/failed runtime simply disables the feature.
        try {
            postChainRuntime = new PostChainRuntime(ctx);
            postChainRuntime.create(ctx.swapChainExtent.width(), ctx.swapChainExtent.height());
        } catch (Throwable t) {
            Log.error("[M5] post-chain runtime unavailable: %s", t.getMessage());
            postChainRuntime = null;
        }

        // Shadow map first: the volumetric pass uses its comparison sampler.
        shadowMap = new ShadowMap();
        shadowMap.create(ctx.device, ctx.physicalDevice);
        // The scene descriptor samples this image even when shadows are toggled off.
        // Put it in shader-read once up front so disabling the sun-shadow pass never
        // leaves a statically bound depth image in UNDEFINED.
        VkCommandBuffer shadowInit = ctx.beginSingleTimeCommands();
        ImageBarrier.transition(shadowInit, shadowMap.image,
                VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0,
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT,
                VK_IMAGE_ASPECT_DEPTH_BIT, 0, 1, 0, 1);
        ctx.endSingleTimeCommands(shadowInit);
        createShadowResources();

        // Point/spot shadows share the sun's depth-only render pass and pipeline.
        localShadows = new LocalShadowMaps();
        localShadows.create(ctx.device, ctx.physicalDevice, shadowMap.renderPass, instanceSsbo,
                ctx.commandPool, ctx.graphicsQueue);

        volumetricPass = new VolumetricPass();
        volumetricPass.create(ctx.device, ctx.physicalDevice, cameraUbo, lightUbo, spotLightSsbo,
                ctx.depthImageView, shadowMap.depthView, shadowMap.sampler,
                localShadows.pointCubeArrayView, localShadows.pointSampler,
                ctx.swapChainExtent.width(), ctx.swapChainExtent.height());

        reflectionProbe = new ReflectionProbe();
        reflectionProbe.create(ctx.device, ctx.physicalDevice, hdrRenderPass);

        createPlanarReflection();

        iblBaker = new IblBaker();
        iblBaker.create(ctx.device, ctx.physicalDevice, ctx.commandPool, ctx.graphicsQueue);
        createReflectionSamplers();

        waterPass = new WaterPass();
        waterPass.create(ctx.device, ctx.physicalDevice, descLayout.layout, hdrRenderPass);
        waterPass.writeSettings(ctx.device, renderSettings.waterSettings, time, reflectionViewProj);

        writeSceneDescriptors(descSet, cameraUbo.buffer, 0,
                planarReflection.view, planarReflection.sampler);
        for (int i = 0; i < ReflectionProbe.FACES; i++) {
            writeSceneDescriptors(probeDescSets[i], reflectionProbe.cameraUbo.buffer,
                    (long) i * ReflectionProbe.CAMERA_UBO_SIZE,
                    albedoAtlas.imageView, albedoAtlas.sampler);
        }
        writeSceneDescriptors(reflectionDescSet, planarReflection.cameraUbo.buffer, 0,
                albedoAtlas.imageView, albedoAtlas.sampler);

        bloomPass = new BloomPass();
        bloomPass.hdrImageView = hdrTarget.imageView;
        bloomPass.create(ctx.device, ctx.physicalDevice, ctx.commandPool, ctx.graphicsQueue);
        bloomPass.resize(ctx.swapChainExtent.width(), ctx.swapChainExtent.height());
        makeBloomResultShaderRead();
        // Feature defaults are applied before the bloom pass exists; sync it now so
        // blank scenes really start with bloom off.
        applyFeatureConstraints();
        onestep.gfx.Effects.applyDeferredState();

        postProcess = new PostProcessPass(ctx);
        postProcess.create(ctx.swapChainExtent.width(), ctx.swapChainExtent.height(),
                instanceSsbo, ctx.depthImage, ctx.depthImageView);
        compositeTaaInput = renderSettings.taa;

        pipeline = GraphicsPipeline.create(ctx.device, hdrRenderPass, descLayout.layout,
                ShaderManager.loadSpv("shaders/vert.spv"), ShaderManager.loadSpv("shaders/frag.spv"), true);

        // Alpha-blended PBR: depth-tested but no depth write, drawn after opaque.
        transparentPipeline = GraphicsPipeline.create(ctx.device, hdrRenderPass, descLayout.layout,
                ShaderManager.loadSpv("shaders/vert.spv"), ShaderManager.loadSpv("shaders/frag.spv"),
                GraphicsPipeline.VertexFormat.PBR, true, false, true,
                VK_COMPARE_OP_LESS, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
        // Billboards always use the camera-facing vertex shader and alpha blending.
        // The shader's forceAlpha push constant makes texture alpha composite even
        // for materials imported as MASK or OPAQUE.
        billboardTransparentPipeline = GraphicsPipeline.create(ctx.device, hdrRenderPass, descLayout.layout,
                ShaderManager.loadSpv("shaders/billboard_vert.spv"), ShaderManager.loadSpv("shaders/frag.spv"),
                GraphicsPipeline.VertexFormat.PBR, true, false, true,
                VK_COMPARE_OP_LESS, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);

        createCompositeResources();
        createGlassResources();
        updateCompositeDescriptor();

        ui = new EditorUIRenderer();
        ui.init(ctx, compositeRenderPass);

        gizmo = new GizmoRenderer();
        gizmo.init(ctx, hdrRenderPass);
        gizmo.setHistoryHooks(new GizmoRenderer.HistoryHooks() {
            @Override public void begin() {
                gizmoLogTarget = gizmo.getSelection();
                gizmoLogStart = positionOf(gizmoLogTarget);
                history.begin(captureHistory());
            }
            @Override public void commit() {
                history.commit(captureHistory());
                logGizmoMove();
            }
        });

        structureEditor = new StructureEditor();
        gizmo.setStructureEditor(structureEditor);

        loadPersistedModels();
        onestep.gfx.Light.applyPendingSun();
    }

    private void addModel(GpuModel model) {
        models.add(model);
        modelsById.put(model.id, model);
    }

    // ------------------------------------------------------- imported assets

    private void addBaseTexture(TextureKind kind, String path, Loader.ImageData image) {
        // Tile 0 is always a kind-specific neutral texture, never a real one.
        ensureBlankTile(kind);
        if (path == null || path.isEmpty()) return;
        Map<String, Integer> map = tileMap(kind);
        List<Loader.ImageData> images = imageList(kind);
        map.put(path, images.size());
        images.add(image);
    }

    private void ensureBlankTile(TextureKind kind) {
        Map<String, Integer> map = tileMap(kind);
        if (map.containsKey("")) return;
        List<Loader.ImageData> images = imageList(kind);
        images.add(blankImage(kind));
        map.put("", 0);
    }

    /** Neutral tile: albedo/roughness/AO white, metallic black, normal = flat. */
    private static Loader.ImageData blankImage(TextureKind kind) {
        Loader.ImageData blank = new Loader.ImageData();
        blank.width = 1;
        blank.height = 1;
        blank.channels = 4;
        blank.pixels = MemoryUtil.memAlloc(4);
        if (kind == TextureKind.NORMAL) {
            blank.pixels.put((byte) 128).put((byte) 128).put((byte) 255).put((byte) 255);
        } else if (kind == TextureKind.METALLIC) {
            blank.pixels.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 255);
        } else {
            blank.pixels.put((byte) 255).put((byte) 255).put((byte) 255).put((byte) 255);
        }
        blank.pixels.flip();
        return blank;
    }

    private Map<String, Integer> tileMap(TextureKind kind) {
        switch (kind) {
            case NORMAL: return normalPathToTile;
            case ROUGHNESS: return roughnessPathToTile;
            case METALLIC: return metallicPathToTile;
            case AO: return aoPathToTile;
            default: return albedoPathToTile;
        }
    }

    private List<Loader.ImageData> imageList(TextureKind kind) {
        switch (kind) {
            case NORMAL: return normalImages;
            case ROUGHNESS: return roughnessImages;
            case METALLIC: return metallicImages;
            case AO: return aoImages;
            default: return albedoImages;
        }
    }

    /** -1 for a normal map means "no normal mapping"; other kinds use blank tile 0. */
    private static int missingTextureTile(TextureKind kind) {
        return kind == TextureKind.NORMAL ? -1 : 0;
    }

    private int tileIndex(TextureKind kind, String path) {
        if (path == null || path.isEmpty()) return missingTextureTile(kind);
        return tileMap(kind).getOrDefault(path, missingTextureTile(kind));
    }

    private int ensureTexture(TextureKind kind, String path) {
        if (path == null || path.isEmpty()) return missingTextureTile(kind);
        Map<String, Integer> map = tileMap(kind);
        Integer existing = map.get(path);
        if (existing != null) return existing;

        try {
            Loader.ImageData image = Loader.loadImage(path);
            int tile = imageList(kind).size();
            imageList(kind).add(image);
            map.put(path, tile);
            return tile;
        } catch (Exception e) {
            System.err.println("Failed to load texture " + path + ": " + e.getMessage());
            return missingTextureTile(kind);
        }
    }

    private TextureAtlas createAtlas(List<Loader.ImageData> images, int format) {
        return TextureAtlas.create(ctx.device, ctx.physicalDevice, ctx.commandPool, ctx.graphicsQueue,
                images, ATLAS_TILE_SIZE, format);
    }

    private void rebuildAtlases() {
        vkDeviceWaitIdle(ctx.device);

        if (albedoAtlas != null) albedoAtlas.destroy(ctx.device);
        if (normalAtlas != null) normalAtlas.destroy(ctx.device);
        if (roughnessAtlas != null) roughnessAtlas.destroy(ctx.device);
        if (metallicAtlas != null) metallicAtlas.destroy(ctx.device);
        if (aoAtlas != null) aoAtlas.destroy(ctx.device);

        // The shader uses one tiles-per-row value for every atlas, so all five
        // atlases must share the same grid size. Pad with each kind's neutral tile.
        int tiles = Math.max(albedoImages.size(),
                Math.max(normalImages.size(),
                        Math.max(roughnessImages.size(),
                                Math.max(metallicImages.size(), aoImages.size()))));
        // Albedo is colour data and must be sRGB-decoded when sampled. Normal,
        // roughness, metallic and AO are linear data; sampling them as sRGB skews
        // normals and scalar PBR factors.
        albedoAtlas = createAtlas(padded(albedoImages, tiles, blankImage(TextureKind.ALBEDO)),
                VK_FORMAT_R8G8B8A8_SRGB);
        normalAtlas = createAtlas(padded(normalImages, tiles, blankImage(TextureKind.NORMAL)),
                VK_FORMAT_R8G8B8A8_UNORM);
        roughnessAtlas = createAtlas(padded(roughnessImages, tiles, blankImage(TextureKind.ROUGHNESS)),
                VK_FORMAT_R8G8B8A8_UNORM);
        metallicAtlas = createAtlas(padded(metallicImages, tiles, blankImage(TextureKind.METALLIC)),
                VK_FORMAT_R8G8B8A8_UNORM);
        aoAtlas = createAtlas(padded(aoImages, tiles, blankImage(TextureKind.AO)),
                VK_FORMAT_R8G8B8A8_UNORM);

        if (descSet != null) updateImageDescriptors();
        if (m5ParamLayout != null) {
            // M5 parameter sets are allocated on demand by custom pipelines.
        }
        if (materialSsbo != null) writeMaterialData();
    }

    private static List<Loader.ImageData> padded(List<Loader.ImageData> images, int count,
                                                 Loader.ImageData padding) {
        List<Loader.ImageData> result = new ArrayList<>(images);
        while (result.size() < count) result.add(padding);
        return result;
    }

    private int allocateMaterialSlot(Material src) {
        Material m = new Material();
        m.name = src.name;
        m.albedoPath = src.albedoPath;
        m.normalPath = src.normalPath;
        m.roughnessPath = src.roughnessPath;
        m.metallicPath = src.metallicPath;
        m.aoPath = src.aoPath;
        m.albedoFactor = src.albedoFactor.clone();
        m.emissiveFactor = src.emissiveFactor.clone();
        m.roughnessFactor = src.roughnessFactor;
        m.metallicFactor = src.metallicFactor;
        m.aoFactor = src.aoFactor;
        m.emissive = src.emissive;
        m.alphaMode = src.alphaMode;
        m.alphaCutoff = src.alphaCutoff;
        m.emissiveStrength = src.emissiveStrength;

        m.albedo = ensureTexture(TextureKind.ALBEDO, src.albedoPath);
        m.normal = ensureTexture(TextureKind.NORMAL, src.normalPath);
        m.roughness = ensureTexture(TextureKind.ROUGHNESS, src.roughnessPath);
        m.metallic = ensureTexture(TextureKind.METALLIC, src.metallicPath);
        m.ao = ensureTexture(TextureKind.AO, src.aoPath);

        // Formats without an explicit alpha mode (OBJ PNG, BlockBench, etc.)
        // still get real alpha compositing when their albedo image has alpha
        // pixels. Only an explicit glTF MASK mode uses discard/cutout.
        if (m.alphaMode == Material.ALPHA_OPAQUE && m.albedo >= 0 && m.albedo < albedoImages.size()
                && imageHasTransparency(albedoImages.get(m.albedo))) {
            m.alphaMode = Material.ALPHA_BLEND;
        }

        // Many GLBs repeat the same material across meshes. Reusing an exact
        // match keeps the 256-slot table from filling with duplicates.
        for (int i = 0; i < materials.size(); i++) {
            if (sameMaterial(materials.get(i), m)) return i;
        }
        if (materials.size() >= MAX_MATERIALS) {
            System.err.println("[Renderer] Material limit reached (" + MAX_MATERIALS
                    + "); reusing slot 0 for " + m.name);
            return 0;
        }
        int slot = materials.size();
        materials.add(m);
        return slot;
    }

    private static boolean imageHasTransparency(Loader.ImageData image) {
        if (image == null || image.pixels == null) return false;
        ByteBuffer pixels = image.pixels;
        for (int i = 3; i < pixels.limit(); i += 4) {
            if ((pixels.get(i) & 0xFF) < 250) return true;
        }
        return false;
    }

    private static boolean sameMaterial(Material a, Material b) {
        return a.alphaMode == b.alphaMode
                && Float.compare(a.alphaCutoff, b.alphaCutoff) == 0
                && Float.compare(a.emissiveStrength, b.emissiveStrength) == 0
                && same(a.albedoPath, b.albedoPath)
                && same(a.normalPath, b.normalPath)
                && same(a.roughnessPath, b.roughnessPath)
                && same(a.metallicPath, b.metallicPath)
                && same(a.aoPath, b.aoPath)
                && java.util.Arrays.equals(a.albedoFactor, b.albedoFactor)
                && java.util.Arrays.equals(a.emissiveFactor, b.emissiveFactor)
                && Float.compare(a.roughnessFactor, b.roughnessFactor) == 0
                && Float.compare(a.metallicFactor, b.metallicFactor) == 0
                && Float.compare(a.aoFactor, b.aoFactor) == 0;
    }

    private static boolean same(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private Entity registerImportedModel(ImportedModel model, ModelManifest.Entry entry,
                                         boolean fromManifest) {
        if (model == null || model.vertices == null || model.indices == null) return null;
        if (modelManifest == null) modelManifest = ModelManifest.load();

        // Multiple manifest instances may share one GPU model (copy / paste / duplicate).
        if (!modelsById.containsKey(model.id)) {
            int materialCount = Math.max(1, model.materials.size());
            int[] materialRemap = new int[materialCount];
            boolean blended = false;
            for (int i = 0; i < materialCount; i++) {
                Material src = i < model.materials.size() ? model.materials.get(i) : new Material();
                int slot = allocateMaterialSlot(src);
                materialRemap[i] = slot;
                if (materials.get(slot).alphaMode == Material.ALPHA_BLEND) blended = true;
            }

            try {
                GpuModel gpu = GpuModel.fromBuffers(ctx.device, ctx.physicalDevice, ctx.commandPool, ctx.graphicsQueue,
                        model.id, model.vertices, model.indices, materialRemap);
                gpu.transparent = blended;
                addModel(gpu);
            } finally {
                // Geometry now lives only on the GPU. Free the staging direct
                // buffers immediately so a large import does not pin memory.
                MemoryUtil.memFree(model.vertices);
                MemoryUtil.memFree(model.indices);
                model.vertices = null;
                model.indices = null;
            }
        }

        if (entry == null) {
            entry = new ModelManifest.Entry();
            entry.id = model.id;
            entry.hash = model.hash;
            entry.format = model.format;
            entry.source = model.sourcePath;
            entry.textures.addAll(model.textureFiles);
        }
        if (!fromManifest && modelManifest.findById(entry.id) == null) {
            modelManifest.entries.add(entry);
        }

        AABB bounds = model.localBounds.isEmpty()
                ? new AABB(-0.5f, -0.5f, -0.5f, 0.5f, 0.5f, 0.5f)
                : model.localBounds;
        Entity e = scene.create(EntityKind.DEAD, model.id, new Vec3f(), bounds);
        e.rotation.set(entry.rotation[0], entry.rotation[1], entry.rotation[2]);
        e.scale.set(entry.scale[0], entry.scale[1], entry.scale[2]);
        e.billboard = entry.billboard;

        Vec3f preferred = new Vec3f(entry.position[0], entry.position[1], entry.position[2]);
        if (!fromManifest && preferred.x == 0f && preferred.y == 0f && preferred.z == 0f) {
            preferred = defaultImportPosition(bounds);
        }
        if (!placeAt(e, preferred)) {
            importStatus = "Imported " + model.id + " but could not find free space";
            return null;
        }

        captureTransform(e, entry);
        entityToManifestEntry.put(e.id, entry);
        manifestDirty = true;
        importStatus = "Imported " + model.id;
        return e;
    }

    private Vec3f defaultImportPosition(AABB bounds) {
        org.joml.Vector3f f = camera.forward();
        Vec3f size = bounds.size();
        Vec3f center = bounds.center();
        float distance = Math.max(6f, Math.max(size.x, Math.max(size.y, size.z)) * 2f);
        float targetY = Math.max(0.5f + size.y * 0.5f, camera.position.y + f.y * distance);
        return new Vec3f(camera.position.x + f.x * distance - center.x,
                targetY - center.y,
                camera.position.z + f.z * distance - center.z);
    }

    private boolean placeAt(Entity e, Vec3f preferred) {
        e.recomputeWorldBounds();
        Vec3f size = e.worldBounds.size();
        float step = Math.max(2f, Math.max(size.x, Math.max(size.y, size.z)) + 0.5f);
        float[][] offsets = {
                {0, 0, 0}, {step, 0, 0}, {-step, 0, 0}, {0, 0, step}, {0, 0, -step},
                {step, 0, step}, {-step, 0, step}, {step, 0, -step}, {-step, 0, -step},
                {0, step, 0}, {step * 2f, 0, 0}, {-step * 2f, 0, 0}
        };
        for (float[] o : offsets) {
            Vec3f p = new Vec3f(preferred.x + o[0], preferred.y + o[1], preferred.z + o[2]);
            if (scene.place(e, p, false)) return true;
        }
        return false;
    }

    private void loadPersistedModels() {
        modelManifest = ModelManifest.load();
        boolean rebuilt = false;
        for (ModelManifest.Entry entry : modelManifest.entries) {
            try {
                ImportedModel model = AssetImporter.loadEntry(entry);
                registerImportedModel(model, entry, true);
                rebuilt = true;
            } catch (OutOfMemoryError e) {
                System.err.println("Not enough memory to restore model " + entry.id);
                System.gc();
            } catch (Exception e) {
                System.err.println("Failed to restore model " + entry.id + ": " + e.getMessage());
            }
        }
        if (rebuilt) {
            rebuildAtlases();
            manifestDirty = false;
            lastManifestSave = time;
        }
    }

    private void processDroppedFiles() {
        List<String> drops = droppedFilesScratch;
        input.drainDroppedFilesInto(drops);
        if (drops.isEmpty()) return;
        recordChange();

        boolean imported = false;
        Entity firstImported = null;
        for (String path : drops) {
            try {
                List<AssetImporter.ImportedAsset> assets = AssetImporter.importPath(path);
                for (AssetImporter.ImportedAsset asset : assets) {
                    if (modelManifest != null && modelManifest.findByHash(asset.entry.hash) != null) {
                        importStatus = "Already imported " + asset.entry.id;
                        continue;
                    }
                    Entity e = registerImportedModel(asset.model, asset.entry, false);
                    if (e != null) {
                        imported = true;
                        if (firstImported == null) firstImported = e;
                    }
                }
            } catch (OutOfMemoryError e) {
                importStatus = "Import failed: not enough memory for this model";
                System.err.println("Import failed for " + path + ": out of memory");
                e.printStackTrace(System.err);
                System.gc();
            } catch (Exception e) {
                importStatus = "Import failed: " + e.getMessage();
                System.err.println("Import failed for " + path + ": " + e.getMessage());
            }
        }
        if (imported) {
            rebuildAtlases();
            syncManifestTransforms();
            if (modelManifest != null) modelManifest.save();
            manifestDirty = false;
            lastManifestSave = time;
            if (firstImported != null && gizmo != null) {
                gizmo.setSelected(firstImported);
                focusSelected();
            }
        }
    }

    private void captureTransform(Entity e, ModelManifest.Entry entry) {
        entry.position = new float[]{e.position.x, e.position.y, e.position.z};
        entry.rotation = new float[]{e.rotation.x, e.rotation.y, e.rotation.z};
        entry.scale = new float[]{e.scale.x, e.scale.y, e.scale.z};
        entry.billboard = e.billboard;
        lastManifestTransforms.put(e.id, transformOf(e));
    }

    private static float[] transformOf(Entity e) {
        return new float[]{
                e.position.x, e.position.y, e.position.z,
                e.rotation.x, e.rotation.y, e.rotation.z,
                e.scale.x, e.scale.y, e.scale.z
        };
    }

    private void syncManifestTransforms() {
        if (modelManifest == null) return;
        boolean changed = false;
        for (Map.Entry<Integer, ModelManifest.Entry> pair : entityToManifestEntry.entrySet()) {
            Entity e = scene.get(pair.getKey());
            if (e == null) continue;
            float[] now = transformOf(e);
            float[] old = lastManifestTransforms.get(e.id);
            ModelManifest.Entry entry = pair.getValue();
            boolean billboardChanged = entry.billboard != e.billboard;
            if (billboardChanged) entry.billboard = e.billboard;
            if (old != null && java.util.Arrays.equals(old, now)) {
                if (billboardChanged) changed = true;
                continue;
            }
            entry.position = new float[]{now[0], now[1], now[2]};
            entry.rotation = new float[]{now[3], now[4], now[5]};
            entry.scale = new float[]{now[6], now[7], now[8]};
            lastManifestTransforms.put(e.id, now);
            changed = true;
        }
        if (changed) manifestDirty = true;
        if (manifestDirty && time - lastManifestSave > 1f) {
            modelManifest.save();
            manifestDirty = false;
            lastManifestSave = time;
        }
    }

    // ------------------------------------------------------- editor history / lights

    private EditorHistory.Snapshot captureHistory() {
        return EditorHistory.capture(scene, modelManifest, entityToManifestEntry, directionalIntensity);
    }

    private void recordChange() {
        history.push(captureHistory());
    }

    private void restoreHistory(EditorHistory.Snapshot snapshot) {
        if (snapshot == null) return;
        scene.clear();
        entityToManifestEntry.clear();
        lastManifestTransforms.clear();
        directionalIntensity = snapshot.directionalIntensity;
        closeColorPicker();

        for (EditorHistory.EntityData d : snapshot.entities) {
            Entity e = Entity.restore(d.id, d.kind, d.modelId);
            e.position.set(d.position);
            e.rotation.set(d.rotation);
            e.scale.set(d.scale);
            e.visible = d.visible;
            e.billboard = d.billboard;
            e.collision = d.collision;
            e.updater = d.updater;
            e.setLocalBounds(d.localBounds);
            scene.add(e);
        }
        for (LightEntity l : snapshot.lights) scene.addLight(l.copy());

        if (modelManifest == null) modelManifest = new ModelManifest();
        modelManifest.entries.clear();
        for (ModelManifest.Entry e : snapshot.manifest) modelManifest.entries.add(e.copy());
        for (Map.Entry<Integer, ModelManifest.Entry> pair : snapshot.entityEntries.entrySet()) {
            Entity e = scene.get(pair.getKey());
            if (e == null) continue;
            ModelManifest.Entry copy = pair.getValue().copy();
            entityToManifestEntry.put(pair.getKey(), copy);
            captureTransform(e, copy);
        }
        gizmo.setSelected(null);
        manifestDirty = true;
        importStatus = "Undo";
    }

    private void undoLastChange() {
        EditorHistory.Snapshot snapshot = history.undo();
        if (snapshot == null) {
            importStatus = "Nothing to undo";
            return;
        }
        restoreHistory(snapshot);
    }

    private void toggleBillboard(Entity e) {
        history.begin(captureHistory());
        e.billboard = !e.billboard;
        syncManifestTransforms();
        history.commit(captureHistory());
        importStatus = "Entity #" + e.id + " billboard " + onOff(e.billboard);
    }

    private void deleteSelected() {
        StructureGizmo structure = structureEditor.selected();
        if (structure != null && gizmo.getSelection() == null) {
            structureEditor.deleteSelected();
            importStatus = structureEditor.status();
            return;
        }
        Object selected = gizmo.getSelection();
        if (selected == null) return;
        recordChange();
        if (selected instanceof Entity e) {
            ModelManifest.Entry entry = entityToManifestEntry.remove(e.id);
            if (entry != null && modelManifest != null) modelManifest.entries.remove(entry);
            lastManifestTransforms.remove(e.id);
            scene.remove(e);
            importStatus = "Deleted entity #" + e.id;
        } else if (selected instanceof LightEntity l) {
            scene.removeLight(l);
            importStatus = "Deleted " + (l.isSpot() ? "spotlight" : "point light");
        } else if (selected instanceof StructureGizmo) {
            structureEditor.deleteSelected();
            importStatus = structureEditor.status();
        }
        if (selected instanceof StructureGizmo) structureEditor.select(null);
        gizmo.setSelected(null);
    }

    private void copySelected() {
        Object selected = gizmo.getSelection();
        clipboardEntity = null;
        clipboardLight = null;
        if (selected instanceof Entity e) {
            clipboardEntity = new EditorHistory.EntityData(e);
            importStatus = "Copied entity #" + e.id;
        } else if (selected instanceof LightEntity l) {
            clipboardLight = l.copy();
            importStatus = "Copied " + (l.isSpot() ? "spotlight" : "point light");
        }
    }

    private void pasteAtOrigin(boolean preferSelection) {
        Object source = preferSelection ? gizmo.getSelection() : null;
        if (source == null) source = clipboardEntity != null ? clipboardEntity : clipboardLight;

        if (source instanceof Entity e) source = new EditorHistory.EntityData(e);
        if (source instanceof EditorHistory.EntityData d) {
            recordChange();
            ModelManifest.Entry originalEntry = entityToManifestEntry.get(d.id);
            Entity copy = scene.create(d.kind, d.modelId, new Vec3f(), d.localBounds);
            copy.rotation.set(d.rotation);
            copy.scale.set(d.scale);
            copy.billboard = d.billboard;
            copy.collision = d.collision;
            copy.updater = d.updater;
            Vec3f size = d.localBounds.size();
            boolean snap = size.x <= 1.01f && size.y <= 1.01f && size.z <= 1.01f;
            if (!placeAt(copy, new Vec3f()) && !scene.place(copy, new Vec3f(), snap)) {
                importStatus = "Paste failed: no free space";
                return;
            }
            if (originalEntry != null && modelManifest != null) {
                ModelManifest.Entry copyEntry = originalEntry.copy();
                copyEntry.position = new float[]{0f, 0f, 0f};
                modelManifest.entries.add(copyEntry);
                entityToManifestEntry.put(copy.id, copyEntry);
                captureTransform(copy, copyEntry);
                manifestDirty = true;
            }
            gizmo.setSelected(copy);
            importStatus = "Pasted at origin";
            return;
        }
        if (source instanceof LightEntity l) {
            recordChange();
            LightEntity copy = l.copy();
            copy.position.set(0f, l.isSpot() ? 6f : 2f, 0f);
            if (copy.isSpot()) {
                copy.locator.set(0f, -2f, 0f);
                copy.recomputeSpot();
            }
            scene.addLight(copy);
            gizmo.setSelected(copy);
            importStatus = "Pasted " + (copy.isSpot() ? "spotlight" : "point light") + " at origin";
        }
    }

    private void spawnPointLight() {
        int count = 0;
        for (LightEntity l : scene.getLights()) if (l.enabled) count++;
        if (count >= MAX_LIGHTS) {
            importStatus = "Point light limit reached (" + MAX_LIGHTS + ")";
            return;
        }
        recordChange();
        Vec3f p = spawnPosition();
        LightEntity light = LightEntity.point(p, 1f, 0.65f, 0.32f, 14f, 45f);
        scene.addLight(light);
        gizmo.setSelected(light);
        importStatus = "Spawned point light #" + p.x + "," + p.y + "," + p.z;
    }

    private void spawnSpotlight() {
        if (scene.getSpotLights().size() >= MAX_SPOT_LIGHTS) {
            importStatus = "Spotlight limit reached (" + MAX_SPOT_LIGHTS + ")";
            return;
        }
        recordChange();
        Vec3f p = spawnPosition();
        LightEntity light = LightEntity.spot(p, 1f, 0.95f, 0.9f, 18f, 90f);
        light.locator.set(p.x, p.y - 8f, p.z);
        light.locatorRadius = 1.5f;
        light.recomputeSpot();
        scene.addLight(light);
        gizmo.setSelected(light);
        importStatus = "Spawned spotlight";
    }

    private void spawnStructureGizmo() {
        recordChange();
        StructureGizmo g = structureEditor.spawn(camera);
        gizmo.setSelected(null);
        importStatus = "Spawned structure wireframe " + g.name();
    }

    private Vec3f spawnPosition() {
        org.joml.Vector3f f = camera.forward();
        float distance = 6f;
        return new Vec3f(camera.position.x + f.x * distance,
                Math.max(1f, camera.position.y + f.y * distance),
                camera.position.z + f.z * distance);
    }

    private void handleEditorShortcuts() {
        boolean ctrl = input.isControlDown();
        if (ctrl && input.wasKeyPressed(GLFW_KEY_Z)) {
            undoLastChange();
        } else if (ctrl && input.wasKeyPressed(GLFW_KEY_C)) {
            copySelected();
        } else if (ctrl && input.wasKeyPressed(GLFW_KEY_V)) {
            pasteAtOrigin(false);
        } else if (ctrl && input.wasKeyPressed(GLFW_KEY_D)) {
            pasteAtOrigin(true);
        } else if (!ctrl && (input.wasKeyPressed(GLFW_KEY_DELETE)
                || input.wasKeyPressed(GLFW_KEY_BACKSPACE))) {
            deleteSelected();
        }

        if (input.wasKeyPressed(GLFW_KEY_COMMA)) {
            float next = Math.max(0f, directionalIntensity - 0.1f);
            if (next != directionalIntensity) {
                recordChange();
                directionalIntensity = next;
                importStatus = "Sun intensity " + f2(directionalIntensity);
            }
        }
        if (input.wasKeyPressed(GLFW_KEY_PERIOD)) {
            float next = Math.min(5f, directionalIntensity + 0.1f);
            if (next != directionalIntensity) {
                recordChange();
                directionalIntensity = next;
                importStatus = "Sun intensity " + f2(directionalIntensity);
            }
        }
    }

    private void beginLightDrag(int mode, LightEntity light, float[] screen, Vec3f world,
                                float radius) {
        dragMode = mode;
        dragLight = light;
        dragStartScreen = screen;
        dragStartWorld = world == null ? null : world.copy();
        dragStartRadius = radius;
        float distance = (float) Math.sqrt(
                Math.pow(camera.position.x - light.position.x, 2)
                        + Math.pow(camera.position.y - light.position.y, 2)
                        + Math.pow(camera.position.z - light.position.z, 2));
        dragWorldPerPixel = 2f * distance * (float) Math.tan(Math.toRadians(camera.fovDegrees) * 0.5f)
                / Math.max(1f, ctx.swapChainExtent.height());
        history.begin(captureHistory());
        dragHistoryActive = true;
    }

    private void finishLightDrag(boolean cancelled) {
        if (dragLight != null && cancelled) {
            if (dragMode == 3) dragLight.locatorRadius = dragStartRadius;
            if (dragMode == 4) dragLight.intensity = dragStartRadius;
            if (dragMode == 1) dragLight.position.set(dragStartWorld);
            if (dragMode == 2) dragLight.locator.set(dragStartWorld);
            dragLight.recomputeSpot();
        }
        if (dragHistoryActive) history.commit(captureHistory());
        if (dragLight != null) syncPublicLight(dragLight);
        if (!cancelled && dragLight != null) {
            if (dragStartWorld != null && (dragMode == 1 || dragMode == 2)) {
                Vec3f p = dragMode == 1 ? dragLight.position : dragLight.locator;
                if (!samePosition(p, dragStartWorld)) {
                    String name = (dragLight.isSpot() ? "spotlight" : "point light")
                            + (dragMode == 2 ? " focus" : "");
                    Log.info("Moved %s to new Vec3(%.4ff, %.4ff, %.4ff)", name, p.x, p.y, p.z);
                }
            }
            importStatus = "Moved " + (dragLight.isSpot() ? "spotlight" : "point light");
        }
        dragMode = 0;
        dragLight = null;
        dragStartWorld = null;
        dragStartScreen = null;
        dragHistoryActive = false;
    }

    private Vec3f positionOf(Object target) {
        if (target instanceof Entity e) return e.position.copy();
        if (target instanceof LightEntity l) {
            return (gizmo != null && gizmo.getLocatorTarget() == l ? l.locator : l.position).copy();
        }
        if (target instanceof StructureGizmo s) return s.center(new Vec3f());
        return null;
    }

    private void logGizmoMove() {
        Vec3f now = positionOf(gizmoLogTarget);
        if (gizmoLogStart != null && now != null && !samePosition(now, gizmoLogStart)) {
            Log.info("Moved %s to new Vec3(%.4ff, %.4ff, %.4ff)",
                    gizmoTargetName(gizmoLogTarget), now.x, now.y, now.z);
        }
        gizmoLogTarget = null;
        gizmoLogStart = null;
    }

    private String gizmoTargetName(Object target) {
        if (target instanceof Entity e) return "entity #" + e.id;
        if (target instanceof LightEntity l) {
            return (l.isSpot() ? "spotlight" : "point light")
                    + (gizmo != null && gizmo.getLocatorTarget() == l ? " focus" : "");
        }
        if (target instanceof StructureGizmo s) return "structure " + s.name();
        return "object";
    }

    private static boolean samePosition(Vec3f a, Vec3f b) {
        return a == b || (a != null && b != null
                && Math.abs(a.x - b.x) < 1e-5f
                && Math.abs(a.y - b.y) < 1e-5f
                && Math.abs(a.z - b.z) < 1e-5f);
    }

    /** Copies an editor-driven backend edit back before the next public scene update. */
    private void syncPublicLight(LightEntity entity) {
        if (entity == null) return;
        Light descriptor = Light.of(entity);
        if (descriptor != null) descriptor.syncFromBackend();
    }

    private void handleLightMarkerInteraction(int width, int height, boolean overGui) {
        if (dragLight == null && overGui) return;
        if (dragLight != null) {
            if (input.wasClicked(GLFW_MOUSE_BUTTON_RIGHT) || input.wasKeyPressed(GLFW_KEY_ESCAPE)) {
                finishLightDrag(true);
                return;
            }
            if (!input.isMouseDown(GLFW_MOUSE_BUTTON_LEFT)) {
                finishLightDrag(false);
                return;
            }
            float dx = (float) (input.mouseX - dragStartScreen[0]) * dragWorldPerPixel;
            float dy = (float) (input.mouseY - dragStartScreen[1]) * dragWorldPerPixel;
            if (dragMode == 3 || dragMode == 4) {
                float px = (float) input.mouseX - dragStartScreen[0];
                float py = (float) input.mouseY - dragStartScreen[1];
                float screenDist = (float) Math.sqrt(px * px + py * py);
                float scaled = screenDist * dragStartRadius / Math.max(1f, dragStartScreen[2]);
                if (dragMode == 3) dragLight.locatorRadius = Math.max(0.1f, scaled);
                else dragLight.intensity = Math.max(0.5f, Math.min(120f, scaled));
            } else {
                org.joml.Vector3f right = camera.right();
                org.joml.Vector3f up = camera.up();
                Vec3f base = dragStartWorld;
                Vec3f next = lightDragScratch.set(base.x + right.x * dx - up.x * dy,
                        base.y + right.y * dx - up.y * dy,
                        base.z + right.z * dx - up.z * dy);
                if (dragMode == 1) dragLight.position.set(next);
                else dragLight.locator.set(next);
            }
            dragLight.recomputeSpot();
            syncPublicLight(dragLight);
            input.consumeClick(GLFW_MOUSE_BUTTON_LEFT);
            return;
        }

        float mx = (float) input.mouseX, my = (float) input.mouseY;
        if (input.wasClicked(GLFW_MOUSE_BUTTON_RIGHT)) {
            Matrix4f view = camera.view(new Matrix4f());
            Matrix4f proj = camera.projection(new Matrix4f(), (float) width / Math.max(1, height));
            List<LightEntity> spots = scene.getSpotLights();
            for (int i = spots.size() - 1; i >= 0; i--) {
                LightEntity light = spots.get(i);
                float[] source = projectWorld(light.position, view, proj, width, height);
                float[] focus = projectWorld(light.locator, view, proj, width, height);
                if ((source != null && dist(mx, my, source[0], source[1]) <= 12f)
                        || (focus != null && dist(mx, my, focus[0], focus[1]) <= 12f)) {
                    gizmo.setSelected(light);
                    openColorPicker(light);
                    input.consumeClick(GLFW_MOUSE_BUTTON_RIGHT);
                    return;
                }
            }
            for (int i = scene.getLights().size() - 1; i >= 0; i--) {
                LightEntity light = scene.getLights().get(i);
                float[] source = projectWorld(light.position, view, proj, width, height);
                if (source != null && dist(mx, my, source[0], source[1]) <= 12f) {
                    gizmo.setSelected(light);
                    openColorPicker(light);
                    input.consumeClick(GLFW_MOUSE_BUTTON_RIGHT);
                    return;
                }
            }
        }

        if (!input.wasClicked(GLFW_MOUSE_BUTTON_LEFT)) return;
        Matrix4f view = camera.view(new Matrix4f());
        Matrix4f proj = camera.projection(new Matrix4f(), (float) width / Math.max(1, height));

        List<LightEntity> spots = scene.getSpotLights();
        for (int i = spots.size() - 1; i >= 0; i--) {
            LightEntity light = spots.get(i);
            float[] loc = projectWorld(light.locator, view, proj, width, height);
            if (loc != null) {
                float outer = locatorRadiusScreenPx(light, view, proj, width, height);
                float d = dist((float) input.mouseX, (float) input.mouseY, loc[0], loc[1]);
                if (outer > 2f && Math.abs(d - outer) <= 6f) {
                    gizmo.setSelected(light);
                    beginLightDrag(3, light, new float[]{loc[0], loc[1], outer}, null, light.locatorRadius);
                    input.consumeClick(GLFW_MOUSE_BUTTON_LEFT);
                    return;
                }
                if (d <= 11f) {
                    gizmo.setSelected(light);
                    gizmo.setLocatorTarget(light);
                    beginLightDrag(2, light, new float[]{loc[0], loc[1], 1f}, light.locator, light.locatorRadius);
                    input.consumeClick(GLFW_MOUSE_BUTTON_LEFT);
                    return;
                }
            }
            float[] source = projectWorld(light.position, view, proj, width, height);
            if (source != null && dist((float) input.mouseX, (float) input.mouseY, source[0], source[1]) <= 11f) {
                gizmo.setSelected(light);
                beginLightDrag(1, light, source, light.position, light.locatorRadius);
                input.consumeClick(GLFW_MOUSE_BUTTON_LEFT);
                return;
            }
        }

        for (int i = scene.getLights().size() - 1; i >= 0; i--) {
            LightEntity light = scene.getLights().get(i);
            float[] source = projectWorld(light.position, view, proj, width, height);
            if (source == null) continue;
            float ring = pointIntensityScreenRadius(light);
            float d = dist(mx, my, source[0], source[1]);
            if (ring > 12f && Math.abs(d - ring) <= 6f) {
                gizmo.setSelected(light);
                beginLightDrag(4, light, new float[]{source[0], source[1], ring}, null, light.intensity);
                input.consumeClick(GLFW_MOUSE_BUTTON_LEFT);
                return;
            }
            if (d <= 11f) {
                gizmo.setSelected(light);
                beginLightDrag(1, light, source, light.position, 0f);
                input.consumeClick(GLFW_MOUSE_BUTTON_LEFT);
                return;
            }
        }
    }

    private static float dist(float ax, float ay, float bx, float by) {
        float dx = ax - bx, dy = ay - by;
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    private float[] projectWorld(Vec3f world, Matrix4f view, Matrix4f proj, int width, int height) {
        Vector4f clip = new Vector4f(world.x, world.y, world.z, 1f).mul(view).mul(proj);
        if (clip.w <= 0.0001f) return null;
        float z = clip.z / clip.w;
        if (z < 0f || z > 1f) return null;
        return new float[]{(clip.x / clip.w * 0.5f + 0.5f) * width,
                           (clip.y / clip.w * 0.5f + 0.5f) * height};
    }

    private float locatorRadiusScreenPx(LightEntity light, Matrix4f view, Matrix4f proj,
                                         int width, int height) {
        org.joml.Vector3f right = camera.right();
        Vec3f offset = new Vec3f(light.locator.x + right.x * light.locatorRadius,
                                 light.locator.y + right.y * light.locatorRadius,
                                 light.locator.z + right.z * light.locatorRadius);
        float[] center = projectWorld(light.locator, view, proj, width, height);
        float[] edge = projectWorld(offset, view, proj, width, height);
        if (center == null || edge == null) return 14.4f;
        return Math.max(3f, dist(center[0], center[1], edge[0], edge[1]));
    }

    /** Screen radius of a point light's draggable intensity ring. */
    private static float pointIntensityScreenRadius(LightEntity light) {
        return 14f + Math.max(0f, light.intensity) * 0.4f;
    }

    private void drawLightMarkers() {
        int width = ctx.swapChainExtent.width();
        int height = Math.max(1, ctx.swapChainExtent.height());
        Matrix4f view = camera.view(new Matrix4f());
        Matrix4f proj = camera.projection(new Matrix4f(), (float) width / height);

        for (LightEntity light : scene.getLights()) {
            float[] s = projectWorld(light.position, view, proj, width, height);
            if (s == null) continue;
            boolean selected = gizmo.getSelection() == light;
            float ring = pointIntensityScreenRadius(light);
            ui.drawRing(s[0], s[1], ring, 1.2f,
                        light.colorR, light.colorG, light.colorB, selected ? 0.85f : 0.5f);
            drawLightCircle(s, light, 8f, selected);
        }
        for (LightEntity light : scene.getSpotLights()) {
            float[] src = projectWorld(light.position, view, proj, width, height);
            float[] loc = projectWorld(light.locator, view, proj, width, height);
            if (src == null || loc == null) continue;
            boolean selected = gizmo.getSelection() == light;
            drawLightCircle(src, light, 8f, selected);
            float alpha = selected && dragLight == null ? 0.9f : 0.65f;
            ui.drawCircle(loc[0], loc[1], 8f, light.colorR, light.colorG, light.colorB, alpha);
            ui.drawRing(loc[0], loc[1], 8f, 1.5f, 0.12f, 0.15f, 0.2f, 0.95f);

            float outer = locatorRadiusScreenPx(light, view, proj, width, height);
            if (outer > 2f) {
                ui.drawRing(loc[0], loc[1], outer, 1.2f,
                            light.colorR, light.colorG, light.colorB, 0.75f);
                float dx = loc[0] - src[0], dy = loc[1] - src[1];
                float len = (float) Math.sqrt(dx * dx + dy * dy);
                if (len > 1f) {
                    float nx = -dy / len, ny = dx / len;
                    ui.drawLine(src[0] + nx * 8f, src[1] + ny * 8f,
                                loc[0] + nx * outer, loc[1] + ny * outer,
                                1f, light.colorR, light.colorG, light.colorB, 0.4f);
                    ui.drawLine(src[0] - nx * 8f, src[1] - ny * 8f,
                                loc[0] - nx * outer, loc[1] - ny * outer,
                                1f, light.colorR, light.colorG, light.colorB, 0.4f);
                }
            }
            if (selected) {
                ui.drawRing(src[0], src[1], 12f, 1.5f, 0.35f, 0.85f, 1f, 0.95f);
            }
        }
    }

    private void drawLightCircle(float[] screen, LightEntity light, float radius,
                                 boolean selected) {
        ui.drawCircle(screen[0], screen[1], radius, light.colorR, light.colorG, light.colorB, 0.9f);
        ui.drawRing(screen[0], screen[1], radius, 1.5f, 0.1f, 0.12f, 0.16f, 0.95f);
        if (selected) {
            ui.drawRing(screen[0], screen[1], radius + 4f, 1.5f, 0.35f, 0.85f, 1f, 0.95f);
        }
    }

    // ------------------------------------------------------------ color picker

    private void openColorPicker(LightEntity light) {
        if (light == null) return;
        recordChange();
        colorPickerLight = light;
        colorPickerOpen = true;
        colorPickerChannel = 0;
        float w = ctx.swapChainExtent.width();
        float h = Math.max(1f, ctx.swapChainExtent.height());
        colorPickerX = Math.max(12f, Math.min((float) input.mouseX - PICKER_W * 0.5f, w - PICKER_W - 12f));
        colorPickerY = Math.max(12f, Math.min((float) input.mouseY - PICKER_H * 0.5f, h - PICKER_H - 12f));
        importStatus = "Editing " + (light.isSpot() ? "spotlight" : "point light") + " color";
    }

    private void closeColorPicker() {
        colorPickerOpen = false;
        colorPickerLight = null;
        colorPickerChannel = 0;
    }

    private boolean pickerContains(float x, float y) {
        return colorPickerOpen && x >= colorPickerX && x <= colorPickerX + PICKER_W
                && y >= colorPickerY && y <= colorPickerY + PICKER_H;
    }

    private static boolean inRect(float x, float y, float rx, float ry, float rw, float rh) {
        return x >= rx && x <= rx + rw && y >= ry && y <= ry + rh;
    }

    private static float pickerSliderX(float panelX) { return panelX + 70f; }
    private static float pickerSliderW() { return 190f; }
    private static float pickerSliderY(float panelY, int channel) {
        return panelY + 82f + (channel - 1) * 30f;
    }

    /** Handles picker input. Returns true when the event was consumed by the picker. */
    private boolean updateColorPicker() {
        if (!colorPickerOpen || colorPickerLight == null) return false;
        float mx = (float) input.mouseX, my = (float) input.mouseY;

        if (input.wasKeyPressed(GLFW_KEY_ESCAPE)) {
            closeColorPicker();
            return true;
        }
        if (input.wasClicked(GLFW_MOUSE_BUTTON_RIGHT)) {
            closeColorPicker();
            input.consumeClick(GLFW_MOUSE_BUTTON_RIGHT);
            return true;
        }

        if (input.wasClicked(GLFW_MOUSE_BUTTON_LEFT)) {
            if (inRect(mx, my, colorPickerX + PICKER_W - 30f, colorPickerY + 8f, 22f, 20f)) {
                closeColorPicker();
                input.consumeClick(GLFW_MOUSE_BUTTON_LEFT);
                return true;
            }
            int hit = 0;
            for (int ch = 1; ch <= 3; ch++) {
                if (mx >= pickerSliderX(colorPickerX)
                        && mx <= pickerSliderX(colorPickerX) + pickerSliderW()
                        && Math.abs(my - pickerSliderY(colorPickerY, ch)) <= 10f) {
                    hit = ch;
                    break;
                }
            }
            if (hit > 0) {
                colorPickerChannel = hit;
                applyPickerChannel(mx);
                input.consumeClick(GLFW_MOUSE_BUTTON_LEFT);
                return true;
            }
            if (!pickerContains(mx, my)) {
                closeColorPicker();
                return false;
            }
            input.consumeClick(GLFW_MOUSE_BUTTON_LEFT);
            return true;
        }

        if (input.isMouseDown(GLFW_MOUSE_BUTTON_LEFT) && colorPickerChannel > 0) {
            applyPickerChannel(mx);
            return true;
        }
        if (!input.isMouseDown(GLFW_MOUSE_BUTTON_LEFT)) colorPickerChannel = 0;
        return false;
    }

    private void applyPickerChannel(float mouseX) {
        float t = Math.max(0f, Math.min(1f,
                (mouseX - pickerSliderX(colorPickerX)) / pickerSliderW()));
        if (colorPickerChannel == 1) colorPickerLight.colorR = t;
        else if (colorPickerChannel == 2) colorPickerLight.colorG = t;
        else if (colorPickerChannel == 3) colorPickerLight.colorB = t;
        syncPublicLight(colorPickerLight);
    }

    private void drawColorPicker() {
        if (!colorPickerOpen || colorPickerLight == null) return;
        float x = colorPickerX, y = colorPickerY;
        ui.drawRect(x, y, PICKER_W, PICKER_H, 0.05f, 0.06f, 0.10f, 0.97f);
        ui.drawRectOutline(x, y, PICKER_W, PICKER_H, 1.5f, 0.30f, 0.42f, 0.60f, 1f);
        ui.drawText((colorPickerLight.isSpot() ? "Spotlight" : "Point light") + " color",
                x + 12f, y + 10f, 15f, 0.95f, 0.96f, 1f, 1f);
        ui.button(input, "X", x + PICKER_W - 30f, y + 8f, 22f, 20f);

        ui.drawRect(x + 12f, y + 38f, PICKER_W - 24f, 30f,
                    colorPickerLight.colorR, colorPickerLight.colorG, colorPickerLight.colorB, 1f);
        ui.drawRectOutline(x + 12f, y + 38f, PICKER_W - 24f, 30f,
                           1f, 0.15f, 0.18f, 0.24f, 1f);

        float sx = pickerSliderX(x), sw = pickerSliderW();
        String[] names = {"R", "G", "B"};
        float[] values = {colorPickerLight.colorR, colorPickerLight.colorG, colorPickerLight.colorB};
        float[] colors = {1f, 0.3f, 0.3f, 0.3f, 1f, 0.3f, 0.3f, 0.3f, 1f};
        for (int ch = 1; ch <= 3; ch++) {
            float sy = pickerSliderY(y, ch);
            ui.drawText(names[ch - 1], x + 12f, sy - 8f, 14f,
                        colors[(ch - 1) * 3], colors[(ch - 1) * 3 + 1], colors[(ch - 1) * 3 + 2], 1f);
            ui.drawRect(sx, sy - 4f, sw, 8f, 0.10f, 0.12f, 0.17f, 1f);
            ui.drawRect(sx, sy - 4f, sw * values[ch - 1], 8f,
                        colors[(ch - 1) * 3], colors[(ch - 1) * 3 + 1], colors[(ch - 1) * 3 + 2], 0.95f);
            ui.drawRect(sx + sw * values[ch - 1] - 2f, sy - 7f, 4f, 14f, 0.95f, 0.95f, 1f, 1f);
            ui.drawText(f2(values[ch - 1]), x + PICKER_W - 33f, sy - 8f, 12f,
                        0.85f, 0.9f, 1f, 1f);
        }
        ui.drawText("Drag a bar - right click / ESC to close", x + 12f, y + PICKER_H - 20f, 11f,
                    0.6f, 0.66f, 0.78f, 1f);
    }

    private Loader.ImageData loadOrWhite(String path) {
        return path == null ? whiteImage() : Loader.loadImage(path);
    }

    private static Loader.ImageData whiteImage() {
        Loader.ImageData white = new Loader.ImageData();
        white.width = 1;
        white.height = 1;
        white.channels = 4;
        white.pixels = MemoryUtil.memAlloc(4);
        white.pixels.put((byte) 255).put((byte) 255).put((byte) 255).put((byte) 255).flip();
        return white;
    }

    private Material parseBrickMaterial(BlockDefinition bd) {
        Material m = new Material();
        try {
            Map<String, Object> obj = core.Json.parseObject(core.Json.readResource("jsons/bricks.json"));
            if (obj.containsKey("material")) {
                @SuppressWarnings("unchecked")
                Map<String, Object> jm = (Map<String, Object>) obj.get("material");
                m.albedo = tileIndex(TextureKind.ALBEDO, bd.matAlbedoPath);
                m.normal = tileIndex(TextureKind.NORMAL, bd.matNormalPath);
                m.roughness = tileIndex(TextureKind.ROUGHNESS, bd.matRoughnessPath);
                m.metallic = tileIndex(TextureKind.METALLIC, bd.matMetallicPath);
                m.ao = tileIndex(TextureKind.AO, bd.matAoPath);
                if (jm.containsKey("albedoFactor")) {
                    @SuppressWarnings("unchecked")
                    List<Object> af = (List<Object>) jm.get("albedoFactor");
                    for (int i = 0; i < 4; i++) m.albedoFactor[i] = ((Number) af.get(i)).floatValue();
                }
                m.roughnessFactor = ((Number) jm.getOrDefault("roughnessFactor", 1.0)).floatValue();
                m.metallicFactor = ((Number) jm.getOrDefault("metallicFactor", 0.0)).floatValue();
                m.aoFactor = ((Number) jm.getOrDefault("aoFactor", 1.0)).floatValue();
            }
        } catch (Exception e) {
            System.err.println("Material load error: " + e);
        }
        return m;
    }

    private void buildScene() {
        scene = new Scene();

        // Small editor starter layout: static JSON block geometry plus the BlockBench tree.
        // Occupancy validation stays active so snapping/placement can be exercised immediately.
        for (int i = 0; i < 3; i++) {
            Entity block = scene.create(EntityKind.DEAD, "block", new Vec3f(),
                    new AABB(0f, 0f, 0f, 1f, 1f, 1f));
            scene.place(block, new Vec3f(-2f + i, 0f, -2f), true);
        }

        Model tree = BlockBenchLoader.load("jsons/tree.json");
        Entity treeEntity = scene.create(EntityKind.DEAD, "tree", new Vec3f(), tree.localBounds);
        scene.place(treeEntity, new Vec3f(8f, 0f, 3.2f), false);

        directionalIntensity = 1.15f;

        // Warm key, cool rim and accents. Intensities are high because the PBR shader
        // uses physically-correct inverse-square falloff.
        scene.addLight(new LightEntity(new Vec3f(-3f, 3.5f, 2.5f), 1f, 0.58f, 0.3f, 20f, 70f));
        scene.addLight(new LightEntity(new Vec3f(4f, 4f, -2f), 0.28f, 0.6f, 1f, 20f, 64f));
        scene.addLight(new LightEntity(new Vec3f(0f, 7f, 1f), 0.3f, 1f, 0.85f, 18f, 48f));
        scene.addLight(new LightEntity(new Vec3f(-5f, 5f, 2f), 1f, 0.3f, 0.75f, 14f, 36f));

        LightEntity keySpot = LightEntity.spot(new Vec3f(0f, 9f, 4f), 0.9f, 0.96f, 1f, 26f, 140f);
        keySpot.locator.set(0f, 0f, 0f);
        keySpot.locatorRadius = 2.6f;
        keySpot.recomputeSpot();
        scene.addLight(keySpot);

        LightEntity rimSpot = LightEntity.spot(new Vec3f(5f, 8f, -2f), 0.45f, 0.75f, 1f, 20f, 100f);
        rimSpot.locator.set(4f, 3f, 0f);
        rimSpot.locatorRadius = 2f;
        rimSpot.recomputeSpot();
        scene.addLight(rimSpot);
    }

    // ---------------------------------------------------------- render passes

    private void createRenderPasses() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAttachmentDescription.Buffer attachments = VkAttachmentDescription.calloc(2, stack);
            attachments.get(0)
                    .format(VK_FORMAT_R16G16B16A16_SFLOAT)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .finalLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            attachments.get(1)
                    .format(VK_FORMAT_D32_SFLOAT)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .finalLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);

            VkAttachmentReference.Buffer colorRefs = VkAttachmentReference.calloc(1, stack);
            colorRefs.get(0).attachment(0).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            VkAttachmentReference depthRef = VkAttachmentReference.calloc(stack);
            depthRef.attachment(1).layout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);

            VkSubpassDescription.Buffer subpasses = VkSubpassDescription.calloc(1, stack);
            subpasses.get(0).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                    .colorAttachmentCount(1).pColorAttachments(colorRefs)
                    .pDepthStencilAttachment(depthRef);

            VkSubpassDependency.Buffer deps = VkSubpassDependency.calloc(2, stack);
            deps.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                    .srcStageMask(VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT)
                    .srcAccessMask(VK_ACCESS_SHADER_READ_BIT)
                    .dstStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT)
                    .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
            deps.get(1).srcSubpass(0).dstSubpass(VK_SUBPASS_EXTERNAL)
                    .srcStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                            | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT)
                    .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                            | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
                    .dstStageMask(VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT)
                    .dstAccessMask(VK_ACCESS_SHADER_READ_BIT);

            VkRenderPassCreateInfo rpInfo = VkRenderPassCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                    .pAttachments(attachments).pSubpasses(subpasses).pDependencies(deps);
            LongBuffer pRp = stack.mallocLong(1);
            if (vkCreateRenderPass(ctx.device, rpInfo, null, pRp) != VK_SUCCESS)
                throw new RuntimeException("Failed to create HDR render pass");
            hdrRenderPass = pRp.get(0);
        }

        // Second HDR pass for deferred screen-space glass. It loads the finished
        // opaque colour and depth, and leaves both in shader-read for bloom/post.
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAttachmentDescription.Buffer attachments = VkAttachmentDescription.calloc(2, stack);
            attachments.get(0)
                    .format(VK_FORMAT_R16G16B16A16_SFLOAT)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_LOAD)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .finalLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            attachments.get(1)
                    .format(VK_FORMAT_D32_SFLOAT)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_LOAD)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .finalLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);

            VkAttachmentReference.Buffer colorRefs = VkAttachmentReference.calloc(1, stack);
            colorRefs.get(0).attachment(0).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            VkAttachmentReference depthRef = VkAttachmentReference.calloc(stack);
            depthRef.attachment(1).layout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);

            VkSubpassDescription.Buffer subpasses = VkSubpassDescription.calloc(1, stack);
            subpasses.get(0).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                    .colorAttachmentCount(1).pColorAttachments(colorRefs)
                    .pDepthStencilAttachment(depthRef);

            VkSubpassDependency.Buffer deps = VkSubpassDependency.calloc(2, stack);
            deps.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                    .srcStageMask(VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT
                            | VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                            | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT
                            | VK_PIPELINE_STAGE_TRANSFER_BIT)
                    .srcAccessMask(VK_ACCESS_SHADER_READ_BIT
                            | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                            | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT
                            | VK_ACCESS_TRANSFER_READ_BIT)
                    .dstStageMask(VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT
                            | VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                            | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT)
                    .dstAccessMask(VK_ACCESS_SHADER_READ_BIT
                            | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                            | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
            deps.get(1).srcSubpass(0).dstSubpass(VK_SUBPASS_EXTERNAL)
                    .srcStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                            | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT)
                    .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                            | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
                    .dstStageMask(VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT)
                    .dstAccessMask(VK_ACCESS_SHADER_READ_BIT);

            VkRenderPassCreateInfo rpInfo = VkRenderPassCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                    .pAttachments(attachments).pSubpasses(subpasses).pDependencies(deps);
            LongBuffer pRp = stack.mallocLong(1);
            if (vkCreateRenderPass(ctx.device, rpInfo, null, pRp) != VK_SUCCESS)
                throw new RuntimeException("Failed to create frosted-glass render pass");
            glassRenderPass = pRp.get(0);
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAttachmentDescription.Buffer attachments = VkAttachmentDescription.calloc(1, stack);
            attachments.get(0)
                    .format(ctx.swapChainImageFormat)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .finalLayout(VK_IMAGE_LAYOUT_PRESENT_SRC_KHR);

            VkAttachmentReference.Buffer colorRefs = VkAttachmentReference.calloc(1, stack);
            colorRefs.get(0).attachment(0).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);

            VkSubpassDescription.Buffer subpasses = VkSubpassDescription.calloc(1, stack);
            subpasses.get(0).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                    .colorAttachmentCount(1).pColorAttachments(colorRefs);

            VkSubpassDependency.Buffer deps = VkSubpassDependency.calloc(1, stack);
            deps.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                    .srcStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .srcAccessMask(0)
                    .dstStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);

            VkRenderPassCreateInfo rpInfo = VkRenderPassCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                    .pAttachments(attachments).pSubpasses(subpasses).pDependencies(deps);
            LongBuffer pRp = stack.mallocLong(1);
            if (vkCreateRenderPass(ctx.device, rpInfo, null, pRp) != VK_SUCCESS)
                throw new RuntimeException("Failed to create composite render pass");
            compositeRenderPass = pRp.get(0);
        }
    }

    /**
     * The composite pass always samples the bloom result even when bloom is disabled.
     * Initialise it to shader-read so a disabled bloom pass never leaves a bound
     * colour image in UNDEFINED.
     */
    private void makeBloomResultShaderRead() {
        long image = bloomPass == null ? 0 : bloomPass.getResultImage();
        if (image == 0) return;
        VkCommandBuffer cmd = ctx.beginSingleTimeCommands();
        ImageBarrier.transition(cmd, image,
                VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0,
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
        ctx.endSingleTimeCommands(cmd);
    }

    private void createSizeDependentTargets() {
        int w = ctx.swapChainExtent.width();
        int h = ctx.swapChainExtent.height();

        hdrTarget = RenderTarget.create(ctx.device, ctx.physicalDevice,
                VK_FORMAT_R16G16B16A16_SFLOAT, w, h,
                VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
                        | VK_IMAGE_USAGE_TRANSFER_SRC_BIT);

        sceneColorTarget = RenderTarget.create(ctx.device, ctx.physicalDevice,
                VK_FORMAT_R16G16B16A16_SFLOAT, w, h,
                VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT);
        makeSceneColorShaderRead();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer attachments = stack.longs(hdrTarget.imageView, ctx.depthImageView);
            VkFramebufferCreateInfo fbInfo = VkFramebufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                    .renderPass(hdrRenderPass)
                    .pAttachments(attachments).width(w).height(h).layers(1);
            LongBuffer pFb = stack.mallocLong(1);
            if (vkCreateFramebuffer(ctx.device, fbInfo, null, pFb) != VK_SUCCESS)
                throw new RuntimeException("Failed to create HDR framebuffer");
            hdrFramebuffer = pFb.get(0);

            VkFramebufferCreateInfo glassFbInfo = VkFramebufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                    .renderPass(glassRenderPass)
                    .pAttachments(attachments).width(w).height(h).layers(1);
            if (vkCreateFramebuffer(ctx.device, glassFbInfo, null, pFb) != VK_SUCCESS)
                throw new RuntimeException("Failed to create frosted-glass framebuffer");
            glassFramebuffer = pFb.get(0);
        }
        updateGlassDescriptor();

        compositeFramebuffers.clear();
        for (long view : ctx.swapChainImageViews) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer attachments = stack.longs(view);
                VkFramebufferCreateInfo fbInfo = VkFramebufferCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                        .renderPass(compositeRenderPass)
                        .pAttachments(attachments).width(w).height(h).layers(1);
                LongBuffer pFb = stack.mallocLong(1);
                if (vkCreateFramebuffer(ctx.device, fbInfo, null, pFb) != VK_SUCCESS)
                    throw new RuntimeException("Failed to create composite framebuffer");
                compositeFramebuffers.add(pFb.get(0));
            }
        }
    }

    private void makeSceneColorShaderRead() {
        if (sceneColorTarget == null) return;
        VkCommandBuffer cmd = ctx.beginSingleTimeCommands();
        ImageBarrier.transition(cmd, sceneColorTarget.image,
                VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0,
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
        ctx.endSingleTimeCommands(cmd);
    }

    private void destroySizeDependentTargets() {
        if (hdrFramebuffer != 0) vkDestroyFramebuffer(ctx.device, hdrFramebuffer, null);
        hdrFramebuffer = 0;
        if (glassFramebuffer != 0) vkDestroyFramebuffer(ctx.device, glassFramebuffer, null);
        glassFramebuffer = 0;
        if (bloomPass != null) bloomPass.destroy();
        if (sceneColorTarget != null) sceneColorTarget.destroy(ctx.device);
        sceneColorTarget = null;
        if (hdrTarget != null) hdrTarget.destroy(ctx.device);
        hdrTarget = null;
        for (long fb : compositeFramebuffers) vkDestroyFramebuffer(ctx.device, fb, null);
        compositeFramebuffers.clear();
    }

    /** Linear clamp sampler for the baked IBL maps. */
    private void createReflectionSamplers() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK_FILTER_LINEAR).minFilter(VK_FILTER_LINEAR)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .anisotropyEnable(false).maxAnisotropy(1f)
                    .borderColor(VK_BORDER_COLOR_INT_OPAQUE_BLACK)
                    .unnormalizedCoordinates(false).compareEnable(false)
                    .mipLodBias(0f).minLod(0f).maxLod(IblBaker.MIP_LEVELS);
            LongBuffer p = stack.mallocLong(1);
            vkCreateSampler(ctx.device, info, null, p);
            iblSampler = p.get(0);
        }
    }

    private void createCompositeResources() {
        int[] samplerBindings = new int[9];
        int[] samplerStages = new int[9];
        java.util.Arrays.fill(samplerBindings, 0, 8, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
        java.util.Arrays.fill(samplerStages, 0, 8, VK_SHADER_STAGE_FRAGMENT_BIT);
        samplerBindings[8] = VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
        samplerStages[8] = VK_SHADER_STAGE_FRAGMENT_BIT;
        compositeDescLayout = DescriptorSetsLayout.create(ctx.device, samplerBindings, samplerStages);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(2, stack);
            poolSizes.get(0).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(8);
            poolSizes.get(1).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1);
            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .pPoolSizes(poolSizes).maxSets(1);
            LongBuffer pPool = stack.mallocLong(1);
            vkCreateDescriptorPool(ctx.device, poolInfo, null, pPool);
            compositeDescPool = pPool.get(0);
        }

        int compositeHostProps = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
        compositeVelocityUbo = Buffer.create(ctx.device, ctx.physicalDevice, 144,
                VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, compositeHostProps);

        compositeDescSet = DescriptorSet.allocate(ctx.device, compositeDescPool, compositeDescLayout.layout);
        compositeDescSet.updateUniformBuffer(ctx.device, 8,
                compositeVelocityUbo.buffer, compositeVelocityUbo.size);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo si = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK_FILTER_LINEAR).minFilter(VK_FILTER_LINEAR)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .anisotropyEnable(false).maxAnisotropy(1f)
                    .borderColor(VK_BORDER_COLOR_INT_OPAQUE_BLACK)
                    .unnormalizedCoordinates(false).compareEnable(false)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR)
                    .mipLodBias(0f).minLod(0f).maxLod(0f);
            LongBuffer pS = stack.mallocLong(1);
            vkCreateSampler(ctx.device, si, null, pS);
            compositeSampler = pS.get(0);
        }

        updateCompositeDescriptor();

        compositePipeline = GraphicsPipeline.create(ctx.device, compositeRenderPass, compositeDescLayout.layout,
                ShaderManager.loadSpv("shaders/composite_vert.spv"),
                ShaderManager.loadSpv("shaders/composite_frag.spv"), false);
    }

    /** Dedicated set-2 sampler for Draw3D glass; never samples the bound colour attachment. */
    private void createGlassResources() {
        glassDescLayout = DescriptorSetsLayout.create(ctx.device,
                new int[]{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER},
                new int[]{VK_SHADER_STAGE_FRAGMENT_BIT});
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer size = VkDescriptorPoolSize.calloc(1, stack)
                    .type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1);
            VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .pPoolSizes(size).maxSets(1);
            LongBuffer pPool = stack.mallocLong(1);
            if (vkCreateDescriptorPool(ctx.device, info, null, pPool) != VK_SUCCESS)
                throw new RuntimeException("Failed to create frosted-glass descriptor pool");
            glassDescPool = pPool.get(0);
        }
        glassDescSet = DescriptorSet.allocate(ctx.device, glassDescPool, glassDescLayout.layout);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo si = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK_FILTER_LINEAR).minFilter(VK_FILTER_LINEAR)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .anisotropyEnable(false).maxAnisotropy(1f)
                    .borderColor(VK_BORDER_COLOR_INT_OPAQUE_BLACK)
                    .unnormalizedCoordinates(false).compareEnable(false)
                    .mipLodBias(0f).minLod(0f).maxLod(0f);
            LongBuffer pSampler = stack.mallocLong(1);
            if (vkCreateSampler(ctx.device, si, null, pSampler) != VK_SUCCESS)
                throw new RuntimeException("Failed to create frosted-glass sampler");
            glassSampler = pSampler.get(0);
        }
        updateGlassDescriptor();
    }

    private void updateGlassDescriptor() {
        if (glassDescSet == null || glassSampler == 0L || sceneColorTarget == null) return;
        glassDescSet.updateCombinedImageSampler(ctx.device, 0, glassSampler,
                sceneColorTarget.imageView, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
    }

    /** Copies the completed opaque HDR colour so the glass pass can refract it safely. */
    private void copyHdrForGlass(VkCommandBuffer cmd) {
        if (hdrTarget == null || sceneColorTarget == null) return;
        int srcStage = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
        int srcAccess = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT;
        ImageBarrier.transition(cmd, hdrTarget.image,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                srcStage, srcAccess, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT);
        ImageBarrier.transition(cmd, sceneColorTarget.image,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT,
                VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCopy.Buffer copy = VkImageCopy.calloc(1, stack)
                    .srcSubresource(s -> s.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .mipLevel(0).baseArrayLayer(0).layerCount(1))
                    .srcOffset(o -> o.x(0).y(0).z(0))
                    .dstSubresource(s -> s.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .mipLevel(0).baseArrayLayer(0).layerCount(1))
                    .dstOffset(o -> o.x(0).y(0).z(0))
                    .extent(e -> e.width(sceneColorTarget.width)
                            .height(sceneColorTarget.height).depth(1));
            vkCmdCopyImage(cmd, hdrTarget.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    sceneColorTarget.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copy);
        }
        ImageBarrier.transition(cmd, sceneColorTarget.image,
                VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
        ImageBarrier.transition(cmd, hdrTarget.image,
                VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT,
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
    }

    private void updateCompositeDescriptor() {
        if (compositeDescSet == null) return;
        int readOnly = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        int general = VK_IMAGE_LAYOUT_GENERAL;

        long hdrView = compositeTaaInput && postProcess != null
                ? postProcess.taaOutputView() : hdrTarget.imageView;
        if (postChainActive && postChainRuntime != null) {
            long postView = postChainRuntime.outputView();
            if (postView != 0L) hdrView = postView;
        }
        long aoView = postProcess != null ? postProcess.ssaoView() : hdrTarget.imageView;
        long velocityView = postProcess != null ? postProcess.dilatedVelocityView() : hdrTarget.imageView;
        long depthView = postProcess != null ? postProcess.depthView() : ctx.depthImageView;
        long tileView = postProcess != null ? postProcess.tileMaxView() : hdrTarget.imageView;
        long reconstructedView = postProcess != null
                ? postProcess.reconstructedVelocityView() : hdrTarget.imageView;

        // Bindings 3-7 are always legal images; push-constant flags decide whether
        // the composite shader reads them.
        compositeDescSet.updateCombinedImageSampler(ctx.device, 0, compositeSampler, hdrView, readOnly);
        compositeDescSet.updateCombinedImageSampler(ctx.device, 1, compositeSampler,
                bloomPass.getResultImageView(), readOnly);
        compositeDescSet.updateCombinedImageSampler(ctx.device, 2, compositeSampler,
                volumetricPass.target.imageView, readOnly);
        compositeDescSet.updateCombinedImageSampler(ctx.device, 3, compositeSampler, aoView,
                postProcess != null ? general : readOnly);
        compositeDescSet.updateCombinedImageSampler(ctx.device, 4, compositeSampler, velocityView,
                postProcess != null ? general : readOnly);
        compositeDescSet.updateCombinedImageSampler(ctx.device, 5, compositeSampler, depthView, readOnly);
        compositeDescSet.updateCombinedImageSampler(ctx.device, 6, compositeSampler, tileView,
                postProcess != null ? general : readOnly);
        compositeDescSet.updateCombinedImageSampler(ctx.device, 7, compositeSampler, reconstructedView,
                postProcess != null ? general : readOnly);
    }

    // ------------------------------------------------- shadows / volumetrics / water

    private void createShadowResources() {
        shadowDescLayout = DescriptorSetsLayout.create(ctx.device,
                new int[]{VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER},
                new int[]{VK_SHADER_STAGE_VERTEX_BIT, VK_SHADER_STAGE_VERTEX_BIT});
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(2, stack);
            sizes.get(0).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1);
            sizes.get(1).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1);
            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .pPoolSizes(sizes).maxSets(1);
            LongBuffer pPool = stack.mallocLong(1);
            vkCreateDescriptorPool(ctx.device, poolInfo, null, pPool);
            shadowDescPool = pPool.get(0);
        }
        shadowDescSet = DescriptorSet.allocate(ctx.device, shadowDescPool, shadowDescLayout.layout);
        shadowDescSet.updateUniform(ctx.device, 0, shadowMap.viewUbo.buffer, shadowMap.viewUbo.size);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorBufferInfo.Buffer bi = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(instanceSsbo.buffer).offset(0).range(instanceSsbo.size);
            VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
            write.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(shadowDescSet.set).dstBinding(1).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(bi);
            vkUpdateDescriptorSets(ctx.device, write, null);
        }
        shadowPipeline = GraphicsPipeline.create(ctx.device, shadowMap.renderPass,
                shadowDescLayout.layout,
                ShaderManager.loadSpv("shaders/shadow_vert.spv"),
                ShaderManager.loadSpv("shaders/shadow_frag.spv"),
                GraphicsPipeline.VertexFormat.DEPTH,
                true, true, false, VK_COMPARE_OP_LESS, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
    }

    /** Writes every binding of a scene descriptor set. Binding 12 is the planar reflection image. */
    private void writeSceneDescriptors(DescriptorSet set, long cameraBuffer, long cameraOffset,
                                       long reflectionView, long reflectionSampler) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorBufferInfo.Buffer cam = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(cameraBuffer).offset(cameraOffset).range(CAMERA_UBO_SIZE);
            VkDescriptorBufferInfo.Buffer frame = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(frameUbo.buffer).offset(0).range(frameUbo.size);
            VkDescriptorBufferInfo.Buffer inst = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(instanceSsbo.buffer).offset(0).range(instanceSsbo.size);
            VkDescriptorBufferInfo.Buffer mat = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(materialSsbo.buffer).offset(0).range(materialSsbo.size);
            VkDescriptorBufferInfo.Buffer light = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(lightUbo.buffer).offset(0).range(lightUbo.size);
            VkDescriptorBufferInfo.Buffer spot = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(spotLightSsbo.buffer).offset(0).range(spotLightSsbo.size);
            VkDescriptorBufferInfo.Buffer waterInfo = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(waterPass.settingsUbo.buffer).offset(0).range(waterPass.settingsUbo.size);

            long[] views = {albedoAtlas.imageView, normalAtlas.imageView, roughnessAtlas.imageView,
                    metallicAtlas.imageView, aoAtlas.imageView};
            long[] samplers = {albedoAtlas.sampler, normalAtlas.sampler, roughnessAtlas.sampler,
                    metallicAtlas.sampler, aoAtlas.sampler};
            VkDescriptorImageInfo.Buffer[] atlasInfos = new VkDescriptorImageInfo.Buffer[5];
            for (int i = 0; i < 5; i++) {
                atlasInfos[i] = VkDescriptorImageInfo.calloc(1, stack);
                atlasInfos[i].get(0).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                        .imageView(views[i]).sampler(samplers[i]);
            }
            VkDescriptorImageInfo.Buffer shadowInfo = VkDescriptorImageInfo.calloc(1, stack);
            shadowInfo.get(0).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .imageView(shadowMap.depthView).sampler(shadowMap.sampler);
            VkDescriptorImageInfo.Buffer probeInfo = VkDescriptorImageInfo.calloc(1, stack);
            probeInfo.get(0).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .imageView(reflectionView).sampler(reflectionSampler);
            VkDescriptorImageInfo.Buffer spotShadowInfo = VkDescriptorImageInfo.calloc(1, stack);
            spotShadowInfo.get(0).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .imageView(localShadows.spotArrayView).sampler(localShadows.spotSampler);
            VkDescriptorImageInfo.Buffer pointShadowInfo = VkDescriptorImageInfo.calloc(1, stack);
            pointShadowInfo.get(0).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .imageView(localShadows.pointCubeArrayView).sampler(localShadows.pointSampler);
            VkDescriptorImageInfo.Buffer irradianceInfo = VkDescriptorImageInfo.calloc(1, stack);
            irradianceInfo.get(0).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .imageView(iblBaker.irradianceCubeView()).sampler(iblSampler);
            VkDescriptorImageInfo.Buffer prefilteredInfo = VkDescriptorImageInfo.calloc(1, stack);
            prefilteredInfo.get(0).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .imageView(iblBaker.prefilteredCubeView()).sampler(iblSampler);
            VkDescriptorImageInfo.Buffer brdfInfo = VkDescriptorImageInfo.calloc(1, stack);
            brdfInfo.get(0).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .imageView(iblBaker.brdfLut().imageView).sampler(iblSampler);

            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(19, stack);
            int w = 0;
            writes.get(w++).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set.set)
                    .dstBinding(0).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).pBufferInfo(cam);
            writes.get(w++).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set.set)
                    .dstBinding(1).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(inst);
            writes.get(w++).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set.set)
                    .dstBinding(2).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(mat);
            for (int i = 0; i < 5; i++) {
                writes.get(w++).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set.set)
                        .dstBinding(3 + i).descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .pImageInfo(atlasInfos[i]);
            }
            writes.get(w++).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set.set)
                    .dstBinding(8).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).pBufferInfo(light);
            writes.get(w++).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set.set)
                    .dstBinding(9).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(spot);
            writes.get(w++).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set.set)
                    .dstBinding(10).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(shadowInfo);
            writes.get(w++).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set.set)
                    .dstBinding(11).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).pBufferInfo(waterInfo);
            writes.get(w++).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set.set)
                    .dstBinding(12).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(probeInfo);
            writes.get(w++).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set.set)
                    .dstBinding(13).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .pImageInfo(spotShadowInfo);
            writes.get(w++).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set.set)
                    .dstBinding(14).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .pImageInfo(pointShadowInfo);
            writes.get(w++).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set.set)
                    .dstBinding(15).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .pImageInfo(irradianceInfo);
            writes.get(w++).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set.set)
                    .dstBinding(16).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .pImageInfo(prefilteredInfo);
            writes.get(w++).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set.set)
                    .dstBinding(17).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .pImageInfo(brdfInfo);
            writes.get(w++).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set.set)
                    .dstBinding(18).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).pBufferInfo(frame);
            vkUpdateDescriptorSets(ctx.device, writes, null);
        }
    }

    /** Packs a 320-byte CameraUBO. Shared by the main camera and probe faces. */
    private static void writeCameraUbo(ByteBuffer buf, Matrix4f view, Matrix4f proj,
                                       Vector3f pos, Matrix4f lightVP, float shadowEnabled,
                                       int tilesPerRow, int atlasSize, float pbrEnabled) {
        view.get(0, buf);
        proj.get(64, buf);
        buf.putFloat(128, pos.x).putFloat(132, pos.y).putFloat(136, pos.z).putFloat(140, 0f);
        buf.putInt(144, tilesPerRow);
        buf.putInt(148, atlasSize);
        lightVP.get(160, buf);
        buf.putFloat(224, 0.0015f).putFloat(228, shadowEnabled)
                .putFloat(232, 50f).putFloat(236, 0f);
        CAMERA_UBO_INV_VP_SCRATCH.set(proj).mul(view).invert().get(240, buf);
        buf.putFloat(304, pbrEnabled).putFloat(308, 0f).putFloat(312, 0f).putFloat(316, 0f);
    }

    /**
     * Packs the M5 FrameUniforms block declared in shaders_src/include/globals.glsl.
     * The layout is fixed with the shader contract; only the values change per frame.
     * No allocations: every write is absolute into the mapped UBO.
     */
    private void writeFrameUbo(ByteBuffer buf, int width, int height, float dt) {
        for (int i = 0; i < FRAME_UBO_SIZE; i += 4) buf.putInt(i, 0);
        viewMatrix.get(0, buf);
        renderProjMatrix.get(64, buf);
        invViewProj.get(128, buf);
        buf.putFloat(192, camera.position.x)
                .putFloat(196, camera.position.y)
                .putFloat(200, camera.position.z)
                .putFloat(204, time);
        buf.putFloat(208, width)
                .putFloat(212, height)
                .putFloat(216, dt)
                .putFloat(220, 0f);
        buf.putInt(224, (int) m5FrameCounter++)
                .putInt(228, 0)
                .putInt(232, 0)
                .putInt(236, 0);
        onestep.math.Vec3 wind = onestep.gfx.Weather.windDirection();
        buf.putFloat(240, wind.x)
                .putFloat(244, wind.y)
                .putFloat(248, wind.z)
                .putFloat(252, onestep.gfx.Weather.windStrength());
        buf.putFloat(256, 0.05f).putFloat(260, 0.06f).putFloat(264, 0.08f)
                .putFloat(268, renderSettings.fogDensity);
        buf.putFloat(272, sunDir.x).putFloat(276, sunDir.y).putFloat(280, sunDir.z)
                .putFloat(284, directionalIntensity);
        buf.putFloat(288, sunColor.x * 0.15f)
                .putFloat(292, sunColor.y * 0.15f)
                .putFloat(296, sunColor.z * 0.15f)
                .putFloat(300, 0f);
    }

    /**
     * Supplies the composite shader with unjittered current/previous camera matrices.
     * This lets depth-derived velocity cover Draw3D/chunk/sprite geometry that is not
     * present in the explicit GpuModel velocity target. Uses only scratch matrices.
     */
    private void writeCompositeVelocityUbo(int width, int height) {
        if (compositeVelocityUbo == null || postProcess == null) return;
        compositeInvViewProj.set(projMatrix).mul(viewMatrix).invert();
        postProcess.previousMatrices(compositePrevView, compositePrevProj);
        compositePrevViewProj.set(compositePrevProj).mul(compositePrevView);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.PointerBuffer pp = stack.mallocPointer(1);
            vkMapMemory(ctx.device, compositeVelocityUbo.memory, 0,
                    compositeVelocityUbo.size, 0, pp);
            ByteBuffer buf = MemoryUtil.memByteBuffer(pp.get(0), (int) compositeVelocityUbo.size);
            compositeInvViewProj.get(0, buf);
            compositePrevViewProj.get(64, buf);
            buf.putFloat(128, width).putFloat(132, height).putFloat(136, 0f).putFloat(140, 0f);
            vkUnmapMemory(ctx.device, compositeVelocityUbo.memory);
        }
    }

    private void updateShadowCamera() {
        float extent = 50f;
        Vector3f target = new Vector3f(camera.position);
        Vector3f eye = new Vector3f(target).sub(sunDir.x * 80f, sunDir.y * 80f, sunDir.z * 80f);
        lightView.setLookAt(eye, target,
                Math.abs(sunDir.y) > 0.95f ? new Vector3f(0f, 0f, 1f) : new Vector3f(0f, 1f, 0f));
        lightProj.setOrtho(-extent, extent, -extent, extent, 1f, 200f, true);
        lightProj.scale(1f, -1f, 1f);
        lightViewProj.set(lightProj).mul(lightView);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.PointerBuffer pp = stack.mallocPointer(1);
            vkMapMemory(ctx.device, shadowMap.viewUbo.memory, 0, shadowMap.viewUbo.size, 0, pp);
            ByteBuffer buf = MemoryUtil.memByteBuffer(pp.get(0), (int) shadowMap.viewUbo.size);
            lightViewProj.get(0, buf);
            vkUnmapMemory(ctx.device, shadowMap.viewUbo.memory);
        }
    }

    private void pushInstanceBase(VkCommandBuffer cmd, GraphicsPipeline target, int base) {
        pushInstanceBase(cmd, target, base, false);
    }

    private void pushInstanceBase(VkCommandBuffer cmd, GraphicsPipeline target, int base,
                                  boolean forceAlpha) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer pc = stack.malloc(8);
            pc.putInt(base).putInt(forceAlpha ? 1 : 0).flip();
            vkCmdPushConstants(cmd, target.layout,
                    VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
        }
    }

    private void bindDescriptor(VkCommandBuffer cmd, int bindPoint,
                                long layout, long set) {
        descriptorBind[0] = set;
        vkCmdBindDescriptorSets(cmd, bindPoint, layout, 0, descriptorBind, null);
    }

    private void bindVertexBuffer(VkCommandBuffer cmd, long buffer) {
        vertexBufferBind[0] = buffer;
        vkCmdBindVertexBuffers(cmd, 0, vertexBufferBind, ZERO_BUFFER_OFFSET);
    }

    private void drawModels(VkCommandBuffer cmd, GraphicsPipeline target, long descriptorSet) {
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, target.pipeline);
        bindDescriptor(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, target.layout, descriptorSet);
        for (GpuModel model : models) {
            if (model.instanceCount == 0) continue;
            pushInstanceBase(cmd, target, model.instanceBase);
            bindVertexBuffer(cmd, model.vertexBuffer.buffer);
            vkCmdBindIndexBuffer(cmd, model.indexBuffer.buffer, 0, VK_INDEX_TYPE_UINT32);
            vkCmdDrawIndexed(cmd, model.indexCount, model.instanceCount, 0, 0, 0);
        }
    }

    /** Draws blended models, billboards and water together, far to near. */
    private void drawTransparent(VkCommandBuffer cmd) {
        if (transparentDraws.isEmpty()) return;
        transparentDraws.sort((a, b) -> Float.compare(b.distance(), a.distance()));

        GraphicsPipeline boundPipeline = null;
        GpuModel boundModel = null;
        for (TransparentDraw draw : transparentDraws) {
            if (draw.model() == null) {
                drawWater(cmd);
                boundPipeline = null;
                boundModel = null;
                continue;
            }
            GraphicsPipeline wanted = draw.billboard()
                    ? billboardTransparentPipeline : transparentPipeline;
            if (wanted != boundPipeline) {
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, wanted.pipeline);
                bindDescriptor(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, wanted.layout, descSet.set);
                boundPipeline = wanted;
            }
            pushInstanceBase(cmd, wanted, draw.instanceIndex(), draw.billboard());
            if (draw.model() != boundModel) {
                bindVertexBuffer(cmd, draw.model().vertexBuffer.buffer);
                vkCmdBindIndexBuffer(cmd, draw.model().indexBuffer.buffer, 0, VK_INDEX_TYPE_UINT32);
                boundModel = draw.model();
            }
            vkCmdDrawIndexed(cmd, draw.model().indexCount, 1, 0, 0, 0);
        }
    }

    private void renderShadowMap(VkCommandBuffer cmd) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkRenderPassBeginInfo begin = VkRenderPassBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO)
                    .renderPass(shadowMap.renderPass).framebuffer(shadowMap.framebuffer)
                    .renderArea(a -> a.offset(o -> o.x(0).y(0))
                            .extent(e -> e.width(ShadowMap.SIZE).height(ShadowMap.SIZE)));
            VkClearValue.Buffer clear = VkClearValue.calloc(1, stack);
            clear.get(0).depthStencil().depth(1f).stencil(0);
            begin.pClearValues(clear);
            vkCmdBeginRenderPass(cmd, begin, VK_SUBPASS_CONTENTS_INLINE);
            VkViewport.Buffer vp = VkViewport.calloc(1, stack);
            vp.get(0).x(0).y(0).width(ShadowMap.SIZE).height(ShadowMap.SIZE).minDepth(0).maxDepth(1);
            VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
            scissor.get(0).offset(o -> o.x(0).y(0)).extent(e -> e.width(ShadowMap.SIZE).height(ShadowMap.SIZE));
            vkCmdSetViewport(cmd, 0, vp);
            vkCmdSetScissor(cmd, 0, scissor);
        }
        drawModels(cmd, shadowPipeline, shadowDescSet.set);
        ShadowCasters.setCurrentDescriptorSet(shadowDescSet.set);
        ShadowCasters.recordSun(cmd, lightViewProj);
        vkCmdEndRenderPass(cmd);
    }

    /** Renders one depth map per active spotlight and six per active point light. */
    private void renderLocalShadows(VkCommandBuffer cmd) {
        if (!renderSettings.shadows) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (renderSettings.spotShadows && activeSpotCount > 0) {
                for (int i = 0; i < activeSpotCount; i++) {
                    beginShadowPass(cmd, stack, localShadows.spotFramebuffers[i], LocalShadowMaps.SPOT_SIZE);
                    drawModels(cmd, shadowPipeline, localShadows.spotSets[i].set);
                    ShadowCasters.setCurrentDescriptorSet(localShadows.spotSets[i].set);
                    ShadowCasters.recordSpot(cmd, i, localShadows.spotMatrices[i]);
                    vkCmdEndRenderPass(cmd);
                }
            }
            if (renderSettings.pointShadows && activePointCount > 0) {
                for (int p = 0; p < activePointCount; p++) {
                    for (int f = 0; f < 6; f++) {
                        beginShadowPass(cmd, stack, localShadows.pointFramebuffers[p][f],
                                LocalShadowMaps.POINT_SIZE);
                        drawModels(cmd, shadowPipeline, localShadows.pointSets[p][f].set);
                        LightEntity pointLight = activePointLight(p);
                        ShadowCasters.setCurrentDescriptorSet(localShadows.pointSets[p][f].set);
                        ShadowCasters.recordPoint(cmd, p, f,
                                localShadows.pointFaceMatrices[p][f],
                                pointLight == null ? null : pointLight.position,
                                pointLight == null ? 0f : pointLight.radius);
                        vkCmdEndRenderPass(cmd);
                    }
                }
            }
        }
    }

    /** Returns the enabled point light occupying local-shadow slot {@code slot}, or null. */
    private LightEntity activePointLight(int slot) {
        int index = 0;
        for (LightEntity light : scene.getLights()) {
            if (!light.enabled) continue;
            if (index == slot) return light;
            if (++index >= activePointCount) break;
        }
        return null;
    }

    private void beginShadowPass(VkCommandBuffer cmd, MemoryStack stack, long framebuffer, int size) {
        VkRenderPassBeginInfo begin = VkRenderPassBeginInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO)
                .renderPass(shadowMap.renderPass).framebuffer(framebuffer)
                .renderArea(a -> a.offset(o -> o.x(0).y(0))
                        .extent(e -> e.width(size).height(size)));
        VkClearValue.Buffer clear = VkClearValue.calloc(1, stack);
        clear.get(0).depthStencil().depth(1f).stencil(0);
        begin.pClearValues(clear);
        vkCmdBeginRenderPass(cmd, begin, VK_SUBPASS_CONTENTS_INLINE);
        VkViewport.Buffer vp = VkViewport.calloc(1, stack);
        vp.get(0).x(0).y(0).width(size).height(size).minDepth(0).maxDepth(1);
        VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
        scissor.get(0).offset(o -> o.x(0).y(0)).extent(e -> e.width(size).height(size));
        vkCmdSetViewport(cmd, 0, vp);
        vkCmdSetScissor(cmd, 0, scissor);
    }

    private void createPlanarReflection() {
        if (planarReflection != null) planarReflection.destroy(ctx.device);
        planarReflection = new PlanarReflection();
        int w = Math.max(1, ctx.swapChainExtent.width() / 2);
        int h = Math.max(1, ctx.swapChainExtent.height() / 2);
        planarReflection.create(ctx.device, ctx.physicalDevice, hdrRenderPass, w, h);
    }

    /** Re-renders the opaque scene from the mirrored camera into the water mirror. */
    private void renderPlanarReflection(VkCommandBuffer cmd) {
        if (!renderSettings.water || !renderSettings.waterSettings.planarReflection
                || planarReflection == null) return;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.PointerBuffer pp = stack.mallocPointer(1);
            vkMapMemory(ctx.device, planarReflection.cameraUbo.memory, 0,
                    planarReflection.cameraUbo.size, 0, pp);
            ByteBuffer buf = MemoryUtil.memByteBuffer(pp.get(0),
                    (int) planarReflection.cameraUbo.size);
            writeCameraUbo(buf, reflectionView, renderProjMatrix, mirroredEye, lightViewProj,
                    renderSettings.shadows && renderSettings.sunShadows ? 1f : 0f,
                    albedoAtlas.tilesPerRow, albedoAtlas.tileSize * albedoAtlas.tilesPerRow,
                    renderSettings.pbr ? 1f : 0f);
            vkUnmapMemory(ctx.device, planarReflection.cameraUbo.memory);
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkRenderPassBeginInfo begin = VkRenderPassBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO)
                    .renderPass(hdrRenderPass).framebuffer(planarReflection.framebuffer)
                    .renderArea(a -> a.offset(o -> o.x(0).y(0))
                            .extent(e -> e.width(planarReflection.width).height(planarReflection.height)));
            VkClearValue.Buffer clear = VkClearValue.calloc(2, stack);
            clear.get(0).color().float32(0, 0f).float32(1, 0f)
                    .float32(2, 0f).float32(3, 1f);
            clear.get(1).depthStencil().depth(1f).stencil(0);
            begin.pClearValues(clear);
            vkCmdBeginRenderPass(cmd, begin, VK_SUBPASS_CONTENTS_INLINE);
            VkViewport.Buffer vp = VkViewport.calloc(1, stack);
            vp.get(0).x(0).y(0).width(planarReflection.width).height(planarReflection.height)
                    .minDepth(0f).maxDepth(1f);
            VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
            scissor.get(0).offset(o -> o.x(0).y(0))
                    .extent(e -> e.width(planarReflection.width).height(planarReflection.height));
            vkCmdSetViewport(cmd, 0, vp);
            vkCmdSetScissor(cmd, 0, scissor);
        }
        drawModels(cmd, pipeline, reflectionDescSet.set);
        vkCmdEndRenderPass(cmd);
    }

    /**
     * GPU resources for a future skybox IBL probe. Intentionally unused: the
     * empty sky clears to black and water uses only direct lighting. Re-enable
     * from the frame loop when a real sky/environment is added.
     */
    private void renderProbeFaces(VkCommandBuffer cmd) {
        boolean full = !probeInitialized;
        int count = full ? ReflectionProbe.FACES : 1;
        RenderSettings.Water w = renderSettings.waterSettings;
        Vector3f centre = new Vector3f(w.centerX, w.level, w.centerZ);
        Vector3f[] dirs = {
                new Vector3f(1, 0, 0), new Vector3f(-1, 0, 0),
                new Vector3f(0, 1, 0), new Vector3f(0, -1, 0),
                new Vector3f(0, 0, 1), new Vector3f(0, 0, -1)
        };
        for (int n = 0; n < count; n++) {
            int face = full ? n : probeFace % ReflectionProbe.FACES;
            Vector3f dir = dirs[face];
            Vector3f target = new Vector3f(centre).add(dir);
            Vector3f up = face == 2 ? new Vector3f(0, 0, -1)
                    : face == 3 ? new Vector3f(0, 0, 1) : new Vector3f(0, 1, 0);
            Matrix4f faceView = new Matrix4f().setLookAt(centre, target, up);
            Matrix4f faceProj = new Matrix4f().setPerspective((float) Math.toRadians(90f), 1f,
                    0.1f, 200f, true);
            faceProj.scale(1f, -1f, 1f);

            try (MemoryStack stack = MemoryStack.stackPush()) {
                org.lwjgl.PointerBuffer pp = stack.mallocPointer(1);
                long offset = (long) face * ReflectionProbe.CAMERA_UBO_SIZE;
                vkMapMemory(ctx.device, reflectionProbe.cameraUbo.memory, offset, CAMERA_UBO_SIZE, 0, pp);
                ByteBuffer buf = MemoryUtil.memByteBuffer(pp.get(0), CAMERA_UBO_SIZE);
                writeCameraUbo(buf, faceView, faceProj, centre, lightViewProj,
                        renderSettings.shadows && renderSettings.sunShadows ? 1f : 0f,
                        albedoAtlas.tilesPerRow, albedoAtlas.tileSize * albedoAtlas.tilesPerRow,
                    renderSettings.pbr ? 1f : 0f);
                vkUnmapMemory(ctx.device, reflectionProbe.cameraUbo.memory);
            }

            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkRenderPassBeginInfo begin = VkRenderPassBeginInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO)
                        .renderPass(hdrRenderPass)
                        .framebuffer(reflectionProbe.framebuffers[face])
                        .renderArea(a -> a.offset(o -> o.x(0).y(0))
                                .extent(e -> e.width(ReflectionProbe.SIZE).height(ReflectionProbe.SIZE)));
                VkClearValue.Buffer clear = VkClearValue.calloc(2, stack);
                // The sky is empty, so probe faces clear to black. Bright blue here
                // was making the water look fully lit even with no lights nearby.
                clear.get(0).color().float32(0, 0f).float32(1, 0f)
                        .float32(2, 0f).float32(3, 1f);
                clear.get(1).depthStencil().depth(1f).stencil(0);
                begin.pClearValues(clear);
                vkCmdBeginRenderPass(cmd, begin, VK_SUBPASS_CONTENTS_INLINE);
                VkViewport.Buffer vp = VkViewport.calloc(1, stack);
                vp.get(0).x(0).y(0).width(ReflectionProbe.SIZE).height(ReflectionProbe.SIZE)
                        .minDepth(0).maxDepth(1);
                VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
                scissor.get(0).offset(o -> o.x(0).y(0))
                        .extent(e -> e.width(ReflectionProbe.SIZE).height(ReflectionProbe.SIZE));
                vkCmdSetViewport(cmd, 0, vp);
                vkCmdSetScissor(cmd, 0, scissor);
            }
            drawModels(cmd, pipeline, probeDescSets[face].set);
            vkCmdEndRenderPass(cmd);
            probeFace++;
        }
        probeInitialized = true;
    }

    private void renderVolumetric(VkCommandBuffer cmd) {
        int w = Math.max(1, ctx.swapChainExtent.width() / 2);
        int h = Math.max(1, ctx.swapChainExtent.height() / 2);
        ctx.beginRenderPass(cmd, volumetricPass.renderPass, volumetricPass.framebuffer,
                w, h, 0f, 0f, 0f, false);
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, volumetricPass.pipeline.pipeline);
        bindDescriptor(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, volumetricPass.pipeline.layout,
                volumetricPass.descSet.set);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer pc = stack.malloc(32);
            pc.putFloat(renderSettings.volumetric ? renderSettings.fogDensity : 0f)
                    .putFloat(renderSettings.fogMaxDistance)
                    .putFloat(renderSettings.fogSteps).putFloat(renderSettings.fogPhaseG)
                    .putFloat(renderSettings.directionalRaymarch ? 1f : 0f)
                    .putFloat(renderSettings.pointRaymarch ? 1f : 0f)
                    .putFloat(renderSettings.spotRaymarch ? 1f : 0f).putFloat(0f).flip();
            vkCmdPushConstants(cmd, volumetricPass.pipeline.layout,
                    VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
        }
        vkCmdDraw(cmd, 3, 1, 0, 0);
        vkCmdEndRenderPass(cmd);
    }

    private void drawWater(VkCommandBuffer cmd) {
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, waterPass.pipeline.pipeline);
        bindDescriptor(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, waterPass.pipeline.layout, descSet.set);
        bindVertexBuffer(cmd, waterPass.vertexBuffer.buffer);
        vkCmdBindIndexBuffer(cmd, waterPass.indexBuffer.buffer, 0, VK_INDEX_TYPE_UINT32);
        vkCmdDrawIndexed(cmd, waterPass.indexCount, 1, 0, 0, 0);
    }

    // ------------------------------------------------------------ buffer data

    private void writeInstanceData() {
        camera.positionInto(cameraPositionScratch);
        scene.collectEntitiesNear(cameraPositionScratch, VISIBLE_CHUNK_RADIUS, visibleEntities);
        List<Entity> visible = visibleEntities;
        transparentDraws.clear();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.PointerBuffer pp = stack.mallocPointer(1);
            vkMapMemory(ctx.device, instanceSsbo.memory, 0, instanceSsbo.size, 0, pp);
            ByteBuffer buf = MemoryUtil.memByteBuffer(pp.get(0), (int) instanceSsbo.size);

            int cursor = 0;
            for (GpuModel model : models) {
                model.instanceBase = cursor;
                model.instanceCount = 0;

                // Opaque, non-billboard instances stay instanced. Billboards and
                // blended models go into the per-entity queue so they can use the
                // camera-facing shader and be depth-sorted with water.
                for (Entity e : visible) {
                    if (!e.visible || e.billboard || model.transparent
                            || !model.id.equals(e.modelId)) continue;
                    if (cursor >= MAX_INSTANCES) break;
                    writeInstanceMatrix(buf, cursor, e);
                    cursor++;
                    model.instanceCount++;
                }

                for (Entity e : visible) {
                    if (!e.visible || !model.id.equals(e.modelId)) continue;
                    if (!e.billboard && !model.transparent) continue;
                    if (cursor >= MAX_INSTANCES) break;
                    writeInstanceMatrix(buf, cursor, e);
                    transparentDraws.add(new TransparentDraw(model, cursor, e.billboard,
                            distanceToCamera(e.position.x, e.position.y, e.position.z)));
                    cursor++;
                }
            }

            if (renderSettings.water) {
                RenderSettings.Water w = renderSettings.waterSettings;
                transparentDraws.add(new TransparentDraw(null, 0, false,
                        distanceToCamera(w.centerX, w.level, w.centerZ)));
            }
            vkUnmapMemory(ctx.device, instanceSsbo.memory);
        }
    }

    private void writeInstanceMatrix(ByteBuffer buf, int index, Entity e) {
        Matrix4f m = instanceMatrixScratch.identity()
                .translate(e.position.x, e.position.y, e.position.z)
                .rotateX(e.rotation.x).rotateY(e.rotation.y).rotateZ(e.rotation.z)
                .scale(e.scale.x, e.scale.y, e.scale.z);
        int off = index * 80;
        m.get(off, buf);
        buf.putInt(off + 64, 0); // fallback material index
    }

    private float distanceToCamera(float x, float y, float z) {
        float dx = camera.position.x - x;
        float dy = camera.position.y - y;
        float dz = camera.position.z - z;
        return dx * dx + dy * dy + dz * dz;
    }

    /** 64 bytes per material, matching `struct Material` in shader.frag. */
    private void writeMaterialData() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.PointerBuffer pp = stack.mallocPointer(1);
            vkMapMemory(ctx.device, materialSsbo.memory, 0, materialSsbo.size, 0, pp);
            ByteBuffer buf = MemoryUtil.memByteBuffer(pp.get(0), (int) materialSsbo.size);
            for (int i = 0; i < MAX_MATERIALS; i++) {
                int off = i * 64;
                Material m = i < materials.size() ? materials.get(i) : EMPTY_MATERIAL;
                buf.putInt(off, m.albedo);
                buf.putInt(off + 4, m.normal);
                buf.putInt(off + 8, m.roughness);
                buf.putInt(off + 12, m.metallic);
                buf.putInt(off + 16, m.ao);
                buf.putInt(off + 20, m.emissive);
                buf.putInt(off + 24, m.alphaMode);
                buf.putInt(off + 28, Float.floatToRawIntBits(m.alphaCutoff));
                buf.putFloat(off + 32, m.albedoFactor[0]);
                buf.putFloat(off + 36, m.albedoFactor[1]);
                buf.putFloat(off + 40, m.albedoFactor[2]);
                buf.putFloat(off + 44, m.albedoFactor[3]);
                buf.putFloat(off + 48, m.roughnessFactor);
                buf.putFloat(off + 52, m.metallicFactor);
                buf.putFloat(off + 56, m.aoFactor);
                buf.putFloat(off + 60, m.emissiveStrength);
            }
            vkUnmapMemory(ctx.device, materialSsbo.memory);
        }
    }

    /** LightUBO: counts @0, point data @16/@144, sun @272, shadow params @304. Spot SSBO: 128 bytes each. */
    private void writeLightData() {
        int pointCount = 0;
        if (renderSettings.pointLights) {
            for (LightEntity l : scene.getLights()) {
                if (l.enabled && pointCount < MAX_LIGHTS) pointCount++;
            }
        }
        int spotCount = 0;
        if (renderSettings.spotLights) {
            for (LightEntity l : scene.getSpotLights()) {
                if (l.enabled && spotCount < MAX_SPOT_LIGHTS) spotCount++;
            }
        }
        activePointCount = pointCount;
        activeSpotCount = spotCount;

        // Upload every local-light view-projection matrix before command recording.
        if (localShadows != null) {
            localShadows.updateMatrices(ctx.device, scene.getLights(), scene.getSpotLights());
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.PointerBuffer pp = stack.mallocPointer(1);
            vkMapMemory(ctx.device, lightUbo.memory, 0, lightUbo.size, 0, pp);
            ByteBuffer buf = MemoryUtil.memByteBuffer(pp.get(0), (int) lightUbo.size);
            buf.putInt(0, pointCount);
            buf.putInt(4, spotCount);

            // Directional light lives in the free tail of the 512-byte light UBO.
            float sun = renderSettings.directionalLight ? directionalIntensity : 0f;
            buf.putFloat(272, sunDir.x).putFloat(276, sunDir.y)
                    .putFloat(280, sunDir.z).putFloat(284, sun);
            buf.putFloat(288, sunColor.x).putFloat(292, sunColor.y)
                    .putFloat(296, sunColor.z).putFloat(300, 0f);

            int written = 0;
            for (LightEntity l : scene.getLights()) {
                if (!l.enabled || written >= MAX_LIGHTS) continue;
                int o = 16 + written * 16;
                int c = 144 + written * 16;
                buf.putFloat(o, l.position.x).putFloat(o + 4, l.position.y)
                        .putFloat(o + 8, l.position.z).putFloat(o + 12, l.radius);
                buf.putFloat(c, l.colorR).putFloat(c + 4, l.colorG)
                        .putFloat(c + 8, l.colorB).putFloat(c + 12, l.intensity);
                written++;
            }
            for (int i = written; i < MAX_LIGHTS; i++) {
                int o = 16 + i * 16;
                int c = 144 + i * 16;
                buf.putFloat(o, 0f).putFloat(o + 4, 0f).putFloat(o + 8, 0f).putFloat(o + 12, 1f);
                buf.putFloat(c, 0f).putFloat(c + 4, 0f).putFloat(c + 8, 0f).putFloat(c + 12, 0f);
            }

            // pointShadowParams: x = cube layer, y = bias, z = shadow near plane.
            for (int i = 0; i < MAX_LIGHTS; i++) {
                int o = 304 + i * 16;
                if (i < pointCount) {
                    buf.putFloat(o, renderSettings.shadows && renderSettings.pointShadows ? i : -1f)
                            .putFloat(o + 4, 0.0015f)
                            .putFloat(o + 8, 0.1f).putFloat(o + 12, 0f);
                } else {
                    buf.putFloat(o, -1f).putFloat(o + 4, 0f)
                            .putFloat(o + 8, 0.1f).putFloat(o + 12, 0f);
                }
            }

            // 432: split-sum IBL controls (PBR pass only; requires a real skybox).
            buf.putFloat(432, renderSettings.ibl && iblReady ? renderSettings.iblIntensity : 0f)
                    .putFloat(436, renderSettings.iblSpecular)
                    .putFloat(440, 0f)
                    .putFloat(444, 0f);
            vkUnmapMemory(ctx.device, lightUbo.memory);
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.PointerBuffer pp = stack.mallocPointer(1);
            vkMapMemory(ctx.device, spotLightSsbo.memory, 0, spotLightSsbo.size, 0, pp);
            ByteBuffer buf = MemoryUtil.memByteBuffer(pp.get(0), (int) spotLightSsbo.size);
            int slot = 0;
            for (LightEntity l : scene.getSpotLights()) {
                if (!l.enabled || slot >= MAX_SPOT_LIGHTS) continue;
                l.recomputeSpot();
                int o = slot * 128;
                buf.putFloat(o, l.position.x).putFloat(o + 4, l.position.y)
                        .putFloat(o + 8, l.position.z).putFloat(o + 12, l.coneCos);
                buf.putFloat(o + 16, l.direction.x).putFloat(o + 20, l.direction.y)
                        .putFloat(o + 24, l.direction.z).putFloat(o + 28, l.radius);
                buf.putFloat(o + 32, l.colorR).putFloat(o + 36, l.colorG)
                        .putFloat(o + 40, l.colorB).putFloat(o + 44, l.intensity);

                Matrix4f vp = localShadows != null && localShadows.spotMatrices[slot] != null
                        ? localShadows.spotMatrices[slot] : IDENTITY_SPOT_MATRIX;
                vp.get(o + 48, buf);
                buf.putInt(o + 112,
                        renderSettings.shadows && renderSettings.spotShadows ? slot : -1)
                        .putFloat(o + 116, 0.0015f)
                        .putFloat(o + 120, 0f).putFloat(o + 124, 0f);
                slot++;
            }
            vkUnmapMemory(ctx.device, spotLightSsbo.memory);
        }
    }

    private void updateStorageDescriptors() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorBufferInfo.Buffer bi0 = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(instanceSsbo.buffer).offset(0).range(instanceSsbo.size);
            VkDescriptorBufferInfo.Buffer bi1 = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(materialSsbo.buffer).offset(0).range(materialSsbo.size);
            VkDescriptorBufferInfo.Buffer bi2 = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(spotLightSsbo.buffer).offset(0).range(spotLightSsbo.size);
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(3, stack);
            writes.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(descSet.set).dstBinding(1).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(bi0);
            writes.get(1).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(descSet.set).dstBinding(2).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(bi1);
            writes.get(2).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(descSet.set).dstBinding(9).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(bi2);
            vkUpdateDescriptorSets(ctx.device, writes, null);
        }
    }

    private void updateImageDescriptors() {
        if (descSet == null || albedoAtlas == null) return;
        int setCount = 1 + ReflectionProbe.FACES;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long[] views = {albedoAtlas.imageView, normalAtlas.imageView, roughnessAtlas.imageView,
                    metallicAtlas.imageView, aoAtlas.imageView};
            long[] samplers = {albedoAtlas.sampler, normalAtlas.sampler, roughnessAtlas.sampler,
                    metallicAtlas.sampler, aoAtlas.sampler};
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(setCount * 5, stack);
            int w = 0;
            for (int s = 0; s < setCount; s++) {
                DescriptorSet target = s == 0 ? descSet : probeDescSets[s - 1];
                if (target == null) continue;
                for (int i = 0; i < 5; i++) {
                    VkDescriptorImageInfo.Buffer imgInfo = VkDescriptorImageInfo.calloc(1, stack);
                    imgInfo.get(0).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                            .imageView(views[i]).sampler(samplers[i]);
                    writes.get(w++).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                            .dstSet(target.set).dstBinding(3 + i).descriptorCount(1)
                            .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                            .pImageInfo(imgInfo);
                }
            }
            vkUpdateDescriptorSets(ctx.device, writes, null);
        }
    }

    /** Keeps the water plane and its reflection probe centered under the camera. */
    private void updateWaterFollow() {
        if (!renderSettings.water || !renderSettings.waterSettings.followCamera) return;
        // Only keeps the visible plane under the camera; no cube probe follows
        // the view now, so reflections cannot lag behind camera movement.

        RenderSettings.Water w = renderSettings.waterSettings;
        float dx = camera.position.x - w.centerX;
        float dz = camera.position.z - w.centerZ;
        // Focus jumps can be thousands of units; rebuild every face instead of
        // letting the probe lag behind for six frames.
        // No probe to refresh now; keeping the comment above documents why.
        w.centerX = camera.position.x;
        w.centerZ = camera.position.z;
    }

    /** Mouse wheel over the viewport changes WASD speed. */
    private void updateMoveSpeedFromWheel() {
        if (input.scrollY == 0) return;
        if (pickerContains((float) input.mouseX, (float) input.mouseY)) return;

        double wheel = Math.max(-MAX_WHEEL_STEP, Math.min(MAX_WHEEL_STEP, input.scrollY));
        moveSpeed = (float) Math.max(MIN_MOVE_SPEED,
                Math.min(MAX_MOVE_SPEED, moveSpeed + wheel * MOVE_SPEED_PER_WHEEL));
    }

    // ------------------------------------------------------------ camera modes

    /** Game mode moves only in the two axes of the user-selected gameplay plane. */
    private static void moveInGamePlane(onestep.gfx.Camera camera, float horizontal, float vertical) {
        switch (camera.plane()) {
            case XY -> camera.move(horizontal, vertical, 0f);
            case ZY -> camera.move(0f, vertical, horizontal);
            case XZ -> camera.move(horizontal, 0f, vertical);
        }
    }

    private static void rotateCameraDegrees(onestep.gfx.Camera camera, float dYaw, float dPitch) {
        camera.rotation((float) Math.toDegrees(camera.yaw()) + dYaw,
                (float) Math.toDegrees(camera.pitch()) + dPitch);
    }

    private void applyArrowRotation(onestep.gfx.Camera camera, float dt) {
        if (input.isKeyDown(GLFW_KEY_LEFT)) rotateCameraDegrees(camera, -68.8f * dt, 0f);
        if (input.isKeyDown(GLFW_KEY_RIGHT)) rotateCameraDegrees(camera, 68.8f * dt, 0f);
        if (input.isKeyDown(GLFW_KEY_UP)) rotateCameraDegrees(camera, 0f, 45.8f * dt);
        if (input.isKeyDown(GLFW_KEY_DOWN)) rotateCameraDegrees(camera, 0f, -45.8f * dt);
    }

    /** FPS mode owns the pointer; leaving it restores whatever cursor state the host requested. */
    private void applyCameraModeCursor(onestep.gfx.Camera.Mode mode) {
        boolean lock = mode == onestep.gfx.Camera.Mode.FPS;
        if (lock == fpsCursorLocked) return;
        fpsCursorLocked = lock;
        input.setCursorLocked(lock);
    }

    // ------------------------------------------------------------ per-frame

    public void update(float dt) {
        // Every buffer written below is indexed by ctx.currentFrame, the same slot
        // render() will submit this frame. Wait before those writes so a moving point
        // light cannot overwrite values a previous frame's GPU work is still reading.
        // beginFrame() waits again on the now-signalled fence, which is a no-op.
        if (ctx != null) ctx.waitForCurrentFrame();
        time += dt;
        scene.update(dt);
        processDroppedFiles();

        if (input.wasKeyPressed(GLFW_KEY_F3)) {
            renderSettings.bloom = !renderSettings.bloom;
            applyFeatureConstraints();
        }
        if (input.wasKeyPressed(GLFW_KEY_F6)) cycleReflectionDebug();

        // J/K/L select three independent camera objects rather than mutating one shared
        // camera. Editor (J) stays bound to the renderer backend; drone (K) and game (L)
        // own separate backends and are copied into the renderer only for drawing.
        if (input.wasKeyPressed(GLFW_KEY_J)) onestep.gfx.Camera.enterEditorMode();
        if (input.wasKeyPressed(GLFW_KEY_K)) onestep.gfx.Camera.enterDroneMode();
        // L adopts the user-defined camera; Camera owns the missing-camera guard and log.
        // Game mode deliberately applies no camera movement here: game code owns the camera.
        if (input.wasKeyPressed(GLFW_KEY_L)) onestep.gfx.Camera.enterGameMode();
        onestep.gfx.Camera activeCamera = onestep.gfx.Camera.current();
        onestep.gfx.Camera.Mode mode = activeCamera.mode();
        applyCameraModeCursor(mode);
        boolean externalCamera = activeCamera != onestep.gfx.Camera.editorCamera();
        editorInteractionsActive = renderSettings.editorInteractions
                && mode == onestep.gfx.Camera.Mode.EDITOR && !externalCamera;

        int ew = ctx.swapChainExtent.width();
        int eh = Math.max(1, ctx.swapChainExtent.height());
        boolean pickerConsumed = false;
        boolean structureConsumed = false;
        boolean overGui = false;

        if (editorInteractionsActive) {
            pickerConsumed = updateColorPicker();
            overGui = pickerContains((float) input.mouseX, (float) input.mouseY);

            structureConsumed = structureEditor.update(input, camera, ew, eh,
                    overGui || pickerConsumed);
            // A structure that was just dragged/resized becomes the gizmo's target too.
            if (structureConsumed && structureEditor.selected() != null) {
                gizmo.setSelected(structureEditor.selected());
            }
            handleEditorShortcuts();
        }

        float speed = moveSpeed * dt;
        boolean ctrl = input.isControlDown();
        if (!ctrl) {
            if (mode == onestep.gfx.Camera.Mode.FPS) {
                activeCamera.forward(cameraAxisA);
                if (input.isKeyDown(GLFW_KEY_W)) activeCamera.move(cameraAxisA.x * speed, cameraAxisA.y * speed, cameraAxisA.z * speed);
                if (input.isKeyDown(GLFW_KEY_S)) activeCamera.move(-cameraAxisA.x * speed, -cameraAxisA.y * speed, -cameraAxisA.z * speed);
                activeCamera.right(cameraAxisB);
                if (input.isKeyDown(GLFW_KEY_A)) activeCamera.move(-cameraAxisB.x * speed, 0f, -cameraAxisB.z * speed);
                if (input.isKeyDown(GLFW_KEY_D)) activeCamera.move(cameraAxisB.x * speed, 0f, cameraAxisB.z * speed);
                if (input.isKeyDown(GLFW_KEY_SPACE)) activeCamera.move(0f, speed, 0f);
                if (input.isKeyDown(GLFW_KEY_LEFT_SHIFT)) activeCamera.move(0f, -speed, 0f);
            }
            // Mode.GAME has no built-in movement branch. The game loop moves/rotates
            // the active camera explicitly and the renderer only copies it to the backend.
        }

        if (mode == onestep.gfx.Camera.Mode.EDITOR) {
            if (!overGui && input.scrollY != 0) {
                double wheel = Math.max(-MAX_WHEEL_STEP, Math.min(MAX_WHEEL_STEP, input.scrollY));
                // Pan is inverse to zoom: scroll down (negative wheel, zoom out) increases
                // world units per pixel; scroll up (zoom in) reduces it.
                editorPanMultiplier = (float) Math.max(MIN_EDITOR_PAN,
                        Math.min(MAX_EDITOR_PAN,
                                editorPanMultiplier - (float) wheel * EDITOR_PAN_PER_WHEEL));
                activeCamera.forward(cameraAxisA);
                activeCamera.move(cameraAxisA.x * (float) wheel, cameraAxisA.y * (float) wheel,
                        cameraAxisA.z * (float) wheel);
            }
            if (input.isMouseDown(GLFW_MOUSE_BUTTON_MIDDLE)) {
                if (input.isKeyDown(GLFW_KEY_LEFT_SHIFT)) {
                    activeCamera.right(cameraAxisA);
                    activeCamera.up(cameraAxisB);
                    float panScale = EDITOR_PAN_WORLD_PER_PIXEL * editorPanMultiplier;
                    float rx = -input.mouseDeltaX() * panScale;
                    float uy = input.mouseDeltaY() * panScale;
                    activeCamera.move(cameraAxisA.x * rx + cameraAxisB.x * uy,
                            cameraAxisA.y * rx + cameraAxisB.y * uy,
                            cameraAxisA.z * rx + cameraAxisB.z * uy);
                } else {
                    rotateCameraDegrees(activeCamera,
                            -input.mouseDeltaX() * MOUSE_LOOK_DEGREES_PER_PIXEL,
                            -input.mouseDeltaY() * MOUSE_LOOK_DEGREES_PER_PIXEL);
                }
            }
            applyArrowRotation(activeCamera, dt);
        } else if (mode == onestep.gfx.Camera.Mode.FPS) {
            updateMoveSpeedFromWheel();
            rotateCameraDegrees(activeCamera,
                    -input.mouseDeltaX() * MOUSE_LOOK_DEGREES_PER_PIXEL,
                    -input.mouseDeltaY() * MOUSE_LOOK_DEGREES_PER_PIXEL);
            applyArrowRotation(activeCamera, dt);
        }

        Object previousGizmoSelection = gizmo == null ? null : gizmo.getSelection();
        if (editorInteractionsActive) {
            if (!pickerConsumed && !structureConsumed && !structureEditor.dragging()) {
                handleLightMarkerInteraction(ew, eh, overGui);
            }
            if (gizmo != null && !overGui && !pickerConsumed && !structureConsumed
                    && !structureEditor.dragging()) {
                gizmo.update(input, camera, scene, ew, eh, overGui || dragLight != null);
            }
            // Interior clicks fall through to entity/light picking; that selection wins over
            // the structure region so the HUD and focus commands reflect what was clicked.
            if (gizmo != null && gizmo.getSelection() != null
                    && gizmo.getSelection() != previousGizmoSelection
                    && structureEditor.selected() != null) {
                structureEditor.select(null);
            }
        }

        activeCamera.update(dt);
        if (externalCamera) activeCamera.applyTo(camera);
        // Never copy an external drone/game camera back into the editor camera: that was
        // the reason L corrupted the state restored by J/K.

        syncManifestTransforms();
        updateWaterFollow();
        writeInstanceData();
        writeLightData();
        if (renderSettings.shadows && renderSettings.sunShadows) updateShadowCamera();

        camera.view(viewMatrix);
        camera.projection(projMatrix, (float) ew / eh);

        // TAA needs a jittered projection for scene rendering but an unjittered one
        // for velocity and history reprojection. PostProcessPass owns that split.
        float[] jitter = postProcess.beginFrame(viewMatrix, projMatrix, renderSettings.taa, ew, eh);
        renderProjMatrix.set(projMatrix);
        if (renderSettings.taa) {
            renderProjMatrix.m02(renderProjMatrix.m02() + 2f * jitter[0] / ew);
            renderProjMatrix.m12(renderProjMatrix.m12() + 2f * jitter[1] / eh);
        }
        invViewProj.set(renderProjMatrix).mul(viewMatrix).invert();
        writeCompositeVelocityUbo(ew, eh);

        // Step 0.5: one camera snapshot per frame, copied from the matrices that go
        // into the camera UBO. prepareSprites and the mouse helpers read this only.
        onestep.internal.CameraState.current().update(viewMatrix, renderProjMatrix,
                camera.position, camera.nearPlane, camera.farPlane,
                (float) Math.toRadians(camera.fovDegrees), ew, eh,
                window.width, window.height);

        // Mirrored camera for planar water reflections. Reflecting the world
        // across y = level and viewing it with the normal camera is equivalent
        // to viewing the real scene from below the surface.
        float waterLevel = renderSettings.waterSettings.level;
        mirrorMatrix.identity().translate(0f, 2f * waterLevel, 0f).scale(1f, -1f, 1f);
        // JOML's two-argument mul(left, dest) stores into dest; use set()+mul()
        // so the source matrices are not overwritten while deriving the mirror.
        reflectionView.set(viewMatrix).mul(mirrorMatrix);
        reflectionViewProj.set(renderProjMatrix).mul(reflectionView);
        mirroredEye.set(camera.position.x, 2f * waterLevel - camera.position.y, camera.position.z);
        waterPass.writeSettings(ctx.device, renderSettings.waterSettings, time, reflectionViewProj);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.PointerBuffer pp = stack.mallocPointer(1);
            vkMapMemory(ctx.device, cameraUbo.memory, 0, CAMERA_UBO_SIZE, 0, pp);
            ByteBuffer buf = MemoryUtil.memByteBuffer(pp.get(0), CAMERA_UBO_SIZE);
            writeCameraUbo(buf, viewMatrix, renderProjMatrix, camera.position, lightViewProj,
                    renderSettings.shadows && renderSettings.sunShadows ? 1f : 0f,
                    albedoAtlas.tilesPerRow, albedoAtlas.tileSize * albedoAtlas.tilesPerRow,
                    renderSettings.pbr ? 1f : 0f);
            vkUnmapMemory(ctx.device, cameraUbo.memory);
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.PointerBuffer pp = stack.mallocPointer(1);
            vkMapMemory(ctx.device, frameUbo.memory, 0, FRAME_UBO_SIZE, 0, pp);
            writeFrameUbo(MemoryUtil.memByteBuffer(pp.get(0), FRAME_UBO_SIZE), ew, eh, dt);
            vkUnmapMemory(ctx.device, frameUbo.memory);
        }

        postProcess.setDepthMatrices(viewMatrix, invViewProj, camera.position,
                ew, eh, camera.nearPlane);

        if (renderSettings.taa != compositeTaaInput) {
            vkDeviceWaitIdle(ctx.device);
            compositeTaaInput = renderSettings.taa;
            postProcess.resetHistory();
            updateCompositeDescriptor();
        }
    }

    public void render() {
        if (window.isMinimized()) {
            onestep.internal.gfx3d.Draw3DQueue.discardActiveFrame();
            try { Thread.sleep(10); } catch (InterruptedException ignored) {}
            return;
        }
        if (window.resized || ctx.swapchainDirty) {
            recreateSizeDependentResources();
            window.resized = false;
            ctx.swapchainDirty = false;
        }

        int imageIndex = ctx.beginFrame();
        if (imageIndex < 0) {
            onestep.internal.gfx3d.Draw3DQueue.discardActiveFrame();
            return;
        }

        int drawWidth = ctx.swapChainExtent.width();
        int drawHeight = ctx.swapChainExtent.height();
        VkCommandBuffer cmd = ctx.getCurrentCommandBuffer();
        onestep.internal.gpu.FrameGpu.beginFrame(cmd, ctx.currentFrame, drawWidth, drawHeight); // M1c hook 1/3
        onestep.internal.gpu.FrameGpu.recordOffscreen(cmd);

        // 1. Shadow maps (depth only): sun, then local point/spot lights.
        if (renderSettings.shadows && renderSettings.sunShadows) renderShadowMap(cmd);
        renderLocalShadows(cmd);

        // 2. No cube probe is refreshed for water: with an empty black sky it
        // would only add stale, camera-dependent geometry reflections. IBL stays
        // available as an explicit opt-in for when a real skybox is added.
        if (renderSettings.ibl && !iblReady) {
            renderProbeFaces(cmd);
            iblBaker.bake(cmd, reflectionProbe.cubeView);
            iblReady = true;
            writeLightData();
        }

        // 2b. Opaque scene from the mirrored camera; the water shader samples it.
        renderPlanarReflection(cmd);

        // 3. Velocity first: it needs the same instance data but the unjittered
        // camera matrices stored by PostProcessPass.beginFrame().
        if (renderSettings.motionBlur || renderSettings.taa) {
            postProcess.recordVelocity(cmd, this::drawModels);
        }

        // 4. Opaque models, then sorted transparent surfaces (blended models,
        // camera-facing billboards and water) in the same HDR pass. Keeping them
        // in one pass preserves scene depth for hardware depth testing.
        onestep.internal.CameraState cameraState = onestep.internal.CameraState.current();
        onestep.internal.gpu.FrameGpu.prepareSprites(cmd, cameraState.view, cameraState.projection,
                cameraState.right, cameraState.up, drawWidth, drawHeight);
        onestep.internal.gpu.FrameGpu.prepareChunks(cmd, cameraState.view, cameraState.projection, cameraState);
        ctx.beginRenderPass(cmd, hdrRenderPass, hdrFramebuffer,
                drawWidth, drawHeight, 0f, 0f, 0f);
        drawModels(cmd, pipeline, descSet.set);
        drawTransparent(cmd);
        onestep.internal.gpu.FrameGpu.recordChunks(cmd);
        // Immediate solids write depth first; textured face quads then depth-test against
        // them instead of being painted over by the cube that carries them.
        onestep.internal.gpu.FrameGpu.recordDraw3D(cmd); // M3x immediate pass
        onestep.internal.gpu.FrameGpu.recordSprites(cmd);
        if (editorInteractionsActive) gizmo.endFrame(cmd, viewMatrix, projMatrix);
        vkCmdEndRenderPass(cmd);

        // 4b. Real frosted glass: snapshot the opaque scene, then draw deferred
        // glass faces into the same HDR target while sampling that snapshot.
        if (onestep.internal.gpu.FrameGpu.hasGlass()) {
            copyHdrForGlass(cmd);
            ctx.beginRenderPass(cmd, glassRenderPass, glassFramebuffer,
                    drawWidth, drawHeight, 0f, 0f, 0f, true);
            onestep.internal.gpu.FrameGpu.recordDraw3DGlass(cmd);
            vkCmdEndRenderPass(cmd);
        }

        // 5. Bloom, then depth-aware volumetric scattering.
        bloomPass.render(ctx, cmd, hdrTarget.imageView,
                ctx.swapChainExtent.width(), ctx.swapChainExtent.height());
        renderVolumetric(cmd);

        // 6. CryoTheatre-derived geometry/post passes. Everything is default-off;
        // disabled effects still bind legal fallback textures.
        postParams.ssao = renderSettings.ssao;
        postParams.motionBlur = renderSettings.motionBlur;
        postParams.taa = renderSettings.taa;
        postParams.ssaoRadius = renderSettings.ssaoRadius;
        postParams.ssaoBias = renderSettings.ssaoBias;
        postParams.ssaoStrength = renderSettings.ssaoStrength;
        postParams.tanHalfFovY = (float) Math.tan(Math.toRadians(camera.fovDegrees) * 0.5f);
        postParams.aspect = (float) ctx.swapChainExtent.width()
                / Math.max(1, ctx.swapChainExtent.height());
        postParams.nearPlane = camera.nearPlane;
        postParams.farPlane = camera.farPlane;
        postProcess.recordCompute(cmd, postParams);
        if (renderSettings.taa) {
            postProcess.recordTaa(cmd, hdrTarget.imageView, renderSettings.taaBlend);
        }

        // 6b. M5 custom post chain, after scene/post temporal work and before composite.
        List<PostChain.Entry> activePost = onestep.gfx.Effects.postChain().activeEntries();
        boolean postReady = postChainRuntime != null && postChainRuntime.ready(activePost);
        boolean postNow = !activePost.isEmpty() && postReady;
        if (!samePostChain(activePost, postChainEntries) || postNow != postChainActive) {
            // Chain and readiness changes are rare; a device wait keeps descriptor
            // rewrites out of in-flight frames without adding per-frame stalls.
            vkDeviceWaitIdle(ctx.device);
            if (postChainRuntime != null && !samePostChain(activePost, postChainEntries)) {
                postChainRuntime.invalidate();
            }
            postChainEntries = new ArrayList<>(activePost);
            postChainActive = postNow;
            updateCompositeDescriptor();
        }
        if (postNow) {
            long postSource = compositeTaaInput && postProcess != null
                    ? postProcess.taaOutputView() : hdrTarget.imageView;
            postChainRuntime.record(cmd, activePost, postSource,
                    postProcess != null ? postProcess.depthView() : ctx.depthImageView,
                    frameUbo, m5ParamMapped, M5_PARAM_SLOTS, M5_PARAM_STRIDE,
                    (int) m5FrameCounter);
        }

        // UI is drawn after temporal/post effects so it is never accumulated or blurred.
        // begin() always resets per-frame layers; blank games skip the draw entirely.
        ui.begin(ctx.swapChainExtent.width(), ctx.swapChainExtent.height());
        if (renderSettings.ui) drawEditorOverlays();

        ctx.beginRenderPass(cmd, compositeRenderPass, compositeFramebuffers.get(imageIndex),
                ctx.swapChainExtent.width(), ctx.swapChainExtent.height(), 0f, 0f, 0f, false);
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, compositePipeline.pipeline);
        bindDescriptor(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, compositePipeline.layout,
                compositeDescSet.set);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer pc = stack.malloc(48);
            pc.putFloat(bloomPass.enabled ? bloomPass.intensity : 0.0f)
                    .putFloat(renderSettings.volumetric ? renderSettings.fogStrength : 0f)
                    .putFloat(renderSettings.motionBlur ? 1f : 0f)
                    .putFloat(renderSettings.motionBlurStrength)
                    .putFloat(renderSettings.ssao ? 1f : 0f)
                    .putFloat(512f)      // max motion-blur radius in pixels
                    .putFloat(0.5f)      // ignore sub-pixel velocities
                    .putFloat(camera.nearPlane)
                    .putFloat(camera.farPlane)
                    .putFloat(0f).putFloat(0f).putFloat(0f)
                    .flip();
            vkCmdPushConstants(cmd, compositePipeline.layout,
                    VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
        }
        vkCmdDraw(cmd, 3, 1, 0, 0);
        onestep.internal.gpu.Overlay.record(cmd, imageIndex, ctx.swapChainExtent); // M1c hook 2/3

        if (renderSettings.ui) ui.endFrame(cmd);
        vkCmdEndRenderPass(cmd);

        recordFrameCapture(cmd, imageIndex, drawWidth, drawHeight);
        postProcess.endFrame();
        onestep.internal.gpu.FrameGpu.endFrame(); // M1c hook 3/3
        ctx.endFrame(imageIndex);
        finishFrameCapture();
    }

    /** Stable identity check for immutable {@link PostChain.Entry} values. */
    private static boolean samePostChain(List<PostChain.Entry> a, List<PostChain.Entry> b) {
        if (a == b) return true;
        if (a == null || b == null || a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            PostChain.Entry x = a.get(i), y = b.get(i);
            if (!x.name().equals(y.name()) || x.shader() != y.shader()
                    || x.stage() != y.stage() || x.enabled() != y.enabled()
                    || Float.compare(x.resolutionScale(), y.resolutionScale()) != 0) return false;
        }
        return true;
    }

    /** Records a one-shot copy of the composed swapchain image into a host-visible buffer. */
    private void recordFrameCapture(VkCommandBuffer cmd, int imageIndex, int width, int height) {
        if (captureRequested == null || captureBuffer != null) return;
        long image = ctx.swapChainImages.get(imageIndex);
        captureWidth = width;
        captureHeight = height;
        captureFence = ctx.currentFrame;
        capturePath = captureRequested;
        captureRequested = null;
        captureBuffer = GpuBuffer.create(ctx.device, onestep.internal.gpu.FrameGpu.gpuAllocator(),
                (long) width * height * 4L, VK_BUFFER_USAGE_TRANSFER_DST_BIT, true, "frame-capture");
        ImageBarrier.transition(cmd, image, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack)
                    .bufferOffset(0).bufferRowLength(width).bufferImageHeight(height)
                    .imageSubresource(s -> s.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .mipLevel(0).baseArrayLayer(0).layerCount(1))
                    .imageExtent(e -> e.width(width).height(height).depth(1));
            vkCmdCopyImageToBuffer(cmd, image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    captureBuffer.buffer, region);
        }
        ImageBarrier.transition(cmd, image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT,
                VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0);
    }

    /** Waits for the capture's frame fence, writes the PNG and releases the readback buffer. */
    private void finishFrameCapture() {
        if (captureBuffer == null) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkWaitForFences(ctx.device, stack.longs(ctx.frameFence(captureFence)), true, Long.MAX_VALUE);
        }
        try {
            int w = captureWidth, h = captureHeight;
            BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            ByteBuffer src = captureBuffer.mapped().duplicate();
            src.order(ByteOrder.LITTLE_ENDIAN);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int i = (y * w + x) * 4;
                    int b = src.get(i) & 0xFF, g = src.get(i + 1) & 0xFF, r = src.get(i + 2) & 0xFF;
                    int argb = 0xFF000000 | (r << 16) | (g << 8) | b;
                    // Swapchain row 0 is the top row; do not vertically flip the
                    // readback or captures disagree with what is shown on screen.
                    image.setRGB(x, y, argb);
                }
            }
            File out = new File(capturePath);
            if (out.getParentFile() != null) out.getParentFile().mkdirs();
            ImageIO.write(image, "PNG", out);
            Log.info("Renderer: captured %dx%d frame to %s", w, h, capturePath);
        } catch (Exception e) {
            Log.warn("Renderer: frame capture failed: %s", e.getMessage());
        } finally {
            captureBuffer.destroy();
            captureBuffer = null;
            capturePath = null;
        }
    }

    private void drawEditorOverlays() {
        onestep.gfx.Camera.Mode mode = onestep.gfx.Camera.current().mode();
        if (mode == onestep.gfx.Camera.Mode.GAME || !editorInteractionsActive) return;
        drawLightMarkers();
        drawColorPicker();
    }

    private static String onOff(boolean value) { return value ? "ON" : "OFF"; }

    /** Centres the selected entity or light on screen without changing the view angle. */
    private void focusSelected() {
        Object selected = gizmo.getSelection() != null ? gizmo.getSelection() : structureEditor.selected();
        if (selected instanceof StructureGizmo s) {
            camera.focusOn(s.center(), s.boundingRadius());
        } else if (selected instanceof Entity e) {
            Vec3f center = e.worldBounds.center();
            Vec3f size = e.worldBounds.size();
            camera.focusOn(center, Math.max(size.x, Math.max(size.y, size.z)));
        } else if (selected instanceof LightEntity l) {
            camera.focusOn(l.position, l.radius);
        }
    }

    private static String f2(float v) { return String.format("%.2f", v); }

    /** Called once per frame by the loop after rendering. */
    public void endFrame() {
        if (input != null) input.endFrame();
    }

    private void recreateSizeDependentResources() {
        vkDeviceWaitIdle(ctx.device);
        destroySizeDependentTargets();
        ctx.recreateSwapChain();
        createSizeDependentTargets();
        if (postChainRuntime != null) {
            postChainRuntime.resize(ctx.swapChainExtent.width(), ctx.swapChainExtent.height());
        }
        postProcess.resize(ctx.swapChainExtent.width(), ctx.swapChainExtent.height(),
                ctx.depthImage, ctx.depthImageView);
        volumetricPass.resize(ctx.device, ctx.physicalDevice,
                ctx.swapChainExtent.width(), ctx.swapChainExtent.height());
        volumetricPass.updateDepthView(ctx.device, cameraUbo, lightUbo, spotLightSsbo,
                ctx.depthImageView);
        bloomPass.hdrImageView = hdrTarget.imageView;
        bloomPass.create(ctx.device, ctx.physicalDevice, ctx.commandPool, ctx.graphicsQueue);
        bloomPass.resize(ctx.swapChainExtent.width(), ctx.swapChainExtent.height());
        makeBloomResultShaderRead();
        updateCompositeDescriptor();
        createPlanarReflection();
        writeSceneDescriptors(descSet, cameraUbo.buffer, 0,
                planarReflection.view, planarReflection.sampler);
        for (int i = 0; i < ReflectionProbe.FACES; i++) {
            writeSceneDescriptors(probeDescSets[i], reflectionProbe.cameraUbo.buffer,
                    (long) i * ReflectionProbe.CAMERA_UBO_SIZE,
                    albedoAtlas.imageView, albedoAtlas.sampler);
        }
        writeSceneDescriptors(reflectionDescSet, planarReflection.cameraUbo.buffer, 0,
                albedoAtlas.imageView, albedoAtlas.sampler);
    }

    // ------------------------------------------------------------ teardown

    public void cleanup() {
        vkDeviceWaitIdle(ctx.device);

        if (modelManifest != null && manifestDirty) {
            syncManifestTransforms();
            modelManifest.save();
            manifestDirty = false;
        }
        if (input != null) input.destroy();

        pipeline.destroy(ctx.device);
        if (transparentPipeline != null) transparentPipeline.destroy(ctx.device);
        if (billboardTransparentPipeline != null) billboardTransparentPipeline.destroy(ctx.device);
        compositePipeline.destroy(ctx.device);
        if (postChainRuntime != null) {
            postChainRuntime.destroy();
            postChainRuntime = null;
        }

        if (waterPass != null) waterPass.destroy(ctx.device);
        if (planarReflection != null) planarReflection.destroy(ctx.device);
        if (iblBaker != null) iblBaker.destroy(ctx.device);
        if (reflectionProbe != null) reflectionProbe.destroy(ctx.device);
        if (iblSampler != 0) vkDestroySampler(ctx.device, iblSampler, null);
        if (volumetricPass != null) volumetricPass.destroy(ctx.device);
        if (postProcess != null) postProcess.close();
        if (localShadows != null) localShadows.destroy(ctx.device);
        if (shadowPipeline != null) shadowPipeline.destroy(ctx.device);
        if (shadowDescPool != 0) vkDestroyDescriptorPool(ctx.device, shadowDescPool, null);
        if (shadowDescLayout != null) shadowDescLayout.destroy(ctx.device);
        if (shadowMap != null) shadowMap.destroy(ctx.device);

        destroySizeDependentTargets();
        vkDestroyRenderPass(ctx.device, hdrRenderPass, null);
        vkDestroyRenderPass(ctx.device, glassRenderPass, null);
        vkDestroyRenderPass(ctx.device, compositeRenderPass, null);

        if (glassSampler != 0) vkDestroySampler(ctx.device, glassSampler, null);
        if (glassDescPool != 0) vkDestroyDescriptorPool(ctx.device, glassDescPool, null);
        if (glassDescLayout != null) glassDescLayout.destroy(ctx.device);

        vkDestroySampler(ctx.device, compositeSampler, null);
        vkDestroyDescriptorPool(ctx.device, compositeDescPool, null);
        compositeDescLayout.destroy(ctx.device);

        vkDestroyDescriptorPool(ctx.device, descPool, null);
        descLayout.destroy(ctx.device);
        if (m5ParamPool != 0) vkDestroyDescriptorPool(ctx.device, m5ParamPool, null);
        if (m5ParamLayout != null) m5ParamLayout.destroy(ctx.device);

        for (GpuModel model : models) model.destroy(ctx.device);

        cameraUbo.destroy(ctx.device);
        if (compositeVelocityUbo != null) compositeVelocityUbo.destroy(ctx.device);
        if (frameUbo != null) frameUbo.destroy(ctx.device);
        if (m5ParamMapped != null && m5ParamUbo != null) {
            vkUnmapMemory(ctx.device, m5ParamUbo.memory);
            m5ParamMapped = null;
        }
        if (m5ParamUbo != null) m5ParamUbo.destroy(ctx.device);
        lightUbo.destroy(ctx.device);
        spotLightSsbo.destroy(ctx.device);
        instanceSsbo.destroy(ctx.device);
        materialSsbo.destroy(ctx.device);

        albedoAtlas.destroy(ctx.device);
        normalAtlas.destroy(ctx.device);
        roughnessAtlas.destroy(ctx.device);
        metallicAtlas.destroy(ctx.device);
        aoAtlas.destroy(ctx.device);

        if (ui != null) ui.cleanup();
        if (gizmo != null) gizmo.cleanup();
        if (structureEditor != null) structureEditor.shutdown();
        ctx.cleanup();
    }

    // ------------------------------------------------------------ accessors

    /** Live renderer instance; used by the public onestep API. */
    public static Renderer current() { return current; }

    public Scene getScene() { return scene; }
    public StructureEditor structureEditor() { return structureEditor; }
    public Camera getCamera() { return camera; }
    public Input getInput() { return input; }
    public RenderSettings settings() { return renderSettings; }
    /** Public post-effect parameters. Library use only; never expose Vulkan types. */
    public PostProcessPass.Params postParams() { return postParams; }
    public BloomPass bloomPass() { return bloomPass; }
    public Input input() { return input; }
    public Config config() { return config; }
    public onestep.gfx.Camera publicCamera() { return publicCamera; }
    public VulkanContext getContext() { return ctx; }
    /** Toggles presentation vsync; the swapchain is rebuilt on the next frame. */
    public void setVsync(boolean enabled) {
        if (config != null) config.vsync = enabled;
        if (ctx != null) ctx.setVsync(enabled);
    }
    public boolean vsync() { return ctx != null ? ctx.vsync() : config != null && config.vsync; }
    public String presentModeName() { return ctx != null ? ctx.presentModeName() : "FIFO"; }
    public Window getWindow() { return window; }
    public long getHdrRenderPass() { return hdrRenderPass; }
    /** LOAD-based HDR pass used only by deferred screen-space glass. */
    public long getGlassRenderPass() { return glassRenderPass; }
    public long getGlassDescriptorLayout() { return glassDescLayout == null ? 0L : glassDescLayout.layout; }
    public long getGlassDescriptorSet() { return glassDescSet == null ? 0L : glassDescSet.set; }
    public long getCompositeRenderPass() { return compositeRenderPass; }
    public GraphicsPipeline getPipeline() { return pipeline; }
    public DescriptorSet getDescriptorSet() { return descSet; }

    /** M5 internal hook: mapped frame-uniform UBO (binding 18) shared with 2D shaders. */
    public Buffer m5FrameBuffer() { return frameUbo; }

    /** M5 internal hook: mapped parameter UBO used by generated material shaders. */
    public Buffer m5ParamBuffer() { return m5ParamUbo; }

    /** M5 internal hook: the single persistent mapping shared by all parameter writers. */
    public ByteBuffer m5ParamMapped() { return m5ParamMapped; }

    public static int m5ParamSlotCount() { return M5_PARAM_SLOTS; }
    public static int m5ParamStride() { return M5_PARAM_STRIDE; }

    /** Allocates and writes a descriptor set for set 1 generated-shader material parameters. */
    public DescriptorSet allocateM5ParamSet() {
        if (m5ParamPool == 0 || m5ParamUbo == null) return null;
        DescriptorSet set = DescriptorSet.allocate(ctx.device, m5ParamPool, m5ParamLayout.layout);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorBufferInfo.Buffer info = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(m5ParamUbo.buffer).offset(0).range(M5_PARAM_STRIDE);
            VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(set.set).dstBinding(0).dstArrayElement(0).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC).pBufferInfo(info);
            vkUpdateDescriptorSets(ctx.device, write, null);
        }
        return set;
    }

    /** Descriptor layout for set 1 generated-shader material parameters. */
    public long m5ParamLayout() { return m5ParamLayout == null ? 0L : m5ParamLayout.layout; }

    /**
     * Applies dependencies between code-facing feature switches. PBR off means
     * simple diffuse shading only: IBL, environment capture, water GGX glints and
     * screen-space ambient occlusion are all forced off with it.
     */
    public void applyFeatureConstraints() {
        if (!renderSettings.pbr) {
            renderSettings.ibl = false;
            renderSettings.environmentCubemap = false;
            renderSettings.water = false;
            renderSettings.waterSettings.planarReflection = false;
            renderSettings.ssao = false;
        }
        if (bloomPass != null) bloomPass.enabled = renderSettings.bloom;
    }

    /** Sets the directional light without exposing Vulkan or legacy shader types. */
    public void setSun(float r, float g, float b, float intensity, onestep.math.Vec3 direction) {
        sunColor.set(Math.max(0f, r), Math.max(0f, g), Math.max(0f, b));
        directionalIntensity = Math.max(0f, intensity);
        if (direction != null) sunDir.set(direction.x, direction.y, direction.z).normalize();
    }

    public onestep.math.Color sunColor() {
        return onestep.math.Color.rgb(sunColor.x, sunColor.y, sunColor.z);
    }

    public float sunIntensity() { return directionalIntensity; }

    public onestep.math.Vec3 sunDirection() {
        return new onestep.math.Vec3(sunDir.x, sunDir.y, sunDir.z);
    }

    /** Debug only: cycles water mirror view from shaded to raw texture to UVs. */
    public void cycleReflectionDebug() {
        renderSettings.waterSettings.reflectionDebug = (renderSettings.waterSettings.reflectionDebug + 1) % 3;
        Log.info("Water mirror debug: %s (F6)", reflectionDebugName());
    }

    public int reflectionDebug() { return renderSettings.waterSettings.reflectionDebug; }

    /**
     * Debug-only camera placement used by M3a verification samples. This is not
     * a public Camera/Scene API and does not change the accepted M1c renderer.
     */
    public void setCameraPosition(float x, float y, float z) {
        camera.position.set(x, y, z);
    }

    public String cameraPositionString() {
        return String.format("%.2f,%.2f,%.2f", camera.position.x, camera.position.y, camera.position.z);
    }

    /** Disables time-dependent passes for deterministic shader behaviour captures. */
    public void setShaderProofMode() {
        renderSettings.water = false;
        renderSettings.volumetric = false;
        renderSettings.ssao = false;
        renderSettings.taa = false;
        renderSettings.motionBlur = false;
    }

    /** Requests a lossless readback of the next composed swapchain image. Debug/verification only. */
    public void captureNextFrame(String path) {
        if (path == null || path.isBlank()) return;
        captureRequested = path;
    }

    public long getShadowRenderPass() { return shadowMap == null ? 0L : shadowMap.renderPass; }
    public long getShadowDescriptorLayout() { return shadowDescLayout == null ? 0L : shadowDescLayout.layout; }
    public long getHdrDescriptorSet() { return descSet == null ? 0L : descSet.set; }
    public long getHdrDescriptorLayout() { return descLayout == null ? 0L : descLayout.layout; }

    private String reflectionDebugName() {
        return switch (renderSettings.waterSettings.reflectionDebug) {
            case 1 -> "RAW MIRROR";
            case 2 -> "MIRROR UV";
            default -> "SHADED";
        };
    }

    public boolean shouldClose() { return window.shouldClose(); }
    public void pollEvents() { window.pollEvents(); }
}