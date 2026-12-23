#include "framegen_device.hpp"

#include <algorithm>
#include <cstring>
#include <vector>

namespace orion {

namespace {

bool has(const std::vector<VkExtensionProperties> &list, const char *name) {
    for (const auto &e : list)
        if (!strcmp(e.extensionName, name)) return true;
    return false;
}

}  // namespace

bool FgDevice::open(const Options &options, std::string &why) {
    close();

    // the loader of the minimum API level has no 1.1 entry points exported: everything past 1.0 comes through the instance
    uint32_t loader = VK_API_VERSION_1_0;
    auto enumerateVersion = (PFN_vkEnumerateInstanceVersion) vkGetInstanceProcAddr(VK_NULL_HANDLE, "vkEnumerateInstanceVersion");
    if (enumerateVersion) enumerateVersion(&loader);
    if (VK_VERSION_MINOR(loader) < 1) { why = "the phone's Vulkan loader is older than 1.1"; return false; }

    VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
    app.pApplicationName = "Orion frame generation";
    app.apiVersion = VK_VERSION_MINOR(loader) >= 3 ? VK_API_VERSION_1_3 : loader;
    VkInstanceCreateInfo instanceInfo{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
    instanceInfo.pApplicationInfo = &app;
    if (vkCreateInstance(&instanceInfo, nullptr, &instance) != VK_SUCCESS) { why = "no Vulkan instance"; close(); return false; }

    auto getFeatures2 = (PFN_vkGetPhysicalDeviceFeatures2) vkGetInstanceProcAddr(instance, "vkGetPhysicalDeviceFeatures2");
    auto getProperties2 = (PFN_vkGetPhysicalDeviceProperties2) vkGetInstanceProcAddr(instance, "vkGetPhysicalDeviceProperties2");
    auto getSemaphoreProperties = (PFN_vkGetPhysicalDeviceExternalSemaphoreProperties) vkGetInstanceProcAddr(instance, "vkGetPhysicalDeviceExternalSemaphoreProperties");
    getImageFormatProperties2 = (PFN_vkGetPhysicalDeviceImageFormatProperties2) vkGetInstanceProcAddr(instance, "vkGetPhysicalDeviceImageFormatProperties2");
    if (!getFeatures2 || !getProperties2 || !getImageFormatProperties2) { why = "the Vulkan 1.1 entry points are missing"; close(); return false; }

    uint32_t count = 1;
    if (vkEnumeratePhysicalDevices(instance, &count, &physical) < 0 || count == 0) { why = "no GPU"; close(); return false; }
    VkPhysicalDeviceProperties props;
    vkGetPhysicalDeviceProperties(physical, &props);
    if (VK_VERSION_MINOR(props.apiVersion) < 1) { why = "the GPU driver is older than Vulkan 1.1"; close(); return false; }
    apiVersion = std::min(app.apiVersion, props.apiVersion);
    timestampPeriod = props.limits.timestampPeriod;
    vendorId = props.vendorID;
    snprintf(name, sizeof name, "%s", props.deviceName);
    vkGetPhysicalDeviceMemoryProperties(physical, &memory);
    populateVkTableInstance(vk, instance);

    // a family that computes; one that does not also draw, if the GPU has one, can run beside the game's own work
    uint32_t families = 0;
    vkGetPhysicalDeviceQueueFamilyProperties(physical, &families, nullptr);
    std::vector<VkQueueFamilyProperties> familyList(families);
    vkGetPhysicalDeviceQueueFamilyProperties(physical, &families, familyList.data());
    uint32_t chosen = UINT32_MAX;
    for (uint32_t i = 0; i < families; i++)
        if ((familyList[i].queueFlags & VK_QUEUE_COMPUTE_BIT) && !(familyList[i].queueFlags & VK_QUEUE_GRAPHICS_BIT)) { chosen = i; break; }
    for (uint32_t i = 0; i < families && chosen == UINT32_MAX; i++)
        if (familyList[i].queueFlags & VK_QUEUE_COMPUTE_BIT) chosen = i;
    if (chosen == UINT32_MAX) { why = "the GPU has no compute queue"; close(); return false; }
    family = chosen;

    uint32_t extensionCount = 0;
    vkEnumerateDeviceExtensionProperties(physical, nullptr, &extensionCount, nullptr);
    std::vector<VkExtensionProperties> extensions(extensionCount);
    vkEnumerateDeviceExtensionProperties(physical, nullptr, &extensionCount, extensions.data());

    lsfgCaps = lsfg::Caps{};
    lsfgCaps.features = lsfg::queryFeatures(vk, physical, extensions, true);

    std::vector<const char *> enabled;
    if (options.external) {
        if (!has(extensions, VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME)) { why = "the GPU driver cannot share frames with OpenGL (no hardware buffer import)"; close(); return false; }
        enabled.push_back(VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME);
        if (has(extensions, VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME)) {
            enabled.push_back(VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME);
            foreignFamily = VK_QUEUE_FAMILY_FOREIGN_EXT;
        }
        external = true;
        // fences GL and Vulkan hand to each other on the GPU, so neither side waits on the CPU
        if (has(extensions, VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME) && getSemaphoreProperties) {
            VkPhysicalDeviceExternalSemaphoreInfo query{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_SEMAPHORE_INFO};
            query.handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT;
            VkExternalSemaphoreProperties answer{VK_STRUCTURE_TYPE_EXTERNAL_SEMAPHORE_PROPERTIES};
            getSemaphoreProperties(physical, &query, &answer);
            const VkExternalSemaphoreFeatureFlags both = VK_EXTERNAL_SEMAPHORE_FEATURE_EXPORTABLE_BIT | VK_EXTERNAL_SEMAPHORE_FEATURE_IMPORTABLE_BIT;
            if ((answer.externalSemaphoreFeatures & both) == both) {
                enabled.push_back(VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME);
                syncFiles = true;
            }
        }
    }
    // the generated frame must be on time: ahead of the game's work in the GPU's queue, where the driver lets it
    bool priority = has(extensions, VK_KHR_GLOBAL_PRIORITY_EXTENSION_NAME);
    if (priority) enabled.push_back(VK_KHR_GLOBAL_PRIORITY_EXTENSION_NAME);

    const bool sync2Core = VK_VERSION_MINOR(apiVersion) >= 3;
    const bool sync2Extension = !sync2Core && has(extensions, VK_KHR_SYNCHRONIZATION_2_EXTENSION_NAME);
    VkPhysicalDeviceSynchronization2Features sync2Features{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SYNCHRONIZATION_2_FEATURES};
    VkPhysicalDeviceFeatures2 features{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2};
    if (sync2Core || sync2Extension) features.pNext = &sync2Features;
    getFeatures2(physical, &features);
    if (!features.features.shaderStorageImageExtendedFormats) { why = "the GPU has no extended storage image formats"; close(); return false; }
    sync2 = options.sync2 && (sync2Core || sync2Extension) && sync2Features.synchronization2;
    if (sync2 && !sync2Core) enabled.push_back(VK_KHR_SYNCHRONIZATION_2_EXTENSION_NAME);

    // Half-precision shader maths for the engine's half forms. On a Mali they keep the final pass within 32 work registers (full occupancy:
    // malioc, Mali-G615 64 -> 32), so that is where they are used; elsewhere the float forms stay, which have the phone-tested record.
    half = false;
    VkPhysicalDeviceShaderFloat16Int8Features half16{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SHADER_FLOAT16_INT8_FEATURES};
    if (options.half && vendorId == 0x13B5 && (has(extensions, VK_KHR_SHADER_FLOAT16_INT8_EXTENSION_NAME) || apiVersion >= VK_API_VERSION_1_2)) {
        VkPhysicalDeviceFeatures2 query{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2};
        query.pNext = &half16;
        getFeatures2(physical, &query);
        half = half16.shaderFloat16 == VK_TRUE;
        if (half && apiVersion < VK_API_VERSION_1_2) enabled.push_back(VK_KHR_SHADER_FLOAT16_INT8_EXTENSION_NAME);
    }
    auto createDevice = [&](bool withLsfg, bool &usedPriority) -> VkResult {
        std::vector<const char *> extList = enabled;
        if (!usedPriority) {
            extList.erase(std::remove(extList.begin(), extList.end(), VK_KHR_GLOBAL_PRIORITY_EXTENSION_NAME), extList.end());
        }
        if (withLsfg) {
            for (const char *ext : lsfg::extensionNames(lsfgCaps.features)) {
                bool dup = false;
                for (const char *existing : extList) {
                    if (!strcmp(existing, ext)) { dup = true; break; }
                }
                if (!dup) extList.push_back(ext);
            }
        }

        VkPhysicalDeviceShaderFloat16Int8Features halfEnable{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SHADER_FLOAT16_INT8_FEATURES};
        halfEnable.shaderFloat16 = VK_TRUE;
        VkPhysicalDeviceSynchronization2Features sync2Enable{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SYNCHRONIZATION_2_FEATURES};
        sync2Enable.synchronization2 = VK_TRUE;
        VkPhysicalDeviceVulkan12Features v12Enable{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES};
        v12Enable.vulkanMemoryModel = VK_TRUE;
        v12Enable.vulkanMemoryModelDeviceScope = lsfgCaps.features.vulkanMemoryModelDeviceScope ? VK_TRUE : VK_FALSE;
        VkPhysicalDeviceVulkanMemoryModelFeaturesKHR mmEnable{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_MEMORY_MODEL_FEATURES_KHR};
        mmEnable.vulkanMemoryModel = VK_TRUE;
        mmEnable.vulkanMemoryModelDeviceScope = lsfgCaps.features.vulkanMemoryModelDeviceScope ? VK_TRUE : VK_FALSE;

        VkPhysicalDeviceFeatures2 enable{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2};
        enable.features.shaderStorageImageExtendedFormats = VK_TRUE;
        if (withLsfg) enable.features.shaderStorageImageWriteWithoutFormat = VK_TRUE;

        void *chain = nullptr;
        if (sync2) { sync2Enable.pNext = chain; chain = &sync2Enable; }
        if (half) { halfEnable.pNext = chain; chain = &halfEnable; }
        if (withLsfg) {
            if (lsfgCaps.features.deviceApiVersion >= VK_API_VERSION_1_2) {
                v12Enable.pNext = chain;
                chain = &v12Enable;
            } else {
                mmEnable.pNext = chain;
                chain = &mmEnable;
            }
        }
        enable.pNext = chain;

        float queuePriority = 1.0f;
        VkDeviceQueueGlobalPriorityCreateInfoKHR global{VK_STRUCTURE_TYPE_DEVICE_QUEUE_GLOBAL_PRIORITY_CREATE_INFO_KHR};
        global.globalPriority = VK_QUEUE_GLOBAL_PRIORITY_HIGH_KHR;
        VkDeviceQueueCreateInfo queueInfo{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
        queueInfo.pNext = usedPriority ? &global : nullptr;
        queueInfo.queueFamilyIndex = family;
        queueInfo.queueCount = 1;
        queueInfo.pQueuePriorities = &queuePriority;
        VkDeviceCreateInfo deviceInfo{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
        deviceInfo.pNext = &enable;
        deviceInfo.queueCreateInfoCount = 1;
        deviceInfo.pQueueCreateInfos = &queueInfo;
        deviceInfo.enabledExtensionCount = (uint32_t) extList.size();
        deviceInfo.ppEnabledExtensionNames = extList.data();
        VkResult r = vkCreateDevice(physical, &deviceInfo, nullptr, &device);
        if (r == VK_ERROR_NOT_PERMITTED_KHR && usedPriority) {
            usedPriority = false;
            queueInfo.pNext = nullptr;
            extList.erase(std::remove(extList.begin(), extList.end(), VK_KHR_GLOBAL_PRIORITY_EXTENSION_NAME), extList.end());
            deviceInfo.enabledExtensionCount = (uint32_t) extList.size();
            deviceInfo.ppEnabledExtensionNames = extList.data();
            r = vkCreateDevice(physical, &deviceInfo, nullptr, &device);
        }
        return r;
    };

    const bool wantLsfg = options.external && lsfgCaps.features.deviceGatesPass();
    bool lsfgEnabled = false;
    VkResult result = VK_ERROR_INITIALIZATION_FAILED;
    if (wantLsfg) {
        bool lsfgPriority = priority;
        result = createDevice(true, lsfgPriority);
        if (result == VK_SUCCESS) {
            lsfgEnabled = true;
            priority = lsfgPriority;
        }
    }
    if (result != VK_SUCCESS) {
        result = createDevice(false, priority);
    }
    if (result != VK_SUCCESS) { why = "the GPU driver refused to make a device"; close(); return false; }
    highPriority = priority;
    vkGetDeviceQueue(device, family, 0, &queue);
    populateVkTableDevice(vk, instance, device);
    lsfgCaps.featuresEnabled = lsfgEnabled;
    lsfgCaps.probedFormat = VK_FORMAT_R8G8B8A8_UNORM;
    lsfgCaps.storageOnSwapchainFormat = lsfg::probeStorageFormat(vk, physical, VK_FORMAT_R8G8B8A8_UNORM);
    lsfgCaps.linearBlitOnSwapchainFormat = lsfg::probeLinearBlit(vk, physical, VK_FORMAT_R8G8B8A8_UNORM);
    lsfg::explain(lsfgCaps);
    if (external) {
        getBufferProperties = (PFN_vkGetAndroidHardwareBufferPropertiesANDROID) vkGetDeviceProcAddr(device, "vkGetAndroidHardwareBufferPropertiesANDROID");
        if (!getBufferProperties) { why = "no hardware buffer properties entry point"; close(); return false; }
    }
    if (syncFiles) {
        importSemaphoreFd = (PFN_vkImportSemaphoreFdKHR) vkGetDeviceProcAddr(device, "vkImportSemaphoreFdKHR");
        getSemaphoreFd = (PFN_vkGetSemaphoreFdKHR) vkGetDeviceProcAddr(device, "vkGetSemaphoreFdKHR");
        if (!importSemaphoreFd || !getSemaphoreFd) syncFiles = false;
    }

    // what the engine is told about the device: it chooses its own forms from these
    VkPhysicalDeviceSubgroupProperties subgroup{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SUBGROUP_PROPERTIES};
    VkPhysicalDeviceProperties2 properties2{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2};
    properties2.pNext = &subgroup;
    getProperties2(physical, &properties2);
    capabilities = zerofg::Capabilities{};
    capabilities.effective_api_version = apiVersion;
    capabilities.synchronization2_enabled = sync2;
    capabilities.shader_float16_enabled = half;
    capabilities.shader_storage_image_extended_formats_enabled = true;
    capabilities.subgroup_size = subgroup.subgroupSize;
    capabilities.subgroup_min_size = subgroup.subgroupSize;
    capabilities.subgroup_max_size = subgroup.subgroupSize;
    capabilities.subgroup_supported_operations = subgroup.supportedOperations;
    capabilities.subgroup_supported_stages = subgroup.supportedStages;
    backend = options.backend == zerofg::Backend::kAuto ? zerofg::Backend::kModern : options.backend;
    return true;
}

void FgDevice::close() {
    if (device != VK_NULL_HANDLE) {
        vkDeviceWaitIdle(device);
        vkDestroyDevice(device, nullptr);
    }
    if (instance != VK_NULL_HANDLE) vkDestroyInstance(instance, nullptr);
    device = VK_NULL_HANDLE;
    instance = VK_NULL_HANDLE;
    physical = VK_NULL_HANDLE;
    queue = VK_NULL_HANDLE;
    external = syncFiles = sync2 = half = highPriority = false;
    foreignFamily = VK_QUEUE_FAMILY_EXTERNAL;
    getBufferProperties = nullptr;
    importSemaphoreFd = nullptr;
    getSemaphoreFd = nullptr;
    vk = VkTable{};
    lsfgCaps = lsfg::Caps{};
}

}  // namespace orion
