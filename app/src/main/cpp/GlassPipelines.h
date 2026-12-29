#pragma once

#include "Vulkan/Device.h"
#include <cstring>
#include <jni.h>
#include <vector>

namespace ledger::pipelines {

// The driver provides the opaque payload and Vulkan header. Also reject
// driver updates that report the same pipelineCacheUUID.
constexpr size_t limit = 4 * 1024 * 1024;
using Header = VkPipelineCacheHeaderVersionOne;
constexpr size_t prefix = sizeof(uint32_t);

inline bool restore(ipr::vulkan::Device &device, JNIEnv *env, jbyteArray seed) {
    if (!seed || !device.pipelineCache())
        return false;
    const size_t size = env->GetArrayLength(seed);
    if (size <= prefix + sizeof(Header) || size > limit)
        return false;
    VkPhysicalDeviceProperties props{};
    vkGetPhysicalDeviceProperties(device.physicalDevice(), &props);
    std::vector<jbyte> blob(size);
    env->GetByteArrayRegion(seed, 0, size, blob.data());
    Header header{};
    std::memcpy(&header, blob.data() + prefix, sizeof(header));
    if (std::memcmp(&props.driverVersion, blob.data(), prefix) ||
        header.headerVersion != VK_PIPELINE_CACHE_HEADER_VERSION_ONE || header.headerSize != sizeof(Header) ||
        header.vendorID != props.vendorID || header.deviceID != props.deviceID ||
        std::memcmp(header.pipelineCacheUUID, props.pipelineCacheUUID, VK_UUID_SIZE))
        return false;

    VkPipelineCacheCreateInfo info{VK_STRUCTURE_TYPE_PIPELINE_CACHE_CREATE_INFO};
    info.initialDataSize = size - prefix;
    info.pInitialData = blob.data() + prefix;
    VkPipelineCache source = VK_NULL_HANDLE;
    if (vkCreatePipelineCache(device.device(), &info, nullptr, &source) != VK_SUCCESS)
        return false;
    const auto result = vkMergePipelineCaches(device.device(), device.pipelineCache(), 1, &source);
    vkDestroyPipelineCache(device.device(), source, nullptr);
    return result == VK_SUCCESS;
}

inline jbyteArray snapshot(ipr::vulkan::Device &device, JNIEnv *env) {
    const auto cache = device.pipelineCache();
    size_t size = 0;
    if (!cache || vkGetPipelineCacheData(device.device(), cache, &size, nullptr) != VK_SUCCESS ||
        size <= sizeof(Header) || size > limit - prefix)
        return nullptr;
    VkPhysicalDeviceProperties props{};
    vkGetPhysicalDeviceProperties(device.physicalDevice(), &props);
    std::vector<jbyte> blob(size + prefix);
    std::memcpy(blob.data(), &props.driverVersion, prefix);
    if (vkGetPipelineCacheData(device.device(), cache, &size, blob.data() + prefix) != VK_SUCCESS)
        return nullptr;
    jbyteArray bytes = env->NewByteArray(size + prefix);
    if (bytes)
        env->SetByteArrayRegion(bytes, 0, size + prefix, blob.data());
    return bytes;
}

} // namespace ledger::pipelines
