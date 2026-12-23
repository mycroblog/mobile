# SwiftUI "tried to update multiple times per frame"

"binary" = SwiftUICore/SwiftUI arm64 of the iOS 26.5 simulator runtime (23F77), disassembled. Recheck per OS.

- Each modifier node has its own UpdateCycleDetector: 2 dispatches per view-graph update seed, the 3rd and later return false; the fault (com.apple.SwiftUI, "Invalid Configuration") is logged once per node until it resets -> one message can hide many drops [binary, checked 2026-12-23] (undocumented)
- onChange(of:) (seen for Int) stores the new value even when refused -> that change's action never runs, no retry [binary: ValueActionDispatcher.updateValue, checked 2026-12-23] (undocumented)
- onScrollGeometryChange and onGeometryChange also keep the refused value as last seen -> the last geometry can stay undelivered; onGeometryChange logs "Geometry action ..." instead [binary: ScrollActionDispatcher, GeometryActionBinder, checked 2026-12-23] (undocumented)
- The bound-path detector ("Update NavigationAuthority bound path") dispatches even when the path is unchanged -> 3 re-evaluations in one update can log it; when refused no navigation request is sent [binary: BoundNavigationPathDetector, checked 2026-12-23] (undocumented)
- onScrollGeometryChange docs: geometry changes often, avoid updating large parts of the app from it [https://developer.apple.com/documentation/swiftui/view/onscrollgeometrychange(for:of:action:), checked 2026-12-23]
- OSLogStore.Scope.currentProcessIdentifier: iOS 15+ [https://developer.apple.com/documentation/oslog/oslogstore/scope/currentprocessidentifier, checked 2026-12-23]
- Measured on the iOS 27.2 simulator (#200): a NavigationStack with a closure `Binding` path faults from the third time its parent is made in one update; an `.equatable()` wrapper around the stack stops it. Each SceneStorage write makes the reader once more, even two in one closure [test, 2026-12-23]
- Measured there too (#201): state written from onScrollGeometryChange that changes row heights faults through `contentSize`; splitting the observation in two modifiers does not help [test, 2026-12-23]
- `ScrollGeometry.containerSize` leaves out `contentInsets`: at the end, offset from the top inset + container height = content height [test, 2026-12-23]
- `OSLogStore(scope: .currentProcessIdentifier)` reads these faults in a hosted test [test, 2026-12-23]
