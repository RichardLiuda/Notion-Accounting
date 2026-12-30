# The pinned Android host catches every tick exception and reschedules a
# dirty scene. A violated layout precondition can then fail every frame
# forever. Hand logic errors to the existing one-shot JNI failure path.
# Preserve normal swapchain / renderer recovery for runtime errors.
function(ledger_frame_failure)
    set(original "${DEPS}/UiUi/Platform/Android/UiUiAndroidHost.cpp")
    set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${original}")
    file(READ "${original}" source)
    set(before [=[    } catch (const std::exception &error) {
        IPR_REPORT_ERROR(kLogCategory, "Frame tick failed: ", error.what());]=])
    set(after [=[    } catch (const std::logic_error &) {
        __android_log_write(ANDROID_LOG_ERROR, "NAGlass", "stage=renderer reason=frameContract");
        throw;
    } catch (const std::exception &error) {
        IPR_REPORT_ERROR(kLogCategory, "Frame tick failed: ", error.what());]=])
    string(FIND "${source}" "${before}" first)
    string(FIND "${source}" "${before}" last REVERSE)
    if(first EQUAL -1 OR NOT first EQUAL last)
        message(FATAL_ERROR "Review AndroidHost::tick exception handling after updating UiUi")
    endif()
    string(REPLACE "${before}" "${after}" patched "${source}")
    set(output "${CMAKE_CURRENT_BINARY_DIR}/LedgerAndroidHost.cpp")
    file(CONFIGURE OUTPUT "${output}" CONTENT "#include <stdexcept>\n${patched}" @ONLY)
    set_property(SOURCE "${original}" TARGET_DIRECTORY UiUiAndroid PROPERTY HEADER_FILE_ONLY ON)
    target_sources(UiUiAndroid PRIVATE "${output}")
endfunction()

ledger_frame_failure()
