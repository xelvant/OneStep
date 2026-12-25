package core;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;
import vulkan.Buffer;
import vulkan.DescriptorSet;
import vulkan.DescriptorSetsLayout;
import vulkan.GraphicsPipeline;
import vulkan.ShaderManager;
import vulkan.Texture;
import vulkan.VulkanContext;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Layered immediate-mode UI renderer used by the editor.
 *
 * <p>Adapted from CryoTheatre's EditorUiRenderer: the layer model, ordered draw-command replay,
 * rounded primitives, tooltip/card-grid helpers and resize state machine are retained. The Vulkan
 * plumbing was rewritten for OneStep's wrappers (no {@code GpuTexture}, {@code UiFont}, CT pipeline
 * helpers or CT render-pass statics), and the original GUI shader's pixel coordinate convention is
 * preserved so the existing editor layout stays right-way-up.
 *
 * <p>Draw calls target the active layer (PANELS by default). Layers paint in ordinal order:
 * PANELS -&gt; DROPDOWNS -&gt; TOOLTIPS -&gt; ALWAYS_ON_TOP. Within a layer, every public draw call
 * appends one command, so mixed rect/text/image calls replay in true call order.
 */
public final class EditorUIRenderer implements AutoCloseable {
    private static final int MAX_FLOATS = 1 << 20;
    private static final int FLOATS_PER_VERTEX = 8; // pos2, uv2, color4 (matches gui.vert)
    private static final int MAX_VERTICES = MAX_FLOATS / FLOATS_PER_VERTEX;
    private static final int MAX_DESCRIPTOR_SETS = 64;
    private static final int CORNER_SEGMENTS = 20;
    private static final float DEFAULT_TEXT_SIZE = 13f;

    protected static float deltaTime;

    // ------------------------------------------------------------------ layers

    public enum UiLayer {
        PANELS, DROPDOWNS, TOOLTIPS, ALWAYS_ON_TOP
    }

    private static final UiLayer[] LAYER_DRAW_ORDER = UiLayer.values();

    private enum CommandType { FLAT, TEXT, IMAGE }

    /** Mutable draw command; instances are pooled per layer and reused every frame. */
    private static final class DrawCommand {
        private CommandType type;
        private int vertexStart, vertexCount;
        private Texture texture;

        DrawCommand set(CommandType type, int vertexStart, int vertexCount, Texture texture) {
            this.type = type;
            this.vertexStart = vertexStart;
            this.vertexCount = vertexCount;
            this.texture = texture;
            return this;
        }

        CommandType type() { return type; }
        int vertexStart() { return vertexStart; }
        int vertexCount() { return vertexCount; }
        Texture texture() { return texture; }
    }

    /** Mutable screen-space rectangle; retained from the CryoTheatre helper API. */
    public static final class Rect {
        private float x, y, width, height;

        public Rect(float x, float y, float width, float height) {
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }

        public float x() { return x; }
        public float y() { return y; }
        public float width() { return width; }
        public float height() { return height; }

        public void set(float x, float y, float width, float height) {
            this.x = x;
            this.y = y;
            this.width = Math.max(0f, width);
            this.height = Math.max(0f, height);
        }
    }

    /** Growable float buffer; avoids boxing every vertex into a List<Float>. */
    private static final class FloatArray {
        private float[] data;
        private int size;

        FloatArray(int capacity) {
            data = new float[Math.max(FLOATS_PER_VERTEX, capacity)];
        }

        void add(float x, float y, float u, float v, float r, float g, float b, float a) {
            ensureCapacity(size + FLOATS_PER_VERTEX);
            data[size++] = x;
            data[size++] = y;
            data[size++] = u;
            data[size++] = v;
            data[size++] = r;
            data[size++] = g;
            data[size++] = b;
            data[size++] = a;
        }

        void addFrom(FloatArray source, int maxVertices) {
            int copyFloats = Math.min(source.size, Math.max(0, maxVertices) * FLOATS_PER_VERTEX);
            if (copyFloats == 0) return;
            ensureCapacity(size + copyFloats);
            System.arraycopy(source.data, 0, data, size, copyFloats);
            size += copyFloats;
        }

        int floats() { return size; }
        int vertices() { return size / FLOATS_PER_VERTEX; }
        void clear() { size = 0; }

        private void ensureCapacity(int required) {
            if (required <= data.length) return;
            int capacity = data.length;
            while (capacity < required) capacity *= 2;
            float[] grown = new float[capacity];
            System.arraycopy(data, 0, grown, 0, size);
            data = grown;
        }
    }

    @SuppressWarnings("serial")
    private final class LayerData {
        final FloatArray vertices = new FloatArray(4096);
        final List<DrawCommand> commands = new ArrayList<>();
        private final List<DrawCommand> commandPool = new ArrayList<>();
        private int pooledCommands;

        private int pendingStart = -1;
        private CommandType pendingType;
        private Texture pendingTexture;

        void reset() {
            vertices.clear();
            commands.clear();
            pooledCommands = 0;
            pendingStart = -1;
            pendingType = null;
            pendingTexture = null;
        }

        void beginCommand(CommandType type, Texture texture) {
            pendingStart = vertices.vertices();
            pendingType = type;
            pendingTexture = texture;
        }

        void endCommand() {
            if (pendingStart < 0 || pendingType == null) return;
            int count = vertices.vertices() - pendingStart;
            if (count > 0) {
                DrawCommand command;
                if (pooledCommands < commandPool.size()) {
                    command = commandPool.get(pooledCommands);
                } else {
                    command = new DrawCommand();
                    commandPool.add(command);
                }
                pooledCommands++;
                commands.add(command.set(pendingType, pendingStart, count, pendingTexture));
            }
            pendingStart = -1;
            pendingType = null;
            pendingTexture = null;
        }

        void addVertex(float x, float y, float u, float v, float r, float g, float b, float a) {
            if (vertices.vertices() >= MAX_VERTICES) return;
            vertices.add(x, y, u, v, r, g, b, a);
        }

        void close() {
            // CPU-side arrays are GC-managed; GPU buffers are shared per frame.
        }
    }

    /** Reusable scrollable card grid with edge squash/fade, ported from the copied renderer. */
    public final class ScrollableCardGrid<T> {
        public static final float CELL_SIZE = 72f;
        public static final float CELL_PADDING = 8f;
        private static final float BEVEL_FRACTION = 0.045f;

        private float scrollOffset;
        private float scrollTarget;

        public void draw(Rect area, List<T> items, double[] mouse, double scrollY,
                         boolean inputBlocked, CellRenderer<T> drawCell) {
            if (area == null || items == null || items.isEmpty()) return;

            float cellStride = CELL_SIZE + CELL_PADDING;
            int columns = Math.max(1, (int) ((area.width() - CELL_PADDING) / cellStride));
            int rows = (items.size() + columns - 1) / columns;
            float contentHeight = rows * cellStride;
            float bevelHeight = area.height() * BEVEL_FRACTION;
            float viewHeight = area.height() - CELL_PADDING * 2f;
            float maxScroll = Math.max(0f, contentHeight - viewHeight + bevelHeight);

            boolean hovered = !inputBlocked && inside(area, mouse);
            if (hovered && scrollY != 0) {
                scrollTarget = clamp(scrollTarget + (float) (-scrollY) * 28f, 0f, maxScroll);
            }
            scrollTarget = clamp(scrollTarget, 0f, maxScroll);
            float delta = scrollTarget - scrollOffset;
            scrollOffset = Math.abs(delta) < 0.05f ? scrollTarget : scrollOffset + delta * 0.35f;

            float topBound = area.y();
            float bottomBound = area.y() + area.height();
            for (int i = 0; i < items.size(); i++) {
                int col = i % columns;
                int row = i / columns;
                float cellX = area.x() + CELL_PADDING + col * cellStride;
                float cellY = area.y() + CELL_PADDING + bevelHeight + row * cellStride - scrollOffset;
                if (cellY + CELL_SIZE <= topBound || cellY >= bottomBound) continue;

                float topIntrusion = clamp01((topBound + bevelHeight - cellY) / bevelHeight);
                float bottomIntrusion = clamp01((cellY + CELL_SIZE - (bottomBound - bevelHeight)) / bevelHeight);
                float intrusion = Math.max(topIntrusion, bottomIntrusion);
                if (intrusion >= 0.98f) continue;

                float squash = 1f - intrusion * intrusion * 0.85f;
                float alpha = 1f - intrusion;
                float cellH = CELL_SIZE * squash;
                float topAnchoredY = topBound - (CELL_SIZE * squash - CELL_SIZE);
                float drawnY = cellY + (topAnchoredY - cellY) * topIntrusion;
                Rect cellRect = new Rect(cellX, drawnY, CELL_SIZE, cellH);
                Rect hitbox = new Rect(cellX, cellY, CELL_SIZE, CELL_SIZE);
                boolean cellHovered = !inputBlocked && intrusion < 0.6f && inside(hitbox, mouse);
                drawCell.render(items.get(i), cellRect, squash, alpha, cellHovered);
            }
        }

        public void resetScroll() {
            scrollOffset = 0f;
            scrollTarget = 0f;
        }

        private float clamp01(float v) { return Math.max(0f, Math.min(1f, v)); }

        @FunctionalInterface
        public interface CellRenderer<T> {
            void render(T item, Rect cellRect, float squash, float alpha, boolean hovered);
        }
    }

    @SuppressWarnings("unchecked")
    private final Map<UiLayer, LayerData>[] layersPerFrame =
            (Map<UiLayer, LayerData>[]) new EnumMap[VulkanContext.MAX_FRAMES_IN_FLIGHT];

    private final Deque<UiLayer> layerStack = new ArrayDeque<>();
    private UiLayer currentLayer = UiLayer.PANELS;
    private int currentFrameIndex;

    // Reused by endFrame/draw; UI is rebuilt every frame but capacity persists.
    private final FloatArray packedVertices = new FloatArray(Math.min(MAX_FLOATS, 4096));
    private final int[] packedBaseVertex = new int[LAYER_DRAW_ORDER.length];
    private final int[] packedCopiedVertices = new int[LAYER_DRAW_ORDER.length];
    private final long[] zeroBufferOffset = {0};
    private final long[] vertexBufferBinding = new long[1];
    private final long[] descriptorBinding = new long[1];

    // ------------------------------------------------------------------ GPU

    private VulkanContext ctx;
    private GraphicsPipeline pipeline;
    private GraphicsPipeline imagePipeline;
    private DescriptorSetsLayout samplerLayout;
    private long descriptorPool;
    private DescriptorSet fontDescriptor;
    private FontAtlas font;
    private float fontScale = 1f;

    private final Buffer[] vertexBuffers = new Buffer[VulkanContext.MAX_FRAMES_IN_FLIGHT];
    private final Map<Texture, DescriptorSet> imageDescriptors = new IdentityHashMap<>();

    private int width = 1;
    private int height = 1;
    private float clipX0, clipY0, clipX1, clipY1;

    // Drag/resize state retained from the copied renderer. OneStep's Window does not expose the
    // CryoTheatre cursor API, so applyCursor remains a no-op hook for subclasses/hosts.
    private static final float RESIZE_HANDLE = 6f;
    private Rect draggingRect;
    private boolean draggingH;
    private boolean draggingV;
    private float smoothMouseX;
    private float smoothMouseY;
    private float lastMouseX;
    private float lastMouseY;
    private double[] uiMouse;
    private boolean uiMouseDown;
    protected long default_cursor;
    protected long resize_h;
    protected long resize_v;

    public void init(VulkanContext context, long renderPass) {
        this.ctx = context;
        this.font = new FontAtlas(ctx.device, ctx.physicalDevice, ctx.commandPool, ctx.graphicsQueue,
                "C:/Windows/Fonts/segoeui.ttf",
                "C:/Windows/Fonts/arial.ttf",
                "C:/Windows/Fonts/consola.ttf",
                "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
                "/System/Library/Fonts/Helvetica.ttc");

        samplerLayout = DescriptorSetsLayout.create(ctx.device,
                new int[]{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER},
                new int[]{VK_SHADER_STAGE_FRAGMENT_BIT});

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer size = VkDescriptorPoolSize.calloc(1, stack)
                    .type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(MAX_DESCRIPTOR_SETS);
            VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .pPoolSizes(size)
                    .maxSets(MAX_DESCRIPTOR_SETS);
            java.nio.LongBuffer pPool = stack.mallocLong(1);
            if (vkCreateDescriptorPool(ctx.device, info, null, pPool) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create UI descriptor pool");
            }
            descriptorPool = pPool.get(0);
        }

        pipeline = GraphicsPipeline.create(ctx.device, renderPass, samplerLayout.layout,
                ShaderManager.loadSpv("shaders/gui_vert.spv"),
                ShaderManager.loadSpv("shaders/gui_frag.spv"),
                GraphicsPipeline.VertexFormat.GUI, false, false, true,
                VK_COMPARE_OP_ALWAYS, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);

        imagePipeline = GraphicsPipeline.create(ctx.device, renderPass, samplerLayout.layout,
                ShaderManager.loadSpv("shaders/gui_vert.spv"),
                ShaderManager.loadSpv("shaders/ui_image_frag.spv"),
                GraphicsPipeline.VertexFormat.GUI, false, false, true,
                VK_COMPARE_OP_ALWAYS, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);

        fontDescriptor = DescriptorSet.allocate(ctx.device, descriptorPool, samplerLayout.layout);
        writeSampler(fontDescriptor, font.texture());

        for (int i = 0; i < vertexBuffers.length; i++) {
            vertexBuffers[i] = Buffer.create(ctx.device, ctx.physicalDevice,
                    (long) MAX_FLOATS * Float.BYTES,
                    VK_BUFFER_USAGE_VERTEX_BUFFER_BIT,
                    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
            Map<UiLayer, LayerData> frameLayers = new EnumMap<>(UiLayer.class);
            for (UiLayer layer : UiLayer.values()) frameLayers.put(layer, new LayerData());
            layersPerFrame[i] = frameLayers;
        }
    }

    private void writeSampler(DescriptorSet set, Texture texture) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorImageInfo.Buffer imageInfo = VkDescriptorImageInfo.calloc(1, stack)
                    .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .imageView(texture.imageView)
                    .sampler(texture.sampler);
            VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(set.set)
                    .dstBinding(0)
                    .dstArrayElement(0)
                    .descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .pImageInfo(imageInfo);
            vkUpdateDescriptorSets(ctx.device, write, null);
        }
    }

    private DescriptorSet descriptorFor(Texture texture) {
        return imageDescriptors.computeIfAbsent(texture, t -> {
            DescriptorSet set = DescriptorSet.allocate(ctx.device, descriptorPool, samplerLayout.layout);
            writeSampler(set, t);
            return set;
        });
    }

    /** Rebinds the atlas used by text commands. The renderer owns the default FontAtlas. */
    public void setFontAtlas(Texture atlas) {
        if (atlas == null || fontDescriptor == null) return;
        writeSampler(fontDescriptor, atlas);
    }

    public void setFont(FontAtlas replacement) {
        if (replacement != null && replacement.texture() != null) setFontAtlas(replacement.texture());
    }

    public void setFontScale(float scale) { fontScale = Math.max(0.25f, scale); }
    public void setDeltaTime(float dt) { deltaTime = Math.max(0f, Math.min(0.05f, dt)); }

    // ------------------------------------------------------------------ frame lifecycle

    public void begin(int framebufferWidth, int framebufferHeight) {
        this.width = Math.max(1, framebufferWidth);
        this.height = Math.max(1, framebufferHeight);
        beginFrame(ctx.currentFrame);
    }

    public void beginFrame(int frameIndex) {
        currentFrameIndex = Math.max(0, Math.min(VulkanContext.MAX_FRAMES_IN_FLIGHT - 1, frameIndex));
        for (LayerData layer : layers().values()) layer.reset();
        currentLayer = UiLayer.PANELS;
        layerStack.clear();
        clearClip();
    }

    public void endFrame(VkCommandBuffer cmd) {
        draw(cmd, ctx.currentFrame);
    }

    /** Uploads all layers and replays their commands inside the composite render pass. */
    public void draw(VkCommandBuffer cmd, int frameIndex) {
        if (cmd == null || ctx == null) return;
        currentFrameIndex = Math.max(0, Math.min(VulkanContext.MAX_FRAMES_IN_FLIGHT - 1, frameIndex));

        FloatArray packed = packedVertices;
        packed.clear();
        int[] baseVertex = packedBaseVertex;
        int[] copiedVertices = packedCopiedVertices;
        for (int i = 0; i < LAYER_DRAW_ORDER.length; i++) {
            LayerData layer = layers().get(LAYER_DRAW_ORDER[i]);
            baseVertex[i] = packed.vertices();
            int room = MAX_VERTICES - packed.vertices();
            copiedVertices[i] = Math.min(room, layer.vertices.vertices());
            packed.addFrom(layer.vertices, copiedVertices[i]);
        }
        if (packed.vertices() == 0) return;

        Buffer buffer = vertexBuffers[currentFrameIndex];
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pp = stack.mallocPointer(1);
            long bytes = (long) packed.floats() * Float.BYTES;
            vkMapMemory(ctx.device, buffer.memory, 0, bytes, 0, pp);
            ByteBuffer mapped = MemoryUtil.memByteBuffer(pp.get(0), (int) bytes);
            mapped.asFloatBuffer().put(packed.data, 0, packed.floats());
            vkUnmapMemory(ctx.device, buffer.memory);

            ByteBuffer pc = stack.malloc(8);
            pc.putFloat(width).putFloat(height).flip();

            vertexBufferBinding[0] = buffer.buffer;
            vkCmdBindVertexBuffers(cmd, 0, vertexBufferBinding, zeroBufferOffset);

            long boundPipeline = VK_NULL_HANDLE;
            long boundLayout = VK_NULL_HANDLE;
            long boundDescriptor = VK_NULL_HANDLE;
            for (int i = 0; i < LAYER_DRAW_ORDER.length; i++) {
                LayerData layer = layers().get(LAYER_DRAW_ORDER[i]);
                for (DrawCommand command : layer.commands) {
                    if (command.type() == CommandType.IMAGE) {
                        if (boundPipeline != imagePipeline.pipeline) {
                            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, imagePipeline.pipeline);
                            boundPipeline = imagePipeline.pipeline;
                            boundLayout = imagePipeline.layout;
                            boundDescriptor = VK_NULL_HANDLE;
                        }
                        if (command.texture() != null && boundDescriptor != descriptorFor(command.texture()).set) {
                            long ds = descriptorFor(command.texture()).set;
                            descriptorBinding[0] = ds;
                            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS,
                                    imagePipeline.layout, 0, descriptorBinding, null);
                            boundDescriptor = ds;
                        }
                    } else {
                        if (boundPipeline != pipeline.pipeline) {
                            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline.pipeline);
                            boundPipeline = pipeline.pipeline;
                            boundLayout = pipeline.layout;
                            boundDescriptor = VK_NULL_HANDLE;
                        }
                        if (boundDescriptor != fontDescriptor.set) {
                            descriptorBinding[0] = fontDescriptor.set;
                            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS,
                                    pipeline.layout, 0, descriptorBinding, null);
                            boundDescriptor = fontDescriptor.set;
                        }
                    }
                    if (command.vertexStart() >= copiedVertices[i]) continue;
                    int vertexCount = Math.min(command.vertexCount(),
                            copiedVertices[i] - command.vertexStart());
                    vkCmdPushConstants(cmd, boundLayout,
                            VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
                    vkCmdDraw(cmd, vertexCount, 1,
                            baseVertex[i] + command.vertexStart(), 0);
                }
            }
        }
    }

    public void cleanup() {
        if (ctx == null) return;
        vkDeviceWaitIdle(ctx.device);
        for (Buffer buffer : vertexBuffers) {
            if (buffer != null) buffer.destroy(ctx.device);
        }
        if (pipeline != null) pipeline.destroy(ctx.device);
        if (imagePipeline != null) imagePipeline.destroy(ctx.device);
        if (descriptorPool != VK_NULL_HANDLE) vkDestroyDescriptorPool(ctx.device, descriptorPool, null);
        if (samplerLayout != null) samplerLayout.destroy(ctx.device);
        if (font != null) font.destroy(ctx.device);
        imageDescriptors.clear();
        ctx = null;
    }

    @Override public void close() { cleanup(); }

    public void resize(int framebufferWidth, int framebufferHeight) {
        width = Math.max(1, framebufferWidth);
        height = Math.max(1, framebufferHeight);
    }

    // ------------------------------------------------------------------ layer targeting

    private Map<UiLayer, LayerData> layers() { return layersPerFrame[currentFrameIndex]; }

    public void withLayer(UiLayer target, Runnable draw) {
        layerStack.push(currentLayer);
        currentLayer = target;
        try {
            draw.run();
        } finally {
            currentLayer = layerStack.pop();
        }
    }

    protected void withOverlay(Runnable draw) { withLayer(UiLayer.TOOLTIPS, draw); }

    public UiLayer currentLayer() { return currentLayer; }

    // ------------------------------------------------------------------ clipping

    public void setClip(float x, float y, float w, float h) {
        clipX0 = x;
        clipY0 = y;
        clipX1 = x + w;
        clipY1 = y + h;
    }

    public void clearClip() {
        clipX0 = 0f;
        clipY0 = 0f;
        clipX1 = width;
        clipY1 = height;
    }

    // ------------------------------------------------------------------ primitives

    public void drawRect(float x, float y, float w, float h, float r, float g, float b, float a) {
        if (w <= 0f || h <= 0f || a <= 0f) return;
        LayerData ld = layers().get(currentLayer);
        ld.beginCommand(CommandType.FLAT, null);
        quad(x, y, x + w, y + h, -1f, -1f, -1f, -1f, r, g, b, a);
        ld.endCommand();
    }

    public void drawRectOutline(float x, float y, float w, float h, float t,
                                float r, float g, float b, float a) {
        drawRect(x, y, w, t, r, g, b, a);
        drawRect(x, y + h - t, w, t, r, g, b, a);
        drawRect(x, y, t, h, r, g, b, a);
        drawRect(x + w - t, y, t, h, r, g, b, a);
    }

    public void drawCross(float x, float y, float size, float t,
                          float r, float g, float b, float a) {
        drawRect(x - size, y - t * 0.5f, size * 2f, t, r, g, b, a);
        drawRect(x - t * 0.5f, y - size, t, size * 2f, r, g, b, a);
    }

    public void drawLine(float x0, float y0, float x1, float y1, float thickness,
                         float r, float g, float b, float a) {
        float dx = x1 - x0, dy = y1 - y0;
        float length = (float) Math.sqrt(dx * dx + dy * dy);
        if (length <= 0.001f || a <= 0f) return;
        float nx = -dy / length * thickness * 0.5f;
        float ny = dx / length * thickness * 0.5f;
        LayerData ld = layers().get(currentLayer);
        ld.beginCommand(CommandType.FLAT, null);
        triangle(x0 + nx, y0 + ny, x1 + nx, y1 + ny, x1 - nx, y1 - ny, r, g, b, a);
        triangle(x1 - nx, y1 - ny, x0 - nx, y0 - ny, x0 + nx, y0 + ny, r, g, b, a);
        ld.endCommand();
    }

    public void drawCircle(float cx, float cy, float radius, float r, float g, float b, float a) {
        if (radius <= 0f || a <= 0f) return;
        int segments = Math.max(16, (int) (radius * 2f));
        float step = (float) (Math.PI * 2.0 / segments);
        LayerData ld = layers().get(currentLayer);
        ld.beginCommand(CommandType.FLAT, null);
        for (int i = 0; i < segments; i++) {
            float a0 = i * step, a1 = (i + 1) * step;
            triangle(cx, cy,
                    cx + (float) Math.cos(a0) * radius, cy + (float) Math.sin(a0) * radius,
                    cx + (float) Math.cos(a1) * radius, cy + (float) Math.sin(a1) * radius,
                    r, g, b, a);
        }
        ld.endCommand();
    }

    public void drawRing(float cx, float cy, float radius, float thickness,
                         float r, float g, float b, float a) {
        if (radius <= 0f || thickness <= 0f || a <= 0f) return;
        float inner = Math.max(0f, radius - thickness);
        int segments = Math.max(16, (int) (radius * 2f));
        float step = (float) (Math.PI * 2.0 / segments);
        LayerData ld = layers().get(currentLayer);
        ld.beginCommand(CommandType.FLAT, null);
        for (int i = 0; i < segments; i++) {
            float a0 = i * step, a1 = (i + 1) * step;
            float ox0 = cx + (float) Math.cos(a0) * radius, oy0 = cy + (float) Math.sin(a0) * radius;
            float ox1 = cx + (float) Math.cos(a1) * radius, oy1 = cy + (float) Math.sin(a1) * radius;
            float ix0 = cx + (float) Math.cos(a0) * inner, iy0 = cy + (float) Math.sin(a0) * inner;
            float ix1 = cx + (float) Math.cos(a1) * inner, iy1 = cy + (float) Math.sin(a1) * inner;
            triangle(ox0, oy0, ox1, oy1, ix1, iy1, r, g, b, a);
            triangle(ox0, oy0, ix1, iy1, ix0, iy0, r, g, b, a);
        }
        ld.endCommand();
    }

    public void fillTriangle(float[] p0, float[] c0, float[] p1, float[] c1,
                             float[] p2, float[] c2) {
        LayerData ld = layers().get(currentLayer);
        ld.beginCommand(CommandType.FLAT, null);
        triangle(p0[0], p0[1], p1[0], p1[1], p2[0], p2[1],
                c0[0], c0[1], c0[2], 1f);
        ld.endCommand();
    }

    public void fillRoundRect(float x, float y, float w, float h, float radius,
                              float r, float g, float b, float a) {
        if (w <= 0f || h <= 0f || a <= 0f) return;
        LayerData ld = layers().get(currentLayer);
        ld.beginCommand(CommandType.FLAT, null);
        float blur = 3f;
        fillRoundRectSolidRaw(x - blur, y - blur, w + blur * 2f, h + blur * 2f, radius + blur,
                r, g, b, a * 0.04f);
        fillRoundRectSolidRaw(x - blur * 0.6f, y - blur * 0.6f, w + blur * 1.2f, h + blur * 1.2f,
                radius + blur * 0.6f, r, g, b, a * 0.06f);
        fillRoundRectSolidRaw(x - blur * 0.3f, y - blur * 0.3f, w + blur * 0.6f, h + blur * 0.6f,
                radius + blur * 0.3f, r, g, b, a * 0.08f);
        fillRoundRectSolidRaw(x, y, w, h, radius, r, g, b, a);
        ld.endCommand();
    }

    public void fillRoundRectSolid(float x, float y, float w, float h, float radius,
                                   float r, float g, float b, float a) {
        if (w <= 0f || h <= 0f || a <= 0f) return;
        LayerData ld = layers().get(currentLayer);
        ld.beginCommand(CommandType.FLAT, null);
        fillRoundRectSolidRaw(x, y, w, h, radius, r, g, b, a);
        ld.endCommand();
    }

    private void fillRoundRectSolidRaw(float x, float y, float w, float h, float radius,
                                       float r, float g, float b, float a) {
        float cr = Math.max(0f, Math.min(radius, Math.min(w, h) * 0.5f));
        drawRectRaw(x + cr, y, w - cr * 2f, h, r, g, b, a);
        drawRectRaw(x, y + cr, cr, h - cr * 2f, r, g, b, a);
        drawRectRaw(x + w - cr, y + cr, cr, h - cr * 2f, r, g, b, a);
        addCorner(x + cr, y + cr, cr, (float) Math.PI, (float) (Math.PI * 1.5), r, g, b, a);
        addCorner(x + w - cr, y + cr, cr, (float) (Math.PI * 1.5), (float) (Math.PI * 2.0), r, g, b, a);
        addCorner(x + w - cr, y + h - cr, cr, 0f, (float) (Math.PI * 0.5), r, g, b, a);
        addCorner(x + cr, y + h - cr, cr, (float) (Math.PI * 0.5), (float) Math.PI, r, g, b, a);
    }

    public void drawRoundRect(float x, float y, float w, float h, float radius, float thickness,
                              float r, float g, float b, float a) {
        if (w <= 0f || h <= 0f || thickness <= 0f || a <= 0f) return;
        LayerData ld = layers().get(currentLayer);
        ld.beginCommand(CommandType.FLAT, null);
        float cr = Math.max(0f, Math.min(radius, Math.min(w, h) * 0.5f));
        drawRectRaw(x + cr, y, w - cr * 2f, thickness, r, g, b, a);
        drawRectRaw(x + cr, y + h - thickness, w - cr * 2f, thickness, r, g, b, a);
        drawRectRaw(x, y + cr, thickness, h - cr * 2f, r, g, b, a);
        drawRectRaw(x + w - thickness, y + cr, thickness, h - cr * 2f, r, g, b, a);
        addCornerBorder(x + cr, y + cr, cr, (float) Math.PI, (float) (Math.PI * 1.5), thickness, r, g, b, a);
        addCornerBorder(x + w - cr, y + cr, cr, (float) (Math.PI * 1.5), (float) (Math.PI * 2.0), thickness, r, g, b, a);
        addCornerBorder(x + w - cr, y + h - cr, cr, 0f, (float) (Math.PI * 0.5), thickness, r, g, b, a);
        addCornerBorder(x + cr, y + h - cr, cr, (float) (Math.PI * 0.5), (float) Math.PI, thickness, r, g, b, a);
        ld.endCommand();
    }

    public void fillRoundRect(Rect rect, float radius, float[] theme, int offset, float a) {
        fillRoundRect(rect.x(), rect.y(), rect.width(), rect.height(), radius,
                theme[offset], theme[offset + 1], theme[offset + 2], a);
    }

    public void drawRoundRect(Rect rect, float radius, float thickness, float[] theme, int offset, float a) {
        drawRoundRect(rect.x(), rect.y(), rect.width(), rect.height(), radius, thickness,
                theme[offset], theme[offset + 1], theme[offset + 2], a);
    }

    public void fillRoundRect(float x, float y, float w, float h, float radius,
                              float[] theme, int offset, float a) {
        fillRoundRect(x, y, w, h, radius, theme[offset], theme[offset + 1], theme[offset + 2], a);
    }

    public void drawRoundRect(float x, float y, float w, float h, float radius, float thickness,
                              float[] theme, int offset, float a) {
        drawRoundRect(x, y, w, h, radius, thickness,
                theme[offset], theme[offset + 1], theme[offset + 2], a);
    }

    private void drawRectRaw(float x, float y, float w, float h,
                             float r, float g, float b, float a) {
        if (w <= 0f || h <= 0f) return;
        quad(x, y, x + w, y + h, -1f, -1f, -1f, -1f, r, g, b, a);
    }

    private void addCorner(float cx, float cy, float radius, float start, float end,
                           float r, float g, float b, float a) {
        if (radius <= 0f) return;
        float step = (end - start) / CORNER_SEGMENTS;
        for (int i = 0; i < CORNER_SEGMENTS; i++) {
            float a0 = start + step * i, a1 = start + step * (i + 1);
            triangle(cx, cy,
                    cx + (float) Math.cos(a0) * radius, cy + (float) Math.sin(a0) * radius,
                    cx + (float) Math.cos(a1) * radius, cy + (float) Math.sin(a1) * radius,
                    r, g, b, a);
        }
    }

    private void addCornerBorder(float cx, float cy, float radius, float start, float end,
                                 float thickness, float r, float g, float b, float a) {
        if (radius <= 0f) return;
        float inner = Math.max(0f, radius - thickness);
        float step = (end - start) / CORNER_SEGMENTS;
        for (int i = 0; i < CORNER_SEGMENTS; i++) {
            float a0 = start + step * i, a1 = start + step * (i + 1);
            float ox0 = cx + (float) Math.cos(a0) * radius, oy0 = cy + (float) Math.sin(a0) * radius;
            float ox1 = cx + (float) Math.cos(a1) * radius, oy1 = cy + (float) Math.sin(a1) * radius;
            float ix0 = cx + (float) Math.cos(a0) * inner, iy0 = cy + (float) Math.sin(a0) * inner;
            float ix1 = cx + (float) Math.cos(a1) * inner, iy1 = cy + (float) Math.sin(a1) * inner;
            triangle(ox0, oy0, ox1, oy1, ix1, iy1, r, g, b, a);
            triangle(ox0, oy0, ix1, iy1, ix0, iy0, r, g, b, a);
        }
    }

    /** Textured UI quad (icons/thumbnails). Uses the same vertex layout as all other UI draws. */
    public void drawImage(Texture texture, float x, float y, float w, float h, float a) {
        if (texture == null || w <= 0f || h <= 0f || a <= 0f) return;
        LayerData ld = layers().get(currentLayer);
        ld.beginCommand(CommandType.IMAGE, texture);
        quad(x, y, x + w, y + h, 0f, 0f, 1f, 1f, 1f, 1f, 1f, a);
        ld.endCommand();
    }

    // ------------------------------------------------------------------ text

    /** Absolute-size text, matching the original OneStep GUI units. */
    public void drawText(String text, float x, float y, float size,
                         float r, float g, float b, float a) {
        if (text == null || text.isEmpty() || font == null) return;
        float scale = size / font.bakeSize();
        float pen = x;
        float lineY = y;
        float lineHeight = size * 1.15f;
        float[] q = new float[9];
        LayerData ld = layers().get(currentLayer);
        ld.beginCommand(CommandType.TEXT, null);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                pen = x;
                lineY += lineHeight;
                continue;
            }
            font.glyph(c, pen, lineY, q);
            float x0 = pen + (q[0] - pen) * scale;
            float y0 = lineY + (q[1] - lineY) * scale;
            float x1 = pen + (q[2] - pen) * scale;
            float y1 = lineY + (q[3] - lineY) * scale;
            if (q[4] != q[6] && q[5] != q[7]) {
                quad(x0, y0, x1, y1, q[4], q[5], q[6], q[7], r, g, b, a);
            }
            pen += q[8] * scale;
        }
        ld.endCommand();
    }

    /** CryoTheatre-compatible text entry; scaleFactor 1.0 is roughly OneStep's 13px text. */
    public void addText(String text, float x, float y, float r, float g, float b, float a,
                        float scaleFactor) {
        drawText(text, x, y, DEFAULT_TEXT_SIZE * fontScale * Math.max(0.25f, scaleFactor),
                r, g, b, a);
    }

    public void addTextCentered(String text, float containerX, float containerWidth, float y,
                                float r, float g, float b, float a, float scaleFactor) {
        if (text == null || font == null) return;
        float size = DEFAULT_TEXT_SIZE * fontScale * Math.max(0.25f, scaleFactor);
        float textWidth = font.widthOf(text, size);
        addText(text, containerX + (containerWidth - textWidth) * 0.5f, y, r, g, b, a, scaleFactor);
    }

    public void drawTooltip(String text, float x, float y, float[] theme,
                            int bgOffset, int borderOffset, int textOffset) {
        float w = text.length() * 8.8f + 16f;
        withLayer(UiLayer.TOOLTIPS, () -> {
            fillRoundRect(x, y, w, 28f, 6f, theme[bgOffset], theme[bgOffset + 1], theme[bgOffset + 2], 0.95f);
            drawRoundRect(x, y, w, 28f, 6f, 1.5f,
                    theme[borderOffset], theme[borderOffset + 1], theme[borderOffset + 2], 1f);
            addText(text, x + 8f, y + 8f, theme[textOffset], theme[textOffset + 1], theme[textOffset + 2], 1f, 0.76f);
        });
    }

    /** Button retained from OneStep's UI API, drawn with the copied rounded-rect primitives. */
    public boolean button(Input input, String label, float x, float y, float w, float h) {
        boolean hover = input != null && input.mouseX >= x && input.mouseX <= x + w
                && input.mouseY >= y && input.mouseY <= y + h;
        fillRoundRect(x, y, w, h, 4f,
                hover ? 0.24f : 0.14f, hover ? 0.32f : 0.20f, hover ? 0.45f : 0.30f, 0.92f);
        drawRoundRect(x, y, w, h, 4f, 1f,
                hover ? 0.42f : 0.28f, hover ? 0.58f : 0.38f, hover ? 0.78f : 0.52f, 0.9f);
        if (label != null && font != null) {
            float textW = font.widthOf(label, 15f);
            drawText(label, x + (w - textW) * 0.5f, y + 10f, 15f, 0.92f, 0.94f, 1f, 1f);
        }
        return hover && input != null && input.wasClicked(GLFW_MOUSE_BUTTON_LEFT);
    }

    // ------------------------------------------------------------------ shared helpers

    public void setUiInput(double[] mouse, boolean mouseDown) {
        this.uiMouse = mouse;
        this.uiMouseDown = mouseDown;
    }

    public boolean inside(Rect rect, double[] mouse) {
        if (rect == null || mouse == null || mouse.length < 2) return false;
        return mouse[0] >= rect.x() && mouse[0] <= rect.x() + rect.width()
                && mouse[1] >= rect.y() && mouse[1] <= rect.y() + rect.height();
    }

    public boolean insideAnyPanel(double[] mouse, Rect... activeRects) {
        for (Rect r : activeRects) if (inside(r, mouse)) return true;
        return false;
    }

    private boolean insidePadded(Rect r, double[] mouse, float pad) {
        if (r == null || mouse == null || mouse.length < 2) return false;
        return mouse[0] >= r.x() - pad && mouse[0] <= r.x() + r.width() + pad
                && mouse[1] >= r.y() - pad && mouse[1] <= r.y() + r.height() + pad;
    }

    /** Drag-to-resize a Rect from any combination of edges. */
    protected boolean resizeRect(Rect rect, boolean left, boolean right, boolean top, boolean bottom,
                                 float minW, float minH, float maxW, float maxH) {
        if (rect == null || uiMouse == null) return false;
        float mx = (float) uiMouse[0], my = (float) uiMouse[1];
        if (mx != 0f || my != 0f) {
            lastMouseX = mx;
            lastMouseY = my;
        }
        smoothMouseX += (lastMouseX - smoothMouseX) * 0.12f;
        smoothMouseY += (lastMouseY - smoothMouseY) * 0.12f;

        boolean draggingThis = draggingRect == rect;
        boolean hEdge = false, vEdge = false;
        float pad = RESIZE_HANDLE;
        boolean withinY = lastMouseY >= rect.y() - pad && lastMouseY <= rect.y() + rect.height() + pad;
        boolean withinX = lastMouseX >= rect.x() - pad && lastMouseX <= rect.x() + rect.width() + pad;

        if (draggingRect == null) {
            if (right && withinY && Math.abs(lastMouseX - (rect.x() + rect.width())) <= pad) hEdge = true;
            if (left && withinY && Math.abs(lastMouseX - rect.x()) <= pad) hEdge = true;
            if (bottom && withinX && Math.abs(lastMouseY - (rect.y() + rect.height())) <= pad) vEdge = true;
            if (top && withinX && Math.abs(lastMouseY - rect.y()) <= pad) vEdge = true;
            if (!insidePadded(rect, uiMouse, pad)) {
                hEdge = false;
                vEdge = false;
            }
        }

        if (uiMouseDown && draggingRect == null && (hEdge || vEdge)) {
            draggingRect = rect;
            draggingH = hEdge;
            draggingV = vEdge;
            draggingThis = true;
        }
        if (!uiMouseDown && draggingThis) {
            draggingRect = null;
            draggingH = false;
            draggingV = false;
        }

        if (draggingThis) {
            float leftX = rect.x(), rightX = rect.x() + rect.width();
            float topY = rect.y(), bottomY = rect.y() + rect.height();
            if (draggingH) {
                if (right) {
                    float w = clamp(smoothMouseX - leftX, minW, maxW);
                    rect.set(leftX, topY, w, rect.height());
                }
                if (left) {
                    float w = clamp(rightX - smoothMouseX, minW, maxW);
                    rect.set(rightX - w, topY, w, rect.height());
                }
            }
            if (draggingV) {
                if (bottom) {
                    float h = clamp(smoothMouseY - topY, minH, maxH);
                    rect.set(rect.x(), topY, rect.width(), h);
                }
                if (top) {
                    float h = clamp(bottomY - smoothMouseY, minH, maxH);
                    rect.set(rect.x(), bottomY - h, rect.width(), h);
                }
            }
        }

        if (hEdge) applyCursor(resize_h);
        else if (vEdge) applyCursor(resize_v);
        return hEdge || vEdge;
    }

    protected void applyCursor(long cursorHandle) { /* host window owns cursor state */ }

    protected void maintainGap(Rect a, Rect b, float gap, boolean horizontal) {
        if (a == null || b == null) return;
        if (horizontal) {
            float overlap = (a.x() + a.width() + gap) - b.x();
            if (overlap > 0f) {
                if (draggingRect == b) a.set(a.x(), a.y(), a.width() - overlap, a.height());
                else b.set(b.x() + overlap, b.y(), b.width() - overlap, b.height());
            }
        } else {
            float overlap = (a.y() + a.height() + gap) - b.y();
            if (overlap > 0f) {
                if (draggingRect == b) a.set(a.x(), a.y(), a.width(), a.height() - overlap);
                else b.set(b.x(), b.y() + overlap, b.width(), b.height() - overlap);
            }
        }
    }

    protected void stickRightOf(Rect anchor, Rect target, float gap) {
        if (anchor == null || target == null) return;
        target.set(anchor.x() + anchor.width() + gap, target.y(), target.width(), target.height());
    }

    public float clamp(float value, float min, float max) { return Math.max(min, Math.min(max, value)); }

    public float scroll(float current, double delta, float maxScroll) {
        return clamp(current + (float) delta * 1.5f, 0f, maxScroll);
    }

    public float maxScroll(int totalItems, float containerHeight, float itemHeight, float padding) {
        int visible = Math.max(1, (int) Math.floor((containerHeight - padding) / itemHeight));
        return Math.max(0f, totalItems - visible);
    }

    protected String truncatePath(String path, int maxChars) {
        if (path == null || path.length() <= maxChars) return path;
        return "..." + path.substring(path.length() - maxChars + 3);
    }

    protected float easeInOut(float t) {
        return t < 0.5f ? 2f * t * t : 1f - (float) Math.pow(-2f * t + 2f, 2) / 2f;
    }

    protected float expoOut(float t) { return t >= 1f ? 1f : 1f - (float) Math.pow(2, -10 * t); }
    protected float expoIn(float t) { return t <= 0f ? 0f : (float) Math.pow(2, 10 * (t - 1)); }

    public static float[] springStep(float current, float velocity, float target,
                                     float stiffness, float damping) {
        float dt = Math.min(deltaTime, 0.05f);
        float acceleration = (target - current) * stiffness - velocity * damping;
        velocity += acceleration * dt;
        return new float[]{current + velocity * dt, velocity};
    }

    // ------------------------------------------------------------------ vertex emitters

    private void triangle(float x0, float y0, float x1, float y1, float x2, float y2,
                          float r, float g, float b, float a) {
        float minX = Math.min(x0, Math.min(x1, x2));
        float maxX = Math.max(x0, Math.max(x1, x2));
        float minY = Math.min(y0, Math.min(y1, y2));
        float maxY = Math.max(y0, Math.max(y1, y2));
        if (maxX < clipX0 || minX > clipX1 || maxY < clipY0 || minY > clipY1) return;
        addVertex(x0, y0, -1f, -1f, r, g, b, a);
        addVertex(x1, y1, -1f, -1f, r, g, b, a);
        addVertex(x2, y2, -1f, -1f, r, g, b, a);
    }

    /** Rectangle with UV-aware clipping; keeps glyph UVs correct when a row is clipped. */
    private void quad(float x0, float y0, float x1, float y1,
                      float u0, float v0, float u1, float v1,
                      float r, float g, float b, float a) {
        float nx0 = Math.max(x0, clipX0), ny0 = Math.max(y0, clipY0);
        float nx1 = Math.min(x1, clipX1), ny1 = Math.min(y1, clipY1);
        if (nx0 >= nx1 || ny0 >= ny1) return;

        float sx = x1 - x0, sy = y1 - y0;
        if (Math.abs(sx) < 1e-6f || Math.abs(sy) < 1e-6f) return;
        float du = u1 - u0, dv = v1 - v0;
        if (nx0 != x0 || nx1 != x1) {
            u0 += (nx0 - x0) / sx * du;
            u1 = u0 + (nx1 - nx0) / sx * du;
        }
        if (ny0 != y0 || ny1 != y1) {
            v0 += (ny0 - y0) / sy * dv;
            v1 = v0 + (ny1 - ny0) / sy * dv;
        }

        addVertex(nx0, ny0, u0, v0, r, g, b, a);
        addVertex(nx1, ny0, u1, v0, r, g, b, a);
        addVertex(nx1, ny1, u1, v1, r, g, b, a);
        addVertex(nx0, ny0, u0, v0, r, g, b, a);
        addVertex(nx1, ny1, u1, v1, r, g, b, a);
        addVertex(nx0, ny1, u0, v1, r, g, b, a);
    }

    private void addVertex(float x, float y, float u, float v, float r, float g, float b, float a) {
        layers().get(currentLayer).addVertex(x, y, u, v, r, g, b, a);
    }
}
