# kotlin-developer: decisions

- Never edit `app/and/core/api/src/generated/kotlin`; change the document in my, import it, and run `task api:generate`. Hand-written API code goes in `core/api/src/main/kotlin` - `task android:api-check` compares the whole generated directory (#8, 2026-11-27)
- Give the generated clients an `HttpClient` set up with `installApi(origin)` and read an error body with `NetworkError.Http.problem()`; without `ApiJson` the `@Contextual` UUID and URI properties do not decode (#8, 2026-11-27)
- Run `task android:format` before committing Kotlin; `task android:check` runs ktlint (style in `.editorconfig`), Android Lint with warnings as errors, and the layout check of ADR-0010 §4 (no orientation, screen or display size: use `currentWindowAdaptiveInfoV2().windowSizeClass`) (#9, 2026-11-27)
- Only `:core:data` depends on `:core:api`, and through `implementation`; the build refuses anything else (#9, 2026-11-27)
- Give a ViewModel the NavKey it shows by assisted injection: `@HiltViewModel(assistedFactory = ...)` with `@AssistedInject` and `hiltViewModel<VM, VM.Factory>(creationCallback = { it.create(key) })`; Navigation 3 puts no key arguments in a SavedStateHandle (#43, 2026-11-28)
- A drive swipe prints the tree before a pager settles: `look` after it (#43, 2026-11-29)
- Read the store of a context by `ReaderContext.key` (origin, or origin#account) and send its requests through `contextClient`, never `apiClient(context.origin)`: an account's records and tokens stay its own (#44, 2026-11-29)
- Keep each context's back stacks and ViewModels apart (SaveableStateProvider and a ViewModelStore per context key in the root), and drop a gone context's: ADR-0007 §3 binds it, so resetting to Home on a switch is not a cheap shortcut (#44, 2026-11-29)
- Run work the user confirmed (a sign-out) in the repository's own scope, `scope.async { }.await()`, never only in `viewModelScope`: the per-context ViewModelStore is dropped the moment the account leaves, which cancelled the sign-out half way (#44, 2026-11-29)
- A flow that ends in another context (a sign-in that shows the new account) still closes its screens in the context it started from: record that context's key (saved) and let that context's root close them when shown again (#44, 2026-11-29)
- Offer sign-in only where an account unlocks something in this version (Notifications, Messages, Profile, Bookmarks; not Search), and never promise what signing in does not give yet (follow, post): say what it gives now (#44, 2026-11-29)
- The bar's More item reopens what it showed last: showing the More list forgets the destination opened from it, or Back to Home from the list leaves More reopening that destination (#44, 2026-11-29)
