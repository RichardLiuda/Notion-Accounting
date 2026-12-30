#pragma once

#include "UiUi/Controllers/ViewController.h"
#include "UiUi/Images/Image.h"
#include <cstdint>
#include <functional>
#include <limits>
#include <map>
#include <string>
#include <vector>

namespace ledger {

// All geometry in the scene is in points. The JNI boundary alone converts to pixels.
struct Row {
    std::string kind, key, title, value, detail, icon, tone, flags, group;
    std::vector<std::string> extras;

    bool has(std::string_view flag) const;
    int index() const;
    bool operator==(const Row &) const = default;
};

struct Page {
    Row header;
    std::vector<Row> rows;
    double scale = 1;
    bool dark = false;
    bool reduceMotion = false;
    bool highContrast = false;
    // A synchronous client is already up to date. Android supplies the last
    // native selection processed by its main thread when it built this page.
    std::int64_t selectionThrough = std::numeric_limits<std::int64_t>::max();

    bool operator==(const Page &) const = default;
};

struct Node {
    std::string key, value;
    ipr::Rect bounds;
    std::int64_t selectionId = 0;
};

using Event = std::function<void(const Node &)>;
using PathLookup = std::function<std::string(const std::string &)>;

class Glyphs {
  public:
    explicit Glyphs(PathLookup lookup) : path_(std::move(lookup)) {}
    std::shared_ptr<const uiui::Image> icon(std::string name, int points = 22);
    std::shared_ptr<ipr::LayerContent> tab(int index, const std::string &title, bool bold, double scale);

  private:
    PathLookup path_;
    std::map<std::string, std::shared_ptr<const uiui::Image>> cache_;
};

class GlassLedger {
  public:
    // Keep in sync with the Android dispatcher. Only a successful Commit can
    // produce a predictive back event, after UiUi finishes the transition.
    enum class BackPhase { Start, Progress, Cancel, Commit };

    GlassLedger(Event event, PathLookup path);
    ~GlassLedger();
    std::shared_ptr<uiui::ViewController> root();
    void update(Page page, std::vector<Page> covered = {});
    void didDispatchPointer();
    void trimMemory();
    bool reconcile();
    bool predictiveBack(BackPhase phase, double progress = 0, bool rightEdge = false);
    bool hasPredictiveBack() const;
    bool hasPendingPage() const;
    bool activateCommand(const std::string &key);
    std::vector<Node> nodes();
    std::optional<ipr::Rect> textRect(std::string_view key);
    void focus(const std::string &key);
    bool scroll(bool forward);

  private:
    class State;
    std::shared_ptr<State> state_;
};

} // namespace ledger
