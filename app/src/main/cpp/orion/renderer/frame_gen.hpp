#pragma once

#ifndef EGL_EGLEXT_PROTOTYPES
#define EGL_EGLEXT_PROTOTYPES
#endif
#ifndef GL_GLEXT_PROTOTYPES
#define GL_GLEXT_PROTOTYPES
#endif

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <GLES2/gl2ext.h>
#include <android/hardware_buffer.h>
#include <memory>
#include <string>

#include "../framegen_device.hpp"

namespace lsfg { class Engine; }
namespace wfg { class Engine; }
namespace winfg { class Engine; }

// Frame generation for the EGL renderer. Supports Orion FG (ZeroFG), LSFG Native, WFG, and Win-FG Native.
// Render thread only (its GL context current).
class FrameGen {
    public:
        static constexpr int kSlots = 3;      // the newest real frame, the one before it, and the one being drawn
        static constexpr int kOutputs = 4;    // the most generated frames of one pair (x4 with a phase carried over)

        struct EngineConfig {
            int engine = 0;          // 0 = Orion FG (ZeroFG), 1 = LSFG Native, 2 = WFG, 3 = Win-FG Native
            bool quality = false;    // Orion FG engine choice
            int tier = 0;            // Orion FG cost guard tier
            bool tierFixed = false;
            int multiplier = 2;      // LSFG / WFG / Win-FG: 2..4
            float refreshHz = 60.0f;
            float flowScale = 0.6f;  // LSFG / Win-FG: 0.25..1.0
            bool wfgFast = false;    // WFG: false = Balance (252px), true = Fast (180px)
            int winfgModel = 4;      // Win-FG: 3 or 4
            int winfgPreset = 1;     // Win-FG: 0 Quality, 1 Balanced, 2 Performance
            std::string lsfgCachePath;
        };

        FrameGen();
        ~FrameGen();

        // Gets everything ready for a scene of this size (the first call opens Vulkan). False when this phone cannot do it: why() says.
        bool prepare(EGLDisplay display, int width, int height, const EngineConfig &config);
        bool prepare(EGLDisplay display, int width, int height, bool quality, int tier = 0, bool tierFixed = false);
        bool usable() const { return !broken; }
        bool canRetry(const EngineConfig &config) const;
        void clearEngineFailure();
        int currentEngine() const { return activeEngine; }
        const std::string &why() const { return reason; }

        // The framebuffer the next real frame's scene is drawn into (GL waits first for any Vulkan work still reading its buffer).
        GLuint beginScene();
        // The scene was drawn: it is the newest real frame. True when there is a pair (a real frame before it, no cut between).
        bool commitScene();
        // The newest real frame as a texture, and the last one that was generated into.
        GLuint realTexture() const { return slots[newest].texture; }
        // A cut, a pause or a size change: nothing is generated from across it.
        void cut();
        bool hasPair() const { return havePair; }

        // Seeds external engines' internal history rings on ungenerated frames (no-op for Orion FG).
        bool prime();
        // Submits the generation of `count` frames of the pair (previous real, newest real) at these phases (0..1, ascending).
        bool generate(const float *phases, int count);
        // Runs an external integer-multiplier engine (`LSFG`/`WFG`/`Win-FG`). `outCount` may be 0 during warmup/priming.
        bool generateExt(int wantedCount, float presentedFps, int &outCount);
        // GL waits on the GPU for generated frame k, then its texture is good to draw. Each is shown at most once.
        GLuint takeOutput(int k);
        // The generated frames not shown (a newer real frame overtook them): their fences are let go.
        void dropOutputs(int from);

        // GPU time of the last pair's generation, the average of its frames (ms), and the engine in use
        float generateMs() const { return lastMs; }
        // GPU time of generated frame k the last time it was made (0 until it has been; the first of a pair includes the flow)
        float outputMs(int k) const { return outputs[k].ms; }
        int tier() const { return engineTier; }
        const char *engineName() const {
            switch (activeEngine) {
                case 1: return "LSFG Native";
                case 2: return "WFG";
                case 3: return "Win-FG Native";
                default: return engineQuality ? "Quality" : "Balanced";
            }
        }
        const char *backendName() const;
        const char *deviceName() const { return device.name; }
        void destroy();

    private:
        struct Shared {
            AHardwareBuffer *buffer = nullptr;
            VkImage image = VK_NULL_HANDLE;
            VkDeviceMemory memory = VK_NULL_HANDLE;
            VkImageView view = VK_NULL_HANDLE;
            VkImageUsageFlags usage = 0;
            EGLImageKHR eglImage = EGL_NO_IMAGE_KHR;
            GLuint texture = 0;
            GLuint framebuffer = 0;
            uint64_t sequence = 0;
        };
        struct Output {
            Shared shared;
            VkCommandBuffer cmd = VK_NULL_HANDLE;
            VkFence fence = VK_NULL_HANDLE;
            VkSemaphore done = VK_NULL_HANDLE;
            int syncFd = -1;               // the fence GL waits on, until it takes it
            bool submitted = false;
            bool cpuWait = false;          // no fence to hand GL: the CPU waits for the work instead
            bool timed = false;
            float ms = 0;
        };

        orion::FgDevice device;
        EGLDisplay display = EGL_NO_DISPLAY;
        bool broken = false;
        bool vulkanBroken = false;
        bool vulkanReady = false;
        std::string reason;
        VkPipelineCache pipelineCache = VK_NULL_HANDLE;
        std::string cachePath;
        int prepared = 0;                  // prepare() calls, to write the cache once the phase pipelines exist
        size_t cacheBytes = 0;             // what the cache held when last read or written
        int width = 0, height = 0;
        int activeEngine = -1;             // 0..3 once created
        std::string activeLsfgCachePath;
        uint64_t extSourceSeq = 0;
        bool quality = false, engineQuality = false, tierChosen = false;
        int wantTier = 0, engineTier = 0;       // the engine's cost tier (fg_pacing.hpp CostGuard::tier): 0 the full engine
        bool gpuSync = false;              // sync files both ways; otherwise the CPU waits
        bool directOutput = false;         // the engine writes the output buffer itself (storage on a shared buffer)

        Shared slots[kSlots];
        Output outputs[kOutputs];
        int newest = 0, previous = 0, drawing = 0;
        bool havePair = false, haveNewest = false, cutPending = true;
        uint64_t sequence = 0;
        int lastDoneFd = -1;               // the last generation's fence, for the GL scene draw that follows

        VkCommandPool pool = VK_NULL_HANDLE;
        VkSemaphore glDone = VK_NULL_HANDLE;
        VkSemaphore chainDone[kOutputs] = {};
        VkQueryPool timestamps = VK_NULL_HANDLE;
        float lastMs = 0;
        std::unique_ptr<zerofg::Interpolator> engine;
        std::unique_ptr<lsfg::Engine> lsfgEngine;
        std::unique_ptr<wfg::Engine> wfgEngine;
        std::unique_ptr<winfg::Engine> winfgEngine;

        bool openVulkan();
        bool createEngine();
        bool createExtEngine(const EngineConfig &cfg);
        void resetEngines();
        void configureExtEngine(const EngineConfig &cfg, int w, int h);
        VkFormat currentVkFormat() const;
        uint32_t currentAhbFormat() const;
        void waitGlFence(VkSemaphore &outWait);
        bool recordExtPrime(VkSemaphore wait);
        void openCache();                  // the pipeline cache, from the app's cache folder
        void saveCache();                  // written back when the engine made pipelines the file did not have
        void resetPairs();                 // no pair in flight: the next real frame starts one
        bool resize(int w, int h);
        bool createShared(Shared &shared, bool output);
        void destroyShared(Shared &shared);
        void destroySized();
        bool recordPhase(int k, float phase, VkSemaphore wait);
        int nativeFence();
        void waitOn(int fd);
        void fail(const char *why);
};
