# Test fixtures

The expected data that both apps must agree on ([ADR-0002](../../docs/adr/0002-platforms-and-layout.md) §2). A
directory of an answer of my holds one case: `response.json` is what my answers, in the shape of
[the API document](../api/openapi.yaml), and `expected.json` is what a client takes from it. A directory of a rule of
the clients holds `cases.json`, each input with what a client makes of it. The unit tests of both apps read the same files, so changing one
fails both.

- `instance/`: `GET /api/v1/instance`, and the name and short description a client shows of it.
- `server-address/cases.json`: what a person types as a server address, and the origin a client fetches from and the
  host it shows, or `null` for both when the address is invalid.
- `post-content/cases.json`: the HTML of a post's content, and the plain text of a content warning or a display
  name, with its custom emoji, and the blocks of styled and linked runs a client shows of it.
- `timeline-page/`: a page of `GET /api/v1/timelines/local`, and what a client shows of each post: the author,
  who boosted it, the content warning, what is hidden, the media, and the counts. An empty display name shows
  the username, or the domain when that is empty too; the handle is `@` and `acct`, or none when `acct` is empty; the
  avatar is `avatar.small`. A boost shows the boosted post, with its booster as `boosted_by`. A content warning hides
  the content and the media; `sensitive` hides the media.
- `public-timelines/cases.json`: the `timelines` and `single_user` of an instance, and the server-provided timelines
  a client offers a reader who has not signed in.
- `signed-in-timelines/cases.json`: the same inputs, and the server-provided timelines a client offers a signed-in
  account.
- `thread/`: a post (`status.json`) and its `GET /api/v1/statuses/{id}/context` (`context.json`), and the order a
  client shows them in with each one's role and reply depth (`expected.json`): the ancestors oldest first at depth 0,
  the post at depth 0, then the descendants in the server's order, each one deeper by one than the post or descendant
  it replies to, and at depth 1 when that one is not in the thread.
- `streaming/cases.json` describes the wire format of the signed-in timeline streams, the heartbeat deadline and
  the minimum wait after a server requests a delay. Event payloads use only IDs to exercise framing independently
  of the status model. The timeline page fixtures cover the full status payload.
- `store/<language>.json` holds the answers of a my that the scenes of the store screenshots show, recorded by
  `tools/shots/record.mjs`: `ids` names what the scenes open, `answers` is by path. A time is `{{<seconds from now>}}` or
  `{{saturday <hh:mm in UTC>}}`, the next one at least a day away, and a picture is a file of `tools/shots/art/`.
- `posting/` holds three synthetic uploads shared by the native tests. FFmpeg generated the blue PNG, one second
  of the test pattern in a regular H.264 MP4, and one second of a 440 Hz tone in MP3. The tests use the file
  names as descriptions to check attachment order.
- `web-push/cases.json` holds a synthetic subscription and the same notification encrypted in both Web Push
  encodings. The Python `cryptography` generator reproduced the examples in [RFC 8291 §5](https://www.rfc-editor.org/rfc/rfc8291#section-5)
  and [draft-ietf-webpush-encryption-04 §5](https://datatracker.ietf.org/doc/html/draft-ietf-webpush-encryption-04#section-5)
  before generating the fixture. The test key is given both raw and in PKCS#8 for the platform key importers.
- `web-push/alerts.json` lists the notification types that both apps subscribe to, by the topic that a device can
  turn off.
