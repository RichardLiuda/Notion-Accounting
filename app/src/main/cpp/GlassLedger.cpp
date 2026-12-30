#include "GlassLedger.h"
#include "SceneMetrics.h"
#include "Scene/GradientLayer.h"
#include "Scene/LayerOutput.h"
#include "ChoiceMenu.h"
#include "LedgerRows.h"
#include "RangeCalendar.h"
#include "Source/Controllers/NavigationController/Internal/NavigationTransitionAnimator.h"
#include "Source/Menus/ContextMenu/Internal/ContextMenuView.h"
#include "UiUi/Controllers/AlertController/AlertController.h"
#include "UiUi/Controllers/NavigationController/NavigationController.h"
#include "UiUi/Controllers/Presentation/SheetPresentationController.h"
#include "UiUi/Controllers/Transition/PercentDrivenInteractiveTransition.h"
#include "UiUi/Controllers/Transition/TransitionCoordinator.h"
#include "UiUi/Controllers/Transition/TransitioningDelegate.h"
#include "UiUi/Views/ScrollView/ScrollView.h"
#include "UiUi/Views/TabBar/TabBar.h"
#include <algorithm>
#include <array>
#include <charconv>
#include <cmath>
#include <utility>

namespace ledger {
namespace {

int number(const std::string &s) {
    int value = -1;
    std::from_chars(s.data(), s.data() + s.size(), value);
    return value;
}

} // namespace

bool Row::has(std::string_view flag) const {
    std::string_view rest(flags);
    while (!rest.empty()) {
        const auto end = rest.find(',');
        if (rest.substr(0, end) == flag)
            return true;
        if (end == std::string_view::npos)
            break;
        rest.remove_prefix(end + 1);
    }
    return false;
}

int Row::index() const {
    return number(value);
}

namespace {
using namespace rows;

std::optional<Rect> intersect(Rect a, Rect b) {
    const auto x = std::max(a.origin.x, b.origin.x), y = std::max(a.origin.y, b.origin.y);
    const auto right = std::min(a.origin.x + a.size.width, b.origin.x + b.size.width);
    const auto bottom = std::min(a.origin.y + a.size.height, b.origin.y + b.size.height);
    if (right - x < .5 || bottom - y < .5)
        return {};
    return Rect{x, y, right - x, bottom - y};
}

std::optional<Rect> titleBounds(const ViewPtr &view, const std::string &title) {
    if (view->isHidden() || view->alpha() < .01)
        return {};
    if (auto label = std::dynamic_pointer_cast<Label>(view); label && label->text() == title) {
        const auto r = screenRect(label);
        if (r.size.width > 1 && r.size.height > 1)
            return r;
    }
    for (const auto &child : view->subviews()) {
        if (auto rect = titleBounds(child, title))
            return rect;
    }
    return {};
}

bool bare(const Row &row) {
    return row.kind == "hint" || row.kind == "section" || row.kind == "gap";
}

bool standalone(const Row &row) {
    return bare(row) || row.kind == "direction" || row.kind == "segment" || row.kind == "period" ||
           row.has("amount") || row.kind == "keypad";
}

bool isOverlay(const Row &header) {
    return header.extras.size() > 1 && number(header.extras[1]) > 0;
}

bool usesSheet(const Row &header) {
    return header.has("modal") || isOverlay(header);
}

struct Block {
    std::vector<Row> rows;
    std::vector<Cell> cells;
    Rect frame{};
    Surface surface;
    std::shared_ptr<RangeCalendar> calendar;
    std::vector<Target> targets;

    void unmount() {
        if (surface.outer) {
            if (auto *stats = SceneMetrics::current)
                ++stats->unmounts;
            SceneMetrics::Timer timing(&SceneMetrics::unmountUs);
            surface.outer->removeFromSuperview();
        }
        targets.clear();
        calendar.reset();
        surface = {};
    }

    // When only selected states change, keep UiUi's tracking lens, switch
    // and spring alive. Programmatic setters do not emit a second event.
    bool canReuse(const std::vector<Row> &next, const std::string &focus) const {
        if (rows.size() != next.size())
            return false;
        for (size_t i = 0; i < next.size(); ++i) {
            if (rows[i] == next[i])
                continue;
            const auto &r = next[i];
            if (r.kind == "dateRange" && r.kind == rows[i].kind && r.key == rows[i].key)
                continue;
            if (r.kind != "segment" && r.kind != "direction" && r.kind != "toggle" && r.kind != "category" &&
                !(r.kind == "input" && r.key == focus))
                return false;
            Row comparable = rows[i];
            comparable.value = r.value;
            if (r.kind == "segment" && comparable.extras.size() == r.extras.size())
                comparable.extras = r.extras;
            if (r.kind == "category") {
                comparable.icon = r.icon;
                comparable.tone = r.tone;
            }
            if (comparable != r || (r.kind == "segment" && (r.index() < 0) != (rows[i].index() < 0)))
                return false;
        }
        return true;
    }

    void refresh(const std::vector<Row> &next, const Style &style) {
        const bool animated = !style.reduced;
        if (surface.outer)
            for (size_t i = 0; i < rows.size(); ++i) {
                const auto &item = next[i];
                if (rows[i] == item)
                    continue;
                if (calendar && item.kind == "dateRange") {
                    calendar->bind(item, style, targets);
                    continue;
                }
                auto t = std::find_if(targets.begin(), targets.end(),
                                      [&](auto &target) { return target.key == item.key; });
                if (t == targets.end())
                    continue;
                if (auto category = std::dynamic_pointer_cast<CategoryControl>(t->anchor)) {
                    category->bind(style, item);
                } else if (item.kind == "input" || item.kind == "category") {
                    // Preserve the composing text and any touch already held on the
                    // category row while Kotlin updates its default after a switch.
                    if (t->editable)
                        t->editable->setText(item.value);
                } else if (auto segment = std::dynamic_pointer_cast<LedgerSegmentedControl>(t->anchor)) {
                    for (size_t index = 0; index < item.extras.size(); ++index)
                        if (rows[i].extras[index] != item.extras[index])
                            segment->setTitle(item.extras[index], index);
                    segment->syncSelection(item.index(), style.selectionThrough, animated);
                } else if (item.kind == "toggle") {
                    for (auto &child : t->anchor->subviews()) {
                        if (auto sw = std::dynamic_pointer_cast<Switch>(child);
                            sw && sw->isOn() != (item.value == "1"))
                            sw->setOn(item.value == "1", animated);
                    }
                }
            }
        rows = next;
    }

    // A row may change the height, title or siblings of its own group on
    // touch-up. Preserve the interactive subtree across the new measurement.
    bool ownsControl(const Row &r) const {
        return surface.outer && std::any_of(rows.begin(), rows.end(), [&](const Row &old) {
            return old.kind == r.kind && old.key == r.key && (r.kind != "toggle" || old.title == r.title);
        });
    }

    void bindRows(const Style &style, const std::string &focus) {
        targets.clear();
        auto previous = surface.content->subviews();
        double y = 0;
        for (size_t i = 0; i < rows.size(); ++i) {
            const auto &r = rows[i];
            const auto &m = cells[i];
            ViewPtr area;
            if (ControlArea::supports(r)) {
                for (auto &child : previous) {
                    auto live = std::dynamic_pointer_cast<ControlArea>(child);
                    if (live && live->matches(r)) {
                        live->clearDecorations();
                        area = std::move(child);
                        break;
                    }
                }
                if (!area)
                    area = std::make_shared<ControlArea>(r);
            } else {
                area = std::make_shared<View>();
            }
            area->setFrame({0, y, frame.size.width, m.height});
            if (!area->superview())
                surface.content->addSubview(area);
            if (i > 0 && r.kind != "calendar" && rows[i - 1].kind != "calendar") {
                const auto inset = std::max(16., m.leading);
                block(area, {inset, 0, std::max(1., frame.size.width - inset - 16), .5}, style.separator());
            }
            build(area, style, r, m, frame.size.width, targets, r.key == focus);
            y += m.height;
        }
        for (const auto &unused : previous)
            if (unused)
                unused->removeFromSuperview();
    }

    void updateAction(const Style &style) {
        const auto &r = rows.front();
        const auto tint = actionColors(style, r).tint;
        const bool disabled = r.has("disabled");
        if (auto view = std::dynamic_pointer_cast<VisualEffectView>(surface.outer)) {
            // Keep FlexInteraction alive during the return. Disable new hits
            // immediately, including while the asynchronous save is pending.
            auto effect = GlassEffect::effectWithStyle(GlassEffectStyle::Regular);
            effect->setInteractive(!style.reduced);
            effect->setTintColor(tint);
            view->setEffect(effect);
            view->setUserInteractionEnabled(!disabled);
            surface.content->setBackgroundColor(
                disabled ? style.inactive() : tint.value().withAlphaComponent(style.dark ? .68 : .81));
        } else {
            surface.outer->setBackgroundColor(disabled ? style.inactive() : tint.value_or(style.group()));
        }
    }

    void mount(const ViewPtr &parent, const Style &style, const std::string &focus) {
        if (surface.outer) {
            // A retained section may still be translating when another segment,
            // a model update or a scroll changes its layout. UiUi forbids setting
            // frame during a transform. Move its base geometry independently of
            // the offset being presented, keeping the bounds origin and anchor.
            const auto &view = surface.outer;
            if (view->transform() == ipr::Transform3D{}) {
                view->setFrame(frame);
            } else {
                auto bounds = view->bounds();
                if (bounds.size != frame.size) {
                    bounds.size = frame.size;
                    view->setBounds(bounds);
                }
                const auto anchor = view->outermostLayer()->anchorPoint();
                const ipr::Point center{frame.origin.x + frame.size.width * anchor.x,
                                        frame.origin.y + frame.size.height * anchor.y};
                if (view->center() != center)
                    view->setCenter(center);
            }
            surface.outer->setHidden(false);
            return;
        }
        const auto &first = rows.front();
        if (first.kind == "gap")
            return;
        if (auto *stats = SceneMetrics::current)
            ++stats->mounts;
        SceneMetrics::Timer timing(&SceneMetrics::mountUs);
        // Like an inset grouped list, content stays opaque under the scrolling
        // navigation / action layer. A lens owns its own material exactly once.
        if (first.kind == "sticky" && !first.has("disabled")) {
            surface =
                glass(style, parent, frame, frame.size.height / 2, actionColors(style, first).tint, true);
        } else {
            const bool action = first.kind == "action" || first.kind == "sticky";
            auto fill = standalone(first) ? Color{} : style.group();
            if (action)
                fill = first.has("disabled") ? style.inactive()
                                             : actionColors(style, first).tint.value_or(style.group());
            const auto radius = action ? frame.size.height / 2 : standalone(first) ? 0. : 24.;
            auto v = block(parent, frame, fill, radius);
            v->setUserInteractionEnabled(!bare(first));
            surface = {v, v};
        }
        if (first.kind == "dateRange") {
            calendar = std::make_shared<RangeCalendar>();
            calendar->setFrame(surface.content->bounds());
            surface.content->addSubview(calendar);
            calendar->bind(first, style, targets);
            return;
        }
        bindRows(style, focus);
    }
};

// Blank space between the two floating controls still belongs to the scroll view.
class FloatingControls final : public View {
  public:
    ViewPtr hitTest(ipr::Point point) override {
        auto hit = View::hitTest(point);
        return hit.get() == this ? nullptr : hit;
    }

  protected:
    void traitCollectionDidChange(const TraitCollection &previous) override {
        View::traitCollectionDidChange(previous);
        // A new render scale can leave the geometry in points unchanged.
        if (previous.displayScale != traitCollection().displayScale)
            layer()->setNeedsRedraw();
    }
};

// Content under the navigation bar is still drawn for UiUi's variable blur.
// A tap in a gap between the bar items must never activate that content.
class LedgerScrollView final : public ScrollView {
  public:
    ViewPtr hitTest(ipr::Point point) override {
        auto hit = ScrollView::hitTest(point);
        if (hit && point.y < bounds().origin.y + adjustedContentInset().top_)
            return shared_from_this();
        return hit;
    }
};

// A scroll view holds just the visible groups and a short prefetch margin.
// Keep the current offset through validation and network updates. The quick
// action and tab bar use independent layers above the same scroll content.
class Body final : public View, public ScrollViewDelegate {
  public:
    void install(const std::shared_ptr<Body> &self) {
        // Android may recreate the window on a sheet before its parent has a page.
        setBackgroundColor(Color::systemGroupedBackground());
        scroll_ = std::make_shared<LedgerScrollView>();
        scroll_->setDelegate(self);
        scroll_->setContentInsetAdjustmentBehavior(ScrollViewContentInsetAdjustmentBehavior::Always);
        scroll_->setAutomaticallyAdjustsScrollIndicatorInsets(false);
        scroll_->setDirectionalLockEnabled(true);
        scroll_->setClipsToBounds(true);
        // The navigation controller supplies the bar's actual position and
        // height. UiUi owns the blur ramp and reveals it only on underlap.
        scroll_->topEdgeEffect().setStyle(ScrollEdgeEffectStyle::Automatic);
        addSubview(scroll_);
        // Fade only the last strip of content under the floating controls.
        edge_ = block(shared_from_this(), {});
        edgeFade_ = std::make_shared<ipr::GradientLayer>();
        edgeFade_->setStartPoint({.5, 0});
        edgeFade_->setEndPoint({.5, 1});
        edge_->layer()->addSublayer(edgeFade_);
        floating_ = std::make_shared<FloatingControls>();
        addSubview(floating_);
        // UiUi places private subviews alongside the original backing layer
        // inside a MultiLayer. Only the backing may stop drawing. The outer
        // view must stay visible to hit testing and lifted lens portals.
        cachedControls_ = std::make_shared<View>();
        cachedControls_->setUserInteractionEnabled(false);
        floating_->addPrivateSubview(cachedControls_);
    }

    std::shared_ptr<ScrollView> contentScroll() const { return scroll_; }

    void bind(const Page &page, const std::shared_ptr<Glyphs> &glyphs, Event send, bool atRoot) {
        const bool changedRoute = route_ != page.header.key || tab_ != page.header.index();
        const bool appearance = !style_.glyphs || style_.scale != page.scale || style_.dark != page.dark ||
                                style_.contrast != page.highContrast || style_.reduced != page.reduceMotion;
        // The presenter changes this opaque generation on a book or privacy
        // switch. Older presenters omit it and never cache a departing page.
        const auto scope = atRoot && page.header.extras.size() > 3 ? page.header.extras[3] : std::string{};
        const bool scopeChanged = scope != layoutScope_;
        // A privacy toggle invalidates all covered content. Within the same
        // live screen, diff visible rows now so the switch/eye can spring back.
        const auto separator = scope.find('/');
        const bool sameBook = separator != std::string::npos && !changedRoute &&
                              layoutScope_.starts_with(scope.substr(0, separator + 1));
        const bool reset = appearance || (scopeChanged && !sameBook);
        if (scopeChanged || appearance) {
            dropInactiveTabs();
            layoutScope_ = scope;
        }
        if (changedRoute) {
            if (tab_ >= 0 && tab_ < 4)
                offsets_[tab_] = scrollDistance();
            restoreOffset_ = atRoot && page.header.index() >= 0 && page.header.index() < 4
                                 ? offsets_[page.header.index()]
                                 : 0.;
            focus_.clear();
            if (!route_.empty() && !page.reduceMotion) {
                scroll_->setAlpha(0);
                View::animate(.17, [scroll = scroll_] { scroll->setAlpha(1); });
            }
        }
        if (reset || changedRoute) {
            // Never cache an interrupted entrance with a translated hit area.
            sectionMotion_.finish();
            movingAfter_.clear();
            if (!reset && !scope.empty() && fillTabs_ && !needsMeasure_ && tab_ > 0 && tab_ < 4 &&
                       (route_ == "book" || route_ == "report" || route_ == "settings") &&
                       rows_.size() <= 256 && std::none_of(rows_.begin(), rows_.end(), [](const Row &row) {
                           return row.kind == "input" || row.has("secure");
                       })) {
                // A hidden block remains in the renderer's content table. Reuse
                // its atlas slots only if plan() accepts the new rows and width.
                for (auto &group : groups_)
                    if (group.surface.outer)
                        group.surface.outer->setHidden(true);
                tabLayouts_[tab_] = std::move(groups_);
            }
            for (auto &group : groups_)
                group.unmount();
            groups_.clear();
            mountedBegin_ = mountedEnd_ = 0;
            sticky_.unmount();
            toast_.unmount();
            layoutWidth_ = 0;
        }
        fillTabs_ = atRoot;
        const bool popup = page.header.has("popup") && !isOverlay(page.header);
        style_ = {glyphs,
                  std::move(send),
                  page.scale,
                  page.dark,
                  page.highContrast,
                  page.reduceMotion,
                  (atRoot || popup) && page.header.has("quick"),
                  popup,
                  page.selectionThrough};
        // UiUi already leaves 10 points below the 44-point navigation platter.
        const double topPadding = popup ? 4 : style_.quick ? 23 : (usesSheet(page.header) ? 8 : 16);
        if (topPadding_ != topPadding) {
            topPadding_ = topPadding;
            needsMeasure_ = true;
        }
        route_ = page.header.key;
        tab_ = page.header.index();
        setBackgroundColor(style_.canvas());
        scroll_->setBackgroundColor(style_.canvas());
        if (appearance) {
            const auto color = style_.canvas().components(traitCollection());
            auto stop = [color](float alpha) {
                return ipr::Color{color.red, color.green, color.blue, alpha};
            };
            edgeFade_->setColors({stop(0), stop(.28f), stop(.60f), stop(.84f), stop(.98f)});
        }
        // Direct contact should lift the selection before the finger moves.
        // Keep normal scroll arbitration on forms and long lists.
        scroll_->setDelaysContentTouches(!style_.quick);
        if (atRoot) {
            if (!tabs_) {
                tabs_ = std::make_shared<TabBar>();
                floating_->addSubview(tabs_);
                tabs_->setSelectionChanged([send = style_.send](auto tab, size_t index) {
                    send(Node{"tab", std::to_string(index), screenRect(tab)});
                });
            }
            if (tabs_->items().empty() || appearance) {
                constexpr const char *titles[] = {"添加", "统计", "记录", "设置"};
                std::vector<TabBarItem> tabs;
                for (int i = 0; i < 4; ++i)
                    tabs.push_back({std::to_string(i), titles[i],
                                    glyphs->tab(i, titles[i], false, page.scale), true,
                                    glyphs->tab(i, titles[i], true, page.scale)});
                tabs_->setItems(std::move(tabs));
            }
            if (tab_ >= 0 && tab_ < 4 && tabs_->selectedIndex() != tab_)
                tabs_->setSelectedIndex(tab_, !page.reduceMotion);
        }
        std::vector<Row> scrollRows;
        std::optional<Row> sticky, toast;
        for (const auto &r : page.rows) {
            if (r.kind == "sticky")
                sticky = r;
            else if (r.kind == "toast")
                toast = r;
            else if (r.kind != "top")
                scrollRows.push_back(r);
        }
        if (rows_ != scrollRows) {
            // The selector itself owns its moving lens. Move only the
            // corresponding form sections, never individual typed characters.
            if (settled_ && !reset && !changedRoute && !page.reduceMotion && !isOverlay(page.header)) {
                const auto count = std::min(rows_.size(), scrollRows.size());
                for (size_t i = 0; i < count; ++i) {
                    const auto &before = rows_[i];
                    const auto &after = scrollRows[i];
                    if (before.kind == "segment" && before.key == after.key && after.kind == "segment" &&
                        !after.has("dates") && before.index() >= 0 && after.index() >= 0 &&
                        before.index() != after.index()) {
                        movingAfter_ = after.key;
                        slide_ = before.index() < after.index() ? 1 : -1;
                        break;
                    }
                }
            } else {
                movingAfter_.clear();
            }
            rows_ = std::move(scrollRows);
            needsMeasure_ = true;
        }
        if (pinned_ != sticky) {
            if (pinned_ && sticky && pinned_->key == sticky->key && sticky_.surface.outer &&
                (style_.contrast || sticky->has("disabled") || sticky_.surface.outer != sticky_.surface.content)) {
                sticky_.rows = {*sticky};
                sticky_.updateAction(style_);
                sticky_.bindRows(style_, {});
            } else {
                sticky_.unmount();
            }
            pinned_ = std::move(sticky);
        }
        if (message_ != toast) {
            toast_.unmount();
            message_ = std::move(toast);
        }
        setNeedsLayout();
    }

    void dropInactiveTabs() {
        for (auto &tab : tabLayouts_) {
            for (auto &group : tab)
                group.unmount();
            tab.clear();
        }
    }

    void setPageSettled(bool settled) {
        if (settled_ == settled)
            return;
        settled_ = settled;
        if (!settled)
            setMenuBackdrop(false);
        updateBackdrop();
    }

    // Reuse the opaque page below the toolbar while the glass menu is up.
    // The button and its morph remain live. A change anywhere in the page
    // (including a still-settling control) refreshes the output. Remove the
    // private view when input returns, even if the lens is still closing.
    void setMenuBackdrop(bool enabled) {
        if (!settled_)
            enabled = false;
        if (enabled == bool(menuBackdrop_))
            return;
        auto source = layer();
        if (enabled) {
            menuBackdrop_ = std::make_shared<View>();
            menuBackdrop_->setUserInteractionEnabled(false);
            addPrivateSubview(menuBackdrop_);
            menuBackdrop_->setFrame(bounds());
            source->setIsolatesCompositing(true);
            source->setCompositesInParent(false);
            auto output = std::make_shared<ipr::LayerOutput>(source, ipr::LayerOutputUpdateMode::Manual);
            menuBackdrop_->layer()->setContent(std::make_shared<ipr::LayerOutputContent>(output));
            source->addRenderingObserver(this, [weak = std::weak_ptr(output)](auto &, auto) {
                if (auto current = weak.lock())
                    current->requestUpdate();
            });
        } else {
            source->removeRenderingObserver(this);
            source->setIsolatesCompositing(false);
            source->setCompositesInParent(true);
            menuBackdrop_->removeFromSuperview();
            menuBackdrop_.reset();
        }
    }

    void focus(const std::string &key) {
        if (key == focus_)
            return;
        for (size_t i = mountedBegin_; i < mountedEnd_; ++i) {
            auto &group = groups_[i];
            for (const auto &row : group.rows)
                if (row.key == key || row.key == focus_) {
                    group.unmount();
                    rebindVisible_ = true;
                    break;
                }
        }
        focus_ = key;
        reveal_ = !focus_.empty();
        setNeedsLayout();
    }

    std::optional<Rect> textRect(std::string_view key) const {
        const auto clip = visibleArea();
        for (size_t i = mountedBegin_; i < mountedEnd_; ++i) {
            for (const auto &target : groups_[i].targets) {
                if (target.key != key || !target.input)
                    continue;
                auto box = screenRect(target.anchor, *target.input);
                if (box && intersect(*box, clip))
                    return box;
            }
        }
        return {};
    }

    void appendNodes(std::vector<Node> &nodes) const {
        const auto clip = visibleArea();
        for (size_t i = mountedBegin_; i < mountedEnd_; ++i) {
            const auto &group = groups_[i];
            const bool paging = group.calendar && group.calendar->moving();
            for (const auto &t : group.targets) {
                if (paging && (t.value.rfind("day:", 0) == 0 || t.value == "year" || t.value == "month"))
                    continue;
                if (auto bounds = intersect(t.bounds(), clip))
                    nodes.push_back({t.key, t.value, *bounds});
            }
        }
        for (const auto &t : sticky_.targets)
            nodes.push_back({t.key, t.value, t.bounds()});
        if (tabs_ && !tabs_->isHidden()) {
            const auto platter = screenRect(tabs_->itemPlatterView());
            const auto width = platter.size.width / 4;
            const auto rtl =
                tabs_->effectiveUserInterfaceLayoutDirection() == UserInterfaceLayoutDirection::RightToLeft;
            for (int i = 0; i < 4; ++i)
                nodes.push_back({"tab",
                                 std::to_string(i),
                                 {platter.origin.x + (rtl ? 3 - i : i) * width, platter.origin.y, width,
                                  platter.size.height}});
        }
        if (message_ && toast_.outer)
            nodes.push_back({message_->key, {}, screenRect(toast_.outer)});
    }

    bool scroll(bool forward) {
        const double current = scroll_->contentOffset().y;
        const double delta = std::max(44., visibleArea().size.height * .78);
        const double next = std::clamp(current + (forward ? delta : -delta),
                                       scroll_->minimumContentOffset().y, scroll_->maximumContentOffset().y);
        if (std::abs(next - current) < .5)
            return false;
        scroll_->setContentOffset({0, next}, !style_.reduced);
        return true;
    }

    void scrollViewDidScroll(ScrollView &) override {
        if (!layingOut_) {
            updateBackdrop();
            mountVisible();
        }
    }

  protected:
    void safeAreaInsetsDidChange() override {
        View::safeAreaInsetsDidChange();
        reveal_ = !focus_.empty();
        setNeedsLayout();
    }

    void layoutSubviews() override {
        SceneMetrics::Timer timing(&SceneMetrics::layoutUs);
        if (auto *stats = SceneMetrics::current)
            ++stats->layouts;
        View::layoutSubviews();
        const auto b = bounds();
        if (menuBackdrop_)
            menuBackdrop_->setFrame(b);
        if (b.size.width < 1 || b.size.height < 1)
            return;
        const auto safe = safeAreaInsets();
        const double w = std::max(1., b.size.width - safe.left - safe.right);
        const double h = std::max(1., b.size.height - safe.top - safe.bottom);
        // UiUi measures the bar in viewport coordinates before binding the
        // first page, including the empty parent of a restored sheet. Keep
        // the viewport origin stable and inset the contents, not the frame.
        layingOut_ = true;
        scroll_->setFrame({safe.left, 0, w, h + safe.top});
        if (!style_.glyphs) {
            scroll_->topEdgeEffect().setHidden(true);
            layingOut_ = false;
            return;
        }
        const auto center = safe.left + w / 2;
        const double gutter = w > 360 ? 17 : 14;
        const auto width = std::max(1., std::min(w - 2 * gutter, 640.));
        double floor = b.size.height - safe.bottom - (style_.popup ? 14 : 10);
        // Keep the original one-tap commit above the IME, without squeezing
        // the tab platter into the same space as a number keyboard.
        const bool showTabs = tabs_ && fillTabs_ && safe.bottom < 100 && h >= 210;
        const double tabY = floor - 62;
        if (tabs_)
            tabs_->setHidden(!showTabs);
        if (showTabs)
            floor -= 74;
        std::optional<Rect> actionFrame;
        if (pinned_) {
            const auto fit = measure(*pinned_, style_, width);
            // A landscape IME can leave less room than a field and a button.
            // Keep the input accessible until the keyboard is dismissed.
            if (safe.bottom > 100 && h < fit.height + 96) {
                sticky_.unmount();
            } else {
                const Rect frame{center - width / 2, std::max(safe.top + 14, floor - fit.height), width,
                                 fit.height};
                if (sticky_.frame.size != frame.size || !sticky_.surface.outer) {
                    sticky_.unmount();
                    sticky_.rows = {*pinned_};
                    sticky_.cells = {fit};
                }
                actionFrame = frame;
                floor = frame.origin.y - 12;
            }
        }
        viewport_ = std::max(1., floor - safe.top);
        const double top = std::max(safe.top, floor - 20);
        const Rect dock{0, top, b.size.width, std::max(1., b.size.height - safe.bottom - top)};
        floating_->setFrame(dock);
        if (showTabs) {
            const double barWidth = std::min(674., w);
            tabs_->setFrame({center - barWidth / 2, tabY - top, barWidth, 62});
        }
        if (actionFrame) {
            sticky_.frame = *actionFrame;
            sticky_.frame.origin.y -= top;
            sticky_.mount(floating_, style_, {});
        }
        if (needsMeasure_ || width != layoutWidth_ || scrollWidth_ != w)
            plan(width, w);
        const double padding = std::max(0., h - viewport_);
        edge_->setHidden(padding < 24 || contentHeight_ <= viewport_);
        edge_->setFrame({safe.left, floor - 16, w, padding + 16});
        edgeFade_->setFrame(edge_->bounds());
        scroll_->topEdgeEffect().setHidden(style_.popup || style_.contrast || contentHeight_ <= viewport_);
        if (style_.contrast && !style_.popup) {
            if (!solidBar_)
                solidBar_ = block(shared_from_this(), {});
            solidBar_->setFrame({0, 0, b.size.width, safe.top});
            solidBar_->setBackgroundColor(style_.canvas());
        } else if (solidBar_) {
            solidBar_->removeFromSuperview();
            solidBar_.reset();
        }
        scroll_->setVerticalScrollIndicatorInsets({safe.top, 0, padding, 0});
        scroll_->setContentSize({w, contentHeight_ + padding});
        const double origin = scroll_->minimumContentOffset().y;
        const double end = scroll_->maximumContentOffset().y - origin;
        const double before = scrollDistance();
        double desired = restoreOffset_.value_or(before);
        if (reveal_) {
            for (const auto &group : groups_) {
                double y = group.frame.origin.y;
                for (size_t i = 0; i < group.cells.size(); ++i) {
                    auto rowHeight = group.cells[i].height;
                    if (group.rows[i].key == focus_) {
                        desired = std::max(desired, y + rowHeight + 10 - viewport_);
                        desired = std::min(desired, std::max(0., y - 10));
                    }
                    y += rowHeight;
                }
            }
        }
        desired = std::clamp(desired, 0., end);
        if ((restoreOffset_ || reveal_ || (!scroll_->isDragging() && !scroll_->isDecelerating())) &&
            std::abs(before - desired) > .25)
            scroll_->setContentOffset({0, origin + desired}, false);
        restoreOffset_.reset();
        reveal_ = false;
        updateBackdrop();
        mountVisible();
        if (message_)
            presentToast(center, width, safe.top, floor);
        layingOut_ = false;
    }

  private:
    void updateBackdrop() {
        // A scrolling backdrop must stay live, including during elastic overscroll.
        if (!cachedControls_)
            return;
        const bool glassButton = sticky_.surface.outer && pinned_ && !pinned_->has("disabled") &&
                                 !style_.contrast;
        const bool hasGlass = glassButton || (tabs_ && !tabs_->isHidden());
        // Navigation translates an ancestor of this layer. A capture made as the page enters
        // from offscreen can omit whole tab templates, and movement of that ancestor does not
        // invalidate a manual LayerOutput. Draw the live glass until the page has appeared.
        const bool cache = settled_ && hasGlass && !(pinned_ && pinned_->has("busy")) &&
                           contentHeight_ + 20 <= viewport_ &&
                           contentHeight_ + 20 <= viewport_ + scrollDistance();
        if (auto *stats = SceneMetrics::current)
            stats->backdrop = cache ? 1 : 0;
        const auto source = floating_->layer();
        const auto display = cachedControls_->layer();
        if (cache && floating_->backgroundColor() != style_.canvas())
            floating_->setBackgroundColor(style_.canvas());
        if (cache == bool(display->content()))
            return;
        source->setIsolatesCompositing(cache);
        source->setCompositesInParent(!cache);
        if (!cache) {
            source->removeRenderingObserver(this);
            display->setContent(nullptr);
            floating_->setBackgroundColor(Color::clear());
            return;
        }
        // The only input behind this group is the flat canvas. Preserve the
        // original views, gestures and hit testing while IPR retains their
        // output. Invalidate on every subtree change, including each frame
        // of a press or spring, without waiting for another model update.
        auto output = std::make_shared<ipr::LayerOutput>(source, ipr::LayerOutputUpdateMode::Manual);
        display->setContent(std::make_shared<ipr::LayerOutputContent>(output));
        source->addRenderingObserver(this, [weak = std::weak_ptr(output)](auto &, auto) {
            if (auto current = weak.lock())
                current->requestUpdate();
        });
    }

    // Offset zero in the ledger means "at the top", even when the native
    // scroll view's resting offset is negative or the title changes height.
    double scrollDistance() const {
        return scroll_->contentOffset().y - scroll_->minimumContentOffset().y;
    }

    Rect visibleArea() const {
        auto clip = scroll_->bounds();
        clip.origin.y = scrollDistance();
        clip.size.height = std::min(clip.size.height, viewport_);
        return screenRect(scroll_, clip).value_or(Rect{});
    }

    void mountVisible() {
        const double begin = scroll_->contentOffset().y - 118;
        const double end = scroll_->contentOffset().y + scroll_->bounds().size.height + 118;
        // plan() stacks non-overlapping blocks. Find both edges even on a jump
        // across the whole list, without touching any intermediate views.
        const auto first = std::partition_point(groups_.begin(), groups_.end(), [begin](const Block &g) {
            return g.frame.origin.y + g.frame.size.height <= begin;
        });
        const auto last = std::partition_point(first, groups_.end(), [end](const Block &g) {
            return g.frame.origin.y < end;
        });
        const size_t start = first - groups_.begin();
        const size_t stop = last - groups_.begin();
        if (!rebindVisible_ && start == mountedBegin_ && stop == mountedEnd_)
            return;
        for (size_t i = mountedBegin_; i < mountedEnd_; ++i)
            if (i < start || i >= stop)
                groups_[i].unmount();
        if (restoringTab_) {
            for (size_t i = 0; i < groups_.size(); ++i)
                if (i < start || i >= stop)
                    groups_[i].unmount();
            restoringTab_ = false;
        }
        for (size_t i = start; i < stop; ++i)
            if (rebindVisible_ || i < mountedBegin_ || i >= mountedEnd_)
                groups_[i].mount(scroll_, style_, focus_);
        mountedBegin_ = start;
        mountedEnd_ = stop;
        rebindVisible_ = false;
        if (!movingAfter_.empty()) {
            // UiUi adds affine animations together. Retire just the previous
            // section slide, leaving segment tracking and control springs live.
            const bool interrupted = sectionMotion_.isRunning();
            sectionMotion_.finish();
            bool following = false;
            std::vector<ViewPtr> sections;
            for (size_t i = 0; i < stop; ++i) {
                auto &group = groups_[i];
                if (following && i >= start && group.surface.outer)
                    sections.push_back(group.surface.outer);
                if (group.rows.front().key == movingAfter_)
                    following = true;
            }
            movingAfter_.clear();
            if (!sections.empty()) {
                const auto rtl = effectiveUserInterfaceLayoutDirection() ==
                                 UserInterfaceLayoutDirection::RightToLeft;
                const double delta = (rtl ? -1 : 1) * slide_ * (interrupted ? 10 : 26);
                for (const auto &section : sections) {
                    section->setTransform(ipr::Transform3D::translation(delta, 0));
                    section->setAlpha(interrupted ? .72 : .18);
                }
                sectionMotion_ = View::animate(interrupted ? .16 : .24, [sections = std::move(sections)] {
                    for (const auto &section : sections) {
                        section->setTransform({});
                        section->setAlpha(1);
                    }
                });
            }
        }
    }

    void plan(double w, double scrollWidth) {
        SceneMetrics::Timer timing(&SceneMetrics::planUs);
        auto old = std::move(groups_);
        groups_.clear();
        if (layoutWidth_ == 0 && fillTabs_ && tab_ > 0 && tab_ < 4) {
            old = std::move(tabLayouts_[tab_]);
            restoringTab_ = !old.empty();
            if (auto *stats = SceneMetrics::current)
                stats->cachedGroups += static_cast<int>(old.size());
        }
        // A hint, filter, validation message or summary can insert a group
        // before the pressed row. Search mounted blocks only, never the full
        // transaction list for each new row. Keys are scoped to the presenter.
        std::vector<size_t> mounted;
        for (size_t i = 0; i < old.size(); ++i)
            if (old[i].surface.outer)
                mounted.push_back(i);
        double y = topPadding_;
        for (size_t i = 0; i < rows_.size();) {
            const auto &r = rows_[i];
            const auto width = w;
            size_t end = i + 1;
            // Bound each mounted batch on long imports or currency pickers.
            if (!r.group.empty() && !standalone(r) && r.kind != "action")
                while (end < rows_.size() && end < i + 20 && rows_[end].group == r.group &&
                       !standalone(rows_[end]) && rows_[end].kind != "action")
                    ++end;
            std::vector<Row> batch(rows_.begin() + i, rows_.begin() + end);
            const size_t n = groups_.size();
            if (i > 0) {
                const auto &last = rows_[i - 1];
                if (style_.popup)
                    y += last.kind == "direction" || last.has("amount") || r.kind == "hint" ? 4 : 10;
                else if (last.kind == "direction" || last.has("amount"))
                    y += 14;
                else if (last.kind == "section" || r.kind == "hint" || last.kind == "hint")
                    y += 6;
                else if (r.kind == "section")
                    y += 17;
                else if (last.kind != "gap" && r.kind != "gap")
                    y += r.kind == "line" && last.kind == "line" ? 24 : 14;
            }
            Block group;
            size_t match = n;
            const auto control = std::find_if(batch.begin(), batch.end(), [](const Row &row) {
                return ControlArea::supports(row) || row.kind == "segment" || row.kind == "direction" ||
                       row.kind == "dateRange";
            });
            if (control != batch.end() && (n >= old.size() || !old[n].ownsControl(*control))) {
                for (const size_t candidate : mounted)
                    if (old[candidate].ownsControl(*control)) {
                        match = candidate;
                        break;
                    }
            }
            auto *previous = match < old.size() && old[match].frame.size.width == width ? &old[match] : nullptr;
            if (previous && previous->canReuse(batch, focus_)) {
                if (auto *stats = SceneMetrics::current)
                    stats->reused += static_cast<int>(batch.size());
                group = std::move(*previous);
                group.refresh(batch, style_);
            } else {
                if (auto *stats = SceneMetrics::current)
                    stats->measured += static_cast<int>(batch.size());
                group.rows = std::move(batch);
                for (const auto &item : group.rows) {
                    auto cell = item.kind == "dateRange" ? Cell{RangeCalendar::height}
                                                         : measure(item, style_, width);
                    group.cells.push_back(cell);
                    group.frame.size.height += cell.height;
                }
                if (previous && std::any_of(group.rows.begin(), group.rows.end(), [&](const Row &row) {
                        return ControlArea::supports(row) && previous->ownsControl(row);
                    })) {
                    group.surface = std::exchange(previous->surface, {});
                    group.frame.size.width = width;
                    if (r.kind == "action")
                        group.updateAction(style_);
                    group.bindRows(style_, focus_);
                }
            }
            if (match != n && group.surface.outer)
                restoringTab_ = true; // Also clear moved blocks that are no longer on screen.
            group.frame.origin = {(scrollWidth - width) / 2, y};
            group.frame.size.width = width;
            y += group.frame.size.height;
            groups_.push_back(std::move(group));
            i = end;
        }
        for (auto &unused : old)
            unused.unmount();
        // A retained block can move even if both visible edges stayed put.
        mountedBegin_ = std::min(mountedBegin_, groups_.size());
        mountedEnd_ = std::min(mountedEnd_, groups_.size());
        rebindVisible_ = true;
        layoutWidth_ = w;
        scrollWidth_ = scrollWidth;
        contentHeight_ = y + 14;
        needsMeasure_ = false;
    }

    void presentToast(double center, double width, double top, double bottom) {
        const auto point = style_.type(14);
        const auto w =
            std::min(width, std::max(110., rows::width(message_->title, point, FontWeight::Medium) + 36));
        const auto h = height(message_->title, point, w - 32, 0, FontWeight::Medium) + 18;
        const Rect frame{center - w / 2, std::max(top + 4, bottom - h - 4), w, h};
        if (toast_.outer && toast_.outer->bounds().size == frame.size) {
            toast_.outer->setFrame(frame);
            return;
        }
        toast_.unmount();
        toast_ = glass(style_, shared_from_this(), frame, std::min(23., h / 2));
        toast_.outer->setUserInteractionEnabled(false);
        label(toast_.content, message_->title, {16, 0, w - 32, h}, point, style_.primary(),
              FontWeight::Medium, TextAlignment::Center, 0);
        if (!style_.reduced) {
            toast_.outer->setAlpha(0);
            View::animate(.16, [v = toast_.outer] { v->setAlpha(1); });
        }
    }

    Style style_;
    std::string route_, focus_;
    std::string movingAfter_;
    ViewAnimation sectionMotion_;
    int slide_ = 0;
    int tab_ = -1;
    bool layingOut_ = false, fillTabs_ = false, needsMeasure_ = true, reveal_ = false;
    std::optional<double> restoreOffset_;
    std::array<double, 4> offsets_{};
    std::string layoutScope_;
    std::array<std::vector<Block>, 4> tabLayouts_;
    bool restoringTab_ = false;
    bool settled_ = false;
    double topPadding_ = 0, layoutWidth_ = 0, scrollWidth_ = 0, contentHeight_ = 0, viewport_ = 0;
    std::vector<Row> rows_;
    std::vector<Block> groups_;
    size_t mountedBegin_ = 0, mountedEnd_ = 0;
    bool rebindVisible_ = false;
    std::shared_ptr<ScrollView> scroll_;
    std::shared_ptr<FloatingControls> floating_;
    ViewPtr cachedControls_;
    ViewPtr menuBackdrop_;
    ViewPtr edge_;
    ViewPtr solidBar_;
    std::shared_ptr<ipr::GradientLayer> edgeFade_;
    std::shared_ptr<TabBar> tabs_;
    std::optional<Row> pinned_, message_;
    Block sticky_;
    struct Toast : Surface {
        Toast &operator=(Surface frame) {
            outer = std::move(frame.outer);
            content = std::move(frame.content);
            return *this;
        }
        void unmount() {
            if (outer)
                outer->removeFromSuperview();
            outer.reset();
            content.reset();
        }
    } toast_;
};

// The navigation controller owns the top glass, back button, side-swipe and
// their cancellation semantics. Row events only ask Kotlin to change its model.
class Screen final : public ViewController {
  public:
    static std::shared_ptr<Screen> create(const std::shared_ptr<Glyphs> &glyphs, Event send) {
        auto result = std::make_shared<Screen>();
        result->glyphs_ = glyphs;
        result->send_ = std::move(send);
        // Keep UiUi's own button, long press and interactive pop. Android has
        // no bundled system chevron. The bar picks up this template before
        // fitting its circular platter and mirrors it for right-to-left UI.
        auto back = std::make_shared<BarButtonItem>();
        back->setImage(glyphs->icon("Left", 28));
        result->navigationItem()->setBackBarButtonItem(std::move(back));
        result->navigationItem()->setBackButtonDisplayMode(BackButtonDisplayMode::Minimal);
        result->body_ = std::make_shared<Body>();
        result->body_->install(result->body_);
        result->setView(result->body_);
        result->setContentScrollView(result->body_->contentScroll(), ScreenEdge::Top);
        return result;
    }

    void setNavigationTitle(const std::string &name) {
        if (title() != name) {
            setTitle(name);
            navigationItem()->backBarButtonItem()->setTitle(name);
        }
    }

    void bind(const Page &page, bool root, bool close) {
        SceneMetrics::Timer timing(&SceneMetrics::bindUs);
        setNavigationTitle(page.header.title);
        if (page_ == page && root == root_ && close == close_)
            return;
        const auto previous = page_.header.key;
        page_ = page;
        root_ = root;
        close_ = close;
        navigationItem()->setLargeTitleDisplayMode(root ? LargeTitleDisplayMode::Inline
                                                        : LargeTitleDisplayMode::Never);
        std::vector<Row> controls;
        if (close)
            controls.push_back({"top", "back", "关闭", {}, {}, "Close"});
        for (auto &row : page.rows)
            if (row.kind == "top")
                controls.push_back(row);
        if (controls_ != controls || previous != page.header.key) {
            // A tab switch reuses the navigation item, so UiUi won't get a
            // stack change to retire a portal whose button is going away.
            if (!controls_.empty())
                RecordMenu::finishReturn(view()->window());
            controls_ = std::move(controls);
            std::vector<std::shared_ptr<BarButtonItem>> right;
            for (const auto &control : controls_) {
                auto item = std::make_shared<BarButtonItem>(
                    "", [send = send_, key = control.key] { send(Node{key, {}, {}}); });
                item->setIdentifier(control.key);
                // More gets its own circular platter so only that glass grows
                // into the command menu. The search button remains in place.
                if (control.icon == "More")
                    item->setSharesBackground(false);
                auto image = glyphs_->icon(control.icon, 23);
                if (image)
                    item->setImage(image);
                else
                    item->setTitle(control.title);
                item->setEnabled(!control.has("disabled"));
                right.push_back(std::move(item));
            }
            navigationItem()->setRightBarButtonItems(std::move(right));
        }
        body_->bind(page, glyphs_, send_, root);
        if (auto controller = navigationController())
            controller->view()->setNeedsLayout();
    }

    std::shared_ptr<Body> body() const { return body_; }
    const Row &pageHeader() const { return page_.header; }

    // These callbacks also run when a swipe is reversed. Drop the output before the
    // first moving frame, including the outgoing side of a cancelled transition.
    void viewWillDisappear(bool animated) override {
        ViewController::viewWillDisappear(animated);
        body_->setPageSettled(false);
    }

    void viewDidAppear(bool animated) override {
        ViewController::viewDidAppear(animated);
        body_->setPageSettled(true);
    }

    std::vector<Node> nodes() {
        std::vector<Node> result;
        if (auto nav = navigationController()) {
            auto bar = nav->navigationBar();
            const auto bounds = screenRect(bar);
            const auto hit = [&](double x, double width) {
                const auto center = std::min(22., bounds.size.height / 2);
                auto target = bar->hitTest({x, center});
                while (target && target != bar) {
                    if (std::dynamic_pointer_cast<Control>(target)) {
                        const auto rect = screenRect(target);
                        if (rect.size.width > 0 && rect.size.height > 0)
                            return rect;
                    }
                    target = target->superview();
                }
                return Rect{bounds.origin.x + x - width / 2, bounds.origin.y + center - 22, width, 44};
            };
            const bool rtl = bar->isRightToLeft();
            const auto safe = bar->safeAreaInsets();
            const double inset = nav->systemMinimumLayoutMargins().leading + (rtl ? safe.right : safe.left);
            if (!root_ && !close_) {
                // The control's own frame is 36pt. UiUi extends its hit slot
                // by 4pt on every side to cover the entire glass platter.
                const auto x = rtl ? bounds.size.width - inset - 44 : inset;
                result.push_back({"back", {}, {bounds.origin.x + x, bounds.origin.y, 44, 44}});
            }
            const double leading = inset + (root_ || close_ ? 0 : 56);
            const double trailing = 18 + 44 * controls_.size();
            const Rect fallback{bounds.origin.x + (rtl ? trailing : leading), bounds.origin.y,
                                std::max(1., bounds.size.width - leading - trailing), bounds.size.height};
            result.push_back({"page", {}, titleBounds(bar, title()).value_or(fallback)});
            auto x = inset + 22.;
            for (const auto &control : controls_) {
                auto target = hit(rtl ? x : bounds.size.width - x, 44);
                // Include UiUi's slot outsets for a 44-point accessible target.
                const auto dx = std::max(0., (44. - target.size.width) / 2);
                const auto dy = std::max(0., (44. - target.size.height) / 2);
                result.push_back({control.key, {}, {target.origin.x - dx, target.origin.y - dy,
                                                    target.size.width + 2 * dx, target.size.height + 2 * dy}});
                x += control.icon == "More" ? 56. : 44.;
            }
        }
        body_->appendNodes(result);
        return result;
    }

  private:
    Event send_;
    std::shared_ptr<Glyphs> glyphs_;
    std::shared_ptr<Body> body_;
    std::vector<Row> controls_;
    Page page_;
    bool root_ = false, close_ = false;
};

int depth(const Row &header) {
    return header.extras.empty() ? (header.has("root") ? 0 : 1) : std::max(0, number(header.extras[0]));
}

using Navigation = std::shared_ptr<NavigationController>;

// UiUi orders the cancel action differently for horizontal and vertical
// layouts. Expose its actual layout, never fixed left/right hit rectangles.
std::vector<Node> alertNodes(const std::shared_ptr<AlertController> &alert, const Row &prompt) {
    std::vector<Node> result;
    if (alert->appearanceState() != AppearanceState::Appeared)
        return result;
    const auto view = alert->view();
    if (const auto rect = titleBounds(view, prompt.title))
        result.push_back({"page", {}, *rect});
    if (const auto rect = titleBounds(view, prompt.value))
        result.push_back({prompt.key, {}, *rect});
    for (const auto &group : view->subviews()) {
        if (group->layer()->name() != "AlertActionGroup")
            continue;
        for (const auto &button : group->subviews()) {
            if (titleBounds(button, prompt.detail))
                result.push_back({prompt.extras[0], {}, screenRect(button)});
            else if (titleBounds(button, prompt.extras[2]))
                result.push_back({prompt.extras[1], {}, screenRect(button)});
            else if (prompt.extras.size() == 5 && titleBounds(button, prompt.extras[4]))
                result.push_back({prompt.extras[3], {}, screenRect(button)});
        }
    }
    return result;
}
} // namespace

// Integrate UiUi's interactive stacks with the ledger's one-way page snapshots.
// During a transition, keep only the latest request. The native side emits a
// back event only after a user-driven pop/dismiss succeeds, never on cancel.
class GlassLedger::State final : public NavigationControllerDelegate,
                                 public TransitioningDelegate,
                                 public SheetPresentationController::Delegate,
                                 public std::enable_shared_from_this<State> {
  public:
    State(Event event, PathLookup lookup)
        : send(std::move(event)), glyphs(std::make_shared<Glyphs>(std::move(lookup))) {}

    Navigation makeNavigation(bool root) {
        auto navigation = std::make_shared<NavigationController>();
        auto initial = Screen::create(glyphs, send);
        initial->navigationItem()->setLargeTitleDisplayMode(root ? LargeTitleDisplayMode::Inline
                                                                 : LargeTitleDisplayMode::Never);
        navigation->setViewControllers({initial}, false);
        navigation->setDelegate(shared_from_this());
        if (!root)
            navigation->setTransitioningDelegate(shared_from_this());
        navigation->navigationBar()->setTranslucent(true);
        navigation->navigationBar()->setPrefersLargeTitles(root);
        return navigation;
    }

    void didShow(NavigationController &nav, const std::shared_ptr<ViewController> &, bool) override {
        if (&nav != main.get() && &nav != sheet.get())
            return;
        auto &expected = (&nav == main.get()) ? mainDepth : sheetDepth;
        const int count = static_cast<int>(nav.viewControllers().size()) - 1;
        if (count < expected) {
            const int popped = expected - count;
            expected = count;
            // One history selection makes one model change, even when it
            // skips several pages. Sheet dismissal remains a single back.
            emitBack(popped > 1 ? std::to_string(popped) : "");
        }
    }

    std::shared_ptr<Screen> current() const {
        auto nav = sheet ? sheet : main;
        return nav ? std::dynamic_pointer_cast<Screen>(nav->topViewController()) : nullptr;
    }

    bool presentationControllerShouldDismiss(SheetPresentationController &controller) override {
        if (!sheet || sheet->sheetPresentationController().get() != &controller || pending ||
            requestedAlert || alert || dismissing)
            return false;
        const auto editor = current();
        if (!editor || editor->pageHeader().has("saving"))
            return false;
        if (!editor->pageHeader().has("guard"))
            return true;
        // Let the sheet spring back under a single, cancellable draft prompt.
        send(Node{"back", {}, {}});
        return false;
    }

    // The Android dispatcher owns the decision to finish or reverse. UiUi owns
    // the two actual controllers, their appearance callbacks, bar and spring.
    // In particular, don't translate the SurfaceView or replay a synthetic pan.
    struct Preview {
        Row source;
        bool rightEdge, dismissSheet;
        bool committed = false;
        std::shared_ptr<PercentDrivenInteractiveTransition> driver =
            std::make_shared<PercentDrivenInteractiveTransition>();
    };
    std::optional<Preview> preview;

    std::shared_ptr<AnimatedTransitioning>
    animationController(NavigationController &, TransitionOperation operation,
                        const std::shared_ptr<ViewController> &,
                        const std::shared_ptr<ViewController> &) override {
        if (preview && operation == TransitionOperation::Pop)
            return std::make_shared<NavigationTransitionAnimator>(preview->rightEdge);
        return nullptr;
    }

    std::shared_ptr<InteractiveTransitioning>
    interactionController(NavigationController &, const std::shared_ptr<AnimatedTransitioning> &) override {
        return preview ? preview->driver : nullptr;
    }

    std::shared_ptr<AnimatedTransitioning>
    animationControllerForDismissedController(const std::shared_ptr<ViewController> &dismissed) override {
        return preview && preview->dismissSheet && dismissed == sheet
                   ? dismissed->presentationController()->preferredAnimationController(false)
                   : nullptr;
    }

    std::shared_ptr<InteractiveTransitioning>
    interactionControllerForDismissal(const std::shared_ptr<AnimatedTransitioning> &) override {
        return preview ? preview->driver : nullptr;
    }

    void emitBack(std::string history = {}) {
        if (preview && preview->committed) {
            // A replacement snapshot may already be queued behind the settling
            // animation. Never discard it or pop its destination a second time.
            const bool replaced =
                pending && (pending->header != preview->source || pending->reduceMotion || requestedAlert);
            preview.reset();
            if (!replaced)
                pending.reset();
            send(Node{"back", replaced ? "predictiveMenu" : "predictive", {}});
        } else {
            pending.reset();
            send(Node{"back", std::move(history), {}});
        }
    }

    bool beginPreview(bool rightEdge) {
        if (!main || pending || preview || !motionAllowed || alert || requestedAlert || menu || dismissing)
            return false;
        const auto nav = sheet ? sheet : main;
        // Android may first deliver touches to UiUi, then cancel them when it
        // takes the edge. Release only the cancelled interaction before taking
        // ownership. Never interrupt an ordinary push or a committed pop.
        if (const auto coordinator = nav->transitionCoordinator()) {
            const auto context = coordinator->context();
            if (context && context->initiallyInteractive() && context->state() == TransitionState::Cancelling)
                context->completeTransition(false);
        }
        if (main->isTransitioning() || nav->isTransitioning() || !nav->window() || nav->window()->isHidden() ||
            nav->appearanceState() != AppearanceState::Appeared || nav->presentedViewController())
            return false;
        const auto source = current();
        if (!source || source->pageHeader().has("guard") || source->pageHeader().has("saving"))
            return false;
        const auto &stack = nav->viewControllers();
        const bool dismiss = stack.size() == 1;
        if (dismiss && (!sheet || sheet->isModalInPresentation()))
            return false;
        // A recreated stack can have just titles for its parents. Let the
        // model render the real destination on commit instead of showing white.
        const auto target = dismiss ? main->topViewController() : stack[stack.size() - 2];
        const auto parent = std::dynamic_pointer_cast<Screen>(target);
        if (!parent || parent->pageHeader().kind.empty() ||
            parent->pageHeader().value != source->pageHeader().value)
            return false;
        preview = Preview{source->pageHeader(), rightEdge, dismiss};
        if (dismiss)
            sheet->dismiss(true);
        else
            nav->popViewController(true);
        return true;
    }

    bool predictiveBack(BackPhase phase, double progress, bool rightEdge) {
        if (phase == BackPhase::Commit && menu && menu->popSubmenu()) {
            send(Node{"back", "predictiveMenu", {}});
            return true;
        }
        if (phase == BackPhase::Start || phase == BackPhase::Commit) {
            // A long press on the back chevron creates a UiUi-owned history
            // menu outside the ledger's overlay model. Back closes just that
            // menu. An ordinary hardware Back reaches here without a Start.
            if (!preview && !menu && !alert && main && main->window()) {
                using namespace uiui::detail::contextMenu;
                for (const auto &child : main->window()->subviews()) {
                    if (auto history = std::dynamic_pointer_cast<ContextMenuView>(child)) {
                        // A cancelled toolbar menu can still be drawing over
                        // a new page. It no longer owns the next Back event.
                        if (RecordMenu::isReturning(history))
                            continue;
                        if (phase == BackPhase::Start)
                            return false;
                        history->dismiss(DismissalReason::Programmatic, motionAllowed);
                        send(Node{"back", "predictiveMenu", {}});
                        return true;
                    }
                }
            }
            if (phase == BackPhase::Start && !beginPreview(rightEdge))
                return false;
        }
        if (!preview || preview->committed)
            return false;
        // finish() can synchronously complete a fully scrubbed pop.
        const auto driver = preview->driver;
        if (phase == BackPhase::Cancel) {
            preview.reset();
            driver->cancel();
        } else if (phase == BackPhase::Commit) {
            preview->committed = true;
            driver->finish();
        } else {
            // The sheet animator samples a critically damped time curve. Its
            // first third covers most of its travel, leaving room to release.
            const auto t = std::isfinite(progress) ? std::clamp(progress, 0., 1.) : 0.;
            driver->update(preview->dismissSheet ? t * .36 : t);
        }
        return true;
    }

    void showAlert(const Navigation &owner) {
        using Style = AlertAction::Style;
        const auto &prompt = *requestedAlert;
        visibleAlert = prompt;
        alert = AlertController::create(prompt.title, prompt.value);
        // The controller invokes the handler only after dismissal. An Android
        // back gesture or a newer prompt can invalidate the action in flight.
        const auto handler = [weak = weak_from_this(), id = prompt.key](std::string key) {
            return [weak, id, key = std::move(key)](AlertAction &) {
                if (auto state = weak.lock(); state && state->requestedAlert &&
                    state->requestedAlert->key == id && state->visibleAlert &&
                    state->visibleAlert->key == id)
                    state->send(Node{key, {}, {}});
            };
        };
        const bool destructive = prompt.tone == "danger";
        auto cancel = AlertAction::create(prompt.extras[2], Style::Cancel, handler(prompt.extras[1]));
        auto accept = AlertAction::create(prompt.detail, destructive ? Style::Destructive : Style::Default,
                                          handler(prompt.extras[0]));
        alert->addAction(cancel);
        alert->addAction(accept);
        if (prompt.extras.size() == 5)
            alert->addAction(AlertAction::create(prompt.extras[4], Style::Destructive, handler(prompt.extras[3])));
        if (!destructive)
            alert->setPreferredAction(accept);
        owner->present(alert, motionAllowed);
    }

    bool reconcile() {
        if (!main)
            return false;
        // Android schedules each interactive sample. A held finger needs no polling.
        if (main->isTransitioning() || (sheet && sheet->isTransitioning()))
            return !preview || preview->committed;
        if (alert) {
            if (requestedAlert == visibleAlert) {
                // Never present twice while the just-dismissed action is
                // being routed back to the model.
                pending.reset();
                return alert->isBeingPresented() || alert->isBeingDismissed();
            }
            if (alert->isBeingPresented() || alert->isBeingDismissed())
                return true;
            if (auto owner = alert->presentingViewController()) {
                owner->dismiss(motionAllowed);
                return true;
            }
            alert.reset();
            visibleAlert.reset();
        }
        if (sheet && !main->presentedViewController()) {
            sheet.reset();
            sheetDepth = 0;
            if (!dismissing) {
                if (!preview)
                    requestedAlert.reset();
                emitBack();
            }
            dismissing = false;
        }
        if (menu) {
            if (!pending || menu->matches(pending->header)) {
                pending.reset();
                menu->resumeAfterOutsideTap(send);
                return menu->moving();
            }
            if (menu->close(!pending->reduceMotion, &*pending))
                return true;
            menu.reset();
            current()->body()->setMenuBackdrop(false);
        }
        if (!pending && requestedAlert) {
            auto owner = sheet ? sheet : main;
            if (owner->appearanceState() == AppearanceState::Appeared)
                showAlert(owner);
            return true;
        }
        if (!pending)
            return false;
        if (main->appearanceState() != AppearanceState::Appeared)
            return true;
        const auto &header = pending->header;
        const bool overlay = isOverlay(header);
        const bool modal = header.has("modal");
        const bool wantsSheet = usesSheet(header);
        const bool animated = !pending->reduceMotion;
        // Drafts can be dragged, but the presentation delegate vetoes dismissal
        // until the user chooses. Nested pickers and writes stay pinned.
        const bool nested = modal && header.has("nested");
        const bool guarded = header.has("saving") || nested || (modal && overlay);
        if (sheet && !wantsSheet) {
            dismissing = true;
            sheet->dismiss(animated);
            return true;
        }
        if (!sheet && overlay && !modal && header.extras.size() > 2 && !header.extras[2].empty()) {
            const auto window = main->view()->window();
            if (window) {
                for (const auto &anchor : current()->nodes()) {
                    if (anchor.key != header.extras[2])
                        continue;
                    const Style style{glyphs,
                                      send,
                                      pending->scale,
                                      pending->dark,
                                      pending->highContrast,
                                      pending->reduceMotion};
                    menu = ChoiceMenu::present(window, anchor.bounds, style, *pending, main->navigationBar());
                    if (menu) {
                        if (animated && header.has("commands"))
                            current()->body()->setMenuBackdrop(true);
                        pending.reset();
                        return true;
                    }
                    break;
                }
            }
        }
        // No live bar anchor, or the user needs high contrast. Keep both sort
        // choices reachable inline with a non-interactive heading in the sheet.
        if (header.has("commands")) {
            for (auto &row : pending->rows)
                if (row.has("submenu")) {
                    row.kind = "section";
                    row.flags.clear();
                }
        }
        if (!sheet && wantsSheet) {
            sheet = makeNavigation(false);
            sheetDepth = 0;
            const int levels = int(nested) + int(modal && overlay);
            const bool restore = levels > 0 && int(covered.size()) == levels &&
                                 (header.key == covered.back().header.key ||
                                  header.key == covered.back().header.key + "/overlay");
            standaloneOverlay = overlay && !nested && !restore;
            sheet->setModalInPresentation(guarded);
            sheet->setModalPresentationStyle(PresentationStyle::PageSheet);
            // Inset the entire stack so the title, glass and hit areas move together.
            sheet->setAdditionalSafeAreaInsets({12, 0, 0, 0});
            if (nested || restore) {
                auto stack = sheet->viewControllers();
                sheetDepth = levels;
                for (int i = 0; i < levels; ++i) {
                    if (restore)
                        std::static_pointer_cast<Screen>(stack.back())->bind(covered[i], false, i == 0);
                    stack.push_back(Screen::create(glyphs, send));
                }
                sheet->setViewControllers(std::move(stack), false);
            }
            covered.clear();
            current()->bind(*pending, false, sheetDepth == 0);
            if (auto presentation = sheet->sheetPresentationController()) {
                presentation->setDelegate(shared_from_this());
                // A single-height editor closes with the real navigation item or a swipe.
                presentation->setDetents({SheetPresentationController::Detent::large()});
                presentation->setPrefersGrabberVisible(false);
            }
            pending.reset();
            main->present(sheet, animated);
            return true;
        }

        const auto nav = wantsSheet ? sheet : main;
        auto &expected = wantsSheet ? sheetDepth : mainDepth;
        if (!overlay)
            standaloneOverlay = false;
        const int next = wantsSheet ? int(nested) + int(modal && overlay && !standaloneOverlay) : depth(header);
        if (sheet && sheet->isModalInPresentation() != guarded) {
            sheet->setModalInPresentation(guarded);
            if (auto presentation = sheet->sheetPresentationController())
                presentation->setPrefersGrabberVisible(false);
        }
        const bool root = !wantsSheet && !header.has("popup") && next == 0;
        const bool close = (wantsSheet || header.has("popup")) && next == 0;
        const int actual = static_cast<int>(nav->viewControllers().size()) - 1;
        expected = next;
        if (actual > next) {
            auto destination = std::dynamic_pointer_cast<Screen>(nav->viewControllers().at(next));
            destination->bind(*pending, root, close);
            nav->popToViewController(destination, animated);
        } else if (actual < next) {
            auto destination = Screen::create(glyphs, send);
            destination->bind(*pending, root, close);
            if (actual + 1 == next)
                nav->pushViewController(destination, animated);
            else {
                // Recreation can restore the model directly at a nested editor.
                auto stack = nav->viewControllers();
                while (int(stack.size()) < next)
                    stack.push_back(Screen::create(glyphs, send));
                stack.push_back(destination);
                nav->setViewControllers(std::move(stack), false);
            }
        } else {
            current()->bind(*pending, root, close);
        }
        // Kotlin can restore a deep stack without first rendering its parents.
        // Its header includes their current titles from root to nearest parent.
        if (!wantsSheet) {
            const auto &stack = nav->viewControllers();
            for (size_t i = 0; i + 1 < stack.size() && 4 + i < header.extras.size(); ++i) {
                if (!header.extras[4 + i].empty())
                    std::static_pointer_cast<Screen>(stack[i])->setNavigationTitle(header.extras[4 + i]);
            }
        }
        pending.reset();
        return requestedAlert.has_value();
    }

    Event send;
    std::shared_ptr<Glyphs> glyphs;
    Navigation main, sheet;
    std::shared_ptr<AlertController> alert;
    std::optional<Row> requestedAlert, visibleAlert;
    bool motionAllowed = true;
    std::unique_ptr<ChoiceMenu> menu;
    std::optional<Page> pending;
    std::vector<Page> covered;
    int mainDepth = 0, sheetDepth = 0;
    bool dismissing = false, standaloneOverlay = false;
};

GlassLedger::GlassLedger(Event event, PathLookup path)
    : state_(std::make_shared<State>(std::move(event), std::move(path))) {
}

GlassLedger::~GlassLedger() = default;

std::shared_ptr<uiui::ViewController> GlassLedger::root() {
    if (!state_->main)
        state_->main = state_->makeNavigation(true);
    return state_->main;
}

void GlassLedger::update(Page page, std::vector<Page> covered) {
    if (!state_->sheet && page.header.has("modal")) {
        if (!covered.empty())
            state_->covered = std::move(covered);
    } else {
        state_->covered.clear();
    }
    state_->requestedAlert.reset();
    state_->motionAllowed = !page.reduceMotion;
    if (!page.rows.empty() && page.rows.back().kind == "alert") {
        if (page.rows.back().extras.size() >= 3)
            state_->requestedAlert = std::move(page.rows.back());
        page.rows.pop_back();
    }
    if (state_->preview && (state_->requestedAlert || page.reduceMotion ||
                            page.header != state_->preview->source))
        predictiveBack(BackPhase::Cancel);
    if (state_->menu && !state_->requestedAlert) {
        if (const auto source = state_->current(); source && source->pageHeader() == page.header)
            state_->menu->returnToRecords(!page.reduceMotion);
    }
    state_->pending = std::move(page);
}

void GlassLedger::didDispatchPointer() {
    // Selection callbacks run inline during pointer dispatch. At this point
    // we can distinguish a cancelled menu from a real command without a tick.
    if (state_->menu)
        state_->menu->resumeAfterOutsideTap(state_->send);
}

void GlassLedger::trimMemory() {
    // A sheet or pushed screen may currently cover the tab owner.
    if (state_->main && !state_->main->viewControllers().empty()) {
        if (auto root = std::dynamic_pointer_cast<Screen>(state_->main->viewControllers().front()))
            root->body()->dropInactiveTabs();
    }
}

bool GlassLedger::reconcile() {
    return state_->reconcile();
}

bool GlassLedger::predictiveBack(BackPhase phase, double progress, bool rightEdge) {
    return state_->predictiveBack(phase, progress, rightEdge);
}

bool GlassLedger::hasPredictiveBack() const {
    return state_->preview.has_value();
}

bool GlassLedger::hasPendingPage() const {
    return state_->pending.has_value() || state_->requestedAlert != state_->visibleAlert;
}

std::vector<Node> GlassLedger::nodes() {
    // Transient frames can still contain the outgoing screen or a partially mounted sheet.
    if (state_->pending || (state_->main && state_->main->isTransitioning()) ||
        (state_->sheet && state_->sheet->isTransitioning()))
        return {};
    if (state_->alert && state_->visibleAlert)
        return alertNodes(state_->alert, *state_->visibleAlert);
    if (state_->requestedAlert)
        return {};
    if (state_->menu)
        return state_->menu->nodes();
    auto active = state_->current();
    return active ? active->nodes() : std::vector<Node>{};
}

std::optional<ipr::Rect> GlassLedger::textRect(std::string_view key) {
    if (auto page = state_->current())
        return page->body()->textRect(key);
    return {};
}

void GlassLedger::focus(const std::string &key) {
    if (auto page = state_->current())
        page->body()->focus(key);
}

bool GlassLedger::activateCommand(const std::string &key) {
    return state_->menu && state_->menu->activate(key);
}

bool GlassLedger::scroll(bool forward) {
    if (state_->menu)
        return state_->menu->scroll(forward);
    if (state_->requestedAlert || state_->alert)
        return false;
    if (auto page = state_->current())
        return page->body()->scroll(forward);
    return false;
}
} // namespace ledger
