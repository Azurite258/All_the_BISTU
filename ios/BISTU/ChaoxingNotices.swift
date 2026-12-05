import SwiftUI
import WebKit
import BackgroundTasks

private struct NoticeCache: Codable {
    let owner: String
    let items: [CampusNotice]
    let partial: Bool
}

@MainActor
final class NoticeSession: ObservableObject {
    private(set) var hasRestored = false
    @Published private(set) var assignments: [String: [LearningAssignment]] = [:]
    @Published private(set) var assignmentStatus = ""
    @Published private(set) var courses: [LearningCourse]?
    @Published private(set) var coursesStatus = ""
    @Published private(set) var items: [CampusNotice] = []
    @Published private(set) var status = ""
    @Published private(set) var busy = false
    @Published private(set) var signedIn = false
    @Published private(set) var hasSnapshot = false
    let store = WKWebsiteDataStore.default()
    private var generation = UUID()
    private var activeOwner: String?
    private let file = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("learning-notices.json")

    private var coursesFile: URL { file.deletingLastPathComponent().appendingPathComponent("learning-courses.json") }

    var pendingWorkCount: Int? {
        let active = (courses ?? []).filter { !$0.retired }.compactMap { assignments[$0.id] }
        guard !active.isEmpty else { return nil }
        return active.joined().filter(\.isPending).count
    }

    private var assignmentFile: URL { file.deletingLastPathComponent().appendingPathComponent("learning-assignments.json") }

    private func restoreAssignments(owner: String?) {
        assignments = [:]
        assignmentStatus = ""
        guard let owner, FileManager.default.fileExists(atPath: assignmentFile.path) else { return }
        do {
            let cached = try JSONDecoder().decode(LearningAssignmentCache.self, from: Data(contentsOf: assignmentFile))
            if cached.owner == owner { assignments = cached.courses }
        } catch { assignmentStatus = "无法读取作业离线副本" }
    }

    private func restoreCourses(owner: String?) {
        restoreAssignments(owner: owner)
        courses = nil
        coursesStatus = ""
        guard let owner, FileManager.default.fileExists(atPath: coursesFile.path) else { return }
        do {
            let cached = try JSONDecoder().decode(LearningCourseCache.self, from: Data(contentsOf: coursesFile))
            if cached.owner == owner { courses = cached.courses }
        } catch { coursesStatus = "无法读取课程离线副本" }
    }

    private func account(_ cookies: [HTTPCookie]) -> String? {
        let ids = Set(cookies.filter {
            let domain = $0.domain.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "."))
            return (domain == "chaoxing.com" || domain.hasSuffix(".chaoxing.com")) &&
                ["UID", "_uid"].contains($0.name) && !$0.value.isEmpty && ($0.expiresDate ?? .distantFuture) > Date()
        }.map(\.value))
        return ids.count == 1 ? ids.first : nil
    }

    func restore() async {
        guard !busy else { return }
        let token = generation
        let cookies = await store.httpCookieStore.allCookies()
        guard token == generation, !busy else { return }
        hasRestored = true
        let owner = account(cookies)
        showCache(owner: owner)
        restoreCourses(owner: owner)
    }

    private func showCache(owner: String?) {
        activeOwner = owner
        signedIn = owner != nil
        items = []; hasSnapshot = false; status = ""
        guard let owner, FileManager.default.fileExists(atPath: file.path) else { return }
        do {
            let cached = try JSONDecoder().decode(NoticeCache.self, from: Data(contentsOf: file))
            guard cached.owner == owner else { return }
            items = cached.items; hasSnapshot = true
            status = cached.partial ? "上次只读取到部分通知" : ""
        } catch { status = "上次通知缓存读取失败" }
    }

    func changeAccount() async throws {
        LearningBackground.cancel()
        UserDefaults.standard.removeObject(forKey: "learning.backgroundRefresh")
        UserDefaults.standard.removeObject(forKey: "learning.backgroundCursor")
        generation = UUID()
        busy = true
        defer { busy = false }
        showCache(owner: nil)
        restoreCourses(owner: nil)
        await store.removeData(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(), modifiedSince: .distantPast)
        for cache in [file, coursesFile, assignmentFile] where FileManager.default.fileExists(atPath: cache.path) {
            try FileManager.default.removeItem(at: cache)
        }
    }

    func refresh() async {
        guard !busy else { return }
        busy = true
        let token = UUID()
        generation = token
        defer { if generation == token { busy = false } }
        let cookies = await store.httpCookieStore.allCookies()
        guard token == generation else { return }
        let owner = account(cookies)
        showCache(owner: owner)
        restoreCourses(owner: owner)
        guard let owner else { status = "请先完成学习通登录"; return }
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        for cookie in cookies { config.httpCookieStorage?.setCookie(cookie) }
        let client = URLSession(configuration: config)
        defer { client.invalidateAndCancel() }
        var result: [CampusNotice] = []
        var cursor = ""
        var partial = false
        for i in 0..<3 {
            do {
                if i > 0 { try await Task.sleep(nanoseconds: 450_000_000) }
                guard generation == token else { return }
                let page = try await fetchPage(client, cursor: cursor)
                result += page.items
                if !page.items.contains(where: \.unread) || page.cursor.isEmpty || page.cursor == cursor { break }
                cursor = page.cursor
            } catch {
                guard generation == token else { return }
                if i == 0 { status = hasSnapshot ? "刷新失败，显示上次通知" : "通知读取失败，请检查登录状态或网络"; return }
                partial = true
                break
            }
        }
        guard token == generation else { return }
        if partial && result.count < items.count { status = "后续页读取失败，保留上次通知"; return }
        items = result.filter(\.unread) + result.filter { !$0.unread }
        hasSnapshot = true
        status = partial ? "仅取得部分通知" : ""
        do { try JSONEncoder().encode(NoticeCache(owner: owner, items: items, partial: partial)).write(to: file, options: [.atomic, .completeFileProtection]) }
        catch { status = "已读取通知，但无法保存离线副本" }
    }

    func refreshCourses() async {
        guard !busy else { return }
        busy = true
        let token = UUID()
        generation = token
        defer { if generation == token { busy = false } }
        let cookies = await store.httpCookieStore.allCookies()
        guard token == generation else { return }
        let owner = account(cookies)
        if activeOwner != owner { showCache(owner: owner) }
        restoreCourses(owner: owner)
        guard let owner else { coursesStatus = "请先从学习通卡片登录"; return }
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        for cookie in cookies { config.httpCookieStorage?.setCookie(cookie) }
        let client = URLSession(configuration: config)
        defer { client.invalidateAndCancel() }
        do {
            let url = URL(string: "https://mooc1-api.chaoxing.com/mycourse/backclazzdata?view=json&rss=1")!
            var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 15)
            request.setValue("https://i.chaoxing.com/", forHTTPHeaderField: "Referer")
            request.setValue("application/json", forHTTPHeaderField: "Accept")
            func fetch(_ request: URLRequest) async throws -> Data {
                let (data, response) = try await client.data(for: request)
                guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
                return data
            }
            var channel: [LearningCourse]?
            do { channel = try LearningCourse.parse(await fetch(request)) }
            catch { try Task.checkCancellation() }
            guard token == generation else { return }
            var secondary: [LearningCourse]?
            do {
                try await Task.sleep(for: .milliseconds(450))
                guard token == generation else { return }
                var html = URLRequest(url: URL(string: "https://mooc1.chaoxing.com/visit/courselistdata")!,
                                      cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 15)
                html.httpMethod = "POST"
                html.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
                html.setValue("https://i.chaoxing.com/", forHTTPHeaderField: "Referer")
                html.httpBody = Data("courseType=1&courseFolderId=0&baseEducation=0&superstarClass=0".utf8)
                secondary = try LearningCourse.parseHTML(await fetch(html))
            } catch { try Task.checkCancellation() }
            guard channel != nil || secondary != nil else { throw URLError(.cannotParseResponse) }
            var seen = Set<String>()
            let pulled = ((channel ?? []) + (secondary ?? [])).filter { seen.insert($0.id).inserted }
            guard token == generation else { return }
            if pulled.isEmpty, let courses, !courses.isEmpty {
                coursesStatus = "接口返回空列表，已保留上次课程"
                return
            }
            let complete = channel != nil && secondary != nil
            // While one source is unavailable, retain same-account entries that may only exist there.
            let merged = complete ? pulled : pulled + (courses ?? []).filter { seen.insert($0.id).inserted }
            courses = merged
            if !complete { coursesStatus = "只读到一个课程来源，已合并已有课程" }
            do {
                try JSONEncoder().encode(LearningCourseCache(owner: owner, courses: merged))
                    .write(to: coursesFile, options: [.atomic, .completeFileProtection])
            } catch { coursesStatus = "已读取课程，但无法保存离线副本" }
        } catch {
            guard token == generation else { return }
            coursesStatus = courses == nil ? "课程读取失败，请检查登录状态或网络" : "刷新失败，显示上次课程"
        }
    }

    func refreshInBackground() async {
        guard UserDefaults.standard.bool(forKey: "learning.backgroundRefresh"), !Task.isCancelled else { return }
        await restore()
        guard signedIn, !Task.isCancelled else { return }
        LearningBackground.schedule()
        await refresh()
        guard signedIn, !Task.isCancelled,
              UserDefaults.standard.bool(forKey: "learning.backgroundRefresh") else { return }
        let active = (courses ?? []).filter { !$0.retired }
        guard !active.isEmpty else { return }
        let cursor = max(0, UserDefaults.standard.integer(forKey: "learning.backgroundCursor")) % active.count
        UserDefaults.standard.set((cursor + 1) % active.count, forKey: "learning.backgroundCursor")
        await refreshAssignments(for: active[cursor])
    }

    func refreshAssignments(for course: LearningCourse? = nil) async {
        guard !busy else { return }
        busy = true
        let token = UUID()
        generation = token
        defer { if generation == token { busy = false } }
        let cookies = await store.httpCookieStore.allCookies()
        guard generation == token else { return }
        let owner = account(cookies)
        if activeOwner != owner { showCache(owner: owner); restoreCourses(owner: owner) }
        let targets: [LearningCourse]
        if let course {
            targets = (courses ?? []).filter { $0.id == course.id }
        } else {
            targets = (courses ?? []).filter { !$0.retired }
        }
        guard let owner, !targets.isEmpty else {
            assignmentStatus = "请先同步当前账号的学习通课程"
            return
        }
        assignmentStatus = ""
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        for cookie in cookies { config.httpCookieStorage?.setCookie(cookie) }
        let client = URLSession(configuration: config)
        defer { client.invalidateAndCancel() }
        var next = assignments
        var succeeded = 0
        for (index, target) in targets.enumerated() {
            guard generation == token, !Task.isCancelled else { return }
            if targets.count > 1 { assignmentStatus = "正在读取第 \(index + 1)/\(targets.count) 门课程" }
            do {
                if index > 0 { try await Task.sleep(for: .milliseconds(550)) }
                guard generation == token else { return }
                next[target.id] = try await LearningAssignmentReader.fetch(target, client: client)
                succeeded += 1
            } catch {
                if Task.isCancelled { return }
            }
        }
        guard generation == token else { return }
        if succeeded == 0 {
            assignmentStatus = course.flatMap { assignments[$0.id] } != nil || (course == nil && !assignments.isEmpty)
                ? "刷新失败，保留已有作业" : "作业读取失败，请检查登录或网络"
            return
        }
        let failed = targets.count - succeeded
        assignmentStatus = failed == 0 ? "" : "\(failed) 门课程读取失败，已保留已有作业"
        assignments = next
        do {
            try JSONEncoder().encode(LearningAssignmentCache(owner: owner, courses: next))
                .write(to: assignmentFile, options: [.atomic, .completeFileProtection])
        } catch {
            assignmentStatus += (assignmentStatus.isEmpty ? "" : "。") + "无法保存本次作业离线副本"
        }
    }

    private func fetchPage(_ client: URLSession, cursor: String) async throws -> NoticePage {
        for post in [false, true] {
            var parts = URLComponents()
            parts.scheme = "https"; parts.host = "notice.chaoxing.com"
            parts.path = post ? "/pc/notice/getNoticeList" : "/apis/other/getNoticeList"
            var params = [URLQueryItem(name: "type", value: "2"), URLQueryItem(name: "pageSize", value: "20")]
            if post {
                params += [.init(name: "notice_type", value: "0"), .init(name: "lastValue", value: cursor), .init(name: "sort", value: "0")]
            } else {
                params.append(.init(name: "crossOrigin", value: "true"))
                if !cursor.isEmpty { params.append(.init(name: "lastGetId", value: cursor)) }
                parts.queryItems = params
            }
            guard let url = parts.url else { throw URLError(.badURL) }
            var request = URLRequest(url: url)
            if post {
                var form = URLComponents(); form.queryItems = params
                request.httpMethod = "POST"
                request.httpBody = Data((form.percentEncodedQuery ?? "").replacingOccurrences(of: "+", with: "%2B").utf8)
                request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
            }
            let response: (Data, URLResponse)
            do { response = try await client.data(for: request) }
            catch { if post || Task.isCancelled { throw error }; continue }
            guard (response.1 as? HTTPURLResponse)?.statusCode == 200,
                  response.0.first(where: { ![9,10,13,32].contains($0) }) == 123 else { continue }
            return try NoticePage(data: response.0)
        }
        throw URLError(.badServerResponse)
    }
}

private struct LearningLogin: UIViewRepresentable {
    let store: WKWebsiteDataStore
    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration(); config.websiteDataStore = store
        let view = WKWebView(frame: .zero, configuration: config)
        view.load(URLRequest(url: URL(string: "https://passport2.chaoxing.com/login?fid=&refer=https%3A%2F%2Fi.chaoxing.com")!))
        return view
    }
    func updateUIView(_ view: WKWebView, context: Context) {}
}

struct LearningCard: View {
    @ObservedObject var session: NoticeSession
    @State private var login = false
    @State private var switchError = ""
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Button {
                if session.signedIn { Task { await session.refresh() } } else { login = true }
            } label: {
                HStack {
                    Label("超星学习通", systemImage: "graduationcap.fill"); Spacer()
                    if session.busy { ProgressView() }
                    else { Text(session.signedIn ? "同步通知" : "登录").font(.subheadline) }
                }
            }.disabled(session.busy).contextMenu {
                Button("切换学习通账号") {
                    Task {
                        do { try await session.changeAccount(); switchError = ""; login = true }
                        catch { switchError = "清理旧账号缓存失败" }
                    }
                }
            }
            if !switchError.isEmpty { Text(switchError).font(.caption) }
            if !session.status.isEmpty { Text(session.status).font(.caption) }
            NavigationLink {
                List {
                    Button("刷新学习通课程") { Task { await session.refreshCourses() } }.disabled(session.busy)
                    if session.busy { ProgressView("正在读取学习通数据") }
                    if !session.coursesStatus.isEmpty { Text(session.coursesStatus).foregroundStyle(.secondary) }
                    if let courses = session.courses {
                        if courses.isEmpty { Text("课程接口返回空列表").foregroundStyle(.secondary) }
                        ForEach(courses) { course in
                            NavigationLink {
                                LearningAssignmentsScreen(session: session, course: course)
                            } label: {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(course.name).font(.headline)
                                    if !course.teacher.isEmpty { Text(course.teacher).foregroundStyle(.secondary) }
                                    if course.retired { Text("已归档").font(.caption).foregroundStyle(.secondary) }
                                }
                            }
                        }
                    } else if !session.signedIn {
                        Text("请先从学习通卡片登录").foregroundStyle(.secondary)
                    }
                }.navigationTitle("学习通课程")
            } label: {
                HStack { Text("查看课程"); Spacer(); Image(systemName: "chevron.right") }
            }
            NavigationLink {
                LearningAssignmentsScreen(session: session, course: nil)
            } label: {
                HStack {
                    Text("全部作业"); Spacer()
                    if let count = session.pendingWorkCount { Text("\(count) 项待提交").font(.caption).foregroundStyle(.secondary) }
                    Image(systemName: "chevron.right")
                }
            }
            NavigationLink {
                List {
                    if !session.status.isEmpty { Text(session.status) }
                    if session.items.isEmpty {
                        Text(session.hasSnapshot ? "没有通知" : (session.signedIn ? "尚未同步通知" : "登录学习通后可同步通知"))
                    }
                    ForEach(session.items.indices, id: \.self) { i in
                        let n = session.items[i]
                        DisclosureGroup {
                            Text(n.summary.isEmpty ? "暂无摘要" : n.summary)
                        } label: {
                            VStack(alignment: .leading) {
                                Text((n.unread ? "未读 · " : "") + (n.title.isEmpty ? "通知" : n.title))
                                Text([n.sender,n.time].filter { !$0.isEmpty }.joined(separator: " · ")).font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                }.navigationTitle("学习通通知")
            } label: {
                HStack { Text("查看通知"); Spacer(); if session.hasSnapshot { Text("\(session.items.filter(\.unread).count) 条未读") }; Image(systemName: "chevron.right") }
            }
        }.panel().task { await session.restore() }
        .sheet(isPresented: $login) {
            NavigationStack {
                LearningLogin(store: session.store).navigationTitle("登录学习通").navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) { Button("返回") { login = false } }
                        ToolbarItem(placement: .confirmationAction) { Button("完成登录") { login = false; Task { await session.refresh() } } }
                    }
            }
        }
    }
}

private struct LearningCourseCache: Codable {
    let owner: String
    let courses: [LearningCourse]
}

struct LearningCourse: Codable, Identifiable {
    let courseID: String
    let classID: String
    let name: String
    let teacher: String
    let retired: Bool
    let cpi: String?
    var id: String { courseID + ":" + classID }

    static func parse(_ data: Data) throws -> [Self] {
        func field(_ value: Any?) -> String {
            guard let value, !(value is NSNull) else { return "" }
            return String(describing: value).trimmingCharacters(in: .whitespacesAndNewlines)
        }
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              field(root["result"]) == "1", let channels = root["channelList"] as? [[String: Any]] else {
            throw URLError(.cannotParseResponse)
        }
        var seen = Set<String>()
        let courses = channels.flatMap { channel -> [Self] in
            guard let content = channel["content"] as? [String: Any],
                  let rawCourses = (content["course"] as? [String: Any])?["data"] as? [[String: Any]] else { return [] }
            let classID = field(content["id"])
            guard let classNumber = Int64(classID), classNumber > 0 else { return [] }
            return rawCourses.compactMap { row in
                let courseID = field(row["id"])
                let name = field(row["name"])
                guard let courseNumber = Int64(courseID), courseNumber > 0, !name.isEmpty else { return nil }
                let course = Self(courseID: courseID, classID: classID, name: name,
                                  teacher: field(row["teacherfactor"]), retired: (Int(field(content["isretire"])) ?? 0) != 0, cpi: field(content["cpi"]))
                return seen.insert(course.id).inserted ? course : nil
            }
        }
        guard channels.isEmpty || !courses.isEmpty else { throw URLError(.cannotParseResponse) }
        return courses
    }
    static func parseHTML(_ data: Data) throws -> [Self] {
        guard let html = String(data: data, encoding: .utf8) else { throw URLError(.cannotDecodeContentData) }
        let anchors = try NSRegularExpression(pattern: #"<a\b[^>]*?\bhref\s*=\s*(['"])([^'"]*stucoursemiddle[^'"]*)\1[^>]*>([\s\S]*?)</a\s*>"#,
                                              options: [.caseInsensitive])
        let decoded = (html as NSString)
        let base = URL(string: "https://mooc1.chaoxing.com")!
        let courses: [Self] = anchors.matches(in: html, range: NSRange(location: 0, length: decoded.length)).compactMap { match in
            let href = decoded.substring(with: match.range(at: 2)).replacingOccurrences(of: "&amp;", with: "&")
            guard let url = URL(string: href, relativeTo: base)?.absoluteURL,
                  url.scheme == "https", url.host == base.host,
                  let items = URLComponents(url: url, resolvingAgainstBaseURL: true)?.queryItems else { return nil }
            let courseID = items.first { $0.name.lowercased() == "courseid" }?.value ?? ""
            let classID = items.first { ["clazzid", "classid"].contains($0.name.lowercased()) }?.value ?? ""
            guard let course = Int64(courseID), course > 0, let section = Int64(classID), section > 0 else { return nil }
            let name = decoded.substring(with: match.range(at: 3))
                .replacingOccurrences(of: "<[^>]*>", with: "", options: .regularExpression)
                .replacingOccurrences(of: "&nbsp;", with: " ")
                .replacingOccurrences(of: "&amp;", with: "&")
                .trimmingCharacters(in: .whitespacesAndNewlines)
            guard !name.isEmpty else { return nil }
            return Self(courseID: courseID, classID: classID, name: name, teacher: "", retired: false, cpi: items.first { $0.name.lowercased() == "cpi" }?.value)
        }
        guard !courses.isEmpty else { throw URLError(.cannotParseResponse) }
        return courses
    }

}

enum LearningBackground {
    static let identifier = "com.bistu.allthebistu.ios.learning-refresh"

    static func schedule() {
        BGTaskScheduler.shared.getPendingTaskRequests { queued in
            guard UserDefaults.standard.bool(forKey: "learning.backgroundRefresh"),
                  !queued.contains(where: { $0.identifier == identifier }) else { return }
            let request = BGAppRefreshTaskRequest(identifier: identifier)
            request.earliestBeginDate = Date(timeIntervalSinceNow: 3 * 3600)
            do { try BGTaskScheduler.shared.submit(request) }
            catch { NSLog("Unable to schedule learning background refresh: %@", (error as NSError).domain) }
        }
    }

    static func cancel() {
        BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: identifier)
    }
}
