import Domain
import SwiftUI

/// The supporter plan of the account. It is taken and changed on the web.
struct MembershipScreen: View {
    let tools: any AccountTools
    @State private var model = SettingsValue<SupporterStatus>()
    @Environment(\.locale) private var locale

    var body: some View {
        SettingsForm(model: model, load: { try await tools.supporterStatus() }) { status in
            switch status {
            case .member(let membership): plan(membership)
            case .none(let reason):
                Section {
                    Text("You have no supporter plan.")
                } footer: {
                    if let reason { Text(reason.explanation) }
                }
            }
        }
        .navigationTitle("My subscription")
    }

    @ViewBuilder private func plan(_ plan: SupporterMembership) -> some View {
        Section {
            VStack(alignment: .leading, spacing: 4) {
                Text(verbatim: plan.planName).font(.title2.bold()).accessibilityAddTraits(.isHeader)
                price(plan.price, every: plan.interval).foregroundStyle(.secondary)
            }
            LabeledContent("Status") { Text(plan.state.title) }
        } footer: {
            if let reason = plan.endReason { Text(reason.explanation) }
        }
        Section {
            date("Started", plan.startedAt)
            if let end = plan.periodEndsAt { date(plan.state == .canceling ? "Ends" : "Current Period Ends", end) }
            if let end = plan.graceEndsAt { date("Pay By", end) }
        }
        if let change = plan.scheduledChange {
            Section("Next Plan") {
                LabeledContent {
                    price(change.price, every: change.interval)
                } label: {
                    Text(verbatim: change.planName)
                }
                date("Starts", change.date)
            }
        }
    }

    private func price(_ price: Price, every interval: BillingInterval) -> Text {
        let amount = price.amount.formatted(.currency(code: price.currency).locale(locale))
        return switch interval {
        case .month: Text("\(amount) per month")
        case .year: Text("\(amount) per year")
        }
    }

    private func date(_ title: LocalizedStringKey, _ date: Date) -> some View {
        LabeledContent(title) { Text(date, format: .dateTime.year().month().day()) }
    }
}

extension SupporterMembership.State {
    var title: LocalizedStringKey {
        switch self {
        case .pending: "Waiting for Payment"
        case .active: "Active"
        case .canceling: "Canceled, Active Until the End"
        case .pastDue: "Payment Overdue"
        case .lapsed: "Ended Without Payment"
        case .expired: "Ended"
        case .revoked: "Revoked"
        case .abandoned: "Not Completed"
        }
    }
}

extension SupporterMembership.EndReason {
    var explanation: LocalizedStringKey {
        switch self {
        case .lapsed: "The plan ended because a payment was missing."
        case .reversed: "The plan ended because a payment was reversed."
        case .staff: "The server's staff ended the plan."
        case .canceled: "You canceled the plan."
        case .planRetired: "The server no longer offers this plan."
        case .accountSuspended: "The plan ended because the account was suspended."
        case .accountClosed: "The plan ended because the account was closed."
        }
    }
}

extension SupporterStatus.Ineligibility {
    var explanation: LocalizedStringKey {
        switch self {
        case .restricted: "Your account is restricted, so it cannot take a plan."
        case .notLocal: "Only accounts of this server can take a plan."
        case .emailUnverified: "Confirm your email address to take a plan."
        }
    }
}
