// Registration (ADR-0005 §5): a device registers per account subscription, updates its token without new
// subscriptions, and deletes its registration; the relay records only the token, the sender and the time (§2).
import { describe, expect, test } from "bun:test";
import {
  APNS_TOKEN,
  call,
  FCM_TOKEN,
  harness,
  hexToken,
  ORIGIN,
  patch,
  postJson,
  push,
  register,
  subscribed,
} from "./support/harness";
import { vapidSigner } from "./support/jwt";

async function expectError(response: Response, status: number) {
  expect(response.status).toBe(status);
  const body = (await response.json()) as { error?: unknown };
  expect(typeof body.error).toBe("string");
}

describe("POST /push/registrations", () => {
  test("answers an opaque ID, a secret and an endpoint holding only the ID", async () => {
    const h = await harness();
    const response = await postJson(h, "/push/registrations", { platform: "apns", token: APNS_TOKEN });
    expect(response.status).toBe(201);
    const body = (await response.json()) as { id: string; secret: string; endpoint: string };
    expect(body.id).toBeString();
    expect(body.secret).toBeString();
    expect(body.secret).not.toBe(body.id);
    expect(body.endpoint).toBe(`${ORIGIN}/push/send/${body.id}`);
    expect(body.endpoint).not.toContain(APNS_TOKEN);
    expect(response.headers.get("location")).toEndWith(`/push/registrations/${body.id}`);
  });

  test("gives each account subscription of the same device its own ID", async () => {
    const h = await harness();
    const a = await register(h, "fcm", FCM_TOKEN);
    const b = await register(h, "fcm", FCM_TOKEN);
    expect(a.id).not.toBe(b.id);
    expect(a.endpoint).not.toBe(b.endpoint);
  });

  test("takes the VAPID key at registration, so pushes are accepted at once", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    expect((await push(h, registration, { sender })).status).toBe(201);
  });

  test.each([
    ["not JSON", "{"],
    ["an unknown platform", { platform: "gcm", token: FCM_TOKEN }],
    ["no platform", { token: APNS_TOKEN }],
    ["no token", { platform: "apns" }],
    ["an empty token", { platform: "apns", token: "" }],
    ["an APNs token that is not hex", { platform: "apns", token: "zz-not-hex" }],
    ["an FCM token with spaces", { platform: "fcm", token: "a token" }],
    ["an FCM token with a slash", { platform: "fcm", token: "abc/def" }],
    ["a token longer than 4096", { platform: "fcm", token: "a".repeat(4097) }],
    ["a VAPID key that is not base64url", { platform: "apns", token: APNS_TOKEN, vapidKey: "not a key!" }],
    ["a compressed VAPID key", { platform: "apns", token: APNS_TOKEN, vapidKey: `Ag${"A".repeat(42)}` }],
    ["a VAPID key of 64 bytes", { platform: "apns", token: APNS_TOKEN, vapidKey: `BA${"A".repeat(83)}` }],
  ])("refuses %s with 400", async (_, body) => {
    const h = await harness();
    await expectError(await postJson(h, "/push/registrations", body), 400);
  });

  test("accepts a token of 4096 characters", async () => {
    const h = await harness();
    const response = await postJson(h, "/push/registrations", { platform: "fcm", token: "a".repeat(4096) });
    expect(response.status).toBe(201);
  });

  test("refuses a platform whose credentials are not configured", async () => {
    const onlyApns = await harness({ fcm: false });
    await expectError(await postJson(onlyApns, "/push/registrations", { platform: "fcm", token: FCM_TOKEN }), 400);
    expect((await postJson(onlyApns, "/push/registrations", { platform: "apns", token: APNS_TOKEN })).status).toBe(201);

    const incompleteApns = await harness({ vars: { APNS_TEAM_ID: undefined } });
    await expectError(
      await postJson(incompleteApns, "/push/registrations", { platform: "apns", token: APNS_TOKEN }),
      400,
    );
  });
});

describe("PATCH /push/registrations/{id}", () => {
  test("changes the token without a new registration: later pushes go to the new token", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    const token = hexToken();
    expect((await patch(h, registration.id, registration.secret, { token })).status).toBe(204);
    expect((await push(h, registration, { sender })).status).toBe(201);
    expect(h.apnsRequests().at(-1)?.url.pathname).toBe(`/3/device/${token}`);
  });

  test("sets the VAPID key: the old key is then refused and the new one accepted", async () => {
    const h = await harness();
    const { sender: old, registration } = await subscribed(h, "fcm");
    const sender = await vapidSigner();
    expect((await patch(h, registration.id, registration.secret, { vapidKey: sender.publicKey })).status).toBe(204);
    expect((await push(h, registration, { sender: old })).status).toBe(403);
    expect((await push(h, registration, { sender })).status).toBe(201);
  });

  test("sets the token and the key together", async () => {
    const h = await harness();
    const registration = await register(h, "fcm", FCM_TOKEN);
    const sender = await vapidSigner();
    const body = { token: "new-fcm-token", vapidKey: sender.publicKey };
    expect((await patch(h, registration.id, registration.secret, body)).status).toBe(204);
    expect((await push(h, registration, { sender })).status).toBe(201);
    expect(h.fcmRequests().at(-1)?.body).toContain('"token":"new-fcm-token"');
  });

  test("answers 404 for an unknown registration", async () => {
    const h = await harness();
    await expectError(await patch(h, "unknown-registration", "whatever", { token: hexToken() }), 404);
  });

  test("answers 401 without the registration's secret", async () => {
    const h = await harness();
    const a = await register(h, "apns", APNS_TOKEN);
    const b = await register(h, "apns", APNS_TOKEN);
    await expectError(await patch(h, a.id, undefined, { token: hexToken() }), 401);
    await expectError(await patch(h, a.id, b.secret, { token: hexToken() }), 401);
    await expectError(await patch(h, a.id, `${a.secret}x`, { token: hexToken() }), 401);
    const basic = await call(h, "PATCH", `/push/registrations/${a.id}`, {
      headers: { authorization: `Basic ${btoa(`x:${a.secret}`)}`, "content-type": "application/json" },
      body: JSON.stringify({ token: hexToken() }),
    });
    await expectError(basic, 401);
  });

  test.each([
    ["neither field", {}],
    ["an invalid token", { token: "not hex" }],
    ["an invalid VAPID key", { vapidKey: "AAAA" }],
  ])("answers 400 for %s", async (_, body) => {
    const h = await harness();
    const registration = await register(h, "apns", APNS_TOKEN);
    await expectError(await patch(h, registration.id, registration.secret, body), 400);
  });
});

describe("DELETE /push/registrations/{id}", () => {
  test("ends the registration: later pushes and changes answer 404", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    const del = (secret?: string) =>
      call(h, "DELETE", `/push/registrations/${registration.id}`, {
        headers: secret === undefined ? {} : { authorization: `Bearer ${secret}` },
      });
    await expectError(await del(), 401);
    await expectError(await del("wrong-secret"), 401);
    expect((await del(registration.secret)).status).toBe(204);
    expect((await push(h, registration, { sender })).status).toBe(404);
    expect((await patch(h, registration.id, registration.secret, { token: hexToken() })).status).toBe(404);
    expect((await del(registration.secret)).status).toBe(404);
    expect(h.apnsRequests()).toHaveLength(0);
  });
});

describe("what the relay records (ADR-0005 §2)", () => {
  test("keeps the token, the sender's key, the sender and the time, and not the secret or the body", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    const body = new TextEncoder().encode("ciphertext-that-must-not-be-kept");
    h.now += 90_000;
    expect((await push(h, registration, { sender, body, claims: { sub: "mailto:ops@sender.test" } })).status).toBe(201);
    const rows = h.db.registrations();
    expect(rows).toHaveLength(1);
    const row = rows[0] ?? {};
    expect(row.id).toBe(registration.id);
    expect(row.token).toBe(APNS_TOKEN);
    expect(row.vapid_key).toBe(sender.publicKey);
    expect(row.last_sender).toBe("mailto:ops@sender.test");
    expect(row.last_push_at).toBe(h.nowSeconds);
    expect(row.ended_at).toBeNull();
    expect(row.secret_hash).not.toBe(registration.secret);
    expect(JSON.stringify(row)).not.toContain(registration.secret);
    expect(JSON.stringify(row)).not.toContain("ciphertext");
  });
});
