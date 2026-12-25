# Menus (SwiftUI Menu, UIMenu)

- `updateVisibleMenu(_:)` takes a copy of the visible menu and shows the returned one; its page says nothing about scroll position or animation [https://developer.apple.com/documentation/uikit/uicontextmenuinteraction/updatevisiblemenu(_:), checked 2026-12-22]
- An open SwiftUI Menu whose surroundings update can be replaced (iOS 27 too), even with unchanged items, and scroll back to the top; an Equatable hosted root did not stop trait pushes (undocumented) [https://github.com/nwverse/persona/issues/29052, checked 2026-12-22]
- iOS 26 fixed menu content of some Menu views not updating on a state change; no 26 or 27 note promises a stable scroll position [https://developer.apple.com/documentation/ios-ipados-release-notes/ios-ipados-26-release-notes, checked 2026-12-22]
- `UIDeferredMenuElement.uncached` calls its provider each time the system meets the element; the plain initializer's items are cached [https://developer.apple.com/documentation/uikit/uideferredmenuelement/uncached(_:), checked 2026-12-22]
- A view reading `@Environment` depends on all EnvironmentValues and reruns when the value it reads changes; an `@Observable` array read makes every row depend on the whole array [https://developer.apple.com/videos/play/wwdc2025/306/, checked 2026-12-22]
- `.equatable()` skips the child update when the new view value equals the old [https://developer.apple.com/documentation/swiftui/view/equatable(), checked 2026-12-22]
- HIG: mind menu length, group with separators, use submenus sparingly, one level, about five items at most; long is fine for user-generated lists; no numeric cap on a menu [https://developer.apple.com/design/human-interface-guidelines/menus, checked 2026-12-22]
- contextMenu docs and iOS 18 to 26.2 notes say nothing about an open menu when its view updates or leaves [https://developer.apple.com/documentation/swiftui/view/contextmenu(menuitems:), checked 2026-12-25]
