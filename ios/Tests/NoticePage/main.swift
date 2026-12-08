// Run with swiftc BISTU/NoticePage.swift Tests/NoticePage/main.swift -o /tmp/notice-test
import Foundation

func parse(_ raw: String) throws -> NoticePage {
    try NoticePage(data: Data(raw.utf8))
}
let page = try parse(#"{"result":1,"data":{"notices":{"lastGetId":17,"list":[{"subject":"课堂通知","body":"<p>周五交</p>","sender":"任课教师","isread":0},{"name":"考试安排","isRead":true},{"isread":"false"}]}}}"#)
precondition(page.cursor == "17" && page.items.count == 3)
precondition(page.items.map(\.unread) == [true,false,true])
precondition(page.items[0].summary.trimmingCharacters(in: .whitespaces) == "周五交")
precondition(page.items[0].title == "课堂通知" && page.items[0].sender == "任课教师")
let empty = try parse(#"{"list":[]}"#)
precondition(empty.items.isEmpty && empty.cursor.isEmpty)
for raw in ["<html>登录</html>", "{}", #"{"list":[null]}"#, #"{"result":0,"list":[]}"#] {
    precondition((try? parse(raw)) == nil, raw)
}
print("NoticePage tests passed")
