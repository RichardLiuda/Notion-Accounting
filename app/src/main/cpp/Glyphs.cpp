#include "GlassLedger.h"
#include "UiUi/Text/StringLayout/StringLayout.h"

#include <algorithm>
#include <array>
#include <cctype>
#include <cmath>
#include <cstdlib>
#include <numbers>

namespace ledger {
namespace {

using ipr::Point;
using ImagePtr = std::shared_ptr<const uiui::Image>;

// An immutable, premultiplied BGRA source. UiUi can tint the same alpha mask for
// each contrast setting and reuse the decoded pixels across list rows.
class Pixels final : public ipr::ImageSource {
  public:
    Pixels(int w, int h) : width(w), height(h), bytes(w * h * 4) {}

    ipr::Size pixelSize() const override { return {double(width), double(height)}; }

    bool rasterize(size_t w, size_t h, ipr::Size size, std::vector<uint8_t> &out) const override {
        if (size != pixelSize() || w < width || h < height)
            return false;
        out.assign(w * h * 4, 0);
        for (int y = 0; y < height; ++y)
            std::copy_n(bytes.data() + y * width * 4, width * 4, out.data() + y * w * 4);
        return true;
    }

    const int width, height;
    std::vector<uint8_t> bytes;
};

// Stroke the app's shared 24-unit paths. The only arcs used in Symbols.kt
// are circular half turns. Capping each segment also rounds the joins.
class Pen {
  public:
    Pen(Pixels &surface, double unit, double x, double y, double stroke)
        : pixels_(surface), unit_(unit), offset_{x, y}, radius_(unit * stroke / 2) {}

    void stroke(const std::string &path) {
        const char *cursor = path.c_str();
        auto number = [&] {
            char *end = nullptr;
            const double result = std::strtod(cursor, &end);
            cursor = end;
            return result;
        };
        auto point = [&] { return Point{number(), number()}; };
        Point start{}, current{};
        while (*cursor) {
            const char verb = *cursor++;
            if (std::isspace(static_cast<unsigned char>(verb)))
                continue;
            const Point from = current;
            auto line = [&](Point to) {
                segment(position(current), position(to));
                current = to;
            };
            switch (verb) {
            case 'M':
                start = current = point();
                break;
            case 'L':
                line(point());
                break;
            case 'H':
                line({number(), current.y});
                break;
            case 'V':
                line({current.x, number()});
                break;
            case 'Z':
                line(start);
                break;
            case 'C':
            case 'Q': {
                const Point a = point();
                const Point b = verb == 'C' ? point() : a;
                const Point end = point();
                for (int i = 1; i <= 20; ++i) {
                    double t = i / 20., s = 1 - t;
                    auto coordinate = [&](double p0, double p1, double p2, double p3) {
                        if (verb == 'Q')
                            return s * s * p0 + 2 * s * t * p1 + t * t * p3;
                        return s * s * s * p0 + 3 * s * s * t * p1 + 3 * s * t * t * p2 + t * t * t * p3;
                    };
                    line({coordinate(from.x, a.x, b.x, end.x), coordinate(from.y, a.y, b.y, end.y)});
                }
                break;
            }
            case 'A': {
                for (int i = 0; i < 4; ++i)
                    number();
                const bool clockwise = number() != 0;
                const auto end = point();
                const double cx = (from.x + end.x) * .5, cy = (from.y + end.y) * .5;
                const double r = std::hypot(from.x - cx, from.y - cy);
                const double startAngle = std::atan2(from.y - cy, from.x - cx);
                for (int i = 1; i <= 28; ++i) {
                    const double a = startAngle + std::numbers::pi * i / (clockwise ? 28. : -28.);
                    line({cx + r * std::cos(a), cy + r * std::sin(a)});
                }
                break;
            }
            default:
                return;
            }
        }
    }

    void disc(double x, double y, double r, bool erase = false) {
        const auto previous = radius_;
        radius_ = r * unit_;
        segment(position({x, y}), position({x, y}), erase);
        radius_ = previous;
    }

  private:
    Pixels &pixels_;
    const double unit_;
    const Point offset_;
    double radius_;

    Point position(Point p) const { return {offset_.x + p.x * unit_, offset_.y + p.y * unit_}; }

    void segment(Point a, Point b, bool erase = false) {
        const double dx = b.x - a.x, dy = b.y - a.y, dist = dx * dx + dy * dy;
        const double r = radius_ + .5;
        const int x0 = std::max(0, int(std::floor(std::min(a.x, b.x) - r)));
        const int y0 = std::max(0, int(std::floor(std::min(a.y, b.y) - r)));
        const int x1 = std::min(pixels_.width, int(std::ceil(std::max(a.x, b.x) + r)));
        const int y1 = std::min(pixels_.height, int(std::ceil(std::max(a.y, b.y) + r)));
        for (int y = y0; y < y1; ++y) {
            for (int x = x0; x < x1; ++x) {
                const double u = x + .5 - a.x, v = y + .5 - a.y;
                const double t = dist > 0 ? std::clamp((u * dx + v * dy) / dist, 0., 1.) : 0;
                const double coverage = std::clamp(r - std::hypot(u - t * dx, v - t * dy), 0., 1.);
                auto *pixel = pixels_.bytes.data() + (y * pixels_.width + x) * 4;
                const auto alpha = static_cast<uint8_t>(std::lround(coverage * 255));
                const auto value = erase ? std::min<int>(pixel[3], 255 - alpha) : std::max(pixel[3], alpha);
                std::fill_n(pixel, 4, value);
            }
        }
    }
};

constexpr int density = 4;
constexpr auto bars = "M3 6 H3.4 M8 6 H21 M3 12 H3.4 M8 12 H21 M3 18 H3.4 M8 18 H21";
constexpr auto chevrons = "M5.5 9 L12 3 L18.5 9 M5.5 15 L12 21 L18.5 15";
constexpr auto sort = "M6.8 20 V4 M2.8 8 L6.8 4 L10.8 8 M17.2 4 V20 M13.2 16 L17.2 20 L21.2 16";

} // namespace

ImagePtr Glyphs::icon(std::string name, int points) {
    for (auto &c : name)
        c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    const auto key = name + "/" + std::to_string(points);
    if (const auto it = cache_.find(key); it != cache_.end())
        return it->second;
    const auto path = name == "bars" || name == "list" ? bars
                      : name == "chevrons"             ? chevrons
                      : name == "sort"                 ? sort
                      : name == "more"                 ? ""
                                                       : path_(name);
    if (path.empty() && name != "more")
        return nullptr;
    const int side = density * points;
    auto pixels = std::make_shared<Pixels>(side, side);
    Pen pen(*pixels, side / 24., 0, 0, points < 17 ? 2.5 : 1.9);
    if (name == "more") {
        for (double x : {5., 12., 19.})
            pen.disc(x, 12, 1.95);
    } else
        pen.stroke(path);
    auto result =
        uiui::Image::fromSource(pixels, density)->withRenderingMode(uiui::ImageRenderingMode::AlwaysTemplate);
    cache_.emplace(key, result);
    return result;
}

std::shared_ptr<ipr::LayerContent> Glyphs::tab(int index, const std::string &title, bool bold, double scale) {
    // UiUi's TabBar uses 94 × 54 template cells. The original four marks and
    // Typeset text share a single mask, including the liquid lens preview.
    using namespace uiui;
    constexpr int w = 94 * density, h = 54 * density;
    auto pixels = std::make_shared<Pixels>(w, h);
    const auto fontSize = std::clamp(10.75 * scale, 10., 14.);
    TextAttributes attributes;
    attributes.font = Font::systemFont(fontSize, bold ? FontWeight::Semibold : FontWeight::Medium);
    attributes.foregroundColor = Color::white();
    auto layout = StringLayout::create(AttributedString(title, attributes), {});
    if (layout) {
        const ipr::Point offset{std::round((94 - layout->size().width) * 2.) / 4.,
                                41. - layout->size().height / 2.};
        if (auto image = layout->image({94, 54}, density, offset))
            image->source()->rasterize(w, h, {w, h}, pixels->bytes);
        // Android high-contrast text may paint a fully opaque black outline
        // around the white glyph. UiUi tints alpha templates, so retain only
        // the premultiplied white ink. Otherwise adjacent strokes fuse solid.
        for (size_t offset = 0; offset + 3 < pixels->bytes.size(); offset += 4) {
            auto pixel = pixels->bytes.data() + offset;
            const auto ink = std::min(pixel[0], pixel[3]);
            std::fill_n(pixel, 4, ink);
        }
    }
    Pen pen(*pixels, density, 35 * density, 7 * density, bold ? 2.6 : 2.1);
    if (index == 0)
        pen.stroke("M3 12 H21 M12 3 V21");
    else if (index == 1) {
        pen.disc(12, 12, 10);
        pen.disc(12, 7, 1.25, true);
        for (int i = 11; i <= 17; ++i)
            pen.disc(12, i, 1.15, true);
    } else if (index == 2)
        pen.stroke(bars);
    else {
        pen.stroke(path_("Gear"));
        pen.disc(12, 12, 7.55);
        for (int tooth = 0; tooth < 6; ++tooth) {
            const double angle = std::numbers::pi * tooth / 3;
            pen.disc(12 + 8.55 * std::sin(angle), 12 - 8.55 * std::cos(angle), 1.95);
        }
        pen.disc(12, 12, bold ? 3.25 : 3.8, true);
    }
    return std::make_shared<ipr::ImageContent>(pixels);
}

} // namespace ledger
