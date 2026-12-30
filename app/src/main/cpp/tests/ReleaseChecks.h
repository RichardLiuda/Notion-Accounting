#pragma once

// Feed a new snapshot immediately on up, while UiUi's own spring is still
// running. A test which waits for Scene::tap to settle misses this regression.
void releaseDuringRebind() {
    Scene s;
    auto center = [&](const std::string &key, const std::string &value = "") {
        const auto b = s.node(key, value).bounds;
        return ipr::Point{b.origin.x + b.size.width / 2, b.origin.y + b.size.height / 2};
    };
    auto flexAt = [&](ipr::Point p) -> std::shared_ptr<FlexInteraction> {
        for (auto view = s.window->hitTest(p); view; view = view->superview())
            for (const auto &interaction : view->interactions())
                if (auto flex = std::dynamic_pointer_cast<FlexInteraction>(interaction))
                    return flex;
        return {};
    };
    auto press = [&](ipr::Point p) {
        s.events.clear();
        s.sample(PointerPhase::Began, p);
        s.advance(12);
    };
    auto up = [&](ipr::Point p, const Page &next, const std::string &key) {
        s.sample(PointerPhase::Ended, p);
        s.ledger.update(next);
        s.advance(1);
        require(s.events.size() == 1 && s.events.front().key == key, "release dispatched incorrectly: " + key);
        s.validateComposition();
    };
    auto returning = [&](const std::shared_ptr<FlexInteraction> &flex, const std::string &key) {
        require(flex && flex->currentUpdate().scale.x > 1.001, key + " snapped on touch up");
        s.advance(70);
        require(!flex->isActive() && std::abs(flex->currentUpdate().scale.x - 1) < .001 &&
                    s.events.size() == 1, key + " did not settle once");
    };

    auto quickPage = quick();
    s.show(quickPage);
    const auto submit = center("save");
    const auto material = flexAt(submit);
    press(submit);
    require(material && material->isActive(), "save did not lift");
    quickPage.rows.back().title = "保存中";
    quickPage.rows.back().flags = "tap,disabled,busy";
    up(submit, quickPage, "save");
    require(s.events.size() == 1, "a save was repeated");
    quickPage.rows.back().title = "记一笔收入";
    quickPage.rows.back().flags = "tap";
    quickPage.rows.back().tone = "green";
    s.ledger.update(quickPage);
    s.advance(1);
    require(material == flexAt(submit), "changing enabled state or tint replaced the save button");
    returning(material, "save");
    s.tap("save");

    Page history{{"page", "book", "记录", "2", "", "", "", "root", "", {"0", "0", "", "1/false"}},
                 {{"period", "month", "2026年12月", "", "", "", "", "tap", "", {"上月", "本月", "下月"}},
                  {"balance", "eye", "本月结余", "10", "隐藏金额", "Eye", "", "tap", "", {"12", "2"}},
                  {"segment", "filter", "", "0", "", "", "", "tap", "", {"全部", "收入", "支出"}}}};
    s.show(history);
    for (const auto &index : {"0", "1", "2"}) {
        const auto p = center("month", index);
        const auto plate = flexAt(p);
        press(p);
        require(plate && plate->isActive(), "period control did not lift");
        history.rows[0].title = history.rows[0].title == "2026年12月" ? "2026年9月" : "2026年12月";
        history.rows[1].value += "0";
        up(p, history, "month");
        require(plate == flexAt(center("month", index)), "changing the period replaced the glass");
        returning(plate, "period");
    }
    auto eye = center("eye");
    auto button = s.window->hitTest(eye);
    press(eye);
    history.rows[1].value = "••••";
    history.rows[1].extras = {"••••", "••••"};
    history.rows[1].icon = "Hide";
    history.header.extras[3] = "1/true";
    up(eye, history, "eye");
    require(button->window() == s.window, "mask toggle replaced the live eye button");
    s.advance(70);

    auto selected = center("filter", "0");
    auto other = center("filter", "1");
    auto hit = s.window->hitTest(selected);
    while (hit && !std::dynamic_pointer_cast<SegmentedControl>(hit))
        hit = hit->superview();
    auto segment = std::dynamic_pointer_cast<SegmentedControl>(hit);
    require(segment != nullptr, "filter did not mount");
    const auto lens = segment->liquidLensView();
    press(selected);
    s.sample(PointerPhase::Moved, other);
    s.advance(4);
    history.rows.back().value = "1";
    history.rows.insert(history.rows.begin(), Row{"hint", "newHint", "日期已更新"});
    up(other, history, "filter");
    require(segment->window() == s.window && lens == segment->liquidLensView() && lens->liftProgress() > 0,
            "inserting a row swallowed the filter release");
    s.advance(80);
    require(lens->liftProgress() < .01 && segment->selectedSegmentIndex() == 1,
            "filter lens did not settle on the selection");

    Page receipt{{"page", "edit", "编辑", "0", "", "", "", "modal", "", {"1", "0"}},
                 {{"line", "date", "日期", "2026-12-01", "", "", "", "tap", "fields"},
                  {"toggle", "paid", "已到账", "1", "", "", "", "tap", "fields"}}};
    s.show(receipt);
    const auto bounds = s.node("paid").bounds;
    const ipr::Point knob{bounds.origin.x + bounds.size.width - 37, bounds.origin.y + bounds.size.height / 2};
    auto control = s.window->hitTest(knob);
    while (control && !std::dynamic_pointer_cast<Switch>(control))
        control = control->superview();
    auto paid = std::dynamic_pointer_cast<Switch>(control);
    require(paid && paid->isOn(), "missing arrival switch");
    press(knob);
    receipt.rows[0].title = "预计到账日";
    receipt.rows[1].value = "0";
    receipt.rows[1].detail = "确认后计入余额和收支";
    up(knob, receipt, "paid");
    require(paid->window() == s.window && !paid->isOn(), "a changed date and hint replaced the switch");
    s.advance(70);
    s.tap("paid");
    require(s.events[0].value.empty(), "row tap should toggle the current model value");
    const auto resized = s.node("paid").bounds;
    const ipr::Point updated{knob.x, resized.origin.y + resized.size.height / 2};
    press(updated);
    s.sample(PointerPhase::Ended, updated);
    require(s.events.size() == 1 && s.events[0].key == "paid" && s.events[0].value == "1",
            "reused switch fired a stale or duplicate value");
}

// A slow draw can leave two taps ahead of the next model. Deliver the first
// result after tap two, then tap the first position again before applying the
// second result. The last intent must reach the model, exactly once.
void delayedSegmentSelection(Scene &s, Page report, size_t row) {
    report.selectionThrough = 0;
    s.show(report);
    auto &item = report.rows.at(row);
    const auto first = s.node(item.key, "1").bounds;
    const auto second = s.node(item.key, "0").bounds;
    auto tap = [&](const ipr::Rect &b, int index) {
        const ipr::Point center{b.origin.x + b.size.width / 2, b.origin.y + b.size.height / 2};
        s.events.clear();
        s.sample(PointerPhase::Began, center, 0);
        s.sample(PointerPhase::Ended, center, 0);
        if (index < 0) {
            require(s.events.empty(), "stable segment re-selection emitted a duplicate");
            return;
        }
        require(s.events.size() == 1 && s.events[0].key == item.key &&
                    s.events[0].value == std::to_string(index) &&
                    s.events[0].selectionId > report.selectionThrough,
                "a delayed model swallowed or duplicated the next segment change");
        report.selectionThrough = s.events[0].selectionId;
        item.value = s.events[0].value;
    };
    tap(first, 1);
    s.ledger.update(report);
    tap(second, 0);
    s.advance(1);
    s.ledger.update(report);
    tap(first, 1);
    s.advance(1);
    s.ledger.update(report);
    s.advance(36);
    tap(first, -1);
    // A real programmatic change after the acknowledgement still applies.
    item.value = "0";
    s.show(report);
    tap(first, 1);
    s.show(report);
}

// The date selector stays put while every section beneath it slides, including
// the *other* segmented control. Re-enter layout before that slide completes.
void rapidSections(Scene &s, Page report, Page book) {
    report.header.extras = book.header.extras = {"0", "0", "", "1/false"};
    report.rows[1].flags = "tap,reportRange";
    report.rows.push_back({"section", "rank", "分类排行"});
    delayedSegmentSelection(s, report, 1);
    delayedSegmentSelection(s, report, 4);
    s.show(report);
    // The leftmost hit rect clips against the viewport on a negative slide.
    // Track the centre divider using the second segment's leading edge.
    const auto initial = s.node("direction", "1").bounds;
    const auto period = s.node("period", "0").bounds;
    auto offset = [&] { return s.node("direction", "1").bounds.origin.x - initial.origin.x; };
    auto select = [&](size_t row, int index, int ticks) {
        auto &item = report.rows[row];
        const auto value = std::to_string(index);
        const auto b = s.node(item.key, value).bounds;
        const ipr::Point center{b.origin.x + b.size.width / 2, b.origin.y + b.size.height / 2};
        s.events.clear();
        s.sample(PointerPhase::Began, center, 1);
        s.sample(PointerPhase::Ended, center, 0);
        require(s.events.size() == 1 && s.events.front().key == item.key && s.events.front().value == value,
                "interrupted segment ignored or duplicated a selection");
        item.value = value;
        s.ledger.update(report);
        s.advance(ticks);
        require(!s.ledger.hasPendingPage(), "rapid selection left an unapplied page");
    };

    select(1, 0, 2);
    const auto first = offset();
    require(first < -1 && first >= -26.01, "date change lost the slide");
    // A fresh calculation is independent of the gesture. Keep the partial
    // slide when a retained group gets new bounds and its neighbours move.
    report.rows[3].value = "30";
    report.rows[2].title = "2026年12月30日";
    s.ledger.update(report);
    s.advance(2);
    require(offset() > first && offset() < 0, "model refresh restarted or cancelled the slide");
    for (int i = 0; i < 4; ++i) {
        for (const int index : {1, 2, 3, 2, 1, 0}) {
            select(1, index, 1 + i);
            require(std::abs(offset()) <= 26.01, "consecutive slides accumulated translation");
            require(s.node("period", "0").bounds == period, "report selector moved with the data");
        }
    }
    select(4, 1, 2);
    select(4, 0, 2);
    select(1, 3, 1);
    s.ledger.update(book);
    s.advance(2);
    s.ledger.update(report);
    s.advance(2);
    require(std::abs(offset()) < .01, "cached tab restored a stale offset");
    s.advance(60);
    s.validateComposition();
    s.tap("month", "2");
    report.reduceMotion = true;
    s.show(report);
    select(1, 2, 1);
    require(std::abs(offset()) < .01, "reduced motion should not translate the report");
}
