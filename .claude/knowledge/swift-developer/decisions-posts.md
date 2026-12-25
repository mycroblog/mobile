# swift-developer: decisions on posts

- Do what the actions of a post do through `PostCommands` wherever they show (the row of actions, the strips behind a compact row, its long-press menu, VoiceOver), and carry a compact post's commands up to its row with the `PostCommandsKey` preference, never with an `if` around the row's content: only `PostView` knows whether a filtered post is folded, and a changed structure would reset that state (#246, 2026-12-25)
