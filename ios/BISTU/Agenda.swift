import SwiftUI
import UserNotifications
import ActivityKit

enum EventRepeat: String, Codable, CaseIterable {
    case once = "不重复", daily = "每天", weekly = "每周", weekdays = "工作日"
}

struct CampusEvent: Identifiable, Codable, Equatable {
    var id = UUID()
    var title = ""
    var start = Date()
    var note = ""
    var repetition: EventRepeat?
    var end: Date?
    var label: String?

    func occurrence(on day: Date, calendar: Calendar = .current) -> Date? {
        if calendar.isDate(start, inSameDayAs: day) { return start }
        guard calendar.startOfDay(for: day) > calendar.startOfDay(for: start) else { return nil }
        let weekday = calendar.component(.weekday, from: day)
        switch repetition ?? .once {
        case .once: return nil
        case .weekdays where !(2...6).contains(weekday): return nil
        case .weekly where weekday != calendar.component(.weekday, from: start): return nil
        default: break
        }
        return calendar.date(bySettingHour: calendar.component(.hour, from: start),
                             minute: calendar.component(.minute, from: start), second: 0, of: day)
    }
}

final class Agenda: ObservableObject {
    @Published private(set) var events: [CampusEvent] = []
    private let url = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("events.json")
    private(set) var loadError: Error?

    init() {
        guard FileManager.default.fileExists(atPath: url.path) else { return }
        do { events = try JSONDecoder().decode([CampusEvent].self, from: Data(contentsOf: url)) }
        catch { loadError = error }
    }
    func update(_ event: CampusEvent, deleting: Bool) throws {
        if let loadError { throw loadError }
        var next = events.filter { $0.id != event.id }
        if !deleting { next.append(event) }
        next.sort { $0.start < $1.start }
        try JSONEncoder().encode(next).write(to: url, options: .atomic)
        events = next
    }
}

struct EventRow: View {
    let event: CampusEvent
    var occurrence: Date? = nil
    var body: some View {
        VStack(alignment: .leading) {
            if let label = event.label, !label.isEmpty { Text(label).font(.caption).foregroundStyle(.secondary) }
            Text(event.title).font(.headline)
            let start = occurrence ?? event.start
            let end = event.end.map { start.addingTimeInterval($0.timeIntervalSince(event.start)) }
            Text(start.formatted(date: .abbreviated, time: .shortened) +
                 (end.map {
                     " – " + $0.formatted(date: Calendar.current.isDate(start, inSameDayAs: $0) ? .omitted : .abbreviated,
                                          time: .shortened)
                 } ?? ""))
                .font(.caption).foregroundStyle(.secondary)
        }
    }
}

struct AgendaList: View {
    @ObservedObject var agenda: Agenda
    @Binding var editor: CampusEvent?
    var body: some View {
        List {
            if let error = agenda.loadError { Text(error.localizedDescription) }
            else if agenda.events.isEmpty { Text("暂无日程") }
            ForEach(agenda.events) { event in
                Button { editor = event } label: { EventRow(event: event) }
            }
        }.navigationTitle("全部日程").toolbar { Button("添加") { editor = CampusEvent() } }
    }
}

struct EventEditor: View {
    @Environment(\.dismiss) private var dismiss
    @State var event: CampusEvent
    @ObservedObject var agenda: Agenda
    let notify: (String) -> Void
    @State private var failure = ""
    var body: some View {
        NavigationStack {
            Form {
                TextField("日程名称", text: $event.title)
                DatePicker("开始时间", selection: $event.start)
                Toggle("设置结束时间", isOn: Binding(get: { event.end != nil }, set: {
                    event.end = $0 ? event.start.addingTimeInterval(3600) : nil
                }))
                if event.end != nil {
                    DatePicker("结束时间", selection: Binding(get: { event.end ?? event.start }, set: { event.end = $0 }), in: event.start...)
                }
                Picker("重复", selection: Binding(get: { event.repetition ?? .once }, set: { event.repetition = $0 })) {
                    ForEach(EventRepeat.allCases, id: \.self) { Text($0.rawValue).tag($0) }
                }
                TextField("标签", text: Binding(get: { event.label ?? "" }, set: { event.label = $0 }))
                TextField("备注", text: $event.note, axis: .vertical)
                if agenda.events.contains(where: { $0.id == event.id }) {
                    Button("删除日程", role: .destructive) { finish(deleting: true) }
                }
                if !failure.isEmpty { Text(failure).foregroundStyle(.red) }
            }.navigationTitle("日程").toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") { finish(deleting: false) }.disabled(event.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
    }
    private func finish(deleting: Bool) {
        do {
            if !deleting, let end = event.end, end < event.start { failure = "结束时间早于开始时间"; return }
            try agenda.update(event, deleting: deleting)
            dismiss()
            notify(deleting ? "已删除日程" : "已保存日程")
        } catch { failure = error.localizedDescription }
    }
}

struct CourseOccurrence {
    let id: String
    let course: Course
    let start: Date
    let end: Date?

    static func upcoming(_ courses: [Course], changes: [CourseChange], firstMonday: Date, now: Date, teachingWeeks: [TeachingWeek] = []) -> [Self] {
        let calendar = ReminderCandidate.campusCalendar
        let firstDay = calendar.startOfDay(for: firstMonday)
        guard calendar.component(.weekday, from: firstDay) == 2 else { return [] }
        var candidates: [Self] = []
        for searchOffset in 0...30 {
            guard let day = calendar.date(byAdding: .day, value: searchOffset, to: calendar.startOfDay(for: now)),
                  let offset = calendar.dateComponents([.day], from: firstDay, to: day).day,
                  offset >= 0 else { continue }
            let monday = TeachingWeek.monday(containing: day)
            let week = teachingWeeks.first { $0.monday == monday }?.number ?? offset / 7 + 1
            let weekday = offset % 7 + 1
            let entries = CourseEdits.entries(courses, changes: changes, week: week, includeOtherWeeks: false)
            for (index, entry) in entries.enumerated() where entry.course.dayOfWeek == weekday {
                let course = entry.course
                guard let start = time(course.beginTime, on: day, calendar: calendar) else { continue }
                let end = time(course.endTime, on: day, calendar: calendar).flatMap { $0 > start ? $0 : nil }
                candidates.append(Self(id: "course.\(offset).\(index)", course: course, start: start, end: end))
            }
        }
        return candidates.sorted { ($0.start, $0.id) < ($1.start, $1.id) }
    }

    private static func time(_ value: String, on day: Date, calendar: Calendar) -> Date? {
        let parts = value.split(separator: ":")
        guard parts.count >= 2, let hour = Int(parts[0]), let minute = Int(parts[1]),
              (0..<24).contains(hour), (0..<60).contains(minute) else { return nil }
        return calendar.date(bySettingHour: hour, minute: minute, second: 0, of: day)
    }
}

struct ReminderCandidate {
    let id: String
    let title: String
    let body: String
    let start: Date
    var leadOverride: Int?

    func fireDate(defaultLead: Int) -> Date {
        start.addingTimeInterval(-TimeInterval((leadOverride ?? defaultLead) * 60))
    }

    static var campusCalendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Asia/Shanghai")!
        return calendar
    }
}

@MainActor
final class AgendaNotifications {
    static let shared = AgendaNotifications()
    private let prefix = "bistu.agenda."
    private var latest: (events: [CampusEvent], courses: [ReminderCandidate], lead: Int)?
    private var updating = false

    func update(events: [CampusEvent], courses: [ReminderCandidate], lead: Int) {
        latest = (events, courses, lead)
        guard !updating else { return }
        updating = true
        Task {
            while let next = latest {
                latest = nil
                await reconcile(events: next.events, courses: next.courses, lead: next.lead)
            }
            updating = false
        }
    }

    private func reconcile(events: [CampusEvent], courses: [ReminderCandidate], lead: Int) async {
        let center = UNUserNotificationCenter.current()
        let pending = await center.pendingNotificationRequests()
        let old = pending.filter { $0.identifier.hasPrefix(prefix) }
        let settings = await center.notificationSettings()
        guard latest == nil else { return }
        let permitted = [.authorized, .provisional, .ephemeral].contains(settings.authorizationStatus)
        guard permitted else {
            center.removePendingNotificationRequests(withIdentifiers: old.map(\.identifier))
            return
        }
        let available = max(0, 60 - (pending.count - old.count))
        let now = Date()
        let calendar = Calendar.current
        let dates = (0..<30).compactMap { calendar.date(byAdding: .day, value: $0, to: now) }
        let eventCandidates = dates.flatMap { day in
            events.compactMap { event -> ReminderCandidate? in
                guard let start = event.occurrence(on: day, calendar: calendar) else { return nil }
                return ReminderCandidate(id: event.id.uuidString, title: "日程提醒", body: event.title, start: start)
            }
        }
        let upcoming = (eventCandidates + courses).map { ($0, $0.fireDate(defaultLead: lead)) }
            .filter { $0.1 > now }.sorted { ($0.1, $0.0.id) < ($1.1, $1.0.id) }.prefix(available)
        let requests = upcoming.map { candidate, fire in
            let content = UNMutableNotificationContent()
            content.title = candidate.title
            content.body = candidate.body
            content.sound = .default
            var components = calendar.dateComponents([.year, .month, .day, .hour, .minute, .second], from: fire)
            components.timeZone = calendar.timeZone
            let trigger = UNCalendarNotificationTrigger(dateMatching: components, repeats: false)
            return UNNotificationRequest(identifier: prefix + candidate.id + "." + String(fire.timeIntervalSince1970),
                                         content: content, trigger: trigger)
        }
        let identifiers = Set(requests.map(\.identifier))
        center.removePendingNotificationRequests(withIdentifiers: old.map(\.identifier).filter { !identifiers.contains($0) })
        for request in requests {
            guard latest == nil else { return }
            do { try await center.add(request) }
            catch { NSLog("Unable to schedule a local agenda notification: %@", (error as NSError).domain) }
        }
    }
}

struct NotificationSettings: View {
    let term: String?
    let schoolMonday: Date?
    @AppStorage("schedule.courseReminders") private var coursesEnabled = false
    @AppStorage("schedule.startReminders") private var startsEnabled = false
    @AppStorage("schedule.liveCountdown") private var liveCountdown = false
    @AppStorage("learning.workReminders") private var workReminders = false
    @AppStorage("schedule.reminderTerm") private var configuredTerm = ""
    @AppStorage("schedule.reminderMonday") private var monday = 0.0
    @AppStorage("agenda.leadMinutes") private var lead = 0
    @State private var selectedMonday = Date()
    private var manualMonday: Date? {
        guard term != nil, configuredTerm == term, monday != 0 else { return nil }
        return Date(timeIntervalSince1970: monday)
    }
    private var hasMonday: Bool { manualMonday != nil || schoolMonday != nil }
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var scenePhase
    @AppStorage("agenda.reminders") private var enabled = false
    @State private var status: UNAuthorizationStatus = .notDetermined
    @State private var requesting = false
    @State private var failure = ""

    var body: some View {
        Form {
            Section {
                Toggle("自定义日程提醒", isOn: Binding(get: { enabled }, set: { setEnabled($0, kind: .events) }))
                    .disabled(requesting)
                Toggle("教务课表提醒", isOn: Binding(get: { coursesEnabled && hasMonday }, set: { setEnabled($0, kind: .courses) }))
                    .disabled(requesting || !hasMonday)
                Toggle("课程开始时通知", isOn: Binding(get: { startsEnabled && hasMonday }, set: { setEnabled($0, kind: .starts) }))
                    .disabled(requesting || !hasMonday)
                Toggle("学习通作业截止前 6 小时提醒", isOn: Binding(get: { workReminders }, set: { setEnabled($0, kind: .works) }))
                    .disabled(requesting)
                Picker("课程与日程提前量", selection: $lead) {
                    Text("开始时").tag(0)
                    ForEach([5, 10, 15, 30, 60], id: \.self) { Text("提前 \($0) 分钟").tag($0) }
                }
                if status == .denied {
                    Button("打开系统通知设置") {
                        if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                    }
                }
                if !failure.isEmpty { Text(failure).foregroundStyle(.secondary) }
            } footer: {
                Text("提醒在本机安排。每次打开 App 时更新未来 30 天内最早的日程，最多安排 60 条。")
            }
            if #available(iOS 16.2, *) {
                Section {
                    Toggle("课程倒计时实时活动", isOn: $liveCountdown).disabled(!hasMonday)
                    Button("预览 3 分钟倒计时") {
                        do { try CourseActivityManager.shared.preview(); failure = "" }
                        catch { failure = error.localizedDescription }
                    }
                } header: {
                    Text("锁屏和灵动岛")
                } footer: {
                    Text("打开 App 后安排当前或下一节课。iOS 26 及以上可预约下一节课自动开始。")
                }
            }
            Section("教学周日期") {
                if let term {
                    DatePicker("第 1 周周一（北京时间）", selection: $selectedMonday, displayedComponents: .date)
                        .environment(\.timeZone, ReminderCandidate.campusCalendar.timeZone)
                    Button("保存教学周日期") {
                        let calendar = ReminderCandidate.campusCalendar
                        let day = calendar.startOfDay(for: selectedMonday)
                        guard calendar.component(.weekday, from: day) == 2 else {
                            failure = "请选择周一"
                            return
                        }
                        if !hasMonday { coursesEnabled = false; startsEnabled = false; liveCountdown = false }
                        monday = day.timeIntervalSince1970
                        configuredTerm = term
                        failure = ""
                    }
                    if manualMonday != nil, let schoolMonday {
                        Button("恢复教务校历日期") {
                            monday = 0
                            configuredTerm = ""
                            selectedMonday = schoolMonday
                        }
                    }
                    if !hasMonday { Text("保存本学期第 1 周的日期后即可开启课表提醒").foregroundStyle(.secondary) }
                } else {
                    Text("读取教务课表后可设置课前提醒，示例课程不会发送通知。")
                }
            }
        }.navigationTitle("日程提醒")
            .onAppear { selectedMonday = manualMonday ?? schoolMonday ?? Date() }
            .task(id: scenePhase) {
                if scenePhase == .active { status = await UNUserNotificationCenter.current().notificationSettings().authorizationStatus }
            }
    }

    private enum ReminderKind { case events, courses, starts, works }

    private func setEnabled(_ value: Bool, kind: ReminderKind) {
        func assign(_ allowed: Bool) {
            switch kind {
            case .events: enabled = allowed
            case .courses: coursesEnabled = allowed
            case .starts: startsEnabled = allowed
            case .works: workReminders = allowed
            }
        }
        guard value else { assign(false); return }
        requesting = true
        failure = ""
        Task {
            defer { requesting = false }
            let center = UNUserNotificationCenter.current()
            do {
                let granted = try await center.requestAuthorization(options: [.alert, .sound])
                assign(granted)
                status = await center.notificationSettings().authorizationStatus
                if !granted { failure = "请在系统设置中允许通知" }
            } catch { failure = "无法取得通知权限" }
        }
    }
}

@available(iOS 16.2, *)
@MainActor
final class CourseActivityManager {
    static let shared = CourseActivityManager()
    private var revision = UUID()

    func sync(_ schedule: [CourseOccurrence], enabled: Bool) async {
        guard !Task.isCancelled else { return }
        let token = UUID()
        revision = token
        let now = Date()
        let candidate = enabled && ActivityAuthorizationInfo().areActivitiesEnabled ? schedule.first {
            guard let end = $0.end, end > now else { return false }
            if $0.start <= now { return true }
            if #available(iOS 26.0, *) { return $0.start.timeIntervalSince(now) < 7 * 86400 }
            return false
        } : nil
        var exists = false
        for activity in Activity<CourseActivityAttributes>.activities {
            let attributes = activity.attributes
            if attributes.course == "课程倒计时预览", activity.content.state.endsAt > now { continue }
            if let candidate, activity.activityState != .dismissed, activity.activityState != .ended,
               attributes.course == candidate.course.courseName, attributes.startsAt == candidate.start,
               attributes.room == candidate.course.placeName, activity.content.state.endsAt == candidate.end {
                exists = true
            } else {
                await activity.end(nil, dismissalPolicy: .immediate)
                if revision != token || Task.isCancelled { return }
            }
        }
        guard !exists, let candidate, let end = candidate.end,
              UIApplication.shared.applicationState == .active else { return }
        let attributes = CourseActivityAttributes(course: candidate.course.courseName,
                                                  room: candidate.course.placeName, startsAt: candidate.start)
        do { try start(attributes, end: end, schedule: candidate.start > Date()) }
        catch { NSLog("Unable to start course Live Activity: %@", (error as NSError).domain) }
    }

    func preview() throws {
        guard ActivityAuthorizationInfo().areActivitiesEnabled else {
            throw ActivityPreviewError.disabled
        }
        let now = Date()
        if Activity<CourseActivityAttributes>.activities.contains(where: {
            $0.attributes.course == "课程倒计时预览" && $0.content.state.endsAt > now
        }) { return }
        try start(.init(course: "课程倒计时预览", room: nil, startsAt: now),
                  end: now.addingTimeInterval(180), schedule: false)
    }

    private func start(_ attributes: CourseActivityAttributes, end: Date, schedule: Bool) throws {
        let content = ActivityContent(state: CourseActivityAttributes.ContentState(endsAt: end), staleDate: end)
        if #available(iOS 26.0, *), schedule {
            _ = try Activity.request(attributes: attributes, content: content, pushType: nil, style: .standard,
                                     alertConfiguration: AlertConfiguration(title: "课程开始", body: "\(attributes.course)", sound: .default),
                                     start: attributes.startsAt)
        } else {
            _ = try Activity.request(attributes: attributes, content: content, pushType: nil)
        }
    }
}

private enum ActivityPreviewError: LocalizedError {
    case disabled
    var errorDescription: String? { "请在系统设置中允许 All the BISTU 的实时活动" }
}
