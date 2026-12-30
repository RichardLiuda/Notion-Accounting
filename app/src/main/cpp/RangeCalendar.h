#pragma once

#include "LedgerRows.h"
#include "UiUi/Views/PickerView/PickerView.h"
#include <array>

namespace ledger::rows {

// The ledger supplies ISO dates, the week origin and the length of the month.
// Keep the picker mounted while a wheel decelerates or the other wheel changes.
// UiUi holds both its delegate and data source weakly.
class RangeCalendar final : public View, public PickerViewDataSource, public PickerViewDelegate {
    static constexpr double bodyY = 62, weekdayHeight = 28, rowHeight = 44;
    static constexpr double bodyHeight = weekdayHeight + 6 * rowHeight;

  public:
    static constexpr double height = bodyY + bodyHeight + 64;

    // Keep the stationary header and shortcuts usable during rapid paging.
    // The moving day cells and wheels have no stable hit regions until the
    // outgoing view is removed, even when their model frames are on screen.
    bool moving() const {
        auto old = departing_.lock();
        return old && old->superview();
    }

    void bind(const Row &row, const Style &style, std::vector<Target> &targets) {
        const bool initial = !viewport_;
        const bool wheels = row.has("wheels");
        const bool switching = !initial && wheels != row_.has("wheels");
        const bool paging = !initial && row.value != row_.value;
        const double direction = row.value > row_.value ? 1 : -1;
        row_ = row;
        // extras: first weekday offset, month length, Chinese weekdays, start, end.
        if (row.extras.size() != 5 || row.value.size() != 7 || row.extras[2].size() != 21)
            return;
        if (initial)
            setup(style);
        if (initial || paging || switching) {
            auto config = *month_->configuration();
            config.title = row.title;
            month_->setConfiguration(config);
            const auto rotate = [arrow = disclosure_, wheels] {
                arrow->setTransform(ipr::Transform3D::rotation(wheels ? 1.57079632679 : 0, 0, 0, 1));
            };
            if (switching && !style.reduced)
                View::animate(.2, rotate);
            else
                rotate();
            previous_->setEnabled(row.value != "1900-01");
            next_->setEnabled(row.value != "2200-12");
        }
        targets.clear();
        const auto add = [&](std::string key, const auto &button) {
            if (button->isEnabled())
                targets.push_back({row.key, std::move(key), button});
        };
        add("toggle", month_);
        add("previous", previous_);
        add("next", next_);
        const bool replace = initial || switching || (paging && !wheels);
        if (replace) {
            const auto old = content_;
            dates_.clear();
            strips_ = {};
            endpoints_ = {};
            picker_.reset();
            if (wheels)
                makeWheels();
            else
                makeMonth(style);
            viewport_->addSubview(content_);
            if (old)
                transition(old, switching, direction, style.reduced);
        }
        if (wheels) {
            const int year = std::atoi(row.value.c_str()) - 1900;
            const int month = std::atoi(row.value.c_str() + 5) - 1;
            const double width = content_->bounds().size.width / 2;
            for (int index : {0, 1}) {
                const int desired = index == 0 ? year : month;
                if (picker_->selectedRowInComponent(index) != desired)
                    picker_->selectRow(desired, index, !replace && !style.reduced);
                targets.push_back({row.key, index == 0 ? "year" : "month", picker_,
                                   Rect{width * index, 0, width, bodyHeight}});
            }
        } else {
            updateInterval(style, !replace && !style.reduced);
            for (size_t i = 0; i < dates_.size(); ++i)
                add("day:" + iso(i), dates_[i]);
        }
        for (size_t i = 0; i < shortcuts_.size() && shortcuts_[i]; ++i)
            add(keys[i], shortcuts_[i]);
    }

    int numberOfComponents(PickerView &) override { return 2; }
    int numberOfRowsInComponent(PickerView &, int component) override { return component == 0 ? 301 : 12; }
    std::optional<double> rowHeightForComponent(PickerView &, int) override { return 44; }
    std::string titleForRow(PickerView &, int index, int component) override {
        return std::to_string(index + (component == 0 ? 1900 : 1)) + (component == 0 ? "年" : "月");
    }
    void didSelectRow(PickerView &picker, int index, int component) override {
        if (picker_.get() != &picker || !window())
            return;
        send_({row_.key,
               component == 0 ? "year:" + std::to_string(1900 + index) : "month:" + std::to_string(1 + index),
               {}});
    }

  private:
    using ButtonPtr = std::shared_ptr<Button>;
    static constexpr std::array keys{"yesterday", "today", "seven", "thirty"};

    void setup(const Style &s) {
        const auto self = shared_from_this();
        const double w = bounds().size.width;
        send_ = s.send;
        const auto headerWidth =
            std::min(w - 128, rows::width("2026年12月", s.type(19), FontWeight::Semibold) + 30);
        ButtonConfiguration title;
        title.contentInsets = {0, 0, 0, 20};
        title.foregroundColor = s.primary();
        title.fontSize = std::min(24., s.type(19));
        title.titleFont = Font::systemFont(title.fontSize, FontWeight::Semibold);
        month_ = toolbarButton(self, {16, 9, headerWidth, 44}, title);
        tap(month_, s, row_, "toggle");
        disclosure_ = block(month_, {headerWidth - 18, 14, 16, 16});
        glyph(s, disclosure_, "Right", disclosure_->bounds(), s.tone("blue"));
        auto arrows = glass(s, self, {w - 106, 9, 94, 44}, 22, {}, true);
        for (int i : {0, 1}) {
            ButtonConfiguration config;
            config.contentInsets = {};
            config.image = s.glyphs->icon(i ? "Right" : "Left", 21);
            config.foregroundColor = s.contrast ? s.primary() : s.tone("blue");
            auto button = toolbarButton(arrows.content, {47. * i, 0, 47, 44}, config);
            tap(button, s, row_, i ? "next" : "previous");
            (i ? next_ : previous_) = button;
        }
        viewport_ = std::make_shared<View>();
        viewport_->setFrame({0, bodyY, w, bodyHeight});
        viewport_->setClipsToBounds(true);
        addSubview(viewport_);
        const size_t count = row_.has("single") ? 2 : 4;
        const double width = (w - 24) / count;
        constexpr std::array titles{"昨天", "今天", "近7天", "近30天"};
        for (size_t i = 0; i < count; ++i) {
            ButtonConfiguration config;
            config.title = titles[i];
            config.style = ButtonConfiguration::Style::Tinted;
            config.contentInsets = {};
            config.foregroundColor = s.contrast ? s.primary() : s.tone("blue");
            config.fontSize = std::min({s.type(15), 19., (width - 10) / 3.5});
            config.cornerRadius = 22;
            shortcuts_[i] = toolbarButton(self, {15 + width * i, height - 56, width - 6, 44}, config);
            tap(shortcuts_[i], s, row_, keys[i]);
        }
    }

    std::string iso(size_t index) const {
        return row_.value + (index < 9 ? "-0" : "-") + std::to_string(index + 1);
    }

    void makeWheels() {
        const auto self = std::static_pointer_cast<RangeCalendar>(shared_from_this());
        picker_ = std::make_shared<PickerView>();
        picker_->setFrame(viewport_->bounds());
        picker_->setDataSource(self);
        picker_->setDelegate(self);
        content_ = picker_;
    }

    void makeMonth(const Style &s) {
        content_ = std::make_shared<View>();
        content_->setFrame(viewport_->bounds());
        const double col = (bounds().size.width - 12) / 7;
        const int offset = std::clamp(std::atoi(row_.extras[0].c_str()), 0, 6);
        const int count = std::clamp(std::atoi(row_.extras[1].c_str()), 28, 31);
        for (int i = 0; i < 7; ++i)
            label(content_, row_.extras[2].substr(i * 3, 3), {6 + col * i, 0, col, weekdayHeight},
                  std::min(17., s.type(13)), s.secondary(), FontWeight::Medium, TextAlignment::Center);
        const auto blue = s.tone("blue");
        for (auto &strip : strips_)
            strip = block(content_, {}, blue.withAlphaComponent(s.dark ? .22 : .12), 6);
        for (auto &disc : endpoints_)
            disc = block(content_, {}, blue);
        for (int i = 0; i < count; ++i) {
            const int slot = offset + i;
            ButtonConfiguration config;
            config.contentInsets = {};
            config.title = std::to_string(i + 1);
            config.fontSize = std::min({s.type(17), 22., col / 2.});
            const Rect f{6 + col * (slot % 7), weekdayHeight + rowHeight * (slot / 7), col, rowHeight};
            auto day = toolbarButton(content_, f, config);
            tap(day, s, row_, "day:" + iso(i));
            dates_.push_back(day);
        }
    }

    void updateInterval(const Style &s, bool animated) {
        const auto &start = row_.extras[3];
        const auto &end = row_.extras[4];
        const int offset = std::atoi(row_.extras[0].c_str());
        const double col = (bounds().size.width - 12) / 7;
        const double size = std::min(37., col - 2);
        // Newly visible rows fade in on their own week, never slide in from
        // an old selection (or the origin of an uninitialized frame).
        const auto place = [](const ViewPtr &view, const Rect &frame) {
            if (view->alpha() == 0)
                View::performWithoutAnimation([&] { view->setFrame(frame); });
            else
                view->setFrame(frame);
        };
        const auto changes = [&] {
            std::array<Rect, 6> highlights{};
            std::array<bool, 2> visible{};
            for (size_t i = 0; i < dates_.size(); ++i) {
                const auto date = iso(i);
                const bool first = date == start, last = date == end;
                const auto button = dates_[i];
                const auto center = button->center();
                if (first || last) {
                    const int index = last && !first ? 1 : 0;
                    visible[index] = true;
                    auto disc = endpoints_[index];
                    round(disc, size / 2);
                    place(disc, {center.x - size / 2, center.y - size / 2, size, size});
                }
                if (date >= start && date <= end && start != end) {
                    auto &strip = highlights[(offset + i) / 7];
                    if (!strip.size.height)
                        strip.origin = {center.x - (first ? 0. : col / 2), center.y - size / 2};
                    strip.size = {center.x + (last ? 0. : col / 2) - strip.origin.x, size};
                }
                auto config = *button->configuration();
                const bool today = date == row_.detail;
                config.foregroundColor = first || last ? (s.dark ? Color::black() : Color::white())
                                         : today       ? s.tone("blue")
                                                       : s.primary();
                config.titleFont = Font::systemFont(
                    config.fontSize, first || last || today ? FontWeight::Semibold : FontWeight::Regular);
                button->setConfiguration(config);
            }
            for (size_t i = 0; i < strips_.size(); ++i) {
                if (highlights[i].size.height)
                    place(strips_[i], highlights[i]);
                strips_[i]->setAlpha(highlights[i].size.height ? 1 : 0);
            }
            for (int i : {0, 1})
                endpoints_[i]->setAlpha(visible[i] ? 1 : 0);
        };
        if (animated)
            View::animateSpring(.28, .06, 0, 0,
                                AnimationOptions(AnimationCurve::EaseOut, 1, false, false, false, true),
                                changes);
        else
            changes();
    }

    void transition(const ViewPtr &old, bool switching, double direction, bool reduced) {
        if (auto last = departing_.lock())
            last->removeFromSuperview();
        departing_ = old;
        old->setUserInteractionEnabled(false);
        if (reduced) {
            old->removeFromSuperview();
            return;
        }
        const double dx = switching ? 0. : direction * viewport_->bounds().size.width;
        const double dy = switching ? (picker_ ? 24. : -24.) : 0.;
        content_->setTransform(ipr::Transform3D::translation(dx, dy));
        content_->setAlpha(0);
        const AnimationOptions follow(AnimationCurve::EaseOut, 1, false, false, false, true);
        View::animate(
            .26, 0, follow,
            [old, next = content_, dx, dy] {
                old->setTransform(ipr::Transform3D::translation(-dx, -dy));
                old->setAlpha(0);
                next->setTransform({});
                next->setAlpha(1);
            },
            [old](bool) { old->removeFromSuperview(); });
    }

    Row row_;
    Event send_;
    ButtonPtr month_, previous_, next_;
    std::array<ButtonPtr, 4> shortcuts_;
    ViewPtr viewport_, content_, disclosure_;
    std::weak_ptr<View> departing_;
    std::shared_ptr<PickerView> picker_;
    std::vector<ButtonPtr> dates_;
    std::array<ViewPtr, 2> endpoints_;
    std::array<ViewPtr, 6> strips_;
};
} // namespace ledger::rows
