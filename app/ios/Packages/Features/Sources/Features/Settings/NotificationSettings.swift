import Domain
import SwiftUI
import UIKit

/// The notifications of the account, and those of this device.
struct NotificationSettings: View {
    let tools: any AccountTools
    let model: SocialModel
    let session: ReaderSession
    @Environment(\.openURL) private var openURL

    var body: some View {
        List {
            if let permission = session.pushPermission { device(permission) }
            Section {
                NavigationLink("Notification delivery") { DeliveryScreen(tools: tools) }.menuRowSeparator()
                NavigationLink("Who can notify you") { NotificationRulesScreen(tools: tools) }.menuRowSeparator()
                NavigationLink("Subscriptions") { SubscriptionsScreen(tools: tools, model: model) }.menuRowSeparator()
            } header: {
                Text("On the Server")
            }
            Section("Requests") {
                community(.notifications, "Notification Requests")
                community(.follows, "Follow Requests")
                community(.interactions, "Interaction Requests")
            }
        }
        .navigationTitle("Notifications")
    }

    @ViewBuilder private func device(_ permission: PushPermission) -> some View {
        Section {
            switch permission {
            case .allowed:
                NavigationLink("Kinds of Notifications") { PushTopicsScreen(session: session) }.menuRowSeparator()
                Button("Notification Options in iOS Settings", action: openSettings)
            case .denied:
                Label("Notifications are turned off for this app.", systemImage: "bell.slash")
                Button("Turn On in iOS Settings", action: openSettings)
            case .notAsked:
                if let request = session.requestPush {
                    Button("Turn On Notifications", action: request)
                } else {
                    ProgressView()
                }
            }
        } header: {
            Text("On This Device")
        } footer: {
            if permission == .denied {
                Text("New notifications appear only while you read them in the app.")
            }
        }
    }

    private func openSettings() {
        if let url = URL(string: UIApplication.openNotificationSettingsURLString) { openURL(url) }
    }

    private func community(_ page: CommunityRoute, _ name: LocalizedStringKey) -> some View {
        NavigationLink(name) { CommunityScreen(model: model, page: page) }.menuRowSeparator()
    }
}

/// Each kind of notification with the ways it arrives, by topic.
struct DeliveryScreen: View {
    let tools: any AccountTools
    @State private var model = SettingsValue<[NotificationDelivery]>()

    var body: some View {
        SettingsForm(model: model, load: { try await tools.notificationDelivery() }) { rows in
            ForEach(DeliveryKind.Topic.allCases, id: \.self) { topic in
                let kinds = rows.filter { $0.kind.topic == topic }
                if !kinds.isEmpty {
                    Section(topic.title) {
                        ForEach(kinds) { row in
                            NavigationLink {
                                DeliveryDetail(kind: row.kind, model: model, tools: tools)
                            } label: {
                                VStack(alignment: .leading) {
                                    Text(row.kind.title)
                                    Text(row.summary).font(.subheadline).foregroundStyle(.secondary)
                                }
                            }
                            .menuRowSeparator()
                        }
                    }
                }
            }
        }
        .navigationTitle("Notification delivery")
    }
}

private struct DeliveryDetail: View {
    let kind: DeliveryKind
    let model: SettingsValue<[NotificationDelivery]>
    let tools: any AccountTools

    var body: some View {
        List {
            if let row = model.value?.first(where: { $0.kind == kind }) {
                Section {
                    toggle("In the App", row.app, channel: .app)
                    if let email = row.email { toggle("Email", email, channel: .email) }
                } footer: {
                    if row.app.fixed || row.email?.fixed == true {
                        Text("The server decides the settings that you cannot change.")
                    }
                }
            }
        }
        .navigationTitle(kind.title)
        .navigationBarTitleDisplayMode(.inline)
        .savingFailure(Binding(get: { model.failure }, set: { model.failure = $0 }))
    }

    private func toggle(
        _ title: LocalizedStringKey, _ setting: NotificationDelivery.Setting, channel: NotificationDelivery.Channel
    ) -> some View {
        Toggle(
            title,
            isOn: Binding(
                get: { setting.enabled },
                set: { enabled in
                    guard enabled != setting.enabled else { return }
                    model.change { [kind] rows in
                        guard let index = rows.firstIndex(where: { $0.kind == kind }) else { return }
                        rows[index] = rows[index].setting(channel, enabled: enabled)
                    } send: { [kind, tools] in
                        try await tools.deliver(kind, by: channel, enabled: enabled)
                    }
                })
        )
        .disabled(setting.fixed)
    }
}

extension NotificationDelivery {
    var summary: LocalizedStringKey {
        switch (app.enabled, email?.enabled == true) {
        case (true, true): "In the App and by Email"
        case (true, false): "In the App"
        case (false, true): "Email"
        case (false, false): "Off"
        }
    }

    func setting(_ channel: Channel, enabled: Bool) -> Self {
        var app = app
        var email = email
        switch channel {
        case .app: app.enabled = enabled
        case .email: email?.enabled = enabled
        }
        return Self(kind: kind, app: app, email: email)
    }
}

/// What happens to the notifications of people the account does not know.
struct NotificationRulesScreen: View {
    let tools: any AccountTools
    @State private var model = SettingsValue<[NotificationSender: NotificationAction]>()

    var body: some View {
        SettingsForm(model: model, load: { try await tools.notificationRules() }) { rules in
            Section {
                ForEach(NotificationSender.allCases, id: \.self) { sender in
                    Picker(sender.title, selection: binding(sender, rules[sender] ?? .accept)) {
                        ForEach(NotificationAction.allCases, id: \.self) { Text($0.title).tag($0) }
                    }
                    .menuRowSeparator()
                }
            } footer: {
                Text("Notifications sent to Requests wait there until you decide. Dropped ones are discarded.")
            }
        }
        .navigationTitle("Who can notify you")
    }

    private func binding(_ sender: NotificationSender, _ current: NotificationAction) -> Binding<NotificationAction> {
        Binding(
            get: { current },
            set: { action in
                guard action != current else { return }
                model.change {
                    $0[sender] = action
                } send: { [tools] in
                    try await tools.setRule(action, for: sender)
                }
            })
    }
}

extension NotificationSender {
    fileprivate var title: LocalizedStringKey {
        switch self {
        case .notFollowing: "People I do not follow"
        case .notFollower: "People who do not follow me"
        case .newAccount: "New accounts"
        case .privateMention: "Unsolicited private mentions"
        case .limitedAccount: "Limited accounts"
        }
    }
}

extension NotificationAction {
    fileprivate var title: LocalizedStringKey {
        switch self {
        case .accept: "Accept"
        case .filter: "Send to Requests"
        case .drop: "Drop"
        }
    }
}

extension DeliveryKind.Topic {
    fileprivate var title: LocalizedStringKey {
        switch self {
        case .posts: "Posts"
        case .people: "People"
        case .events: "Events and Voice Rooms"
        case .server: "From the Server"
        case .administration: "Server Administration"
        }
    }
}

extension DeliveryKind {
    var title: LocalizedStringKey {
        switch self {
        case .mention: "Mentions"
        case .follow: "New followers"
        case .followRequest: "Follow requests"
        case .followAccepted: "Follow approvals"
        case .boost: "Boosts"
        case .favourite: "Favourites"
        case .reaction: "Reactions"
        case .quote: "Quotes"
        case .interactionRequest: "Interaction requests"
        case .pollClosed: "Poll results"
        case .accountMoved: "Account moves"
        case .voice: "Voice rooms"
        case .event: "Events"
        case .status: "New posts from subscriptions"
        case .adminReport: "Reports to moderators"
        case .adminSignUp: "New sign-ups"
        case .adminAppeal: "Moderation appeals"
        case .adminWebhookDisabled: "Disabled webhooks"
        case .adminHookFailing: "Hook failures"
        case .adminHookAppeal: "Hook appeals"
        case .adminDomainListFailing: "Domain list failures"
        case .adminCustomEmojiRequest: "Custom emoji requests"
        case .adminAccountMoved: "Account moves on this server"
        case .adminServiceClosureDue: "Upcoming server closure"
        case .adminErrorGroup: "Server errors"
        case .moderation: "Moderation notices"
        case .serviceClosure: "Server closure"
        case .supporter: "Supporter activity"
        case .announcement: "Announcements"
        case .autoDeleteLimit: "Automatic deletion limits"
        case .scheduledStatusFailed: "Failed scheduled posts"
        }
    }
}

/// The accounts whose every new post notifies.
struct SubscriptionsScreen: View {
    let tools: any AccountTools
    let model: SocialModel
    @State private var rows = PagedRows<Account>()

    var body: some View {
        SettingsRows(
            rows: rows, empty: "You are not subscribed to anyone.",
            action: RowAction(
                title: "Unsubscribe", symbol: "bell.slash",
                question: { Text("Stop notifications about new posts from \(HandleText.breakable($0.handle ?? ""))?") },
                send: { account in
                    try await tools.unsubscribe(from: account.id)
                    await model.changed(.relationship)
                    return nil
                }),
            load: { try await tools.subscriptions(cursor: $0) }
        ) { account in
            NavigationLink(value: SocialRoute.profile(account.id)) { AccountLabel(account: account) }
        }
        .navigationTitle("Subscriptions")
    }
}
