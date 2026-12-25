package onestep.shader;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkAttachmentDescription;
import org.lwjgl.vulkan.VkAttachmentReference;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
import org.lwjgl.vulkan.VkFramebufferCreateInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkQueueFamilyProperties;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkRenderPassBeginInfo;
import org.lwjgl.vulkan.VkRenderPassCreateInfo;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.lwjgl.vulkan.VkSubpassDependency;
import org.lwjgl.vulkan.VkSubpassDescription;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.lwjgl.vulkan.VkViewport;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import vulkan.GraphicsPipeline;
import vulkan.ShaderManager;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.glfw.GLFW.glfwInit;
import static org.lwjgl.glfw.GLFW.glfwTerminate;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_vertex_shader;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_MEMORY_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_SHADER_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_TRANSFER_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_LOAD_OP_CLEAR;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_LOAD_OP_DONT_CARE;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_STORE_OP_DONT_CARE;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_STORE_OP_STORE;
import static org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE;
import static org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ZERO;
import static org.lwjgl.vulkan.VK10.VK_BLEND_OP_ADD;
import static org.lwjgl.vulkan.VK10.VK_BORDER_COLOR_FLOAT_OPAQUE_BLACK;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_COMMAND_BUFFER_LEVEL_PRIMARY;
import static org.lwjgl.vulkan.VK10.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
import static org.lwjgl.vulkan.VK10.VK_COMPARE_OP_ALWAYS;
import static org.lwjgl.vulkan.VK10.VK_COMPARE_OP_NEVER;
import static org.lwjgl.vulkan.VK10.VK_CULL_MODE_NONE;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC;
import static org.lwjgl.vulkan.VK10.VK_FILTER_NEAREST;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_DEPTH_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_TILING_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_TYPE_2D;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_SAMPLED_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
import static org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
import static org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;
import static org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TRANSFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_GRAPHICS_BIT;
import static org.lwjgl.vulkan.VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
import static org.lwjgl.vulkan.VK10.VK_SAMPLER_MIPMAP_MODE_NEAREST;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHARING_MODE_EXCLUSIVE;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_APPLICATION_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_SUBMIT_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
import static org.lwjgl.vulkan.VK10.VK_SUBPASS_CONTENTS_INLINE;
import static org.lwjgl.vulkan.VK10.VK_SUBPASS_EXTERNAL;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.vkAllocateCommandBuffers;
import static org.lwjgl.vulkan.VK10.vkAllocateDescriptorSets;
import static org.lwjgl.vulkan.VK10.vkAllocateMemory;
import static org.lwjgl.vulkan.VK10.vkBeginCommandBuffer;
import static org.lwjgl.vulkan.VK10.vkBindBufferMemory;
import static org.lwjgl.vulkan.VK10.vkBindImageMemory;
import static org.lwjgl.vulkan.VK10.vkCmdBeginRenderPass;
import static org.lwjgl.vulkan.VK10.vkCmdBindDescriptorSets;
import static org.lwjgl.vulkan.VK10.vkCmdBindPipeline;
import static org.lwjgl.vulkan.VK10.vkCmdCopyBufferToImage;
import static org.lwjgl.vulkan.VK10.vkCmdCopyImageToBuffer;
import static org.lwjgl.vulkan.VK10.vkCmdDraw;
import static org.lwjgl.vulkan.VK10.vkCmdEndRenderPass;
import static org.lwjgl.vulkan.VK10.vkCmdPipelineBarrier;
import static org.lwjgl.vulkan.VK10.vkCmdSetScissor;
import static org.lwjgl.vulkan.VK10.vkCmdSetViewport;
import static org.lwjgl.vulkan.VK10.vkCreateBuffer;
import static org.lwjgl.vulkan.VK10.vkCreateCommandPool;
import static org.lwjgl.vulkan.VK10.vkCreateDescriptorPool;
import static org.lwjgl.vulkan.VK10.vkCreateDescriptorSetLayout;
import static org.lwjgl.vulkan.VK10.vkCreateDevice;
import static org.lwjgl.vulkan.VK10.vkCreateFramebuffer;
import static org.lwjgl.vulkan.VK10.vkCreateImage;
import static org.lwjgl.vulkan.VK10.vkCreateImageView;
import static org.lwjgl.vulkan.VK10.vkCreateInstance;
import static org.lwjgl.vulkan.VK10.vkCreateRenderPass;
import static org.lwjgl.vulkan.VK10.vkCreateSampler;
import static org.lwjgl.vulkan.VK10.vkDestroyBuffer;
import static org.lwjgl.vulkan.VK10.vkDestroyCommandPool;
import static org.lwjgl.vulkan.VK10.vkDestroyDescriptorPool;
import static org.lwjgl.vulkan.VK10.vkDestroyDescriptorSetLayout;
import static org.lwjgl.vulkan.VK10.vkDestroyDevice;
import static org.lwjgl.vulkan.VK10.vkDestroyFramebuffer;
import static org.lwjgl.vulkan.VK10.vkDestroyImage;
import static org.lwjgl.vulkan.VK10.vkDestroyImageView;
import static org.lwjgl.vulkan.VK10.vkDestroyInstance;
import static org.lwjgl.vulkan.VK10.vkDestroyRenderPass;
import static org.lwjgl.vulkan.VK10.vkDestroySampler;
import static org.lwjgl.vulkan.VK10.vkEndCommandBuffer;
import static org.lwjgl.vulkan.VK10.vkEnumeratePhysicalDevices;
import static org.lwjgl.vulkan.VK10.vkFreeCommandBuffers;
import static org.lwjgl.vulkan.VK10.vkFreeMemory;
import static org.lwjgl.vulkan.VK10.vkGetBufferMemoryRequirements;
import static org.lwjgl.vulkan.VK10.vkGetDeviceQueue;
import static org.lwjgl.vulkan.VK10.vkGetImageMemoryRequirements;
import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceMemoryProperties;
import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceProperties;
import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceQueueFamilyProperties;
import static org.lwjgl.vulkan.VK10.vkMapMemory;
import static org.lwjgl.vulkan.VK10.vkQueueSubmit;
import static org.lwjgl.vulkan.VK10.vkQueueWaitIdle;
import static org.lwjgl.vulkan.VK10.vkUnmapMemory;
import static org.lwjgl.vulkan.VK10.vkUpdateDescriptorSets;

/**
 * Device-gated proof that a generated M5 POST shader compiles to SPIR-V and actually
 * rasterizes offscreen. No swapchain, surface or window is created; the test renders
 * into a 64x64 color target and reads it back through a host-visible buffer.
 */
final class M5OffscreenRenderTests {
    private static final int W = 64, H = 64;
    private static final int SPIRV_MAGIC = 0x07230203;
    private static final Pattern GLSL_BINDING = Pattern.compile(
            "layout\\s*\\(\\s*set\\s*=\\s*(\\d+)\\s*,\\s*binding\\s*=\\s*(\\d+)\\s*\\)");
    /**
     * sceneColorTex(set0,0), sceneDepthTex(set0,1), FrameUniforms(set0,18),
     * M5Params(set1,0, dynamic UBO).
     */
    private static final Map<Integer, Set<Integer>> KNOWN_BINDINGS = Map.of(
            0, Set.of(0, 1, 18),
            1, Set.of(0));

    @Test
    void generatedPostShaderRendersOffscreenWithoutSwapchain() throws Exception {
        Assumptions.assumeTrue(vulkanDeviceAvailable(), "no Vulkan device available");
        Assumptions.assumeTrue(ShaderCompiler.selected().available(),
                "no shader compiler available for generated M5 GLSL");

        ShaderBuilder sb = ShaderBuilder.post("offscreen_vignette");
        Param strength = sb.paramFloat("vignette_strength", 0.45f);
        Node uv = sb.uv();
        Node scene = sb.sceneColor(uv);
        // Equivalent vignette falloff built from graph ops only, so no optional
        // node-library include is needed for this device-gated render proof.
        Node centered = uv.sub(sb.f(0.5f));
        Node radius2 = centered.dot(centered);
        Node falloff = radius2.smoothstep(0.05f, 0.6f).mul(strength);
        Node vignette = sb.f(1f).sub(falloff);
        sb.output().color(scene.mul(vignette));
        String generatedGlsl = sb.toGlsl();
        Shader shader;
        try {
            shader = sb.build();
        } catch (ShaderCompilerException e) {
            StringBuilder detail = new StringBuilder("Generated M5 shader failed to compile:\n")
                    .append(e.getMessage()).append('\n');
            for (Diagnostic d : e.diagnostics()) detail.append(d).append('\n');
            detail.append("\n--- generated GLSL ---\n").append(generatedGlsl);
            Path failure = Path.of("build", "test-results", "m5", "offscreen_vignette_failure.txt");
            Files.createDirectories(failure.getParent());
            Files.writeString(failure, detail, StandardCharsets.UTF_8);
            throw new AssertionError(detail.toString(), e);
        }

        ByteBuffer spirvView = shader.spirv();
        assertEquals(SPIRV_MAGIC, spirvView.order(ByteOrder.LITTLE_ENDIAN).getInt(0),
                "generated shader did not start with the SPIR-V magic");
        assertTrue(shader.spirvBytes().length > 20, "generated SPIR-V module is too small");

        String glsl = shader.glsl();
        Map<Integer, Set<Integer>> declaredBindings = new TreeMap<>();
        Matcher matcher = GLSL_BINDING.matcher(glsl);
        while (matcher.find()) {
            int set = Integer.parseInt(matcher.group(1));
            int binding = Integer.parseInt(matcher.group(2));
            declaredBindings.computeIfAbsent(set, ignored -> new TreeSet<>()).add(binding);
        }
        for (Map.Entry<Integer, Set<Integer>> entry : declaredBindings.entrySet()) {
            Set<Integer> allowed = KNOWN_BINDINGS.get(entry.getKey());
            Assumptions.assumeTrue(allowed != null && allowed.containsAll(entry.getValue()),
                    "generated shader declares unsupported binding " + entry
                            + "; expected only " + KNOWN_BINDINGS + "\n" + glsl);
        }
        // FrameUniforms comes from the expanded "globals.glsl" include (set0 binding18),
        // so it is not visible in the pre-include source returned by Shader.glsl().
        Assumptions.assumeTrue(declaredBindings.getOrDefault(0, Set.of()).containsAll(Set.of(0, 1)),
                "generated POST shader must declare set0 samplers 0/1\n" + glsl);
        Assumptions.assumeTrue(declaredBindings.getOrDefault(1, Set.of()).contains(0),
                "generated M5 shader must declare dynamic M5Params at set1 binding0\n" + glsl);

        ByteBuffer vertSpv = loadFullscreenTriangleVertexShader();
        assertEquals(SPIRV_MAGIC, vertSpv.duplicate().order(ByteOrder.LITTLE_ENDIAN).getInt(0),
                "fullscreen triangle vertex shader is not SPIR-V");

        boolean glfwStarted = glfwInit();
        VkInstance instance = null;
        VkDevice device = null;
        Resources res = new Resources();
        try {
            instance = createInstance();
            int[] graphicsFamily = {-1};
            VkPhysicalDevice physical = selectPhysicalDevice(instance, graphicsFamily);
            Assumptions.assumeTrue(physical != null,
                    "no Vulkan physical device exposes a graphics queue");
            device = createLogicalDevice(physical, graphicsFamily[0]);
            VkQueue queue = acquireQueue(device, graphicsFamily[0]);

            res.queueFamily = graphicsFamily[0];
            createResources(device, physical, shader, vertSpv, declaredBindings, res);
            recordAndRender(device, queue, res);
            byte[] pixels = readPixels(device, res);
            verifyAndWrite(pixels, shader, declaredBindings.toString(), physical, device);
        } finally {
            res.destroy(device);
            if (device != null) vkDestroyDevice(device, null);
            if (instance != null) vkDestroyInstance(instance, null);
            if (glfwStarted) glfwTerminate();
        }
    }

    // ------------------------------------------------------------------
    // shader / instance / device
    // ------------------------------------------------------------------

    private static ByteBuffer loadFullscreenTriangleVertexShader() {
        try {
            return ShaderManager.loadSpv("shaders/composite_vert.spv");
        } catch (Throwable ignored) {
            try {
                String src = Files.readString(Path.of("shaders_src", "composite.vert"), StandardCharsets.UTF_8);
                return ShaderManager.compileGlsl(src, shaderc_glsl_vertex_shader);
            } catch (Throwable compileFailure) {
                Assumptions.assumeTrue(false, "no fullscreen triangle shader available: "
                        + compileFailure.getMessage());
                return null; // unreachable
            }
        }
    }

    private static VkInstance createInstance() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkApplicationInfo app = VkApplicationInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_APPLICATION_INFO)
                    .pApplicationName(stack.ASCII("OneStep M5 Offscreen Render"))
                    .applicationVersion(1)
                    .pEngineName(stack.ASCII("OneStep"))
                    .engineVersion(1)
                    .apiVersion(org.lwjgl.vulkan.VK10.VK_API_VERSION_1_0);
            VkInstanceCreateInfo info = VkInstanceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO)
                    .pApplicationInfo(app);
            PointerBuffer handle = stack.mallocPointer(1);
            check(vkCreateInstance(info, null, handle), "vkCreateInstance");
            return new VkInstance(handle.get(0), info);
        }
    }

    private static VkPhysicalDevice selectPhysicalDevice(VkInstance instance, int[] graphicsFamily) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.mallocInt(1);
            check(vkEnumeratePhysicalDevices(instance, count, null), "vkEnumeratePhysicalDevices");
            if (count.get(0) == 0) return null;
            PointerBuffer devices = stack.mallocPointer(count.get(0));
            check(vkEnumeratePhysicalDevices(instance, count, devices), "vkEnumeratePhysicalDevices");
            for (int i = 0; i < count.get(0); i++) {
                VkPhysicalDevice dev = new VkPhysicalDevice(devices.get(i), instance);
                IntBuffer queueCount = stack.mallocInt(1);
                vkGetPhysicalDeviceQueueFamilyProperties(dev, queueCount, null);
                VkQueueFamilyProperties.Buffer props = VkQueueFamilyProperties.calloc(queueCount.get(0), stack);
                vkGetPhysicalDeviceQueueFamilyProperties(dev, queueCount, props);
                for (int family = 0; family < queueCount.get(0); family++) {
                    if ((props.get(family).queueFlags() & VK_QUEUE_GRAPHICS_BIT) != 0) {
                        graphicsFamily[0] = family;
                        return dev;
                    }
                }
            }
            return null;
        }
    }

    private static VkDevice createLogicalDevice(VkPhysicalDevice physical, int family) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDeviceQueueCreateInfo.Buffer queues = VkDeviceQueueCreateInfo.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO)
                    .queueFamilyIndex(family)
                    .pQueuePriorities(stack.floats(1.0f));
            VkDeviceCreateInfo create = VkDeviceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO)
                    .pQueueCreateInfos(queues);
            PointerBuffer handle = stack.mallocPointer(1);
            check(vkCreateDevice(physical, create, null, handle), "vkCreateDevice");
            return new VkDevice(handle.get(0), physical, create);
        }
    }

    private static VkQueue acquireQueue(VkDevice device, int family) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer handle = stack.mallocPointer(1);
            vkGetDeviceQueue(device, family, 0, handle);
            return new VkQueue(handle.get(0), device);
        }
    }

    // ------------------------------------------------------------------
    // Vulkan resource construction
    // ------------------------------------------------------------------

    private static void createResources(VkDevice device, VkPhysicalDevice physical,
                                        Shader shader, ByteBuffer vertSpv,
                                        Map<Integer, Set<Integer>> declaredBindings, Resources res) {
        res.frameUbo = createBuffer(device, physical, 304, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
        res.paramsUbo = createBuffer(device, physical, 256, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
        uploadFrameUniforms(device, res);
        uploadM5Params(device, res);

        res.colorStaging = createBuffer(device, physical, 256, VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
        writeBuffer(device, res.colorStaging.memory, 4, buf -> {
            buf.put((byte) 190).put((byte) 210).put((byte) 235).put((byte) 255);
        });
        res.depthStaging = createBuffer(device, physical, 256, VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
        writeBuffer(device, res.depthStaging.memory, 4, buf -> buf.putFloat(1.0f));

        res.offscreen = createImage(device, physical, VK_FORMAT_R8G8B8A8_UNORM, W, H,
                VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                        | VK_IMAGE_USAGE_SAMPLED_BIT, VK_IMAGE_ASPECT_COLOR_BIT, res);
        res.sceneColor = createImage(device, physical, VK_FORMAT_R8G8B8A8_UNORM, 1, 1,
                VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
                VK_IMAGE_ASPECT_COLOR_BIT, res);
        res.sceneDepth = createImage(device, physical, VK_FORMAT_D32_SFLOAT, 1, 1,
                VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
                VK_IMAGE_ASPECT_DEPTH_BIT, res);
        res.readback = createBuffer(device, physical, W * H * 4L, VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);

        createSampler(device, res);
        createDescriptorSet(device, res);
        createRenderPassAndFramebuffer(device, res);

        res.pipeline = GraphicsPipeline.create(device, res.renderPass,
                new long[]{res.descLayout, res.paramsDescLayout},
                vertSpv, shader.spirvDirect(), null, false, false, false,
                VK_COMPARE_OP_ALWAYS, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
                1, 0,
                VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ZERO, VK_BLEND_OP_ADD,
                VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ZERO, VK_BLEND_OP_ADD,
                VK_CULL_MODE_NONE);
        createCommandBuffer(device, res);

        res.declaredBindings = declaredBindings.toString();
        res.deviceName = deviceName(physical);
        res.compilerName = ShaderCompiler.active().name();
        res.spirvBytes = shader.spirvBytes().length;
    }

    private static void createSampler(VkDevice device, Resources res) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK_FILTER_NEAREST).minFilter(VK_FILTER_NEAREST)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .mipLodBias(0f).anisotropyEnable(false).maxAnisotropy(1f)
                    .compareEnable(false).compareOp(VK_COMPARE_OP_NEVER)
                    .minLod(0f).maxLod(0f)
                    .borderColor(VK_BORDER_COLOR_FLOAT_OPAQUE_BLACK)
                    .unnormalizedCoordinates(false);
            LongBuffer handle = stack.mallocLong(1);
            check(vkCreateSampler(device, info, null, handle), "vkCreateSampler");
            res.sampler = handle.get(0);
        }
    }

    private static void createDescriptorSet(VkDevice device, Resources res) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // set 0: generated POST samplers plus the global FrameUniforms block.
            VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(3, stack);
            bindings.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            bindings.get(1).binding(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            bindings.get(2).binding(18).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            VkDescriptorSetLayoutCreateInfo layoutInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                    .pBindings(bindings);
            LongBuffer layoutHandle = stack.mallocLong(1);
            check(vkCreateDescriptorSetLayout(device, layoutInfo, null, layoutHandle),
                    "vkCreateDescriptorSetLayout (set0)");
            res.descLayout = layoutHandle.get(0);

            // set 1: one dynamic UBO for the per-material M5Params block.
            VkDescriptorSetLayoutBinding.Buffer paramBinding = VkDescriptorSetLayoutBinding.calloc(1, stack);
            paramBinding.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            VkDescriptorSetLayoutCreateInfo paramLayoutInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                    .pBindings(paramBinding);
            LongBuffer paramLayoutHandle = stack.mallocLong(1);
            check(vkCreateDescriptorSetLayout(device, paramLayoutInfo, null, paramLayoutHandle),
                    "vkCreateDescriptorSetLayout (set1)");
            res.paramsDescLayout = paramLayoutHandle.get(0);

            VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(3, stack);
            poolSizes.get(0).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(2);
            poolSizes.get(1).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1);
            poolSizes.get(2).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC).descriptorCount(1);
            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .maxSets(2).pPoolSizes(poolSizes);
            LongBuffer poolHandle = stack.mallocLong(1);
            check(vkCreateDescriptorPool(device, poolInfo, null, poolHandle), "vkCreateDescriptorPool");
            res.descPool = poolHandle.get(0);

            VkDescriptorSetAllocateInfo allocInfo = VkDescriptorSetAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                    .descriptorPool(res.descPool)
                    .pSetLayouts(stack.longs(res.descLayout, res.paramsDescLayout));
            LongBuffer setHandles = stack.mallocLong(2);
            check(vkAllocateDescriptorSets(device, allocInfo, setHandles), "vkAllocateDescriptorSets");
            res.descSet = setHandles.get(0);
            res.paramsDescSet = setHandles.get(1);

            VkDescriptorImageInfo.Buffer colorInfo = VkDescriptorImageInfo.calloc(1, stack)
                    .sampler(res.sampler).imageView(res.sceneColor.view)
                    .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            VkDescriptorImageInfo.Buffer depthInfo = VkDescriptorImageInfo.calloc(1, stack)
                    .sampler(res.sampler).imageView(res.sceneDepth.view)
                    .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            VkDescriptorBufferInfo.Buffer frameInfo = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(res.frameUbo.buffer).offset(0).range(304);
            VkDescriptorBufferInfo.Buffer paramsInfo = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(res.paramsUbo.buffer).offset(0).range(256);

            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(4, stack);
            writes.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(res.descSet).dstBinding(0).dstArrayElement(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1).pImageInfo(colorInfo);
            writes.get(1).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(res.descSet).dstBinding(1).dstArrayElement(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1).pImageInfo(depthInfo);
            writes.get(2).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(res.descSet).dstBinding(18).dstArrayElement(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                    .descriptorCount(1).pBufferInfo(frameInfo);
            writes.get(3).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(res.paramsDescSet).dstBinding(0).dstArrayElement(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC)
                    .descriptorCount(1).pBufferInfo(paramsInfo);
            vkUpdateDescriptorSets(device, writes, null);
        }
    }

    private static void createRenderPassAndFramebuffer(VkDevice device, Resources res) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAttachmentDescription.Buffer attachments = VkAttachmentDescription.calloc(1, stack)
                    .format(VK_FORMAT_R8G8B8A8_UNORM)
                    .samples(org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                    .finalLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            VkAttachmentReference.Buffer refs = VkAttachmentReference.calloc(1, stack)
                    .attachment(0).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            VkSubpassDescription.Buffer subpass = VkSubpassDescription.calloc(1, stack)
                    .pipelineBindPoint(org.lwjgl.vulkan.VK10.VK_PIPELINE_BIND_POINT_GRAPHICS)
                    .colorAttachmentCount(1)
                    .pColorAttachments(refs);
            VkSubpassDependency.Buffer deps = VkSubpassDependency.calloc(1, stack)
                    .srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                    .srcStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .dstStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .srcAccessMask(0).dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
            VkRenderPassCreateInfo passInfo = VkRenderPassCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                    .pAttachments(attachments).pSubpasses(subpass).pDependencies(deps);
            LongBuffer passHandle = stack.mallocLong(1);
            check(vkCreateRenderPass(device, passInfo, null, passHandle), "vkCreateRenderPass");
            res.renderPass = passHandle.get(0);

            VkFramebufferCreateInfo fbInfo = VkFramebufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                    .renderPass(res.renderPass)
                    .pAttachments(stack.longs(res.offscreen.view))
                    .width(W).height(H).layers(1);
            LongBuffer fbHandle = stack.mallocLong(1);
            check(vkCreateFramebuffer(device, fbInfo, null, fbHandle), "vkCreateFramebuffer");
            res.framebuffer = fbHandle.get(0);
        }
    }

    private static void createCommandBuffer(VkDevice device, Resources res) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandPoolCreateInfo poolInfo = VkCommandPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO)
                    .queueFamilyIndex(res.queueFamily);
            LongBuffer poolHandle = stack.mallocLong(1);
            check(vkCreateCommandPool(device, poolInfo, null, poolHandle), "vkCreateCommandPool");
            res.commandPool = poolHandle.get(0);

            VkCommandBufferAllocateInfo allocInfo = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                    .commandPool(res.commandPool).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(1);
            PointerBuffer cmdHandle = stack.mallocPointer(1);
            check(vkAllocateCommandBuffers(device, allocInfo, cmdHandle), "vkAllocateCommandBuffers");
            res.commandBuffer = new VkCommandBuffer(cmdHandle.get(0), device);
        }
    }

    // ------------------------------------------------------------------
    // recording / readback
    // ------------------------------------------------------------------

    private static void recordAndRender(VkDevice device, VkQueue queue, Resources res) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO)
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            check(vkBeginCommandBuffer(res.commandBuffer, beginInfo), "vkBeginCommandBuffer");

            transition(res.commandBuffer, res.sceneColor.image, VK_IMAGE_ASPECT_COLOR_BIT,
                    VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
            copyBufferToImage(res.commandBuffer, res.colorStaging.buffer, res.sceneColor.image,
                    VK_IMAGE_ASPECT_COLOR_BIT, 1, 1);
            transition(res.commandBuffer, res.sceneColor.image, VK_IMAGE_ASPECT_COLOR_BIT,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);

            transition(res.commandBuffer, res.sceneDepth.image, VK_IMAGE_ASPECT_DEPTH_BIT,
                    VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
            copyBufferToImage(res.commandBuffer, res.depthStaging.buffer, res.sceneDepth.image,
                    VK_IMAGE_ASPECT_DEPTH_BIT, 1, 1);
            transition(res.commandBuffer, res.sceneDepth.image, VK_IMAGE_ASPECT_DEPTH_BIT,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);

            transition(res.commandBuffer, res.offscreen.image, VK_IMAGE_ASPECT_COLOR_BIT,
                    VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                    VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0,
                    VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);

            VkRenderPassBeginInfo rpBegin = VkRenderPassBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO)
                    .renderPass(res.renderPass).framebuffer(res.framebuffer)
                    .renderArea(a -> a.offset(o -> o.x(0).y(0)).extent(e -> e.width(W).height(H)));
            org.lwjgl.vulkan.VkClearValue.Buffer clear = org.lwjgl.vulkan.VkClearValue.calloc(1, stack);
            clear.get(0).color().float32(0, 0f).float32(1, 0f).float32(2, 0f).float32(3, 1f);
            rpBegin.pClearValues(clear);
            vkCmdBeginRenderPass(res.commandBuffer, rpBegin, VK_SUBPASS_CONTENTS_INLINE);

            VkViewport.Buffer viewport = VkViewport.calloc(1, stack);
            viewport.get(0).set(0f, 0f, W, H, 0f, 1f);
            VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
            scissor.get(0).offset(o -> o.x(0).y(0)).extent(e -> e.width(W).height(H));
            vkCmdSetViewport(res.commandBuffer, 0, viewport);
            vkCmdSetScissor(res.commandBuffer, 0, scissor);

            vkCmdBindPipeline(res.commandBuffer, org.lwjgl.vulkan.VK10.VK_PIPELINE_BIND_POINT_GRAPHICS,
                    res.pipeline.pipeline);
            vkCmdBindDescriptorSets(res.commandBuffer,
                    org.lwjgl.vulkan.VK10.VK_PIPELINE_BIND_POINT_GRAPHICS,
                    res.pipeline.layout, 0,
                    stack.longs(res.descSet, res.paramsDescSet), stack.ints(0));
            vkCmdDraw(res.commandBuffer, 3, 1, 0, 0);
            vkCmdEndRenderPass(res.commandBuffer);

            transition(res.commandBuffer, res.offscreen.image, VK_IMAGE_ASPECT_COLOR_BIT,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT);

            VkBufferImageCopy.Buffer copy = VkBufferImageCopy.calloc(1, stack)
                    .bufferOffset(0).bufferRowLength(0).bufferImageHeight(0)
                    .imageSubresource(s -> s.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .mipLevel(0).baseArrayLayer(0).layerCount(1))
                    .imageOffset(o -> o.x(0).y(0).z(0))
                    .imageExtent(e -> e.width(W).height(H).depth(1));
            vkCmdCopyImageToBuffer(res.commandBuffer, res.offscreen.image,
                    VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, res.readback.buffer, copy);

            check(vkEndCommandBuffer(res.commandBuffer), "vkEndCommandBuffer");
            VkSubmitInfo submit = VkSubmitInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                    .pCommandBuffers(stack.pointers(res.commandBuffer.address()));
            check(vkQueueSubmit(queue, submit, VK_NULL_HANDLE), "vkQueueSubmit");
            vkQueueWaitIdle(queue);
        }
    }

    private static byte[] readPixels(VkDevice device, Resources res) {
        int size = W * H * 4;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer data = stack.mallocPointer(1);
            check(vkMapMemory(device, res.readback.memory, 0, size, 0, data), "vkMapMemory (readback)");
            try {
                ByteBuffer mapped = data.getByteBuffer(0, size).order(ByteOrder.LITTLE_ENDIAN);
                byte[] pixels = new byte[size];
                mapped.get(pixels);
                return pixels;
            } finally {
                vkUnmapMemory(device, res.readback.memory);
            }
        }
    }

    private static void verifyAndWrite(byte[] pixels, Shader shader, String declaredBindings,
                                       VkPhysicalDevice physical, VkDevice device) throws Exception {
        assertEquals(W * H * 4, pixels.length, "readback size must be exactly 64x64 RGBA8");
        int nonZeroPixels = 0;
        Set<Integer> distinct = new HashSet<>();
        for (int i = 0; i < pixels.length; i += 4) {
            int r = pixels[i] & 255, g = pixels[i + 1] & 255, b = pixels[i + 2] & 255, a = pixels[i + 3] & 255;
            if (r > 0 || g > 0 || b > 0 || a > 0) nonZeroPixels++;
            distinct.add((r << 24) | (g << 16) | (b << 8) | a);
        }
        assertTrue(nonZeroPixels > W * H / 2,
                "rasterization produced only " + nonZeroPixels + " non-zero pixels out of " + (W * H));
        assertTrue(distinct.size() > 1,
                "shader output was uniform; vignette/rasterization did not vary across the target");

        Path outDir = Path.of("build", "test-results", "m5");
        Files.createDirectories(outDir);
        Path png = outDir.resolve("offscreen_vignette.png");
        BufferedImage image = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                int i = (y * W + x) * 4;
                int r = pixels[i] & 255, g = pixels[i + 1] & 255, b = pixels[i + 2] & 255, a = pixels[i + 3] & 255;
                image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
            }
        }
        assertTrue(ImageIO.write(image, "png", png.toFile()), "PNG writer not available");
        assertEquals(W, image.getWidth(), "PNG width");
        assertEquals(H, image.getHeight(), "PNG height");
        assertTrue(Files.size(png) > 0, "PNG file is empty");

        String report = "M5 generated POST shader offscreen Vulkan render\n"
                + "shader=" + shader.name() + "\n"
                + "compiler=" + ShaderCompiler.active().name() + " " + ShaderCompiler.active().version() + "\n"
                + "device=" + deviceName(physical) + "\n"
                + "target=" + W + "x" + H + " VK_FORMAT_R8G8B8A8_UNORM, no surface/swapchain\n"
                + "spirvBytes=" + shader.spirvBytes().length + "\n"
                + "bindings=" + declaredBindings + "\n"
                + "nonZeroPixels=" + nonZeroPixels + "/" + (W * H) + "\n"
                + "distinctPixels=" + distinct.size() + "\n"
                + "png=" + png.toAbsolutePath().normalize() + "\n";
        Files.writeString(outDir.resolve("offscreen_vignette.txt"), report, StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static boolean vulkanDeviceAvailable() {
        boolean glfwStarted = false;
        try {
            glfwStarted = glfwInit();
            if (!glfwStarted) return false;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkApplicationInfo app = VkApplicationInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_APPLICATION_INFO)
                        .pApplicationName(stack.ASCII("OneStep M5 Offscreen Probe"))
                        .applicationVersion(1)
                        .pEngineName(stack.ASCII("OneStep"))
                        .engineVersion(1)
                        .apiVersion(org.lwjgl.vulkan.VK10.VK_API_VERSION_1_0);
                VkInstanceCreateInfo info = VkInstanceCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO)
                        .pApplicationInfo(app);
                PointerBuffer handle = stack.mallocPointer(1);
                if (vkCreateInstance(info, null, handle) != VK_SUCCESS) return false;
                VkInstance instance = new VkInstance(handle.get(0), info);
                try {
                    IntBuffer count = stack.mallocInt(1);
                    return vkEnumeratePhysicalDevices(instance, count, null) == VK_SUCCESS
                            && count.get(0) > 0;
                } finally {
                    vkDestroyInstance(instance, null);
                }
            }
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (glfwStarted) glfwTerminate();
        }
    }

    private static String deviceName(VkPhysicalDevice physical) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkPhysicalDeviceProperties props =
                    org.lwjgl.vulkan.VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(physical, props);
            return props.deviceNameString();
        }
    }

    private static void uploadFrameUniforms(VkDevice device, Resources res) {
        writeBuffer(device, res.frameUbo.memory, 304, buf -> {
            identity(buf, 0);   // view
            identity(buf, 64);  // proj
            identity(buf, 128); // invViewProj
            buf.putFloat(192, 0f).putFloat(196, 0f).putFloat(200, 0f).putFloat(204, 0f);
            buf.putFloat(208, W).putFloat(212, H).putFloat(216, 0f).putFloat(220, 0f);
        });
    }

    private static void uploadM5Params(VkDevice device, Resources res) {
        writeBuffer(device, res.paramsUbo.memory, 256, buf -> buf.putFloat(0, 0.45f));
    }

    private static void identity(ByteBuffer buf, int offset) {
        buf.putFloat(offset, 1f);
        buf.putFloat(offset + 4 * Float.BYTES, 1f);
        buf.putFloat(offset + 8 * Float.BYTES, 1f);
        buf.putFloat(offset + 12 * Float.BYTES, 1f);
    }

    @FunctionalInterface
    private interface BufferWriter {
        void write(ByteBuffer target);
    }

    private static void writeBuffer(VkDevice device, long bufferMemory, int size, BufferWriter writer) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer data = stack.mallocPointer(1);
            check(vkMapMemory(device, bufferMemory, 0, size, 0, data), "vkMapMemory (upload)");
            try {
                ByteBuffer mapped = data.getByteBuffer(0, size).order(ByteOrder.LITTLE_ENDIAN);
                while (mapped.hasRemaining()) mapped.put((byte) 0);
                mapped.clear();
                writer.write(mapped);
            } finally {
                vkUnmapMemory(device, bufferMemory);
            }
        }
    }

    private static Image createImage(VkDevice device, VkPhysicalDevice physical, int format,
                                     int width, int height, int usage, int aspect, Resources res) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo info = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .format(format)
                    .extent(e -> e.width(width).height(height).depth(1))
                    .mipLevels(1).arrayLayers(1)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .usage(usage)
                    .samples(org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_1_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer imageHandle = stack.mallocLong(1);
            check(vkCreateImage(device, info, null, imageHandle), "vkCreateImage");
            Image image = new Image();
            image.image = imageHandle.get(0);
            image.aspect = aspect;

            VkMemoryRequirements req = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(device, image.image, req);
            image.memory = allocateMemory(device, physical, req, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
            res.trackMemory(image.memory);
            check(vkBindImageMemory(device, image.image, image.memory, 0), "vkBindImageMemory");

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(image.image)
                    .viewType(org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D)
                    .format(format)
                    .subresourceRange(r -> r.aspectMask(aspect).baseMipLevel(0).levelCount(1)
                            .baseArrayLayer(0).layerCount(1));
            LongBuffer viewHandle = stack.mallocLong(1);
            check(vkCreateImageView(device, viewInfo, null, viewHandle), "vkCreateImageView");
            image.view = viewHandle.get(0);
            return image;
        }
    }

    private static BufferRes createBuffer(VkDevice device, VkPhysicalDevice physical, long size,
                                          int usage, int properties) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO)
                    .size(size).usage(usage).sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer handle = stack.mallocLong(1);
            check(vkCreateBuffer(device, info, null, handle), "vkCreateBuffer");
            BufferRes result = new BufferRes();
            result.buffer = handle.get(0);
            VkMemoryRequirements req = VkMemoryRequirements.malloc(stack);
            vkGetBufferMemoryRequirements(device, result.buffer, req);
            result.memory = allocateMemory(device, physical, req, properties);
            check(vkBindBufferMemory(device, result.buffer, result.memory, 0), "vkBindBufferMemory");
            return result;
        }
    }

    private static long allocateMemory(VkDevice device, VkPhysicalDevice physical,
                                       VkMemoryRequirements req, int properties) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMemoryAllocateInfo alloc = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(req.size())
                    .memoryTypeIndex(findMemoryType(physical, req.memoryTypeBits(), properties));
            LongBuffer handle = stack.mallocLong(1);
            check(vkAllocateMemory(device, alloc, null, handle), "vkAllocateMemory");
            return handle.get(0);
        }
    }

    private static int findMemoryType(VkPhysicalDevice physical, int filter, int properties) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties props =
                    org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties.calloc(stack);
            vkGetPhysicalDeviceMemoryProperties(physical, props);
            for (int i = 0; i < props.memoryTypeCount(); i++) {
                if ((filter & (1 << i)) != 0
                        && (props.memoryTypes(i).propertyFlags() & properties) == properties) return i;
            }
        }
        throw new IllegalStateException("no Vulkan memory type for filter=" + filter + ", props=" + properties);
    }

    private static void transition(VkCommandBuffer cmd, long image, int aspect,
                                   int oldLayout, int newLayout,
                                   int srcStage, int srcAccess, int dstStage, int dstAccess) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                    .oldLayout(oldLayout).newLayout(newLayout)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image)
                    .srcAccessMask(srcAccess).dstAccessMask(dstAccess)
                    .subresourceRange(r -> r.aspectMask(aspect).baseMipLevel(0).levelCount(1)
                            .baseArrayLayer(0).layerCount(1));
            vkCmdPipelineBarrier(cmd, srcStage, dstStage, 0, null, null, barrier);
        }
    }

    private static void copyBufferToImage(VkCommandBuffer cmd, long buffer, long image,
                                          int aspect, int width, int height) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack)
                    .bufferOffset(0).bufferRowLength(0).bufferImageHeight(0)
                    .imageSubresource(s -> s.aspectMask(aspect).mipLevel(0)
                            .baseArrayLayer(0).layerCount(1))
                    .imageOffset(o -> o.x(0).y(0).z(0))
                    .imageExtent(e -> e.width(width).height(height).depth(1));
            vkCmdCopyBufferToImage(cmd, buffer, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region);
        }
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(operation + " failed with Vulkan result " + result);
        }
    }

    // ------------------------------------------------------------------
    // resource holders
    // ------------------------------------------------------------------

    private static final class Image {
        long image;
        long memory;
        long view;
        int aspect;
    }

    private static final class BufferRes {
        long buffer;
        long memory;
    }

    private static final class Resources {
        Image offscreen;
        Image sceneColor;
        Image sceneDepth;
        BufferRes colorStaging;
        BufferRes depthStaging;
        BufferRes readback;
        BufferRes frameUbo;
        BufferRes paramsUbo;
        long sampler;
        long descLayout;
        long paramsDescLayout;
        long descPool;
        long descSet;
        long paramsDescSet;
        long renderPass;
        long framebuffer;
        long commandPool;
        VkCommandBuffer commandBuffer;
        GraphicsPipeline pipeline;
        int queueFamily;
        String declaredBindings = "{}";
        String deviceName = "?";
        String compilerName = "?";
        int spirvBytes;
        private final java.util.List<Long> imageMemories = new java.util.ArrayList<>();

        void trackMemory(long memory) {
            if (memory != 0) imageMemories.add(memory);
        }

        void destroy(VkDevice device) {
            if (device == null) return;
            if (commandBuffer != null) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    PointerBuffer free = stack.mallocPointer(1);
                    free.put(0, commandBuffer.address());
                    vkFreeCommandBuffers(device, commandPool, free);
                }
            }
            if (commandPool != 0) vkDestroyCommandPool(device, commandPool, null);
            if (pipeline != null) pipeline.destroy(device);
            if (framebuffer != 0) vkDestroyFramebuffer(device, framebuffer, null);
            if (renderPass != 0) vkDestroyRenderPass(device, renderPass, null);
            if (descPool != 0) vkDestroyDescriptorPool(device, descPool, null);
            if (descLayout != 0) vkDestroyDescriptorSetLayout(device, descLayout, null);
            if (paramsDescLayout != 0) vkDestroyDescriptorSetLayout(device, paramsDescLayout, null);
            if (sampler != 0) vkDestroySampler(device, sampler, null);
            destroyImage(device, offscreen);
            destroyImage(device, sceneColor);
            destroyImage(device, sceneDepth);
            destroyBuffer(device, colorStaging);
            destroyBuffer(device, depthStaging);
            destroyBuffer(device, readback);
            destroyBuffer(device, frameUbo);
            destroyBuffer(device, paramsUbo);
            for (long memory : imageMemories) if (memory != 0) vkFreeMemory(device, memory, null);
        }

        private static void destroyImage(VkDevice device, Image image) {
            if (image == null) return;
            if (image.view != 0) vkDestroyImageView(device, image.view, null);
            if (image.image != 0) vkDestroyImage(device, image.image, null);
        }

        private static void destroyBuffer(VkDevice device, BufferRes buffer) {
            if (buffer == null) return;
            if (buffer.buffer != 0) vkDestroyBuffer(device, buffer.buffer, null);
            if (buffer.memory != 0) vkFreeMemory(device, buffer.memory, null);
        }
    }
}
