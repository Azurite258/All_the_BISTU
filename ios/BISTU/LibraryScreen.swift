import SwiftUI
import PDFKit
import UniformTypeIdentifiers

struct LibraryScreen: View {
    let courseNames: [String]
    @Environment(\.horizontalSizeClass) private var widthClass
    @AppStorage("textbook.doublePage") private var doublePage = false
    private let folder = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("Textbooks")
    @State private var books: [URL] = []
    @State private var picker = false
    @State private var message = ""
    var body: some View {
        List {
            if books.isEmpty { Text("从“文件”导入 PDF 教材") }
            let grouped = Dictionary(grouping: books, by: courseGroup)
            ForEach(grouped.keys.sorted(by: groupOrder), id: \.self) { group in
                Section(group) {
                    ForEach(grouped[group] ?? [], id: \.self) { bookRow($0) }
                }
            }
        }.navigationTitle("电子课本").toolbar { Button("导入") { picker = true } }
        .task { reload() }
        .safeAreaInset(edge: .bottom) { if !message.isEmpty { Text(message).padding(8).background(.thinMaterial, in: Capsule()) } }
        .fileImporter(isPresented: $picker, allowedContentTypes: [.pdf]) { result in
            Task {
                do {
                    let source = try result.get()
                    let directory = folder
                    try await Task.detached {
                        let access = source.startAccessingSecurityScopedResource()
                        defer { if access { source.stopAccessingSecurityScopedResource() } }
                        guard let document = PDFDocument(url: source), !document.isLocked, document.pageCount > 0 else {
                            throw CocoaError(.fileReadCorruptFile)
                        }
                        try FileManager.default.copyItem(at: source, to: directory.appendingPathComponent(source.lastPathComponent))
                    }.value
                    message = "已导入教材"
                    reload()
                } catch { message = error.localizedDescription }
            }
        }
    }
    private func courseGroup(_ url: URL) -> String {
        let name = url.deletingPathExtension().lastPathComponent
        return courseNames.filter { !$0.isEmpty && name.localizedStandardContains($0) }
            .sorted { $0.count == $1.count ? $0 < $1 : $0.count > $1.count }
            .first ?? "未归类"
    }

    private func groupOrder(_ lhs: String, _ rhs: String) -> Bool {
        if lhs == "未归类" { return false }
        if rhs == "未归类" { return true }
        return lhs.localizedStandardCompare(rhs) == .orderedAscending
    }

    private func bookRow(_ url: URL) -> some View {
        let title = url.deletingPathExtension().lastPathComponent
        return NavigationLink(title) {
            PDFReader(url: url, doublePage: widthClass == .regular && doublePage)
                .navigationTitle(title).navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    if widthClass == .regular {
                        Button(doublePage ? "单页" : "双页") { doublePage.toggle() }
                    }
                }
        }.swipeActions {
            Button(role: .destructive) {
                do {
                    try FileManager.default.removeItem(at: url)
                    UserDefaults.standard.removeObject(forKey: PDFReader.progressKey(url))
                    books.removeAll { $0 == url }
                    message = "已删除教材"
                } catch { message = error.localizedDescription }
            } label: { Text("删除") }
        }
    }

    private func reload() {
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            books = try FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)
                .filter { $0.pathExtension.lowercased() == "pdf" }.sorted { $0.lastPathComponent.localizedStandardCompare($1.lastPathComponent) == .orderedAscending }
        } catch { message = error.localizedDescription }
    }
}

struct PDFReader: UIViewRepresentable {
    let url: URL
    let doublePage: Bool
    static func progressKey(_ url: URL) -> String { "textbook.page." + url.lastPathComponent }

    final class Coordinator {
        let key: String
        var observer: NSObjectProtocol?
        init(key: String) { self.key = key }
        deinit { if let observer { NotificationCenter.default.removeObserver(observer) } }
    }

    func makeCoordinator() -> Coordinator { Coordinator(key: Self.progressKey(url)) }

    func makeUIView(context: Context) -> PDFView {
        let view = PDFView()
        view.displayMode = doublePage ? .twoUpContinuous : .singlePageContinuous
        view.displayDirection = .vertical
        view.autoScales = true
        guard let document = PDFDocument(url: url), document.pageCount > 0 else { return view }
        view.document = document
        let key = context.coordinator.key
        let saved = UserDefaults.standard.integer(forKey: key)
        if let page = document.page(at: min(max(saved, 0), document.pageCount - 1)) { view.go(to: page) }
        context.coordinator.observer = NotificationCenter.default.addObserver(
            forName: .PDFViewPageChanged, object: view, queue: .main
        ) { [weak view] _ in
            guard let document = view?.document, let page = view?.currentPage else { return }
            let index = document.index(for: page)
            if index < document.pageCount { UserDefaults.standard.set(index, forKey: key) }
        }
        return view
    }
    func updateUIView(_ view: PDFView, context: Context) {
        let mode: PDFDisplayMode = doublePage ? .twoUpContinuous : .singlePageContinuous
        guard view.displayMode != mode else { return }
        let page = view.currentPage
        view.displayMode = mode
        view.autoScales = true
        if let page { view.go(to: page) }
    }
}
