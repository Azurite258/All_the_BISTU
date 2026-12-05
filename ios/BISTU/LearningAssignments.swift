import SwiftUI
import CryptoKit
import libxml2
import WebKit

struct LearningAssignment: Codable, Identifiable, Equatable {
    let id: String
    let title: String
    let status: String
    let remaining: String
    let due: Date?
    let detailURL: URL?
    var isPending: Bool { ["未交", "未提交", "待提交"].contains(status) }

    static func detailLink(_ raw: String) -> URL? {
        let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        let base = URL(string: "https://mooc1.chaoxing.com")!
        guard !value.isEmpty,
              let url = URL(string: value, relativeTo: base)?.absoluteURL,
              (value.hasPrefix("/") || value.lowercased().hasPrefix("https://")),
              canOpen(url) else { return nil }
        return url
    }

    static func canOpen(_ url: URL) -> Bool {
        guard url.scheme?.lowercased() == "https", url.user == nil, url.password == nil,
              url.port == nil || url.port == 443, let host = url.host?.lowercased(),
              ["mooc1.chaoxing.com", "mooc1-api.chaoxing.com", "mooc2-ans.chaoxing.com"].contains(host) else { return false }
        return url.path.lowercased().contains("/work/")
    }

    static func estimatedDue(_ text: String, from now: Date) -> Date? {
        guard text.contains("剩余") else { return nil }
        let units: [(String, Double)] = [("天", 86400), ("小时", 3600), ("分钟", 60), ("秒", 1)]
        let seconds = units.reduce(0.0) { sum, unit in
            guard let match = text.range(of: "[0-9]+\\s*" + unit.0, options: .regularExpression),
                  let amount = Double(text[match].prefix(while: \.isNumber)) else { return sum }
            return sum + amount * unit.1
        }
        guard seconds > 0, seconds <= 366 * 86400 else { return nil }
        return now.addingTimeInterval(seconds)
    }
}

struct LearningAssignmentCache: Codable {
    let owner: String
    let courses: [String: [LearningAssignment]]
}

enum LearningAssignmentReader {
    private static let primary = "mooc1.chaoxing.com"
    private static let secondary = "mooc2-ans.chaoxing.com"

    static func fetch(_ course: LearningCourse, client: URLSession) async throws -> [LearningAssignment] {
        let identifiers = [
            URLQueryItem(name: "courseId", value: course.courseID),
            URLQueryItem(name: "classId", value: course.classID),
            URLQueryItem(name: "cpi", value: course.cpi.flatMap { Int64($0) }.map(String.init) ?? "0")
        ]
        var requested = false
        func request(_ host: String, _ path: String, _ fields: [URLQueryItem]) async throws -> Data {
            try Task.checkCancellation()
            if requested { try await Task.sleep(for: .milliseconds(450)) }
            requested = true
            var url = URLComponents()
            url.scheme = "https"
            url.host = host
            url.path = path
            url.queryItems = fields
            guard let endpoint = url.url else { throw URLError(.badURL) }
            var request = URLRequest(url: endpoint, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 12)
            request.setValue("https://i.chaoxing.com/", forHTTPHeaderField: "Referer")
            let (data, response) = try await client.data(for: request)
            guard let http = response as? HTTPURLResponse, http.statusCode == 200,
                  http.url?.host == host else { throw URLError(.badServerResponse) }
            return data
        }

        let courseFields = [
            URLQueryItem(name: "courseid", value: course.courseID),
            URLQueryItem(name: "clazzid", value: course.classID), identifiers[2],
            .init(name: "vc", value: "1"), .init(name: "ismooc2", value: "1"), .init(name: "v", value: "2")
        ]
        var tokens: (work: String, student: String?)?
        for host in [primary, secondary] {
            do {
                let data = try await request(host, "/visit/stucoursemiddle", courseFields)
                if let html = String(data: data, encoding: .utf8), let parsed = parseTokens(html) {
                    tokens = parsed
                    break
                }
            } catch { try Task.checkCancellation() }
        }
        guard let tokens else { throw URLError(.cannotParseResponse) }
        let endpoints = [(primary, "/mooc-ans/mooc2/work/list"), (primary, "/mooc2/work/list"), (secondary, "/mooc2/work/list")]
        var result: [LearningAssignment] = []
        var seen = Set<String>()
        var page = 1
        var total = 1
        var preferred: Int?
        while page <= total {
            let now = Date()
            var fields = identifiers + [
                .init(name: "ut", value: "s"), .init(name: "enc", value: tokens.work),
                .init(name: "t", value: String(Int64(now.timeIntervalSince1970 * 1000))),
                .init(name: "isdisplaytable", value: "2"), .init(name: "pageNum", value: String(page))
            ]
            if let student = tokens.student { fields.append(.init(name: "stuenc", value: student)) }
            var found: (items: [LearningAssignment], total: Int)?
            let order = if let preferred { [preferred] + endpoints.indices.filter { $0 != preferred } }
                        else { Array(endpoints.indices) }
            for index in order {
                let (host, path) = endpoints[index]
                do {
                    let data = try await request(host, path, fields)
                    let parsed = try parsePage(data, courseID: course.id, now: now)
                    if page > 1 && parsed.items.isEmpty { continue }
                    found = parsed
                    preferred = index
                    break
                } catch { try Task.checkCancellation() }
            }
            guard let found, found.total <= 20 else { throw URLError(.cannotParseResponse) }
            let unseen = found.items.filter { seen.insert($0.id).inserted }
            if page > 1 && unseen.isEmpty { throw URLError(.cannotParseResponse) }
            result += unseen
            total = max(total, found.total)
            page += 1
        }
        return result
    }

    static func parseTokens(_ html: String) -> (work: String, student: String?)? {
        func match(_ patterns: [String]) -> String? {
            for pattern in patterns {
                if let regex = try? NSRegularExpression(pattern: pattern, options: .caseInsensitive),
                   let result = regex.firstMatch(in: html, range: NSRange(html.startIndex..., in: html)),
                   let range = Range(result.range(at: 1), in: html) {
                    return String(html[range])
                }
            }
            return nil
        }
        func patterns(for field: String) -> [String] {
            [
                #"id\s*=\s*["']"# + field + #"["'][^>]*?value\s*=\s*["']([a-f0-9]{32})["']"#,
                #"value\s*=\s*["']([a-f0-9]{32})["'][^>]*?id\s*=\s*["']"# + field + #"["']"#,
                field + #"\s*[:=]\s*["']([a-f0-9]{32})["']"#
            ]
        }
        guard let work = match(patterns(for: "workEnc")) else { return nil }
        return (work, match(patterns(for: "stuenc") + [#"[?&]stuenc=([a-f0-9]{32})"#]))
    }

    static func parsePage(_ data: Data, courseID: String, now: Date) throws -> (items: [LearningAssignment], total: Int) {
        let options = HTML_PARSE_NONET.rawValue | HTML_PARSE_NOERROR.rawValue | HTML_PARSE_NOWARNING.rawValue
        guard !data.isEmpty, data.count <= 3 * 1024 * 1024,
              let document = data.withUnsafeBytes({ buffer in
                  htmlReadMemory(buffer.bindMemory(to: CChar.self).baseAddress, Int32(buffer.count), nil, "UTF-8", Int32(options))
              }) else { throw URLError(.cannotParseResponse) }
        defer { xmlFreeDoc(document) }
        guard let context = xmlXPathNewContext(document) else { throw URLError(.cannotParseResponse) }
        defer { xmlXPathFreeContext(context) }

        func select(_ xpath: String, node: xmlNodePtr? = nil) -> [xmlNodePtr] {
            context.pointee.node = node
            guard let query = xpath.withCString({ source in
                source.withMemoryRebound(to: xmlChar.self, capacity: xpath.utf8.count + 1) {
                    xmlXPathEvalExpression($0, context)
                }
            }) else { return [] }
            defer { xmlXPathFreeObject(query) }
            guard let nodes = query.pointee.nodesetval, let table = nodes.pointee.nodeTab, nodes.pointee.nodeNr > 0 else { return [] }
            return (0..<Int(nodes.pointee.nodeNr)).compactMap { table[$0] }
        }

        func text(_ node: xmlNodePtr?) -> String {
            guard let node, let value = xmlNodeGetContent(node) else { return "" }
            defer { xmlFree(value) }
            return String(cString: value).split(whereSeparator: \.isWhitespace).joined(separator: " ")
        }

        func inClass(_ name: String) -> String {
            "contains(concat(' ', normalize-space(@class), ' '), ' " + name + " ')"
        }

        let rows = select("//li[@data]")
        let items = rows.compactMap { row -> LearningAssignment? in
            let rawLink = text(select("./@data", node: row).first)
            let aria = String(text(select("./@aria-label", node: row).first).split(separator: ";").first ?? "")
            let title = [
                text(select(".//*[" + inClass("overHidden2") + "]", node: row).first),
                text(select(".//*[" + inClass("right-content") + "]//p", node: row).first),
                aria
            ].first { !$0.isEmpty } ?? ""
            guard !title.isEmpty, !rawLink.isEmpty else { return nil }
            let status = text(select(".//*[" + inClass("status") + "]", node: row).first)
            let remaining = text(select(".//*[" + inClass("time") + "]", node: row).first)
            let id = SHA256.hash(data: Data((courseID + ":" + rawLink).utf8)).map { String(format: "%02x", $0) }.joined()
            return LearningAssignment(id: id, title: title, status: status, remaining: remaining,
                                      due: LearningAssignment.estimatedDue(remaining, from: now), detailURL: LearningAssignment.detailLink(rawLink))
        }
        if rows.isEmpty {
            let body = text(select("//body").first)
            guard body.contains("暂无作业") || body.contains("暂无内容") else { throw URLError(.cannotParseResponse) }
            return ([], 1)
        }
        guard items.count == rows.count else { throw URLError(.cannotParseResponse) }
        let pages = select("//*[@id='page']//li").compactMap { Int(text($0)) }.max() ?? 1
        return (items, max(1, pages))
    }
}

struct LearningAssignmentsScreen: View {
    @ObservedObject var session: NoticeSession
    let course: LearningCourse?
    @State private var pendingOnly = false

    private struct CourseWork: Identifiable {
        let course: LearningCourse
        let assignment: LearningAssignment
        var id: String { assignment.id }
    }

    private var work: [CourseWork] {
        let courses = course.map { [$0] } ?? (session.courses ?? []).filter { !$0.retired }
        return courses.flatMap { course in
            (session.assignments[course.id] ?? []).map { CourseWork(course: course, assignment: $0) }
        }
    }

    private enum Group: String, CaseIterable {
        case past = "已过截止", today = "今天", tomorrow = "明天", week = "本周", later = "更晚", unknown = "无已知截止"
        static func forDate(_ due: Date?, now: Date) -> Self {
            guard let due else { return .unknown }
            if due <= now { return .past }
            let calendar = ReminderCandidate.campusCalendar
            if calendar.isDate(due, inSameDayAs: now) { return .today }
            if let tomorrow = calendar.date(byAdding: .day, value: 1, to: now),
               calendar.isDate(due, inSameDayAs: tomorrow) { return .tomorrow }
            var mondayCalendar = calendar
            mondayCalendar.firstWeekday = 2
            return mondayCalendar.dateInterval(of: .weekOfYear, for: now)?.contains(due) == true ? .week : .later
        }
    }

    var body: some View {
        TimelineView(.everyMinute) { context in
            List {
                Section {
                    Button(course == nil ? "同步在读课程作业" : "读取本课程作业") {
                        Task { await session.refreshAssignments(for: course) }
                    }.disabled(session.busy)
                    Toggle("仅待提交", isOn: $pendingOnly)
                    if session.busy { ProgressView("正在读取学习通数据") }
                    if !session.assignmentStatus.isEmpty { Text(session.assignmentStatus).font(.footnote).foregroundStyle(.secondary) }
                    if let course, let items = session.assignments[course.id], items.isEmpty { Text("暂无作业") }
                    if course == nil, session.courses == nil { Text("请先在学习通卡片的「查看课程」中同步课程。") }
                }
                let items = work.filter { !pendingOnly || $0.assignment.isPending }
                ForEach(Group.allCases, id: \.self) { group in
                    let groupItems = items.filter { Group.forDate($0.assignment.due, now: context.date) == group }
                        .sorted { ($0.assignment.due ?? .distantFuture) < ($1.assignment.due ?? .distantFuture) }
                    if !groupItems.isEmpty {
                        Section(group.rawValue) {
                            ForEach(groupItems) { entry in
                                let item = entry.assignment
                                if let url = item.detailURL, session.signedIn {
                                    NavigationLink {
                                        LearningAssignmentDetail(url: url, store: session.store).navigationTitle(item.title)
                                    } label: { row(item, courseName: entry.course.name) }
                                } else { row(item, courseName: entry.course.name) }
                            }
                        }
                    }
                }
            }
        }.navigationTitle(course?.name ?? "学习通作业")
    }
    private func row(_ item: LearningAssignment, courseName: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(item.title).font(.headline)
            if course == nil { Text(courseName).font(.caption).foregroundStyle(.secondary) }
            if !item.status.isEmpty { Text(item.status).font(.subheadline).foregroundStyle(.secondary) }
            if let due = item.due {
                Text("预计截止 " + due.formatted(date: .abbreviated, time: .shortened))
                    .font(.caption).foregroundStyle(.secondary)
            } else if !item.remaining.isEmpty {
                Text(item.remaining).font(.caption).foregroundStyle(.secondary)
            }
        }
    }

}

private struct LearningAssignmentDetail: View {
    let url: URL
    let store: WKWebsiteDataStore
    @State private var failure = ""

    var body: some View {
        VStack(spacing: 0) {
            Text(failure.isEmpty ? "学习通作业 · 只读" : failure)
                .font(.footnote).foregroundStyle(.secondary).padding(8)
            ReadOnlyAssignmentWeb(url: url, store: store, failure: $failure)
        }.navigationBarTitleDisplayMode(.inline)
    }
}

private struct ReadOnlyAssignmentWeb: UIViewRepresentable {
    let url: URL
    let store: WKWebsiteDataStore
    @Binding var failure: String

    func makeCoordinator() -> Coordinator { Coordinator(failure: $failure) }

    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = store
        configuration.defaultWebpagePreferences.allowsContentJavaScript = false
        let web = WKWebView(frame: .zero, configuration: configuration)
        web.navigationDelegate = context.coordinator
        var request = URLRequest(url: url)
        request.setValue("https://i.chaoxing.com/", forHTTPHeaderField: "Referer")
        web.load(request)
        return web
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    final class Coordinator: NSObject, WKNavigationDelegate {
        @Binding private var failure: String
        init(failure: Binding<String>) { _failure = failure }

        func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction,
                     decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            guard action.navigationType == .other, action.request.httpMethod == "GET",
                  let url = action.request.url, LearningAssignment.canOpen(url),
                  action.targetFrame?.isMainFrame == true else {
                failure = "该跳转超出作业只读页面。请确认学习通仍处于登录状态。"
                decisionHandler(.cancel)
                return
            }
            decisionHandler(.allow)
        }

        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
            if (error as NSError).code != NSURLErrorCancelled { failure = "作业详情加载失败，请稍后重试。" }
        }
    }
}
