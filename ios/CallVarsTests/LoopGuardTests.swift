import XCTest
#if canImport(CallVarsCore)
@testable import CallVarsCore
#else
@testable import CallVars
#endif

/// Port of Android LoopGuardTest (4 tests).
final class LoopGuardTests: XCTestCase {
    func testNormalProgressIsOk() {
        let g = LoopGuard(40)
        for i in 0..<10 { XCTAssertEqual(.ok, g.record(LoopGuard.signature("click", "\(i)", "page\(i)"))) }
        XCTAssertEqual(10, g.steps)
        XCTAssertEqual(30, g.left)
    }

    func testSameActionThreeTimesWarnsThenAsksTheUser() {
        let g = LoopGuard(40)
        let s = LoopGuard.signature("click", "7", "abc")
        XCTAssertEqual(.ok, g.record(s))
        XCTAssertEqual(.ok, g.record(s))
        XCTAssertEqual(.loopWarn, g.record(s))
        XCTAssertEqual(.ok, g.record(s))
        XCTAssertEqual(.ok, g.record(s))
        XCTAssertEqual(.askUser, g.record(s))
        g.resetAfterUser()
        XCTAssertEqual(0, g.loops)
        XCTAssertEqual(.ok, g.record(s))
    }

    func testTwoStepCycleIsALoop() {
        let g = LoopGuard(40)
        let a = LoopGuard.signature("click", "3", "p1"), b = LoopGuard.signature("back", "", "p2")
        var v: LoopGuard.Verdict = .ok
        for _ in 0..<3 { XCTAssertEqual(.ok, g.record(a)); v = g.record(b) }
        XCTAssertEqual(.loopWarn, v)
    }

    func testStepLimitAndBudgetFollowTheLevelCap() {
        let g = LoopGuard(3)
        XCTAssertEqual(.ok, g.record("a"))
        XCTAssertEqual(.ok, g.record("b"))
        XCTAssertEqual(.stepLimit, g.record("c"))
        g.extend(5)
        XCTAssertEqual(.ok, g.record("d"))
        XCTAssertEqual(40, LoopGuard.stepBudget(4))
        XCTAssertEqual(40, LoopGuard.stepBudget(3))
        XCTAssertEqual(25, LoopGuard.stepBudget(2))
        XCTAssertEqual(15, LoopGuard.stepBudget(1))
    }
}
