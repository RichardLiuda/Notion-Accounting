#pragma once

// Included alongside Scene in LedgerSceneTests.cpp. Inspect UiUi's actual
// navigation and morph layers. They aren't VisualEffectView instances.
void requireHistoryRemoved(const std::shared_ptr<ipr::Layer> &layer) {
    const auto &name = layer->name();
    require(name != "ContextMenuContainer" && name != "UiUi.LiquidMorph.Container" &&
                name != "ReparentingView" && name != "UiUi.Morph.ReparentingPortal",
            "a history menu or its glass portal survived dismissal");
    for (const auto &child : layer->sublayers())
        requireHistoryRemoved(child);
}

void navigationChecks() {
    using History = uiui::detail::contextMenu::ContextMenuView;
    using Platters = uiui::detail::navigationBar::PlatterContainerView;
    Scene s;
    const auto nav = std::dynamic_pointer_cast<NavigationController>(s.ledger.root());
    const auto bar = nav->navigationBar();
    Page settings{{"page", "settings", "设置", "3", "", "", "", "root", "", {"0", "0"}}, {}};
    Page accounts{{"page", "accounts", "账户", "3", "", "", "", "push", "", {"1", "0", "", "", "设置"}}, {}};
    Page detail{{"page", "account", "账户明细", "3", "", "", "", "push", "",
                 {"2", "0", "", "", "设置", "账户"}}, {}};
    s.show(settings);
    std::shared_ptr<Platters> platters;
    for (const auto &child : bar->subviews())
        if (auto found = std::dynamic_pointer_cast<Platters>(child))
            platters = found;
    require(platters && platters->platterShapes().empty(), "unexpected glass on settings");

    const auto center = [](ipr::Rect r) {
        return ipr::Point{r.origin.x + r.size.width / 2, r.origin.y + r.size.height / 2};
    };
    const auto checkBack = [&] {
        const auto slot = s.node("back").bounds;
        require(slot.size == ipr::Size{44, 44}, "back must expose its complete hit slot");
        const auto &shapes = platters->platterShapes();
        require(shapes.size() == 1 && shapes.front().rect.size == slot.size &&
                    shapes.front().cornerRadius == 22,
                "the native back glass must be circular");
        auto hit = s.window->hitTest(center(slot));
        while (hit && !std::dynamic_pointer_cast<Button>(hit))
            hit = hit->superview();
        const auto button = std::dynamic_pointer_cast<Button>(hit);
        require(button && button->currentTitle().value_or("").empty() && button->currentImage() &&
                    button->currentImage()->isHorizontallyFlipped() == bar->isRightToLeft(),
                "the back button must show a single directional chevron");
    };
    const auto openHistory = [&]() -> std::shared_ptr<History> {
        checkBack();
        s.events.clear();
        const auto point = center(s.node("back").bounds);
        s.sample(PointerPhase::Began, point);
        // Lift after the 400ms click down, before continuous tracking starts.
        s.advance(25);
        s.sample(PointerPhase::Ended, point);
        s.advance(96);
        for (const auto &child : s.window->subviews()) {
            if (auto history = std::dynamic_pointer_cast<History>(child)) {
                require(history->isPresented() && s.events.empty() && platters->platterShapes().empty(),
                        "history should own the glass without committing a pop");
                return history;
            }
        }
        throw std::runtime_error("long pressing the chevron did not present UiUi history");
    };
    const auto selectHistory = [&](const std::shared_ptr<History> &history, size_t index, std::string count) {
        const auto list = history->rootListView();
        const auto row = list->rectForElement(*history->menu()->children().at(index));
        require(row.has_value(), "missing history row");
        const auto point = list->convertPointToView(center(*row), s.window);
        require(point.has_value(), "detached history row");
        s.sample(PointerPhase::Began, *point);
        s.sample(PointerPhase::Ended, *point);
        require(history->isDismissing() && !nav->isTransitioning() && s.events.empty(),
                "history selection popped before the glass could return");
        for (int i = 0; i < 120 && !nav->isTransitioning(); ++i)
            s.advance(1);
        require(nav->isTransitioning() && !history->window() && s.events.empty(),
                "history and page transitions overlapped or failed to begin");
        requireHistoryRemoved(s.window->outermostLayer());
        s.advance(120);
        s.validateComposition();
        require(s.events.size() == 1 && s.events[0].key == "back" && s.events[0].value == count,
                "history selection did not commit exactly once at the requested depth");
        require(nav->topViewController()->title() == "设置" && platters->platterShapes().empty() &&
                    platters->fadingGlasses().empty(),
                "a back platter remained over settings");
        requireHistoryRemoved(s.window->outermostLayer());
    };

    s.show(accounts);
    auto menu = openHistory();
    require(menu->menu()->children().size() == 1 && menu->menu()->children()[0]->title() == "设置" &&
                menu->menuFrame().size.width < uiui::detail::contextMenu::metrics::defaultMenuWidth,
            "a single parent needs a compact menu with its real title");
    // Reversing a selection reuses the same menu view. Cancelling the
    // reopened menu must discard its previous deferred action.
    menu->selectElement(menu->menu()->children().front());
    s.advance(4);
    require(menu->resumePresentation() && !nav->isTransitioning(), "history dismissal could not reverse");
    s.advance(96);
    s.sample(PointerPhase::Began, {320, 700});
    s.sample(PointerPhase::Ended, {320, 700});
    s.advance(96);
    require(s.events.empty() && !menu->window(), "an outside tap committed a pop");
    requireHistoryRemoved(s.window->outermostLayer());
    menu.reset();
    selectHistory(openHistory(), 0, "");
    s.show(settings);

    // A restored stack can arrive directly at depth two. A later snapshot
    // may update the parent title without changing the visible controller.
    s.show(detail);
    require(bar->backItem()->backMenuTitle() == "账户", "restored parent title missing");
    detail.header.extras[5] = "账户与转账";
    s.show(detail);
    menu = openHistory();
    const auto &rows = menu->menu()->children();
    require(rows.size() == 2 && rows[0]->title() == "账户与转账" && rows[1]->title() == "设置",
            "history must present live ancestors nearest first");
    selectHistory(menu, 1, "2");
    s.show(settings);
    menu.reset();
    s.show(accounts);
    menu = openHistory();
    menu->selectElement(menu->menu()->children().front());
    s.advance(3);
    s.ledger.update(settings);
    s.advance(2);
    require(!menu->window() && nav->isTransitioning(), "a model pop did not release the history glass");
    requireHistoryRemoved(s.window->outermostLayer());
    s.advance(120);
    require(s.events.empty(), "a model pop replayed the deferred history selection");
    s.show(accounts);
    auto traits = s.scene->traitCollection();
    traits.layoutDirection = TraitEnvironmentLayoutDirection::RightToLeft;
    s.scene->setTraitCollection(traits);
    s.advance(96);
    require(bar->isRightToLeft(), "failed to exercise mirrored navigation");
    checkBack();
    s.tap("back");
    s.advance(60);
    require(platters->platterShapes().empty() && platters->fadingGlasses().empty(),
            "an ordinary back tap left a glass button");
}
