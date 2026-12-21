/// A destination or the More list. Each window keeps the selection and the last destination opened from More.
enum RootSelection: Hashable, Sendable, RawRepresentable {
    case destination(TopLevelDestination)
    case overflowList

    private static let overflowListRawValue = "overflowList"

    init?(rawValue: String) {
        if rawValue == Self.overflowListRawValue {
            self = .overflowList
        } else if let destination = TopLevelDestination(rawValue: rawValue) {
            self = .destination(destination)
        } else {
            return nil
        }
    }

    var rawValue: String {
        switch self {
        case .destination(let destination): destination.rawValue
        case .overflowList: Self.overflowListRawValue
        }
    }
}
