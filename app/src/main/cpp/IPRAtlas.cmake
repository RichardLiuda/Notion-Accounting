# On Adreno 750 a small upload into a large shared atlas can stall both
# vkCmdCopyBufferToImage and the later command buffer reset. Use IPR's existing
# dedicated-slot path for larger rasters. Keep the actual raster resolution,
# device texture limit and other platforms unchanged.
function(limit_android_atlas)
    set(original "${DEPS}/IPR/Source/Core/Rendering/ContentAtlases.cpp")
    set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${original}")
    file(READ "${original}" source)
    set(before "std::min(kSharedAtlasMaxDimension, static_cast<int>(maximumTextureDimension))")
    set(after "std::min(512, static_cast<int>(maximumTextureDimension))")
    string(REPLACE "${before}" "${after}" patched "${source}")
    # Both admission and placement must agree on the same maximum size.
    string(REGEX MATCHALL "std::min\\(512, static_cast<int>\\(maximumTextureDimension\\)\\)" matches "${patched}")
    list(LENGTH matches count)
    if(NOT count EQUAL 2)
        message(FATAL_ERROR "Review Android atlas admission and placement after updating IPR")
    endif()
    set(output "${CMAKE_CURRENT_BINARY_DIR}/ContentAtlases.cpp")
    file(CONFIGURE OUTPUT "${output}" CONTENT "${patched}" @ONLY)
    set_property(SOURCE "${original}" TARGET_DIRECTORY IPRCore PROPERTY HEADER_FILE_ONLY ON)
    target_sources(IPRCore PRIVATE "${output}")
endfunction()

limit_android_atlas()
