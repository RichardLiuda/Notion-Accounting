#pragma once

#include "GlassLedger.h"
#include "UiUi/Application/Window.h"
#include "UiUi/Gestures/TapGestureRecognizer/TapGestureRecognizer.h"
#include "UiUi/Interactions/FlexInteraction/FlexInteraction.h"
#include "UiUi/Views/ActivityIndicatorView/ActivityIndicatorView.h"
#include "UiUi/Views/Button/Button.h"
#include "UiUi/Views/SegmentedControl/SegmentedControl.h"
#include "UiUi/Views/Switch/Switch.h"
#include "UiUi/Views/VisualEffectView/VisualEffectView.h"
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdlib>

namespace ledger::rows {
using namespace uiui;
using ipr::Rect;
using ipr::Size;
using ViewPtr = std::shared_ptr<View>;

inline std::optional<Rect> screenRect(const ViewPtr &view, Rect rect) {
    if (!view || view->isHidden())
        return {};
    const auto window = view->window();
    if (!window)
        return {};
    auto origin = view->convertDrawnPointToView(rect.origin, window);
    auto end = view->convertDrawnPointToView(
        {rect.origin.x + rect.size.width, rect.origin.y + rect.size.height}, window);
    if (!origin || !end)
        return {};
    return Rect{origin->x, origin->y, end->x - origin->x, end->y - origin->y};
}

inline Rect screenRect(const ViewPtr &view) {
    return view ? screenRect(view, view->bounds()).value_or(Rect{}) : Rect{};
}

struct Style {
    std::shared_ptr<Glyphs> glyphs;
    Event send;
    double scale = 1;
    bool dark = false, contrast = false, reduced = false, quick = false, popup = false;
    std::int64_t selectionThrough = 0;

    double type(double points) const { return std::round(points * scale * 2) / 2; }

    Color canvas() const { return dark ? Color(0, 0, 0) : Color(.949, .949, .969); }
    Color group() const { return dark ? Color(.11, .11, .118) : Color::white(); }
    Color primary() const { return dark ? Color::white() : Color(0, 0, 0); }
    Color inactive() const { return dark ? Color(.15, .15, .16) : Color(.887, .887, .91); }
    Color separator() const { return secondary().withAlphaComponent(contrast ? .6 : dark ? .27 : .22); }
    Color placeholder() const {
        if (contrast)
            return secondary();
        return dark ? Color(.56, .56, .59) : Color(.55, .55, .58);
    }

    Color secondary() const {
        if (contrast)
            return primary();
        return dark ? Color(.69, .69, .72) : Color(.396, .396, .42);
    }

    Color tone(std::string_view name) const {
        if (name == "blue")
            return dark ? Color(.25, .65, 1.) : Color(0, .37, .85);
        if (name == "danger" || name == "red")
            return dark ? Color(1, .45, .44) : Color(.80, .10, .145);
        if (name == "green")
            return dark ? Color(.26, .88, .60) : Color(.015, .445, .275);
        if (name == "orange")
            return dark ? Color(1, .71, .32) : Color(.685, .34, .015);
        if (name == "violet")
            return dark ? Color(.79, .63, 1) : Color(.42, .23, .80);
        if (name == "secondary")
            return secondary();
        return primary();
    }
};

inline std::shared_ptr<Label> label(const ViewPtr &parent, const std::string &text, Rect frame, double size,
                                    Color color, FontWeight weight = FontWeight::Regular,
                                    TextAlignment alignment = TextAlignment::Left, size_t lines = 1) {
    auto l = std::make_shared<Label>();
    l->setUserInteractionEnabled(false);
    l->setFont(Font::systemFont(size, weight));
    l->setTextColor(color);
    l->setTextAlignment(alignment);
    l->setNumberOfLines(lines);
    l->setLineBreakMode(lines ? LineBreakMode::TruncatingTail : LineBreakMode::WordWrapping);
    l->setText(text);
    l->setFrame(frame);
    parent->addSubview(l);
    return l;
}

inline double height(const std::string &text, double size, double width, size_t lines = 0,
                     FontWeight weight = FontWeight::Regular) {
    if (text.empty())
        return 0;
    auto l = std::make_shared<Label>();
    l->setFont(Font::systemFont(size, weight));
    l->setNumberOfLines(lines);
    l->setLineBreakMode(lines ? LineBreakMode::TruncatingTail : LineBreakMode::WordWrapping);
    l->setText(text);
    return std::ceil(std::max(size * 1.35, l->sizeThatFits({std::max(1., width), 0}).height)) + 2;
}

inline double width(const std::string &text, double size, FontWeight weight = FontWeight::Regular) {
    if (text.empty())
        return 0;
    auto l = std::make_shared<Label>();
    l->setFont(Font::systemFont(size, weight));
    l->setText(text);
    return std::ceil(l->sizeThatFits({0, 0}).width) + 2;
}

inline void round(const ViewPtr &view, double radius) {
    view->layer()->setCornerRadius(radius);
    view->layer()->setCornerCurve(ipr::CornerCurve::Continuous);
}

inline ViewPtr block(const ViewPtr &parent, Rect frame, Color fill = {}, double radius = 0) {
    auto v = std::make_shared<View>();
    v->setFrame(frame);
    v->setBackgroundColor(fill);
    if (radius)
        round(v, radius);
    v->setUserInteractionEnabled(false);
    parent->addSubview(v);
    return v;
}

inline void glyph(const Style &style, const ViewPtr &parent, const std::string &name, Rect frame,
                  Color color) {
    auto image = style.glyphs->icon(name, int(frame.size.width));
    if (!image)
        return;
    auto view = std::make_shared<ImageView>(image);
    view->setTintColor(color);
    view->setUserInteractionEnabled(false);
    view->setContentGravity(ipr::ContentGravity::ResizeAspect);
    view->setFrame(frame);
    parent->addSubview(view);
}

struct Surface {
    ViewPtr outer;
    ViewPtr content;
};

// Reserved for floating controls and transient feedback. Content never samples
// a second backdrop, and high contrast retains identical geometry.
inline Surface glass(const Style &style, const ViewPtr &parent, Rect frame, double radius,
                     std::optional<Color> tint = {}, bool interactive = false) {
    if (style.contrast) {
        auto v = block(parent, frame, tint.value_or(style.group()), radius);
        v->setUserInteractionEnabled(true);
        return {v, v};
    }
    auto material = GlassEffect::effectWithStyle(GlassEffectStyle::Regular);
    material->setInteractive(interactive && !style.reduced);
    if (tint)
        material->setTintColor(tint);
    auto view = std::make_shared<VisualEffectView>(material);
    view->setContinuousCornerRadius(radius);
    view->setFrame(frame);
    parent->addSubview(view);
    if (tint) {
        // This UiUi version uses the control tint for the lens, not the
        // resting face. A translucent wash keeps the refraction visible.
        view->contentView()->setBackgroundColor(tint->withAlphaComponent(style.dark ? .68 : .81));
        // Keep the on-contact light visible over the colored action. The
        // material owns both translation and lift, including cancellation.
        for (const auto &interaction : view->interactions()) {
            if (auto flex = std::dynamic_pointer_cast<FlexInteraction>(interaction)) {
                flex->setPreferredVariant(FlexVariant::Small);
                FlexGlowConfiguration glow;
                glow.addsLuminance = true;
                glow.tintLuminance = .30;
                flex->setGlowConfiguration(glow);
            }
        }
        round(view->contentView(), radius);
    }
    return {view, view->contentView()};
}

// Android can send down and up before UiUi's switch press delay has elapsed.
// Let its press and drag recognizers win. Fall back only for an unhandled tap.
class RowSwitch final : public Switch {
  public:
    explicit RowSwitch(bool animated) : animated_(animated) {}

  protected:
    void layoutSubviews() override {
        Switch::layoutSubviews();
        if (!gestureRecognizers().empty())
            return;
        auto tap = std::make_shared<TapGestureRecognizer>();
        for (const auto &element : subviews())
            for (const auto &gesture : element->gestureRecognizers())
                tap->requireFailureOf(gesture);
        tap->addTarget(std::static_pointer_cast<RowSwitch>(shared_from_this()), &RowSwitch::quickTap);
        addGestureRecognizer(tap);
    }

  private:
    void quickTap() {
        if (!isEnabled())
            return;
        setOn(!isOn(), animated_);
        sendActionsForEvents(ControlEvent::ValueChanged, nullptr);
    }

    bool animated_;
};

class RowControl : public Control {
  protected:
    void stateDidChange() override {
        Control::stateDidChange();
        setAlpha(!isEnabled() ? .55 : isHighlighted() ? .59 : 1);
    }
};

// The quick-entry value and the expanded palette share this rectangle. Use
// window coordinates for the palette and row-local coordinates for its source.
inline Rect categoryCapsule(Rect source, const Style &s, const std::string &name) {
    const auto desired = std::max(96., width(name, s.type(16), FontWeight::Medium) + 66);
    const auto inset = std::max(95., s.type(17) * 2 + 45);
    const auto w = std::min(desired, std::max(72., source.size.width - inset));
    const auto h = std::min(source.size.height - 6, std::max(36., std::ceil(s.type(16) * 1.4) + 8));
    return {source.origin.x + source.size.width - 12 - w,
            source.origin.y + (source.size.height - h) / 2, w, h};
}

class CategoryControl final : public RowControl {
  public:
    void setPaletteVisible(bool visible) {
        if (value_)
            value_->setHidden(visible);
    }

    void bind(const Style &s, const Row &row) {
        // A finger may already be down when a direction change switches
        // the default category. Keep the control and replace its contents.
        if (value_)
            value_->removeFromSuperview();
        const auto frame = categoryCapsule(bounds(), s, row.value);
        const auto ink = s.tone(row.tone);
        const auto w = frame.size.width, h = frame.size.height;
        value_ = block(shared_from_this(), frame, ink.withAlphaComponent(s.dark ? .18 : .095), h / 2);
        glyph(s, value_, row.icon, {10, h / 2 - 10, 20, 20}, ink);
        label(value_, row.value, {35, 0, w - 61, h}, s.type(16), s.primary(), FontWeight::Medium,
              TextAlignment::Center);
        glyph(s, value_, "Chevrons", {w - 22, h / 2 - 7, 14, 14}, s.secondary());
    }

  private:
    ViewPtr value_;
};

struct Target {
    std::string key;
    std::string value;
    ViewPtr anchor;
    std::optional<Rect> local;
    std::optional<Rect> input;
    std::shared_ptr<Label> editable;

    Rect bounds() const { return local ? screenRect(anchor, *local).value_or(Rect{}) : screenRect(anchor); }
};

struct Cell {
    double height = 0;
    double leading = 0;
    double trailing = 0;
    double valueWidth = 0;
    double titleHeight = 0;
    double detailHeight = 0;
    double valueHeight = 0;
    bool stacked = false;
};

// Only rows whose own action changes their layout need a persistent owner.
// Keep the actual control and its recognizers in the same window while the
// content around them changes. Never retain a field, its value or its editor.
class ControlArea final : public View {
  public:
    static bool supports(const Row &r) {
        if (r.has("skeleton"))
            return false;
        return r.kind == "toggle" || r.kind == "action" || r.kind == "sticky" ||
               (r.kind == "period" && r.extras.size() == 3) || (r.kind == "balance" && r.extras.size() == 2);
    }

    explicit ControlArea(const Row &r)
        : key_(r.key), kind_(r.kind), toggleTitle_(r.kind == "toggle" ? r.title : "") {}

    bool matches(const Row &r) const {
        return kind_ == r.kind && key_ == r.key && (kind_ != "toggle" || toggleTitle_ == r.title);
    }

    // Rebuild only decorations and labels. The interactive subtrees own
    // press/drag, lens and lift springs and must not be reparented.
    void clearDecorations() {
        const auto children = subviews();
        for (const auto &child : children)
            if (child != button && child != toggle && child != arrows.outer && child != reset.outer)
                child->removeFromSuperview();
    }
    std::shared_ptr<Button> button;
    std::shared_ptr<RowControl> toggle;
    Surface arrows, reset;
    std::array<std::shared_ptr<Button>, 3> steps;
    std::shared_ptr<Label> periodLabel;

  private:
    const std::string key_, kind_, toggleTitle_;
};

inline bool quickLine(const Row &r, const Style &s) {
    return s.quick && (r.kind == "category" || (r.kind == "input" && r.has("note")));
}

inline double amountSize(const Style &s) {
    return s.popup ? std::min(44., s.type(38)) : std::min(56., s.type(46));
}

inline bool arrow(const Row &r) {
    return r.has("tap") && !r.has("plain") && r.kind == "line";
}

// Measure first. A value that cannot fit alongside the title gets its own line,
// rather than sacrificing the account name or clipping a monetary amount.
inline Cell measure(const Row &r, const Style &s, double w) {
    Cell m;
    if (r.kind == "hint" || r.kind == "section") {
        const bool section = r.kind == "section";
        m.height = height(r.title, s.type(section ? 15 : 13.5), w - 16, 0,
                          section ? FontWeight::Semibold : FontWeight::Regular) +
                   (section ? 7 : 4);
    } else if (r.kind == "gap")
        m.height = std::clamp(r.index(), 0, 120);
    else if (r.kind == "direction" || r.kind == "segment")
        m.height = 46;
    else if (r.kind == "keypad")
        m.height = 4 * 46 + 3 * 6;
    else if ((r.kind == "input" || r.kind == "readout") && r.has("amount")) {
        m.leading = m.trailing = 6;
        m.titleHeight = std::ceil(s.type(15) * 1.45);
        m.valueHeight = std::ceil(amountSize(s) * 1.37);
        m.height = m.titleHeight + m.valueHeight + (s.popup ? 6 : 37);
    } else if (quickLine(r, s)) {
        m.leading = 17;
        m.trailing = r.kind == "category" ? 41 : 17;
        m.valueHeight = std::ceil(s.type(17) * 1.45) + 3;
        m.height = std::max(s.popup ? 46. : 53., m.valueHeight + 18);
    } else if (r.kind == "input" || r.kind == "category") {
        m.leading = 17;
        m.trailing = r.kind == "category" ? 42 : 17;
        m.titleHeight = std::ceil(s.type(12.5) * 1.4);
        m.valueHeight = std::ceil(s.type(17) * 1.45) + 3;
        if (r.has("note"))
            m.valueHeight *= 2;
        m.height = std::max(58., m.titleHeight + m.valueHeight + 13.);
    } else if (r.kind == "period" && r.extras.size() == 3) {
        m.trailing = std::max(66., width(r.extras[1], s.type(16), FontWeight::Medium) + 28);
        // Keep the full date and both 44pt arrows readable at accessibility sizes.
        const auto title = width(r.title, s.type(16), FontWeight::Semibold);
        m.stacked = title + 100 + m.trailing > w;
        m.titleHeight = height(r.title, s.type(16), m.stacked ? w - 8 : w - m.trailing - 100, 0,
                               FontWeight::Semibold);
        m.height = std::max(46., std::ceil(s.type(16) * 1.4) + 12) + (m.stacked ? m.titleHeight + 8 : 0);
    } else if (r.kind == "balance" && r.extras.size() == 2) {
        const double span = std::max(1., w - 40);
        m.titleHeight = std::max(44., height(r.title, s.type(15), span - 32, 0, FontWeight::Medium) + 8);
        m.valueHeight = std::ceil(std::min(48., s.type(35)) * 1.35);
        m.detailHeight = std::ceil(s.type(14) * 1.4) + std::ceil(s.type(21) * 1.4) + 4;
        const auto needed = std::max(width(r.extras[0], s.type(21), FontWeight::Semibold),
                                     width(r.extras[1], s.type(21), FontWeight::Semibold));
        m.stacked = needed > (span - 18.) * .55 || s.scale > 1.5;
        m.height = m.titleHeight + m.valueHeight + 29 + (m.stacked ? 2 * m.detailHeight + 8 : m.detailHeight);
    } else if (r.kind == "hero") {
        m.titleHeight = height(r.title, s.type(15), w - 40, 0, FontWeight::Medium);
        m.valueHeight = std::min(43., s.type(32)) * 1.5;
        m.detailHeight = height(r.detail, s.type(14), w - 40);
        m.height = 42 + m.titleHeight + m.valueHeight + m.detailHeight;
    } else if (r.kind == "action" || r.kind == "sticky") {
        m.height = std::max(r.kind == "sticky" && !s.popup ? 55. : 49., s.type(17) * 1.5 + 18);
    } else if (r.kind == "calendar") {
        m.titleHeight = r.title.empty() ? 0 : 30;
        m.height = 44 + m.titleHeight;
    } else if (r.kind == "chart") {
        m.titleHeight = height(r.title, s.type(15), w - 36, 0, FontWeight::Medium);
        m.height = 158 + m.titleHeight;
    } else {
        const bool toggle = r.kind == "toggle";
        m.leading = r.icon.empty() ? 17 : 59;
        m.trailing = toggle ? 84 : arrow(r) ? 36 : 17;
        const double span = std::max(1., w - m.leading - m.trailing);
        const double point = s.type(17);
        const double valueSize = s.type(16);
        m.valueWidth = toggle ? 0 : width(r.value, valueSize, FontWeight::Medium);
        if (m.valueWidth && (m.valueWidth > span * .65 ||
                             width(r.title, point, FontWeight::Medium) > span - m.valueWidth - 12)) {
            m.stacked = true;
            m.valueWidth = 0;
            m.valueHeight = height(r.value, valueSize, span, 0, FontWeight::Medium);
        }
        m.titleHeight =
            height(r.title, point, span - (m.valueWidth > 0 ? m.valueWidth + 10 : 0), 0, FontWeight::Medium);
        m.detailHeight = height(r.detail, s.type(13.5), span);
        const double gap = (m.stacked ? 3 : 0) + (m.detailHeight ? 3 : 0);
        m.height = std::max(toggle ? 54. : 51., 20 + m.titleHeight + m.valueHeight + m.detailHeight + gap);
    }
    return m;
}

inline void tap(const std::shared_ptr<Control> &control, const Style &s, const Row &r, std::string value = {},
                std::optional<Rect> input = {}) {
    control->setEnabled(!r.has("disabled"));
    control->addAction(
        [send = s.send, key = r.key, value = std::move(value), input](auto view) {
            auto rect = input ? screenRect(view, *input).value_or(Rect{}) : screenRect(view);
            send(Node{key, value, rect});
        },
        ControlEvent::TouchUpInside);
}

struct ActionColors {
    std::optional<Color> tint;
    Color foreground;
};

inline ActionColors actionColors(const Style &s, const Row &r) {
    if (r.has("disabled"))
        return {{}, s.secondary().withAlphaComponent(s.contrast ? 1 : .76)};
    if (r.tone == "danger" || r.tone == "red")
        return {Color(.82, .12, .16), Color::white()};
    if (r.tone == "green")
        return {Color(.005, .475, .295), Color::white()};
    if (r.kind == "sticky" || r.tone == "blue")
        return {Color(0, .375, .89), Color::white()};
    return {{}, s.tone(r.tone)};
}

inline void actionContent(const std::shared_ptr<ControlArea> &parent, const Style &s, const Row &r, double w, double h,
                          std::vector<Target> &targets) {
    auto &button = parent->button;
    if (!button) {
        button = std::make_shared<Button>(ButtonType::System);
        tap(button, s, r);
        parent->addSubview(button);
    }
    button->setFrame({0, 0, w, h});
    ButtonConfiguration config;
    config.title = r.title;
    config.titleFont = Font::systemFont(s.type(17), FontWeight::Semibold);
    config.fontSize = s.type(17);
    config.foregroundColor = actionColors(s, r).foreground;
    config.contentInsets = {4, 14, 4, 14};
    if (!r.icon.empty()) {
        config.image = s.glyphs->icon(r.icon, 19);
        config.imagePadding = 7;
    }
    // Avoid another 70% dimming on top of our disabled palette. Enabled
    // buttons still receive native tracking and highlight feedback.
    button->setAutomaticallyUpdatesConfiguration(!r.has("disabled"));
    button->setConfiguration(config);
    button->titleLabel()->setAdjustsFontSizeToFitWidth(true);
    button->titleLabel()->setMinimumScaleFactor(.72);
    button->setEnabled(!r.has("disabled"));
    if (r.has("busy")) {
        auto spinner = std::make_shared<ActivityIndicatorView>();
        spinner->setFrame({w - 39, (h - 20) / 2, 20, 20});
        spinner->setColor(s.secondary());
        spinner->setUserInteractionEnabled(false);
        parent->addSubview(spinner);
        spinner->startAnimating();
    }
    targets.push_back({r.key, {}, button});
}

inline void field(const ViewPtr &parent, const Style &s, const Row &r, const Cell &m, double w,
                  std::vector<Target> &targets, bool focused) {
    const bool category = r.kind == "category";
    const bool quick = quickLine(r, s);
    const bool amount = r.has("amount");
    const bool empty = r.value.empty();
    const double y = (m.height - m.titleHeight - m.valueHeight) / 2;
    const double span = std::max(1., w - m.leading - m.trailing);
    if (category && quick) {
        auto control = std::make_shared<CategoryControl>();
        control->setFrame({0, 0, w, m.height});
        parent->addSubview(control);
        label(control, r.title, {m.leading, 0, w - m.leading - 12, m.height}, s.type(17), s.primary());
        control->bind(s, r);
        tap(control, s, r);
        targets.push_back({r.key, {}, control});
        return;
    }
    auto row = std::make_shared<RowControl>();
    row->setFrame({0, 0, w, m.height});
    parent->addSubview(row);
    Rect box{m.leading, y + m.titleHeight, span, m.valueHeight};
    if (category)
        glyph(s, row, "Expand", {w - 32, m.height / 2 - 8, 16, 16}, s.secondary());
    if (amount) {
        label(row, r.title + " · " + r.detail, {m.leading, y - 3, span, m.titleHeight}, s.type(15),
              focused ? s.tone("blue") : s.secondary(), FontWeight::Medium, TextAlignment::Center);
    } else if (quick) {
        const std::string title = "备注";
        const double inset = std::min(span / 2, width(title, s.type(17)) + 18);
        label(row, title, {m.leading, 0, inset, m.height}, s.type(17), s.primary());
        box.origin.x += inset;
        box.size.width -= inset;
    } else {
        label(row, r.title, {m.leading, y, span, m.titleHeight}, s.type(12.5),
              focused ? s.tone("blue") : s.secondary());
    }
    const auto placeholder = amount && !r.extras.empty() ? r.extras.front() : r.detail;
    const auto value = label(row, empty ? placeholder : r.value, box, amount ? amountSize(s) : s.type(17),
                             empty      ? s.placeholder()
                             : category ? s.secondary()
                                        : s.primary(),
                             amount ? FontWeight::Semibold : FontWeight::Regular,
                             amount  ? TextAlignment::Center
                             : quick ? TextAlignment::Right
                                     : TextAlignment::Left,
                             r.has("note") && !quick ? 2 : 1);
    if (amount) {
        value->setAdjustsFontSizeToFitWidth(true);
        value->setMinimumScaleFactor(.35);
    }
    value->setHidden(focused);
    if (r.kind == "readout") {
        row->setUserInteractionEnabled(false);
        targets.push_back({r.key, {}, row});
    } else if (category) {
        tap(row, s, r);
        targets.push_back({r.key, {}, row, {}, {}, value});
    } else {
        tap(row, s, r, {}, box);
        targets.push_back({r.key, {}, row, {}, box, value});
    }
}

// The quick settings window owns its keypad. Only the optional memo invokes the system IME.
inline void keypad(const ViewPtr &parent, const Style &s, const Row &r, double w, double h,
                   std::vector<Target> &targets) {
    const double width = (w - 16) / 3, height = (h - 18) / 4;
    for (int i = 0; i < 12; ++i) {
        auto key = std::make_shared<RowControl>();
        key->setFrame({(i % 3) * (width + 8), (i / 3) * (height + 6), width, height});
        parent->addSubview(key);
        const Rect bounds{0, 0, width, height};
        if (i < 9 || i == 10)
            block(key, bounds, s.group(), 15);
        if (i == 11)
            glyph(s, key, "Backspace", {(width - 24) / 2, (height - 24) / 2, 24, 24}, s.primary());
        else {
            const double size = i == 9 && r.extras[i] != "." ? s.type(16) : s.type(24);
            label(key, r.extras[i], bounds, std::min(size, 30.), s.primary(), FontWeight::Medium,
                  TextAlignment::Center);
        }
        tap(key, s, r, std::to_string(i));
        targets.push_back({r.key, std::to_string(i), key});
    }
}

// A tap changes UiUi's selection immediately. The model can arrive one or
// more taps later. Replaying that older selection would make the next tap
// look like a re-selection, which UiUi correctly does not deliver.
class LedgerSegmentedControl final : public SegmentedControl {
  public:
    LedgerSegmentedControl(bool reportRange, bool animated) : reportRange_(reportRange), animated_(animated) {}

    std::int64_t recordSelection() {
        static std::atomic<std::int64_t> next{0};
        return lastSelection_ = next.fetch_add(1, std::memory_order_relaxed) + 1;
    }

    void syncSelection(int index, std::int64_t through, bool animated) {
        if (lastSelection_ <= through && index >= 0 && index < numberOfSegments() &&
            selectedSegmentIndex() != index)
            setSelectedSegmentIndex(index, animated);
    }

  protected:
    void endTracking(const std::shared_ptr<Touch> &touch, const uiui::Event &event) override {
        const auto prior = selectedSegmentIndex();
        SegmentedControl::endTracking(touch, event);
        // The final report segment opens a date editor. Only Apply commits
        // it, and a second tap on a previously applied range must reopen it.
        if (!reportRange_)
            return;
        const auto selected = selectedSegmentIndex();
        if (!selected || *selected + 1 != numberOfSegments())
            return;
        if (prior != selected)
            setSelectedSegmentIndex(prior, animated_);
        else if (isTouchInside())
            sendActionsForControlEvents(ControlEvent::ValueChanged);
    }

  private:
    std::int64_t lastSelection_ = 0;
    bool reportRange_, animated_;
};

inline void segment(const ViewPtr &parent, const Style &s, const Row &r, double w, double h,
                    std::vector<Target> &targets) {
    const int count = int(r.extras.size());
    if (count == 0)
        return;
    auto control = std::make_shared<LedgerSegmentedControl>(r.has("reportRange"), !s.reduced);
    // UiUi captures the titles for its moving lens. Inheriting vibrancy from
    // the parent glass makes each title read from that very capture. Keep
    // the stock lens and typography, with ordinary light/dark label colors.
    TraitCollection traits;
    traits.vibrancy = UserInterfaceVibrancy::None;
    control->setTraitOverrides(traits);
    std::vector<Segment> choices;
    choices.reserve(count);
    for (const auto &title : r.extras)
        choices.push_back({title});
    control->setSegments(std::move(choices));
    control->setMomentary(r.index() < 0);
    if (r.index() >= 0 && r.index() < count)
        control->setSelectedSegmentIndex(r.index());
    control->setFrame({0, 0, w, h});
    control->setEnabled(!r.has("disabled"));
    control->addAction(
        [send = s.send, key = r.key](auto sender) {
            auto segmented = std::static_pointer_cast<LedgerSegmentedControl>(sender);
            if (auto selected = segmented->selectedSegmentIndex())
                send(Node{key, std::to_string(*selected), screenRect(sender), segmented->recordSelection()});
        },
        ControlEvent::ValueChanged);
    parent->addSubview(control);
    control->layoutIfNeeded();
    auto frames = control->segmentFrames();
    for (int i = 0; i < count; ++i) {
        const double width = w / count;
        Rect target = i < frames.size() ? frames[i] : Rect{i * width, 0, width, h};
        targets.push_back({r.key, std::to_string(i), control, target});
    }
}

// Keep one material for the whole group. Button owns press tracking and
// cancellation, while the glass owns the elastic lift of the group.
inline std::shared_ptr<Button> toolbarButton(const ViewPtr &parent, Rect frame,
                                             ButtonConfiguration config) {
    auto button = std::make_shared<Button>(ButtonType::System);
    button->setFrame(frame);
    button->setConfiguration(std::move(config));
    button->titleLabel()->setAdjustsFontSizeToFitWidth(true);
    button->titleLabel()->setMinimumScaleFactor(.75);
    parent->addSubview(button);
    return button;
}

// Momentary calendar actions are not a mutually exclusive mode selector.
inline void period(const std::shared_ptr<ControlArea> &parent, const Style &s, const Row &r, const Cell &m, double w,
                   std::vector<Target> &targets) {
    const double y = m.stacked ? m.titleHeight + 8 : 0;
    const double h = m.height - y;
    const double width = m.stacked ? 100. : std::min(w - m.trailing - 12,
        std::max(190., rows::width(r.title, s.type(16), FontWeight::Semibold) + 100));
    auto &arrows = parent->arrows;
    auto &reset = parent->reset;
    const Rect left{0, y, width, h}, right{w - m.trailing, y, m.trailing, h};
    if (!arrows.outer) {
        arrows = glass(s, parent, left, h / 2, {}, true);
        reset = glass(s, parent, right, h / 2, {}, true);
    } else {
        arrows.outer->setFrame(left);
        reset.outer->setFrame(right);
    }
    auto &date = parent->periodLabel;
    if (date)
        date->removeFromSuperview();
    if (m.stacked)
        date = label(parent, r.title, {4, 0, w - 8, m.titleHeight}, s.type(16), s.primary(),
                     FontWeight::Semibold, TextAlignment::Left, 0);
    else
        date = label(arrows.content, r.title, {44, 0, width - 88, h}, s.type(16), s.primary(),
                     FontWeight::Semibold, TextAlignment::Center);
    for (int i = 0; i < 3; ++i) {
        ButtonConfiguration config;
        config.contentInsets = {};
        const double side = m.stacked ? width / 2 : 44;
        Rect frame{i == 2 ? width - side : 0, 0, i == 1 ? m.trailing : side, h};
        if (i == 1) {
            config.title = r.extras[i];
            config.titleFont = Font::systemFont(s.type(16), FontWeight::Medium);
            config.fontSize = s.type(16);
            config.foregroundColor = s.contrast ? s.primary() : s.tone("blue");
        } else {
            config.image = s.glyphs->icon(i == 0 ? "Left" : "Right", 21);
            config.foregroundColor = s.primary();
        }
        auto &button = parent->steps[i];
        if (!button) {
            button = toolbarButton(i == 1 ? reset.content : arrows.content, frame, std::move(config));
            tap(button, s, r, std::to_string(i));
        } else {
            button->setFrame(frame);
            if (i == 1 && button->configuration()->title != r.extras[i])
                button->setConfiguration(std::move(config));
            button->setEnabled(!r.has("disabled"));
        }
        targets.push_back({r.key, std::to_string(i), button});
    }
}

inline void balance(const std::shared_ptr<ControlArea> &parent, const Style &s, const Row &r, const Cell &m, double w,
                    std::vector<Target> &targets) {
    const double span = std::max(1., w - 40.);
    ButtonConfiguration config;
    config.contentInsets = {0, 20, 0, 20};
    config.foregroundColor = s.secondary();
    config.title = r.title;
    config.titleFont = Font::systemFont(s.type(15), FontWeight::Medium);
    config.fontSize = s.type(15);
    config.image = s.glyphs->icon(r.icon, 19);
    config.imagePlacement = ButtonImagePlacement::Trailing;
    config.imagePadding = 8;
    auto &hide = parent->button;
    if (!hide) {
        hide = toolbarButton(parent, {0, 3, w, m.titleHeight}, std::move(config));
        hide->setContentHorizontalAlignment(ButtonHorizontalAlignment::Leading);
        hide->titleLabel()->setNumberOfLines(0);
        tap(hide, s, r);
    } else {
        hide->setFrame({0, 3, w, m.titleHeight});
        hide->setConfiguration(std::move(config));
        hide->setEnabled(!r.has("disabled"));
    }
    targets.push_back({r.key, {}, hide});
    auto figure = label(parent, r.value, {20, m.titleHeight - 3, span, m.valueHeight},
                        std::min(48., s.type(35)), s.primary(), FontWeight::Bold);
    figure->setAdjustsFontSizeToFitWidth(true);
    figure->setMinimumScaleFactor(.38);
    const auto column = m.stacked ? span : (span - 14.) / 2.;
    for (int i = 0; i < 2; ++i) {
        const double x = 20 + (i == 1 && !m.stacked ? column + 14 : 0);
        const double y = m.titleHeight + m.valueHeight + 10 + (i == 1 && m.stacked ? m.detailHeight + 8 : 0);
        const auto color = s.tone(i ? "red" : "green");
        const auto caption = std::ceil(s.type(14) * 1.4);
        block(parent, {x, y + caption / 2 - 9, 18, 18}, color.withAlphaComponent(s.dark ? .25 : .11), 9);
        glyph(s, parent, i ? "Out" : "In", {x + 2, y + caption / 2 - 7, 14, 14}, color);
        label(parent, i ? "支出" : "收入", {x + 24, y, column - 24, caption}, s.type(14), s.secondary());
        auto value = label(parent, r.extras[i], {x, y + caption + 4, column, m.detailHeight - caption - 4},
                           s.type(21), s.primary(), FontWeight::Semibold);
        value->setAdjustsFontSizeToFitWidth(true);
        value->setMinimumScaleFactor(.36);
    }
}

inline void calendar(const ViewPtr &parent, const Style &s, const Row &r, const Cell &m, double w,
                     std::vector<Target> &targets) {
    const double dayWidth = (w - 12) / 7;
    for (int i = 0; i < 7; ++i) {
        const double x = 6 + i * dayWidth;
        // The first week carries the seven Chinese (three-byte) weekday labels.
        if (r.title.size() == 21)
            label(parent, r.title.substr(i * 3, 3), {x, 5, dayWidth, 22}, std::min(16., s.type(12.5)),
                  s.secondary(), FontWeight::Medium, TextAlignment::Center);
        if (i >= r.extras.size() || r.extras[i].empty())
            continue;
        auto day = r.extras[i];
        const bool populated = day.ends_with("·");
        if (populated)
            day.resize(day.size() - std::string_view("·").size());
        auto button = std::make_shared<RowControl>();
        button->setFrame({x, m.titleHeight, dayWidth, 44});
        parent->addSubview(button);
        const bool selected = r.index() == i;
        const double disc = std::min(38., dayWidth - 1);
        if (selected)
            block(button, {(dayWidth - disc) / 2, 22 - disc / 2, disc, disc}, Color(.045, .35, .87),
                  disc / 2);
        const auto ink = selected ? Color::white() : s.primary();
        label(button, day, {0, populated ? 2. : 4., dayWidth, 36}, std::min({dayWidth / 2., s.type(16), 21.}),
              ink, selected ? FontWeight::Bold : FontWeight::Regular, TextAlignment::Center);
        if (populated)
            block(button, {dayWidth / 2 - 1.8, 32, 3.6, 3.6}, selected ? ink : s.tone("blue"), 1.8);
        tap(button, s, r, std::to_string(i));
        targets.push_back({r.key, std::to_string(i), button});
    }
}

inline void chart(const ViewPtr &parent, const Style &s, const Row &r, const Cell &m, double w) {
    const auto count = r.extras.size() / 2;
    label(parent, r.title, {18, 12, w - 36, m.titleHeight}, s.type(15), s.primary(), FontWeight::Medium,
          TextAlignment::Left, 0);
    if (count == 0)
        return;
    std::vector<double> values;
    double pos = 0, neg = 0;
    for (size_t i = 0; i < count; ++i) {
        const double value = std::strtod(r.extras[i * 2 + 1].c_str(), nullptr);
        values.push_back(std::isfinite(value) ? value : 0);
        pos = std::max(pos, values.back());
        neg = std::min(neg, values.back());
    }
    const double dx = (w - 32) / count, bar = std::min(36., dx * .68);
    const double top = m.titleHeight + 23, unit = pos > neg ? 96. / (pos - neg) : 0;
    const double baseline = top + (pos == neg ? 96 : pos * unit);
    const int stride = std::max(1, int(std::ceil(40. / dx)));
    block(parent, {16, baseline, w - 32, .6}, s.secondary().withAlphaComponent(.5));
    for (size_t i = 0; i < count; ++i) {
        const double cx = 16 + dx * (i + .5);
        const double dy = values[i] * unit;
        const auto hue = values[i] < 0 ? s.tone("red") : s.tone(r.tone);
        if (dy != 0)
            block(parent, {cx - bar / 2, baseline - std::max(0., dy), bar, std::max(1., std::abs(dy))},
                  hue.withAlphaComponent(.88), std::min(5., bar * .33));
        if (i % stride == 0)
            label(parent, r.extras[i * 2], {cx - 19, top + 99, 38, 23}, std::min(13., s.type(11.5)),
                  s.secondary(), FontWeight::Regular, TextAlignment::Center);
    }
}

inline void line(const ViewPtr &parent, const Style &s, const Row &r, const Cell &m, double w,
                 std::vector<Target> &targets) {
    auto area = std::dynamic_pointer_cast<ControlArea>(parent);
    const bool toggle = r.kind == "toggle";
    const bool reuse = toggle && area && area->toggle;
    auto control = reuse ? area->toggle : std::make_shared<RowControl>();
    control->setFrame({0, 0, w, m.height});
    std::shared_ptr<RowSwitch> sw;
    if (reuse) {
        const auto children = control->subviews();
        for (const auto &child : children) {
            if (auto existing = std::dynamic_pointer_cast<RowSwitch>(child))
                sw = existing;
            else
                child->removeFromSuperview();
        }
    } else {
        parent->addSubview(control);
        if (toggle && area)
            area->toggle = control;
    }
    const auto ink = s.tone(r.tone);
    const auto titleColor = r.value.empty() && r.icon.empty() ? ink : s.primary();
    const double span = std::max(1., w - m.leading - m.trailing);
    const double center = m.height / 2;
    if (r.has("entryIcon") && !r.icon.empty()) {
        // Preserve the settings icon column and tap area, but let the amount carry the direction.
        const auto symbol = r.tone == "orange" ? ink : s.secondary();
        block(control, {16, center - 15, 30, 30}, symbol.withAlphaComponent(s.dark ? .17 : .09), 15);
        glyph(s, control, r.icon, {21, center - 10, 20, 20}, s.contrast ? s.primary() : symbol);
    } else if (!r.icon.empty()) {
        auto tile = r.tone == "green"                       ? Color(.11, .67, .32)
                    : r.tone == "orange"                    ? Color(.99, .52, .035)
                    : r.tone == "red" || r.tone == "danger" ? Color(.95, .23, .22)
                    : r.tone == "violet"                    ? Color(.54, .32, .91)
                    : r.tone == "secondary"                 ? Color(.48, .49, .52)
                                                            : Color(.04, .48, .96);
        if (r.tone == "normal") {
            if (r.icon == "Wallet" || r.icon == "Card")
                tile = Color(.12, .66, .33);
            else if (r.icon == "Calendar")
                tile = Color(.98, .23, .20);
            else if (r.icon == "Book")
                tile = Color(.33, .31, .82);
            else if (r.icon == "Bag")
                tile = Color(.98, .51, .035);
            else if (r.icon == "Trash" || r.icon == "Gear")
                tile = Color(.51, .52, .54);
            else if (r.icon == "Return")
                tile = Color(.12, .61, .56);
        }
        block(control, {16, center - 15, 30, 30}, s.contrast ? Color(.13, .13, .14) : tile, 8);
        glyph(s, control, r.icon, {21, center - 10, 20, 20}, Color::white());
    }
    double y = (m.height - m.titleHeight - m.valueHeight - m.detailHeight - (m.stacked ? 3 : 0) -
                (m.detailHeight > 0 ? 3 : 0)) /
               2;
    label(control, r.title,
          {m.leading, y, std::max(1., span - (m.valueWidth ? m.valueWidth + 10 : 0)), m.titleHeight},
          s.type(17), titleColor, FontWeight::Regular, TextAlignment::Left, 0);
    y += m.titleHeight;
    if (toggle) {
        if (!sw) {
            sw = std::make_shared<RowSwitch>(!s.reduced);
            sw->setOnTintColor(s.tone("green"));
            sw->addAction(
                [send = s.send, key = r.key](auto sender) {
                    send(Node{key, std::static_pointer_cast<Switch>(sender)->isOn() ? "1" : "0",
                              screenRect(sender)});
                },
                ControlEvent::ValueChanged);
            control->addSubview(sw);
        }
        const auto fit = sw->sizeThatFits({});
        sw->setFrame({w - 16 - fit.width, center - fit.height / 2, fit.width, fit.height});
        if (sw->isOn() != (r.index() == 1))
            sw->setOn(r.index() == 1, reuse && !s.reduced);
        sw->setEnabled(!r.has("disabled"));
    } else if (!r.value.empty()) {
        const auto valueColor = r.tone == "normal" && !r.has("entryIcon") ? s.secondary() : ink;
        const Rect frame = m.stacked ? Rect{m.leading, y + 3, span, m.valueHeight}
                                     : Rect{w - m.trailing - m.valueWidth, 0, m.valueWidth + 1, m.height};
        label(control, r.value, frame, s.type(16), valueColor, FontWeight::Regular,
              m.stacked ? TextAlignment::Left : TextAlignment::Right, m.stacked ? 0 : 1);
        if (m.stacked)
            y += m.valueHeight + 3;
    }
    if (m.detailHeight > 0)
        label(control, r.detail, {m.leading, y + 3, span, m.detailHeight}, s.type(13.5), s.secondary(),
              FontWeight::Regular, TextAlignment::Left, 0);
    if (arrow(r))
        glyph(s, control, "Right", {w - 26, center - 7.5, 15, 15},
              s.secondary().withAlphaComponent(s.contrast ? 1 : .54));
    if (r.has("tap")) {
        if (reuse)
            control->setEnabled(!r.has("disabled"));
        else
            tap(control, s, r);
    } else
        control->setUserInteractionEnabled(false);
    targets.push_back({r.key, {}, control});
}

// Never mount buttons, accessibility targets, or animated glass for a loading placeholder.
inline void skeleton(const ViewPtr &parent, const Style &s, const Row &r, double w, double h) {
    const auto fill = s.primary().withAlphaComponent(s.contrast ? .22 : s.dark ? .13 : .075);
    auto bar = [&](double x, double y, double width, double height) {
        block(parent, {x, y, width, height}, fill, std::min(8., height / 2));
    };
    if (r.kind == "direction" || r.kind == "segment") {
        block(parent, {0, 0, w, h}, fill, h / 2);
    } else if (r.has("amount")) {
        bar(w * .39, h * .15, w * .22, 12);
        bar(w * .32, h * .43, w * .36, h * .34);
    } else if (r.kind == "period") {
        block(parent, {0, 0, w * .53, h}, fill, h / 2);
        block(parent, {w * .8, 0, w * .2, h}, fill, h / 2);
    } else if (r.kind == "balance") {
        bar(20, 20, w * .26, 12);
        bar(20, h * .32, w * .45, 29);
        bar(20, h - 44, w * .28, 18);
        bar(w * .55, h - 44, w * .28, 18);
    } else if (r.kind == "keypad") {
        for (int i = 0; i < 4; ++i)
            bar(0, i * 52 + 2, w, 42);
    } else if (r.kind != "sticky") {
        bar(17, (h - 14) / 2, w * .19, 14);
        bar(w * .72, (h - 14) / 2, w * .28 - 17, 14);
    }
}

inline void build(const ViewPtr &parent, const Style &s, const Row &r, const Cell &m, double w,
                  std::vector<Target> &targets, bool focused) {
    if (r.has("skeleton"))
        return skeleton(parent, s, r, w, m.height);
    if (r.kind == "keypad" && r.extras.size() == 12)
        return keypad(parent, s, r, w, m.height, targets);
    if (r.kind == "input" || r.kind == "category" || r.kind == "readout")
        return field(parent, s, r, m, w, targets, focused);
    if (auto area = std::dynamic_pointer_cast<ControlArea>(parent)) {
        if (r.kind == "action" || r.kind == "sticky")
            return actionContent(area, s, r, w, m.height, targets);
        if (r.kind == "period")
            return period(area, s, r, m, w, targets);
        if (r.kind == "balance")
            return balance(area, s, r, m, w, targets);
    }
    if (r.kind == "segment" || r.kind == "direction")
        return segment(parent, s, r, w, m.height, targets);
    if (r.kind == "calendar")
        return calendar(parent, s, r, m, w, targets);
    if (r.kind == "hint" || r.kind == "section") {
        const bool section = r.kind == "section";
        const auto color = r.tone == "normal" ? s.secondary() : s.tone(r.tone);
        label(parent, r.title, {8, 0, std::max(1., w - 16), m.height}, s.type(section ? 15 : 13.5), color,
              section ? FontWeight::Semibold : FontWeight::Regular, TextAlignment::Left, 0);
    } else if (r.kind == "hero") {
        const double inset = 20, span = std::max(1., w - 2 * inset);
        label(parent, r.title, {inset, 17, span, m.titleHeight}, s.type(15), s.secondary(),
              FontWeight::Medium, TextAlignment::Left, 0);
        auto value = label(parent, r.value, {inset, 20 + m.titleHeight, span, m.valueHeight},
                           std::min(43., s.type(32)), s.tone(r.tone), FontWeight::Bold);
        value->setAdjustsFontSizeToFitWidth(true);
        value->setMinimumScaleFactor(.50);
        if (!r.detail.empty())
            label(parent, r.detail, {inset, m.height - 17 - m.detailHeight, span, m.detailHeight}, s.type(14),
                  s.secondary(), FontWeight::Regular, TextAlignment::Left, 0);
    } else if (r.kind == "chart")
        chart(parent, s, r, m, w);
    else if (r.kind != "gap")
        return line(parent, s, r, m, w, targets);
    else
        return;
    targets.push_back({r.key, {}, parent});
}
} // namespace ledger::rows
