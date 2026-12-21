// Looking up a server before signing in: the instance it describes, read from the network and not stored.
import API
import Domain
import Foundation

/// Looks up a server over the network with the client of the API.
public struct RemoteInstanceLookup: InstanceLookup {
    private let session: URLSession

    /// A lookup over `session`. The default session stores nothing and gives up on a server that does not answer
    /// within 15 seconds.
    public init(session: URLSession = RemoteInstanceLookup.defaultSession) {
        self.session = session
    }

    public func instance(at address: ServerAddress) async throws -> Instance {
        try await APIClient(origin: address.origin, session: session).instance()
    }

    /// An ephemeral session, so that a lookup leaves no cookie or cache behind, with a time-out of 15 seconds.
    public static let defaultSession: URLSession = {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 15
        return URLSession(configuration: configuration)
    }()
}

extension RemoteInstanceLookup: PublicSupporterAccess {
    public func supporters(_ section: AccountSection, in context: ReaderContext, cursor: String?) async throws
        -> AccountToolPage
    {
        guard !context.isSignedIn,
            [.plans, .tips, .supporters, .about, .costs, .income, .rates, .restrictions].contains(section)
        else {
            throw TimelineLoadError.invalidAnswer
        }
        return try await APIClient(origin: context.origin, session: session).page(section, cursor: cursor)
    }
}
