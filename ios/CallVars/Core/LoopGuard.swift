import Foundation

/// 4.4.26 Agent Browser loop guard (ported 1:1 from Android `LoopGuard.java`). Counts the operator's steps against the
/// task budget (40 steps; fewer when Agent levels caps the levels) and spots a loop: the same action on the same page
/// repeated three times, or a cycle of two or three actions repeated three times. The first loop tells the AI to try
/// something different; the second stops and asks the user.
final class LoopGuard {
    enum Verdict { case ok, loopWarn, askUser, stepLimit }

    static let defaultSteps = 40
    let maxSteps: Int
    private var recent: [String] = []
    private(set) var steps = 0
    private(set) var loops = 0

    init(_ maxSteps: Int) { self.maxSteps = max(1, maxSteps) }

    var left: Int { max(0, maxSteps - steps) }

    /// The step budget under the Agent levels cap (Auto or Max 3+: 40; Max 2: 25; Max 1: 15).
    static func stepBudget(_ maxLevel: Int) -> Int {
        if maxLevel >= 3 { return defaultSteps }
        if maxLevel == 2 { return 25 }
        return 15
    }

    /// One action's signature: what it did, to which element / value, on which page state.
    static func signature(_ action: String?, _ target: String?, _ pageFingerprint: String?) -> String {
        (action ?? "") + "|" + (target ?? "") + "|" + (pageFingerprint ?? "")
    }

    /// Records one step and says whether to go on.
    @discardableResult
    func record(_ signature: String?) -> Verdict {
        steps += 1
        recent.append(signature ?? "")
        if recent.count > 12 { recent.removeFirst() }
        if looping() {
            loops += 1
            recent.removeAll() // a fresh repetition is needed to count again
            if loops >= 2 { return .askUser }
            return steps >= maxSteps ? .stepLimit : .loopWarn
        }
        return steps >= maxSteps ? .stepLimit : .ok
    }

    /// After the user answered (or took over), the loop count starts again.
    func resetAfterUser() { loops = 0; recent.removeAll() }

    /// Adds steps (the user granted more after the limit).
    func extend(_ more: Int) { steps = max(0, steps - max(0, more)) }

    private func looping() -> Bool {
        let n = recent.count
        for p in 1...3 {
            let need = p * 3
            if n < need { continue }
            var same = true
            var i = n - need
            while i < n - p && same {
                if recent[i] != recent[i + p] { same = false }
                i += 1
            }
            if !same { continue }
            // A period-p cycle must contain p different actions (ABAB with A==B is period 1, handled above).
            if p > 1 {
                var distinct = false
                for k in (n - p)..<(n - 1) where recent[k] != recent[k + 1] { distinct = true }
                if !distinct { continue }
            }
            return true
        }
        return false
    }
}
