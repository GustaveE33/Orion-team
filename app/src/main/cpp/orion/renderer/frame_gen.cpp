#include "frame_gen.hpp"

#include <android/log.h>
#include <unistd.h>

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <sys/stat.h>
#include <vector>

#include "fg_pacing.hpp"
#include "lsfg/lsfg_engine.h"
#include "lsfg/lsfg_vkd.h"
#include "wfg/wfg_engine.h"
#include "winfg/winfg_engine.h"

#define FG_LOG(...) __android_log_print(ANDROID_LOG_INFO, "FrameGen", __VA_ARGS__)

namespace {

bool hasEglExtension(EGLDisplay display, const char *name) {
    const char *list = eglQueryString(display, EGL_EXTENSIONS);
    return list && strstr(list, name);
}

}  // namespace

FrameGen::FrameGen() = default;

FrameGen::~FrameGen() {
    destroy();
}

const char *FrameGen::backendName() const {
    if (activeEngine != 0) return "native";
    switch (device.backend) {
        case zerofg::Backend::kCompat: return "compat";
        case zerofg::Backend::kQcom: return "qcom";
        default: return "modern";
    }
}

VkFormat FrameGen::currentVkFormat() const {
    return activeEngine == 0 ? VK_FORMAT_A2B10G10R10_UNORM_PACK32 : VK_FORMAT_R8G8B8A8_UNORM;
}

uint32_t FrameGen::currentAhbFormat() const {
    return activeEngine == 0 ? AHARDWAREBUFFER_FORMAT_R10G10B10A2_UNORM : AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;
}

bool FrameGen::canRetry(const EngineConfig &config) const {
    if (vulkanBroken) return false;
    if (!broken) return true;
    if (config.engine != activeEngine) return true;
    if (config.engine == 1 && config.lsfgCachePath != activeLsfgCachePath) return true;
    return false;
}

void FrameGen::clearEngineFailure() {
    if (!vulkanBroken) {
        broken = false;
        reason.clear();
    }
}

void FrameGen::resetEngines() {
    if (device.device != VK_NULL_HANDLE) vkDeviceWaitIdle(device.device);
    engine.reset();
    lsfgEngine.reset();
    wfgEngine.reset();
    winfgEngine.reset();
}

void FrameGen::cut() {
    havePair = false;
    cutPending = true;
    if (activeEngine == 1 && lsfgEngine) lsfgEngine->reset();
    else if (activeEngine == 3 && winfgEngine) winfgEngine->reset();
}

void FrameGen::fail(const char *why) {
    reason = why;
    broken = true;
    FG_LOG("not available: %s", why);
}

bool FrameGen::openVulkan() {
    orion::FgDevice::Options options;
    options.external = true;
    std::string why;
    if (!device.open(options, why)) { vulkanBroken = true; fail(why.c_str()); return false; }
    FG_LOG("device %s: Vulkan %u.%u, subgroup %u, sync2 %s, high priority %s, GPU fences %s", device.name, VK_VERSION_MAJOR(device.apiVersion), VK_VERSION_MINOR(device.apiVersion),
           device.capabilities.subgroup_size, device.sync2 ? "yes" : "no", device.highPriority ? "yes" : "no", device.syncFiles ? "yes" : "no");

    // fences GL and Vulkan pass to each other need EGL's side of it as well
    static auto dupFence = (PFNEGLDUPNATIVEFENCEFDANDROIDPROC) eglGetProcAddress("eglDupNativeFenceFDANDROID");
    gpuSync = device.syncFiles && dupFence && hasEglExtension(display, "EGL_ANDROID_native_fence_sync") && hasEglExtension(display, "EGL_KHR_wait_sync") &&
              hasEglExtension(display, "EGL_KHR_fence_sync");

    VkCommandPoolCreateInfo poolInfo{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
    poolInfo.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
    poolInfo.queueFamilyIndex = device.family;
    if (vkCreateCommandPool(device.device, &poolInfo, nullptr, &pool) != VK_SUCCESS) { vulkanBroken = true; fail("no command pool"); return false; }

    VkQueryPoolCreateInfo queryInfo{VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO};
    queryInfo.queryType = VK_QUERY_TYPE_TIMESTAMP;
    queryInfo.queryCount = kOutputs * 2;
    if (vkCreateQueryPool(device.device, &queryInfo, nullptr, &timestamps) != VK_SUCCESS) timestamps = VK_NULL_HANDLE;

    VkCommandBufferAllocateInfo allocInfo{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
    allocInfo.commandPool = pool;
    allocInfo.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    allocInfo.commandBufferCount = 1;
    for (int k = 0; k < kOutputs; k++) {
        Output &o = outputs[k];
        if (vkAllocateCommandBuffers(device.device, &allocInfo, &o.cmd) != VK_SUCCESS) { vulkanBroken = true; fail("no command buffer"); return false; }
        VkFenceCreateInfo fenceInfo{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        fenceInfo.flags = VK_FENCE_CREATE_SIGNALED_BIT;
        if (vkCreateFence(device.device, &fenceInfo, nullptr, &o.fence) != VK_SUCCESS) { vulkanBroken = true; fail("no fence"); return false; }
        VkSemaphoreCreateInfo chainInfo{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
        if (vkCreateSemaphore(device.device, &chainInfo, nullptr, &chainDone[k]) != VK_SUCCESS) { vulkanBroken = true; fail("no chain semaphore"); return false; }
        if (gpuSync) {
            VkExportSemaphoreCreateInfo exportInfo{VK_STRUCTURE_TYPE_EXPORT_SEMAPHORE_CREATE_INFO};
            exportInfo.handleTypes = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT;
            VkSemaphoreCreateInfo semInfo{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
            semInfo.pNext = &exportInfo;
            if (vkCreateSemaphore(device.device, &semInfo, nullptr, &o.done) != VK_SUCCESS) gpuSync = false;
        }
    }
    if (gpuSync) {
        VkSemaphoreCreateInfo semInfo{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
        if (vkCreateSemaphore(device.device, &semInfo, nullptr, &glDone) != VK_SUCCESS) gpuSync = false;
    }
    FG_LOG("GPU-side hand-offs between GL and Vulkan: %s", gpuSync ? "on" : "off (the CPU waits)");
    openCache();
    return true;
}

// The pipeline cache: Mali and Adreno compile the engine's ~15 compute shaders when a pipeline is made (hundreds of milliseconds in all, a visible
// hitch on every start of generation and every change of cost tier). The driver validates the data against its own build and device, so a file from
// another driver is simply ignored.
void FrameGen::openCache() {
    cachePath.clear();
    cacheBytes = 0;
    char name[256] = {0};
    if (FILE *f = fopen("/proc/self/cmdline", "r")) {
        size_t n = fread(name, 1, sizeof name - 1, f);
        name[n] = 0;
        fclose(f);
    }
    if (char *colon = strchr(name, ':')) *colon = 0;      // a service process: the package is before the colon
    if (!strchr(name, '.')) return;                       // not a package name (a test program)
    std::string dir = std::string("/data/data/") + name + "/cache";
    mkdir(dir.c_str(), 0700);
    dir += "/orion-fg";
    mkdir(dir.c_str(), 0700);
    cachePath = dir + "/pipelines.bin";
    std::vector<char> data;
    if (FILE *f = fopen(cachePath.c_str(), "rb")) {
        fseek(f, 0, SEEK_END);
        long size = ftell(f);
        fseek(f, 0, SEEK_SET);
        if (size > 0 && size <= (16L << 20)) {
            data.resize((size_t) size);
            if (fread(data.data(), 1, data.size(), f) != data.size()) data.clear();
        }
        fclose(f);
    }
    VkPipelineCacheCreateInfo info{VK_STRUCTURE_TYPE_PIPELINE_CACHE_CREATE_INFO};
    info.initialDataSize = data.size();
    info.pInitialData = data.empty() ? nullptr : data.data();
    if (vkCreatePipelineCache(device.device, &info, nullptr, &pipelineCache) != VK_SUCCESS && !data.empty()) {
        info.initialDataSize = 0;
        info.pInitialData = nullptr;
        if (vkCreatePipelineCache(device.device, &info, nullptr, &pipelineCache) != VK_SUCCESS) pipelineCache = VK_NULL_HANDLE;
    }
    cacheBytes = data.size();
    FG_LOG("pipeline cache: %s, %zu bytes read", pipelineCache ? "on" : "off", data.size());
}

void FrameGen::saveCache() {
    if (!pipelineCache || cachePath.empty()) return;
    size_t size = 0;
    if (vkGetPipelineCacheData(device.device, pipelineCache, &size, nullptr) != VK_SUCCESS || size == 0 || size == cacheBytes || size > (16u << 20)) return;
    std::vector<char> data(size);
    if (vkGetPipelineCacheData(device.device, pipelineCache, &size, data.data()) != VK_SUCCESS) return;
    const std::string tmp = cachePath + ".tmp";
    FILE *f = fopen(tmp.c_str(), "wb");
    if (!f) return;
    const bool ok = fwrite(data.data(), 1, size, f) == size;
    fclose(f);
    if (ok && rename(tmp.c_str(), cachePath.c_str()) == 0) {
        cacheBytes = size;
        FG_LOG("pipeline cache: %zu bytes written", size);
    } else {
        remove(tmp.c_str());
    }
}

bool FrameGen::createEngine() {
    zerofg::CreateInfo info;
    info.vulkan.instance = device.instance;
    info.vulkan.physical_device = device.physical;
    info.vulkan.device = device.device;
    info.vulkan.get_instance_proc_addr = vkGetInstanceProcAddr;
    info.vulkan.pipeline_cache = pipelineCache;
    info.mode = quality ? zerofg::Mode::kZero : zerofg::Mode::kReallyZero;
    info.backend = device.backend;
    info.capabilities = device.capabilities;
    info.frame_context_count = kOutputs + 1;    // one more than the most phases of a pair
    // cost tiers: the dense-flow engine gives up a little picture for GPU time (zerofg.h DfOption; the lab put it at -0.1 dB or less on real footage)
    static const uint32_t tierOptions[3] = { 0, zerofg::kDfCoarseFlow | zerofg::kDfTwoSteps, zerofg::kDfFast };
    info.df_options = tierOptions[std::clamp(wantTier, 0, 2)];
    zerofg::Status status = zerofg::Status::kSuccess;
    engine = zerofg::Interpolator::Create(info, &status);
    if (!engine) {
        // a fast path this driver cannot take: the engine's plain forms
        if (device.backend != zerofg::Backend::kCompat) {
            FG_LOG("engine (%s) refused (%d), trying the compatible forms", backendName(), (int) status);
            device.backend = zerofg::Backend::kCompat;
            info.backend = device.backend;
            engine = zerofg::Interpolator::Create(info, &status);
        }
        if (!engine) {
            fail("the frame generation engine could not start on this GPU");
            return false;
        }
    }
    engineQuality = quality;
    engineTier = wantTier;
    saveCache();
    FG_LOG("engine: %s, tier %d, %s forms, %s precision", engineName(), engineTier, backendName(), engine->HalfPrecision() ? "half" : "float");
    return true;
}

bool FrameGen::createExtEngine(const EngineConfig &cfg) {
    if (cfg.engine == 1) {
        if (!device.lsfgCaps.supported()) {
            fail(device.lsfgCaps.reason);
            return false;
        }
        if (cfg.lsfgCachePath.empty()) {
            fail("Download Lossless Scaling in Steam, or import Lossless.dll in Orion settings");
            return false;
        }
        if (!lsfgVkdInit(device.vk)) {
            fail("LSFG Vulkan functions are not available on this driver");
            return false;
        }
        lsfgEngine = std::make_unique<lsfg::Engine>();
        if (!lsfgEngine->init(device.device, device.physical, cfg.lsfgCachePath, device.lsfgCaps.features.spirvTarget)) {
            lsfgEngine.reset();
            fail("Download Lossless Scaling in Steam, or import Lossless.dll in Orion settings");
            return false;
        }
        FG_LOG("engine: LSFG Native ready");
        return true;
    }
    if (cfg.engine == 2) {
        wfgEngine = std::make_unique<wfg::Engine>();
        if (!wfgEngine->init(device.vk, device.physical, device.device)) {
            wfgEngine.reset();
            fail("WFG could not start on this GPU");
            return false;
        }
        FG_LOG("engine: WFG ready");
        return true;
    }
    if (cfg.engine == 3) {
        winfgEngine = std::make_unique<winfg::Engine>();
        if (!winfgEngine->init(device.vk, device.physical, device.device, device.family, device.queue)) {
            winfgEngine.reset();
            fail("Win-FG Native could not start on this GPU");
            return false;
        }
        FG_LOG("engine: Win-FG Native ready");
        return true;
    }
    fail("Unknown frame generation engine");
    return false;
}

void FrameGen::configureExtEngine(const EngineConfig &cfg, int w, int h) {
    if (activeEngine == 1 && lsfgEngine) {
        lsfgEngine->configure((uint32_t) std::clamp(cfg.multiplier, 2, 4), 0, cfg.flowScale, cfg.refreshHz);
        if (w > 0 && h > 0) lsfgEngine->setGuestExtent((uint32_t) w, (uint32_t) h);
    } else if (activeEngine == 2 && wfgEngine) {
        wfgEngine->configure(cfg.wfgFast ? wfg::kMinSideFast : wfg::kMinSideBalance, 0, cfg.refreshHz);
    } else if (activeEngine == 3 && winfgEngine) {
        winfgEngine->configure((uint32_t) std::clamp(cfg.multiplier, 2, 4), cfg.winfgModel, cfg.winfgPreset, cfg.flowScale);
    }
}

bool FrameGen::createShared(Shared &shared, bool output) {
    const VkFormat kFormat = currentVkFormat();
    AHardwareBuffer_Desc desc{};
    desc.width = (uint32_t) width;
    desc.height = (uint32_t) height;
    desc.layers = 1;
    desc.format = currentAhbFormat();
    // GL draws the real frames (framebuffer) and only shows the generated ones; Vulkan reads the first and, where the driver lets it, writes the second as storage
    bool storage = false;
    if (output) {
        desc.usage = AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE | AHARDWAREBUFFER_USAGE_GPU_DATA_BUFFER;
        storage = AHardwareBuffer_allocate(&desc, &shared.buffer) == 0;
        if (!storage) {
            desc.usage = AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE | AHARDWAREBUFFER_USAGE_GPU_FRAMEBUFFER;
            shared.buffer = nullptr;
        }
    } else {
        desc.usage = AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE | AHARDWAREBUFFER_USAGE_GPU_FRAMEBUFFER;
    }
    if (!shared.buffer && AHardwareBuffer_allocate(&desc, &shared.buffer) != 0) return false;

    VkAndroidHardwareBufferFormatPropertiesANDROID format{VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID};
    VkAndroidHardwareBufferPropertiesANDROID props{VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID};
    props.pNext = &format;
    if (device.getBufferProperties(device.device, shared.buffer, &props) != VK_SUCCESS) return false;
    if (format.format != kFormat) { FG_LOG("the buffer's Vulkan format is %d, not the expected one", (int) format.format); return false; }

    shared.usage = VK_IMAGE_USAGE_SAMPLED_BIT;
    if (!output && activeEngine != 0)
        shared.usage |= VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
    if (output) {
        shared.usage |= VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        if (storage) {
            VkPhysicalDeviceExternalImageFormatInfo external{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_IMAGE_FORMAT_INFO};
            external.handleType = VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID;
            VkPhysicalDeviceImageFormatInfo2 query{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_IMAGE_FORMAT_INFO_2};
            query.pNext = &external;
            query.format = kFormat;
            query.type = VK_IMAGE_TYPE_2D;
            query.tiling = VK_IMAGE_TILING_OPTIMAL;
            query.usage = shared.usage | VK_IMAGE_USAGE_STORAGE_BIT;
            VkImageFormatProperties2 answer{VK_STRUCTURE_TYPE_IMAGE_FORMAT_PROPERTIES_2};
            if (device.getImageFormatProperties2(device.physical, &query, &answer) == VK_SUCCESS && (format.formatFeatures & VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT))
                shared.usage |= VK_IMAGE_USAGE_STORAGE_BIT;
        }
    }

    VkExternalMemoryImageCreateInfo externalImage{VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO};
    externalImage.handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID;
    VkImageCreateInfo imageInfo{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
    imageInfo.pNext = &externalImage;
    imageInfo.imageType = VK_IMAGE_TYPE_2D;
    imageInfo.format = kFormat;
    imageInfo.extent = {(uint32_t) width, (uint32_t) height, 1};
    imageInfo.mipLevels = 1;
    imageInfo.arrayLayers = 1;
    imageInfo.samples = VK_SAMPLE_COUNT_1_BIT;
    imageInfo.tiling = VK_IMAGE_TILING_OPTIMAL;
    imageInfo.usage = shared.usage;
    imageInfo.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    if (vkCreateImage(device.device, &imageInfo, nullptr, &shared.image) != VK_SUCCESS) return false;

    VkMemoryDedicatedAllocateInfo dedicated{VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO};
    dedicated.image = shared.image;
    VkImportAndroidHardwareBufferInfoANDROID import{VK_STRUCTURE_TYPE_IMPORT_ANDROID_HARDWARE_BUFFER_INFO_ANDROID};
    import.pNext = &dedicated;
    import.buffer = shared.buffer;
    VkMemoryAllocateInfo allocInfo{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
    allocInfo.pNext = &import;
    allocInfo.allocationSize = props.allocationSize;
    allocInfo.memoryTypeIndex = (uint32_t) __builtin_ctz(props.memoryTypeBits);
    if (vkAllocateMemory(device.device, &allocInfo, nullptr, &shared.memory) != VK_SUCCESS) return false;
    if (vkBindImageMemory(device.device, shared.image, shared.memory, 0) != VK_SUCCESS) return false;
    VkImageViewCreateInfo viewInfo{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
    viewInfo.image = shared.image;
    viewInfo.viewType = VK_IMAGE_VIEW_TYPE_2D;
    viewInfo.format = kFormat;
    viewInfo.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    if (vkCreateImageView(device.device, &viewInfo, nullptr, &shared.view) != VK_SUCCESS) return false;

    // the GL side: a texture over the same buffer, and for a real frame a framebuffer the scene is drawn into
    const EGLint attribs[] = {EGL_IMAGE_PRESERVED_KHR, EGL_TRUE, EGL_NONE};
    shared.eglImage = eglCreateImageKHR(display, EGL_NO_CONTEXT, EGL_NATIVE_BUFFER_ANDROID, eglGetNativeClientBufferANDROID(shared.buffer), attribs);
    if (shared.eglImage == EGL_NO_IMAGE_KHR) return false;
    glGenTextures(1, &shared.texture);
    glBindTexture(GL_TEXTURE_2D, shared.texture);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glEGLImageTargetTexture2DOES(GL_TEXTURE_2D, shared.eglImage);
    glBindTexture(GL_TEXTURE_2D, 0);
    if (glGetError() != GL_NO_ERROR) return false;
    if (!output) {
        glGenFramebuffers(1, &shared.framebuffer);
        glBindFramebuffer(GL_FRAMEBUFFER, shared.framebuffer);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, shared.texture, 0);
        bool complete = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        if (!complete) { FG_LOG("GL cannot draw into a hardware buffer of this format"); return false; }
    }
    return true;
}

void FrameGen::destroyShared(Shared &shared) {
    if (shared.framebuffer) glDeleteFramebuffers(1, &shared.framebuffer);
    if (shared.texture) glDeleteTextures(1, &shared.texture);
    if (shared.eglImage != EGL_NO_IMAGE_KHR) eglDestroyImageKHR(display, shared.eglImage);
    if (device.device != VK_NULL_HANDLE) {
        if (shared.view) vkDestroyImageView(device.device, shared.view, nullptr);
        if (shared.image) vkDestroyImage(device.device, shared.image, nullptr);
        if (shared.memory) vkFreeMemory(device.device, shared.memory, nullptr);
    }
    if (shared.buffer) AHardwareBuffer_release(shared.buffer);
    shared = Shared{};
}

void FrameGen::destroySized() {
    if (device.device != VK_NULL_HANDLE) vkDeviceWaitIdle(device.device);
    if (lsfgEngine) lsfgEngine->forgetTargets();
    if (wfgEngine) wfgEngine->forgetTargets();
    for (Shared &slot : slots) destroyShared(slot);
    for (Output &o : outputs) {
        destroyShared(o.shared);
        if (o.syncFd >= 0) close(o.syncFd);
        o.syncFd = -1;
        o.submitted = o.timed = false;
        o.ms = 0;
    }
    width = height = 0;
    resetPairs();
}

void FrameGen::resetPairs() {
    for (Output &o : outputs) {
        if (o.syncFd >= 0) close(o.syncFd);
        o.syncFd = -1;
        o.submitted = o.timed = false;
        o.ms = 0;
    }
    if (lastDoneFd >= 0) close(lastDoneFd);
    lastDoneFd = -1;
    haveNewest = havePair = false;
    cutPending = true;
}

bool FrameGen::resize(int w, int h) {
    destroySized();
    width = w;
    height = h;
    for (Shared &slot : slots)
        if (!createShared(slot, false)) return false;
    directOutput = true;
    for (Output &o : outputs) {
        if (!createShared(o.shared, true)) return false;
        directOutput = directOutput && (o.shared.usage & VK_IMAGE_USAGE_STORAGE_BIT);
    }
    const VkFormat kFormat = currentVkFormat();
    if (activeEngine == 0) {
        zerofg::Status status = engine->Resize((uint32_t) w, (uint32_t) h, kFormat, kFormat);
        if (status != zerofg::Status::kSuccess) { FG_LOG("engine resize %dx%d failed: %d", w, h, (int) status); return false; }
    } else if (activeEngine == 1) {
        if (!directOutput) { fail("This GPU cannot write LSFG storage images to shared buffers"); return false; }
        if (!lsfgEngine || !lsfgEngine->prepare((uint32_t) w, (uint32_t) h, kFormat)) { fail("LSFG could not prepare for this size"); return false; }
    } else if (activeEngine == 2) {
        if (!wfgEngine || !wfgEngine->prepare((uint32_t) w, (uint32_t) h, kFormat)) { fail("WFG could not prepare for this size"); return false; }
    } else if (activeEngine == 3) {
        if (!directOutput) { fail("This GPU cannot write Win-FG storage images to shared buffers"); return false; }
        if (!winfgEngine || !winfgEngine->prepare((uint32_t) w, (uint32_t) h, kFormat)) { fail("Win-FG could not prepare for this size"); return false; }
    }
    FG_LOG("generating at %dx%d (engine %d), output written %s", w, h, activeEngine, directOutput ? "in place" : "then copied");
    return true;
}

bool FrameGen::prepare(EGLDisplay eglDisplay, int w, int h, bool wantQuality, int tier, bool tierFixed) {
    EngineConfig cfg;
    cfg.engine = 0;
    cfg.quality = wantQuality;
    cfg.tier = tier;
    cfg.tierFixed = tierFixed;
    return prepare(eglDisplay, w, h, cfg);
}

bool FrameGen::prepare(EGLDisplay eglDisplay, int w, int h, const EngineConfig &cfg) {
    if (vulkanBroken) return false;
    if (broken) {
        if (!canRetry(cfg)) return false;
        clearEngineFailure();
    }
    display = eglDisplay;
    quality = cfg.quality;
    wantTier = cfg.tier;
    tierChosen = cfg.tierFixed;
    if (!vulkanReady) {
        vulkanReady = true;
        if (!openVulkan()) return false;
    }

    const bool switchingEngine = cfg.engine != activeEngine;
    const bool zeroFgChanged = cfg.engine == 0 && engine && (quality != engineQuality || engineTier != wantTier);
    const bool lsfgChanged = cfg.engine == 1 && lsfgEngine && cfg.lsfgCachePath != activeLsfgCachePath;
    const bool noEngine = !engine && !lsfgEngine && !wfgEngine && !winfgEngine;

    if (switchingEngine || zeroFgChanged || lsfgChanged || noEngine) {
        const bool old8 = activeEngine > 0;
        const bool new8 = cfg.engine > 0;
        if (switchingEngine && old8 != new8) {
            destroySized();
        }
        resetEngines();
        activeEngine = cfg.engine;
        activeLsfgCachePath = cfg.lsfgCachePath;
        extSourceSeq = 0;

        if (activeEngine == 0) {
            if (!quality && !tierChosen && wantTier < fgpace::startTier(device.name))
                wantTier = fgpace::startTier(device.name);
            if (!createEngine()) return false;
        } else if (!createExtEngine(cfg)) {
            return false;
        }
        configureExtEngine(cfg, w, h);

        if (w > 0 && w == width && h == height && slots[0].image != VK_NULL_HANDLE) {
            resetPairs();
            const VkFormat kFormat = currentVkFormat();
            bool ok = false;
            if (activeEngine == 0) {
                ok = engine->Resize((uint32_t) w, (uint32_t) h, kFormat, kFormat) == zerofg::Status::kSuccess;
            } else if (activeEngine == 1) {
                ok = directOutput && lsfgEngine->prepare((uint32_t) w, (uint32_t) h, kFormat);
            } else if (activeEngine == 2) {
                ok = wfgEngine->prepare((uint32_t) w, (uint32_t) h, kFormat);
            } else if (activeEngine == 3) {
                ok = directOutput && winfgEngine->prepare((uint32_t) w, (uint32_t) h, kFormat);
            }
            if (!ok) {
                destroySized();
                fail("the engine could not prepare at this size");
                return false;
            }
        } else {
            width = height = 0;
        }
    } else {
        configureExtEngine(cfg, w, h);
        if (w > 0 && w == width && h == height && slots[0].image != VK_NULL_HANDLE) {
            const VkFormat kFormat = currentVkFormat();
            if (activeEngine == 1 && lsfgEngine && !lsfgEngine->prepare((uint32_t) w, (uint32_t) h, kFormat)) {
                destroySized(); fail("LSFG could not rebuild at this size"); return false;
            }
            if (activeEngine == 3 && winfgEngine && !winfgEngine->prepare((uint32_t) w, (uint32_t) h, kFormat)) {
                destroySized(); fail("Win-FG could not rebuild at this size"); return false;
            }
        }
    }

    if (activeEngine == 0 && ++prepared == 240) saveCache();
    if (w != width || h != height || slots[0].image == VK_NULL_HANDLE) {
        if (!resize(w, h)) {
            destroySized();
            if (!broken) fail("the shared frames could not be made at this size");
            return false;
        }
    }
    return true;
}

int FrameGen::nativeFence() {
    static auto dupFence = (PFNEGLDUPNATIVEFENCEFDANDROIDPROC) eglGetProcAddress("eglDupNativeFenceFDANDROID");
    EGLSyncKHR sync = eglCreateSyncKHR(display, EGL_SYNC_NATIVE_FENCE_ANDROID, nullptr);
    if (sync == EGL_NO_SYNC_KHR) return -1;
    glFlush();      // the fence only exists once its commands are on their way
    int fd = dupFence(display, sync);
    eglDestroySyncKHR(display, sync);
    return fd;
}

// GL waits on the GPU for a fence from Vulkan; the descriptor is spent either way.
void FrameGen::waitOn(int fd) {
    const EGLint attribs[] = {EGL_SYNC_NATIVE_FENCE_FD_ANDROID, fd, EGL_NONE};
    EGLSyncKHR sync = eglCreateSyncKHR(display, EGL_SYNC_NATIVE_FENCE_ANDROID, attribs);
    if (sync == EGL_NO_SYNC_KHR) {
        close(fd);
        vkQueueWaitIdle(device.queue);
        return;
    }
    eglWaitSyncKHR(display, sync, 0);
    eglDestroySyncKHR(display, sync);
}

GLuint FrameGen::beginScene() {
    // Vulkan may still be reading the buffer the scene is about to be drawn into (an overtaken pair): GL waits for it on the GPU
    if (lastDoneFd >= 0) {
        waitOn(lastDoneFd);
        lastDoneFd = -1;
    }
    drawing = haveNewest ? (newest + 1) % kSlots : 0;
    return slots[drawing].framebuffer;
}

bool FrameGen::commitScene() {
    previous = newest;
    newest = drawing;
    slots[newest].sequence = ++sequence;
    havePair = haveNewest && !cutPending;
    haveNewest = true;
    cutPending = false;
    return havePair;
}

bool FrameGen::recordPhase(int k, float phase, VkSemaphore wait) {
    Output &o = outputs[k];
    // this output's last use is done before its command buffer and the engine's descriptors for it are used again (a frame ago: no wait in practice)
    if (vkWaitForFences(device.device, 1, &o.fence, VK_TRUE, 200ull * 1000 * 1000) != VK_SUCCESS) { fail("the GPU did not finish a generated frame"); return false; }
    if (o.timed && timestamps != VK_NULL_HANDLE) {
        uint64_t stamps[2] = {};
        if (vkGetQueryPoolResults(device.device, timestamps, (uint32_t) k * 2, 2, sizeof stamps, stamps, sizeof(uint64_t), VK_QUERY_RESULT_64_BIT) == VK_SUCCESS)
            o.ms = (float) ((double) (stamps[1] - stamps[0]) * device.timestampPeriod / 1e6);
    }
    vkResetFences(device.device, 1, &o.fence);
    vkResetCommandBuffer(o.cmd, 0);
    VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    vkBeginCommandBuffer(o.cmd, &begin);
    if (timestamps != VK_NULL_HANDLE) {
        vkCmdResetQueryPool(o.cmd, timestamps, (uint32_t) k * 2, 2);
        vkCmdWriteTimestamp(o.cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, timestamps, (uint32_t) k * 2);
        o.timed = true;
    }

    // ownership of the shared buffers comes from GL (the foreign queue) and goes back to it afterwards
    auto transfer = [&](VkImage image, VkImageLayout from, VkImageLayout to, uint32_t srcFamily, uint32_t dstFamily) {
        VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
        b.srcAccessMask = VK_ACCESS_MEMORY_WRITE_BIT;
        b.dstAccessMask = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT;
        b.oldLayout = from;
        b.newLayout = to;
        b.srcQueueFamilyIndex = srcFamily;
        b.dstQueueFamilyIndex = dstFamily;
        b.image = image;
        b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        vkCmdPipelineBarrier(o.cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, 0, nullptr, 0, nullptr, 1, &b);
    };
    const VkImageLayout read = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    Shared &before = slots[previous], &latest = slots[newest];
    transfer(before.image, VK_IMAGE_LAYOUT_GENERAL, read, device.foreignFamily, device.family);
    transfer(latest.image, VK_IMAGE_LAYOUT_GENERAL, read, device.foreignFamily, device.family);
    transfer(o.shared.image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL, device.foreignFamily, device.family);

    auto wrap = [&](const Shared &shared, VkImageLayout layout) {
        zerofg::Image z;
        z.image = shared.image;
        z.view = shared.view;
        z.layout = layout;
        z.format = VK_FORMAT_A2B10G10R10_UNORM_PACK32;
        z.width = (uint32_t) width;
        z.height = (uint32_t) height;
        z.usage = shared.usage;
        z.tiling = VK_IMAGE_TILING_OPTIMAL;
        z.creation_facts_known = true;
        z.sequence = shared.sequence;
        return z;
    };
    zerofg::Status status = engine->Interpolate(o.cmd, (uint32_t) k, wrap(before, read), wrap(latest, read), phase, wrap(o.shared, VK_IMAGE_LAYOUT_GENERAL));

    transfer(before.image, read, VK_IMAGE_LAYOUT_GENERAL, device.family, device.foreignFamily);
    transfer(latest.image, read, VK_IMAGE_LAYOUT_GENERAL, device.family, device.foreignFamily);
    transfer(o.shared.image, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_GENERAL, device.family, device.foreignFamily);
    if (timestamps != VK_NULL_HANDLE) vkCmdWriteTimestamp(o.cmd, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, timestamps, (uint32_t) k * 2 + 1);
    vkEndCommandBuffer(o.cmd);
    if (status != zerofg::Status::kSuccess) {
        FG_LOG("interpolate: %d", (int) status);
        // the fence was reset: signal it again so nothing waits on work that was never submitted
        VkSubmitInfo empty{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        vkQueueSubmit(device.queue, 1, &empty, o.fence);
        fail("the engine refused a frame");
        return false;
    }

    const VkPipelineStageFlags waitStage = VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
    VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
    submit.waitSemaphoreCount = wait != VK_NULL_HANDLE ? 1 : 0;
    submit.pWaitSemaphores = &wait;
    submit.pWaitDstStageMask = &waitStage;
    submit.commandBufferCount = 1;
    submit.pCommandBuffers = &o.cmd;
    submit.signalSemaphoreCount = gpuSync ? 1 : 0;
    submit.pSignalSemaphores = &o.done;
    if (vkQueueSubmit(device.queue, 1, &submit, o.fence) != VK_SUCCESS) { fail("the GPU refused the work"); return false; }
    o.submitted = true;

    o.cpuWait = !gpuSync;
    if (gpuSync) {
        VkSemaphoreGetFdInfoKHR info{VK_STRUCTURE_TYPE_SEMAPHORE_GET_FD_INFO_KHR};
        info.semaphore = o.done;
        info.handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT;
        int fd = -1;
        if (device.getSemaphoreFd(device.device, &info, &fd) == VK_SUCCESS) o.syncFd = fd;   // -1 with success: already signalled, nothing to wait for
        else o.cpuWait = true;
    }
    return true;
}

void FrameGen::waitGlFence(VkSemaphore &outWait) {
    outWait = VK_NULL_HANDLE;
    if (gpuSync) {
        int fd = nativeFence();
        if (fd >= 0) {
            VkImportSemaphoreFdInfoKHR import{VK_STRUCTURE_TYPE_IMPORT_SEMAPHORE_FD_INFO_KHR};
            import.semaphore = glDone;
            import.flags = VK_SEMAPHORE_IMPORT_TEMPORARY_BIT;
            import.handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT;
            import.fd = fd;
            if (device.importSemaphoreFd(device.device, &import) == VK_SUCCESS) {
                outWait = glDone;
            } else {
                close(fd);
                glFinish();
            }
        } else {
            glFinish();
        }
    } else {
        glFinish();
    }
}

bool FrameGen::recordExtPrime(VkSemaphore wait) {
    Output &o = outputs[0];
    if (o.syncFd >= 0) { close(o.syncFd); o.syncFd = -1; }
    if (vkWaitForFences(device.device, 1, &o.fence, VK_TRUE, 200ull * 1000 * 1000) != VK_SUCCESS) {
        fail("the GPU did not finish priming a frame");
        return false;
    }
    if (o.timed && timestamps != VK_NULL_HANDLE) {
        uint64_t stamps[2] = {};
        if (vkGetQueryPoolResults(device.device, timestamps, 0, 2, sizeof stamps, stamps, sizeof(uint64_t), VK_QUERY_RESULT_64_BIT) == VK_SUCCESS)
            o.ms = (float) ((double) (stamps[1] - stamps[0]) * device.timestampPeriod / 1e6);
    }
    vkResetFences(device.device, 1, &o.fence);
    vkResetCommandBuffer(o.cmd, 0);
    VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    vkBeginCommandBuffer(o.cmd, &begin);

    auto transfer = [&](VkImage image, VkImageLayout from, VkImageLayout to, uint32_t srcFamily, uint32_t dstFamily) {
        VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
        b.srcAccessMask = VK_ACCESS_MEMORY_WRITE_BIT;
        b.dstAccessMask = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT;
        b.oldLayout = from;
        b.newLayout = to;
        b.srcQueueFamilyIndex = srcFamily;
        b.dstQueueFamilyIndex = dstFamily;
        b.image = image;
        b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        vkCmdPipelineBarrier(o.cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, 0, nullptr, 0, nullptr, 1, &b);
    };

    Shared &latest = slots[newest];
    transfer(latest.image, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_GENERAL, device.foreignFamily, device.family);
    if (activeEngine == 1 && lsfgEngine) lsfgEngine->process(o.cmd, latest.image, (uint32_t) width, (uint32_t) height, 0);
    else if (activeEngine == 2 && wfgEngine) wfgEngine->process(o.cmd, latest.image, (uint32_t) width, (uint32_t) height, 0);
    else if (activeEngine == 3 && winfgEngine) winfgEngine->process(o.cmd, latest.image, (uint32_t) width, (uint32_t) height, 0);
    transfer(latest.image, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_GENERAL, device.family, device.foreignFamily);
    vkEndCommandBuffer(o.cmd);

    const VkPipelineStageFlags waitStage = VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
    VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
    submit.waitSemaphoreCount = wait != VK_NULL_HANDLE ? 1 : 0;
    submit.pWaitSemaphores = &wait;
    submit.pWaitDstStageMask = &waitStage;
    submit.commandBufferCount = 1;
    submit.pCommandBuffers = &o.cmd;
    submit.signalSemaphoreCount = gpuSync ? 1 : 0;
    submit.pSignalSemaphores = &o.done;
    if (vkQueueSubmit(device.queue, 1, &submit, o.fence) != VK_SUCCESS) { fail("the GPU refused the work"); return false; }

    o.submitted = false;
    o.timed = false;
    if (lastDoneFd >= 0) { close(lastDoneFd); lastDoneFd = -1; }
    if (gpuSync) {
        VkSemaphoreGetFdInfoKHR info{VK_STRUCTURE_TYPE_SEMAPHORE_GET_FD_INFO_KHR};
        info.semaphore = o.done;
        info.handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT;
        int fd = -1;
        if (device.getSemaphoreFd(device.device, &info, &fd) == VK_SUCCESS) lastDoneFd = fd;
        else vkWaitForFences(device.device, 1, &o.fence, VK_TRUE, 200ull * 1000 * 1000);
    } else {
        vkWaitForFences(device.device, 1, &o.fence, VK_TRUE, 200ull * 1000 * 1000);
    }
    return true;
}

bool FrameGen::prime() {
    if (broken || activeEngine == 0 || !haveNewest) return true;
    VkSemaphore wait = VK_NULL_HANDLE;
    waitGlFence(wait);
    if (activeEngine == 1 && lsfgEngine) lsfgEngine->plan(0, ++extSourceSeq);
    else if (activeEngine == 2 && wfgEngine) wfgEngine->plan(0, ++extSourceSeq);
    return recordExtPrime(wait);
}

bool FrameGen::generateExt(int wantedCount, float presentedFps, int &outCount) {
    outCount = 0;
    if (broken || !havePair || activeEngine == 0) return false;
    VkSemaphore wait = VK_NULL_HANDLE;
    waitGlFence(wait);

    wantedCount = std::clamp(wantedCount, 0, 3);
    uint32_t actualU = 0;
    if (activeEngine == 1 && lsfgEngine) {
        lsfgEngine->setPresentedRate(presentedFps);
        actualU = lsfgEngine->plan((uint32_t) wantedCount, ++extSourceSeq);
    } else if (activeEngine == 2 && wfgEngine) {
        actualU = wfgEngine->plan((uint32_t) wantedCount, ++extSourceSeq);
    } else if (activeEngine == 3 && winfgEngine) {
        actualU = winfgEngine->plan((uint32_t) wantedCount);
    }
    const int count = std::min((int) actualU, wantedCount);
    if (count <= 0) {
        lastMs = 0;
        return recordExtPrime(wait);
    }

    auto transfer = [&](VkCommandBuffer cmd, VkImage image, VkImageLayout from, VkImageLayout to, uint32_t srcFamily, uint32_t dstFamily) {
        VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
        b.srcAccessMask = VK_ACCESS_MEMORY_WRITE_BIT;
        b.dstAccessMask = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT;
        b.oldLayout = from;
        b.newLayout = to;
        b.srcQueueFamilyIndex = srcFamily;
        b.dstQueueFamilyIndex = dstFamily;
        b.image = image;
        b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, 0, nullptr, 0, nullptr, 1, &b);
    };

    Shared &latest = slots[newest];
    for (int k = 0; k < count; k++) {
        Output &o = outputs[k];
        if (o.syncFd >= 0) { close(o.syncFd); o.syncFd = -1; }
        if (vkWaitForFences(device.device, 1, &o.fence, VK_TRUE, 200ull * 1000 * 1000) != VK_SUCCESS) {
            fail("the GPU did not finish a generated frame");
            return false;
        }
        if (o.timed && timestamps != VK_NULL_HANDLE) {
            uint64_t stamps[2] = {};
            if (vkGetQueryPoolResults(device.device, timestamps, (uint32_t) k * 2, 2, sizeof stamps, stamps, sizeof(uint64_t), VK_QUERY_RESULT_64_BIT) == VK_SUCCESS)
                o.ms = (float) ((double) (stamps[1] - stamps[0]) * device.timestampPeriod / 1e6);
        }
        vkResetFences(device.device, 1, &o.fence);
        vkResetCommandBuffer(o.cmd, 0);
        VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        vkBeginCommandBuffer(o.cmd, &begin);
        if (timestamps != VK_NULL_HANDLE) {
            vkCmdResetQueryPool(o.cmd, timestamps, (uint32_t) k * 2, 2);
            vkCmdWriteTimestamp(o.cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, timestamps, (uint32_t) k * 2);
            o.timed = true;
        }

        if (k == 0) {
            transfer(o.cmd, latest.image, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_GENERAL, device.foreignFamily, device.family);
            if (activeEngine == 1 && lsfgEngine) lsfgEngine->process(o.cmd, latest.image, (uint32_t) width, (uint32_t) height, (uint32_t) count);
            else if (activeEngine == 2 && wfgEngine) wfgEngine->process(o.cmd, latest.image, (uint32_t) width, (uint32_t) height, (uint32_t) count);
            else if (activeEngine == 3 && winfgEngine) winfgEngine->process(o.cmd, latest.image, (uint32_t) width, (uint32_t) height, (uint32_t) count);
        } else {
            VkMemoryBarrier mb{VK_STRUCTURE_TYPE_MEMORY_BARRIER};
            mb.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT;
            mb.dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT;
            vkCmdPipelineBarrier(o.cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                                 VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                                 0, 1, &mb, 0, nullptr, 0, nullptr);
        }

        transfer(o.cmd, o.shared.image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL, device.foreignFamily, device.family);
        if (activeEngine == 1 && lsfgEngine) {
            lsfgEngine->generateInto(o.cmd, (uint32_t) k, (uint32_t) k, o.shared.image, o.shared.view, (uint32_t) width, (uint32_t) height);
        } else if (activeEngine == 2 && wfgEngine) {
            wfgEngine->generateInto(o.cmd, (uint32_t) k, (uint32_t) k, o.shared.image, o.shared.view, (uint32_t) width, (uint32_t) height);
        } else if (activeEngine == 3 && winfgEngine) {
            winfgEngine->generateInto(o.cmd, (uint32_t) k, (uint32_t) count, o.shared.image, o.shared.view, (uint32_t) width, (uint32_t) height);
        }
        transfer(o.cmd, o.shared.image, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_GENERAL, device.family, device.foreignFamily);
        if (k + 1 == count) {
            transfer(o.cmd, latest.image, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_GENERAL, device.family, device.foreignFamily);
        }
        if (timestamps != VK_NULL_HANDLE) vkCmdWriteTimestamp(o.cmd, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, timestamps, (uint32_t) k * 2 + 1);
        vkEndCommandBuffer(o.cmd);

        VkSemaphore waitSem = k == 0 ? wait : chainDone[k - 1];
        VkPipelineStageFlags waitStage = k == 0 ? VK_PIPELINE_STAGE_ALL_COMMANDS_BIT
                                                : (VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT);
        VkSemaphore sigSems[2] = {};
        uint32_t sigCount = 0;
        if (gpuSync) sigSems[sigCount++] = o.done;
        if (k + 1 < count) sigSems[sigCount++] = chainDone[k];

        VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        submit.waitSemaphoreCount = waitSem != VK_NULL_HANDLE ? 1 : 0;
        submit.pWaitSemaphores = &waitSem;
        submit.pWaitDstStageMask = &waitStage;
        submit.commandBufferCount = 1;
        submit.pCommandBuffers = &o.cmd;
        submit.signalSemaphoreCount = sigCount;
        submit.pSignalSemaphores = sigSems;
        if (vkQueueSubmit(device.queue, 1, &submit, o.fence) != VK_SUCCESS) {
            fail("the GPU refused the work");
            return false;
        }
        o.submitted = true;
        o.cpuWait = !gpuSync;
        if (gpuSync) {
            VkSemaphoreGetFdInfoKHR info{VK_STRUCTURE_TYPE_SEMAPHORE_GET_FD_INFO_KHR};
            info.semaphore = o.done;
            info.handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT;
            int fd = -1;
            if (device.getSemaphoreFd(device.device, &info, &fd) == VK_SUCCESS) o.syncFd = fd;
            else o.cpuWait = true;
        }
    }

    if (lastDoneFd >= 0) close(lastDoneFd);
    lastDoneFd = outputs[count - 1].syncFd >= 0 ? dup(outputs[count - 1].syncFd) : -1;
    outCount = count;
    float sum = 0;
    int n = 0;
    for (int k = 0; k < count; k++)
        if (outputs[k].ms > 0) { sum += outputs[k].ms; n++; }
    lastMs = n ? sum / (float) n : 0;
    return true;
}

bool FrameGen::generate(const float *phases, int count) {
    if (broken || !havePair) return false;
    count = std::min(count, (int) kOutputs);
    VkSemaphore wait = VK_NULL_HANDLE;
    waitGlFence(wait);
    for (int k = 0; k < count; k++) {
        if (outputs[k].syncFd >= 0) { close(outputs[k].syncFd); outputs[k].syncFd = -1; }
        if (!recordPhase(k, phases[k], k == 0 ? wait : VK_NULL_HANDLE)) return false;
    }
    if (lastDoneFd >= 0) close(lastDoneFd);
    lastDoneFd = count > 0 && outputs[count - 1].syncFd >= 0 ? dup(outputs[count - 1].syncFd) : -1;
    float sum = 0;
    int n = 0;
    for (const Output &o : outputs)
        if (o.ms > 0) { sum += o.ms; n++; }
    lastMs = n ? sum / (float) n : 0;
    return true;
}

GLuint FrameGen::takeOutput(int k) {
    Output &o = outputs[k];
    if (!o.submitted) return 0;
    if (o.syncFd >= 0) {
        int fd = o.syncFd;
        o.syncFd = -1;
        waitOn(fd);
    } else if (o.cpuWait) {
        vkWaitForFences(device.device, 1, &o.fence, VK_TRUE, 200ull * 1000 * 1000);
    }
    return o.shared.texture;
}

void FrameGen::dropOutputs(int from) {
    for (int k = from; k < kOutputs; k++) {
        if (outputs[k].syncFd >= 0) { close(outputs[k].syncFd); outputs[k].syncFd = -1; }
    }
}

void FrameGen::destroy() {
    if (device.device != VK_NULL_HANDLE) vkDeviceWaitIdle(device.device);
    saveCache();
    resetEngines();
    destroySized();
    if (device.device != VK_NULL_HANDLE) {
        for (int k = 0; k < kOutputs; k++) {
            Output &o = outputs[k];
            if (o.fence) vkDestroyFence(device.device, o.fence, nullptr);
            if (o.done) vkDestroySemaphore(device.device, o.done, nullptr);
            if (chainDone[k]) vkDestroySemaphore(device.device, chainDone[k], nullptr);
            o.fence = VK_NULL_HANDLE;
            o.done = VK_NULL_HANDLE;
            chainDone[k] = VK_NULL_HANDLE;
            o.cmd = VK_NULL_HANDLE;
        }
        if (glDone) vkDestroySemaphore(device.device, glDone, nullptr);
        if (timestamps) vkDestroyQueryPool(device.device, timestamps, nullptr);
        if (pool) vkDestroyCommandPool(device.device, pool, nullptr);
        if (pipelineCache) vkDestroyPipelineCache(device.device, pipelineCache, nullptr);
    }
    pipelineCache = VK_NULL_HANDLE;
    glDone = VK_NULL_HANDLE;
    timestamps = VK_NULL_HANDLE;
    pool = VK_NULL_HANDLE;
    device.close();
    vulkanReady = false;
    vulkanBroken = false;
    engineQuality = false;
    activeEngine = -1;
    activeLsfgCachePath.clear();
    extSourceSeq = 0;
    broken = false;
    reason.clear();
}
