package vulkan;

import onestep.core.Log;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.glfw.GLFW.glfwGetFramebufferSize;
import static org.lwjgl.glfw.GLFW.glfwWaitEvents;
import static org.lwjgl.glfw.GLFWVulkan.glfwCreateWindowSurface;
import static org.lwjgl.glfw.GLFWVulkan.glfwGetRequiredInstanceExtensions;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.EXTDebugUtils.*;

/**
 * Instance/device/swapchain/sync. Owns NO render passes: the Renderer builds its own
 * (HDR pass + composite pass). Swapchain recreation is signalled through swapchainDirty
 * so the Renderer can rebuild everything that depends on the extent.
 */
public class VulkanContext {
    public long windowHandle;

    public VkInstance instance;
    public long surface;
    public long debugMessenger;
    public VkPhysicalDevice physicalDevice;
    public VkDevice device;
    public int graphicsQueueFamily = -1;
    public int presentQueueFamily = -1;
    public VkQueue graphicsQueue;
    public VkQueue presentQueue;

    public long swapChain;
    public List<Long> swapChainImages = new ArrayList<>();
    public List<Long> swapChainImageViews = new ArrayList<>();
    public int swapChainImageFormat;
    public VkExtent2D swapChainExtent;

    public long depthImage;
    public long depthImageMemory;
    public long depthImageView;

    public long commandPool;
    public static final int MAX_FRAMES_IN_FLIGHT = 2;
    public VkCommandBuffer[] commandBuffers = new VkCommandBuffer[MAX_FRAMES_IN_FLIGHT];

    public long[] imageAvailableSemaphores = new long[MAX_FRAMES_IN_FLIGHT]; // per frame in flight
    public long[] inFlightFences = new long[MAX_FRAMES_IN_FLIGHT];           // per frame in flight
    public long[] renderFinishedSemaphores = new long[0];                    // per swapchain image
    public int currentFrame = 0;

    /** Set when acquire/present reports out-of-date or suboptimal. The Renderer reacts to it. */
    public boolean swapchainDirty = false;

    /** True when the physical device supports sampler anisotropy (queried at device creation). */
    public boolean anisotropyAvailable = false;

    /** True when the physical device supports Vulkan's wide-line rasterization feature. */
    public boolean wideLinesAvailable = false;

    /** True when the physical device supports BC1-BC7 texture compression. */
    public boolean textureCompressionBCAvailable = false;

    /** Static mirror for public capability checks that do not hold a context instance. */
    public static boolean textureCompressionBCGlobal = false;

    /** Device line-width limits used to clamp the gizmo wireframe width. */
    public float maxLineWidth = 1f;
    public float lineWidthGranularity = 1f;

    /** Applied from {@code Config.validation} before the Vulkan instance is created. */
    public static boolean validationEnabled = true;

    private int imageIndex = -1;
    private VkCommandBuffer currentCommandBuffer;
    private boolean vsync = true;
    /** Present mode actually used by the current swapchain (VK_PRESENT_MODE_*). */
    public int activePresentMode = VK_PRESENT_MODE_FIFO_KHR;

    public void init(long window) {
        init(window, true);
    }

    /** Changes the present mode on the next frame by forcing a swapchain rebuild. */
    public void setVsync(boolean enabled) {
        if (vsync == enabled) return;
        vsync = enabled;
        swapchainDirty = true;
    }

    public boolean vsync() { return vsync; }

    /** Human-readable name of the present mode currently in use. */
    public String presentModeName() {
        return activePresentMode == VK_PRESENT_MODE_MAILBOX_KHR ? "MAILBOX"
                : activePresentMode == VK_PRESENT_MODE_IMMEDIATE_KHR ? "IMMEDIATE"
                : activePresentMode == VK_PRESENT_MODE_FIFO_RELAXED_KHR ? "FIFO_RELAXED"
                : "FIFO";
    }

    /** {@code vsync=true} uses FIFO (monitor refresh); false prefers IMMEDIATE when available. */
    public void init(long window, boolean vsync) {
        this.windowHandle = window;
        this.vsync = vsync;
        createInstance();
        createSurface();
        pickPhysicalDevice();
        createLogicalDevice();
        createSwapChain();
        createImageViews();
        createDepthResources();
        createCommandPool();
        createCommandBuffers();
        createSyncObjects();
        createRenderFinishedSemaphores();
    }

    // ------------------------------------------------------------ instance / device

    private void createInstance() {
        try (MemoryStack stack = stackPush()) {
            VkApplicationInfo appInfo = VkApplicationInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_APPLICATION_INFO)
                    .pApplicationName(stack.UTF8("OneStep"))
                    .applicationVersion(VK_MAKE_VERSION(1, 0, 0))
                    .pEngineName(stack.UTF8("NoEngine"))
                    .engineVersion(VK_MAKE_VERSION(1, 0, 0))
                    .apiVersion(VK_API_VERSION_1_0);

            IntBuffer layerCount = stack.mallocInt(1);
            vkEnumerateInstanceLayerProperties(layerCount, null);
            VkLayerProperties.Buffer availLayers = VkLayerProperties.calloc(layerCount.get(0), stack);
            vkEnumerateInstanceLayerProperties(layerCount, availLayers);
            boolean validationAvailable = false;
            for (int i = 0; i < layerCount.get(0); i++) {
                if ("VK_LAYER_KHRONOS_validation".equals(availLayers.get(i).layerNameString())) validationAvailable = true;
            }
            validationAvailable &= validationEnabled;

            PointerBuffer glfwExtensions = glfwGetRequiredInstanceExtensions();
            List<String> extList = new ArrayList<>();
            for (int i = 0; i < glfwExtensions.capacity(); i++) {
                extList.add(glfwExtensions.getStringUTF8(i));
            }
            IntBuffer extCount = stack.mallocInt(1);
            vkEnumerateInstanceExtensionProperties((String) null, extCount, null);
            VkExtensionProperties.Buffer availExts = VkExtensionProperties.calloc(extCount.get(0), stack);
            vkEnumerateInstanceExtensionProperties((String) null, extCount, availExts);
            boolean debugUtilsAvailable = false;
            for (int i = 0; i < extCount.get(0); i++) {
                if ("VK_EXT_debug_utils".equals(availExts.get(i).extensionNameString())) debugUtilsAvailable = true;
            }
            if (debugUtilsAvailable) extList.add("VK_EXT_debug_utils");

            PointerBuffer exts = stack.mallocPointer(extList.size());
            for (String e : extList) exts.put(stack.UTF8(e));
            exts.flip();

            PointerBuffer layerBuf = null;
            if (validationAvailable) {
                layerBuf = stack.mallocPointer(1);
                layerBuf.put(stack.UTF8("VK_LAYER_KHRONOS_validation")).flip();
            }

            VkInstanceCreateInfo createInfo = VkInstanceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO)
                    .pApplicationInfo(appInfo)
                    .ppEnabledExtensionNames(exts);
            if (layerBuf != null) createInfo.ppEnabledLayerNames(layerBuf);

            PointerBuffer pInstance = stack.mallocPointer(1);
            if (vkCreateInstance(createInfo, null, pInstance) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create instance");
            }
            instance = new VkInstance(pInstance.get(0), createInfo);

            if (debugUtilsAvailable) {
                VkDebugUtilsMessengerCreateInfoEXT debugInfo = VkDebugUtilsMessengerCreateInfoEXT.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_DEBUG_UTILS_MESSENGER_CREATE_INFO_EXT)
                        .messageSeverity(VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT | VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT)
                        .messageType(VK_DEBUG_UTILS_MESSAGE_TYPE_GENERAL_BIT_EXT | VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT | VK_DEBUG_UTILS_MESSAGE_TYPE_PERFORMANCE_BIT_EXT)
                        .pfnUserCallback((messageSeverity, messageTypes, pCallbackData, pUserData) -> {
                            VkDebugUtilsMessengerCallbackDataEXT data = VkDebugUtilsMessengerCallbackDataEXT.create(pCallbackData);
                            System.err.println("VALIDATION: " + data.pMessageString());
                            return VK_FALSE;
                        });
                LongBuffer pMessenger = stack.mallocLong(1);
                if (vkCreateDebugUtilsMessengerEXT(instance, debugInfo, null, pMessenger) == VK_SUCCESS) {
                    debugMessenger = pMessenger.get(0);
                }
            }
        }
    }

    private void createSurface() {
        try (MemoryStack stack = stackPush()) {
            LongBuffer pSurface = stack.mallocLong(1);
            if (glfwCreateWindowSurface(instance, windowHandle, null, pSurface) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create window surface");
            }
            surface = pSurface.get(0);
        }
    }

    private void pickPhysicalDevice() {
        try (MemoryStack stack = stackPush()) {
            IntBuffer deviceCount = stack.mallocInt(1);
            vkEnumeratePhysicalDevices(instance, deviceCount, null);
            if (deviceCount.get(0) == 0) throw new RuntimeException("No physical devices");
            PointerBuffer devices = stack.mallocPointer(deviceCount.get(0));
            vkEnumeratePhysicalDevices(instance, deviceCount, devices);
            for (int i = 0; i < deviceCount.get(0); i++) {
                VkPhysicalDevice dev = new VkPhysicalDevice(devices.get(i), instance);
                if (isDeviceSuitable(dev)) {
                    physicalDevice = dev;
                    break;
                }
            }
            if (physicalDevice == null) throw new RuntimeException("No suitable GPU");
        }
    }

    private boolean isDeviceSuitable(VkPhysicalDevice dev) {
        try (MemoryStack stack = stackPush()) {
            IntBuffer count = stack.mallocInt(1);
            vkGetPhysicalDeviceQueueFamilyProperties(dev, count, null);
            VkQueueFamilyProperties.Buffer props = VkQueueFamilyProperties.calloc(count.get(0), stack);
            vkGetPhysicalDeviceQueueFamilyProperties(dev, count, props);
            boolean graphics = false, present = false;
            int g = -1, p = -1;
            for (int i = 0; i < count.get(0); i++) {
                if ((props.get(i).queueFlags() & VK_QUEUE_GRAPHICS_BIT) != 0) { graphics = true; if (g == -1) g = i; }
                IntBuffer presentSupport = stack.mallocInt(1);
                vkGetPhysicalDeviceSurfaceSupportKHR(dev, i, surface, presentSupport);
                if (presentSupport.get(0) == VK_TRUE) { present = true; if (p == -1) p = i; }
            }
            if (!graphics || !present) return false;

            IntBuffer extCount = stack.mallocInt(1);
            vkEnumerateDeviceExtensionProperties(dev, (String) null, extCount, null);
            VkExtensionProperties.Buffer exts = VkExtensionProperties.calloc(extCount.get(0), stack);
            vkEnumerateDeviceExtensionProperties(dev, (String) null, extCount, exts);
            boolean swapExt = false;
            for (int i = 0; i < extCount.get(0); i++) {
                if (VK_KHR_SWAPCHAIN_EXTENSION_NAME.equals(exts.get(i).extensionNameString())) swapExt = true;
            }
            if (!swapExt) return false;

            // only commit the queue families for a device we actually accept
            graphicsQueueFamily = g;
            presentQueueFamily = (p == -1 ? g : p);
            return true;
        }
    }

    private void createLogicalDevice() {
        try (MemoryStack stack = stackPush()) {
            int[] uniqueFamilies = (graphicsQueueFamily == presentQueueFamily)
                    ? new int[]{graphicsQueueFamily}
                    : new int[]{graphicsQueueFamily, presentQueueFamily};

            VkDeviceQueueCreateInfo.Buffer queueCreateInfos = VkDeviceQueueCreateInfo.calloc(uniqueFamilies.length, stack);
            for (int i = 0; i < uniqueFamilies.length; i++) {
                queueCreateInfos.get(i)
                        .sType(VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO)
                        .queueFamilyIndex(uniqueFamilies[i])
                        .pQueuePriorities(stack.floats(1.0f));
            }

            // Point-light shadow cubes need samplerCubeArrayShadow/SPIR-V
            // SampledCubeArray, which requires the imageCubeArray feature.
            VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(physicalDevice, properties);
            VkPhysicalDeviceFeatures supported = VkPhysicalDeviceFeatures.calloc(stack);
            vkGetPhysicalDeviceFeatures(physicalDevice, supported);
            anisotropyAvailable = supported.samplerAnisotropy();
            wideLinesAvailable = supported.wideLines();
            textureCompressionBCAvailable = supported.textureCompressionBC();
            textureCompressionBCGlobal = textureCompressionBCAvailable;
            maxLineWidth = properties.limits().lineWidthRange().get(1);
            lineWidthGranularity = properties.limits().lineWidthGranularity();
            VkPhysicalDeviceFeatures features = VkPhysicalDeviceFeatures.calloc(stack)
                    .imageCubeArray(supported.imageCubeArray())
                    .textureCompressionBC(supported.textureCompressionBC())
                    .samplerAnisotropy(anisotropyAvailable)
                    .wideLines(wideLinesAvailable);

            PointerBuffer extensions = stack.mallocPointer(1);
            extensions.put(stack.UTF8(VK_KHR_SWAPCHAIN_EXTENSION_NAME)).flip();

            VkDeviceCreateInfo createInfo = VkDeviceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO)
                    .pQueueCreateInfos(queueCreateInfos)
                    .ppEnabledExtensionNames(extensions)
                    .pEnabledFeatures(features);

            PointerBuffer pDevice = stack.mallocPointer(1);
            if (vkCreateDevice(physicalDevice, createInfo, null, pDevice) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create logical device");
            }
            device = new VkDevice(pDevice.get(0), physicalDevice, createInfo);

            PointerBuffer pQueue = stack.mallocPointer(1);
            vkGetDeviceQueue(device, graphicsQueueFamily, 0, pQueue);
            graphicsQueue = new VkQueue(pQueue.get(0), device);
            vkGetDeviceQueue(device, presentQueueFamily, 0, pQueue);
            presentQueue = new VkQueue(pQueue.get(0), device);
        }
    }

    // ------------------------------------------------------------ swapchain

    private void createSwapChain() {
        try (MemoryStack stack = stackPush()) {
            VkSurfaceCapabilitiesKHR caps = VkSurfaceCapabilitiesKHR.malloc(stack);
            vkGetPhysicalDeviceSurfaceCapabilitiesKHR(physicalDevice, surface, caps);

            IntBuffer formatCount = stack.mallocInt(1);
            vkGetPhysicalDeviceSurfaceFormatsKHR(physicalDevice, surface, formatCount, null);
            VkSurfaceFormatKHR.Buffer formats = VkSurfaceFormatKHR.malloc(formatCount.get(0), stack);
            vkGetPhysicalDeviceSurfaceFormatsKHR(physicalDevice, surface, formatCount, formats);

            VkSurfaceFormatKHR surfaceFormat = formats.get(0);
            for (int i = 0; i < formatCount.get(0); i++) {
                VkSurfaceFormatKHR f = formats.get(i);
                if (f.format() == VK_FORMAT_B8G8R8A8_SRGB && f.colorSpace() == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) {
                    surfaceFormat = f;
                    break;
                }
            }
            swapChainImageFormat = surfaceFormat.format();

            IntBuffer presentCount = stack.mallocInt(1);
            vkGetPhysicalDeviceSurfacePresentModesKHR(physicalDevice, surface, presentCount, null);
            IntBuffer presentModes = stack.mallocInt(presentCount.get(0));
            vkGetPhysicalDeviceSurfacePresentModesKHR(physicalDevice, surface, presentCount, presentModes);
            int presentMode = vsync ? VK_PRESENT_MODE_FIFO_KHR : VK_PRESENT_MODE_IMMEDIATE_KHR;
            if (!vsync) {
                boolean immediateSupported = false;
                for (int i = 0; i < presentCount.get(0); i++) {
                    if (presentModes.get(i) == VK_PRESENT_MODE_IMMEDIATE_KHR) {
                        immediateSupported = true;
                        break;
                    }
                }
                if (!immediateSupported) presentMode = VK_PRESENT_MODE_FIFO_KHR;
            }
            activePresentMode = presentMode;

            // Extent: use the surface's extent, or the real framebuffer size if the surface leaves it undefined
            int width, height;
            if (caps.currentExtent().width() != 0xFFFFFFFF) {
                width = caps.currentExtent().width();
                height = caps.currentExtent().height();
            } else {
                IntBuffer pw = stack.mallocInt(1), ph = stack.mallocInt(1);
                glfwGetFramebufferSize(windowHandle, pw, ph);
                width = Math.max(caps.minImageExtent().width(), Math.min(caps.maxImageExtent().width(), pw.get(0)));
                height = Math.max(caps.minImageExtent().height(), Math.min(caps.maxImageExtent().height(), ph.get(0)));
            }
            if (swapChainExtent != null) swapChainExtent.free();
            swapChainExtent = VkExtent2D.malloc();
            swapChainExtent.width(width).height(height);

            int imageCount = caps.minImageCount() + 1;
            if (caps.maxImageCount() > 0 && imageCount > caps.maxImageCount()) imageCount = caps.maxImageCount();

            VkSwapchainCreateInfoKHR createInfo = VkSwapchainCreateInfoKHR.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR)
                    .surface(surface)
                    .minImageCount(imageCount)
                    .imageFormat(surfaceFormat.format())
                    .imageColorSpace(surfaceFormat.colorSpace())
                    .imageExtent(swapChainExtent)
                    .imageArrayLayers(1)
                    .imageUsage(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT
                            | ((caps.supportedUsageFlags() & VK_IMAGE_USAGE_TRANSFER_SRC_BIT) != 0
                            ? VK_IMAGE_USAGE_TRANSFER_SRC_BIT : 0))
                    .imageSharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .preTransform(caps.currentTransform())
                    .compositeAlpha(VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)
                    .presentMode(presentMode)
                    .clipped(true)
                    .oldSwapchain(VK_NULL_HANDLE);

            LongBuffer pSwapChain = stack.mallocLong(1);
            if (vkCreateSwapchainKHR(device, createInfo, null, pSwapChain) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create swap chain");
            }
            swapChain = pSwapChain.get(0);

            IntBuffer imgCount = stack.mallocInt(1);
            vkGetSwapchainImagesKHR(device, swapChain, imgCount, null);
            LongBuffer imgs = stack.mallocLong(imgCount.get(0));
            vkGetSwapchainImagesKHR(device, swapChain, imgCount, imgs);
            swapChainImages.clear();
            for (int i = 0; i < imgCount.get(0); i++) swapChainImages.add(imgs.get(i));
        }
    }

    private void createImageViews() {
        swapChainImageViews.clear();
        for (long img : swapChainImages) {
            try (MemoryStack stack = stackPush()) {
                VkImageViewCreateInfo createInfo = VkImageViewCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                        .image(img)
                        .viewType(VK_IMAGE_VIEW_TYPE_2D)
                        .format(swapChainImageFormat)
                        .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1));
                LongBuffer pView = stack.mallocLong(1);
                if (vkCreateImageView(device, createInfo, null, pView) != VK_SUCCESS) {
                    throw new RuntimeException("Failed to create image view");
                }
                swapChainImageViews.add(pView.get(0));
            }
        }
    }

    private void createDepthResources() {
        int depthFormat = VK_FORMAT_D32_SFLOAT;
        try (MemoryStack stack = stackPush()) {
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .extent(e -> e.width(swapChainExtent.width()).height(swapChainExtent.height()).depth(1))
                    .mipLevels(1)
                    .arrayLayers(1)
                    .format(depthFormat)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .usage(VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer pImage = stack.mallocLong(1);
            if (vkCreateImage(device, imageInfo, null, pImage) != VK_SUCCESS) throw new RuntimeException("depth image");
            depthImage = pImage.get(0);

            VkMemoryRequirements memReq = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(device, depthImage, memReq);
            VkMemoryAllocateInfo allocInfo = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(memReq.size())
                    .memoryTypeIndex(Buffer.findMemoryType(physicalDevice, memReq.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));
            LongBuffer pMem = stack.mallocLong(1);
            vkAllocateMemory(device, allocInfo, null, pMem);
            depthImageMemory = pMem.get(0);
            vkBindImageMemory(device, depthImage, depthImageMemory, 0);

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(depthImage)
                    .viewType(VK_IMAGE_VIEW_TYPE_2D)
                    .format(depthFormat)
                    .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT).baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1));
            LongBuffer pView = stack.mallocLong(1);
            vkCreateImageView(device, viewInfo, null, pView);
            depthImageView = pView.get(0);
        }
    }

    // ------------------------------------------------------------ commands / sync

    private void createCommandPool() {
        try (MemoryStack stack = stackPush()) {
            VkCommandPoolCreateInfo poolInfo = VkCommandPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO)
                    .queueFamilyIndex(graphicsQueueFamily)
                    .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT);
            LongBuffer pPool = stack.mallocLong(1);
            if (vkCreateCommandPool(device, poolInfo, null, pPool) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create command pool");
            }
            commandPool = pPool.get(0);
        }
    }

    private void createCommandBuffers() {
        try (MemoryStack stack = stackPush()) {
            VkCommandBufferAllocateInfo allocInfo = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                    .commandPool(commandPool)
                    .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(MAX_FRAMES_IN_FLIGHT);
            PointerBuffer pCmds = stack.mallocPointer(MAX_FRAMES_IN_FLIGHT);
            if (vkAllocateCommandBuffers(device, allocInfo, pCmds) != VK_SUCCESS) {
                throw new RuntimeException("Failed to allocate command buffers");
            }
            for (int i = 0; i < MAX_FRAMES_IN_FLIGHT; i++) {
                commandBuffers[i] = new VkCommandBuffer(pCmds.get(i), device);
            }
        }
    }

    /** Allocates and begins a short-lived primary command buffer for one-shot GPU work. */
    public VkCommandBuffer beginSingleTimeCommands() {
        try (MemoryStack stack = stackPush()) {
            VkCommandBufferAllocateInfo allocInfo = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                    .commandPool(commandPool)
                    .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(1);
            PointerBuffer pCmd = stack.mallocPointer(1);
            if (vkAllocateCommandBuffers(device, allocInfo, pCmd) != VK_SUCCESS) {
                throw new RuntimeException("Failed to allocate one-shot command buffer");
            }
            VkCommandBuffer cmd = new VkCommandBuffer(pCmd.get(0), device);
            VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO)
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            vkBeginCommandBuffer(cmd, beginInfo);
            return cmd;
        }
    }

    /** Ends, submits, waits for, and frees a command buffer from beginSingleTimeCommands(). */
    public void endSingleTimeCommands(VkCommandBuffer cmd) {
        try (MemoryStack stack = stackPush()) {
            vkEndCommandBuffer(cmd);
            VkSubmitInfo submitInfo = VkSubmitInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                    .pCommandBuffers(stack.pointers(cmd.address()));
            vkQueueSubmit(graphicsQueue, submitInfo, VK_NULL_HANDLE);
            vkQueueWaitIdle(graphicsQueue);
            PointerBuffer free = stack.mallocPointer(1);
            free.put(0, cmd.address());
            vkFreeCommandBuffers(device, commandPool, free);
        }
    }

    private void createSyncObjects() {
        try (MemoryStack stack = stackPush()) {
            VkSemaphoreCreateInfo semInfo = VkSemaphoreCreateInfo.calloc(stack).sType(VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO);
            VkFenceCreateInfo fenceInfo = VkFenceCreateInfo.calloc(stack).sType(VK_STRUCTURE_TYPE_FENCE_CREATE_INFO).flags(VK_FENCE_CREATE_SIGNALED_BIT);
            for (int i = 0; i < MAX_FRAMES_IN_FLIGHT; i++) {
                LongBuffer pSem = stack.mallocLong(1);
                LongBuffer pFence = stack.mallocLong(1);
                if (vkCreateSemaphore(device, semInfo, null, pSem) != VK_SUCCESS ||
                        vkCreateFence(device, fenceInfo, null, pFence) != VK_SUCCESS) {
                    throw new RuntimeException("Failed to create sync objects");
                }
                imageAvailableSemaphores[i] = pSem.get(0);
                inFlightFences[i] = pFence.get(0);
            }
        }
    }

    /** One "render finished" semaphore per swapchain image (what the presentation engine actually waits on). */
    private void createRenderFinishedSemaphores() {
        renderFinishedSemaphores = new long[swapChainImages.size()];
        try (MemoryStack stack = stackPush()) {
            VkSemaphoreCreateInfo semInfo = VkSemaphoreCreateInfo.calloc(stack).sType(VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO);
            for (int i = 0; i < renderFinishedSemaphores.length; i++) {
                LongBuffer pSem = stack.mallocLong(1);
                if (vkCreateSemaphore(device, semInfo, null, pSem) != VK_SUCCESS) {
                    throw new RuntimeException("Failed to create render-finished semaphore");
                }
                renderFinishedSemaphores[i] = pSem.get(0);
            }
        }
    }

    private void destroyRenderFinishedSemaphores() {
        for (long s : renderFinishedSemaphores) vkDestroySemaphore(device, s, null);
        renderFinishedSemaphores = new long[0];
    }

    // ------------------------------------------------------------ frame

    public VkCommandBuffer getCurrentCommandBuffer() { return commandBuffers[currentFrame]; }

    /** Fence signalled by the submitted frame at {@code frameIndex}; used by frame capture. */
    public long frameFence(int frameIndex) { return inFlightFences[frameIndex]; }

    /**
     * Waits until the frame slot about to be written is no longer being read by the GPU.
     * Renderer calls this before uploading per-frame buffers; {@link #beginFrame()} repeats
     * the wait as a no-op, then resets the fence and starts recording.
     */
    public void waitForCurrentFrame() {
        try (MemoryStack stack = stackPush()) {
            vkWaitForFences(device, stack.longs(inFlightFences[currentFrame]), true, Long.MAX_VALUE);
        }
    }

    /** Returns the swapchain image index, or -1 if the swapchain is out of date (swapchainDirty is set). */
    public int beginFrame() {
        try (MemoryStack stack = stackPush()) {
            vkWaitForFences(device, stack.longs(inFlightFences[currentFrame]), true, Long.MAX_VALUE);

            IntBuffer pImageIndex = stack.mallocInt(1);
            int res = vkAcquireNextImageKHR(device, swapChain, Long.MAX_VALUE,
                    imageAvailableSemaphores[currentFrame], VK_NULL_HANDLE, pImageIndex);
            if (res == VK_ERROR_OUT_OF_DATE_KHR) {
                // Fence was NOT reset yet, so the next frame won't deadlock waiting on it.
                swapchainDirty = true;
                return -1;
            } else if (res != VK_SUCCESS && res != VK_SUBOPTIMAL_KHR) {
                throw new RuntimeException("Failed to acquire swap chain image: " + res);
            }
            imageIndex = pImageIndex.get(0);

            // Only reset the fence once we are certain we will submit work that signals it
            vkResetFences(device, stack.longs(inFlightFences[currentFrame]));

            VkCommandBuffer cmd = commandBuffers[currentFrame];
            vkResetCommandBuffer(cmd, 0);
            VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO);
            vkBeginCommandBuffer(cmd, beginInfo);
            currentCommandBuffer = cmd;
            return imageIndex;
        }
    }

    public void endFrame(int imageIndex) {
        try (MemoryStack stack = stackPush()) {
            VkCommandBuffer cmd = currentCommandBuffer;
            vkEndCommandBuffer(cmd);

            LongBuffer pWaitSem = stack.longs(imageAvailableSemaphores[currentFrame]);
            LongBuffer pSignalSem = stack.longs(renderFinishedSemaphores[imageIndex]);
            IntBuffer waitStages = stack.ints(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT);

            VkSubmitInfo submitInfo = VkSubmitInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                    .waitSemaphoreCount(1)
                    .pWaitSemaphores(pWaitSem)
                    .pWaitDstStageMask(waitStages)
                    .pCommandBuffers(stack.pointers(cmd.address()))
                    .pSignalSemaphores(pSignalSem);
            if (vkQueueSubmit(graphicsQueue, submitInfo, inFlightFences[currentFrame]) != VK_SUCCESS) {
                throw new RuntimeException("Failed to submit draw command buffer");
            }

            VkPresentInfoKHR presentInfo = VkPresentInfoKHR.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PRESENT_INFO_KHR)
                    .pWaitSemaphores(pSignalSem)
                    .swapchainCount(1)
                    .pSwapchains(stack.longs(swapChain))
                    .pImageIndices(stack.ints(imageIndex));
            int res = vkQueuePresentKHR(presentQueue, presentInfo);
            if (res == VK_ERROR_OUT_OF_DATE_KHR || res == VK_SUBOPTIMAL_KHR) {
                swapchainDirty = true; // Renderer rebuilds everything at the start of the next frame
            } else if (res != VK_SUCCESS) {
                throw new RuntimeException("Failed to present: " + res);
            }

            currentFrame = (currentFrame + 1) % MAX_FRAMES_IN_FLIGHT;
        }
    }

    public void beginRenderPass(VkCommandBuffer cmd, long renderPass, long framebuffer, int width, int height, float r, float g, float b) {
        beginRenderPass(cmd, renderPass, framebuffer, width, height, r, g, b, true);
    }

    public void beginRenderPass(VkCommandBuffer cmd, long renderPass, long framebuffer, int width, int height,
                                float r, float g, float b, boolean hasDepth) {
        try (MemoryStack stack = stackPush()) {
            VkRenderPassBeginInfo rpBegin = VkRenderPassBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO)
                    .renderPass(renderPass)
                    .framebuffer(framebuffer);
            rpBegin.renderArea().offset().set(0, 0);
            rpBegin.renderArea().extent().set(width, height);

            int clearCount = hasDepth ? 2 : 1;
            VkClearValue.Buffer clears = VkClearValue.calloc(clearCount, stack);
            clears.get(0).color().float32(0, r).float32(1, g).float32(2, b).float32(3, 1.0f);
            if (hasDepth) clears.get(1).depthStencil().depth(1.0f).stencil(0);
            rpBegin.pClearValues(clears);
            vkCmdBeginRenderPass(cmd, rpBegin, VK_SUBPASS_CONTENTS_INLINE);

            // Pipelines use dynamic viewport/scissor, so set them for every pass
            VkViewport.Buffer vp = VkViewport.calloc(1, stack);
            vp.x(0).y(0).width(width).height(height).minDepth(0).maxDepth(1);
            vkCmdSetViewport(cmd, 0, vp);
            VkRect2D.Buffer sc = VkRect2D.calloc(1, stack);
            sc.offset().set(0, 0);
            sc.extent().set(width, height);
            vkCmdSetScissor(cmd, 0, sc);
        }
    }

    /**
     * Rebuilds swapchain, image views, depth and per-image semaphores.
     * Blocks while the window is minimized (0x0 framebuffer). The Renderer must rebuild
     * everything that depends on the extent right after calling this.
     */
    public void recreateSwapChain() {
        try (MemoryStack stack = stackPush()) {
            IntBuffer pw = stack.mallocInt(1), ph = stack.mallocInt(1);
            glfwGetFramebufferSize(windowHandle, pw, ph);
            while (pw.get(0) == 0 || ph.get(0) == 0) {
                glfwWaitEvents();
                glfwGetFramebufferSize(windowHandle, pw, ph);
            }
        }

        vkDeviceWaitIdle(device);

        destroyRenderFinishedSemaphores();
        for (long iv : swapChainImageViews) vkDestroyImageView(device, iv, null);
        swapChainImageViews.clear();
        if (depthImageView != 0) { vkDestroyImageView(device, depthImageView, null); depthImageView = 0; }
        if (depthImage != 0) { vkDestroyImage(device, depthImage, null); depthImage = 0; }
        if (depthImageMemory != 0) { vkFreeMemory(device, depthImageMemory, null); depthImageMemory = 0; }
        vkDestroySwapchainKHR(device, swapChain, null);

        createSwapChain();
        createImageViews();
        createDepthResources();
        createRenderFinishedSemaphores();
        swapchainDirty = false;
    }

    public void cleanup() {
        vkDeviceWaitIdle(device);

        for (int i = 0; i < MAX_FRAMES_IN_FLIGHT; i++) {
            vkDestroySemaphore(device, imageAvailableSemaphores[i], null);
            vkDestroyFence(device, inFlightFences[i], null);
        }
        destroyRenderFinishedSemaphores();
        vkDestroyCommandPool(device, commandPool, null);
        for (long iv : swapChainImageViews) vkDestroyImageView(device, iv, null);
        if (depthImageView != 0) vkDestroyImageView(device, depthImageView, null);
        if (depthImage != 0) vkDestroyImage(device, depthImage, null);
        if (depthImageMemory != 0) vkFreeMemory(device, depthImageMemory, null);
        vkDestroySwapchainKHR(device, swapChain, null);
        if (swapChainExtent != null) { swapChainExtent.free(); swapChainExtent = null; }
        vkDestroyDevice(device, null);
        vkDestroySurfaceKHR(instance, surface, null);
        if (debugMessenger != 0) vkDestroyDebugUtilsMessengerEXT(instance, debugMessenger, null);
        vkDestroyInstance(instance, null);
    }
}