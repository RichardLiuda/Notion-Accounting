cmake_minimum_required(VERSION 3.22)
project(NotionAccounting LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set_property(GLOBAL PROPERTY JOB_POOLS compile_pool=4 link_pool=1)
set(CMAKE_JOB_POOL_COMPILE compile_pool)
set(CMAKE_JOB_POOL_LINK link_pool)
set(DEPS "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.native-deps")
set(UIUI_IPR_SOURCE_DIR "${DEPS}/IPR" CACHE PATH "" FORCE)
set(UIUI_FETCH_IPR OFF CACHE BOOL "" FORCE)
set(UIUI_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(UIUI_BUILD_ANDROID ON CACHE BOOL "" FORCE)
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)

# Keep the gallery and its resources out of the app.
add_compile_options(-g0)
add_subdirectory("${DEPS}/UiUi" "uiui" EXCLUDE_FROM_ALL)

if(ANDROID)
    include(IPRPresentation.cmake)
    include(IPRAtlas.cmake)
    # Rasterizing text and vector paths at phone resolution is prohibitively
    # slow at -O0. Keep the ledger bridge debuggable and optimize only the
    # vendored renderer, including its font and path dependencies.
    option(LEDGER_OPTIMIZE_DEBUG_RENDERER "Optimize UiUi and IPR in Android debug builds" ON)
    if(LEDGER_OPTIMIZE_DEBUG_RENDERER)
        foreach(renderer IN ITEMS UiUi UiUiAndroid IPRCore IPRClipper2 IPRVulkan IPRVulkanResources IPRAndroid Typeset)
            target_compile_options(${renderer} PRIVATE "$<$<CONFIG:Debug>:-O2>")
        endforeach()
    endif()
endif()

if(ANDROID AND CMAKE_SIZEOF_VOID_P EQUAL 4)
    include(IPRPath32.cmake)
endif()

if(NOT ACCOUNTING_DEPS_ONLY)
    add_library(notion_ui SHARED AndroidBridge.cpp GlassLedger.cpp Glyphs.cpp)
    target_compile_options(notion_ui PRIVATE "$<$<CONFIG:Debug>:-g>")
    target_link_libraries(notion_ui PRIVATE UiUi::Android)
    target_include_directories(notion_ui PRIVATE "${DEPS}/UiUi")
    target_link_options(notion_ui PRIVATE "-Wl,-z,max-page-size=16384")
endif()
