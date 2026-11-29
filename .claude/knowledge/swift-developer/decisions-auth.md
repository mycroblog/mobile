# swift-developer: decisions on signing in

- Never end a sign-in silently on ASWebAuthenticationSession's `canceledLogin` alone: an https callback host not yet verified as associated arrives as that code too, with a description, about a minute after an install; the user's close carries an empty userInfo (BrowserSignInEnd) - the ios-evaluator saw "Signing in…" end with nothing on iPad, and SafariViewService logged "not associated" (#44, 2026-11-29)
- Attach a confirmationDialog to the control that opens it, never to the scene's root: on iPad it is a popover of the view it is attached to, and from the root it covered the button - the ios-evaluator (#44, 2026-11-29)
- Show a server, and an account's address, with the port when it is not the scheme's default (ReaderContext.host): two servers on one host must stay apart - the orchestrator's correction (#44, 2026-11-29)
- Show a handle with HandleText, never a plain Text: SwiftUI hyphenates at the largest text sizes and has no switch for it - the ios-evaluator saw "my.lo-calhost" (#44, 2026-11-29)
- The local my's sign-in page offers "Example SSO", which leads to its fake OIDC provider at `https://localhost:<port>`, whose CA the simulator does not trust: a sheet on "This Connection Is Not Private" at localhost is that button, not the app - found in my's log (#44, 2026-11-29)
