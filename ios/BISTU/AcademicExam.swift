import Foundation

struct AcademicExam {
    let course, kind, room, seat, rawTime, note: String
    let start, end: Date?

    static var campusCalendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Asia/Shanghai")!
        return calendar
    }
    var finish: Date? { end ?? start?.addingTimeInterval(3600) }

    func countdown(at now: Date) -> String {
        guard let start, let finish else { return "时间待定" }
        if now >= finish { return "已结束" }
        if now >= start { return "正在进行" }
        let calendar = Self.campusCalendar
        let days = calendar.dateComponents([.day], from: calendar.startOfDay(for: now), to: calendar.startOfDay(for: start)).day ?? 0
        switch days {
        case 0: return "今天"
        case 1: return "明天"
        default: return "还有 \(days) 天"
        }
    }

    private static let datePattern = try! NSRegularExpression(pattern: #"(?<!\d)(\d{4})[-/.年](\d{1,2})[-/.月](\d{1,2})(?!\d)|(?<!\d)(\d{4})(\d{2})(\d{2})(?!\d)"#)
    private static let clockPattern = try! NSRegularExpression(pattern: #"(?<!\d)(\d{1,2})[:：](\d{2})(?!\d)"#)

    private static func numbers(_ pattern: NSRegularExpression, in text: String) -> [[Int]] {
        let ns = text as NSString
        return pattern.matches(in: text, range: NSRange(location: 0, length: ns.length)).map { match in
            (1..<match.numberOfRanges).compactMap { index in
                let range = match.range(at: index)
                return range.location == NSNotFound ? nil : Int(ns.substring(with: range))
            }
        }
    }

    private static func instant(_ date: [Int]?, _ clock: [Int]?) -> Date? {
        guard let date, date.count == 3, let clock, clock.count == 2 else { return nil }
        let parts = DateComponents(year: date[0], month: date[1], day: date[2], hour: clock[0], minute: clock[1])
        let calendar = campusCalendar
        guard parts.isValidDate(in: calendar) else { return nil }
        return calendar.date(from: parts)
    }

    init?(row: [String: Any]) {
        func pick(_ keys: String...) -> String {
            for key in keys {
                guard let raw = row[key], raw is String || raw is NSNumber else { continue }
                let value = String(describing: raw).trimmingCharacters(in: .whitespacesAndNewlines)
                if !value.isEmpty && value != "null" { return value }
            }
            return ""
        }
        course = pick("KCMC","KCM","KCNAME","courseName","COURSE_NAME")
        guard !course.isEmpty else { return nil }
        kind = pick("KSLXMC","KSLBMC","KSLX","examType")
        room = pick("CDMC","JASMC","JSMC","KSDD","examRoom","CDM")
        seat = pick("ZWH","ZWHMC","seatNo","seat")
        note = pick("BZ","MS","note","remark")
        let day = pick("KSRQ","KSRQ_STR","examDate","KSRQSTR","KS_DATE","RQ")
        let time = pick("KSSJ","KSSJ_STR","examTime","KSSJSTR","KS_TIME","SJ")
        let endDay = pick("JSRQ","JSRQ_STR","endDate")
        let endTime = pick("JSSJ","JSSJ_STR","endTime")
        rawTime = [day,time,endDay,endTime].filter { !$0.isEmpty }.joined(separator: " ")
        let date = Self.numbers(Self.datePattern, in: day + " " + time).first
        let clocks = Self.numbers(Self.clockPattern, in: time.isEmpty ? day : time)
        start = Self.instant(date, clocks.first)
        let finalDate = Self.numbers(Self.datePattern, in: endDay).first ?? date
        let lastClock = clocks.dropFirst().first ?? Self.numbers(Self.clockPattern, in: endTime).first
        let candidate = Self.instant(finalDate, lastClock)
        if let start, let candidate, candidate <= start, date == finalDate {
            end = Self.campusCalendar.date(byAdding: .day, value: 1, to: candidate)
        } else { end = candidate }
    }

    static func parse(_ data: Data) throws -> [Self] {
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw ExamError.shape }
        if let code = root["code"], String(describing: code) != "0" { throw ExamError.rejected }
        let payload = root["datas"] as? [String: Any]
        let nested = payload?.values.compactMap { ($0 as? [String: Any])?["rows"] as? [Any] }.first
        guard let rows = nested ?? payload?["rows"] as? [Any] ?? payload?.values.compactMap({ $0 as? [Any] }).first ?? root["rows"] as? [Any] else { throw ExamError.shape }
        let exams = rows.compactMap { ($0 as? [String: Any]).flatMap(Self.init(row:)) }
        if !rows.isEmpty && exams.isEmpty { throw ExamError.shape }
        return exams.sorted { ($0.start ?? .distantFuture) < ($1.start ?? .distantFuture) }
    }
}

enum ExamError: LocalizedError {
    case shape, rejected, login
    var errorDescription: String? {
        switch self {
        case .shape: return "教务响应中未找到可识别的考试安排。"
        case .rejected: return "教务系统未返回成功结果。"
        case .login: return "教务会话不可用，请在校园网或学校 VPN 下登录。"
        }
    }
}
