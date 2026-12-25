# Swipe to reveal on a row (checked 2026-12-25; foundation/ui 1.13.0, material3 1.5.0)

F = <https://dl.google.com/android/maven2/androidx/compose/foundation/foundation-android/1.13.0/foundation-android-1.13.0-sources.jar>

- `AnchoredDraggableState(initialValue[, anchors])` + `Modifier.anchoredDraggable(state, orientation, ..., flingBehavior)` are current; threshold constructors, `confirmValueChange`, `settle(velocity)`, `progress`, `startDragImmediately` deprecated; thresholds go to `AnchoredDraggableDefaults.flingBehavior(state, positionalThreshold, animationSpec)` [F AnchoredDraggable.kt]
- anchoredDraggable without `reverseDirection` reverses in RTL when horizontal; `Modifier.offset { }` also mirrors -> keep anchors and offset logical [F; foundation-layout 1.13.0 Offset.kt]
- A drag node yields to a waiting parent draggable when the slop angle is off its axis (horizontal = within 30 degrees) -> diagonal swipes scroll the LazyColumn [F Draggable.kt]
- material3 1.5.0 `SwipeToDismissBox` anchors are the full width and dragging is disabled once dismissed -> not for reveal-and-stay [https://dl.google.com/android/maven2/androidx/compose/material3/material3-android/1.5.0/material3-android-1.5.0-sources.jar]
- `detectTapGestures(onLongPress)` performs no haptic; `combinedClickable` does (`hapticFeedbackEnabled`) [F TapGestureDetector.kt, Clickable.kt]
- ui 1.13.0: `invisibleToUser()` deprecated for `hideFromAccessibility()`; over 32 custom actions on a node throws [https://dl.google.com/android/maven2/androidx/compose/ui/ui-android/1.13.0/ui-android-1.13.0-sources.jar]
- Docs: offer a swipe's actions as `customActions`; when moved to the container, `clearAndSetSemantics {}` the duplicates [https://developer.android.com/develop/ui/compose/accessibility/semantics]
- System exclusion rects are for small precision areas, not broad lists; limited to 200dp of height per edge -> no `systemGestureExclusion` for swipe rows [https://developer.android.com/reference/android/view/View#setSystemGestureExclusionRects(java.util.List%3Candroid.graphics.Rect%3E)]
- core 1.19.0: `GESTURE_THRESHOLD_ACTIVATE` falls back to `CONTEXT_CLICK` below API 34 [https://dl.google.com/android/maven2/androidx/core/core/1.19.0/core-1.19.0-sources.jar]
- ui-test 1.13.0: `swipeLeft()` goes right edge to left in 200ms; `performCustomAccessibilityActionWithLabel` exists [https://dl.google.com/android/maven2/androidx/compose/ui/ui-test-android/1.13.0/ui-test-android-1.13.0-sources.jar]
- MDC-Android (Views) has swipe-to-reveal list items (`SwipeableListItem`, `RevealableListItem`); no action limit stated [https://raw.githubusercontent.com/material-components/material-components-android/master/docs/components/List.md]
