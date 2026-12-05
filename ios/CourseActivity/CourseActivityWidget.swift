import ActivityKit
import SwiftUI
import WidgetKit

@main
struct CourseActivityBundle: WidgetBundle {
    var body: some Widget {
        if #available(iOS 16.2, *) { CourseActivityWidget() }
    }
}

@available(iOS 16.2, *)
private struct CourseActivityWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: CourseActivityAttributes.self) { context in
            HStack(spacing: 16) {
                Image(systemName: "graduationcap.fill").font(.title2).foregroundStyle(.cyan)
                VStack(alignment: .leading, spacing: 4) {
                    Text(context.attributes.course).font(.headline).lineLimit(1)
                    if let room = context.attributes.room { Text(room).font(.caption).lineLimit(1) }
                }
                Spacer(minLength: 4)
                timer(context).font(.title2.bold())
            }
            .padding()
            .activityBackgroundTint(Color(red: 0.06, green: 0.12, blue: 0.2))
            .activitySystemActionForegroundColor(.white)
            .foregroundStyle(.white)
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Image(systemName: "graduationcap.fill").foregroundStyle(.cyan)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    timer(context).font(.title3.bold())
                }
                DynamicIslandExpandedRegion(.bottom) {
                    Text(context.attributes.course).font(.headline).lineLimit(1)
                }
            } compactLeading: {
                Image(systemName: "graduationcap.fill").foregroundStyle(.cyan)
            } compactTrailing: {
                timer(context).font(.caption2.bold()).frame(maxWidth: 46)
            } minimal: {
                Image(systemName: "graduationcap.fill").foregroundStyle(.cyan)
            }.keylineTint(.cyan)
        }
    }

    @ViewBuilder
    private func timer(_ context: ActivityViewContext<CourseActivityAttributes>) -> some View {
        if context.isStale {
            Text("下课")
        } else {
            Text(timerInterval: context.attributes.startsAt...context.state.endsAt,
                 countsDown: true, showsHours: false)
                .monospacedDigit().lineLimit(1).minimumScaleFactor(0.75)
                .accessibilityLabel("距离下课")
        }
    }
}
