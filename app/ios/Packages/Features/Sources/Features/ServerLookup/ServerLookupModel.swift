import Domain
import Observation

/// The state of the screen that looks up a server by its address and shows its instance.
@Observable
public final class ServerLookupModel: Identifiable {
    /// What the screen shows below the address.
    public enum State: Hashable, Sendable {
        /// Nothing has been looked up for the address.
        case idle
        /// The address is not one; nothing was fetched.
        case invalidAddress
        /// The instance of `host` is being fetched.
        case loading(host: String)
        /// The instance that `host` described.
        case loaded(host: String, instance: Instance)
        /// The lookup of `host` failed for `error`.
        case failed(host: String, error: InstanceLookupError)
    }

    /// Pasting a sign-in link follows the same confirmation path as opening one from another app.
    public var address: String {
        get { entry }
        set {
            guard newValue != entry else { return }
            replaceEntry(newValue, link: LoginLink(parsing: newValue))
        }
    }

    /// A QR payload may only select a login link for review. Never interpret other codes as server addresses.
    func acceptScan(_ payload: String?) -> Bool {
        guard loginLink == nil, let payload, let link = LoginLink(parsing: payload) else { return false }
        replaceEntry(payload, link: link)
        return true
    }

    private func replaceEntry(_ text: String, link: LoginLink?) {
        loginLink = link
        entry = link?.address.origin.absoluteString ?? text
        generation += 1
        lastAddress = nil
        state = .idle
    }

    /// Scene restoration retains ordinary server input, never a username, password or link parameters.
    var restorableAddress: String {
        guard loginLink == nil, !entry.contains(where: { "@?#".contains($0) }),
            !entry.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().hasPrefix("mycroblog:")
        else { return "" }
        return entry
    }

    private var entry: String
    private(set) var loginLink: LoginLink?

    /// What the screen shows below the address.
    public private(set) var state: State

    @ObservationIgnored private let lookup: any InstanceLookup
    /// The address of the last lookup, which "Try again" repeats.
    @ObservationIgnored private var lastAddress: ServerAddress?
    /// Counts the changes that make a lookup in flight stale, so that its answer is dropped.
    @ObservationIgnored private var generation = 0

    /// A screen with `address` typed and showing `state`.
    public init(lookup: any InstanceLookup, address: String = "", state: State = .idle) {
        self.lookup = lookup
        let link = LoginLink(parsing: address)
        entry = link?.address.origin.absoluteString ?? address
        loginLink = link
        self.state = state
        if case .failed = state { lastAddress = ServerAddress(parsing: address) }
    }

    /// Whether "Look up" can be used: something is typed, and no lookup is in flight.
    public var canLookUp: Bool {
        loginLink == nil && !address.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && !isLoading
    }

    /// The server that was looked up and its instance, once the lookup succeeded.
    public var loadedServer: (address: ServerAddress, instance: Instance)? {
        guard case .loaded(_, let instance) = state, let lastAddress else { return nil }
        return (lastAddress, instance)
    }

    private var isLoading: Bool {
        if case .loading = state { true } else { false }
    }

    /// Looks up the server at the typed address, or says that the address is not one.
    public func lookUp() async {
        guard canLookUp else { return }
        guard !address.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().hasPrefix("mycroblog:"),
            let address = ServerAddress(parsing: address)
        else {
            state = .invalidAddress
            return
        }
        await lookUp(address)
    }

    /// Repeats the lookup that failed.
    public func tryAgain() async {
        guard case .failed = state, let lastAddress else { return }
        await lookUp(lastAddress)
    }

    private func lookUp(_ address: ServerAddress) async {
        lastAddress = address
        generation += 1
        let current = generation
        let host = ReaderContext(server: address).host
        state = .loading(host: host)
        let next: State
        do {
            next = .loaded(host: host, instance: try await lookup.instance(at: address))
        } catch let error as InstanceLookupError {
            next = .failed(host: host, error: error)
        } catch is CancellationError {
            // The screen went away.
            if current == generation { state = .idle }
            return
        } catch {
            next = .failed(host: host, error: .unreachable)
        }
        if current == generation { state = next }
    }
}
