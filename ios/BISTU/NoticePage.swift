import Foundation

struct CampusNotice: Codable, Equatable {
    let title: String
    let summary: String
    let sender: String
    let time: String
    let unread: Bool
}

struct NoticePage {
    let items: [CampusNotice]
    let cursor: String

    init(data: Data) throws {
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw CocoaError(.fileReadCorruptFile) }
        if let result = root["result"], String(describing: result) != "1" { throw URLError(.userAuthenticationRequired) }
        let payload = root["data"] as? [String: Any] ?? root
        let notices = payload["notices"] as? [String: Any] ?? payload
        guard let rows = notices["list"] as? [Any] else { throw CocoaError(.fileReadCorruptFile) }
        func text(_ object: [String: Any], _ keys: String...) -> String {
            for key in keys {
                guard let value = object[key], value is String || value is NSNumber else { continue }
                let s = String(describing: value).trimmingCharacters(in: .whitespacesAndNewlines)
                if !s.isEmpty && s != "null" { return s }
            }
            return ""
        }
        cursor = text(notices, "lastGetId")
        items = rows.compactMap { row in
            guard let o = row as? [String: Any] else { return nil }
            let flag = text(o, "isread", "isRead", "unread").lowercased()
            let summary = text(o, "content", "body", "summary", "description", "abstract", "intro")
                .replacingOccurrences(of: "<[^>]+>", with: " ", options: .regularExpression)
            return CampusNotice(title: text(o, "title", "subject", "name", "noticeTitle"),
                                summary: summary, sender: text(o, "publisher", "sender", "teacherName", "createUserName", "userName", "fromName"),
                                time: text(o, "createTime", "createdAt", "publishTime", "publishedAt", "time", "date", "createTimeStr"),
                                unread: flag == "0" || flag == "false")
        }
        if !rows.isEmpty && items.isEmpty { throw CocoaError(.fileReadCorruptFile) }
    }
}
