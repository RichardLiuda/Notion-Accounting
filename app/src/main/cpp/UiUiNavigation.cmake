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

# The stock sheet asks its delegate at the end of every pan, including tiny
# scrolls. Ask only after UiUi's projection actually selects the dismiss detent.
# A veto settles back to the lowest regular detent. A cancelled touch cannot
# request dismissal. This keeps drag, X and Android Back on the same draft path.
ledger_navigation_source(Controllers/Presentation/SheetPresentationController.cpp
[=[            endDrag(layout, state.dragStart + translation, velocity);]=]
[=[            endDrag(layout, state.dragStart + (pan.state() == GestureState::Ended ? translation : 0), velocity);]=]
[=[    const bool dismissible = layout.input().dismissible && shouldDismiss();]=]
[=[    const bool dismissible = layout.input().dismissible;]=]
[=[    // The sheet spring, or its high-speed variant (damping 0.8) for a flick; the initial velocity is the]=]
[=[    if (dismissible && target == offsets.size() - 1 && !shouldDismiss()) {
        target = offsets.size() - 2;
    }
    // The sheet spring, or its high-speed variant (damping 0.8) for a flick; the initial velocity is the]=])

# Use the previous page's back item as a template image when system resources
# are absent. Resolve it before fitting the platter, including on the first
# frame of a push. Minimal affects the button, never the history row's title.
# Android also activates a primary menu after the model supplies its commands
# (including TalkBack). Route that event through the same bar presenter as a
# touch so the live item, platter and LiquidMorph portals stay in sync.
# A system back gesture can come from either physical edge in one locale.
# Follow the relative position of the two real cards throughout the interactive
# pop, including its finishing/cancelling spring. Only title travel and clipping
# depend on the gesture. Buttons, text layout and history keep the bar's RTL.
ledger_navigation_source(Views/NavigationBar/Internal/ContentView.cpp
[=[#include "UiUi/Controllers/ViewController.h"]=]
[=[#include "UiUi/Controllers/ViewController.h"
#include "UiUi/Controllers/Transition/TransitionCoordinator.h"]=]
[=[        if (trailingPage) {
            contentX = (rtl ? -1 : 1) * size.width * amount;
            clipX = contentX;
        } else {
            contentX = (rtl ? 0.3 : -0.3) * size.width * amount;
            clipX = (rtl ? 1 : -0.3) * size.width * amount;
            clipWidth = size.width * (rtl ? 1 : 1 - 0.7 * amount);
        }]=]
[=[        bool slideLeft = rtl;
        const auto owner = bar->viewControllerForAncestor();
        const auto coordinator = owner ? owner->transitionCoordinator() : nullptr;
        const auto context = coordinator ? coordinator->context() : nullptr;
        if (context && context->initiallyInteractive() && context->operation() == TransitionOperation::Pop) {
            const auto from = context->viewForKey(TransitionKey::From);
            const auto to = context->viewForKey(TransitionKey::To);
            if (from && to) {
                const auto origin = from->convertPointToView(from->bounds().origin, to);
                if (origin && std::abs(origin->x - to->bounds().origin.x) > 1)
                    slideLeft = origin->x < to->bounds().origin.x;
            }
        }
        if (trailingPage) {
            contentX = (slideLeft ? -1 : 1) * size.width * amount;
            clipX = contentX;
        } else {
            contentX = (slideLeft ? 0.3 : -0.3) * size.width * amount;
            clipX = (slideLeft ? 1 : -0.3) * size.width * amount;
            clipWidth = size.width * (slideLeft ? 1 : 1 - 0.7 * amount);
        }]=]
[=[        button->setAction([weakItem, weakButton](auto) {
            if (auto current = weakItem.lock()) {
                current->performActionWithSender(weakButton.lock());]=]
[=[        button->setAction([weakItem, weakButton, owner = bar_](auto) {
            if (auto current = weakItem.lock()) {
                if (current->menuIsPrimary()) {
                    const auto bar = owner.lock();
                    const auto button = weakButton.lock();
                    if (bar && button) {
                        bar->presentMenu(current, button);
                    }
                    return;
                }
                current->performActionWithSender(weakButton.lock());]=]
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
# A bar menu always asks for animation, including on outside taps. Honor
# Reduce Motion for the records menu on both legs without changing history.
ledger_navigation_source(Menus/ContextMenu/Internal/ContextMenuView.cpp
[=[void ContextMenuView::present(bool animated) {]=]
[=[void ContextMenuView::present(bool animated) {
    if (menu_ && menu_->identifier() == "ledger.records.reduced") {
        animated = false;
    }]=]
[=[#include "UiUi/Menus/Action/Action.h"]=]
[=[#include "UiUi/Menus/Action/Action.h"
#include "UiUi/Text/StringLayout/StringLayout.h"
#include "@CMAKE_CURRENT_LIST_DIR@/RecordMenuMotion.h"]=]
[=[morph_(morphContext_),]=]
[=[morph_(morphContext_, ledger::recordMotionSettings(menu_ && menu_->identifier() == "ledger.records.full")),]=]
[=[    glass->setGaussianRadius(morph_.unionGaussianRadius());]=]
[=[    if (menu_ && menu_->identifier() == "ledger.records.full")
        ledger::recordMenuUnion(*glass, morph_);
    else
        glass->setGaussianRadius(morph_.unionGaussianRadius());]=]
[=[    morph_.setContainerSize(bounds().size);
    morph_.setPointScale(traitCollection().displayScale);]=]
[=[    morph_.setContainerSize(menu_ && menu_->identifier() == "ledger.records.full"
        ? ledger::recordLensSize(bounds().size, source_.groupRect, menuFrame_) : bounds().size);
    morph_.setPointScale(traitCollection().displayScale);]=]
[=[    morph_.setContainerSize(bounds().size);
    if (const auto &container = morphContext_->sharedAnimationContainerView(); container->superview()) {]=]
[=[    morph_.setContainerSize(menu_ && menu_->identifier() == "ledger.records.full"
        ? ledger::recordLensSize(bounds().size, source_.groupRect, menuFrame_) : bounds().size);
    if (const auto &container = morphContext_->sharedAnimationContainerView(); container->superview()) {]=]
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
    const bool commands = menu_ && menu_->identifier().starts_with("ledger.records.");
    if (commands && menu_->identifier() == "ledger.records.reduced") {
        animated = false;
    }
    if (history) {
        setDidDismiss(reason == DismissalReason::Selection ? std::move(alongside) : nullptr);
        alongside = {};
    }
    if (dismissing_) {
        if (!animated && (history || commands || usesBasicMorph())) {]=]
[=[bool ContextMenuView::resumePresentation(std::shared_ptr<Menu> menu) {]=]
[=[bool ContextMenuView::resumePresentation(std::shared_ptr<Menu> menu) {
    if (menu && menu->identifier() == "ledger.records.reduced") {
        return false;
    }]=]
[=[    dismissing_ = false;
    setUserInteractionEnabled(true);]=]
[=[    dismissing_ = false;
    if (menu_ && menu_->identifier() == "ledger.records.full") {
        // Keep the current spring and its velocity. Expose the new command
        // list only once this presentation has actually reached its target.
        presented_ = false;
    }
    setUserInteractionEnabled(true);]=]
[=[    if (morphing_) {
        pending |= morph_.advance(delta);
        pending |= glassMaterial_.advance(delta, SpringTolerance::standard());
    }]=]
[=[    const bool recordMotion = morphing_ && menu_ && menu_->identifier() == "ledger.records.full";
    bool recordAtRest = false;
    if (morphing_) {
        // Use UiUi's display time for the geometry, portals, tint and list.
        // advance(0) also rebuilds the portal layers, so reuse this tick's
        // result for the records menu instead of updating them twice.
        const bool moving = morph_.advance(delta);
        const bool tinting = glassMaterial_.advance(delta, SpringTolerance::standard());
        recordAtRest = recordMotion &&
            (!moving || ledger::recordMenuAtRest(morph_, dismissing_, source_.groupRect, menuFrame_));
        if (recordAtRest && dismissing_) {
            // One teardown releases the portal, restores the source, drops the
            // input shield and delivers exactly one selection (or cancellation).
            finishDismissal();
            return false;
        }
        pending |= !recordAtRest && (moving || tinting);
    }]=]
[=[    if (morphing_ && !dismissing_ && !morph_.advance(0)) {]=]
[=[    if (morphing_ && !dismissing_ && (recordMotion ? recordAtRest : !morph_.advance(0))) {]=])

# UiUi's one-line menu row is 42 pt at the default content size. Keep a 44 pt
# touch target for the ledger commands, even with the smallest Android font.
ledger_navigation_source(Menus/ContextMenu/Internal/ListView.cpp
[=[    l.minimumRowHeight = scaled(l.title, metrics::itemTopToFirstBaseline + metrics::itemLastBaselineToBottom);]=]
[=[    l.minimumRowHeight = scaled(l.title, metrics::itemTopToFirstBaseline + metrics::itemLastBaselineToBottom);
    if (menu_ && menu_->identifier().starts_with("ledger.records.")) {
        l.minimumRowHeight = std::max(44.0, l.minimumRowHeight);
    }]=])
