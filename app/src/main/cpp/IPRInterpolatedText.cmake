# UiUi's SegmentLabel crossfades its two font weights with IPR's private
# InterpolatedImageContent. The pinned Vulkan registry only matches the exact
# ImageContent type and otherwise drops those frames as unsupported. Identify
# that private subclass by its public destination, and rasterize the *blend*.
# Leave extension subclasses and the other backends' dispatch untouched.
function(ledger_interpolated_text)
    set(original "${DEPS}/IPR/Source/Platform/Vulkan/Contents/ContentRegistry.cpp")
    set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${original}")
    file(READ "${original}" source)
    set(before [=[    std::vector<ContentRasterizerFactory> factories;
    {]=])
    set(after [=[    if (auto *image = dynamic_cast<ipr::ImageContent *>(content.get());
        image && ipr::interpolationDestination(content) != content) {
        return std::make_shared<ImageContent>(*image);
    }
    std::vector<ContentRasterizerFactory> factories;
    {]=])
    string(FIND "${source}" "${before}" first)
    string(FIND "${source}" "${before}" last REVERSE)
    if(first EQUAL -1 OR NOT first EQUAL last OR NOT source MATCHES "matchesExactContent<ipr::ImageContent>")
        message(FATAL_ERROR "Review interpolated Vulkan image support after updating IPR")
    endif()
    string(REPLACE "${before}" "${after}" patched "${source}")
    set(output "${CMAKE_CURRENT_BINARY_DIR}/LedgerContentRegistry.cpp")
    file(CONFIGURE OUTPUT "${output}" CONTENT "#include \"Scene/InterpolatedContent.h\"\n${patched}" @ONLY)
    set_property(SOURCE "${original}" TARGET_DIRECTORY IPRVulkan PROPERTY HEADER_FILE_ONLY ON)
    target_sources(IPRVulkan PRIVATE "${output}")
endfunction()

ledger_interpolated_text()
