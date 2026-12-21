import Domain
import Foundation
import Testing

@testable import Features

struct ImagePlaybackTests {
    @Test func reducedMotionOnlyPlaysDuringContact() {
        #expect(ImagePlayback.plays(systemReduced: false, appReduced: false, held: false))
        for (system, app) in [(true, false), (false, true), (true, true)] {
            #expect(!ImagePlayback.plays(systemReduced: system, appReduced: app, held: false))
            #expect(ImagePlayback.plays(systemReduced: system, appReduced: app, held: true))
        }
    }

    @Test func framesKeepTheirOwnTimingAndLoop() {
        let clock = ImagePlayback(delays: [0.1, 0.25, 0.15])
        #expect(clock.index(at: 0) == 0)
        #expect(clock.index(at: 0.2) == 1)
        #expect(clock.index(at: 0.4) == 2)
        #expect(clock.index(at: 0.51) == 0)
        #expect(ImagePlayback(delays: [0]).index(at: 3) == 0)
    }

    @Test func uploadsKeepTheGifContentType() {
        #expect(ProfileDraft.imageMIME(Data("GIF89a...".utf8)) == "image/gif")
        #expect(ProfileDraft.imageMIME(Data("GIF87a...".utf8)) == "image/gif")
        #expect(ProfileDraft.imageMIME(Data([255, 216, 255])) == "image/jpeg")
    }
}
