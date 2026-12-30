#pragma once

#include "LedgerRows.h"
#include "Source/Menus/ContextMenu/Internal/ContextMenuView.h"
#include "UiUi/Views/NavigationBar/NavigationBar.h"

namespace ledger::rows {

// A short-lived adapter between Kotlin's overlay and the pinned UiUi bar menu.
// The bar owns the source platter, lens, portals, tap tracking and both morphs.
// Use the live list for accessibility, including when a short window scrolls it.
class RecordMenu final {
    using MenuView = uiui::detail::contextMenu::ContextMenuView;
    using List = uiui::detail::contextMenu::ListView;
    using Reason = uiui::detail::contextMenu::DismissalReason;
    using Elements = std::vector<std::shared_ptr<MenuElement>>;
    static constexpr std::string_view submenuPrefix = "ledger.records.submenu.";

  public:
    static bool isReturning(const std::shared_ptr<MenuView> &view) {
        return view && view->isDismissing() && view->menu() &&
               view->menu()->identifier().starts_with("ledger.records.");
    }

    static void finishReturn(const std::shared_ptr<Window> &window) {
        if (!window)
            return;
        for (const auto &child : window->subviews()) {
            auto view = std::dynamic_pointer_cast<MenuView>(child);
            if (isReturning(view))
                view->dismiss(Reason::Programmatic, false);
        }
    }

    static std::unique_ptr<RecordMenu> present(const std::shared_ptr<NavigationBar> &bar,
                                               Rect source, const Style &style, const Page &page) {
        // Keep the scrollable, opaque selector when contrast takes priority.
        if (!bar || !bar->topItem() || bar->isTransitioning() || !bar->window() ||
            style.contrast || page.rows.empty() || page.header.extras.size() < 3)
            return {};
        const auto window = bar->window();
        const auto &key = page.header.extras[2];
        const auto &items = bar->topItem()->rightBarButtonItems();
        const auto item = std::find_if(items.begin(), items.end(), [&](const auto &candidate) {
            return candidate->identifier() == key && candidate->isEnabled();
        });
        if (item == items.end())
            return {};
        const auto center = window->convertPointToView(
            {source.origin.x + source.size.width / 2, source.origin.y + source.size.height / 2}, bar);
        auto target = center ? bar->hitTest(*center) : nullptr;
        while (target && target != bar && !std::dynamic_pointer_cast<Button>(target))
            target = target->superview();
        const auto button = std::dynamic_pointer_cast<Button>(target);
        if (!button || button->currentImage() != (*item)->image())
            return {};

        const auto selected = std::make_shared<std::string>("back");
        Elements sections, actions;
        const auto finishSection = [&] {
            if (!actions.empty()) {
                sections.push_back(Menu::create({}, {}, {}, MenuOptions::DisplayInline, std::move(actions)));
                actions.clear();
            }
        };
        const auto leaf = [&](const Row &row) {
            const auto icon = row.icon.empty() ? nullptr : style.glyphs->icon(row.icon, 20);
            auto action = Action::create(row.title, icon, row.key,
                                         [selected](Action &a) { *selected = a.identifier(); });
            action->setSubtitle(row.detail);
            if (row.has("selected"))
                action->setState(MenuElementState::On);
            if (row.has("disabled"))
                action->setAttributes(MenuElementAttributes::Disabled);
            return action;
        };
        for (size_t i = 0; i < page.rows.size(); ++i) {
            const auto &row = page.rows[i];
            if (!row.has("command") || !row.has("tap") || row.has("option"))
                return {};
            if (row.has("divider"))
                finishSection();
            if (!row.has("submenu")) {
                actions.push_back(leaf(row));
                continue;
            }
            // The children immediately follow their parent in the same flat
            // model used by the scrollable fallback. UiUi owns the submenu
            // stack, its row-to-title spring and the single checkmark.
            Elements children;
            while (i + 1 < page.rows.size() && page.rows[i + 1].has("option")) {
                const auto &option = page.rows[++i];
                if (!option.has("command") || !option.has("tap") || option.has("submenu"))
                    return {};
                children.push_back(leaf(option));
            }
            if (children.empty())
                return {};
            auto options = MenuOptions::SingleSelection;
            // UiUi's submenu springs run independently of root presentation.
            // Inline the same choices when Android disables animations.
            if (style.reduced)
                options = options | MenuOptions::DisplayInline;
            auto child = Menu::create(row.title, style.glyphs->icon(row.icon, 20),
                                      std::string(submenuPrefix) + row.key, options, std::move(children));
            child->setSubtitle(row.detail);
            actions.push_back(std::move(child));
        }
        finishSection();
        auto result = std::make_unique<RecordMenu>();
        result->selected_ = selected;
        result->item_ = *item;
        // A selection can open another sheet. While the menu collapses, never
        // deliver a second tap to the still-visible transaction underneath.
        result->shield_ = std::make_shared<View>();
        result->shield_->setFrame(window->bounds());
        const auto id = style.reduced ? "ledger.records.reduced" : "ledger.records.full";
        result->item_->setAction({});
        result->item_->setMenu(Menu::create({}, {}, id, MenuOptions::None, std::move(sections)));
        button->sendActionsForControlEvents(ControlEvent::PrimaryActionTriggered);
        result->item_->setAction([send = style.send, key] { send(Node{key, {}, {}}); });
        const auto children = window->subviews();
        for (size_t i = 0; i < children.size(); ++i) {
            auto view = std::dynamic_pointer_cast<MenuView>(children[i]);
            if (!view || view->menu() != result->item_->menu())
                continue;
            // NavigationBar can reuse a still-collapsing menu in place. The
            // new shield must be below it even when no new view was added.
            window->insertSubview(result->shield_, i);
            result->view_ = view;
            result->setTypeScale(style.scale);
            // UiUi invokes a selection as dismissal begins. Keep its shield
            // until the glass returns, then deliver exactly one command.
            view->setDidDismiss([send = style.send, selected, shield = result->shield_, item = result->item_] {
                shield->removeFromSuperview();
                item->setMenu({});
                send(Node{*selected, {}, {}});
            });
            return result;
        }
        return {};
    }

    ~RecordMenu() {
        close(false);
        if (item_)
            item_->setMenu({});
        if (shield_)
            shield_->removeFromSuperview();
    }

    bool mounted() const { return view_ && view_->superview(); }
    bool moving() const { return mounted() && (!view_->isPresented() || view_->isDismissing()); }

    void resumeAfterOutsideTap(const Event &send) {
        // By the next scene pass UiUi has finished dispatching the initiating
        // gesture and its synchronous selection callback. Only a cancellation
        // leaves "back". The menu is already non-interactive and owns that
        // touch until up. Let a *new* gesture hit the records page even if
        // submitting the last frames of the closing lens takes a long time.
        if (mounted() && view_->isDismissing() && resumeSource())
            send(Node{"back", {}, {}});
    }

    bool popSubmenu() {
        if (!mounted() || view_->isDismissing() || !view_->submenuDepth())
            return false;
        const auto list = view_->currentListView();
        // UiUi retains a closing list during the spring but immediately
        // disables it. A second Back belongs to the enclosing menu.
        if (!list || !list->isUserInteractionEnabled())
            return false;
        view_->popSubmenu();
        return true;
    }

    bool activate(const std::string &key) {
        if (!mounted() || moving() || key.empty())
            return false;
        const auto list = view_->currentListView();
        if (!list || !list->isUserInteractionEnabled())
            return false;
        // TalkBack can retain a virtual item from the previous menu level.
        // Only accept a command still present in this list, never its header.
        for (const auto &element : list->highlightableElements()) {
            if (element != list->menu() && commandKey(element) == key && visibleRow(list, *element)) {
                view_->selectElement(element);
                return true;
            }
        }
        return false;
    }

    void close(bool animated, bool returningToSource = false) {
        if (!mounted())
            return;
        // A model change (for example, system Back) already consumed the exit.
        view_->setDidDismiss({});
        view_->dismiss(Reason::Programmatic, animated);
        if (returningToSource)
            resumeSource();
    }

    std::vector<Node> nodes() const {
        std::vector<Node> result;
        if (moving() || !mounted())
            return result;
        const auto list = view_->currentListView();
        if (!list || !list->isUserInteractionEnabled())
            return result;
        if (!view_->submenuDepth())
            appendDismissTarget(result, screenRect(list));
        for (const auto &element : list->highlightableElements()) {
            if (auto rect = visibleRow(list, *element)) {
                if (element == list->menu())
                    result.push_back({"back", "submenu", *rect});
                else if (auto key = commandKey(element); !key.empty())
                    result.push_back({std::move(key), "command", *rect});
            }
        }
        return result;
    }

    bool scroll(bool forward) {
        if (!mounted() || moving())
            return false;
        const auto list = view_->currentListView();
        if (!list || !list->isUserInteractionEnabled() || !list->scrollsContent())
            return false;
        auto elements = list->highlightableElements();
        if (!forward)
            std::reverse(elements.begin(), elements.end());
        for (const auto &element : elements) {
            const auto row = list->rectForElement(*element);
            if (row && (forward ? row->origin.y + row->size.height > list->bounds().size.height
                                : row->origin.y < 0)) {
                list->scrollToElement(*element);
                return true;
            }
        }
        return false;
    }

  private:
    bool resumeSource() {
        if (*selected_ != "back")
            return false;
        selected_->clear();
        view_->setDidDismiss({});
        shield_->removeFromSuperview();
        item_->setMenu({});
        // The window retains the non-interactive view until finishDismissal.
        // Release the adapter now so a new page can bind immediately and the
        // bar can reverse the live morph on a second tap. The old destructor
        // must neither force the animation to end nor clear a replacement.
        view_.reset();
        item_.reset();
        return true;
    }

    static std::optional<Rect> visibleRow(const std::shared_ptr<List> &list, const MenuElement &element) {
        // UiUi expands the submenu clip around an already laid out list.
        // Rows below the moving glass edge can't be hit or read yet.
        const auto row = list->rectForElement(element);
        if (!row)
            return {};
        const auto rect = screenRect(list, *row);
        if (!rect)
            return {};
        const auto clip = screenRect(list->superview());
        const auto left = std::max(clip.origin.x, rect->origin.x);
        const auto top = std::max(clip.origin.y, rect->origin.y);
        const auto right = std::min(clip.origin.x + clip.size.width, rect->origin.x + rect->size.width);
        const auto bottom = std::min(clip.origin.y + clip.size.height, rect->origin.y + rect->size.height);
        if (right - left < 1 || bottom - top < 1)
            return {};
        return Rect{left, top, right - left, bottom - top};
    }

    static std::string commandKey(const std::shared_ptr<MenuElement> &element) {
        if (const auto action = std::dynamic_pointer_cast<Action>(element))
            return action->identifier();
        if (const auto menu = std::dynamic_pointer_cast<Menu>(element);
            menu && menu->identifier().starts_with(submenuPrefix))
            return menu->identifier().substr(submenuPrefix.size());
        return {};
    }

    void appendDismissTarget(std::vector<Node> &result, Rect frame) const {
        const auto right = frame.origin.x + frame.size.width;
        const auto safe = view_->safeAreaInsets();
        const auto leftSpace = frame.origin.x - safe.left;
        const auto rightSpace = view_->bounds().size.width - safe.right - right;
        const auto side = std::max(leftSpace, rightSpace);
        const auto floor = frame.origin.y + frame.size.height;
        const auto below = view_->bounds().size.height - safe.bottom - floor;
        // The exposed margin dismisses the root. Submenus have an actual
        // title row to go back, so they don't need a second virtual target.
        if (side < 44 && below >= 44)
            result.push_back({"back", {}, {frame.origin.x, floor, frame.size.width, 44}});
        else if (side > 0)
            result.push_back({"back", {}, {rightSpace > leftSpace ? right : safe.left, frame.origin.y,
                                           side, std::min(54., frame.size.height)}});
    }

    void setTypeScale(double scale) {
        if (scale == 1)
            return;
        auto traits = view_->traitOverrides();
        double best = 1e6;
        using Size = ContentSizeCategory;
        // Pick the nearest UiUi Dynamic Type body size to Android's font scale.
        for (auto i = int(Size::ExtraSmall); i <= int(Size::AccessibilityExtraExtraExtraLarge); ++i) {
            auto candidate = traits;
            candidate.preferredContentSizeCategory = Size(i);
            const auto size = Font::preferredFont(FontTextStyle::Body, candidate).pointSize();
            const auto difference = std::abs(size - 17 * scale);
            if (difference < best) {
                best = difference;
                traits = candidate;
            }
        }
        view_->setTraitOverrides(traits);
        view_->setNeedsLayout();
        view_->layoutIfNeeded();
    }

    std::shared_ptr<BarButtonItem> item_;
    std::shared_ptr<std::string> selected_;
    std::shared_ptr<MenuView> view_;
    ViewPtr shield_;
};

} // namespace ledger::rows
