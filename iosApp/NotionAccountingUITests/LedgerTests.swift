import XCTest

final class LedgerTests: XCTestCase {
    private let app = XCUIApplication()

    override func setUpWithError() throws {
        continueAfterFailure = false
        app.launchEnvironment["UI_TEST_ACCOUNTING_DB"] = UUID().uuidString
        app.launchArguments = ["-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        let review = name.contains("testLegacyReview")
        let useArchive = review || name.contains("testAndroidBackup")
        if useArchive {
            let url = try XCTUnwrap(
                Bundle(for: Self.self).url(forResource: "AndroidSample", withExtension: "json"))
            var data = try Data(contentsOf: url)
            if review {
                var archive = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
                var docs = try XCTUnwrap(archive["documents"] as? [[String: Any]])
                let item = [
                    "type": "legacy", "page": UUID().uuidString.lowercased(),
                    "title": "待核零金额", "amount": "0", "tag": "日用", "day": "2026-01-10"
                ]
                docs.append(["current": ["item": item]])
                archive["documents"] = docs
                data = try JSONSerialization.data(withJSONObject: archive)
            }
            app.launchEnvironment["UI_TEST_ARCHIVE"] = String(decoding: data, as: UTF8.self)
        }
        app.launch()
        if !useArchive {
            XCTAssertTrue(app.buttons["open-accounts"].waitForExistence(timeout: 20))
            expect("记一笔支出")
        }
    }

    private func item(_ text: String) -> XCUIElement {
        app.descendants(matching: .any).matching(
            NSPredicate(format: "label == %@ OR identifier == %@", text, text)
        ).firstMatch
    }

    private func tap(_ text: String, file: StaticString = #filePath, line: UInt = #line) {
        let element = item(text)
        XCTAssertTrue(element.waitForExistence(timeout: 8), "找不到 " + text, file: file, line: line)
        element.tap()
    }

    private func capture(_ name: String) {
        let image = XCTAttachment(screenshot: app.screenshot())
        image.name = name
        image.lifetime = .keepAlways
        add(image)
    }

    private func tab(_ title: String, file: StaticString = #filePath, line: UInt = #line) {
        let button = app.tabBars.buttons[title]
        XCTAssertTrue(button.waitForExistence(timeout: 8), "找不到标签 " + title, file: file, line: line)
        button.tap()
    }

    private func homeShortcut(_ identifier: String, file: StaticString = #filePath, line: UInt = #line) {
        let button = app.buttons[identifier]
        XCTAssertTrue(button.waitForExistence(timeout: 8), "找不到首页快捷入口", file: file, line: line)
        button.tap()
    }

    private func backTo(_ title: String, file: StaticString = #filePath, line: UInt = #line) {
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(app.navigationBars[title].waitForExistence(timeout: 8), "返回 " + title, file: file, line: line)
    }

    func testIncomePersistsAndCancelIsSafe() throws {
        let control = app.segmentedControls.firstMatch
        XCTAssertTrue(control.waitForExistence(timeout: 5))
        XCTAssertTrue(control.buttons["支出"].isSelected)
        XCTAssertLessThan(control.buttons["收入"].frame.midX, control.buttons["支出"].frame.midX)
        XCTAssertFalse(app.buttons["quick-submit"].isEnabled)
        capture("添加交易首页")
        control.buttons["收入"].tap()
        expect("记一笔收入")
        XCTAssertTrue(control.buttons["收入"].isSelected)
        type("金额", "4321.09")
        capture("切换到收入后输入")
        tap("记一笔收入")
        expect("记一笔支出")
        tab("记录")
        expect("4,321.09")
        app.terminate()
        app.launch()
        expect("记一笔支出")
        tab("记录")
        expect("4,321.09")
        capture("重启后的收入")
        app.buttons["new-entry"].tap()
        tap("取消")
        XCTAssertTrue(item("取消").waitForNonExistence(timeout: 5))
        XCTAssertFalse(item("保留这次输入？").exists)
        expect("4,321.09")
        tab("添加")
        type("金额", "21.00")
        tap("记一笔支出")
        tab("记录")
        expect("4,300.09")
    }

    private func type(_ label: String, _ value: String, file: StaticString = #filePath, line: UInt = #line) {
        let native = app.textFields[label == "金额" ? "quick-amount" : "quick-note"]
        let field = (label == "金额" || label == "备注") && native.exists
            ? native
            : app.textViews.matching(NSPredicate(format: "label BEGINSWITH %@", label)).firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 8), "找不到输入框 " + label, file: file, line: line)
        field.tap()
        field.typeText(value)
    }

    private func expect(_ label: String, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(item(label).waitForExistence(timeout: 9), "找不到 " + label, file: file, line: line)
    }

    func testPortraitAndDraftAcrossTabs() {
        let device = XCUIDevice.shared
        defer { device.orientation = .portrait }
        let direction = app.segmentedControls.firstMatch
        direction.buttons["收入"].tap()
        expect("记一笔收入")
        type("金额", "88.40")
        let dismiss = app.buttons["收起键盘"]
        XCTAssertTrue(dismiss.waitForExistence(timeout: 5))
        let save = app.buttons["quick-submit"]
        XCTAssertFalse(dismiss.frame.intersects(save.frame))
        XCTAssertTrue(save.isHittable && dismiss.isHittable)
        tap("收起键盘")
        XCTAssertTrue(app.keyboards.firstMatch.waitForNonExistence(timeout: 8))
        device.orientation = .landscapeLeft
        XCTAssertTrue(app.navigationBars["添加交易"].waitForExistence(timeout: 5))
        XCTAssertGreaterThan(app.frame.height, app.frame.width)
        capture("设备转向后仍为竖屏")
        device.orientation = .portrait
        tab("统计")
        XCTAssertTrue(app.navigationBars["统计"].waitForExistence(timeout: 8))
        tab("添加")
        expect("记一笔收入")
        XCTAssertTrue(direction.buttons["收入"].isSelected)
        XCTAssertEqual(app.textFields["quick-amount"].value as? String, "88.40")
        XCTAssertTrue(app.buttons["quick-submit"].isEnabled)
    }

    func testSalaryAndCurrencyTransfer() {
        homeShortcut("open-accounts")
        tap("添加账户")
        type("账户名称", "Dollar")
        tap("币种")
        tap("USD")
        tap("保存")
        expect("0.00 USD")
        tap("汇率")
        tap("添加手动报价")
        type("1 USD =", "7.20")
        tap("保存")
        expect("7.2 CNY")
        backTo("账户")
        backTo("添加交易")

        homeShortcut("open-plans")
        tap("添加周期收入")
        type("每期预计金额", "1000")
        tap("保存")
        expect("1,000.00 USD")
        capture("工资待确认")
        tap("每月工资")
        tap("确认")
        expect("未来一年")
        XCTAssertTrue(item("今天").waitForNonExistence(timeout: 5))
        backTo("添加交易")
        homeShortcut("open-accounts")
        expect("1,000.00 USD")
        tap("转账与换汇")
        type("金额", "100")
        type("实际到账", "718")
        tap("收起键盘")
        type("手续费", "1")
        tap("收起键盘")
        capture("跨币种转账")
        tap("保存")
        expect("899.00 USD")
        expect("718.00 CNY")
        expect("7,190.80")
        capture("外币与本币余额")
        tab("统计")
        expect("7,192.80")
        expect("7,200.00")
        expect("7.20")
        capture("收支与手续费")
        app.terminate()
        app.launch()
        expect("记一笔支出")
        tab("统计")
        expect("7,192.80")
    }

    func testAndroidBackup() {
        // This fixture was exported through the Android system picker with only synthetic transactions.
        expect("恢复预览")
        expect("2 笔")
        capture("Android 备份预览")
        tap("用此备份替换本机账本")
        tap("替换")
        XCTAssertTrue(item("恢复预览").waitForNonExistence(timeout: 10))
        homeShortcut("open-accounts")
        expect("899.00 USD")
        expect("718.00 CNY")
        capture("Android 备份在 iPhone 恢复")
        tab("设置")
        tap("最近删除")
        expect("4,321.09 CNY")
    }

    func testLegacyReviewReturnsOneLevelWithoutPosting() {
        expect("恢复预览")
        tap("用此备份替换本机账本")
        tap("替换")
        XCTAssertTrue(item("恢复预览").waitForNonExistence(timeout: 10))
        let pending = "旧账待核对 · 1 笔"
        tap(pending)
        for _ in 0..<2 {
            expect("旧账核对")
            let row = app.descendants(matching: .any).matching(
                NSPredicate(format: "label CONTAINS %@", "待核零金额")
            ).firstMatch
            XCTAssertTrue(row.waitForExistence(timeout: 8))
            if !row.isHittable { app.swipeUp() }
            row.tap()
            expect("核对流水")
            XCTAssertFalse(item("删除记录").exists, "A local backup cannot authorize deleting a Notion page")
            tap("返回核对列表")
            XCTAssertTrue(item("核对流水").waitForNonExistence(timeout: 8))
        }
        tap("关闭")
        expect(pending)
    }

    func testExampleNavigation() {
        tab("记录")
        expect("从第一笔开始")
        tap("体验示例账本")
        expect("退出体验")
        capture("示例快速记账")
        for (identifier, title) in [("open-accounts", "账户"), ("open-plans", "计划")] {
            homeShortcut(identifier)
            XCTAssertTrue(app.navigationBars[title].waitForExistence(timeout: 6))
            capture(title)
            backTo("添加交易")
        }
        for title in ["统计", "设置", "记录"] {
            tab(title)
            XCTAssertTrue(app.navigationBars[title].waitForExistence(timeout: 6))
            capture(title)
        }
        expect("11,571.30")
        tab("添加")
        tap("退出体验")
        XCTAssertTrue(item("退出体验").waitForNonExistence(timeout: 6))
        tab("记录")
        expect("从第一笔开始")
    }
}
