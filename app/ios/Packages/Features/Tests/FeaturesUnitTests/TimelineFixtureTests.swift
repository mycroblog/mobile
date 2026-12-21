#if DEBUG
    import Domain
    import Testing

    @testable import Features

    @MainActor
    struct TimelineFixtureTests {
        @Test func theFirstLoadAndAnEmptyPageAreDistinct() async {
            let loading = TimelineFixture.loading.model()
            await loading.run()
            #expect(loading.items.isEmpty)
            #expect(!loading.wasLoaded)

            let empty = TimelineFixture.empty.model()
            await empty.run()
            #expect(empty.items.isEmpty)
            #expect(empty.wasLoaded)
        }

        @Test func aFailedRefreshCanBeRetried() async {
            let model = TimelineFixture.offline.model()
            await model.run()
            #expect(model.status == .failed(.unreachable, retryAt: nil))
            #expect(model.canRefresh)
        }

        @Test func theReaderCanRevealContentAndMediaWithoutNetworkAccess() async throws {
            let model = TimelineFixture.posts.model()
            await model.run()
            #expect(
                model.items.allSatisfy { $0.author.avatar == nil && $0.post.media.allSatisfy { $0.preview == nil } })
            #expect(model.items.contains { $0.post.content.count > 1 })
            let item = try #require(model.items.first { $0.isContentHidden && $0.isMediaHidden })
            model.toggleContentWarning(of: item.post.id)
            model.toggleMedia(of: item.post.id)
            #expect(model.openedContentWarnings == [item.post.id])
            #expect(model.shownMedia == [item.post.id])
        }
    }
#endif
