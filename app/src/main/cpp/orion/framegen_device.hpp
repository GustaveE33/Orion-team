// The Vulkan device frame generation runs on: opened the same way for the live renderer and for the self-test, so the test
// proves the configuration the game uses. Vulkan 1.1 is the floor (the stock Adreno driver of a Snapdragon 888 is 1.1.128);
// everything newer is used when the driver has it and left out when it has not.
#pragma once

#ifndef VK_USE_PLATFORM_ANDROID_KHR
#define VK_USE_PLATFORM_ANDROID_KHR
#endif

#include <vulkan/vulkan.h>
#include <vulkan/vulkan_android.h>
#include <zerofg/zerofg.h>
#include <string>

#include "fg_vk_table.hpp"
#include "lsfg/lsfg_probe.h"

namespace orion {

struct FgDevice {
    struct Options {
        bool external = false;                                   // shared hardware buffers and sync files (the renderer needs them, the self-test does not)
        bool sync2 = true;                                       // use synchronization2 where the driver has it
        zerofg::Backend backend = zerofg::Backend::kAuto;        // kAuto: the engine's fast paths where the device has what they need
        bool half = true;                                        // the engine's half-precision shader forms where the GPU suits them (a Mali) and has shaderFloat16
    };

    VkInstance instance = VK_NULL_HANDLE;
    VkPhysicalDevice physical = VK_NULL_HANDLE;
    VkDevice device = VK_NULL_HANDLE;
    VkQueue queue = VK_NULL_HANDLE;
    uint32_t family = 0;
    uint32_t foreignFamily = VK_QUEUE_FAMILY_EXTERNAL;
    uint32_t apiVersion = VK_API_VERSION_1_0;                    // what the device and instance both offer
    bool highPriority = false;
    bool external = false;                                       // the shared buffer extensions are on
    bool syncFiles = false;                                      // GPU-side fences shared with GL (sync fds) are on
    bool sync2 = false;
    bool half = false;                                           // shaderFloat16 is on: the engine runs its half-precision forms
    float timestampPeriod = 1.0f;
    uint32_t vendorId = 0;
    char name[VK_MAX_PHYSICAL_DEVICE_NAME_SIZE] = {};
    VkPhysicalDeviceMemoryProperties memory{};
    zerofg::Capabilities capabilities;
    zerofg::Backend backend = zerofg::Backend::kCompat;
    VkTable vk{};
    lsfg::Caps lsfgCaps{};

    PFN_vkGetAndroidHardwareBufferPropertiesANDROID getBufferProperties = nullptr;
    PFN_vkGetPhysicalDeviceImageFormatProperties2 getImageFormatProperties2 = nullptr;
    PFN_vkImportSemaphoreFdKHR importSemaphoreFd = nullptr;
    PFN_vkGetSemaphoreFdKHR getSemaphoreFd = nullptr;

    // False with a plain reason when this device cannot run frame generation.
    bool open(const Options &options, std::string &why);
    void close();
    ~FgDevice() { close(); }
};

}  // namespace orion
