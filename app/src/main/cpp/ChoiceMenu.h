#pragma once

#include "CategoryPalette.h"
#include "RecordMenu.h"

namespace ledger::rows {

// Compact choices are a transient control layer, not another navigation stack.
// The source row stays mounted. Its trailing value drives the whole platter's
// opening and closing transform, including its content and backdrop.
class ChoiceMenu final {
  public:
    static std::unique_ptr<ChoiceMenu> present(const ViewPtr &parent, Rect source, const Style &style,
                                               const Page &page, const std::shared_ptr<NavigationBar> &bar) {
        if (page.header.has("commands")) {
            auto menu = std::make_unique<ChoiceMenu>();
            menu->records_ = RecordMenu::present(bar, source, style, page);
            if (!menu->records_)
                return {};
            menu->header_ = page.header;
            return menu;
        }
        if (page.header.has("category")) {
            auto menu = std::make_unique<ChoiceMenu>();
            menu->palette_ = CategoryPalette::present(parent, source, style, page, menu->targets_);
            if (!menu->palette_)
                return {};
            menu->header_ = page.header;
            menu->host_ = menu->palette_;
            return menu;
        }
        const auto insets = parent->safeAreaInsets();
        const auto size = parent->bounds().size;
        const auto top = insets.top + 10;
        const auto bottom = size.height - insets.bottom - 10;
        const auto right = size.width - insets.right - 16;
        const auto left = insets.left + 16;
        const auto itemHeight = std::max(44., std::ceil(style.type(17) * 1.55 + 15));
        const auto h = itemHeight * page.rows.size() + 14.;
        // If Dynamic Type, keyboard or localization needs more room, use the
        // regular scrollable selector. Never shrink or truncate option labels.
        if (page.rows.empty() || page.rows.size() > 14 || h > bottom - top || right - left < 218)
            return {};
        double w = 218;
        size_t checked = 0;
        for (size_t i = 0; i < page.rows.size(); ++i) {
            const auto &row = page.rows[i];
            if (row.kind != "line" || !row.has("tap") || !row.has("plain"))
                return {};
            if (row.value == "✓")
                checked = i;
            w = std::max(w, width(row.title, style.type(17)) + 70);
        }
        if (w > right - left)
            return {};
        const double end = source.origin.x + source.size.width;
        const ipr::Point from{end - std::min(58., source.size.width / 2),
                              source.origin.y + source.size.height / 2};
        const auto x = std::clamp(end - w, left, right - w);
        const auto y = std::clamp(from.y - (checked + .5) * itemHeight - 7, top, bottom - h);
        auto menu = std::make_unique<ChoiceMenu>();
        menu->header_ = page.header;
        menu->source_ = from;
        menu->destination_ = {x + w / 2, y + h / 2};
        menu->reduced_ = style.reduced;
        menu->host_ = std::make_shared<View>();
        menu->host_->setFrame(parent->bounds());
        parent->addSubview(menu->host_);
        auto dismiss = std::make_shared<Control>();
        dismiss->setFrame(menu->host_->bounds());
        dismiss->setBackgroundColor(Color(0, 0, 0, style.dark ? .17 : .065));
        dismiss->addAction([send = style.send](auto) { send(Node{"back", {}, {}}); },
                           ControlEvent::TouchUpInside);
        menu->host_->addSubview(dismiss);
        menu->shade_ = dismiss;
        auto surface = glass(style, menu->host_, {x, y, w, h}, 27);
        menu->panel_ = surface.outer;
        // Keep a reachable dismissal target in the free margin for TalkBack.
        menu->targets_.push_back({"back", {}, dismiss, Rect{0, top, x, std::min(55., bottom - top)}});
        for (size_t i = 0; i < page.rows.size(); ++i) {
            const auto &row = page.rows[i];
            auto option = std::make_shared<RowControl>();
            option->setFrame({5, 7 + i * itemHeight, w - 10, itemHeight});
            surface.content->addSubview(option);
            if (row.value == "✓")
                label(option, "✓", {7, 0, 26, itemHeight}, style.type(16), style.primary(),
                      FontWeight::Semibold, TextAlignment::Center);
            label(option, row.title, {38, 0, w - 62, itemHeight}, style.type(17), style.primary());
            tap(option, style, row);
            menu->targets_.push_back({row.key, {}, option});
        }
        if (!style.reduced) {
            menu->setOpen(false);
            menu->animate(true);
        }
        return menu;
    }

    ~ChoiceMenu() {
        if (host_)
            host_->removeFromSuperview();
    }

    bool matches(const Row &header) const {
        return !closing_ && header_ == header && (!records_ || records_->mounted());
    }
    bool moving() const {
        if (records_)
            return records_->moving();
        return palette_ ? palette_->moving() : motion_.isRunning();
    }

    bool scroll(bool forward) { return records_ && !closing_ && records_->scroll(forward); }

    bool popSubmenu() { return records_ && !closing_ && records_->popSubmenu(); }

    void resumeAfterOutsideTap(const Event &send) {
        if (records_ && !closing_)
            records_->resumeAfterOutsideTap(send);
    }

    bool activate(const std::string &key) {
        return records_ && !closing_ && records_->activate(key);
    }

    // Android may enqueue the next down/up immediately after a page update,
    // before the renderer gets another display tick.
    void returnToRecords(bool animated) {
        if (records_ && !closing_) {
            closing_ = true;
            records_->close(animated, true);
        }
    }

    bool close(bool animated, const Page *destination) {
        if (!closing_) {
            closing_ = true;
            if (records_) {
                records_->close(animated);
                return moving();
            }
            if (palette_) {
                palette_->close(animated, destination);
                return moving();
            }
            shade_->setEnabled(false);
            panel_->setUserInteractionEnabled(false);
            if (animated && !reduced_)
                animate(false);
            else
                motion_.cancel();
        }
        return moving();
    }

    std::vector<Node> nodes() const {
        if (records_)
            return records_->nodes();
        std::vector<Node> result;
        if (!closing_ && !moving())
            for (const auto &target : targets_)
                result.push_back({target.key, target.value, target.bounds()});
        return result;
    }

  private:
    void setOpen(bool open) {
        const auto scale = open ? 1. : .24;
        panel_->setCenter(open ? destination_ : source_);
        panel_->setTransform(ipr::Transform3D::scale(scale, scale));
        panel_->setAlpha(open ? 1 : 0);
        shade_->setAlpha(open ? 1 : 0);
    }

    void animate(bool open) {
        // A system Back during presentation reverses from the current frame.
        const AnimationOptions follow(AnimationCurve::EaseOut, 1, false, false, false, true);
        motion_ = View::animateSpring(open ? .36 : .26, open ? .10 : 0, 0, 0, follow,
                                      [this, open] { setOpen(open); });
    }

    Row header_;
    bool closing_ = false, reduced_ = false;
    ipr::Point source_{}, destination_{};
    ViewPtr host_, panel_;
    std::shared_ptr<CategoryPalette> palette_;
    std::unique_ptr<RecordMenu> records_;
    std::shared_ptr<Control> shade_;
    std::vector<Target> targets_;
    ViewAnimation motion_;
};

} // namespace ledger::rows
