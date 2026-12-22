import Domain
import SwiftUI

/// The poll of a post. Whoever may still vote gets the choices, one of them or several; everyone else gets the results
/// as shares of the votes. Below are the votes so far and when the poll closes.
struct PollView: View {
    let poll: PostPoll
    /// The options chosen and not sent yet, kept by whoever outlives the row.
    var choices: Binding<Set<Int>> = .constant([])
    /// Sends the chosen options, or nil where nobody can vote.
    var vote: (([Int]) -> Void)?

    var body: some View {
        TimelineView(.everyMinute) { _ in
            VStack(alignment: .leading, spacing: 6) {
                if let vote, poll.isOpen() {
                    PollBallot(poll: poll, choices: choices, submit: vote)
                } else {
                    ForEach(poll.options.indices, id: \.self) { index in
                        PollResult(
                            option: poll.options[index], share: poll.share(of: index),
                            chosen: poll.ownVotes.contains(index))
                    }
                }
                footer.font(.caption).foregroundStyle(.secondary)
            }
        }
    }

    private var footer: Text {
        let votes = Text("\(poll.votes) votes")
        if poll.isClosed() { return Text("\(votes) · \(Text("Poll closed"))") }
        guard let end = poll.expiresAt else { return votes }
        let closing = Text("Closes \(Text(end, format: .relative(presentation: .numeric)))")
        return Text("\(votes) · \(closing)")
    }
}

/// One option with a bar as long as its share. The votes of a poll that hides them until it closes have no bar.
private struct PollResult: View {
    let option: PostPoll.Option
    let share: Double?
    let chosen: Bool

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            if chosen {
                Image(systemName: "checkmark.circle.fill")
                    .foregroundStyle(.tint)
                    .accessibilityLabel("Your choice")
            }
            Text(verbatim: option.title)
                .fontWeight(chosen ? .semibold : .regular)
                .frame(maxWidth: .infinity, alignment: .leading)
            if let share {
                Text(share, format: .percent.precision(.fractionLength(0)))
                    .monospacedDigit()
                    .foregroundStyle(.secondary)
            }
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
        .background(alignment: .leading) {
            GeometryReader { area in
                RoundedRectangle(cornerRadius: 8)
                    .fill(chosen ? AnyShapeStyle(.tint.opacity(0.22)) : AnyShapeStyle(.fill.secondary))
                    .frame(width: area.size.width * (share ?? 0))
            }
        }
        .background(.fill.quaternary, in: RoundedRectangle(cornerRadius: 8))
        .accessibilityElement(children: .combine)
    }
}

private struct PollBallot: View {
    let poll: PostPoll
    @Binding var choices: Set<Int>
    let submit: ([Int]) -> Void
    @ScaledMetric private var rowHeight: CGFloat = 44

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ForEach(poll.options.indices, id: \.self) { index in
                Button {
                    choose(index)
                } label: {
                    Label {
                        Text(verbatim: poll.options[index].title).foregroundStyle(Color.primary)
                    } icon: {
                        Image(systemName: symbol(choices.contains(index)))
                    }
                    .frame(maxWidth: .infinity, minHeight: max(44, rowHeight), alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .accessibilityAddTraits(choices.contains(index) ? .isSelected : [])
            }
            Button("Vote") { submit(choices.sorted()) }
                .buttonStyle(.borderedProminent)
                .disabled(!poll.accepts(choices))
                .padding(.vertical, 6)
        }
    }

    private func choose(_ index: Int) {
        if choices.contains(index) {
            choices.remove(index)
        } else if poll.multiple {
            choices.insert(index)
        } else {
            choices = [index]
        }
    }

    /// Round marks for one choice, square ones for several.
    private func symbol(_ chosen: Bool) -> String {
        if poll.multiple { return chosen ? "checkmark.square.fill" : "square" }
        return chosen ? "largecircle.fill.circle" : "circle"
    }
}
