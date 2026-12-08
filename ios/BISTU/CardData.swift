import Foundation
import CoreFoundation

enum CardError: LocalizedError {
    case session, response, missingCard
    var errorDescription: String? {
        switch self {
        case .session: return "门户会话未建立或已过期，请重新登录。"
        case .response: return "门户返回的数据无法识别，请稍后重试。"
        case .missingCard: return "门户未返回当月消费卡片。"
        }
    }
}

struct CardEntry: Equatable {
    let merchant: String
    let time: String
    let cents: Int
    let balance: Int
    let direction: Int?
}

struct CardSnapshot {
    let monthSpent: Int
    private let pages: [[CardEntry]]
    let lastPage: Int
    var currentPage: Int { pages.count }
    var hasMore: Bool { currentPage < lastPage }

    var networkTopUp: Int? {
        let hits = pages.flatMap { $0 }.filter { entry in
            ["网费", "网络中心", "校园网", "上网"].contains { entry.merchant.contains($0) }
        }
        guard !hits.isEmpty else { return nil }
        var total = 0
        for item in hits {
            let next = total.addingReportingOverflow(item.cents)
            guard !next.overflow else { return nil }
            total = next.partialValue
        }
        return total
    }

    var entries: [CardEntry] {
        let sorted = pages.flatMap { $0 }.enumerated().sorted {
            $0.element.time == $1.element.time ? $0.offset < $1.offset : $0.element.time > $1.element.time
        }.map(\.element)
        return sorted.indices.map { index in
            let row = sorted[index]
            let older = index + 1 < sorted.count ? sorted[index + 1].balance : nil
            let direction = older.flatMap { row.balance == $0 ? nil : (row.balance > $0 ? 1 : -1) }
            return CardEntry(merchant: row.merchant, time: row.time, cents: row.cents, balance: row.balance, direction: direction)
        }
    }

    static func body(_ data: Data) throws -> [String: Any] {
        guard let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw CardError.response }
        if let code = obj["e"], String(describing: code) != "0" { throw CardError.response }
        return obj["d"] as? [String: Any] ?? obj
    }

    static func cardID(_ node: Any) -> String? {
        if let obj = node as? [String: Any] {
            if obj["key"] as? String == "card.spentMonth" {
                for key in ["id", "data_id", "dataId", "cardId"] {
                    if let value = obj[key] as? String, !value.isEmpty { return value }
                    if let value = obj[key] as? NSNumber, CFGetTypeID(value) != CFBooleanGetTypeID() { return value.stringValue }
                }
            }
            for value in obj.values { if let match = cardID(value) { return match } }
        } else if let array = node as? [Any] {
            for value in array { if let match = cardID(value) { return match } }
        }
        return nil
    }

    private static func cents(_ value: Any?) throws -> Int {
        if let number = value as? NSNumber, CFGetTypeID(number) == CFBooleanGetTypeID() { throw CardError.response }
        guard let value, let n = Decimal(string: String(describing: value), locale: Locale(identifier: "en_US_POSIX")),
              let raw = Double(String(describing: value)), raw.isFinite,
              let result = Int(exactly: raw), result != Int.min, Decimal(result) == n else { throw CardError.response }
        return result
    }

    init(detail: Data, records: Data) throws {
        guard let total = try Self.body(detail)["data"] as? [String: Any] else { throw CardError.response }
        let page = try Self.readPage(records)
        monthSpent = try Self.cents(total["value"])
        pages = [page.rows]
        lastPage = page.lastPage ?? 1
    }

    private init(monthSpent: Int, pages: [[CardEntry]], lastPage: Int) {
        self.monthSpent = monthSpent
        self.pages = pages
        self.lastPage = lastPage
    }

    func appendingPage(_ data: Data) throws -> Self {
        let page = try Self.readPage(data)
        guard hasMore, !page.rows.isEmpty, !pages.contains(page.rows) else { throw CardError.response }
        return Self(monthSpent: monthSpent, pages: pages + [page.rows],
                    lastPage: max(currentPage + 1, page.lastPage ?? lastPage))
    }

    private static func readPage(_ data: Data) throws -> (rows: [CardEntry], lastPage: Int?) {
        let body = try Self.body(data)
        guard let rows = body["data"] as? [[String: Any]] else { throw CardError.response }
        let lastPage = body["max_page"].flatMap { Int(String(describing: $0)) }.map { max(1, $0) }
        let entries = try rows.map { row -> CardEntry in
            guard let time = row["JYRQ"] as? String, !time.isEmpty else { throw CardError.response }
            return try CardEntry(merchant: row["SHMC"] as? String ?? "未知商户", time: time,
                                 cents: abs(Self.cents(row["JYJE"])), balance: Self.cents(row["KNYE"]), direction: nil)
        }
        return (entries, lastPage)
    }
}
