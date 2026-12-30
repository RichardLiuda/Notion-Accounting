#pragma once

#include "Source/Animation/Morph/LiquidMorphAnimation/LiquidMorphAnimation.h"
#include "Source/Glass/GlassGroupView/GlassGroupView.h"
#include "Scene/SDFLayer.h"
#include <algorithm>
#include <cmath>

namespace ledger {

// Use one blur after compositing the portals. The lens still magnifies and
// refracts their contents. Blurring each text layer again is redundant.
inline auto recordMotionSettings(bool records) {
    auto settings = uiui::detail::morph::MorphAnimationSettings::standard();
    if (records)
        settings.crossfadeBlur = 0;
    return settings;
}

// Use the same analytical SDF union as UiUi's navigation platters. On a
// high-density display the original 20 pt animated Gaussian performs several
// full texture passes for both the glass contour and its displacement map.
// Drive the two matching contours from the original spring in point units.
inline void recordMenuUnion(uiui::detail::glass::GlassGroupView &glass,
                            const uiui::detail::morph::LiquidMorphAnimation &motion) {
    const double width = std::max(0., motion.unionGaussianRadius());
    for (const auto &layer : motion.layer()->sublayers()) {
        if (auto *lens = dynamic_cast<ipr::SDFLayer *>(layer.get())) {
            lens->setGaussianRadius(0);
            lens->setSmoothness(width);
            glass.setGaussianRadius(0);
            glass.setSmoothness(width);
            return;
        }
    }
    glass.setGaussianRadius(width);
}

// The two filtered portals are positioned in window coordinates. Preserve
// that origin and the full gesture container, but skip the empty lower part
// of the blur/displacement texture. Include the kick, spring overshoot, lens
// magnification and displacement for the pinned UiUi material.
inline ipr::Size recordLensSize(ipr::Size bounds, const ipr::Rect &button, const ipr::Rect &menu) {
    if (menu.size.height <= 0 || button.size.height <= 0)
        return bounds;
    const auto &settings = uiui::detail::morph::MorphAnimationSettings::standard();
    const double bottom = std::max(button.origin.y + button.size.height, menu.origin.y + menu.size.height);
    const double margin = std::abs(settings.menuKickBase) + settings.lensingDisplacement +
                          4 * settings.lensingBlurRadius +
                          menu.size.height * (.05 + (settings.blurOutMaxScale - 1) / 2);
    return {bounds.width, std::min(bounds.height, std::ceil(bottom + margin))};
}

// Keep the list, touch-continuation and submenu timers on real time. Only
// the records button's two liquid shapes and tint share this faster clock.
// The first tick has no previous timestamp. Start with a visible spring
// sample instead of submitting an expensive frame identical to the button.
inline double recordMotionStep(double delta, bool first, bool closing) {
    return (first ? 1.0 / 60 : delta) * (closing ? 2.5 : 1.7);
}

// UiUi also tracks hidden portal springs. Their numerical tails can outlive
// the visible morph by a second. Inspect both shapes in window points, so a
// reversal or the first zero crossing of the spring cannot remove live glass.
inline bool recordMenuAtRest(const uiui::detail::morph::LiquidMorphAnimation &motion, bool closing,
                             const ipr::Rect &button, const ipr::Rect &menu) {
    if (motion.unionGaussianRadius() > 1)
        return false;
    const auto shapes = motion.shapes();
    const auto &outer = shapes[closing ? 1 : 0].rect;
    const auto &inner = shapes[closing ? 0 : 1].rect;
    const auto &target = closing ? button : menu;
    const auto dx = outer.origin.x - target.origin.x;
    const auto dy = outer.origin.y - target.origin.y;
    constexpr double tolerance = 1.25;
    if (target.size.width <= 0 || target.size.height <= 0 || std::abs(dx) > tolerance ||
        std::abs(dy) > tolerance || std::abs(dx + outer.size.width - target.size.width) > tolerance ||
        std::abs(dy + outer.size.height - target.size.height) > tolerance)
        return false;
    return inner.origin.x >= target.origin.x && inner.origin.y >= target.origin.y &&
           inner.origin.x + inner.size.width <= target.origin.x + target.size.width &&
           inner.origin.y + inner.size.height <= target.origin.y + target.size.height;
}
} // namespace ledger
