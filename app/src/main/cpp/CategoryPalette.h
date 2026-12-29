#pragma once

#include "LedgerRows.h"
#include "UiUi/Animation/SpringState.h"

namespace ledger::rows {

// The selected symbol and name travel between the quick-entry capsule and
// their grid position. A single spring also drives the glass sampling bounds,
// corner radius, dimming and reveal, including when Back interrupts opening.
class CategoryPalette final : public View {
  public:
    static std::shared_ptr<CategoryPalette> present(const ViewPtr &parent, Rect source, const Style &s,
                                                     const Page &page, std::vector<Target> &targets) {
        const auto count = page.rows.size();
        if (!count || count > 14 || source.size.height < 36)
            return {};
        const auto safe = parent->safeAreaInsets();
        const auto size = parent->bounds().size;
        const auto left = safe.left + 16, right = size.width - safe.right - 16;
        const auto top = safe.top + 10, bottom = size.height - safe.bottom - 10;
        constexpr double pad = 10;
        const double font = s.type(16);
        double minimum = 70;
        size_t selected = count;
        std::vector<Tile> tiles;
        tiles.reserve(count);
        for (size_t i = 0; i < count; ++i) {
            const auto &row = page.rows[i];
            if (row.kind != "line" || !row.has("tap") || !row.has("plain"))
                return {};
            if (row.value == "✓")
                selected = i;
            const auto textW = width(row.title, font, FontWeight::Medium);
            const auto capsule = categoryCapsule(source, s, row.title);
            if (textW > capsule.size.width - 61 || row.title.find_first_of("\r\n") != std::string::npos)
                return {};
            minimum = std::max(minimum, textW + 10);
            tiles.push_back({{}, capsule, row.title, s.tone(row.tone)});
        }

        // Use fewer columns before giving up on the grid. A full scrollable
        // selector remains available for long names, large text and the IME.
        const auto span = right - left - 2 * pad;
        if (selected == count || span < minimum)
            return {};
        size_t columns = std::min<size_t>(4, count);
        while (columns * minimum > span)
            --columns;
        const size_t rows = (count + columns - 1) / columns;
        columns = (count + rows - 1) / rows;
        const auto cellW = std::min(std::max(84., minimum), std::floor(span / columns));
        const auto labelH = std::ceil(font * 1.45) + 2;
        const auto cellH = 56 + labelH;
        const auto w = 2 * pad + columns * cellW, h = 2 * pad + rows * cellH;
        if (h > bottom - top - 44)
            return {};

        auto palette = std::make_shared<CategoryPalette>();
        palette->tiles_ = std::move(tiles);
        palette->active_ = selected;
        palette->dark_ = s.dark;
        palette->reduced_ = s.reduced;
        palette->setFrame(parent->bounds());
        // Balance incomplete rows, e.g. seven income categories form 4 + 3.
        for (size_t r = 0, i = 0; r < rows; ++r) {
            const size_t n = count / rows + (r < count % rows);
            const auto start = (w - n * cellW) / 2;
            for (size_t c = 0; c < n; ++c, ++i)
                palette->tiles_[i].slot = {start + c * cellW, pad + r * cellH, cellW, cellH};
        }
        const auto &current = palette->tiles_[selected];
        const auto x = std::clamp(source.origin.x + source.size.width - w, left, right - w);
        const auto mid = current.capsule.origin.y + current.capsule.size.height / 2;
        auto y = std::clamp(mid - current.slot.origin.y - cellH / 2, top, bottom - h);
        // Keep an unoccluded dismissal target even with a short IME viewport.
        if (y - top < 44 && bottom - y - h < 44)
            y = y - top > bottom - y - h ? top + 44 : bottom - h - 44;
        palette->expanded_ = {x, y, w, h};
        // Transfer only the capsule. Leaving the old value in the backdrop
        // would expose its leading edge when returning to a shorter name.
        const auto center = current.capsule.origin.x + current.capsule.size.width / 2;
        auto anchor = std::dynamic_pointer_cast<CategoryControl>(parent->hitTest({center, mid}));
        if (anchor && screenRect(anchor) == source) {
            palette->source_ = anchor;
            anchor->setPaletteVisible(true);
        }
        parent->addSubview(palette);

        // Keep the host intercepting touches until the model replaces this
        // overlay. Two releases in a single Android input batch commit once.
        auto style = s;
        style.send = [weak = std::weak_ptr{palette}, send = s.send](const Node &node) {
            if (auto owner = weak.lock(); owner && owner->accepting_) {
                owner->stopTracking();
                send(node);
            }
        };
        auto shade = std::make_shared<Control>();
        palette->shade_ = shade;
        shade->setFrame(palette->bounds());
        shade->addAction([send = style.send](auto) { send(Node{"back", {}, {}}); },
                         ControlEvent::TouchUpInside);
        palette->addSubview(shade);
        const auto backY = y - top >= 44 ? top : bottom - 44;
        targets.push_back({"back", {}, shade, Rect{left, backY, 52, 44}});

        palette->surface_ = glass(s, palette, current.capsule, current.capsule.size.height / 2);
        if (auto view = std::dynamic_pointer_cast<VisualEffectView>(palette->surface_.outer))
            view->setGlassTintAmountOverride(.32);
        const auto content = palette->surface_.content;
        content->setClipsToBounds(true);
        palette->selection_ = block(content, {}, {}, 18);
        for (size_t i = 0; i < count; ++i) {
            auto &tile = palette->tiles_[i];
            const auto &row = page.rows[i];
            auto button = std::make_shared<Option>();
            button->press = tile.ink.withAlphaComponent(s.dark ? .23 : .14);
            button->reduced = s.reduced;
            button->setFrame(tile.slot);
            round(button, 19);
            content->addSubview(button);
            tile.button = button;
            tile.disc = block(button, {cellW / 2 - 19, 9, 38, 38},
                              tile.ink.withAlphaComponent(s.dark ? .16 : .10), 19);
            tile.symbol = block(button, {cellW / 2 - 12, 16, 24, 24});
            glyph(s, tile.symbol, row.icon, tile.symbol->bounds(), tile.ink);
            tile.name = label(button, row.title, {3, 48, cellW - 6, labelH}, font, s.primary(),
                              FontWeight::Medium, TextAlignment::Center);
            tap(button, style, row);
            targets.push_back({row.key, {}, button});
        }
        palette->check_ = block(content, {0, 0, 16, 16}, {}, 8);
        glyph(s, palette->check_, "Check", {2, 2, 12, 12}, s.dark ? Color::black() : Color::white());
        palette->arrows_ = block(content, {0, 0, 14, 14});
        glyph(s, palette->arrows_, "Chevrons", palette->arrows_->bounds(), s.secondary());
        palette->setOpen(true, !s.reduced);
        return palette;
    }

    bool moving() const { return progress_.isRunning(); }

    void close(bool animated, const Page *destination) {
        stopTracking();
        // Take the committed value from the destination, including selections
        // made by TalkBack. An interrupted opening returns to the same capsule.
        if (destination && !moving()) {
            for (const auto &row : destination->rows) {
                if (row.kind != "category")
                    continue;
                for (size_t i = 0; i < tiles_.size(); ++i)
                    if (tiles_[i].nameText == row.value)
                        active_ = i;
                break;
            }
        }
        setOpen(false, animated && !reduced_);
    }

  private:
    class Option final : public Control {
      public:
        Color press;
        bool reduced = false;

        // The default 70pt allowance would also accept the adjacent cell.
        bool pointMostlyInside(ipr::Point point, const uiui::Event *) const override {
            return pointInside(point);
        }

      protected:
        void stateDidChange() override {
            Control::stateDidChange();
            setBackgroundColor(isHighlighted() ? press : Color::clear());
            const auto scale = isHighlighted() && !reduced ? .95 : 1.;
            setTransform(ipr::Transform3D::scale(scale, scale));
        }
    };

    struct Tile {
        Rect slot, capsule;
        std::string nameText;
        Color ink;
        std::shared_ptr<Option> button;
        ViewPtr disc, symbol, name;
    };

    void didMoveFromWindow(const ViewPtr &from, const ViewPtr &to) override {
        View::didMoveFromWindow(from, to);
        if (!to) {
            if (auto source = source_.lock())
                source->setPaletteVisible(false);
            source_.reset();
        }
    }

    void stopTracking() {
        accepting_ = false;
        shade_->setEnabled(false);
        surface_.outer->setUserInteractionEnabled(false);
        for (const auto &tile : tiles_)
            tile.button->cancelTouchTracking();
    }

    void setOpen(bool open, bool animated) {
        if (animated)
            progress_.retarget(open ? 1. : 0., open ? .32 : .24, open ? .84 : .93);
        else
            progress_.snap(open ? 1. : 0.);
        drawProgress();
        if (moving())
            setNeedsAnimationUpdate();
    }

    bool advanceAnimations(double now) override {
        progress_.advance(last_ ? now - *last_ : 0., SpringTolerance::standard());
        // Bounds stop at the first arrival. Do not keep input locked for the
        // decaying oscillations beyond the visible range of the animation.
        if ((progress_.target() == 1 && progress_.value() >= 1) ||
            (progress_.target() == 0 && progress_.value() <= 0))
            progress_.snap(progress_.target());
        last_ = now;
        if (!moving())
            last_.reset();
        drawProgress();
        return moving();
    }

    void drawProgress() {
        const auto &focus = tiles_[active_];
        const auto &from = focus.capsule;
        const auto p = std::clamp(progress_.value(), 0., 1.);
        // The leading edge stretches first. Keep the actual sampling surface
        // under the symbols as the capsule unfolds vertically into the grid.
        const auto stretch = p + .6 * p * (1 - p);
        const auto w = std::lerp(from.size.width, expanded_.size.width, stretch);
        const auto h = std::lerp(from.size.height, expanded_.size.height, p);
        const auto right =
            std::lerp(from.origin.x + from.size.width, expanded_.origin.x + expanded_.size.width, p);
        const auto y = std::lerp(from.origin.y, expanded_.origin.y, p);
        surface_.outer->setFrame({right - w, y, w, h});
        const auto radius = std::lerp(from.size.height / 2, 30., stretch);
        if (auto view = std::dynamic_pointer_cast<VisualEffectView>(surface_.outer))
            view->setContinuousCornerRadius(radius);
        else
            round(surface_.outer, radius);
        shade_->setBackgroundColor(Color(0, 0, 0, (dark_ ? .24 : .095) * p));

        const auto &slot = focus.slot;
        const auto cx = std::lerp(from.size.width / 2, slot.origin.x + slot.size.width / 2, stretch);
        const auto cy = std::lerp(from.size.height / 2, slot.origin.y + slot.size.height / 2, p);
        const auto plateW = std::lerp(from.size.width, slot.size.width - 4, stretch);
        const auto plateH = std::lerp(from.size.height, slot.size.height - 4, p);
        selection_->setFrame({cx - plateW / 2, cy - plateH / 2, plateW, plateH});
        round(selection_, std::lerp(from.size.height / 2, 18., p));
        selection_->setBackgroundColor(focus.ink.withAlphaComponent(dark_ ? .18 : .095 + .04 * p));
        arrows_->setCenter({cx + plateW / 2 - 15, cy});
        arrows_->setAlpha(std::max(0., 1 - 3 * p));
        check_->setBackgroundColor(focus.ink);
        check_->setCenter({cx + 18, cy - slot.size.height / 2 + 14});
        check_->setAlpha(std::clamp((p - .65) / .35, 0., 1.));
        for (const auto &tile : tiles_) {
            const auto &cell = tile.slot;
            const bool active = &tile == &focus;
            const auto dx = cell.origin.x - slot.origin.x, dy = cell.origin.y - slot.origin.y;
            const auto gap = std::abs(dx) / cell.size.width + std::abs(dy) / cell.size.height;
            const double reveal = std::clamp((p - .17 - std::min(.28, .05 * gap)) / .55, 0., 1.);
            tile.button->setCenter({cx + dx * (.84 + .16 * stretch), cy + dy * (.84 + .16 * p)});
            tile.button->setAlpha((active ? 1. : reveal) * (tile.button->isEnabled() ? 1. : .5));
            tile.button->setUserInteractionEnabled(accepting_ && !moving());
        }
        // Let the name and symbol separate vertically before moving into
        // alignment so that even a wide title can pass below the symbol.
        const auto center = slot.size.width / 2, middle = slot.size.height / 2;
        const auto lift = p + .35 * p * (1 - p);
        const ipr::Point icon{center + (20 - from.size.width / 2) * (1 - p * p),
                              std::lerp(middle, 28., lift)};
        focus.disc->setCenter(icon);
        focus.disc->setAlpha(p);
        focus.symbol->setCenter(icon);
        const auto scale = std::lerp(20. / 24, 1., p);
        focus.symbol->setTransform(ipr::Transform3D::scale(scale, scale));
        focus.name->setCenter({center + 4.5 * (1 - p), middle + 20 * lift});
    }

    bool accepting_ = true, dark_ = false, reduced_ = false;
    size_t active_ = 0;
    Rect expanded_{};
    std::weak_ptr<CategoryControl> source_;
    std::vector<Tile> tiles_;
    Surface surface_;
    std::shared_ptr<Control> shade_;
    ViewPtr selection_, arrows_, check_;
    SpringState progress_;
    std::optional<double> last_;
};

} // namespace ledger::rows
