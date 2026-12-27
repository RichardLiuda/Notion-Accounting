import XCTest

final class LedgerTests: XCTestCase {
    private let app = XCUIApplication()

    override func setUpWithError() throws {
        continueAfterFailure = false
        app.launchEnvironment["UI_TEST_ACCOUNTING_DB"] = UUID().uuidString
        app.launchArguments = ["-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launch()
        XCTAssertTrue(app.buttons["new-entry"].waitForExistence(timeout: 20))
    }

    private func item(_ text: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label == %@ OR identifier == %@", text, text)).firstMatch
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

    func testIncomePersistsAndCancelIsSafe() throws {
        XCTAssertTrue(item("从第一笔开始").waitForExistence(timeout: 12))
        capture("流水起始页")
        app.buttons["new-entry"].tap()
        tap("收入")
        let input = app.textFields.firstMatch
        XCTAssertTrue(input.waitForExistence(timeout: 6))
        input.tap()
        input.typeText("4321.09")
        capture("切换到收入后输入")
        tap("保存")
        XCTAssertTrue(item("4,321.09").waitForExistence(timeout: 8))
        app.terminate()
        app.launch()
        XCTAssertTrue(item("4,321.09").waitForExistence(timeout: 14))
        capture("重启后的收入")
        app.buttons["new-entry"].tap()
        tap("取消")
        XCTAssertTrue(item("4,321.09").waitForExistence(timeout: 8))
    }

    func testExampleNavigation() {
        tap("体验示例账本")
        XCTAssertTrue(item("退出体验").waitForExistence(timeout: 8))
        capture("示例流水")
        for title in ["账户", "计划", "统计", "流水"] {
            app.tabBars.buttons[title].tap()
            XCTAssertTrue(app.navigationBars[title].waitForExistence(timeout: 6))
            capture(title)
        }
        tap("退出体验")
        XCTAssertTrue(item("从第一笔开始").waitForExistence(timeout: 6))
    }
}
