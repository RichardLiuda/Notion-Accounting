// CPU-only scene tests for the Android UI. No Vulkan, activity or ledger storage.
#include "GlassLedger.h"
#include "CategoryPalette.h"
#include "Source/Animation/Morph/MorphAnimationSettings/MorphAnimationSettings.h"
#include "Source/Menus/ContextMenu/Internal/ContextMenuView.h"
#include "Source/Views/NavigationBar/Internal/PlatterContainerView.h"
#include "Source/Views/ScrollView/Internal/ScrollEdgeEffectView.h"
#include "Path/PathValidity.h"
#include "Rendering/SceneSnapshot.h"
#include "Scene/LayerOutput.h"
#include "UiUi/Application/WindowScene.h"
#include "UiUi/Controllers/AlertController/AlertController.h"
#include "UiUi/Controllers/NavigationController/NavigationController.h"
#include "UiUi/Controllers/Transition/TransitionContext.h"
#include "UiUi/Controllers/Transition/TransitionCoordinator.h"
#include "UiUi/Testing/TouchDigitizer.h"
#include "UiUi/Interactions/FlexInteraction/FlexInteraction.h"
#include "UiUi/Controllers/Presentation/SheetPresentationController.h"
#include "UiUi/Views/Button/Button.h"
#include "UiUi/Views/LiquidLens/LiquidLensView.h"
#include "UiUi/Views/PickerView/PickerView.h"
#include "UiUi/Views/ScrollView/ScrollView.h"
#include "UiUi/Views/SegmentedControl/SegmentedControl.h"
#include "UiUi/Views/Switch/Switch.h"
#include "UiUi/Views/VisualEffectView/VisualEffectView.h"
#include <algorithm>
#include <iostream>
#include <stdexcept>
#include <vector>

namespace {
using namespace uiui;
using namespace ledger;

void require(bool condition, const std::string &message) {
    if (!condition)
        throw std::runtime_error(message);
}

void pathPrecision() {
    using namespace ipr::polygon;
    constexpr int64_t n = kValidityCoordinateLimit;
    // (n - 1)^2 - n(n - 2) = 1. Narrow or floating-point products lose
    // either this winding or the full-range square's sign.
    Clipper2Lib::Paths64 triangle{{{0, 0}, {n - 1, n - 2}, {n, n - 1}}};
    require(validatePolygons(triangle).valid(), "lost the orientation of a thin triangle");
    std::reverse(triangle.front().begin(), triangle.front().end());
    require(validatePolygons(triangle).failure == ValidityFailure::WindingOutOfRange,
            "lost the orientation of a reversed triangle");
    Clipper2Lib::Paths64 square{{{-n, -n}, {n, -n}, {n, n}, {-n, n}}};
    require(validatePolygons(square).valid(), "overflowed the IPR coordinate range");
}

int visibleGlass(const std::shared_ptr<View> &view) {
    if (view->isHidden() || view->alpha() < .1)
        return 0;
    int n = 0;
    if (auto surface = std::dynamic_pointer_cast<VisualEffectView>(view)) {
        if (auto glass = std::dynamic_pointer_cast<GlassEffect>(surface->effect()))
            n += glass->style() == GlassEffectStyle::Regular;
    }
    for (auto child : view->subviews())
        n += visibleGlass(child);
    return n;
}

struct Scene {
    std::vector<Node> events;
    GlassLedger ledger{[this](const Node &v) { events.push_back(v); },
                       [](const auto &) { return std::string("M5 12 H19 M12 5 V19"); }};
    std::shared_ptr<WindowScene> scene = std::make_shared<WindowScene>();
    std::shared_ptr<Window> window = std::make_shared<Window>();
    testing::TouchDigitizer touch;
    double time = 1;

    Scene() {
        TraitCollection traits;
        traits.displayScale = 2.625;
        traits.userInterfaceStyle = UserInterfaceStyle::Light;
        traits.userInterfaceIdiom = UserInterfaceIdiom::Phone;
        traits.layoutDirection = TraitEnvironmentLayoutDirection::LeftToRight;
        scene->setMediaTimeSource([this] { return time; });
        scene->setTraitCollection(traits);
        scene->setBounds({0, 0, 411, 924});
        scene->setSafeAreaInsets({24, 0, 48, 0});
        scene->addWindow(window);
        window->setFrame(scene->layer()->bounds());
        window->setRootViewController(ledger.root());
        window->makeKeyAndVisible();
        advance(4);
    }

    void advance(int steps = 6, double interval = 1. / 60) {
        while (steps--) {
            time += interval;
            ledger.reconcile();
            scene->update(time);
            window->layoutIfNeeded();
        }
    }

    void show(Page page) {
        ledger.update(std::move(page));
        advance(96);
        validateComposition();
    }

    // Check IPR's real dependency graph. Layout alone can be correct even
    // when a tint reads from the same surface that captures its source.
    void validateComposition(const std::shared_ptr<ipr::LayerOutput> &output = {}, bool reuse = false) {
        using namespace ipr::rendering;
        SceneSnapshot frame;
        frame.beginFrame();
        frame.prepareLayers(
            scene->layer(),
            [](const auto &layer) {
                return layer->content() ? ProjectionBounds{ProjectionBoundsKind::Finite, layer->bounds()}
                                        : ProjectionBounds{};
            },
            [](const auto &, const auto &) {}, scene->traitCollection().displayScale);
        // Apply Vulkan's normal visibility policy to the initial capture,
        // a cache hit, and the first frame invalidated by a real interaction.
        if (reuse)
            frame.needsOutputUpdate = [&](const auto &item) { return item != output; };
        frame.updateComposition(output ? 0 : -1);
        if (output) {
            const auto node = frame.nodeID(output->sourceLayer());
            require(node != noNode && frame.composition().nodes[node].live == !reuse,
                    "unexpected IPR routing for a captured layer");
        }
        for (NodeID id = 0; id < frame.nodes().size(); ++id)
            require(!frame.failed(id), "IPR rejected a layer dependency");
    }

    Node node(const std::string &id, const std::string &value = {}) {
        for (const auto &n : ledger.nodes())
            if (n.key == id && n.value == value)
                return n;
        throw std::runtime_error("missing node " + id + " " + value);
    }

    void sample(PointerPhase phase, ipr::Point point, int frames = 2) {
        PointerEvent input{1, phase, point, time};
        input.kind = PointerKind::Touch;
        scene->sendEvent(touch.frame(input));
        ledger.didDispatchPointer();
        advance(frames);
        validateComposition();
    }

    void tap(const std::string &id, const std::string &value = {}, bool cancelled = false) {
        const auto b = node(id, value).bounds;
        const ipr::Point center{b.origin.x + b.size.width / 2, b.origin.y + b.size.height / 2};
        events.clear();
        sample(PointerPhase::Began, center);
        sample(cancelled ? PointerPhase::Cancelled : PointerPhase::Ended, center);
        advance(60);
        if (cancelled)
            require(events.empty(), "cancelled tap emitted " + id);
        else {
            require(events.size() == 1,
                    "wrong event count for " + id + " " + value + " (" + std::to_string(events.size()) + ")");
            require(events[0].key == id && (value.empty() || events[0].value == value),
                    "expected " + id + " " + value + ", got " + events[0].key + " " + events[0].value);
        }
    }

    void checkButtonIcon(const std::string &id) {
        const auto frame = node(id).bounds;
        auto target =
            window->hitTest({frame.origin.x + frame.size.width / 2, frame.origin.y + frame.size.height / 2});
        while (target) {
            if (auto button = std::dynamic_pointer_cast<Button>(target)) {
                require(button->currentImage() && !button->currentImage()->isSymbolImage(),
                        "missing app-provided image for " + id);
                return;
            }
            target = target->superview();
        }
        throw std::runtime_error("no navigation button under target " + id);
    }
};

#include "NavigationChecks.h"

Page quick() {
    return {{"page", "quick", "添加交易", "0", "", "", "", "root,quick", "", {"0", "0"}},
            {{"top", "wallet", "账户与转账", "", "", "Wallet", "", "tap"},
             {"top", "detail", "详细记账", "", "", "Note", "", "tap"},
             {"direction", "direction", "", "1", "", "", "", "tap", "", {"收入", "支出"}},
             {"input", "amount", "金额", "", "CNY", "", "", "tap,decimal,amount", "", {"0.00"}},
             {"category", "category", "分类", "吃饭", "", "Bars", "", "tap", "form"},
             {"input", "note", "备注（可选）", "", "可选", "", "", "tap,note,trailing", "form"},
             {"sticky", "save", "记一笔支出", "", "", "", "red", "tap"}}};
}

void quickTile() {
    Scene s;
    s.scene->setBounds({0, 0, 332, 600});
    s.scene->setSafeAreaInsets({8, 0, 0, 0});
    s.window->setFrame(s.scene->layer()->bounds());
    auto page = quick();
    page.header.key = "quickTile";
    page.header.title = "快捷记账";
    page.header.flags = "root,quick,popup,guard";
    page.rows.erase(page.rows.begin(), page.rows.begin() + 2);
    page.rows[1].kind = "readout";
    page.rows[1].flags = "amount";
    page.rows.insert(page.rows.end() - 1,
                     Row{"keypad", "keys", "", "", "", "", "", "tap", "",
                         {"1", "2", "3", "4", "5", "6", "7", "8", "9", ".", "0", "退格"}});
    s.show(page);
    for (const auto &n : s.ledger.nodes())
        require(n.key != "tab", "the temporary tile should not expose the main app tabs");
    const auto save = s.node("save").bounds;
    const auto amount = s.node("amount").bounds;
    require(amount.size.height >= 44 && save.origin.y + save.size.height < 600, "clipped tile form");
    for (int i = 0; i < 12; ++i) {
        const auto key = s.node("keys", std::to_string(i)).bounds;
        require(key.size.height >= 44 && key.origin.y + key.size.height <= save.origin.y,
                "keypad obscured by the submit button");
    }
    s.checkButtonIcon("back");
    s.tap("keys", "0");
    page.rows[1].value = "1";
    s.show(page);
    s.tap("keys", "11");
    s.tap("keys", "9", true);
    s.tap("category");
    s.tap("save");
    s.tap("back");
}

void quickCapture(Scene &s) {
    auto page = quick();
    s.show(page);
    const auto controls = visibleGlass(s.window);
    require(controls > 0, "floating controls must retain glass");
    auto extra = page;
    extra.rows.push_back({"line", "review", "旧账待核对", "2 笔", "", "Folder", "orange", "tap"});
    s.show(extra);
    require(visibleGlass(s.window) == controls, "a content row should never add a glass backdrop");
    s.show(page);
    auto title = s.node("page").bounds;
    auto amount = s.node("amount").bounds;
    auto save = s.node("save").bounds;
    auto tab = s.node("tab", "0").bounds;
    require(title.origin.y >= 22 && title.origin.y < 90, "title should sit inside safe area");
    require(amount.origin.y > 115 && amount.origin.y < 218 && amount.size.height >= 44,
            "amount field displaced");
    require(save.origin.y + save.size.height < tab.origin.y && tab.origin.y + tab.size.height <= 877,
            "commit and tab hit zones intersect or cover navigation buttons");
    s.checkButtonIcon("wallet");
    s.checkButtonIcon("detail");
    s.tap("wallet");
    s.tap("detail");
    const auto left = s.node("direction", "0").bounds;
    const auto right = s.node("direction", "1").bounds;
    const ipr::Point start{right.origin.x + right.size.width / 2, right.origin.y + right.size.height / 2};
    const ipr::Point end{left.origin.x + left.size.width / 2, start.y};
    auto touch = s.window->hitTest(start);
    while (touch && !std::dynamic_pointer_cast<SegmentedControl>(touch))
        touch = touch->superview();
    auto picker = std::dynamic_pointer_cast<SegmentedControl>(touch);
    require(picker && picker->selectedSegmentIndex() == 1, "expense should own the resting lens");
    auto lens = picker->liquidLensView();
    s.events.clear();
    s.sample(PointerPhase::Began, start);
    s.advance(10);
    require(lens && lens->liftProgress() > 0, "touch did not lift the selected lens");
    const double restX = lens->projectedLensRect().origin.x;
    s.sample(PointerPhase::Moved, {(start.x + end.x) / 2, start.y});
    s.advance(5);
    require(lens->projectedLensRect().origin.x < restX && s.events.empty(), "drag must preview only");
    s.sample(PointerPhase::Moved, end);
    s.sample(PointerPhase::Cancelled, end);
    s.advance(90);
    require(s.events.empty() && picker->selectedSegmentIndex() == 1 && lens->liftProgress() < .01,
            "cancelled drag changed the ledger or left a floating lens");
    s.tap("direction", "0", true);
    s.tap("direction", "0");
    // The next tap can start before the render thread has received Kotlin's
    // new default category. Rebinding its text must preserve the armed row.
    const auto category = s.node("category").bounds;
    const ipr::Point contact{category.origin.x + 120, category.origin.y + 25};
    s.events.clear();
    s.sample(PointerPhase::Began, contact);
    page.rows[2].value = "0";
    page.rows[4].value = "工资";
    s.ledger.update(page);
    s.advance(4);
    s.sample(PointerPhase::Ended, contact);
    require(s.events.size() == 1 && s.events.front().key == "category",
            "changing the default category during a tap lost its release");
    s.advance(96);
    require(picker->window() == s.window && picker->selectedSegmentIndex() == 0,
            "the model echo must preserve the control and lens");
    s.tap("direction", "1");
    page.rows[2].value = "1";
    s.show(page);
    s.tap("amount");
    s.tap("note");
    s.tap("category");
    s.tap("save");
    page.rows.back().flags = "tap,disabled";
    s.show(page);
    s.events.clear();
    s.sample(PointerPhase::Began, {save.origin.x + 90, save.origin.y + 25});
    s.sample(PointerPhase::Ended, {save.origin.x + 90, save.origin.y + 25});
    s.advance();
    require(s.events.empty(), "disabled commit emitted an action");
    s.tap("tab", "1");
}

void actionMotion(Scene &s) {
    auto page = quick();
    s.show(page);
    const auto area = s.node("save").bounds;
    const auto contact = ipr::Point{area.origin.x + area.size.width * .32, area.origin.y + 24};
    const auto buttonFlex = [&]() -> std::shared_ptr<FlexInteraction> {
        auto view = s.window->hitTest(contact);
        while (view) {
            for (const auto &item : view->interactions())
                if (auto flex = std::dynamic_pointer_cast<FlexInteraction>(item))
                    return flex;
            view = view->superview();
        }
        return {};
    };
    auto flex = buttonFlex();
    require(flex != nullptr, "floating action has no UiUi contact effect");
    s.events.clear();
    s.sample(PointerPhase::Began, contact);
    s.advance(9);
    require(flex->isActive() && flex->currentUpdate().scale.x > 1.01, "action did not visibly lift");
    s.sample(PointerPhase::Moved, {contact.x + 40, contact.y - 1});
    s.advance(7);
    require(std::abs(flex->currentUpdate().translation.x) > .5, "action did not follow contact");
    s.sample(PointerPhase::Cancelled, contact);
    s.advance(96);
    require(s.events.empty() && !flex->isActive() && std::abs(flex->currentUpdate().scale.x - 1) < .01,
            "cancelled action did not settle without committing");
    page.reduceMotion = true;
    s.show(page);
    require(!buttonFlex(), "reduced motion should disable action warping");
    s.tap("save");
    page.highContrast = true;
    s.show(page);
    require(!buttonFlex(), "opaque high contrast button must remain stable");
    s.tap("save");
}

#include "ReleaseChecks.h"

std::shared_ptr<ipr::LayerOutput> retainedOutput(const std::shared_ptr<View> &view) {
    for (const auto &child : view->allSubviews()) {
        auto image = std::dynamic_pointer_cast<ipr::LayerOutputContent>(child->layer()->content());
        if (image && image->output()->sourceLayer() == view->layer())
            return image->output();
    }
    return {};
}

void localBackdrops(Scene &s) {
    auto page = quick();
    s.show(page);
    const auto nav = std::dynamic_pointer_cast<NavigationController>(s.ledger.root());
    const auto body = nav->topViewController()->view();
    auto container = [&](const Node &node) {
        const auto &r = node.bounds;
        auto view = s.window->hitTest({r.origin.x + r.size.width / 2, r.origin.y + r.size.height / 2});
        while (view && view->superview() != body)
            view = view->superview();
        require(view != nullptr, "control detached from page");
        return view;
    };
    const auto dock = container(s.node("save"));
    require(dock == container(s.node("tab", "1")), "floating controls use separate targets");
    require(dock->layer()->isolatesCompositing() && dock->bounds().size.height < 200,
            "short page should capture glass in a bounded target");
    require(dock->backgroundColor().components(dock->traitCollection()).alpha > .99,
            "isolated glass has no canvas");
    require(!dock->hitTest({1, 1}), "empty margin swallowed a scroll gesture");
    const auto scroll = std::dynamic_pointer_cast<ScrollView>(container(s.node("amount")));
    require(scroll && scroll->topEdgeEffect().isHidden(), "extra blur below the navigation bar");
    auto dockOutput = [&] { return retainedOutput(dock); };
    auto cached = dockOutput();
    require(!dock->isHidden() && cached && cached->updateMode() == ipr::LayerOutputUpdateMode::Manual &&
                !dock->layer()->compositesInParent(),
            "flat backdrop had no reusable output or drew twice");
    s.validateComposition(cached);
    const auto revision = cached->updateRevision();
    s.tap("direction", "1", true);
    require(cached->updateRevision() == revision, "unrelated gesture invalidated the resting controls");
    s.validateComposition(cached, true);
    s.tap("save", {}, true);
    require(cached->updateRevision() > revision, "button contact left a frozen output");
    s.validateComposition(cached);
    Page sync{{"page", "sync", "Notion 同步", "0", "", "", "", "push", "", {"1", "0"}}, {}};
    auto changeScreen = [&](Page next) {
        s.ledger.update(std::move(next));
        int moving = 0;
        for (int frame = 0; frame < 96; ++frame) {
            s.advance(1);
            if (nav->isTransitioning()) {
                ++moving;
                require(!dockOutput() && dock->layer()->compositesInParent(),
                        "a moving page used a cropped manual glass capture");
                s.validateComposition();
            }
        }
        require(moving > 0, "transition test did not observe a moving frame");
    };
    changeScreen(sync);
    require(!dockOutput(), "a covered dock retained a stale manual output");
    s.events.clear();
    s.sample(PointerPhase::Began, {2, 450});
    s.sample(PointerPhase::Moved, {56, 451});
    s.sample(PointerPhase::Moved, {130, 452});
    auto swipe = nav->transitionCoordinator();
    require(swipe && swipe->context() && swipe->context()->isInteractive(),
            "dock test did not enter an interactive pop");
    s.advance(4);
    require(!dockOutput() && dock->layer()->compositesInParent(),
            "a held swipe reused a clipped glass capture");
    s.validateComposition();
    s.sample(PointerPhase::Cancelled, {130, 452});
    s.advance(100);
    require(s.events.empty() && nav->viewControllers().size() == 2 && !dockOutput(),
            "cancelled pop activated the covered dock");
    changeScreen(page);
    require(dockOutput() && cached != dockOutput(), "settled dock reused a cropped texture");
    cached = dockOutput();
    const auto restored = cached->updateRevision();
    s.advance(8);
    require(cached->updateRevision() == restored, "an idle dock kept redrawing after a pop");
    s.validateComposition(cached);
    auto traits = s.scene->traitCollection();
    const auto previousScale = traits.displayScale;
    const auto beforeScaleChange = cached->updateRevision();
    traits.displayScale = 2;
    s.scene->setTraitCollection(traits);
    s.advance();
    require(cached->updateRevision() > beforeScaleChange, "render scale reused a stale output");
    traits.displayScale = previousScale;
    s.scene->setTraitCollection(traits);
    s.advance();

    std::weak_ptr<ipr::LayerOutput> prior = cached;
    cached.reset();
    auto longPage = page;
    for (int i = 0; i < 22; ++i)
        longPage.rows.push_back({"line", "extra" + std::to_string(i), "待核对", "10.00"});
    s.show(longPage);
    require(prior.expired(), "scrolling page retained a stale output");
    require(!dock->layer()->isolatesCompositing() && dock->layer()->compositesInParent() &&
                dock->backgroundColor().components(dock->traitCollection()).alpha == 0,
            "a scrolling page must retain live refraction");
    require(s.ledger.scroll(true), "extended quick page did not scroll");
    s.advance(96);
    require(!dock->layer()->isolatesCompositing(), "scrolling replaced the live backdrop");
    s.tap("save");
    s.show(page);
    require(dock->layer()->isolatesCompositing(), "short page did not recover local capture");
    page.dark = true;
    s.show(page);
    require(dock->backgroundColor().components(dock->traitCollection()).red == 0,
            "glass retained the old canvas after theme change");
    page.scale = 2.4;
    s.show(page);
    s.ledger.focus("note");
    s.scene->setSafeAreaInsets({24, 0, 410, 0});
    s.advance(60);
    require(!dock->layer()->isolatesCompositing() && s.ledger.textRect("note").has_value(),
            "large text or IME failed to restore a live backdrop and visible field");
    s.ledger.focus({});
    s.scene->setSafeAreaInsets({24, 0, 48, 0});
    s.show(quick());
}

void settingsSwitch(Scene &s) {
    Page settings{{"page", "settings", "设置", "3", "", "", "", "root", "", {"0", "0"}},
                  {{"toggle", "glass", "液态玻璃", "1", "关闭后使用 Compose 流畅模式", "", "", "tap"}}};
    s.show(settings);
    s.tap("glass", {}, true);
    const auto row = s.node("glass").bounds;
    // Right-hand knob on UiUi's 63pt switch, 16pt from the row's trailing edge.
    const ipr::Point knob{row.origin.x + row.size.width - 37, row.origin.y + row.size.height / 2};
    auto hit = s.window->hitTest(knob);
    while (hit && !std::dynamic_pointer_cast<Switch>(hit))
        hit = hit->superview();
    require(hit != nullptr, "the settings row intercepted the switch knob");
    s.events.clear();
    s.sample(PointerPhase::Began, knob);
    s.advance(4); // Six 60 Hz samples total. UiUi requires at least 10ms for a finger press.
    s.sample(PointerPhase::Ended, knob);
    s.advance(60);
    require(s.events.size() == 1 && s.events.front().key == "glass" && s.events.front().value == "0",
            "native switch did not change exactly once");
    settings.rows[0].value = "0";
    s.show(settings);
    const auto touch = [&](PointerPhase phase) {
        PointerEvent input{1, phase, knob, s.time};
        input.kind = PointerKind::Touch;
        s.scene->sendEvent(s.touch.frame(input));
    };
    s.events.clear();
    touch(PointerPhase::Began);
    touch(PointerPhase::Cancelled);
    s.advance(30);
    require(s.events.empty(), "cancelled switch contact changed settings");
    // Android may deliver both events before the next frame or press deadline.
    touch(PointerPhase::Began);
    touch(PointerPhase::Ended);
    s.advance(60);
    require(s.events.size() == 1 && s.events.front().key == "glass" && s.events.front().value == "1",
            "missed a short tap on the switch knob");
    settings.rows[0].value = "1";
    s.show(settings);
    s.events.clear();
    s.sample(PointerPhase::Began, knob);
    s.sample(PointerPhase::Moved, {knob.x - 8, knob.y});
    s.sample(PointerPhase::Moved, {knob.x - 37, knob.y});
    s.sample(PointerPhase::Ended, {knob.x - 37, knob.y});
    s.advance(60);
    require(s.events.size() == 1 && s.events.front().key == "glass" && s.events.front().value == "0",
            "switch drag was lost or also fired a tap");
    settings.rows[0].value = "0";
    s.show(settings);
    s.tap("glass");
    settings.rows[0].flags = "disabled";
    s.show(settings);
    s.events.clear();
    touch(PointerPhase::Began);
    touch(PointerPhase::Ended);
    s.advance(30);
    require(s.events.empty(), "a disabled switch accepted a short tap");
}

void checkSheetHeader(Scene &s, const std::string &first, const std::string &value = {}) {
    const auto sheet = s.ledger.root()->presentedViewController();
    require(sheet != nullptr, "missing editor sheet");
    const auto origin = sheet->view()->convertDrawnPointToView({0, 0}, s.window);
    require(origin.has_value(), "missing sheet origin");
    const auto button = s.node("back").bounds;
    const auto title = s.node("page").bounds;
    // UiUi centers the 36pt button inside a 44pt glass platter.
    constexpr double radius = 22;
    const double center = button.origin.y + button.size.height / 2;
    const double above = center - radius - origin->y;
    const double below = s.node(first, value).bounds.origin.y - center - radius;
    require(above >= 10 && above <= 15, "sheet top clearance: " + std::to_string(above));
    require(button.size.height >= 35.9, "sheet navigation button was clipped");
    require(std::abs(title.origin.y + title.size.height / 2 - center) < 3, "sheet title is off center");
    require(below >= 14 && below <= 22, "gap between navigation and first row: " + std::to_string(below));
}

void anchoredChoices(Scene &s) {
    const auto home = quick();
    s.show(home);
    auto picker =
        Page{{"page", "quick/overlay", "分类", "0", "", "", "", "root,quick", "", {"0", "1", "category"}},
             {{"line", "food", "吃饭", "✓", "", "", "blue", "tap,plain", "g"},
              {"line", "travel", "出行", "", "", "", "", "tap,plain", "g"}}};
    auto anchor = s.node("category").bounds;
    auto before = visibleGlass(s.window);
    s.tap("category");
    s.ledger.update(picker);
    s.advance(4);
    require(s.ledger.nodes().empty(), "opening menu exposed stale accessibility nodes");
    s.validateComposition();
    s.advance(86);
    require(!s.ledger.root()->presentedViewController(), "short choices opened a full sheet");
    require(visibleGlass(s.window) == before + 1, "menu must use exactly one material");
    auto option = s.node("food").bounds;
    require(std::abs(option.origin.y - anchor.origin.y) < 16 && option.size.width < anchor.size.width,
            "menu must originate at the selected value");
    s.tap("travel", {}, true);
    s.tap("travel");
    s.ledger.update(home);
    s.advance(5);
    require(s.ledger.nodes().empty(), "closing menu exposed stale accessibility nodes");
    s.validateComposition();
    s.advance(91);
    require(before == visibleGlass(s.window), "menu did not return its material");
    s.tap("category");
    s.ledger.update(picker);
    s.advance(3);
    s.ledger.update(home);
    s.advance(96);
    require(before == visibleGlass(s.window), "rapid reversal left a menu behind");
    s.tap("category");
    picker.reduceMotion = true;
    s.ledger.update(picker);
    s.advance(2);
    s.tap("back");
    s.show(home);
    s.tap("category");
    picker.scale = 2.5;
    picker.rows[1].title = "长度超过紧凑菜单的可用宽度时，应使用可滚动选择列表";
    s.show(picker);
    require(s.ledger.root()->presentedViewController() != nullptr, "long labels need a full sheet");
    checkSheetHeader(s, "food");
    s.tap("food");
    s.show(home);
}

void categoryPalette() {
    Scene s;
    Page home = quick();
    home.rows[2].value = "0";
    home.rows[4].value = "工资";
    home.rows[4].icon = "Wallet";
    home.rows[4].tone = "green";
    s.show(home);
    const auto row = s.node("category").bounds;
    const auto amount = s.node("amount").bounds;
    const auto before = visibleGlass(s.window);
    const auto source = std::dynamic_pointer_cast<ledger::rows::CategoryControl>(
        s.window->hitTest({row.origin.x + row.size.width - 62, row.origin.y + row.size.height / 2}));
    require(source && source->subviews().size() == 2, "missing quick category control");
    const auto oldWidth = source->subviews().back()->bounds().size.width;
    auto picker = Page{{"page", "quick/overlay", "分类", "0", "", "", "", "root,quick,category",
                        "", {"0", "1", "category"}}};
    for (const auto &name : {"工资", "奖金", "兼职", "利息", "投资收益", "礼金", "其他"})
        picker.rows.push_back({"line", name, name, picker.rows.empty() ? "✓" : "", "", "Coin",
                               "green", "tap,plain", "g"});
    const auto panel = [&]() -> std::shared_ptr<VisualEffectView> {
        for (const auto &child : s.window->subviews())
            if (auto palette = std::dynamic_pointer_cast<ledger::rows::CategoryPalette>(child))
                for (const auto &surface : palette->subviews())
                    if (auto glass = std::dynamic_pointer_cast<VisualEffectView>(surface))
                        return glass;
        throw std::runtime_error("missing category glass");
    };
    s.tap("category");
    s.ledger.update(picker);
    s.advance(4);
    const auto opening = panel()->bounds();
    require(s.ledger.nodes().empty() && source->subviews().back()->isHidden(),
            "opening must hide the value and block premature input");
    s.validateComposition();
    s.advance(75);
    const auto full = panel()->bounds();
    require(opening.size.width > oldWidth && opening.size.width < full.size.width &&
                opening.size.height > 36 && opening.size.height < full.size.height,
            "the glass must actually expand from the category");
    require(visibleGlass(s.window) == before + 1 && !s.ledger.root()->presentedViewController(),
            "the grid requires exactly one anchored material");
    const auto first = s.node("工资").bounds, last = s.node("其他").bounds;
    require(first.size.width >= 44 && first.size.height >= 44 && last.origin.y > first.origin.y &&
                s.node("利息").bounds.origin.y == first.origin.y &&
                s.node("投资收益").bounds.origin.x > first.origin.x &&
                s.node("back").bounds.size.height >= 44, "unbalanced or inaccessible income palette");
    s.tap("其他", {}, true);
    s.tap("投资收益");
    home.rows[4].value = "投资收益";
    home.rows[4].icon = "Chart";
    s.ledger.update(home);
    s.advance(4);
    const auto closing = panel()->bounds();
    require(s.ledger.nodes().empty() && closing.size.width < full.size.width &&
                closing.size.height < full.size.height && closing.size.height > 36,
            "selection skipped the return animation");
    s.validateComposition();
    s.advance(96);
    require(s.node("amount").bounds == amount && s.node("category").bounds == row &&
                source->subviews().back()->bounds().size.width > oldWidth &&
                !source->subviews().back()->isHidden() && visibleGlass(s.window) == before,
            "wider selected value changed the form or leaked glass");
    picker.rows[0].value.clear();
    picker.rows[4].value = "✓";
    s.ledger.update(picker);
    s.advance(3);
    const auto midway = panel()->bounds();
    s.ledger.update(home);
    s.advance(1);
    require(panel()->bounds().size.width < full.size.width && midway.size.width < full.size.width,
            "an interrupted opening jumped to the end");
    s.advance(96);
    require(!source->subviews().back()->isHidden() && visibleGlass(s.window) == before,
            "quick reversal orphaned the capsule");
    picker.reduceMotion = true;
    s.ledger.update(picker);
    s.advance(2);
    s.tap("back");
    s.show(home);
    require(visibleGlass(s.window) == before, "outside tap left a palette behind");
    picker.rows[0].title = "这个自定义分类有一个较长的名字，完整内容必须在滚动列表里显示";
    picker.scale = 1.8;
    s.show(picker);
    require(s.ledger.root()->presentedViewController() != nullptr, "large category needs scrolling");
    s.show(home);
}

void keyboard(Scene &s) {
    auto entry = quick();
    entry.rows[5].value = "午餐 🍜";
    s.show(entry);
    s.ledger.focus("note");
    s.advance();
    entry.rows[5].value = "午餐 🍜  饺子";
    s.show(entry);
    s.scene->setSafeAreaInsets({24, 0, 490, 0});
    s.advance();
    const auto field = s.ledger.textRect("note");
    require(field && field->size.width > 150 && field->size.height >= 22,
            "note field must have a visible editing target");
    const auto action = s.node("save").bounds;
    require(field->origin.y + field->size.height < action.origin.y, "keyboard pushes field under commit");
    require(action.origin.y + action.size.height < 434, "keyboard covers commit");
    s.scene->setBounds({0, 0, 740, 360});
    s.window->setFrame(s.scene->layer()->bounds());
    s.scene->setSafeAreaInsets({20, 0, 196, 0});
    s.advance();
    require(s.ledger.textRect("note").has_value(), "landscape keyboard covered the active field");
    s.scene->setBounds({0, 0, 411, 924});
    s.window->setFrame(s.scene->layer()->bounds());
    s.ledger.focus("");
    s.scene->setSafeAreaInsets({24, 0, 48, 0});
    s.advance();
    require(s.node("amount").bounds.origin.y > 115, "keyboard offset not restored");
}

void predictiveBack() {
    using Phase = GlassLedger::BackPhase;
    Scene s;
    auto &ledger = s.ledger;
    const auto root = ledger.root();
    const auto back = [&](Phase phase, double progress = 0., bool right = false) {
        return ledger.predictiveBack(phase, progress, right);
    };
    const auto completed = [&] {
        require(!ledger.hasPredictiveBack() && s.events.size() == 1 && s.events[0].key == "back" &&
                    s.events[0].value == "predictive",
                "Android completion must emit exactly one model pop");
        s.events.clear();
    };
    const auto checkTitleMotion = [&] {
        const auto nav = std::dynamic_pointer_cast<NavigationController>(root);
        const auto bar = nav->navigationBar();
        const auto coordinator = nav->transitionCoordinator();
        const auto context = coordinator ? coordinator->context() : nullptr;
        require(context && !bar->isRightToLeft(), "back motion changed the bar's layout direction");
        // UiUi keeps the two title wrappers under a shared, stationary toolbar.
        // Check their content AND clip extents against the moving page cards.
        std::vector<std::shared_ptr<View>> clips;
        for (const auto &group : bar->subviews())
            if (group->layer()->name() == "NavigationBarUnderGlassContainer")
                for (const auto &view : group->subviews())
                    if (view->layer()->name() == "NavigationTitleClippingView")
                        clips.push_back(view);
        require(clips.size() == 2, "expected two moving navigation titles");
        const auto x = [&](const std::shared_ptr<View> &view) {
            const auto origin = view->convertDrawnPointToView(view->bounds().origin, s.window);
            require(origin.has_value(), "detached title or card during predictive pop");
            return origin->x;
        };
        const auto source = x(context->viewForKey(TransitionKey::From));
        const auto parent = x(context->viewForKey(TransitionKey::To));
        require(std::abs(x(clips[0]->subviews().front()) - source) < 1 &&
                    std::abs(x(clips[1]->subviews().front()) - parent) < 1,
                "title moved opposite its page during Android back");
        const auto edge = [](const auto &clip) { return clip->bounds().size.width; };
        const auto seam = source < parent ? x(clips[0]) + edge(clips[0]) - x(clips[1])
                                          : x(clips[1]) + edge(clips[1]) - x(clips[0]);
        require(std::abs(seam) < 1, "title clips left a gap or overlapped");
    };
    s.show(quick());
    require(!back(Phase::Start), "root gesture must stay with Android");
    Page detail{{"page", "account", "账户", "0", "", "", "", "push", "", {"1", "0"}},
                {{"line", "open", "账户明细", "人民币", "余额 0.00", "Card", "normal", "tap", "group"}}};
    s.show(detail);
    const auto original = s.node("open").bounds;
    for (const bool right : {false, true}) {
        require(back(Phase::Start, 0, right) && back(Phase::Progress, .57), "missing Android preview");
        s.advance();
        s.validateComposition();
        const auto transition = root->transitionCoordinator();
        const auto context = transition ? transition->context() : nullptr;
        require(context && context->isInteractive() && context->operation() == TransitionOperation::Pop &&
                    context->percentComplete() == .57 && ledger.nodes().empty() && !ledger.reconcile(),
                "the real UiUi pop must follow, pause, and hide transient hit targets");
        const auto from = context->viewForKey(TransitionKey::From);
        const auto to = context->viewForKey(TransitionKey::To);
        const auto origin = from->convertDrawnPointToView({0, 0}, s.window);
        const auto parent = to->convertDrawnPointToView({0, 0}, s.window);
        require(origin && parent && (right ? -origin->x : origin->x) > 200 &&
                    std::abs(origin->x) < 260 && origin->x * parent->x < 0,
                "drag from either edge must reveal a parallax parent on that side");
        checkTitleMotion();
        require(back(Phase::Progress, .22), "reversing drag was ignored");
        s.advance();
        const auto reversed = from->convertDrawnPointToView({0, 0}, s.window);
        require(reversed && std::abs(reversed->x) < 100, "drag cannot be scrubbed backwards");
        require(back(Phase::Cancel), "failed to cancel Android preview");
        s.advance(4);
        checkTitleMotion();
        s.advance(90);
        s.validateComposition();
        require(s.events.empty() && s.node("open").bounds == original && !ledger.hasPredictiveBack(),
                "cancel must restore the same content and issue no pop");
        s.checkButtonIcon("back");
    }

    const auto slot = s.node("back").bounds;
    const ipr::Point center{slot.origin.x + slot.size.width / 2, slot.origin.y + slot.size.height / 2};
    s.sample(PointerPhase::Began, center);
    s.advance(25);
    s.sample(PointerPhase::Ended, center);
    s.advance(96);
    require(!back(Phase::Start) && !back(Phase::Cancel) && back(Phase::Commit),
            "a history menu must own Back without an underlying page preview");
    s.advance(96);
    require(s.events.size() == 1 && s.events[0].value == "predictiveMenu" &&
                s.node("open").bounds == original,
            "hardware Back through the history menu popped an extra page");
    s.events.clear();
    s.checkButtonIcon("back");

    // The OS can claim the edge after UiUi has already seen a short pan.
    s.sample(PointerPhase::Began, {2, 450});
    s.sample(PointerPhase::Moved, {56, 451});
    s.sample(PointerPhase::Moved, {120, 451});
    s.sample(PointerPhase::Cancelled, {120, 451});
    require(back(Phase::Start, .22) && back(Phase::Cancel) && back(Phase::Start, .32, true),
            "cancelled local pan or quick reentry blocked the system");
    require(back(Phase::Commit) && !back(Phase::Commit) && s.events.empty(),
            "Android pop must commit only at the end of the spring");
    s.advance(4);
    checkTitleMotion();
    s.advance(100);
    completed();
    s.show(quick());

    Page editor{{"page", "details", "明细", "0", "", "", "", "modal", "", {"1", "0"}},
                {{"line", "filter", "筛选", "", "", "", "", "tap"}}};
    s.show(editor);
    const auto sheet = root->presentedViewController();
    require(sheet && back(Phase::Start) && back(Phase::Progress, .5), "missing sheet drag");
    s.advance();
    const auto y = sheet->view()->convertDrawnPointToView({0, 0}, s.window);
    require(y && y->y > 170 && y->y < 770, "sheet dismissal skipped intermediate positions");
    back(Phase::Cancel);
    s.advance(96);
    require(s.events.empty() && root->presentedViewController() == sheet &&
                s.node("filter").bounds.size.height > 0,
            "cancel lost the original sheet");
    auto picker = editor;
    picker.header.key = "details/overlay";
    picker.header.title = "币种";
    picker.header.extras[1] = "1";
    picker.rows = {{"line", "CNY", "人民币", "CNY", "", "", "", "tap,plain"}};
    s.show(picker);
    require(back(Phase::Start, .4) && back(Phase::Commit), "nested picker pop refused");
    s.advance(100);
    completed();
    s.show(editor);
    require(root->presentedViewController() == sheet && back(Phase::Start, .4) && back(Phase::Commit),
            "sheet should remain reachable after a nested pop");
    s.advance(100);
    completed();
    require(!root->presentedViewController(), "committed sheet left a translucent layer");
    s.show(quick());
    for (auto flags : {"modal,guard", "modal,saving"}) {
        editor.header.flags = flags;
        s.show(editor);
        require(!back(Phase::Start) && !back(Phase::Commit), "Android skipped the editor guard");
    }
    s.show(quick());
    detail.reduceMotion = true;
    s.show(detail);
    require(!back(Phase::Start) && !back(Phase::Commit), "reduced motion started a preview");
    detail.reduceMotion = false;
    s.show(detail);
    require(back(Phase::Start, .5), "missing preview before replacement");
    s.show(quick());
    require(s.events.empty() && !ledger.hasPredictiveBack() && s.node("amount").bounds.size.width > 0,
            "model change during preview must cancel and take precedence");

    // Route strings and titles can match across two different destinations.
    // The Android surface identity in header.detail distinguishes them while
    // the committed spring is still running.
    detail.header.detail = "101";
    s.show(detail);
    require(back(Phase::Start, .3) && back(Phase::Commit), "missing preview before replacement commit");
    auto replacement = detail;
    replacement.header.detail = "102";
    replacement.rows.front().key = "different";
    s.show(replacement);
    require(!ledger.hasPredictiveBack() && s.events.size() == 1 && s.events[0].value == "predictiveMenu" &&
                s.node("different").bounds.size.width > 0,
            "settling an old back discarded or popped a same-route replacement");
    s.events.clear();
    require(back(Phase::Start, 1) && back(Phase::Commit), "fully scrubbed pop failed to settle");
    s.advance(96);
    completed();
    s.show(quick());

    Scene restored;
    detail.header.extras[0] = "2";
    restored.show(detail);
    require(!restored.ledger.predictiveBack(Phase::Start), "recreated stack previewed an empty parent");
}

void stackedPages(Scene &s) {
    Page detail{{"page", "account", "账户", "0", "", "", "", "push", "", {"1", "0"}},
                {{"line", "open", "账户明细", "人民币", "余额 0.00", "Card", "normal", "tap", "group"}}};
    s.ledger.update(detail);
    s.advance(5);
    auto root = s.ledger.root();
    auto transition = root->transitionCoordinator();
    require(transition && transition->context(), "push must expose an intermediate frame");
    auto destination = transition->context()->viewForKey(TransitionKey::To);
    const auto offset = destination->convertDrawnPointToView({0, 0}, s.window);
    require(offset && offset->x > 0 && offset->x < 411, "whole destination should move on push");
    s.advance(91);
    s.checkButtonIcon("back");
    require(!s.ledger.reconcile(), "stationary push must not keep requesting frames");
    s.tap("open");
    s.events.clear();
    s.sample(PointerPhase::Began, {2, 450});
    s.sample(PointerPhase::Moved, {56, 451});
    s.sample(PointerPhase::Moved, {130, 452});
    auto gesture = root->transitionCoordinator();
    require(gesture && gesture->context() && gesture->context()->isInteractive(),
            "content swipe must drive a real pop");
    auto distance = gesture->context()->percentComplete();
    require(distance > 0 && distance < 1, "swipe must expose partial progress");
    s.sample(PointerPhase::Cancelled, {130, 452});
    s.advance(100);
    require(s.events.empty(), "cancelled pop must not change the model");
    require(s.node("open").bounds.size.height > 44, "cancelled pop must restore detail");
    s.checkButtonIcon("back");
    s.tap("back");
    s.show(quick());
    require(s.node("direction", "0").bounds.size.width > 100, "pop did not return to quick entry");
    s.show(detail);
    s.events.clear();
    s.sample(PointerPhase::Began, {35, 350});
    s.sample(PointerPhase::Moved, {106, 351});
    s.sample(PointerPhase::Moved, {290, 354});
    s.sample(PointerPhase::Ended, {364, 356});
    s.advance(100);
    require(s.events.size() == 1 && s.events.front().key == "back", "completed swipe must emit a single pop");
    s.show(quick());

    Page modal{{"page", "edit", "添加账户", "0", "", "", "", "modal", "", {"1", "0"}},
               {{"input", "name", "名称", "", "请填写", "", "", "tap", "g"},
                {"toggle", "visible", "加入统计", "1", "", "", "", "tap", "g"},
                {"segment", "kind", "", "0", "", "", "", "tap", "g", {"活期", "定期"}},
                {"segment", "step", "", "-1", "", "", "", "tap", "", {"上月", "本月", "下月"}}}};
    s.show(modal);
    auto presentation = s.ledger.root()->presentedViewController()->sheetPresentationController();
    require(presentation && !presentation->prefersGrabberVisible() && presentation->detents().size() == 1,
            "a single-height editor must not advertise a size handle");
    checkSheetHeader(s, "name");
    s.checkButtonIcon("back");
    s.tap("name");
    s.tap("visible");
    s.tap("kind", "1");
    s.tap("step", "2");
    s.tap("step", "2");
    auto picker = modal;
    picker.header.extras[1] = "1";
    picker.header.key = "edit/overlay";
    picker.header.title = "币种";
    picker.rows = {{"line", "CNY", "人民币", "CNY", "", "", "", "tap,plain"}};
    s.show(picker);
    checkSheetHeader(s, "CNY");
    s.checkButtonIcon("back");
    s.tap("CNY");
    s.tap("back");
    s.show(modal);
    checkSheetHeader(s, "name");
    s.tap("back");
    s.show(quick());
    s.tap("amount");

    Scene restored;
    restored.show(picker);
    restored.show(picker);
    // Android can recreate the native window while the picker is still open.
    const auto nav = std::dynamic_pointer_cast<NavigationController>(restored.ledger.root());
    const auto parent = nav->topViewController()->view();
    require(parent->backgroundColor().components(parent->traitCollection()).alpha > .99,
            "restored sheet has no backdrop under the status bar");
    std::shared_ptr<ScrollView> viewport;
    for (const auto &child : parent->subviews())
        if (auto scroll = std::dynamic_pointer_cast<ScrollView>(child))
            viewport = scroll;
    require(viewport && viewport->bounds().size.height > 0, "restored sheet has no parent viewport");
    const auto top = viewport->convertPointToView({0, 0}, parent);
    require(top && top->y >= parent->safeAreaInsets().top && viewport->topEdgeEffect().isHidden(),
            "navigation effect overlaps returning content");
    auto sheet =
        std::dynamic_pointer_cast<NavigationController>(restored.ledger.root()->presentedViewController());
    require(sheet && sheet->viewControllers().size() == 1, "restoration pushed a duplicate picker");
    restored.show(modal);
    restored.show(picker);
    require(sheet->isModalInPresentation() && sheet->viewControllers().size() == 2, "picker guard missing");
    restored.show(modal);
    checkSheetHeader(restored, "name");
    restored.show(quick());

    Page editor{{"page", "detail", "详细记账", "0", "", "", "", "modal", "", {"1", "0"}},
                {{"segment", "type", "", "0", "", "", "", "tap", "", {"支出", "收入", "转账"}},
                 {"input", "amount", "金额", "", "CNY", "", "", "tap,decimal", "g"},
                 {"sticky", "save", "保存", "", "", "", "blue", "tap"}}};
    editor.scale = 1.5;
    editor.reduceMotion = true;
    restored.show(editor);
    checkSheetHeader(restored, "type", "0");
    restored.scene->setSafeAreaInsets({44, 0, 390, 0});
    restored.advance(60);
    checkSheetHeader(restored, "type", "0");
    restored.tap("back");
}

void recordTools() {
    using MenuView = detail::contextMenu::ContextMenuView;
    Scene s;
    Page book{{"page", "book", "记录", "2", "", "", "", "root", "", {"0", "0"}},
              {{"top", "more", "更多操作", "", "", "More", "", "tap"},
               {"top", "search", "搜索流水", "", "", "Search", "", "tap"},
               {"period", "month", "2026年12月", "", "", "", "", "tap", "", {"上月", "本月", "下月"}},
               {"segment", "type", "", "0", "", "", "", "tap", "", {"全部", "支出", "收入", "转账", "退款"}},
               {"line", "row", "午餐", "15.00", "", "Food", "", "tap"}}};
    Page commands{{"page", "book/overlay", "更多操作", "2", "", "", "", "root,commands", "", {"0", "1", "more"}},
                  {{"line", "filter", "筛选流水", "", "", "Filter", "", "tap,command,plain"},
                   {"line", "sort", "排序方式", "", "最新在前", "Sort", "", "tap,command,plain,divider,submenu"},
                   {"line", "new", "最新在前", "✓", "", "", "", "tap,command,plain,option,selected"},
                   {"line", "old", "最早在前", "", "", "", "", "tap,command,plain,option"},
                   {"line", "group", "按日期分组", "✓", "", "Bars", "", "tap,command,plain,selected"},
                   {"line", "all", "查看全部日期", "", "", "Calendar", "", "tap,command,plain,divider"},
                   {"line", "hide", "隐藏金额", "", "", "Hide", "", "tap,command,plain"}}};
    const auto currentMenu = [&]() -> std::shared_ptr<MenuView> {
        for (const auto &v : s.window->subviews())
            if (auto menu = std::dynamic_pointer_cast<MenuView>(v))
                return menu;
        return {};
    };
    const auto activate = [&](std::string key, int frames = 2) {
        const auto rect = s.node(key, key == "back" ? "" : "command").bounds;
        const ipr::Point center{rect.origin.x + rect.size.width / 2, rect.origin.y + rect.size.height / 2};
        s.events.clear();
        s.sample(PointerPhase::Began, center, frames);
        s.sample(PointerPhase::Ended, center, frames);
    };
    s.show(book);
    s.checkButtonIcon("more");
    s.checkButtonIcon("search");
    const auto source = s.node("more").bounds;
    const auto search = s.node("search").bounds;
    require(source.size.width >= 44 && search.origin.x + search.size.width <= source.origin.x,
            "more and search overlap");
    const int baseline = visibleGlass(s.window);
    const auto nav = std::dynamic_pointer_cast<NavigationController>(s.ledger.root());
    const auto body = nav->topViewController()->view();
    require(!retainedOutput(body), "idle records page retained an offscreen surface");
    // Measure real UiUi presentation progress from its first timestamp.
    // A synthetic 60 Hz head start or a scaled delta fails on both paths.
    const auto &settings = detail::morph::MorphAnimationSettings::standard();
    const auto opening = settings.spring(settings.mainEjectSpring);
    const auto closing = settings.spring(settings.mainAbsorbSpring);
    for (const int hz : {60, 90, 120}) {
        const double interval = 1. / hz;
        s.events.clear();
        s.ledger.update(commands);
        s.advance(1, interval);
        const auto live = currentMenu();
        require(live && live->presentationProgress() == 0, "menu skipped the button on its first frame");
        s.advance(hz / 10, interval);
        require(std::abs(live->presentationProgress() - opening.value(1, .1)) < .002,
                "records menu ran ahead of the UiUi opening spring");
        const auto backdrop = retainedOutput(body);
        require(backdrop && !body->layer()->compositesInParent(), "records were drawn twice under the menu");
        s.validateComposition(backdrop);
        const auto revision = backdrop->updateRevision();
        s.advance(hz / 2, interval);
        require(backdrop->updateRevision() == revision, "menu morph kept invalidating the records backdrop");
        s.validateComposition(backdrop, true);
        body->layer()->setNeedsRedraw();
        require(backdrop->updateRevision() > revision, "records update failed to refresh the menu backdrop");
        s.validateComposition(backdrop);
        require(live->isPresented(), "menu still waiting for invisible portals");
        activate("back", 0);
        s.ledger.update(book);
        s.advance(1, interval);
        require(!retainedOutput(body) && body->layer()->compositesInParent(),
                "menu kept the page capture after cancellation");
        require(!s.ledger.hasPendingPage() && s.node("search").bounds == search,
                "cancellation queued the records page behind its glass");
        require(currentMenu() == live && live->isDismissing() && live->presentationProgress() == 1,
                "first frame of dismissal jumped away from the menu");
        s.advance(hz / 10, interval);
        require(std::abs(live->presentationProgress() - (1 - closing.value(1, .1))) < .002,
                "records menu ran ahead of the UiUi closing spring");
        s.advance(hz / 2, interval);
        require(!currentMenu() && s.events.size() == 1 && s.events[0].key == "back",
                "dismissal did not return to the button exactly once");
    }
    s.tap("month", "0", true);
    s.tap("type", "2");
    s.tap("more");
    s.events.clear();
    s.ledger.update(commands);
    s.advance(6);
    const auto menu = currentMenu();
    require(menu && menu->morphGlassView() && menu->presentationProgress() > 0 &&
                menu->presentationProgress() < 1, "records did not grow out of a live UiUi glass menu");
    require(s.ledger.nodes().empty(), "moving menu exposed stale actions");
    s.validateComposition();
    s.advance(30);
    require(menu->isPresented() && s.events.empty(), "menu unready after 600ms or spurious action");
    for (const auto &r : commands.rows)
        if (!r.has("option"))
            require(s.node(r.key, "command").bounds.size.height >= 43.9, "command touch area too small");
    require(s.node("sort", "command").bounds.size.height > s.node("hide", "command").bounds.size.height,
            "command subtitle was not measured");
    require(!s.ledger.activateCommand("old"), "a hidden sort option accepted a stale accessibility click");
    activate("sort");
    s.advance(86);
    require(s.events.empty() && menu->submenuDepth() == 1 &&
                s.node("back", "submenu").bounds.size.width > 0 &&
                s.node("old", "command").bounds.size.height >= 43.9,
            "sort did not open an accessible native submenu");
    require(s.ledger.predictiveBack(GlassLedger::BackPhase::Commit), "back missed the sort submenu");
    s.advance(86);
    require(s.events.size() == 1 && s.events.front().value == "predictiveMenu" &&
                menu->submenuDepth() == 0 && !menu->isDismissing(), "back closed the whole menu");
    s.events.clear();
    require(s.ledger.activateCommand("sort"), "accessibility activation missed the submenu");
    s.advance(86);
    require(!s.ledger.activateCommand("hide"), "a hidden root command was activated");
    activate("old");
    require(s.events.empty() && menu->isDismissing(), "command fired before the glass returned");
    s.advance(8);
    require(currentMenu() && s.events.empty(), "a selection escaped through a moving menu");
    s.advance(22);
    require(!currentMenu() && s.events.size() == 1 && s.events[0].key == "old",
            "records menu dispatched the wrong command");
    s.show(book);
    require(visibleGlass(s.window) == baseline, "record menu left a duplicate glass layer");
    s.tap("search");
    s.tap("more");
    s.show(commands);
    activate("back", 0);
    require(currentMenu() && currentMenu()->isDismissing() &&
                s.events.size() == 1 && s.events[0].key == "back",
            "outside tap must only dismiss the menu");
    // Start an actual second gesture before the return animation finishes.
    s.ledger.update(book);
    const ipr::Point target{search.origin.x + search.size.width / 2, search.origin.y + search.size.height / 2};
    s.sample(PointerPhase::Began, target, 0);
    s.sample(PointerPhase::Ended, target, 0);
    require(s.events.size() == 2 && s.events[1].key == "search",
            "closing menu ate the next search tap");
    s.advance(1);
    require(currentMenu() && !s.ledger.hasPendingPage(), "search had to wait for the glass to land");
    s.advance(30);
    require(!currentMenu() && s.events.size() == 2 && visibleGlass(s.window) == baseline,
            "late outside tap, shield or duplicate command after menu dismissal");
    s.events.clear();
    s.ledger.update(commands);
    s.advance(5);
    s.ledger.update(book);
    // Android queues pointer samples independently from display ticks. A slow
    // frame can leave both halves of a new tap queued behind the model change.
    s.sample(PointerPhase::Began, target, 0);
    s.sample(PointerPhase::Ended, target, 0);
    require(s.events.size() == 1 && s.events.front().key == "search",
            "system back while opening the menu swallowed the next tap");
    s.advance(90);
    require(!currentMenu() && s.events.size() == 1 && visibleGlass(s.window) == baseline,
            "system back during menu animation left glass or emitted a late action");
    s.show(commands);
    activate("back");
    s.ledger.update(book);
    s.advance(5);
    const ipr::Point more{source.origin.x + source.size.width / 2, source.origin.y + source.size.height / 2};
    s.sample(PointerPhase::Began, more);
    s.sample(PointerPhase::Ended, more);
    require(s.events.size() == 2 && s.events.back().key == "more", "menu could not be reopened while closing");
    const auto returning = currentMenu();
    require(returning && returning->isDismissing(), "missing mid-dismissal state");
    const auto progress = returning->presentationProgress();
    s.ledger.update(commands);
    s.advance(1);
    require(currentMenu() == returning && !returning->isDismissing() && !returning->isPresented() &&
                std::abs(returning->presentationProgress() - progress) < .12,
            "reopening must retarget the live portal in one frame");
    s.advance(36);
    require(currentMenu() && currentMenu()->isPresented() && s.events.size() == 2,
            "dismissal of the previous menu closed its replacement");
    activate("group");
    s.advance(30);
    require(!currentMenu() && s.events.size() == 1 && s.events.front().key == "group",
            "reopened menu swallowed a selection or fired it twice");
    s.show(book);
    s.show(commands);
    activate("back", 0);
    s.ledger.update(book);
    s.advance(4);
    require(currentMenu() && !s.ledger.predictiveBack(GlassLedger::BackPhase::Commit),
            "the departing toolbar claimed Back as a history menu");
    s.ledger.update(quick());
    s.advance(1);
    require(!currentMenu() && !s.ledger.hasPendingPage(), "menu outlived its source tab");
    s.show(book);
    require(s.node("more").bounds == source && visibleGlass(s.window) == baseline,
            "returning to records left a hidden button or duplicate glass");
    s.tap("more");
    commands.reduceMotion = true;
    s.ledger.update(commands);
    s.advance(3);
    require(!retainedOutput(body), "reduced motion unnecessarily captured the records page");
    require(currentMenu() && currentMenu()->isPresented(), "reduced motion did not skip the menu morph");
    require(s.node("new", "command").bounds.size.height >= 43.9, "reduced motion hid the sort options");
    s.show(book);
    s.tap("row");
    commands.highContrast = true;
    s.show(commands);
    require(!currentMenu() && s.node("new").bounds.size.height >= 44,
            "high contrast did not preserve inline sort choices");
    s.tap("old");
    s.show(book);
    s.scene->setBounds({0, 0, 320, 520});
    s.window->setFrame(s.scene->layer()->bounds());
    s.scene->setSafeAreaInsets({24, 0, 36, 0});
    book.scale = commands.scale = 1.8;
    commands.highContrast = commands.reduceMotion = false;
    s.show(book);
    const auto previous = s.node("month", "0").bounds;
    const auto next = s.node("month", "2").bounds;
    require(previous.size.width >= 44 && previous.origin.x + previous.size.width <= next.origin.x &&
                next.origin.x + next.size.width <= s.node("month", "1").bounds.origin.x,
            "large text caused month buttons to overlap");
    s.tap("more");
    s.show(commands);
    require(currentMenu() != nullptr, "narrow window lost the glass menu");
    if (s.ledger.activateCommand("sort"))
        s.advance(96);
    for (const auto &id : {"new", "old"}) {
        const auto r = s.node(id, "command").bounds;
        require(r.origin.y >= 24 && r.origin.y + r.size.height <= 484.1 && r.size.height >= 43.9,
                "large-text sort option outside the safe area");
    }
    activate("old");
    s.advance(30);
    require(!currentMenu() && s.events.size() == 1 && s.events[0].key == "old",
            "large-text sort action unreachable or unnecessarily delayed");
    s.show(book);
}

void periods(Scene &s) {
    const Row summary{"balance", "balance", "本月结余 · CNY",     "1,200.00", "隐藏金额", "Eye", "",
                      "tap",     "",        {"1,250.00", "50.00"}};
    const Row months{"period", "month", "2026年12月", "", "", "", "", "tap", "", {"上月", "本月", "下月"}};
    Page history{{"page", "book", "记录", "2", "", "", "", "root", "", {"0", "0"}},
                 {{"top", "search", "搜索", "", "", "Search", "", "tap"},
                  {"top", "filter", "筛选", "", "", "Filter", "", "tap"},
                  summary,
                  months,
                  {"section", "today", "今天"},
                  {"line", "in", "工资", "+1,250.00 CNY", "现金", "Clock", "green", "tap", "today"},
                  {"line", "out", "午餐", "-50.00 CNY", "现金", "Food", "red", "tap", "today"}}};
    s.show(history);
    s.checkButtonIcon("search");
    s.checkButtonIcon("filter");
    s.tap("month", "0");
    s.tap("month", "0");
    s.tap("month", "1");
    s.tap("month", "2");
    s.tap("balance");
    s.tap("out");
    Page report{{"page", "report", "统计", "1", "", "", "", "root", "", {"0", "0"}},
                {{"top", "detail", "期间明细", "", "", "Bars", "", "tap"},
                 {"segment", "period", "", "2", "", "", "", "tap", "", {"日", "周", "月", "年", "自选"}},
                 months,
                 summary,
                 {"segment", "direction", "", "0", "", "", "", "tap", "", {"支出", "收入"}},
                 {"chart", "chart", "支出趋势", "", "", "", "blue", "", "", {"1", "50", "2", "0"}}}};
    rapidSections(s, report, history);
    s.show(report);
    s.checkButtonIcon("detail");
    s.tap("period", "1");
    report.rows[1].value = "1";
    s.show(report);
    s.tap("direction", "1");
    report.rows[4].value = "1";
    report.dark = true;
    auto traits = s.scene->traitCollection();
    traits.userInterfaceStyle = UserInterfaceStyle::Dark;
    s.scene->setTraitCollection(traits);
    s.show(report);
    s.tap("month", "2");
    s.tap("direction", "0");
    traits.userInterfaceStyle = UserInterfaceStyle::Light;
    s.scene->setTraitCollection(traits);
    s.show(quick());
}

void longList(Scene &s) {
    Page list{{"page", "book", "记录", "2", "", "", "", "root", "", {"0", "0", "", "scope1"}}, {}};
    list.reduceMotion = true;
    for (int i = 0; i < 200; ++i)
        list.rows.push_back({"line", "row" + std::to_string(i), "午餐", "25.00 CNY", "餐饮 · 默认账户",
                             "Food", "red", "tap", "history"});
    s.show(list);
    require(s.ledger.nodes().size() < 30, "offscreen rows should not be accessibility targets");
    s.tap("row0");
    require(s.ledger.scroll(true), "long list must scroll");
    s.advance();
    auto before = s.ledger.nodes();
    list.rows.back().value = "26.00 CNY";
    s.show(list);
    for (const auto &n : before) {
        if (n.key.starts_with("row")) {
            const auto after = s.node(n.key).bounds;
            require(std::abs(after.origin.y - n.bounds.origin.y) < .5, "sync moved scroll position");
        }
    }
    int steps = 0;
    while (s.ledger.scroll(true)) {
        s.advance();
        require(++steps < 100, "unbounded scroll");
    }
    s.tap("row199");
    auto other = quick();
    other.reduceMotion = true;
    other.header.extras = list.header.extras;
    s.show(other);
    s.show(list);
    s.tap("row199");
    s.show(other);
    list.rows.back().key = "changed";
    s.show(list);
    s.tap("changed");
    s.show(other);
    list.header.extras[3] = "scope2";
    list.rows.back().key = "private";
    list.rows.back().value = "••••••";
    s.show(list);
    s.tap("private");
}

void retainedTabs() {
    Scene s;
    Page book{{"page", "book", "记录", "2", "", "", "", "root", "", {"0", "0", "", "1/false"}},
              {{"line", "old", "午餐", "", "", "", "", "tap"}}};
    Page report{{"page", "report", "统计", "1", "", "", "", "root", "", {"0", "0", "", "1/false"}},
                {{"line", "chart", "本月", "", "", "", "", "tap"}}};
    auto block = [&](const std::string &key) {
        const auto bounds = s.node(key).bounds;
        auto hit = s.window->hitTest({bounds.origin.x + bounds.size.width / 2,
                                      bounds.origin.y + bounds.size.height / 2});
        while (hit && !std::dynamic_pointer_cast<ScrollView>(hit->superview()))
            hit = hit->superview();
        require(bool(hit), "missing active tab content for " + key);
        return hit;
    };
    s.show(book);
    const auto first = block("old");
    s.show(report);
    require(first->isHidden() && first->superview(), "inactive tab did not retain its mounted block");
    for (auto &n : s.ledger.nodes())
        require(n.key != "old", "inactive tab exposed an accessibility target");
    s.tap("chart");
    s.show(book);
    require(first == block("old") && !first->isHidden(), "unchanged tab was recreated");
    s.tap("old");
    s.show(report);
    book.rows.front().key = "new";
    book.rows.front().title = "晚餐";
    s.show(book);
    require(!first->superview(), "a changed transaction kept its old view");
    s.tap("new");
    const auto updated = block("new");
    s.show(report);
    s.ledger.trimMemory();
    require(!updated->superview(), "inactive content survived memory pressure");
    s.tap("chart");
    s.show(book);
    const auto restored = block("new");
    s.show(report);
    report.header.extras[3] = "1/true";
    s.show(report);
    require(!restored->superview(), "masking did not discard another tab's unmasked data");

    book.header.extras[3] = report.header.extras[3];
    book.rows.front().flags = "tap,secure";
    s.show(book);
    const auto secure = block("new");
    s.show(report);
    require(!secure->superview(), "secure content was retained");
    const auto other = block("chart");
    book.header.extras[3] = "2/true";
    s.show(book);
    require(!other->superview(), "a book switch left old mounted content");
}

void scrollWindow() {
    Scene s;
    Page list{{"page", "book", "记录", "2", "", "", "", "root", "", {"0", "0"}}, {}};
    list.reduceMotion = true;
    for (int i = 0; i < 48; ++i)
        list.rows.push_back({"line", "item" + std::to_string(i), "午餐", "", "", "", "", "tap"});
    s.show(list);
    const auto nav = std::dynamic_pointer_cast<NavigationController>(s.ledger.root());
    std::shared_ptr<ScrollView> scroll;
    for (const auto &child : nav->topViewController()->view()->subviews())
        if (auto viewport = std::dynamic_pointer_cast<ScrollView>(child))
            scroll = viewport;
    require(scroll != nullptr, "missing history viewport");
    require(!scroll->topEdgeEffect().isHidden() &&
                scroll->topEdgeEffect().style() == ScrollEdgeEffectStyle::Automatic &&
                scroll->minimumContentOffset().y < -24 &&
                std::abs(scroll->contentOffset().y - scroll->minimumContentOffset().y) < .5,
            "history did not reserve the navigation area for its native scroll edge");
    std::shared_ptr<uiui::detail::ScrollEdgeEffectView> edge;
    for (const auto &view : scroll->allSubviews())
        if (auto candidate = std::dynamic_pointer_cast<uiui::detail::ScrollEdgeEffectView>(view)) {
            require(!edge, "duplicate scroll edge effect");
            edge = candidate;
        }
    require(edge && edge->alpha() < .01, "navigation was tinted before the first scroll");
    auto block = [&](const std::string &key) {
        const auto r = s.node(key).bounds;
        auto view = s.window->hitTest({r.origin.x + r.size.width / 2, r.origin.y + r.size.height / 2});
        while (view && view->superview() != scroll)
            view = view->superview();
        require(view != nullptr, "missing mounted block for " + key);
        return view;
    };
    const auto first = block("item0");
    const auto before = s.node("item0").bounds.origin.y;
    scroll->setContentOffset({0, scroll->minimumContentOffset().y + 3}, false);
    s.advance();
    require(block("item0") == first && std::abs(s.node("item0").bounds.origin.y - before + 3) < .5,
            "small scroll remounted a block or left stale accessibility bounds");
    const auto depth = first->center().y + first->bounds().size.height / 2 + 2;
    scroll->setContentOffset({0, scroll->minimumContentOffset().y + depth}, false);
    s.advance(48);
    s.validateComposition();
    require(edge->alpha() > .99, "missing edge tint at offset " + std::to_string(scroll->contentOffset().y) +
                ", alpha " + std::to_string(edge->alpha()) + ", inset " +
                std::to_string(scroll->adjustedContentInset().top_) + ", height " +
                std::to_string(edge->bounds().size.height));
    require(first->superview() == scroll, "unmounted the content behind the navigation bar");
    require(scroll->hitTest(first->center()) == scroll,
            "a blurred row could be activated through the navigation bar");
    for (const auto &node : s.ledger.nodes())
        if (node.key.starts_with("item"))
            require(node.key != "item0" && node.bounds.origin.y >= -scroll->minimumContentOffset().y - .5,
                    "an obscured row was exposed to accessibility");
    s.tap("item1");
    list.highContrast = true;
    s.show(list);
    require(scroll->topEdgeEffect().isHidden() && edge->alpha() < .01,
            "high contrast should separate the navigation bar from the list");
    list.highContrast = false;
    s.show(list);
    require(edge->alpha() > .99, "turning off high contrast lost the scrolled edge");
    scroll->setContentOffset({0, scroll->maximumContentOffset().y}, false);
    s.advance();
    require(!first->superview(), "jump retained the leading block");
    const auto last = block("item47");
    s.tap("item47");
    scroll->setContentOffset(scroll->minimumContentOffset(), false);
    s.advance();
    require(!last->superview() && edge->alpha() < .01 &&
                std::abs(s.node("item0").bounds.origin.y - before) < .5,
            "return to top retained stale content or the navigation tint");
    list.rows.resize(3);
    s.show(list);
    const auto second = block("item1");
    const auto y = s.node("item1").bounds.origin.y;
    list.rows[0] = {"input", "edit", "备注", "", "", "", "", "tap,note"};
    s.show(list);
    require(block("item1") == second && s.node("item1").bounds.origin.y > y,
            "reflow did not reposition a retained block");
    s.ledger.focus("edit");
    s.advance();
    require(s.ledger.textRect("edit").has_value(), "focus lost the editor inside an unchanged range");
    s.ledger.focus("");
    s.advance();
    s.tap("edit");
    list.dark = true;
    list.rows[1].key = "replacement";
    s.show(list);
    require(!second->superview(), "appearance change retained a stale block");
    s.tap("replacement");
}

void sheetSteps() {
    Scene s;
    s.show(quick());
    Page form{{"page", "legacyReview", "核对列表", "0", "", "", "", "modal", "", {"2", "0"}},
              {{"line", "row", "待核对", "", "", "", "", "tap"}}};
    s.show(form);
    const auto sheet = std::dynamic_pointer_cast<NavigationController>(s.ledger.root()->presentedViewController());
    require(sheet != nullptr, "missing parent sheet");
    const auto parent = sheet->topViewController();
    auto child = form;
    child.header.flags = "modal,nested";
    child.header.title = "核对流水";
    child.rows = {{"line", "select", "发生日期", "", "", "", "", "tap"}};
    auto picker = child;
    picker.header.extras[1] = "1";
    picker.header.key += "/overlay";
    picker.header.title = "发生日期";
    picker.rows = {{"dateRange", "day", "2024年2月", "2024-02", "2024-02-01", "", "", "tap,single", "",
                    {"3", "29", "一二三四五六日", "2024-02-01", "2024-02-01"}}};
    auto transition = [&](Page next, bool push, size_t levels) {
        auto prior = sheet->topViewController();
        s.ledger.update(std::move(next));
        s.advance(5);
        auto destination = sheet->topViewController();
        require(prior != destination && sheet->isTransitioning(), "sheet step hard cut");
        const auto moving = (push ? destination : prior)->view()->convertDrawnPointToView({0, 0}, s.window);
        require(moving && moving->x > 1 && moving->x < 410, "missing sheet transition frame");
        s.validateComposition();
        s.advance(95);
        require(!sheet->isTransitioning() && sheet->viewControllers().size() == levels &&
                    sheet->viewControllers().front() == parent, "sheet stack reset");
    };
    transition(child, true, 2);
    transition(picker, true, 3);
    require(s.node("day", "today").bounds.size.width > 110, "missing single date shortcut");
    require(s.ledger.predictiveBack(GlassLedger::BackPhase::Start, .42), "nested pop blocked");
    s.advance(3);
    s.ledger.predictiveBack(GlassLedger::BackPhase::Cancel);
    s.advance(96);
    require(s.events.empty() && sheet->viewControllers().size() == 3, "cancelled picker lost its parent");
    transition(child, false, 2);
    transition(form, false, 1);
    require(s.events.empty() && !sheet->isModalInPresentation(), "step fired an extra back");
    {
        Scene restored;
        restored.show(quick());
        restored.ledger.update(picker, {form, child});
        restored.advance(110);
        auto nav = std::dynamic_pointer_cast<NavigationController>(
            restored.ledger.root()->presentedViewController());
        require(nav && nav->viewControllers().size() == 3, "lost covered sheet screens on recreation");
        require(restored.ledger.predictiveBack(GlassLedger::BackPhase::Start, .35),
                "restored picker could not preview its detail");
        restored.advance(4);
        restored.validateComposition();
        restored.ledger.predictiveBack(GlassLedger::BackPhase::Cancel);
        restored.advance(100);
        restored.show(child);
        require(restored.ledger.predictiveBack(GlassLedger::BackPhase::Start, .5),
                "restored detail could not preview the form");
        restored.ledger.predictiveBack(GlassLedger::BackPhase::Cancel);
        restored.advance(100);
        require(restored.events.empty() && nav->viewControllers().size() == 2,
                "cancel on a restored step lost its parent");
    }
    child.reduceMotion = true;
    s.ledger.update(child);
    s.advance(2);
    require(!sheet->isTransitioning() && sheet->viewControllers().size() == 2, "reduced motion ignored");
    s.show(quick());
}

void dateRangePicker() {
    Scene s;
    Page report{{"page", "report", "统计", "1", "", "", "", "root", "", {"0", "0"}},
                {{"segment", "period", "", "2", "", "", "", "tap,reportRange", "",
                  {"日", "周", "月", "年", "自选"}}}};
    s.show(report);
    const auto bounds = s.node("period", "4").bounds;
    auto hit = s.window->hitTest({bounds.origin.x + bounds.size.width / 2, bounds.origin.y + 20});
    while (hit && !std::dynamic_pointer_cast<SegmentedControl>(hit))
        hit = hit->superview();
    auto control = std::dynamic_pointer_cast<SegmentedControl>(hit);
    require(control && control->selectedSegmentIndex() == 2, "report range missing");
    s.tap("period", "4");
    require(control->selectedSegmentIndex() == 2, "opening a picker prematurely changed the report");
    s.tap("period", "4");
    report.rows[0].value = "4";
    s.show(report);
    require(control->selectedSegmentIndex() == 4, "applying a range did not update the report");
    s.tap("period", "4");
    Page range{{"page", "range", "自选期间", "1", "", "", "", "modal", "", {"1", "0"}},
               {{"segment", "ends", "", "0", "", "", "", "tap,dates", "", {"开始日  2月1日", "结束日  2月29日"}},
                {"dateRange", "days", "2024年2月", "2024-02", "2024-02-15", "", "", "tap", "",
                 {"3", "29", "一二三四五六日", "2024-02-01", "2024-02-29"}},
                {"sticky", "apply", "应用", "", "", "", "blue", "tap"}}};
    auto &days = range.rows[1];
    const auto picker = [&]() -> std::shared_ptr<PickerView> {
        const auto f = s.node("days", "year").bounds;
        auto hit = s.window->hitTest({f.origin.x + f.size.width / 2, f.origin.y + f.size.height / 2});
        for (; hit; hit = hit->superview())
            if (auto view = std::dynamic_pointer_cast<PickerView>(hit))
                return view;
        return {};
    };
    s.show(range);
    const auto glass = visibleGlass(s.window);
    s.tap("days", "day:2024-02-29", true);
    s.tap("days", "day:2024-02-10");
    days.extras[3] = "2024-02-10";
    range.rows[0].value = "1";
    range.rows[0].extras[0] = "开始日  2月10日";
    s.show(range);
    s.tap("ends", "0");
    s.tap("days", "seven");
    const auto next = s.node("days", "next").bounds;
    const ipr::Point point{next.origin.x + next.size.width / 2, next.origin.y + next.size.height / 2};
    const auto arrow = s.window->hitTest(point);
    s.events.clear();
    s.sample(PointerPhase::Began, point);
    s.advance(8);
    s.sample(PointerPhase::Ended, point);
    require(arrow && s.events.size() == 1 && s.events[0].value == "next", "calendar month control missed up");
    const auto february = days;
    days.title = "2024年3月";
    days.value = "2024-03";
    days.extras[0] = "4";
    days.extras[1] = "31";
    s.ledger.update(range);
    s.advance(4);
    require(s.window->hitTest(point) == arrow, "calendar detached the pressed arrow on month change");
    s.validateComposition();
    for (const auto &node : s.ledger.nodes())
        require(node.value.rfind("day:", 0) != 0, "moving calendar exposed stale date coordinates");
    s.node("days", "previous");
    days = february;
    s.show(range);
    s.tap("days", "day:2024-02-29");
    s.tap("days", "toggle");
    days.flags = "tap,wheels";
    s.show(range);
    auto wheels = picker();
    require(wheels && wheels->numberOfComponents() == 2 && wheels->numberOfRowsInComponent(0) == 301 &&
                wheels->selectedRowInComponent(0) == 124 && wheels->selectedRowInComponent(1) == 1,
            "calendar did not select the displayed year and month in UiUi");
    s.events.clear();
    days.title = "2025年1月";
    days.value = "2025-01";
    days.extras[0] = "2";
    days.extras[1] = "31";
    s.show(range);
    require(picker() == wheels && wheels->selectedRowInComponent(0) == 125 &&
                wheels->selectedRowInComponent(1) == 0 && s.events.empty(),
            "programmatic paging rebuilt the wheels or edited a draft");
    days.flags = "tap";
    s.show(range);
    require(!wheels->superview() && visibleGlass(s.window) == glass, "month change left a floating control");
    s.tap("days", "day:2025-01-31");
    s.scene->setBounds({0, 0, 320, 600});
    s.window->setFrame(s.scene->layer()->bounds());
    range.scale = 1.8;
    range.highContrast = range.reduceMotion = true;
    s.show(range);
    s.tap("days", "day:2025-01-01");
    s.tap("days", "previous");
    s.tap("days", "toggle");
    days.flags = "tap,wheels";
    s.show(range);
    require(picker() != nullptr, "narrow month picker missing");
    s.tap("apply");
}

void confirmationAlerts() {
    Scene s;
    const auto main = std::dynamic_pointer_cast<NavigationController>(s.ledger.root());
    const Row alert{"alert", "explain", "放弃这次输入？", "未保存的内容将被清除。", "放弃", "",
                    "danger", "", "", {"delete", "cancel", "取消"}};
    Page page{{"page", "settings", "设置", "3", "", "", "", "root", "", {"0", "0"}},
              {{"line", "edit", "账户", "", "", "", "", "tap"}}};
    s.show(page);
    const auto original = main->topViewController();
    Page request = page;
    request.rows.push_back(alert);
    s.show(request);
    auto presented = std::dynamic_pointer_cast<AlertController>(main->presentedViewController());
    require(presented && main->topViewController() == original &&
                presented->actions().at(1)->style() == AlertAction::Style::Destructive &&
                !presented->preferredAction(), "destructive confirmation was not a native warning");
    require(s.ledger.nodes().size() == 4 && !s.ledger.scroll(true), "underlying list exposed under alert");
    s.show(request);
    require(main->presentedViewController() == presented, "a repeated frame recreated the alert");
    s.tap("cancel");
    s.show(page);
    require(!main->presentedViewController() && main->topViewController() == original,
            "cancel replaced the page");
    s.tap("edit");

    Page sheet{{"page", "add", "详细记账", "3", "", "", "", "modal,guard", "", {"1", "0"}},
               {{"input", "amount", "金额", "12.35", "", "", "", "tap,decimal"}}};
    s.show(sheet);
    const auto editor = std::dynamic_pointer_cast<NavigationController>(main->presentedViewController());
    require(editor != nullptr, "missing editor");
    const auto base = editor->topViewController();
    auto pull = [&](double distance, PointerPhase phase) {
        const auto bar = s.node("back").bounds;
        const double y = bar.origin.y + bar.size.height / 2;
        s.events.clear();
        s.sample(PointerPhase::Began, {180, y});
        for (int i = 1; i <= 12; ++i)
            s.sample(PointerPhase::Moved, {180, y + i * distance / 12});
        s.advance(10);
        s.sample(phase, {180, y + distance});
        s.advance(80);
        require(main->presentedViewController() == editor, "sheet drag lost the editor");
    };
    pull(48, PointerPhase::Ended);
    require(s.events.empty(), "small drag requested a draft decision");
    pull(600, PointerPhase::Cancelled);
    require(s.events.empty(), "cancelled pan requested a draft decision");
    pull(600, PointerPhase::Ended);
    require(s.events.size() == 1 && s.events[0].key == "back", "drag bypassed the draft prompt");
    request = sheet;
    request.rows.push_back(alert);
    s.show(request);
    require(std::dynamic_pointer_cast<AlertController>(editor->presentedViewController()) &&
                editor->viewControllers().size() == 1, "confirmation pushed a second editor");
    s.events.clear();
    s.show(sheet); // system Back, without tapping an action
    require(!editor->presentedViewController() && editor->topViewController() == base && s.events.empty(),
            "back committed an action or closed the editor");
    s.tap("amount");
    request.rows.back().tone = "blue";
    request.rows.back().title = "保留这次输入？";
    request.rows.back().detail = "保留草稿";
    request.rows.back().extras = {"keep", "cancel", "继续编辑", "discard", "放弃草稿"};
    s.show(request);
    presented = std::dynamic_pointer_cast<AlertController>(editor->presentedViewController());
    require(presented && presented->actions().size() == 3 &&
                presented->preferredAction() == presented->actions()[1] &&
                presented->actions()[1]->style() == AlertAction::Style::Default &&
                presented->actions()[2]->style() == AlertAction::Style::Destructive &&
                s.ledger.nodes().size() == 5, "draft exit lost a native action or exposed the editor");
    s.tap("cancel");
    s.show(sheet);
    s.show(request);
    s.tap("discard");
    s.show(sheet);
    s.show(request);
    s.tap("keep");
    s.show(page);
    require(!main->presentedViewController(), "editor remained after confirming close");
    Scene recreated;
    recreated.show(request);
    recreated.tap("cancel");
    recreated.show(sheet);
    recreated.tap("amount");
}

void compactCalendar(Scene &s) {
    s.scene->setBounds({0, 0, 320, 600});
    s.window->setFrame(s.scene->layer()->bounds());
    Page report{{"page", "report", "统计", "1", "", "", "", "root", "", {"0", "0"}},
                {{"calendar",
                  "week",
                  "一二三四五六日",
                  "3",
                  "",
                  "",
                  "",
                  "tap",
                  "group",
                  {"", "1", "2·", "3", "4", "5", "6"}},
                 {"chart", "chart", "余额走势", "", "", "", "blue", "", "", {"1", "-5", "2", "6", "3", "0"}},
                 {"hero", "hero", "本月结余", "12,345.00 CNY", "收入 25,000.00   支出 12,655.00"}}};
    report.highContrast = true;
    report.scale = 1.6;
    report.reduceMotion = true;
    s.show(report);
    s.tap("week", "2");
    require(s.node("chart").bounds.size.height > 70, "chart missing on narrow display");
    for (const auto &node : s.ledger.nodes()) {
        const auto r = node.bounds;
        require(r.size.width > 0 && r.size.height > 0 && r.origin.x >= -1 && r.origin.x + r.size.width <= 321,
                "invalid destination on narrow display " + node.key);
    }
}
} // namespace

int main() {
    try {
        pathPrecision();
        navigationChecks();
        predictiveBack();
        recordTools();
        releaseDuringRebind();
        sheetSteps();
        dateRangePicker();
        confirmationAlerts();
        quickTile();
        categoryPalette();
        Scene s;
        quickCapture(s);
        actionMotion(s);
        localBackdrops(s);
        settingsSwitch(s);
        anchoredChoices(s);
        keyboard(s);
        stackedPages(s);
        periods(s);
        longList(s);
        compactCalendar(s);
        retainedTabs();
        scrollWindow();
        std::cout << "UiUi and IPR scene passed: quick capture, keyboard, navigation, modal, picker, "
                     "history, report, scroll, calendar and chart\n";
        return 0;
    } catch (const std::exception &e) {
        std::cerr << e.what() << '\n';
        return 1;
    }
}
