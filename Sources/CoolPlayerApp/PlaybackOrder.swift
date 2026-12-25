import Foundation

/// Only IDs are shuffled. The visible queue keeps its original order.
struct PlaybackOrder {
    private var pending: [UUID] = []
    private var history: [UUID] = []
    private var forward: [UUID] = []
    private var priority: [UUID] = []

    mutating func reset(queue: [UUID], current: UUID?) {
        history.removeAll()
        forward.removeAll()
        priority.removeAll()
        pending = queue.filter { $0 != current }.shuffled()
    }

    mutating func reconcile(old: [UUID], queue: [UUID]) {
        let allowed = Set(queue), known = Set(old)
        pending.removeAll { !allowed.contains($0) }
        history.removeAll { !allowed.contains($0) }
        forward.removeAll { !allowed.contains($0) }
        priority.removeAll { !allowed.contains($0) }
        pending.append(contentsOf: queue.filter { !known.contains($0) }.shuffled())
    }

    mutating func playNext(_ id: UUID) {
        priority.removeAll { $0 == id }
        priority.append(id)
        pending.removeAll { $0 == id }
        forward.removeAll { $0 == id }
    }

    mutating func next(queue: [UUID], current: UUID?, repeatAll: Bool) -> UUID? {
        guard !queue.isEmpty else { return nil }
        if let id = priority.popLast() ?? forward.popLast() {
            remember(current, limit: queue.count)
            return id
        }
        if pending.isEmpty {
            guard repeatAll else { return nil }
            pending = queue.shuffled()
            if pending.count > 1 && pending.last == current { pending.swapAt(0, pending.count - 1) }
        }
        guard let id = pending.popLast() else { return nil }
        remember(current, limit: queue.count)
        return id
    }

    mutating func previous(current: UUID?) -> UUID? {
        guard let id = history.popLast() else { return nil }
        if let current { forward.append(current) }
        return id
    }

    private mutating func remember(_ current: UUID?, limit: Int) {
        if let current { history.append(current) }
        if history.count > max(2, limit * 2) { history.removeFirst(limit) }
    }
}
