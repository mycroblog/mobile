import API
import Domain

extension AccountManager: AccountToolAccess {
    public func tools(for account: SignedInAccount) -> (any AccountTools)? {
        guard accounts().contains(where: { $0.id == account.id && !$0.needsSignIn }) else { return nil }
        return postingClient(for: account)
    }
}
