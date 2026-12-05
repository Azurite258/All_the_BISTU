import Foundation

struct Course: Codable, Hashable {
    let courseName: String
    var week, beginTime, endTime: String
    let weeksAndTeachers: String?
    let courseCode: String?
    let teachClassId: String?
    let placeName: String?
    var dayOfWeek, beginSection, endSection: Int

    func occurs(in number: Int) -> Bool {
        guard number > 0, number <= week.count else { return false }
        return week[week.index(week.startIndex, offsetBy: number - 1)] == "1"
    }
}

struct CourseChange: Codable, Identifiable {
    enum Action: String, Codable {
        case move, copy, hide, note
        var title: String {
            switch self {
            case .move: return "移动"
            case .copy: return "复制"
            case .hide: return "删除"
            case .note: return "备注"
            }
        }
    }
    var id = UUID()
    var original: Course
    let week: Int?
    let action: Action
    var replacement: Course?
    let note: String?
}

enum CourseEdits {
    static let starts = ["08:00","08:50","09:50","10:40","11:30","13:30","14:20","15:20","16:10","17:00","18:30","19:20","20:10","21:00","21:55","22:05","22:15"]
    static let ends = ["08:45","09:35","10:35","11:25","12:15","14:15","15:05","16:05","16:55","17:45","19:15","20:05","20:55","21:45","22:00","22:10","22:20"]

    struct Entry {
        var course: Course
        let original: Course
        var note: String?
        var copyID: UUID?
    }

    static func reattach(_ changes: [CourseChange], to courses: [Course]) -> [CourseChange] {
        let available = Set(courses)
        return changes.map { change in
            let old = change.original
            guard !available.contains(old), let classID = old.teachClassId, !classID.isEmpty else { return change }
            let sameClass = courses.filter {
                $0.teachClassId == classID && (old.courseCode == nil || $0.courseCode == old.courseCode)
            }
            let sameSlot = sameClass.filter {
                $0.dayOfWeek == old.dayOfWeek && $0.beginSection == old.beginSection && $0.endSection == old.endSection
            }
            let match = sameSlot.count == 1 ? sameSlot.first : sameClass.count == 1 ? sameClass.first : nil
            guard let match else { return change }
            var result = change
            result.original = match
            if let replacement = result.replacement {
                var rebased = match
                rebased.dayOfWeek = replacement.dayOfWeek
                rebased.beginSection = replacement.beginSection
                rebased.endSection = replacement.endSection
                rebased.beginTime = replacement.beginTime
                rebased.endTime = replacement.endTime
                result.replacement = rebased
            }
            return result
        }
    }

    static func entries(_ courses: [Course], changes: [CourseChange], week: Int, includeOtherWeeks: Bool) -> [Entry] {
        let byCourse = Dictionary(grouping: changes, by: \.original)
        return courses.flatMap { original -> [Entry] in
            let active = original.occurs(in: week)
            guard active || includeOtherWeeks else { return [] }
            let changes = (byCourse[original] ?? []).filter { $0.week == nil || $0.week == week }
            var course = original
            var note: String?
            var visible = true
            var copies: [Entry] = []
            for change in changes {
                switch change.action {
                case .hide: visible = false
                case .move: if let replacement = change.replacement { course = replacement }
                case .note: note = change.note
                case .copy:
                    if active, let replacement = change.replacement {
                        copies.append(Entry(course: replacement, original: original, note: change.note, copyID: change.id))
                    }
                }
            }
            if !active { return [Entry(course: original, original: original, note: nil)] }
            if visible { copies.insert(Entry(course: course, original: original, note: note), at: 0) }
            return copies
        }
    }
}

struct OfflineSchedule: Codable {
    let term: String
    let courses: [Course]
    var changes: [CourseChange]?
    var teachingWeeks: [TeachingWeek]? = nil
}

enum AcademicScheduleQueries {
    typealias Read = (String, Bool, [URLQueryItem]) async throws -> Data

    static func campusIDs(_ data: Data) throws -> [String] {
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let code = root["code"], String(describing: code) == "0" else { throw URLError(.cannotParseResponse) }
        let payload = root["datas"]
        let container = payload as? [String: Any]
        let rows = [payload, container?["rows"], container?["datas"]]
            .compactMap { $0 as? [[String: Any]] }.first { !$0.isEmpty } ?? []
        var seen = Set<String>()
        return rows.compactMap { row in
            for key in ["XQDM", "xqdm", "id", "code", "dqdm"] {
                guard let value = row[key], !(value is NSNull) else { continue }
                let id = String(describing: value).trimmingCharacters(in: .whitespacesAndNewlines)
                if !id.isEmpty { return seen.insert(id).inserted ? id : nil }
            }
            return nil
        }
    }

    static func parse(_ data: Data) throws -> [Course] {
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let code = root["code"], String(describing: code) == "0",
              let datas = root["datas"] as? [String: Any],
              let detail = datas["getMyScheduleDetail"] as? [String: Any],
              let rows = detail["arrangedList"] as? [[String: Any]] else { throw URLError(.cannotParseResponse) }
        let courses = try JSONDecoder().decode([Course].self, from: JSONSerialization.data(withJSONObject: rows))
        guard courses.allSatisfy({ (1...7).contains($0.dayOfWeek) && (1...17).contains($0.beginSection)
            && $0.endSection >= $0.beginSection && $0.endSection <= 17 }) else { throw URLError(.cannotParseResponse) }
        return courses
    }

    static func fetch(term: String, read: Read) async throws -> [Course] {
        func readCourses(campus: String?) async throws -> [Course] {
            var fields = [URLQueryItem(name: "XNXQDM", value: term)]
            if let campus { fields.append(URLQueryItem(name: "XQDM", value: campus)) }
            let data = try await read("jwapp/sys/kbapp/api/wdkbcx/getMyScheduleDetail.do", true, fields)
            return try parse(data)
        }

        func unique(_ courses: [Course]) -> [Course] {
            var seen = Set<Course>()
            return courses.filter { seen.insert($0).inserted }
        }

        let ids: [String]
        do {
            let data = try await read("jwapp/sys/homeapp/api/home/student/getMyScheduledCampus.do", false,
                                      [.init(name: "termCode", value: term)])
            ids = try campusIDs(data)
        } catch {
            try Task.checkCancellation()
            return unique(try await readCourses(campus: nil))
        }
        guard !ids.isEmpty else { return unique(try await readCourses(campus: nil)) }
        var gathered: [Course] = []
        do {
            for id in ids { gathered += try await readCourses(campus: id) }
        } catch {
            try Task.checkCancellation()
            let fallback = try await readCourses(campus: nil)
            guard !fallback.isEmpty else { throw error }
            return unique(gathered + fallback)
        }
        if gathered.isEmpty { return unique(try await readCourses(campus: nil)) }
        return unique(gathered)
    }
}

struct TeachingWeek: Codable, Equatable {
    let number: Int
    let monday: Date

    static var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Asia/Shanghai")!
        calendar.firstWeekday = 2
        return calendar
    }

    static func monday(containing date: Date) -> Date {
        let calendar = calendar
        let weekdayOffset = (calendar.component(.weekday, from: date) + 5) % 7
        return calendar.date(byAdding: .day, value: -weekdayOffset, to: calendar.startOfDay(for: date)) ?? date
    }

    static func week(on date: Date, since first: Date) -> Int? {
        let start = monday(containing: first)
        let target = monday(containing: date)
        guard let days = calendar.dateComponents([.day], from: start, to: target).day, days >= 0 else { return nil }
        return days / 7 + 1
    }

    static func decode(_ data: Data) throws -> [Self] {
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let payload = root["datas"] as? [String: Any],
              let rows = payload["getTermWeeks"] as? [[String: Any]] else { throw URLError(.cannotParseResponse) }
        let calendar = calendar
        return rows.compactMap { row in
            guard let serial = row["serialNumber"], let number = Int(String(describing: serial)),
                  (1...60).contains(number), let start = row["startDate"] as? String else { return nil }
            let parts = start.prefix(10).split(separator: "-").compactMap { Int($0) }
            guard parts.count == 3,
                  let date = calendar.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2])),
                  calendar.component(.month, from: date) == parts[1], calendar.component(.day, from: date) == parts[2]
            else { return nil }
            return Self(number: number, monday: Self.monday(containing: date))
        }.sorted { $0.number < $1.number }
    }
}
