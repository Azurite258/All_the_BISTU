import SwiftUI
import WebKit

@MainActor
final class PortalSession: NSObject, ObservableObject, URLSessionTaskDelegate {
    nonisolated static let host = "info.bistu.edu.cn"
    static let loginURL = URL(string: "https://info.bistu.edu.cn/manage/common/cas_login/1?to_bind=0&redirect=https%3A%2F%2Finfo.bistu.edu.cn")!
    @Published var snapshot: CardSnapshot?
    @Published var failure = ""
    @Published var busy = false
    private(set) var store = WKWebsiteDataStore.nonPersistent()
    private var task: Task<Void, Never>?

    func disconnect() {
        task?.cancel()
        snapshot = nil
        busy = false
        failure = ""
        store = .nonPersistent()
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                                newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    func refresh() { readCards(previous: nil) }

    func loadMore() {
        guard let snapshot, snapshot.hasMore else { return }
        readCards(previous: snapshot)
    }

    private func readCards(previous: CardSnapshot?) {
        guard !busy else { return }
        busy = true
        failure = ""
        let activeStore = store
        task = Task {
            defer { if activeStore === store { busy = false } }
            do {
                let cookies = await activeStore.httpCookieStore.allCookies()
                let config = URLSessionConfiguration.ephemeral
                config.urlCache = nil
                for cookie in cookies { config.httpCookieStorage?.setCookie(cookie) }
                let client = URLSession(configuration: config, delegate: self, delegateQueue: nil)
                defer { client.invalidateAndCancel() }
                func get(_ path: String, _ query: [URLQueryItem] = []) async throws -> Data {
                    var url = URLComponents()
                    url.scheme = "https"; url.host = Self.host; url.path = path
                    url.queryItems = query.isEmpty ? nil : query
                    guard let endpoint = url.url else { throw CardError.response }
                    let (data, response) = try await client.data(from: endpoint)
                    guard let http = response as? HTTPURLResponse else { throw CardError.response }
                    if (300...399).contains(http.statusCode) || [401,403].contains(http.statusCode) { throw CardError.session }
                    guard http.statusCode == 200 else { throw URLError(.badServerResponse) }
                    return data
                }
                let recordsPath = "/bistu/frontend/oa/card_records"
                func getRecords(_ page: Int) async throws -> Data {
                    try await get(recordsPath, [.init(name: "page", value: String(page)), .init(name: "pageSize", value: "30")])
                }
                let fresh: CardSnapshot
                if let previous {
                    fresh = try previous.appendingPage(await getRecords(previous.currentPage + 1))
                } else {
                    let items = try await get("/personal/frontend/data/items", [.init(name: "type", value: "personal_data")])
                    guard let id = CardSnapshot.cardID(try CardSnapshot.body(items)) else { throw CardError.missingCard }
                    let detail = try await get("/personal/frontend/data/detail", [.init(name: "id", value: id)])
                    fresh = try CardSnapshot(detail: detail, records: await getRecords(1))
                }
                if activeStore === store { snapshot = fresh }
            } catch { if activeStore === store { failure = error.localizedDescription } }
        }
    }
}

struct PortalLogin: UIViewRepresentable {
    let store: WKWebsiteDataStore
    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = store
        let web = WKWebView(frame: .zero, configuration: config)
        web.load(URLRequest(url: PortalSession.loginURL))
        return web
    }
    func updateUIView(_ web: WKWebView, context: Context) {}
}

struct LifeScreen: View {
    @ObservedObject var session: PortalSession
    @ObservedObject var academic: AcademicSession
    let currentWeek: Int?
    @State private var login = false
    private func money(_ cents: Int) -> String { String(format: "¥%.2f", Double(cents)/100) }
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                VStack(alignment: .leading, spacing: 10) {
                    Label("校园一卡通", systemImage: "creditcard.fill").font(.headline)
                    Text("本月消费").font(.caption)
                    Text(session.snapshot.map { money($0.monthSpent) } ?? "—").font(.largeTitle.bold())
                    if session.busy { ProgressView("正在读取门户数据") }
                    else if session.snapshot != nil {
                        HStack { Button("刷新", action: session.refresh); Spacer(); Button("退出门户", action: session.disconnect) }
                    }
                    if session.snapshot == nil || !session.failure.isEmpty {
                        Button("登录信息门户") { session.disconnect(); login = true }.disabled(session.busy)
                    }
                }.panel()
                if !session.failure.isEmpty { Text(session.failure).foregroundStyle(.secondary).panel() }
                if let snapshot = session.snapshot {
                    let entries = snapshot.entries
                    if let topUp = snapshot.networkTopUp {
                        LabeledContent(snapshot.hasMore ? "网费充值（已加载流水）" : "网费充值（本月流水）", value: money(topUp)).panel()
                    }
                    Text("交易明细 · 已加载 \(snapshot.currentPage)/\(snapshot.lastPage) 页").font(.headline)
                    if entries.isEmpty { Text("门户未返回交易记录").panel() }
                    ForEach(entries.indices, id: \.self) { i in
                        let entry = entries[i]
                        VStack(alignment: .leading, spacing: 6) {
                            HStack { Text(entry.merchant); Spacer(); Text((entry.direction.map { $0 > 0 ? "+" : "−" } ?? "") + money(entry.cents)) }
                            Text(entry.time + " · 交易后余额 " + money(entry.balance)).font(.caption).foregroundStyle(.secondary)
                        }.panel()
                    }
                    if snapshot.hasMore {
                        Button("加载更多流水", action: session.loadMore).disabled(session.busy).panel()
                    }
                }
                LibraryAvailabilityCard()
                NavigationLink {
                    RoomAvailabilityScreen(academic: academic, currentWeek: currentWeek)
                } label: {
                    HStack { Label("空教室", systemImage: "door.left.hand.open"); Spacer(); Image(systemName: "chevron.right") }
                }.panel()
            }.frame(maxWidth: .infinity, alignment: .leading)
        }.sheet(isPresented: $login) {
            NavigationStack {
                PortalLogin(store: session.store).navigationTitle("信息门户").navigationBarTitleDisplayMode(.inline).toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("取消") { login = false; session.disconnect() } }
                    ToolbarItem(placement: .confirmationAction) { Button("读取一卡通") { login = false; session.refresh() } }
                }
            }
        }
    }
}

struct LibraryAvailability: Decodable {
    let available: Int
    let used: Int

    private struct Response: Decodable {
        let code: Int
        let data: LibraryAvailability?
    }

    static func parse(_ data: Data) throws -> Self {
        let response = try JSONDecoder().decode(Response.self, from: data)
        guard response.code == 0, let counts = response.data,
              counts.available >= 0, counts.used >= 0,
              !counts.available.addingReportingOverflow(counts.used).overflow else {
            throw URLError(.cannotParseResponse)
        }
        return counts
    }
}

private struct LibraryAvailabilityCard: View {
    private static let portal = URL(string: "https://reserve-lib.bistu.edu.cn/mobile.html#/ic/homePage")!
    @State private var snapshot: LibraryAvailability?
    @State private var updated: Date?
    @State private var error = ""
    @State private var busy = false

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Label("沙河图书馆空座", systemImage: "books.vertical").font(.headline)
            if let snapshot {
                Text("空座 \(snapshot.available) / \(snapshot.available + snapshot.used)").font(.title3.bold())
            }
            if let updated { Text("更新于 " + updated.formatted(date: .omitted, time: .shortened)).font(.caption) }
            if !error.isEmpty { Text(error).font(.caption).foregroundStyle(.secondary) }
            HStack {
                Button("刷新余量") { Task { await refresh() } }.disabled(busy)
                if busy { ProgressView() }
                Spacer()
                Link("官方预约", destination: Self.portal)
            }
        }.panel().task { if snapshot == nil { await refresh() } }
    }

    @MainActor
    private func refresh() async {
        guard !busy else { return }
        busy = true
        defer { busy = false }
        let config = URLSessionConfiguration.ephemeral
        config.httpShouldSetCookies = false
        config.httpCookieStorage = nil
        let client = URLSession(configuration: config)
        defer { client.finishTasksAndInvalidate() }
        do {
            let url = URL(string: "https://reserve-lib.bistu.edu.cn/ic-web/seatDevice/resvStatus")!
            var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 12)
            request.setValue("application/json", forHTTPHeaderField: "Accept")
            request.setValue("https://reserve-lib.bistu.edu.cn/mobile.html", forHTTPHeaderField: "Referer")
            let (data, response) = try await client.data(for: request)
            guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
            snapshot = try LibraryAvailability.parse(data)
            updated = Date()
            error = ""
        } catch {
            if !Task.isCancelled {
                self.error = snapshot == nil ? "暂时无法读取图书馆余量" : "刷新失败，显示上次余量"
            }
        }
    }
}
