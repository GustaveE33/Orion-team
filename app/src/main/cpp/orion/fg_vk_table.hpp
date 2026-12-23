#pragma once

#include <vulkan/vulkan.h>

// Dispatch table used by the ported WFG, Win-FG Native, and LSFG Native engines.
// Populated from the live VkInstance and VkDevice (including adrenotools-loaded
// drivers) via vkGetInstanceProcAddr / vkGetDeviceProcAddr.
struct VkTable {
    PFN_vkGetDeviceProcAddr                 GetDeviceProcAddr                 = nullptr;
    PFN_vkGetPhysicalDeviceProperties       GetPhysicalDeviceProperties       = nullptr;
    PFN_vkGetPhysicalDeviceFeatures2        GetPhysicalDeviceFeatures2        = nullptr;
    PFN_vkGetPhysicalDeviceMemoryProperties GetPhysicalDeviceMemoryProperties = nullptr;
    PFN_vkGetPhysicalDeviceFormatProperties GetPhysicalDeviceFormatProperties = nullptr;

    PFN_vkDeviceWaitIdle                    DeviceWaitIdle                    = nullptr;
    PFN_vkAllocateDescriptorSets            AllocateDescriptorSets            = nullptr;
    PFN_vkAllocateMemory                    AllocateMemory                    = nullptr;
    PFN_vkBindBufferMemory                  BindBufferMemory                  = nullptr;
    PFN_vkBindImageMemory                   BindImageMemory                   = nullptr;
    PFN_vkCmdBindDescriptorSets             CmdBindDescriptorSets             = nullptr;
    PFN_vkCmdBindPipeline                   CmdBindPipeline                   = nullptr;
    PFN_vkCmdBlitImage                      CmdBlitImage                      = nullptr;
    PFN_vkCmdClearColorImage                CmdClearColorImage                = nullptr;
    PFN_vkCmdCopyImage                      CmdCopyImage                      = nullptr;
    PFN_vkCmdDispatch                       CmdDispatch                       = nullptr;
    PFN_vkCmdPipelineBarrier                CmdPipelineBarrier                = nullptr;
    PFN_vkCmdPushConstants                  CmdPushConstants                  = nullptr;
    PFN_vkCreateBuffer                      CreateBuffer                      = nullptr;
    PFN_vkCreateComputePipelines            CreateComputePipelines            = nullptr;
    PFN_vkCreateDescriptorPool              CreateDescriptorPool              = nullptr;
    PFN_vkCreateDescriptorSetLayout         CreateDescriptorSetLayout         = nullptr;
    PFN_vkCreateImage                       CreateImage                       = nullptr;
    PFN_vkCreateImageView                   CreateImageView                   = nullptr;
    PFN_vkCreatePipelineLayout              CreatePipelineLayout              = nullptr;
    PFN_vkCreateSampler                     CreateSampler                     = nullptr;
    PFN_vkCreateShaderModule                CreateShaderModule                = nullptr;
    PFN_vkDestroyBuffer                     DestroyBuffer                     = nullptr;
    PFN_vkDestroyDescriptorPool             DestroyDescriptorPool             = nullptr;
    PFN_vkDestroyDescriptorSetLayout        DestroyDescriptorSetLayout        = nullptr;
    PFN_vkDestroyImage                      DestroyImage                      = nullptr;
    PFN_vkDestroyImageView                  DestroyImageView                  = nullptr;
    PFN_vkDestroyPipeline                   DestroyPipeline                   = nullptr;
    PFN_vkDestroyPipelineLayout             DestroyPipelineLayout             = nullptr;
    PFN_vkDestroySampler                    DestroySampler                    = nullptr;
    PFN_vkDestroyShaderModule               DestroyShaderModule               = nullptr;
    PFN_vkFreeMemory                        FreeMemory                        = nullptr;
    PFN_vkGetBufferMemoryRequirements       GetBufferMemoryRequirements       = nullptr;
    PFN_vkGetImageMemoryRequirements        GetImageMemoryRequirements        = nullptr;
    PFN_vkMapMemory                         MapMemory                         = nullptr;
    PFN_vkResetDescriptorPool               ResetDescriptorPool               = nullptr;
    PFN_vkUnmapMemory                       UnmapMemory                       = nullptr;
    PFN_vkUpdateDescriptorSets              UpdateDescriptorSets              = nullptr;
};

inline void populateVkTableInstance(VkTable &t, VkInstance instance) {
    auto iproc = [instance](const char *name) {
        return vkGetInstanceProcAddr(instance, name);
    };
    t.GetPhysicalDeviceProperties = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties>(iproc("vkGetPhysicalDeviceProperties"));
    t.GetPhysicalDeviceFeatures2 = reinterpret_cast<PFN_vkGetPhysicalDeviceFeatures2>(iproc("vkGetPhysicalDeviceFeatures2"));
    if (!t.GetPhysicalDeviceFeatures2) {
        t.GetPhysicalDeviceFeatures2 = reinterpret_cast<PFN_vkGetPhysicalDeviceFeatures2>(iproc("vkGetPhysicalDeviceFeatures2KHR"));
    }
    t.GetPhysicalDeviceMemoryProperties = reinterpret_cast<PFN_vkGetPhysicalDeviceMemoryProperties>(iproc("vkGetPhysicalDeviceMemoryProperties"));
    t.GetPhysicalDeviceFormatProperties = reinterpret_cast<PFN_vkGetPhysicalDeviceFormatProperties>(iproc("vkGetPhysicalDeviceFormatProperties"));
}

inline void populateVkTableDevice(VkTable &t, VkInstance instance, VkDevice device) {
    populateVkTableInstance(t, instance);
    t.GetDeviceProcAddr = reinterpret_cast<PFN_vkGetDeviceProcAddr>(vkGetInstanceProcAddr(instance, "vkGetDeviceProcAddr"));
    auto dproc = [&](const char *name) -> PFN_vkVoidFunction {
        if (t.GetDeviceProcAddr) {
            if (PFN_vkVoidFunction p = t.GetDeviceProcAddr(device, name)) return p;
        }
        return vkGetDeviceProcAddr(device, name);
    };
    if (!t.GetDeviceProcAddr) t.GetDeviceProcAddr = vkGetDeviceProcAddr;

    t.DeviceWaitIdle             = reinterpret_cast<PFN_vkDeviceWaitIdle>(dproc("vkDeviceWaitIdle"));
    t.AllocateDescriptorSets     = reinterpret_cast<PFN_vkAllocateDescriptorSets>(dproc("vkAllocateDescriptorSets"));
    t.AllocateMemory             = reinterpret_cast<PFN_vkAllocateMemory>(dproc("vkAllocateMemory"));
    t.BindBufferMemory           = reinterpret_cast<PFN_vkBindBufferMemory>(dproc("vkBindBufferMemory"));
    t.BindImageMemory            = reinterpret_cast<PFN_vkBindImageMemory>(dproc("vkBindImageMemory"));
    t.CmdBindDescriptorSets      = reinterpret_cast<PFN_vkCmdBindDescriptorSets>(dproc("vkCmdBindDescriptorSets"));
    t.CmdBindPipeline            = reinterpret_cast<PFN_vkCmdBindPipeline>(dproc("vkCmdBindPipeline"));
    t.CmdBlitImage               = reinterpret_cast<PFN_vkCmdBlitImage>(dproc("vkCmdBlitImage"));
    t.CmdClearColorImage         = reinterpret_cast<PFN_vkCmdClearColorImage>(dproc("vkCmdClearColorImage"));
    t.CmdCopyImage               = reinterpret_cast<PFN_vkCmdCopyImage>(dproc("vkCmdCopyImage"));
    t.CmdDispatch                = reinterpret_cast<PFN_vkCmdDispatch>(dproc("vkCmdDispatch"));
    t.CmdPipelineBarrier         = reinterpret_cast<PFN_vkCmdPipelineBarrier>(dproc("vkCmdPipelineBarrier"));
    t.CmdPushConstants           = reinterpret_cast<PFN_vkCmdPushConstants>(dproc("vkCmdPushConstants"));
    t.CreateBuffer               = reinterpret_cast<PFN_vkCreateBuffer>(dproc("vkCreateBuffer"));
    t.CreateComputePipelines     = reinterpret_cast<PFN_vkCreateComputePipelines>(dproc("vkCreateComputePipelines"));
    t.CreateDescriptorPool       = reinterpret_cast<PFN_vkCreateDescriptorPool>(dproc("vkCreateDescriptorPool"));
    t.CreateDescriptorSetLayout  = reinterpret_cast<PFN_vkCreateDescriptorSetLayout>(dproc("vkCreateDescriptorSetLayout"));
    t.CreateImage                = reinterpret_cast<PFN_vkCreateImage>(dproc("vkCreateImage"));
    t.CreateImageView            = reinterpret_cast<PFN_vkCreateImageView>(dproc("vkCreateImageView"));
    t.CreatePipelineLayout       = reinterpret_cast<PFN_vkCreatePipelineLayout>(dproc("vkCreatePipelineLayout"));
    t.CreateSampler              = reinterpret_cast<PFN_vkCreateSampler>(dproc("vkCreateSampler"));
    t.CreateShaderModule         = reinterpret_cast<PFN_vkCreateShaderModule>(dproc("vkCreateShaderModule"));
    t.DestroyBuffer              = reinterpret_cast<PFN_vkDestroyBuffer>(dproc("vkDestroyBuffer"));
    t.DestroyDescriptorPool      = reinterpret_cast<PFN_vkDestroyDescriptorPool>(dproc("vkDestroyDescriptorPool"));
    t.DestroyDescriptorSetLayout = reinterpret_cast<PFN_vkDestroyDescriptorSetLayout>(dproc("vkDestroyDescriptorSetLayout"));
    t.DestroyImage               = reinterpret_cast<PFN_vkDestroyImage>(dproc("vkDestroyImage"));
    t.DestroyImageView           = reinterpret_cast<PFN_vkDestroyImageView>(dproc("vkDestroyImageView"));
    t.DestroyPipeline            = reinterpret_cast<PFN_vkDestroyPipeline>(dproc("vkDestroyPipeline"));
    t.DestroyPipelineLayout      = reinterpret_cast<PFN_vkDestroyPipelineLayout>(dproc("vkDestroyPipelineLayout"));
    t.DestroySampler             = reinterpret_cast<PFN_vkDestroySampler>(dproc("vkDestroySampler"));
    t.DestroyShaderModule        = reinterpret_cast<PFN_vkDestroyShaderModule>(dproc("vkDestroyShaderModule"));
    t.FreeMemory                 = reinterpret_cast<PFN_vkFreeMemory>(dproc("vkFreeMemory"));
    t.GetBufferMemoryRequirements= reinterpret_cast<PFN_vkGetBufferMemoryRequirements>(dproc("vkGetBufferMemoryRequirements"));
    t.GetImageMemoryRequirements = reinterpret_cast<PFN_vkGetImageMemoryRequirements>(dproc("vkGetImageMemoryRequirements"));
    t.MapMemory                  = reinterpret_cast<PFN_vkMapMemory>(dproc("vkMapMemory"));
    t.ResetDescriptorPool        = reinterpret_cast<PFN_vkResetDescriptorPool>(dproc("vkResetDescriptorPool"));
    t.UnmapMemory                = reinterpret_cast<PFN_vkUnmapMemory>(dproc("vkUnmapMemory"));
    t.UpdateDescriptorSets       = reinterpret_cast<PFN_vkUpdateDescriptorSets>(dproc("vkUpdateDescriptorSets"));
}
