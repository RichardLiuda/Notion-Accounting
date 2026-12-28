# The pinned IPR creates unsignaled fences for all swapchain images. During
# detach, only images actually presented can signal a fence. Match IPR's own
# retirement path and leave the downloaded source and other builds untouched.
function(guard_present_fences)
    set(original "${DEPS}/IPR/Source/Platform/Vulkan/RenderOutput.cpp")
    set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${original}")
    file(READ "${original}" source)
    set(before [=[    for (VkFence fence : presentFences_) {
        if (fence != VK_NULL_HANDLE) {
            vkWaitForFences(vkDevice, 1, &fence, VK_TRUE, UINT64_MAX);]=])
    set(after [=[    for (size_t i = 0; i < presentFences_.size(); ++i) {
        VkFence fence = presentFences_[i];
        if (fence != VK_NULL_HANDLE) {
            if (i < presentFenceArmed_.size() && presentFenceArmed_[i])
                vkWaitForFences(vkDevice, 1, &fence, VK_TRUE, UINT64_MAX);]=])
    string(REPLACE "${before}" "${after}" patched "${source}")
    if(patched STREQUAL source)
        message(FATAL_ERROR "Review IPR WindowOutput::destroySwapchainImmediate after updating IPR")
    endif()
    set(output "${CMAKE_CURRENT_BINARY_DIR}/RenderOutput.cpp")
    file(CONFIGURE OUTPUT "${output}" CONTENT "${patched}" @ONLY)
    set_property(SOURCE "${original}" TARGET_DIRECTORY IPRVulkan PROPERTY HEADER_FILE_ONLY ON)
    target_sources(IPRVulkan PRIVATE "${output}")
endfunction()

guard_present_fences()
