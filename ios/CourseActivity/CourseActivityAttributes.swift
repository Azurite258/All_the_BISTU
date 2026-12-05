import ActivityKit
import Foundation

@available(iOS 16.2, *)
struct CourseActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        let endsAt: Date
    }

    let course: String
    let room: String?
    let startsAt: Date
}
