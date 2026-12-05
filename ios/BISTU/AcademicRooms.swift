import SwiftUI

struct AcademicRoom: Equatable, Identifiable {
    let id: String
    let name: String
    let building: String
    let campus: String
    let seats: Int?

    var buildingLabel: String { campus.isEmpty ? building : "\(campus) · \(building)" }
}

struct RoomDirectory {
    let term: String
    let rooms: [AcademicRoom]
    let complete: Bool
}

struct RoomSearch: Equatable {
    let building: String
    let week: Int
    let weekday: Int
    let from: Int
    let through: Int
}

struct RoomAvailability {
    let query: RoomSearch
    let available: [AcademicRoom]
    let unknown: Int
}

enum RoomQueries {
    private static let directoryPath = "jwapp/sys/kbapp/modules/qxkbcx/jslb.do"
    private static let schedulePath = "jwapp/sys/kbapp/api/qxkbcx/getScheduleDetail.do"

    static func directory(term: String, read: AcademicScheduleQueries.Read) async throws -> RoomDirectory {
        func params(_ values: [String: String]) -> [URLQueryItem] {
            values.sorted { $0.key < $1.key }.map { .init(name: $0.key, value: $0.value) }
        }
        let query = [ ["name": "XNXQDM", "builder": "m_value_equal", "linkOpt": "AND", "value": term] ]
        let querySetting = String(decoding: try JSONSerialization.data(withJSONObject: query), as: UTF8.self)
        let variants = [
            ("pageNumber", ["XNXQDM": term, "pageSize": "2000"]),
            ("page", ["XNXQDM": term, "rows": "2000"]),
            ("pageNumber", ["querySetting": querySetting, "pageSize": "2000"])
        ]
        for (pageKey, base) in variants {
            var values = base
            values[pageKey] = "1"
            let first: (rooms: [AcademicRoom], total: Int?)
            do { first = try parseDirectory(await read(directoryPath, true, params(values))) }
            catch ExamError.login { throw ExamError.login }
            catch { try Task.checkCancellation(); continue }
            guard !first.rooms.isEmpty else { continue }
            var seen = Set<String>()
            var rooms = first.rooms.filter { seen.insert($0.id).inserted }
            if let total = first.total, rooms.count < total {
                for page in 2...10 where rooms.count < total {
                    try await Task.sleep(for: .milliseconds(250))
                    values[pageKey] = String(page)
                    do {
                        let slice = try parseDirectory(await read(directoryPath, true, params(values)))
                        let additions = slice.rooms.filter { seen.insert($0.id).inserted }
                        if additions.isEmpty { break }
                        rooms += additions
                    } catch ExamError.login { throw ExamError.login }
                    catch { try Task.checkCancellation(); break }
                }
            }
            return RoomDirectory(term: term, rooms: rooms, complete: first.total == rooms.count)
        }
        throw URLError(.cannotParseResponse)
    }

    static func availability(query: RoomSearch, directory: RoomDirectory, read: AcademicScheduleQueries.Read,
                             progress: (Int, Int) -> Void) async throws -> RoomAvailability {
        let rooms = directory.rooms.filter { $0.buildingLabel == query.building }
        var available: [AcademicRoom] = []
        var unknown = 0
        for (index, room) in rooms.enumerated() {
            if index > 0 { try await Task.sleep(for: .milliseconds(250)) }
            try Task.checkCancellation()
            progress(index + 1, rooms.count)
            do {
                let data = try await read(schedulePath, true, [
                    .init(name: "XNXQDM", value: directory.term),
                    .init(name: "CODE", value: room.id),
                    .init(name: "KBLX", value: "01")
                ])
                if try !isOccupied(data, query: query) { available.append(room) }
            } catch ExamError.login { throw ExamError.login }
            catch { try Task.checkCancellation(); unknown += 1 }
        }
        return RoomAvailability(query: query, available: available.sorted {
            $0.name.localizedStandardCompare($1.name) == .orderedAscending
        }, unknown: unknown)
    }

    static func parseDirectory(_ data: Data) throws -> (rooms: [AcademicRoom], total: Int?) {
        let payload = try payload(data)
        guard let model = payload["jslb"] as? [String: Any],
              let rows = model["rows"] as? [[String: Any]] else { throw URLError(.cannotParseResponse) }
        let rooms = rows.compactMap { row -> AcademicRoom? in
            let id = field(row["CODE"])
            let name = field(row["JASMC"])
            guard !id.isEmpty, !name.isEmpty else { return nil }
            let campus = field(row["XXXQDM_DISPLAY"])
            let building = field(row["JXLDM_DISPLAY"]).split(separator: " ").first.map(String.init) ?? "未知教学楼"
            let block = name.range(of: "^XX[A-D](?![A-Za-z])", options: .regularExpression)
            let refined = building == "信息楼" ? block.map { "信息楼" + String(name[$0].suffix(1)) + "座" } ?? building : building
            let seats = Double(field(row["SKZWS"])).flatMap { Int(exactly: $0) }
            return AcademicRoom(id: id, name: name, building: refined, campus: campus, seats: seats)
        }
        let total = Int(field(model["totalSize"])).flatMap { $0 >= 0 ? $0 : nil }
        return (rooms, total)
    }

    static func isOccupied(_ data: Data, query: RoomSearch) throws -> Bool {
        func rows(in object: [String: Any], depth: Int) -> [[String: Any]]? {
            guard depth < 6 else { return nil }
            if let rows = object["arrangedList"] as? [[String: Any]] { return rows }
            return object.values.compactMap { $0 as? [String: Any] }
                .lazy.compactMap { rows(in: $0, depth: depth + 1) }.first
        }
        guard let entries = rows(in: try payload(data), depth: 0) else { throw URLError(.cannotParseResponse) }
        var ambiguous = false
        for row in entries {
            guard let day = Int(field(row["dayOfWeek"])), (1...7).contains(day),
                  let from = Int(field(row["beginSection"])), let through = Int(field(row["endSection"])),
                  (1...17).contains(from), (from...17).contains(through) else {
                ambiguous = true
                continue
            }
            guard day == query.weekday, from <= query.through, through >= query.from else { continue }
            let bitmap = field(row["week"])
            guard !bitmap.isEmpty, bitmap.utf8.allSatisfy({ $0 == 48 || $0 == 49 }) else {
                ambiguous = true
                continue
            }
            if bitmap.utf8.dropFirst(query.week - 1).first == 49 { return true }
        }
        if ambiguous { throw URLError(.cannotParseResponse) }
        return false
    }

    private static func field(_ value: Any?) -> String {
        guard let value, !(value is NSNull) else { return "" }
        return String(describing: value).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func payload(_ data: Data) throws -> [String: Any] {
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let result = root["datas"] as? [String: Any] else { throw URLError(.cannotParseResponse) }
        if let code = root["code"], field(code) != "0" { throw URLError(.badServerResponse) }
        return result
    }
}

struct RoomAvailabilityScreen: View {
    @ObservedObject var academic: AcademicSession
    @State private var login = false
    @State private var building = ""
    @State private var week: Int
    @State private var day = (TeachingWeek.calendar.component(.weekday, from: Date()) + 5) % 7 + 1
    @State private var first = 1
    @State private var last = 2

    init(academic: AcademicSession, currentWeek: Int?) {
        self.academic = academic
        _week = State(initialValue: min(60, max(1, currentWeek ?? 1)))
    }

    private var buildings: [String] { Set((academic.roomDirectory?.rooms ?? []).map(\.buildingLabel)).sorted() }
    private var query: RoomSearch { RoomSearch(building: building, week: week, weekday: day, from: first, through: last) }

    var body: some View {
        Form {
            Section {
                Button("读取教室清单", action: academic.refreshRoomDirectory).disabled(academic.busy)
                Button("登录或切换教务账号") { login = academic.disconnect() }.disabled(academic.busy)
                if academic.roomBusy { Button("停止查询", action: academic.cancelRoomSearch) }
                if !academic.roomStatus.isEmpty { Text(academic.roomStatus).font(.footnote).foregroundStyle(.secondary) }
                if let directory = academic.roomDirectory, !directory.complete {
                    Text("教室清单未完整返回，结果仅覆盖已读取的教室。").font(.footnote).foregroundStyle(.secondary)
                }
            }
            if !buildings.isEmpty {
                Section("时间与教室") {
                    Picker("教学楼", selection: $building) { ForEach(buildings, id: \.self) { Text($0).tag($0) } }
                    Stepper("第 \(week) 周", value: $week, in: 1...60)
                    Picker("星期", selection: $day) {
                        let days = Array("一二三四五六日")
                        ForEach(days.indices, id: \.self) { Text("周" + String(days[$0])).tag($0 + 1) }
                    }
                    Stepper("开始节次 \(first)", value: $first, in: 1...17)
                    Stepper("结束节次 \(last)", value: $last, in: first...17)
                    Button("查可用教室") { academic.searchRooms(query) }.disabled(academic.busy || building.isEmpty)
                }
            }
            if let result = academic.roomAvailability, result.query == query {
                Section("课表中无排课") {
                    if result.available.isEmpty { Text("没有确认可用的教室") }
                    ForEach(result.available) { room in
                        LabeledContent(room.name, value: room.seats.map { "\($0) 座" } ?? "")
                    }
                    if result.unknown > 0 { Text("\(result.unknown) 间教室的占用状态未查到").foregroundStyle(.secondary) }
                }
            }
        }.navigationTitle("空教室")
            .onChange(of: buildings) { if !$0.contains(building) { building = $0.first ?? "" } }
            .onChange(of: first) { last = max(last, $0) }
            .onAppear { if building.isEmpty { building = buildings.first ?? "" } }
            .sheet(isPresented: $login) {
                NavigationStack {
                    AcademicLogin(store: academic.store).navigationTitle("登录教务")
                        .toolbar {
                            ToolbarItem(placement: .cancellationAction) { Button("返回") { login = false } }
                            ToolbarItem(placement: .confirmationAction) { Button("读取教室") { login = false; academic.refreshRoomDirectory() } }
                        }
                }
            }
    }
}
