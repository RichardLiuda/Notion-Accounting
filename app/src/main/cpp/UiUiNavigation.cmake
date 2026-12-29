# Limit these changes to the pinned UiUi sources built into the ledger and
# its CPU scene tests. Never edit the shared checkout in .native-deps.
function(ledger_navigation_source relative)
    set(original "${DEPS}/UiUi/Source/${relative}")
    set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${original}")
    file(READ "${original}" patched)
    set(i 1)
    while(i LESS ARGC)
        set(before "${ARGV${i}}")
        math(EXPR i "${i} + 1")
        set(after "${ARGV${i}}")
        string(FIND "${patched}" "${before}" first)
        string(FIND "${patched}" "${before}" last REVERSE)
        if(first EQUAL -1 OR NOT first EQUAL last)
            message(FATAL_ERROR "Review ledger navigation change ${i} after updating UiUi ${relative}")
        endif()
        string(REPLACE "${before}" "${after}" patched "${patched}")
        math(EXPR i "${i} + 1")
    endwhile()
    get_filename_component(name "${relative}" NAME)
    set(output "${CMAKE_CURRENT_BINARY_DIR}/Ledger${name}")
    file(CONFIGURE OUTPUT "${output}" CONTENT "${patched}" @ONLY)
    set_property(SOURCE "${original}" TARGET_DIRECTORY UiUi PROPERTY HEADER_FILE_ONLY ON)
    target_sources(UiUi PRIVATE "${output}")
endfunction()

# Use the previous page's back item as a template image when system resources
# are absent. Resolve it before fitting the platter, including on the first
# frame of a push. Minimal affects the button, never the history row's title.
ledger_navigation_source(Views/NavigationBar/Internal/ContentView.cpp
[=[            backButton_->setImage(indicator_);
        }
        // Show the chevron alone unless the previous item sets an explicit back title.
        backTitle = items_[items_.size() - 2]->resolvedBackButtonTitle();]=]
[=[            if (!indicator_) {
                const auto back = items_[items_.size() - 2]->backBarButtonItem();
                if (back && back->image()) {
                    indicator_ = rtl ? back->image()->withHorizontallyFlippedOrientation() : back->image();
                }
            }
            backButton_->setImage(indicator_);
        }
        const auto &previous = items_[items_.size() - 2];
        if (!indicator_ || previous->backButtonDisplayMode() != BackButtonDisplayMode::Minimal) {
            backTitle = previous->resolvedBackButtonTitle();
        }]=])

# NavigationBar sets backButtonOffset only for the history menu. Its rows are
# single-line titles without icons. Keep UiUi's width at accessibility sizes.
# Run the history action after finishDismissal releases its glass and portal.
# A new dismissal after reversal replaces the old selection. Forced removal
# during a stack change cancels it and tears down the morph immediately.
ledger_navigation_source(Menus/ContextMenu/Internal/ContextMenuView.cpp
[=[#include "UiUi/Menus/Action/Action.h"]=]
[=[#include "UiUi/Menus/Action/Action.h"
#include "UiUi/Text/StringLayout/StringLayout.h"]=]
[=[        return metrics::defaultMenuWidth;]=]
[=[        if (source_.backButtonOffset != 0 && menu_) {
            TextAttributes attributes;
            attributes.font = Font::preferredFont(FontTextStyle::Body, traitCollection()).withTightLeading();
            double width = 136;
            for (const auto &row : menu_->children()) {
                const auto label = StringLayout::create(AttributedString(row->title(), attributes), traitCollection());
                if (!label) {
                    return metrics::defaultMenuWidth;
                }
                width = std::max(width, std::ceil(label->size().width) + 2 * metrics::menuItemInternalPadding);
            }
            return std::min(width, metrics::defaultMenuWidth);
        }
        return metrics::defaultMenuWidth;]=]
[=[void ContextMenuView::dismiss(DismissalReason, bool animated, std::function<void()> alongside) {
    if (dismissing_) {
        if (!animated && usesBasicMorph()) {]=]
[=[void ContextMenuView::dismiss(DismissalReason reason, bool animated, std::function<void()> alongside) {
    const bool history = source_.backButtonOffset != 0;
    if (history) {
        setDidDismiss(reason == DismissalReason::Selection ? std::move(alongside) : nullptr);
        alongside = {};
    }
    if (dismissing_) {
        if (!animated && (history || usesBasicMorph())) {]=])
