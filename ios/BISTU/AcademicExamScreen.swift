import SwiftUI
import WebKit

@MainActor
final class AcademicSession: NSObject, ObservableObject, URLSessionTaskDelegate {
    nonisolated private static let base = URL(string: "https://jwxt.bistu.edu.cn")!
    static let login = base.appendingPathComponent("jwapp/sys/yjsrzfwapp/bistuLogin/casLogin.do")
    @Published private(set) var roomDirectory: RoomDirectory?
    @Published private(set) var roomAvailability: RoomAvailability?
    @Published private(set) var roomBusy = false
    @Published private(set) var roomStatus = ""
    @Published private(set) var report: AcademicCreditReport?
    @Published private(set) var exams: [AcademicExam]?
    @Published private(set) var updated: Date?
    @Published private(set) var busy = false
    @Published private(set) var status = ""
    private(set) var store = WKWebsiteDataStore.nonPersistent()
    @Published private(set) var courses: [Course]?
    @Published private(set) var changes: [CourseChange] = []
    @Published private(set) var teachingWeeks: [TeachingWeek] = []
    @Published private(set) var term: String?
    private static let offlineURL = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("academic-schedule.json")

    override init() {
        super.init()
        if FileManager.default.fileExists(atPath: Self.offlineURL.path) {
            do {
                let cached = try JSONDecoder().decode(OfflineSchedule.self, from: Data(contentsOf: Self.offlineURL))
                term = cached.term
                courses = cached.courses
                changes = cached.changes ?? []
                teachingWeeks = cached.teachingWeeks ?? []
            } catch { status = "本机课表读取失败，请重新同步" }
        }
    }

    func saveChanges(_ next: [CourseChange]) throws {
        guard let term, let courses else { throw CocoaError(.fileNoSuchFile) }
        try Self.save(OfflineSchedule(term: term, courses: courses, changes: next, teachingWeeks: teachingWeeks))
        changes = next
    }

    private static func save(_ snapshot: OfflineSchedule) throws {
        let file = offlineURL
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try JSONEncoder().encode(snapshot).write(to: file, options: [.atomic, .completeFileProtection])
    }

    private var preferred = ""
    private var task: Task<Void, Never>?

    @discardableResult
    func disconnect() -> Bool {
        if FileManager.default.fileExists(atPath: Self.offlineURL.path) {
            do { try FileManager.default.removeItem(at: Self.offlineURL) }
            catch { status = "无法清除本机课表，请重试"; return false }
        }
        task?.cancel()
        store = .nonPersistent()
        changes = []
        teachingWeeks = []
        term = nil
        courses = nil
        roomDirectory = nil
        roomAvailability = nil
        roomBusy = false
        roomStatus = ""
        report = nil
        exams = nil
        updated = nil
        busy = false
        status = ""
        preferred = ""
        return true
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                                newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    private enum Reading { case exams, schedule, credits, directory, rooms }
    func refresh() { readAcademic(.exams) }
    func refreshCourses() { readAcademic(.schedule) }
    func refreshCredits() { readAcademic(.credits) }

    func refreshRoomDirectory() { readAcademic(.directory) }
    func searchRooms(_ query: RoomSearch) { readAcademic(.rooms, query: query) }

    func cancelRoomSearch() {
        guard roomBusy else { return }
        task?.cancel()
        roomStatus = "已停止查询"
    }

    private func readAcademic(_ reading: Reading, query: RoomSearch? = nil) {
        guard !busy else { return }
        let active = store
        busy = true
        let isRoomQuery = reading == .directory || reading == .rooms
        if isRoomQuery {
            roomBusy = true
            roomStatus = ""
            roomAvailability = nil
        } else { status = "" }
        task = Task {
            defer { if active === store { busy = false; if isRoomQuery { roomBusy = false } } }
            do {
                let cookies = await active.httpCookieStore.allCookies()
                try Task.checkCancellation()
                let config = URLSessionConfiguration.ephemeral
                config.urlCache = nil
                for cookie in cookies { config.httpCookieStorage?.setCookie(cookie) }
                let client = URLSession(configuration: config, delegate: self, delegateQueue: nil)
                defer { client.invalidateAndCancel() }
                func read(_ path: String, post: Bool, fields: [URLQueryItem]) async throws -> Data {
                    try Task.checkCancellation()
                    var parts = URLComponents(url: Self.base.appendingPathComponent(path), resolvingAgainstBaseURL: false)!
                    if !post && !fields.isEmpty { parts.queryItems = fields }
                    guard let url = parts.url else { throw URLError(.badURL) }
                    var request = URLRequest(url: url)
                    request.setValue("XMLHttpRequest", forHTTPHeaderField: "X-Requested-With")
                    request.setValue("https://jwxt.bistu.edu.cn/jwapp/sys/kbapp/*default/index.do", forHTTPHeaderField: "Referer")
                    if post {
                        request.httpMethod = "POST"
                        var form = URLComponents(); form.queryItems = fields
                        request.httpBody = Data((form.percentEncodedQuery ?? "").replacingOccurrences(of: "+", with: "%2B").utf8)
                        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
                    }
                    let (data, response) = try await client.data(for: request)
                    guard let http = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
                    if (300...399).contains(http.statusCode) || [401,403].contains(http.statusCode) { throw ExamError.login }
                    guard http.statusCode == 200 else { throw URLError(.badServerResponse) }
                    return data
                }
                if reading == .rooms, let query, let roomDirectory {
                    let result = try await RoomQueries.availability(query: query, directory: roomDirectory, read: read) { current, total in
                        if active === store { self.roomStatus = "正在核对 \(current)/\(total) 间教室" }
                    }
                    try Task.checkCancellation()
                    guard active === store else { return }
                    roomAvailability = result
                    roomStatus = ""
                    return
                }
                if reading == .credits {
                    let path = "jwapp/sys/byshapp/api/grbg/queryXyzhbx.do"
                    let fresh: AcademicCreditReport
                    do {
                        let data = try await read(path, post: false, fields: [])
                        fresh = try AcademicCreditReport.parse(data)
                    } catch ExamError.login { throw ExamError.login }
                    catch {
                        try Task.checkCancellation()
                        let data = try await read(path, post: true, fields: [])
                        fresh = try AcademicCreditReport.parse(data)
                    }
                    guard active === store else { return }
                    report = fresh
                    return
                }
                var term = ""
                do {
                    let data = try await read("jwapp/sys/jwpubapp/modules/gg/cxmrxnxq.do", post: true, fields: [
                        .init(name:"CSDM",value:"SYS"), .init(name:"ZCSDM",value:"DQXNXQDM"), .init(name:"SFSY",value:"1")
                    ])
                    let root = try JSONSerialization.jsonObject(with: data) as? [String:Any]
                    let model = (root?["datas"] as? [String:Any])?["cxmrxnxq"] as? [String:Any]
                    term = (model?["rows"] as? [[String:Any]])?.first?["XNXQDM"] as? String ?? ""
                } catch ExamError.login { throw ExamError.login }
                catch { try Task.checkCancellation() } // 无学期代码时仍可尝试不带学期的两种请求
                if reading == .directory {
                    guard !term.isEmpty else { throw ExamError.shape }
                    let result = try await RoomQueries.directory(term: term, read: read)
                    try Task.checkCancellation()
                    guard active === store else { return }
                    roomDirectory = result
                    roomStatus = "已读取 \(result.rooms.count) 间教室"
                    return
                }
                if reading == .schedule {
                    guard !term.isEmpty else { throw ExamError.shape }
                    let fresh = try await AcademicScheduleQueries.fetch(term: term, read: read)
                    guard active === store else { return }
                    let retained = self.term == term ? CourseEdits.reattach(changes, to: fresh) : []
                    var weeks = self.term == term ? teachingWeeks : []
                    do {
                        let data = try await read("jwapp/sys/kbbpapp/api/schoolCalendar/getTermWeeks.do", post: true,
                                                  fields: [.init(name: "XNXQDM", value: term)])
                        let freshWeeks = try TeachingWeek.decode(data)
                        if !freshWeeks.isEmpty { weeks = freshWeeks }
                    } catch {
                        try Task.checkCancellation()
                        if weeks.isEmpty { status = "已读取课表；教学周日期暂不可用" }
                    }
                    guard active === store else { return }
                    do { try Self.save(OfflineSchedule(term: term, courses: fresh, changes: retained, teachingWeeks: weeks)) }
                    catch { status = "课表已读取，写入离线缓存失败" }
                    changes = retained
                    self.term = term
                    teachingWeeks = weeks
                    courses = fresh
                    return
                }
                let routes = ["GET+term","GET","POST+term","POST"]
                let ordered = routes.filter { $0 == preferred } + routes.filter { $0 != preferred }
                var lastError: Error = ExamError.shape
                for route in ordered where !route.hasSuffix("+term") || !term.isEmpty {
                    do {
                        let fields: [URLQueryItem] = route.hasSuffix("+term") ? [.init(name:"XNXQDM",value:term)] : []
                        let data = try await read("jwapp/sys/wdkwapp/api/wdks/queryMyExamArrangeMent.do", post: route.hasPrefix("POST"), fields: fields)
                        let fresh = try AcademicExam.parse(data)
                        guard active === store else { return }
                        exams = fresh
                        updated = Date()
                        preferred = route
                        return
                    } catch ExamError.login { throw ExamError.login }
                    catch { try Task.checkCancellation(); lastError = error }
                }
                throw lastError
            } catch {
                if active === store, !Task.isCancelled {
                    if isRoomQuery { roomStatus = error.localizedDescription; return }
                    let hasPrevious = reading == .schedule ? courses != nil : reading == .credits ? report != nil : exams != nil
                    status = error.localizedDescription + (hasPrevious ? " 已保留上次结果。" : "")
                }
            }
        }
    }
}

struct AcademicLogin: UIViewRepresentable {
    let store: WKWebsiteDataStore
    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = store
        let web = WKWebView(frame: .zero, configuration: config)
        web.load(URLRequest(url: AcademicSession.login))
        return web
    }
    func updateUIView(_ web: WKWebView, context: Context) {}
}

struct AcademicExamScreen: View {
    @ObservedObject var session: AcademicSession
    @State private var login = false
    var body: some View {
        List {
            Section {
                if session.busy { ProgressView("正在读取考试安排") }
                if !session.status.isEmpty { Text(session.status).foregroundStyle(.secondary) }
                if let updated = session.updated {
                    Text("更新于 " + updated.formatted(date: .abbreviated, time: .shortened)).font(.caption)
                }
                Button("读取或刷新考试", action: session.refresh).disabled(session.busy)
                Button("登录或切换教务账号") {
                    if session.disconnect() { login = true }
                }.disabled(session.busy)
                if session.updated != nil { Button("退出教务", action: { session.disconnect() }) }
            }
            if let exams = session.exams {
                if exams.isEmpty { Text("本次查询没有考试安排") }
                else {
                    TimelineView(.periodic(from: .now, by: 30)) { timeline in
                        VStack(alignment: .leading, spacing: 14) {
                            ForEach([false, true], id: \.self) { finished in
                                let group = exams.indices.filter { (exams[$0].finish ?? .distantFuture) <= timeline.date ? finished : !finished }
                                if !group.isEmpty {
                                    Text(finished ? "已考完" : "考试安排").font(.headline)
                                    ForEach(group, id: \.self) { index in
                                        let e = exams[index]
                                        VStack(alignment: .leading, spacing: 5) {
                                            HStack { Text(e.course).bold(); Spacer(); Text(e.countdown(at: timeline.date)).foregroundStyle(.secondary) }
                                            if !e.kind.isEmpty { Text(e.kind) }
                                            if !e.rawTime.isEmpty { Label(e.rawTime, systemImage: "clock") }
                                            if !e.room.isEmpty { Label(e.room, systemImage: "mappin") }
                                            if !e.seat.isEmpty { Text("座位 " + e.seat) }
                                            if !e.note.isEmpty { Text(e.note).foregroundStyle(.secondary) }
                                        }.panel()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }.navigationTitle("教务考试安排")
        .sheet(isPresented: $login) {
            NavigationStack {
                AcademicLogin(store: session.store).navigationTitle("登录教务").navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) { Button("取消") { login = false; session.disconnect() } }
                        ToolbarItem(placement: .confirmationAction) { Button("读取考试") { login = false; session.refresh() } }
                    }
            }
        }
    }
}

struct AcademicCreditReport {
    struct Credits {
        let required: Double?
        let earned: Double?
        let selected: Double?

        init(_ fields: [String: Any]) {
            func amount(_ key: String) -> Double? {
                guard let value = fields[key] else { return nil }
                let result = Double(String(describing: value))
                return result.flatMap { $0.isFinite && $0 >= 0 ? $0 : nil }
            }
            required = amount("creditsRequired")
            earned = amount("creditsEarned")
            selected = amount("creditsSelection")
        }

        var hasValues: Bool { required != nil || earned != nil || selected != nil }
    }

    let program: String?
    let total: Credits
    let categories: [(name: String, credits: Credits)]
    let date: Date

    static func parse(_ data: Data) throws -> Self {
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let code = root["code"], String(describing: code) == "0",
              let datas = root["datas"] as? [String: Any],
              let report = datas["queryXyzhbx"] as? [String: Any],
              let plan = report["fanbx"] as? [String: Any] else { throw ExamError.shape }
        let total = Credits(plan)
        let categories = (plan["children"] as? [[String: Any]] ?? []).compactMap { category -> (String, Credits)? in
            guard let name = category["courseCategoryName"] as? String,
                  !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
            return (name, Credits(category))
        }
        guard total.hasValues || categories.contains(where: { $0.1.hasValues }) else { throw ExamError.shape }
        return Self(program: plan["educationalProgramCode"] as? String, total: total, categories: categories, date: .now)
    }
}

struct AcademicCreditsScreen: View {
    @ObservedObject var session: AcademicSession
    @State private var login = false

    var body: some View {
        List {
            Section {
                Button("读取或刷新学分报告", action: session.refreshCredits).disabled(session.busy)
                Button("登录或切换教务账号") { login = session.disconnect() }.disabled(session.busy)
                if session.busy { ProgressView("正在读取教务数据") }
                if !session.status.isEmpty { Text(session.status).foregroundStyle(.secondary) }
            }
            if let report = session.report {
                Section("方案内学分") {
                    if let program = report.program, !program.isEmpty {
                        LabeledContent("培养方案", value: program)
                    }
                    creditsRows(report.total)
                    Text("更新于 " + report.date.formatted()).font(.caption).foregroundStyle(.secondary)
                }
                ForEach(report.categories.indices, id: \.self) { index in
                    let category = report.categories[index]
                    Section(category.name) { creditsRows(category.credits) }
                }
            }
        }.navigationTitle("学业完成查询")
            .sheet(isPresented: $login) {
                NavigationStack {
                    AcademicLogin(store: session.store).navigationTitle("登录教务")
                        .toolbar {
                            ToolbarItem(placement: .cancellationAction) { Button("取消") { login = false; session.disconnect() } }
                            ToolbarItem(placement: .confirmationAction) { Button("读取学分") { login = false; session.refreshCredits() } }
                        }
                }
            }
    }

    private func creditsRows(_ credits: AcademicCreditReport.Credits) -> some View {
        Group {
            LabeledContent("要求", value: credits.required?.formatted() ?? "—")
            LabeledContent("已修", value: credits.earned?.formatted() ?? "—")
            LabeledContent("已选", value: credits.selected?.formatted() ?? "—")
        }
    }
}
