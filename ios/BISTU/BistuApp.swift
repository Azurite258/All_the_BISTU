import SwiftUI
import PhotosUI
import ImageIO
import UniformTypeIdentifiers
import BackgroundTasks

@main
struct BistuApp: App {
    @StateObject private var learning = NoticeSession()
    var body: some Scene {
        WindowGroup { CampusHome(learning: learning) }
            .backgroundTask(.appRefresh(LearningBackground.identifier)) {
                await learning.refreshInBackground()
            }
    }
}

private struct TodayTimeline: View {
    let schedule: Result<[Course], Error>
    let source: String
    let week: Int?
    @ObservedObject var agenda: Agenda
    @Binding var editor: CampusEvent?

    private enum Entry: Identifiable {
        case course(Int, Course)
        case event(CampusEvent, Date)

        var id: String {
            switch self {
            case .course(let index, _): return "course-\(index)"
            case .event(let event, _): return "event-\(event.id)"
            }
        }

        func minute(in calendar: Calendar) -> Int {
            switch self {
            case .course(_, let course):
                let parts = course.beginTime.split(separator: ":")
                guard parts.count >= 2, let hour = Int(parts[0]), let minute = Int(parts[1]),
                      (0..<24).contains(hour), (0..<60).contains(minute) else { return 24 * 60 }
                return hour * 60 + minute
            case .event(_, let date):
                return calendar.component(.hour, from: date) * 60 + calendar.component(.minute, from: date)
            }
        }
    }

    var body: some View {
        TimelineView(.everyMinute) { context in
            let calendar = Calendar.current
            let weekday = (TeachingWeek.calendar.component(.weekday, from: context.date) + 5) % 7 + 1
            let courses = (try? schedule.get()) ?? []
            let classes = courses.enumerated().compactMap { index, course -> Entry? in
                guard let week, course.dayOfWeek == weekday, course.occurs(in: week) else { return nil }
                return .course(index, course)
            }
            let events = agenda.events.compactMap { event in
                event.occurrence(on: context.date, calendar: calendar).map { Entry.event(event, $0) }
            }
            let entries = (classes + events).sorted { ($0.minute(in: calendar), $0.id) < ($1.minute(in: calendar), $1.id) }

            VStack(alignment: .leading, spacing: 12) {
                Text(week.map { "\(source) · 第 \($0) 周" } ?? "\(source) · 教学周日期不可用").font(.subheadline.bold())
                if case .failure(let error) = schedule {
                    Text("课表读取失败：\(error.localizedDescription)").foregroundStyle(.secondary)
                }
                if let error = agenda.loadError {
                    Text("自定义日程读取失败：\(error.localizedDescription)").foregroundStyle(.secondary)
                }
                if entries.isEmpty, case .success = schedule, agenda.loadError == nil {
                    Text("今天没有课程和自定义日程").foregroundStyle(.secondary)
                }
                ForEach(entries) { entry in
                    switch entry {
                    case .course(_, let course):
                        VStack(alignment: .leading) {
                            Label(course.courseName, systemImage: "book").font(.headline)
                            Text([course.beginTime + "–" + course.endTime, course.placeName]
                                .compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · "))
                                .font(.caption).foregroundStyle(.secondary)
                        }.panel()
                    case .event(let event, let date):
                        Button { editor = event } label: {
                            EventRow(event: event, occurrence: date)
                        }.panel()
                    }
                }
            }
        }
    }
}

struct CampusHome: View {
    @Environment(\.scenePhase) private var scenePhase
    @AppStorage("agenda.reminders") private var reminders = false
    @AppStorage("agenda.leadMinutes") private var lead = 0
    @AppStorage("schedule.courseReminders") private var courseReminders = false
    @AppStorage("schedule.startReminders") private var startReminders = false
    @AppStorage("schedule.liveCountdown") private var liveCountdown = false
    @AppStorage("learning.workReminders") private var workReminders = false
    @AppStorage("learning.backgroundRefresh") private var backgroundRefresh = false
    @State private var countdownTask: Task<Void, Never>?
    @AppStorage("schedule.reminderTerm") private var reminderTerm = ""
    @AppStorage("schedule.reminderMonday") private var reminderMonday = 0.0
    @State private var tab = 0
    @State private var week = 1
    @State private var focusDay: Int? = (TeachingWeek.calendar.component(.weekday, from: Date()) + 5) % 7 + 1
    @State private var editor: CampusEvent?
    @State private var toast = ""
    @StateObject private var academic = AcademicSession()
    @ObservedObject var learning: NoticeSession
    @StateObject private var portal = PortalSession()
    @StateObject private var agenda = Agenda()
    @AppStorage("appearance") private var appearance = 0
    @AppStorage("appearance.accent") private var accent = 0
    @AppStorage("appearance.glass") private var glass = true
    @AppStorage("appearance.wallpaper") private var wallpaper = Data()
    @AppStorage("appearance.wallpaperScrim") private var wallpaperScrim = 0.55
    @AppStorage("appearance.fontLevel") private var fontLevel = 0
    private var courseNames: [String] { Array(Set(((try? schedule.get()) ?? []).map(\.courseName))) }
    @AppStorage("schedule.sampleChanges") private var sampleChanges = Data()
    private var changes: [CourseChange] {
        academic.courses == nil ? ((try? JSONDecoder().decode([CourseChange].self, from: sampleChanges)) ?? []) : academic.changes
    }
    private func saveChanges(_ next: [CourseChange]) throws {
        if academic.courses == nil { sampleChanges = try JSONEncoder().encode(next) }
        else { try academic.saveChanges(next) }
    }
    @State private var academicLogin = false
    private var firstMonday: Date? {
        if academic.courses == nil { return TeachingWeek.monday(containing: Date()) }
        if academic.term == reminderTerm, reminderMonday != 0 { return Date(timeIntervalSince1970: reminderMonday) }
        return academic.teachingWeeks.first { $0.number == 1 }?.monday
    }

    private var todayWeek: Int? {
        let monday = TeachingWeek.monday(containing: Date())
        if academic.courses != nil, !(academic.term == reminderTerm && reminderMonday != 0),
           let explicit = academic.teachingWeeks.first(where: { $0.monday == monday }) { return explicit.number }
        return firstMonday.flatMap { TeachingWeek.week(on: Date(), since: $0) }
    }

    private var displayedMonday: Date? {
        if academic.courses != nil, !(academic.term == reminderTerm && reminderMonday != 0),
           let week = academic.teachingWeeks.first(where: { $0.number == week }) { return week.monday }
        return firstMonday.flatMap { TeachingWeek.calendar.date(byAdding: .day, value: (week - 1) * 7, to: $0) }
    }

    private func showToday() {
        week = todayWeek ?? 1
        focusDay = (TeachingWeek.calendar.component(.weekday, from: Date()) + 5) % 7 + 1
    }

    private var effectiveSchedule: Result<[Course], Error> {
        schedule.map { courses in
            guard let todayWeek else { return [] }
            return CourseEdits.entries(courses, changes: changes, week: todayWeek, includeOtherWeeks: false).map(\.course)
        }
    }
    private var source: String { academic.courses == nil ? "示例课表" : "教务课表" }
    private var schedule: Result<[Course], Error> { academic.courses.map { .success($0) } ?? Self.sample }
    private static let sample = Result {
        guard let url = Bundle.main.url(forResource: "Courses", withExtension: "json") else { throw CocoaError(.fileNoSuchFile) }
        return try JSONDecoder().decode([Course].self, from: Data(contentsOf: url))
    }
    var body: some View {
        tabNavigation
        .onChange(of: agenda.events) { _ in synchronizeReminders() }
        .onChange(of: reminders) { _ in synchronizeReminders() }
        .onChange(of: lead) { _ in synchronizeReminders() }
        .onChange(of: courseReminders) { _ in synchronizeReminders() }
        .onChange(of: startReminders) { _ in synchronizeReminders() }
        .onChange(of: liveCountdown) { _ in synchronizeReminders() }
        .onChange(of: workReminders) { _ in synchronizeReminders() }
        .onChange(of: learning.assignments) { _ in synchronizeReminders() }
        .onChange(of: learning.signedIn) { _ in synchronizeReminders() }
        .onChange(of: backgroundRefresh) { enabled in
            if enabled, scenePhase != .background {
                LearningBackground.schedule()
            } else if !enabled {
                LearningBackground.cancel()
            }
        }
        .onChange(of: reminderMonday) { _ in synchronizeReminders() }
        .onChange(of: reminderTerm) { _ in synchronizeReminders() }
        .onChange(of: academic.courses) { _ in synchronizeReminders() }
        .onChange(of: academic.teachingWeeks) { _ in synchronizeReminders() }
        .onChange(of: academic.changes.map(\.id)) { _ in synchronizeReminders() }
        .onChange(of: scenePhase) { phase in
            if phase == .active { showToday(); synchronizeReminders() }
            if phase == .background && backgroundRefresh && learning.signedIn { LearningBackground.schedule() }
        }
        .task { showToday(); await learning.restore(); synchronizeReminders() }
        .onChange(of: todayWeek) { _ in showToday() }
        .tint(CampusAccent.color(accent))
        .preferredColorScheme(appearance == 0 ? nil : appearance == 1 ? .light : .dark)
        .sheet(isPresented: $academicLogin) {
            NavigationStack {
                AcademicLogin(store: academic.store).navigationTitle("登录教务").navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) { Button("取消") { academicLogin = false; academic.disconnect() } }
                        ToolbarItem(placement: .confirmationAction) { Button("读取课表") { academicLogin = false; academic.refreshCourses() } }
                    }
            }
        }
        .sheet(item: $editor) { event in EventEditor(event: event, agenda: agenda) { toast = $0 } }
        .overlay(alignment: .bottom) { if !toast.isEmpty { Text(toast).padding(10).background(.regularMaterial, in: Capsule()).padding(.bottom, 77) } }
        .task(id: toast) { if !toast.isEmpty { try? await Task.sleep(nanoseconds: 1_700_000_000); if !Task.isCancelled { toast = "" } } }
    }
    private var tabNavigation: some View {
        let tabs = TabView(selection: $tab) {
            tabRoot("课表", allowsNewEvent: true) {
                    if academic.busy { ProgressView("正在读取教务数据") }
                    if !academic.status.isEmpty { Text(academic.status).font(.caption) }
                    switch schedule {
                    case .success(let courses): WeekGrid(courses: courses, week: $week, focusDay: $focusDay, monday: displayedMonday, today: showToday, changes: changes, saveChanges: saveChanges) { toast = $0 }
                    case .failure(let error): Text(error.localizedDescription); Spacer()
                    }
            }.tabItem { Label("课表", systemImage: "calendar") }.tag(0)
            tabRoot("学习", allowsNewEvent: true) {
                    ScrollView {
                        VStack(alignment: .leading, spacing: 16) {
                            VStack(alignment: .leading, spacing: 8) {
                                Text("学期概览").font(.headline)
                                if let courses = academic.courses, let term = academic.term {
                                    LabeledContent("教务学期", value: term)
                                    LabeledContent("已排课程", value: "\(Set(courses.map(\.courseName)).count) 门")
                                }
                                if let count = learning.pendingWorkCount { LabeledContent("学习通待交作业", value: "\(count) 项") }
                                if learning.hasSnapshot {
                                    LabeledContent("学习通未读通知", value: "\(learning.items.filter(\.unread).count) 条")
                                }
                                if academic.courses == nil && !learning.hasSnapshot {
                                    Text("同步教务或学习通后查看本学期数据").font(.caption).foregroundStyle(.secondary)
                                }
                            }.panel()
                            Text("今日日程").font(.headline)
                            TodayTimeline(schedule: effectiveSchedule, source: source, week: todayWeek, agenda: agenda, editor: $editor)
                            NavigationLink { AgendaList(agenda: agenda, editor: $editor) } label: { Label("全部日程", systemImage: "calendar.badge.clock"); Spacer(); Image(systemName: "chevron.right") }.panel()
                            NavigationLink { AcademicExamScreen(session: academic) } label: {
                                HStack { Label("教务考试安排", systemImage: "calendar.badge.clock"); Spacer(); Image(systemName: "chevron.right") }
                            }.panel()
                            NavigationLink { AcademicCreditsScreen(session: academic) } label: {
                                HStack { Label("学业完成查询", systemImage: "chart.bar"); Spacer(); Image(systemName: "chevron.right") }
                            }.panel()
                            LearningCard(session: learning)
                            NavigationLink { LibraryScreen(courseNames: courseNames) } label: { Label("电子课本", systemImage: "books.vertical.fill"); Spacer(); Image(systemName: "chevron.right") }.panel()
                        }.frame(maxWidth: .infinity, alignment: .leading)
                    }
            }.tabItem { Label("学习", systemImage: "book.fill") }.tag(1)
            tabRoot("生活") {
                LifeScreen(session: portal, academic: academic, currentWeek: todayWeek)
            }.tabItem { Label("生活", systemImage: "house.fill") }.tag(2)
            tabRoot("我的") {
                    ProfileScreen(academic: academic, portal: portal, learning: learning, agenda: agenda,
                                  editor: $editor, appearance: $appearance, accent: $accent, glass: $glass,
                                  courseNames: courseNames,
                                  openAcademicLogin: { if academic.disconnect() { academicLogin = true } },
                                  openLearning: { tab = 1 })
            }.tabItem { Label("我的", systemImage: "person.crop.circle.fill") }.tag(3)
        }
        return nativeTabBehavior(tabs)
    }

    @ViewBuilder
    private func nativeTabBehavior<Content: View>(_ content: Content) -> some View {
        if #available(iOS 26.0, *) {
            content.tabBarMinimizeBehavior(.onScrollDown)
        } else {
            content
        }
    }

    private func tabRoot<Content: View>(_ title: String, allowsNewEvent: Bool = false, @ViewBuilder content: () -> Content) -> some View {
        NavigationStack {
            VStack(spacing: 12) {
                HStack {
                    VStack(alignment: .leading) {
                        Text(title).font(.largeTitle.bold())
                        if title == "课表" {
                            Menu {
                                Button("读取我的课表", action: academic.refreshCourses)
                                Button("登录或切换教务账号") { if academic.disconnect() { academicLogin = true } }
                                if academic.courses != nil { Button("退出教务") { academic.disconnect() } }
                            } label: { Label(source, systemImage: "chevron.down").font(.subheadline) }
                            .disabled(academic.busy)
                        }
                    }
                    Spacer()
                    if allowsNewEvent {
                        Button { editor = CampusEvent() } label: {
                            Image(systemName: "plus").padding(12).campusGlass(glass, shape: Circle(), interactive: true)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("添加日程")
                    }
                }
                content()
            }
            .padding(.horizontal, 14)
            .background(CampusBackground(wallpaper: wallpaper, scrim: wallpaperScrim))
            .dynamicTypeSize((fontLevel == 2 ? DynamicTypeSize.xxLarge : fontLevel == 1 ? .xLarge : .xSmall)...DynamicTypeSize.accessibility5)
        }
    }

    private func synchronizeReminders() {
        let occurrences: [CourseOccurrence]
        if (courseReminders || startReminders || liveCountdown), let firstMonday, let schedule = academic.courses {
            let hasManualDate = academic.term == reminderTerm && reminderMonday != 0
            occurrences = CourseOccurrence.upcoming(schedule, changes: academic.changes,
                                                     firstMonday: firstMonday, now: .now,
                                                     teachingWeeks: hasManualDate ? [] : academic.teachingWeeks)
        } else { occurrences = [] }
        var timed = occurrences.flatMap { occurrence -> [ReminderCandidate] in
            let course = occurrence.course
            let info = [course.courseName, course.placeName].compactMap { $0 }.joined(separator: " · ")
            var items: [ReminderCandidate] = []
            if courseReminders && (lead > 0 || !startReminders) {
                items.append(.init(id: occurrence.id + ".lead", title: "课前提醒", body: info, start: occurrence.start))
            }
            if startReminders {
                items.append(.init(id: occurrence.id + ".start", title: "课程开始", body: info, start: occurrence.start, leadOverride: 0))
            }
            return items
        }
        if workReminders && learning.signedIn {
            timed += learning.assignments.values.flatMap { $0 }.compactMap { item in
                guard item.isPending, let due = item.due else { return nil }
                return .init(id: "work." + item.id, title: "学习通作业预计 6 小时后截止", body: item.title,
                             start: due, leadOverride: 360)
            }
        }
        if !workReminders || learning.hasRestored {
            AgendaNotifications.shared.update(events: reminders ? agenda.events : [], courses: timed, lead: lead)
        }
        if #available(iOS 16.2, *) {
            countdownTask?.cancel()
            countdownTask = Task {
                await CourseActivityManager.shared.sync(occurrences, enabled: liveCountdown)
            }
        }
    }

}

struct CampusBackground: View {
    let wallpaper: Data
    let scrim: Double

    var body: some View {
        Group {
            if let image = UIImage(data: wallpaper) {
                GeometryReader { proxy in
                    Image(uiImage: image).resizable().scaledToFill()
                        .frame(width: proxy.size.width, height: proxy.size.height).clipped()
                        .overlay(Color(uiColor: .systemBackground).opacity(scrim))
                }.accessibilityHidden(true)
            } else {
                LinearGradient(colors: [.blue.opacity(0.13), .pink.opacity(0.12), .mint.opacity(0.14)], startPoint: .topLeading, endPoint: .bottomTrailing)
                    .background(Color(uiColor: .systemBackground))
            }
        }.ignoresSafeArea()
    }
}
extension View {
    @ViewBuilder
    func campusGlass<S: Shape>(_ enabled: Bool, shape: S, interactive: Bool = false) -> some View {
        if #available(iOS 26.0, *), enabled {
            glassEffect(interactive ? .regular.interactive() : .regular, in: shape)
        } else {
            background(.regularMaterial, in: shape)
        }
    }

    func panel() -> some View { padding(14).frame(maxWidth: .infinity, alignment: .leading).background(.thinMaterial, in: RoundedRectangle(cornerRadius: 20)) }
}

struct WeekGrid: View {
    let courses: [Course]
    @Binding var week: Int
    @Binding var focusDay: Int?
    let monday: Date?
    let today: () -> Void
    let changes: [CourseChange]
    let saveChanges: ([CourseChange]) throws -> Void
    let notify: (String) -> Void
    @State private var selection: CourseSelection?
    @State private var showChanges = false
    @State private var showCalendar = false
    @AppStorage("schedule.showOtherWeeks") private var showOtherWeeks = false
    private let days = Array("一二三四五六日")
    private let times = CourseEdits.starts
    private let colors: [Color] = [.cyan,.orange,.purple,.mint,.indigo,.pink,.teal]
    var body: some View {
        let entries = CourseEdits.entries(courses, changes: changes, week: week, includeOtherWeeks: false)
        let active = entries.indices
        let shownCount = focusDay.map { day in entries.filter { $0.course.dayOfWeek == day }.count } ?? entries.count
        HStack {
            Button { week -= 1 } label: { Image(systemName: "chevron.left").padding(8) }.disabled(week == 1)
            Spacer(); Text("第 \(week) 周").bold(); Text(monday == nil && focusDay != nil ? "· 日期待同步" : "· \(shownCount) 次课").foregroundStyle(.blue)
            Spacer(); Button { week += 1 } label: { Image(systemName: "chevron.right").padding(8) }.disabled(week >= (courses.map { $0.week.count }.max() ?? 1))
            Menu {
                Button("回到今天", action: today)
                Button(focusDay == nil ? "查看今日课程" : "查看整周") {
                    if focusDay == nil { today() } else { focusDay = nil }
                }
                Toggle("显示非本周课程", isOn: $showOtherWeeks)
                Button("管理本地改动") { showChanges = true }
                Button("导出到日历") { showCalendar = true }
            } label: {
                Image(systemName: "ellipsis.circle").padding(8).accessibilityLabel("课表显示选项")
            }
        }.panel()
        GeometryReader { geo in
            let width = (geo.size.width - 40) / 7
            VStack(spacing: 0) {
                HStack(spacing: 0) {
                    Button { focusDay = nil } label: {
                        Text("整周").font(.system(size: 9, weight: .semibold)).frame(width: 32)
                    }.buttonStyle(.plain)
                    ForEach(0..<7) { index in
                        let day = monday.flatMap { TeachingWeek.calendar.date(byAdding: .day, value: index, to: $0) }
                        let current = day.map { TeachingWeek.calendar.isDateInToday($0) } ?? false
                        Button {
                            focusDay = focusDay == index + 1 ? nil : index + 1
                        } label: {
                            VStack(spacing: 3) {
                                Text(String(days[index])).font(.caption.bold())
                                if let day {
                                    let parts = TeachingWeek.calendar.dateComponents([.month, .day], from: day)
                                    Text("\(parts.month ?? 0)/\(parts.day ?? 0)").font(.system(size: 9)).monospacedDigit()
                                } else {
                                    Text("—").font(.system(size: 9))
                                }
                            }.frame(width: width)
                                .padding(.vertical, 6)
                                .foregroundStyle(current ? Color.accentColor : .primary)
                                .background(focusDay == index + 1 ? Color.accentColor.opacity(0.16) : .clear,
                                            in: RoundedRectangle(cornerRadius: 7))
                        }.buttonStyle(.plain)
                    }
                }.padding(.vertical, 4)
                if let focusDay {
                    daySchedule(entries.filter { $0.course.dayOfWeek == focusDay })
                } else {
                ScrollView {
                    ZStack(alignment: .topLeading) {
                        Color.clear.frame(height: CGFloat(times.count) * 48)
                        ForEach(times.indices, id: \.self) { i in
                            VStack { Text("\(i+1)").bold(); Text(times[i]).font(.system(size: 9)) }
                                .font(.caption).frame(width: 32, height: 48).offset(y: CGFloat(i) * 48)
                        }
                        ForEach(active, id: \.self) { i in
                            let entry = entries[i]
                            let c = entry.course
                            Button { selection = CourseSelection(entry: entry) } label: {
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(c.courseName).font(.system(size: 11, weight: .semibold))
                                        .lineLimit(c.beginSection == c.endSection ? 1 : 2)
                                    Text(c.beginTime + "–" + c.endTime)
                                        .font(.system(size: 8, weight: .medium)).monospacedDigit()
                                        .lineLimit(1).minimumScaleFactor(0.58)
                                    if c.beginSection != c.endSection, let room = c.placeName {
                                        Text(room).font(.system(size: 9)).lineLimit(2)
                                    }
                                }.padding(3).frame(width: width-2, height: CGFloat(c.endSection-c.beginSection+1)*48-3, alignment: .topLeading)
                                .background(colors[i % colors.count].opacity(0.32), in: RoundedRectangle(cornerRadius: 8))
                            }.buttonStyle(.plain)
                                .accessibilityLabel("\(c.courseName)，\(c.beginTime) 到 \(c.endTime)")
                                .offset(x: 32 + CGFloat(c.dayOfWeek-1)*width, y: CGFloat(c.beginSection-1)*48)
                        }
                    }
                    if showOtherWeeks {
                        let inactive = courses.indices.filter { !courses[$0].occurs(in: week) }
                        if !inactive.isEmpty {
                            DisclosureGroup("非本周课程（\(inactive.count)）") {
                                ForEach(inactive, id: \.self) { index in
                                    let course = courses[index]
                                    Button { selection = CourseSelection(entry: .init(course: course, original: course)) } label: {
                                        HStack {
                                            Text(course.courseName)
                                            Spacer()
                                            Text("周\(String(days[course.dayOfWeek - 1])) · 第 \(course.beginSection) 节")
                                                .foregroundStyle(.secondary)
                                        }.padding(.vertical, 5)
                                    }
                                }
                            }.font(.subheadline).padding(8)
                        }
                    }
                }.clipped()
                }
            }
            .padding(.horizontal, 4)
            .background(.thinMaterial, in: RoundedRectangle(cornerRadius: 20))
            .clipShape(RoundedRectangle(cornerRadius: 20))
        }
        .simultaneousGesture(DragGesture(minimumDistance: 35).onEnded { gesture in
            let delta = gesture.translation
            guard abs(delta.width) > max(55, abs(delta.height) * 1.5) else { return }
            let last = courses.map { $0.week.count }.max() ?? 1
            week = max(1, min(last, week + (delta.width < 0 ? 1 : -1)))
        })
        .sheet(item: $selection) { item in
            CourseChangeEditor(entry: item.entry, week: week, save: { change in
                let retained = changes.filter {
                    change.action == .copy || $0.original != change.original ||
                    $0.week != change.week || $0.action != change.action
                }
                try saveChanges(retained + [change])
                notify(change.action == .hide ? "已删除课程安排" : "已保存本地改动")
            }, removeCopy: { id in
                try saveChanges(changes.filter { $0.id != id })
                notify("已删除复制课程")
            })
        }
        .sheet(isPresented: $showChanges) {
            NavigationStack {
                List {
                    if changes.isEmpty { Text("没有本地改动") }
                    ForEach(changes) { change in
                        VStack(alignment: .leading) {
                            Text(change.original.courseName)
                            Text(change.action.title + " · " + (change.week.map { "第 \($0) 周" } ?? "所有周")).font(.caption)
                        }.swipeActions {
                            Button("撤销", role: .destructive) {
                                do {
                                    try saveChanges(changes.filter { $0.id != change.id })
                                    notify("已撤销改动")
                                } catch { notify("撤销失败：\(error.localizedDescription)") }
                            }
                        }
                    }
                }.navigationTitle("本地改动").toolbar { Button("完成") { showChanges = false } }
            }
        }
        .sheet(isPresented: $showCalendar) { CourseCalendarExport(courses: courses, changes: changes) }
    }
    private func daySchedule(_ entries: [CourseEdits.Entry]) -> some View {
        ScrollView {
            VStack(spacing: 8) {
                if monday == nil {
                    Text("同步教学周日期后可定位今日课程。也可在「我的 → 日程提醒」设置第一教学周周一。")
                        .font(.subheadline).foregroundStyle(Color(uiColor: .secondaryLabel)).padding(16)
                } else if entries.isEmpty {
                    Text("当天没有课程").foregroundStyle(Color(uiColor: .secondaryLabel)).padding(16)
                }
                if monday != nil {
                    let sorted = entries.sorted { $0.course.beginSection < $1.course.beginSection }
                    ForEach(sorted.indices, id: \.self) { index in
                        let entry = sorted[index]
                        let course = entry.course
                        Button { selection = CourseSelection(entry: entry) } label: {
                            HStack(alignment: .top, spacing: 12) {
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(course.beginTime).font(.headline)
                                    Text(course.endTime).font(.caption).foregroundStyle(Color(uiColor: .secondaryLabel))
                                }.monospacedDigit()
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(course.courseName).font(.headline)
                                    if let room = course.placeName { Text(room).font(.caption).foregroundStyle(Color(uiColor: .secondaryLabel)) }
                                }
                                Spacer(minLength: 4)
                                Image(systemName: "chevron.right").font(.caption).foregroundStyle(Color(uiColor: .secondaryLabel))
                            }.foregroundStyle(Color.primary).padding(12).frame(maxWidth: .infinity, alignment: .leading)
                                .background(colors[index % colors.count].opacity(0.20), in: RoundedRectangle(cornerRadius: 12))
                        }.buttonStyle(.plain)
                    }
                }
            }.padding(8)
        }.clipped()
    }

}

private enum CampusAccent {
    static let choices: [(String, Color)] = [
        ("蓝色", .blue), ("紫色", .purple), ("青色", .teal), ("橙色", .orange)
    ]

    static func color(_ index: Int) -> Color {
        choices.indices.contains(index) ? choices[index].1 : .blue
    }
}

private struct ProfileScreen: View {
    @ObservedObject var academic: AcademicSession
    @ObservedObject var portal: PortalSession
    @ObservedObject var learning: NoticeSession
    @ObservedObject var agenda: Agenda
    @Binding var editor: CampusEvent?
    @Binding var appearance: Int
    @Binding var accent: Int
    @Binding var glass: Bool
    let courseNames: [String]
    let openAcademicLogin: () -> Void
    let openLearning: () -> Void

    @AppStorage("learning.backgroundRefresh") private var backgroundRefresh = false
    @AppStorage("profile.nickname") private var nickname = ""
    @AppStorage("profile.avatar") private var avatar = Data()
    @AppStorage("schedule.showOtherWeeks") private var showOtherWeeks = false
    @State private var photo: PhotosPickerItem?
    @State private var wallpaperPhoto: PhotosPickerItem?
    @AppStorage("appearance.wallpaper") private var wallpaper = Data()
    @AppStorage("appearance.wallpaperScrim") private var wallpaperScrim = 0.55
    @AppStorage("appearance.fontLevel") private var fontLevel = 0
    @State private var feedback = ""
    @State private var signingOutLearning = false

    private var version: String {
        let info = Bundle.main.infoDictionary
        return "\(info?["CFBundleShortVersionString"] as? String ?? "—") (\(info?["CFBundleVersion"] as? String ?? "—"))"
    }

    private var diagnosticSummary: String {
        [
            "All the BISTU iOS \(version)",
            "iOS \(UIDevice.current.systemVersion)",
            "课表缓存：\(academic.courses == nil ? "无" : "可用")",
            "自定义日程存储：\(agenda.loadError == nil ? "正常" : "读取失败")",
            "学习通通知缓存：\(learning.hasSnapshot ? "可用" : "无")",
            "学习通课程缓存：\(learning.courses == nil ? "无" : "可用")",
            "门户流水：\(portal.snapshot == nil ? "尚未读取" : "已读取")"
        ].joined(separator: "\n")
    }

    var body: some View {
        List {
            Section {
                NavigationLink {
                    identitySettings
                } label: {
                    HStack(spacing: 14) {
                        avatarView
                        VStack(alignment: .leading, spacing: 4) {
                            Text(nickname.isEmpty ? "本机个人资料" : nickname).font(.headline)
                            Text("编辑昵称和头像").font(.subheadline).foregroundStyle(.secondary)
                        }
                    }.padding(.vertical, 5)
                }
            }
            Section("校园账号") {
                Menu {
                    Button("登录或切换教务账号", action: openAcademicLogin)
                    if academic.courses != nil || academic.exams != nil {
                        Button("退出教务", role: .destructive) { feedback = academic.disconnect() ? "已退出教务" : academic.status }
                    }
                } label: {
                    LabeledContent { Text(academic.courses != nil || academic.exams != nil ? "已读取" : "登录与同步") } label: {
                        Label("教务系统", systemImage: "graduationcap")
                    }
                }.disabled(academic.busy)
                NavigationLink { LifeScreen(session: portal, academic: academic, currentWeek: nil).navigationTitle("校园门户") } label: {
                    LabeledContent { Text(portal.snapshot != nil ? "已读取" : "登录与查询") } label: {
                        Label("校园门户", systemImage: "person.text.rectangle")
                    }
                }
                LabeledContent {
                    Text(learning.signedIn ? "已登录" : "未登录")
                } label: {
                    Label("超星学习通", systemImage: "book.closed")
                }
                Button("前往学习页", action: openLearning)
                Toggle("后台刷新学习通", isOn: $backgroundRefresh).disabled(!learning.signedIn)
                if learning.signedIn {
                    Button("退出学习通", role: .destructive) {
                        signingOutLearning = true
                        Task {
                            defer { signingOutLearning = false }
                            do { try await learning.changeAccount(); feedback = "已退出学习通" }
                            catch { feedback = "清理学习通缓存失败" }
                        }
                    }.disabled(learning.busy || signingOutLearning)
                }
            }
            Section("偏好") {
                NavigationLink { appearanceSettings } label: { Label("外观与界面", systemImage: "paintpalette") }
                Toggle(isOn: $showOtherWeeks) { Label("显示非本周课程", systemImage: "calendar") }
                NavigationLink { NotificationSettings(term: academic.term, schoolMonday: academic.teachingWeeks.first { $0.number == 1 }?.monday) } label: { Label("日程提醒", systemImage: "bell") }
            }
            Section("本机数据") {
                NavigationLink { AgendaList(agenda: agenda, editor: $editor) } label: {
                    Label("自定义日程", systemImage: "calendar.badge.clock")
                }
                NavigationLink { LibraryScreen(courseNames: courseNames) } label: {
                    Label("电子课本", systemImage: "books.vertical")
                }
            }
            Section {
                NavigationLink {
                    List {
                        LabeledContent("版本", value: version)
                        Text("北京信息科技大学校园工具，非学校官方应用。")
                        Link("Android 项目与致谢", destination: URL(string: "https://github.com/Azurite258/All_the_BISTU")!)
                    }.navigationTitle("关于与致谢")
                } label: {
                    LabeledContent { Text(version) } label: { Label("关于与致谢", systemImage: "info.circle") }
                }
                ShareLink(item: diagnosticSummary) {
                    Label("分享脱敏诊断摘要", systemImage: "square.and.arrow.up")
                }
            }
        }.listStyle(.insetGrouped)
            .scrollContentBackground(.hidden)
            .task { await learning.restore() }
            .safeAreaInset(edge: .bottom) {
                if !feedback.isEmpty { Text(feedback).font(.footnote).padding(8).background(.regularMaterial, in: Capsule()) }
            }
            .task(id: feedback) {
                guard !feedback.isEmpty else { return }
                do { try await Task.sleep(for: .seconds(2)); feedback = "" }
                catch is CancellationError { return }
                catch { return }
            }
    }

    private var avatarView: some View {
        Group {
            if let image = UIImage(data: avatar) {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                Image(systemName: "person.crop.circle.fill").resizable().scaledToFit().foregroundStyle(.tint)
            }
        }.frame(width: 50, height: 50).clipShape(Circle()).accessibilityHidden(true)
    }

    private var identitySettings: some View {
        Form {
            TextField("本机昵称", text: $nickname)
            PhotosPicker(selection: $photo, matching: .images) { Label("选择头像", systemImage: "photo") }
            if !avatar.isEmpty { Button("移除头像", role: .destructive) { photo = nil; avatar = Data() } }
            if !feedback.isEmpty { Text(feedback).font(.footnote) }
        }.navigationTitle("个人资料")
            .task(id: photo) {
                guard let photo else { return }
                do {
                    guard let data = try await photo.loadTransferable(type: Data.self),
                          let source = CGImageSourceCreateWithData(data as CFData, nil),
                          let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                            kCGImageSourceCreateThumbnailFromImageAlways: true,
                            kCGImageSourceCreateThumbnailWithTransform: true,
                            kCGImageSourceThumbnailMaxPixelSize: 256
                          ] as CFDictionary),
                          let thumbnail = UIImage(cgImage: image).jpegData(compressionQuality: 0.85) else {
                        feedback = "无法读取这张照片"
                        return
                    }
                    try Task.checkCancellation()
                    avatar = thumbnail
                } catch is CancellationError {} catch { feedback = "头像导入失败" }
            }
    }

    private var appearanceSettings: some View {
        Form {
            Picker("主题", selection: $appearance) {
                Text("跟随系统").tag(0)
                Text("浅色").tag(1)
                Text("深色").tag(2)
            }.pickerStyle(.segmented)
            Picker("强调色", selection: $accent) {
                ForEach(CampusAccent.choices.indices, id: \.self) { index in
                    Label(CampusAccent.choices[index].0, systemImage: "circle.fill")
                        .foregroundStyle(CampusAccent.choices[index].1).tag(index)
                }
            }
            Picker("字体大小", selection: $fontLevel) {
                Text("跟随系统").tag(0)
                Text("大").tag(1)
                Text("特大").tag(2)
            }
            PhotosPicker(selection: $wallpaperPhoto, matching: .images) { Label("选择本机壁纸", systemImage: "photo") }
            if !wallpaper.isEmpty {
                Slider(value: $wallpaperScrim, in: 0.25...0.9) { Text("壁纸蒙层") }
                Button("移除壁纸", role: .destructive) { wallpaperPhoto = nil; wallpaper = Data() }
            }
            if UIApplication.shared.supportsAlternateIcons {
                Menu("应用图标") {
                    Button("海蓝") { setIcon(nil) }
                    Button("暮紫") { setIcon("AppIconViolet") }
                }
                if !feedback.isEmpty { Text(feedback).font(.footnote) }
            }
            if #available(iOS 26.0, *) {
                Toggle("新增按钮液态玻璃", isOn: $glass)
            }
        }.navigationTitle("外观与界面")
            .task(id: wallpaperPhoto) {
                guard let wallpaperPhoto else { return }
                do {
                    guard let data = try await wallpaperPhoto.loadTransferable(type: Data.self),
                          let source = CGImageSourceCreateWithData(data as CFData, nil),
                          let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                            kCGImageSourceCreateThumbnailFromImageAlways: true,
                            kCGImageSourceCreateThumbnailWithTransform: true,
                            kCGImageSourceThumbnailMaxPixelSize: 1000
                          ] as CFDictionary),
                          let thumbnail = UIImage(cgImage: image).jpegData(compressionQuality: 0.75) else {
                        feedback = "无法读取这张壁纸"
                        return
                    }
                    try Task.checkCancellation()
                    wallpaper = thumbnail
                } catch is CancellationError {} catch { feedback = "壁纸导入失败" }
            }
    }

    private func setIcon(_ name: String?) {
        guard UIApplication.shared.alternateIconName != name else { return }
        Task {
            do { try await UIApplication.shared.setAlternateIconName(name) }
            catch { feedback = "切换应用图标失败：\(error.localizedDescription)" }
        }
    }
}

private struct CourseSelection: Identifiable {
    let id = UUID()
    let entry: CourseEdits.Entry
}

private struct CourseChangeEditor: View {
    @Environment(\.dismiss) private var dismiss
    let entry: CourseEdits.Entry
    let week: Int
    let save: (CourseChange) throws -> Void
    let removeCopy: (UUID) throws -> Void
    @State private var allWeeks = false
    @State private var note = ""
    @State private var day = 1
    @State private var first = 1
    @State private var last = 1
    @State private var failure = ""
    private let weekdays = Array("一二三四五六日")

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    let course = entry.course
                    Text(course.courseName).font(.headline)
                    Text("周\(String(weekdays[course.dayOfWeek - 1])) · 第 \(course.beginSection)–\(course.endSection) 节")
                    Label("\(course.beginTime)–\(course.endTime)", systemImage: "clock")
                    Label(course.placeName ?? "教室待定", systemImage: "mappin")
                    let weeks = course.week.enumerated().compactMap { $0.element == "1" ? String($0.offset + 1) : nil }
                    if !weeks.isEmpty { Text("第 " + weeks.joined(separator: "、") + " 周") }
                    if let detail = course.weeksAndTeachers, !detail.isEmpty { Text(detail) }
                }
                if let id = entry.copyID {
                    Section("复制课程") {
                        Button("删除复制课程", role: .destructive) {
                            do { try removeCopy(id); dismiss() }
                            catch { failure = error.localizedDescription }
                        }
                    }
                } else {
                Section("本地改动") {
                    Toggle("应用到所有上课周", isOn: $allWeeks)
                        .disabled(!entry.original.occurs(in: week))
                    TextField("课程备注", text: $note)
                    Button("保存备注") { apply(.note) }
                    Picker("星期", selection: $day) {
                        ForEach(weekdays.indices, id: \.self) { Text("周" + String(weekdays[$0])).tag($0 + 1) }
                    }
                    Stepper("开始节次 \(first)", value: $first, in: 1...17)
                    Stepper("结束节次 \(last)", value: $last, in: first...17)
                    Button("移动课程") { apply(.move) }
                    Button("复制到所选时段") { apply(.copy) }
                    Button("删除课程安排", role: .destructive) { apply(.hide) }
                }
                }
                if !failure.isEmpty { Text(failure).foregroundStyle(.red) }
            }.navigationTitle("课程详情")
                .toolbar { Button("完成") { dismiss() } }
                .onAppear {
                    day = entry.course.dayOfWeek
                    first = entry.course.beginSection
                    last = entry.course.endSection
                    note = entry.note ?? ""
                    allWeeks = !entry.original.occurs(in: week)
                }
                .onChange(of: first) { if last < $0 { last = $0 } }
        }
    }

    private func apply(_ action: CourseChange.Action) {
        var course = entry.original
        course.dayOfWeek = day
        course.beginSection = first
        course.endSection = last
        course.beginTime = CourseEdits.starts[first - 1]
        course.endTime = CourseEdits.ends[last - 1]
        let replacement = action == .move || action == .copy ? course : nil
        let scopedWeek = allWeeks ? nil : week
        do {
            try save(CourseChange(original: entry.original, week: scopedWeek,
                                  action: action, replacement: replacement, note: note))
            dismiss()
        } catch { failure = error.localizedDescription }
    }
}

private struct CourseCalendarExport: View {
    @Environment(\.dismiss) private var dismiss
    let courses: [Course]
    let changes: [CourseChange]
    @State private var firstDay = Date()
    @State private var file: CourseCalendarFile?
    @State private var exporting = false
    @State private var message = ""

    var body: some View {
        NavigationStack {
            Form {
                DatePicker("第 1 周周一", selection: $firstDay, displayedComponents: .date)
                Button("保存日历文件") {
                    do {
                        file = CourseCalendarFile(data: try calendarData())
                        exporting = true
                    } catch { message = error.localizedDescription }
                }
                Text("保存 .ics 文件后，可用支持导入日历文件的应用打开。课程按北京时间导出。")
                    .foregroundStyle(.secondary)
                if !message.isEmpty { Text(message) }
            }.navigationTitle("导出课表日历")
                .toolbar { Button("关闭") { dismiss() } }
                .fileExporter(isPresented: $exporting, document: file, contentType: .calendarEvent, defaultFilename: "BISTU-课表") {
                    switch $0 {
                    case .success: message = "已保存课表日历"
                    case .failure(let error): message = error.localizedDescription
                    }
                }
        }
    }

    private func calendarData() throws -> Data {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Asia/Shanghai")!
        let selected = Calendar.current.dateComponents([.year, .month, .day], from: firstDay)
        guard let day = calendar.date(from: selected) else {
            throw CalendarExportError(message: "无法识别学期开始日期")
        }
        guard calendar.component(.weekday, from: day) == 2 else {
            throw CalendarExportError(message: "请选择第 1 周的周一")
        }
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "yyyyMMdd'T'HHmmss'Z'"
        let stamp = formatter.string(from: Date())
        var lines = ["BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//All the BISTU//Schedule//ZH", "CALSCALE:GREGORIAN"]
        if let weeks = courses.map(\.week.count).max(), weeks > 0 {
            for week in 1...weeks {
                for entry in CourseEdits.entries(courses, changes: changes, week: week, includeOtherWeeks: false) {
                    let course = entry.course
                    let offset = (week - 1) * 7 + course.dayOfWeek - 1
                    guard let date = calendar.date(byAdding: .day, value: offset, to: day),
                          let start = time(course.beginTime, on: date, calendar: calendar),
                          let end = time(course.endTime, on: date, calendar: calendar), end > start else {
                        throw CalendarExportError(message: "「\(course.courseName)」的时间无法导出")
                    }
                    lines += ["BEGIN:VEVENT", "UID:\(UUID().uuidString)@allthebistu",
                              "DTSTAMP:\(stamp)", "DTSTART:\(formatter.string(from: start))",
                              "DTEND:\(formatter.string(from: end))", "SUMMARY:\(escape(course.courseName))",
                              "LOCATION:\(escape(course.placeName ?? ""))", "END:VEVENT"]
                }
            }
        }
        guard lines.count > 4 else { throw CalendarExportError(message: "课表没有课程可以导出") }
        lines.append("END:VCALENDAR")
        return Data((lines.joined(separator: "\r\n") + "\r\n").utf8)
    }

    private func time(_ value: String, on day: Date, calendar: Calendar) -> Date? {
        let parts = value.split(separator: ":")
        guard parts.count >= 2, let hour = Int(parts[0]), let minute = Int(parts[1]),
              (0..<24).contains(hour), (0..<60).contains(minute) else { return nil }
        return calendar.date(bySettingHour: hour, minute: minute, second: 0, of: day)
    }

    private func escape(_ value: String) -> String {
        value.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n").replacingOccurrences(of: "\n", with: "\\n")
            .replacingOccurrences(of: ";", with: "\\;").replacingOccurrences(of: ",", with: "\\,")
    }
}

private struct CalendarExportError: LocalizedError {
    let message: String
    var errorDescription: String? { message }
}

private struct CourseCalendarFile: FileDocument {
    static var readableContentTypes: [UTType] { [.calendarEvent] }
    let data: Data
    init(data: Data) { self.data = data }
    init(configuration: ReadConfiguration) throws {
        guard let data = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }
        self.data = data
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper { FileWrapper(regularFileWithContents: data) }
}
