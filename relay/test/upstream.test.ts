// What APNs and FCM answer (ADR-0005 §5 and the issue's scope): a token reported gone ends the registration, so the
// sender is told 410 now and later, until the device sets a new token; a temporary failure is 503, any other 502.
import { describe, expect, test } from "bun:test";
import { harness, hexToken, patch, push, subscribed } from "./support/harness";

const apnsError =
  (status: number, reason: string, headers: Record<string, string> = {}) =>
  () =>
    Response.json({ reason }, { status, headers });

const fcmError =
  (code: number, status: string, errorCode?: string, headers: Record<string, string> = {}) =>
  () =>
    Response.json(
      {
        error: {
          code,
          message: status,
          status,
          details: errorCode ? [{ "@type": "type.googleapis.com/google.firebase.fcm.v1.FcmError", errorCode }] : [],
        },
      },
      { status: code, headers },
    );

describe("a token reported gone", () => {
  test.each([
    ["410 Unregistered", apnsError(410, "Unregistered")],
    ["410 ExpiredToken", apnsError(410, "ExpiredToken")],
    ["400 BadDeviceToken", apnsError(400, "BadDeviceToken")],
    ["400 DeviceTokenNotForTopic", apnsError(400, "DeviceTokenNotForTopic")],
  ])("APNs %s: 410 now and later, without asking APNs again", async (_, answer) => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    h.apns = answer;
    expect((await push(h, registration, { sender })).status).toBe(410);
    h.apns = () => new Response(null, { status: 200 });
    h.now += 60_000;
    expect((await push(h, registration, { sender })).status).toBe(410);
    expect((await push(h, registration, { scheme: "none" })).status).toBe(410);
    expect(h.apnsRequests()).toHaveLength(1);
    expect(h.db.registrations()[0]?.ended_at).toBeNumber();
  });

  test("FCM UNREGISTERED: 410 now and later, without asking FCM again", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "fcm");
    h.fcm = fcmError(404, "NOT_FOUND", "UNREGISTERED");
    expect((await push(h, registration, { sender })).status).toBe(410);
    h.fcm = () => Response.json({ name: "projects/x/messages/2" });
    expect((await push(h, registration, { sender })).status).toBe(410);
    expect(h.fcmRequests()).toHaveLength(1);
  });

  test("a new token revives the registration", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    h.apns = apnsError(410, "Unregistered");
    expect((await push(h, registration, { sender })).status).toBe(410);
    h.apns = () => new Response(null, { status: 200 });
    const token = hexToken();
    expect((await patch(h, registration.id, registration.secret, { token })).status).toBe(204);
    expect((await push(h, registration, { sender })).status).toBe(201);
    expect(h.apnsRequests().at(-1)?.url.pathname).toBe(`/3/device/${token}`);
    expect(h.db.registrations()[0]?.ended_at).toBeNull();
  });

  test("a new VAPID key alone does not revive it", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "fcm");
    h.fcm = fcmError(404, "NOT_FOUND", "UNREGISTERED");
    await push(h, registration, { sender });
    expect((await patch(h, registration.id, registration.secret, { vapidKey: sender.publicKey })).status).toBe(204);
    expect((await push(h, registration, { sender })).status).toBe(410);
  });
});

describe("other failures do not end the registration", () => {
  test.each([
    ["APNs 400 BadCollapseId", "apns", 502, apnsError(400, "BadCollapseId")],
    ["APNs 403 InvalidProviderToken", "apns", 502, apnsError(403, "InvalidProviderToken")],
    ["APNs 413 PayloadTooLarge", "apns", 502, apnsError(413, "PayloadTooLarge")],
    ["APNs 403 ExpiredProviderToken", "apns", 503, apnsError(403, "ExpiredProviderToken")],
    ["APNs 429 TooManyRequests", "apns", 503, apnsError(429, "TooManyRequests")],
    ["APNs 500 InternalServerError", "apns", 503, apnsError(500, "InternalServerError")],
    ["APNs 503 ServiceUnavailable", "apns", 503, apnsError(503, "ServiceUnavailable")],
    ["FCM 400 INVALID_ARGUMENT", "fcm", 502, fcmError(400, "INVALID_ARGUMENT", "INVALID_ARGUMENT")],
    ["FCM 403 SENDER_ID_MISMATCH", "fcm", 502, fcmError(403, "PERMISSION_DENIED", "SENDER_ID_MISMATCH")],
    ["FCM 404 without UNREGISTERED", "fcm", 502, fcmError(404, "NOT_FOUND")],
    ["FCM 401 UNAUTHENTICATED", "fcm", 503, fcmError(401, "UNAUTHENTICATED", "THIRD_PARTY_AUTH_ERROR")],
    ["FCM 429 QUOTA_EXCEEDED", "fcm", 503, fcmError(429, "RESOURCE_EXHAUSTED", "QUOTA_EXCEEDED")],
    ["FCM 500 INTERNAL", "fcm", 503, fcmError(500, "INTERNAL", "INTERNAL")],
    ["FCM 503 UNAVAILABLE", "fcm", 503, fcmError(503, "UNAVAILABLE", "UNAVAILABLE")],
  ] as const)("%s is %d", async (_, platform, status, answer) => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, platform);
    if (platform === "apns") h.apns = answer;
    else h.fcm = answer;
    const response = await push(h, registration, { sender });
    expect(response.status).toBe(status);
    expect(((await response.json()) as { error: unknown }).error).toBeString();
    h.apns = () => new Response(null, { status: 200 });
    h.fcm = () => Response.json({ name: "projects/x/messages/3" });
    expect((await push(h, registration, { sender })).status).toBe(201);
  });

  test.each(["apns", "fcm"] as const)("%s: Retry-After is passed with the 503", async (platform) => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, platform);
    if (platform === "apns") h.apns = apnsError(429, "TooManyRequests", { "retry-after": "120" });
    else h.fcm = fcmError(503, "UNAVAILABLE", "UNAVAILABLE", { "retry-after": "120" });
    const response = await push(h, registration, { sender });
    expect(response.status).toBe(503);
    expect(response.headers.get("retry-after")).toBe("120");
  });

  test.each(["apns", "fcm"] as const)("%s: a network error is 503", async (platform) => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, platform);
    const fail = () => {
      throw new TypeError("fetch failed");
    };
    if (platform === "apns") h.apns = fail;
    else h.fcm = fail;
    expect((await push(h, registration, { sender })).status).toBe(503);
  });

  test("FCM: an OAuth failure is not a success", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "fcm");
    h.oauth = () => Response.json({ error: "invalid_grant" }, { status: 400 });
    const response = await push(h, registration, { sender });
    expect([502, 503]).toContain(response.status);
    expect(h.fcmRequests()).toHaveLength(0);
  });
});
