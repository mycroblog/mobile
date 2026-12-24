# Dynamic Type and an in-app text size

- UIKit traits flow from window scene through window, presentation controllers, view controllers and views; iOS 17 `traitOverrides` on a window scene affects all of them in that scene -> one override covers a scene [https://developer.apple.com/documentation/uikit/uitraitenvironment, https://developer.apple.com/videos/play/wwdc2023/10057/, checked 2026-12-24]
- `traitOverrides.remove(_:)` drops an override (the value is inherited again), `contains(_:)` tests it; reading an unset override raises; change overrides rarely [https://developer.apple.com/videos/play/wwdc2023/10057/, checked 2026-12-24]
- `.dynamicTypeSize(_:)` sets the size "within the view"; its page says nothing of sheets, popovers, alerts, menus, bars or UIKit views -> do not count on it for those [https://developer.apple.com/documentation/swiftui/view/dynamictypesize(_:), checked 2026-12-24]
- Body point sizes: xSmall 14, small 15, medium 16, large (default) 17, xLarge 19, xxLarge 21, xxxLarge 23, AX1 28 to AX5 53 [https://developer.apple.com/design/human-interface-guidelines/typography, checked 2026-12-24]
- HIG Settings: respect systemwide settings and avoid redundant versions of them, accessibility ones included [https://developer.apple.com/design/human-interface-guidelines/settings, checked 2026-12-24]
- HIG Accessibility: let people enlarge text at least 200%, by custom UI or Dynamic Type; Typography: tab titles need not grow with text size [https://developer.apple.com/design/human-interface-guidelines/accessibility, https://developer.apple.com/design/human-interface-guidelines/typography, checked 2026-12-24]
- iOS has Per App Settings for text size, applied the next time the app opens [https://support.apple.com/en-us/126977, checked 2026-12-24]
