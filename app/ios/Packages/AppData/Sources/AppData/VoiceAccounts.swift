import API
import Domain

extension AccountManager: VoiceAccounts {
    public func voiceService(for account: SignedInAccount) -> (any VoiceService)? {
        guard accounts().contains(where: { $0.id == account.id && !$0.needsSignIn }) else { return nil }
        return postingClient(for: account)
    }
}
