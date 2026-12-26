import API
import Domain

/// How many notifications of each signed-in account are unread. Their sum is the number on the app icon, and the account
/// switcher tells which account they belong to. The app follows those of the accounts it shows. The others are read from the server when the app comes to the front, and grow with each push in between.
public actor UnreadBadge {
    private let accounts: @Sendable () -> [SignedInAccount]
    private let count: @Sendable (SignedInAccount) async throws -> Int
    private let counts: UnreadCounts
    private let show: @Sendable (Int, [ReaderContext: Int]) async -> Void
    private var shown: [ReaderContext: Int] = [:]

    public init(
        accounts: AccountManager, counts: UnreadCounts = UnreadCounts(),
        show: @escaping @Sendable (Int, [ReaderContext: Int]) async -> Void
    ) {
        self.init(
            accounts: { accounts.accounts() },
            count: { try await accounts.postingClient(for: $0).notificationMarker().unreadCount },
            counts: counts, show: show)
    }

    /// `count` asks the server how many notifications of an account are unread. `show` takes them all together, and those
    /// of each account.
    init(
        accounts: @escaping @Sendable () -> [SignedInAccount],
        count: @escaping @Sendable (SignedInAccount) async throws -> Int,
        counts: UnreadCounts, show: @escaping @Sendable (Int, [ReaderContext: Int]) async -> Void
    ) {
        self.accounts = accounts
        self.count = count
        self.counts = counts
        self.show = show
    }

    /// The counts of the accounts that the windows show, each time one of them changes.
    public func update(_ shown: [ReaderContext: Int]) async {
        self.shown = shown
        await publish()
    }

    /// Reads the counts of the accounts that no window shows. A push may also have changed the number since the app was
    /// last in front, so it is set even when no count is new.
    public func refresh() async {
        await publish()
        await withTaskGroup { group in
            for account in accounts() where !account.needsSignIn && shown[account.context] == nil {
                group.addTask { await self.read(account) }
            }
        }
        await publish()
    }

    /// A notification arrived while the app is in front. The extension has counted it.
    public func arrived() async {
        await publish()
    }

    /// Takes what a message says is unread of `account`. A window that shows the account tells its own count next.
    public func receive(_ unread: Int, of account: SignedInAccount) async {
        try? counts.save(unread, of: account)
        await tell(accounts())
    }

    private func read(_ account: SignedInAccount) async {
        guard let unread = try? await count(account) else { return }
        // A window may have opened the account meanwhile, and follows it better.
        guard shown[account.context] == nil else { return }
        try? counts.save(unread, of: account)
    }

    private func publish() async {
        let accounts = accounts()
        for account in accounts {
            if let count = shown[account.context] { try? counts.save(count, of: account) }
        }
        counts.prune(keeping: accounts)
        await tell(accounts)
    }

    private func tell(_ accounts: [SignedInAccount]) async {
        let each = accounts.filter { !$0.needsSignIn }.compactMap { account in
            counts.count(of: account).map { (account.context, $0) }
        }
        await show(counts.total(of: accounts) ?? 0, Dictionary(each) { $1 })
    }
}
