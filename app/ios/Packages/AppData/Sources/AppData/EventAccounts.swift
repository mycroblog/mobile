import API
import Domain

extension AccountManager: EventAccounts {
    public func eventService(for account: SignedInAccount) -> (any EventService)? {
        guard accounts().contains(where: { $0.id == account.id && !$0.needsSignIn }) else { return nil }
        return postingClient(for: account)
    }
}
