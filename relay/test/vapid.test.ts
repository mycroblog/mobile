// Receiving (ADR-0005 §5): a push is refused unless signed with the registered VAPID key (RFC 8292), checked in the
// order of the interface; the request headers TTL and Topic are validated (RFC 8030 §5).
import { describe, expect, test } from "bun:test";
import { b64url, randomBytes, utf8 } from "./support/bytes";
import { APNS_TOKEN, call, harness, ORIGIN, push, register, subscribed } from "./support/harness";
import { vapidSigner } from "./support/jwt";

async function expectError(response: Response, status: number) {
  expect(response.status).toBe(status);
  const body = (await response.json()) as { error?: unknown };
  expect(typeof body.error).toBe("string");
}

describe("a valid VAPID signature", () => {
  test("is accepted with the RFC 8292 vapid scheme", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    const response = await push(h, registration, { sender });
    expect(response.status).toBe(201);
    expect(response.headers.get("location")).toBeString();
    expect(h.apnsRequests()).toHaveLength(1);
  });

  test("is accepted with the older WebPush scheme and the key in Crypto-Key", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "fcm");
    expect((await push(h, registration, { sender, scheme: "webpush" })).status).toBe(201);
    expect(h.fcmRequests()).toHaveLength(1);
  });

  test("is accepted without a sub claim, and until exp is 24 hours and 5 minutes away", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    expect((await push(h, registration, { sender, claims: { sub: undefined } })).status).toBe(201);
    expect((await push(h, registration, { sender, claims: { exp: h.nowSeconds + 1 } })).status).toBe(201);
    expect((await push(h, registration, { sender, claims: { exp: h.nowSeconds + 86400 + 300 } })).status).toBe(201);
  });
});

describe("the order of refusals", () => {
  test("an unknown registration is 404, before any authentication", async () => {
    const h = await harness();
    const response = await call(h, "POST", "/push/send/no-such-registration", {
      headers: { ttl: "60", "content-encoding": "aes128gcm" },
      body: randomBytes(10),
    });
    await expectError(response, 404);
  });

  test("a registration without a VAPID key yet is 403, even when signed", async () => {
    const h = await harness();
    const registration = await register(h, "apns", APNS_TOKEN);
    const sender = await vapidSigner();
    await expectError(await push(h, registration, { sender }), 403);
    await expectError(await push(h, registration, { scheme: "none" }), 403);
  });

  test("a push without VAPID authentication is 401 with a vapid challenge", async () => {
    const h = await harness();
    const { registration } = await subscribed(h, "apns");
    const response = await push(h, registration, { scheme: "none" });
    await expectError(response, 401);
    expect(response.headers.get("www-authenticate")?.toLowerCase()).toStartWith("vapid");
  });

  test("authentication comes before the TTL, Topic and size checks", async () => {
    const h = await harness();
    const { registration } = await subscribed(h, "apns");
    const response = await push(h, registration, { scheme: "none", headers: { ttl: "x" }, body: randomBytes(5000) });
    expect(response.status).toBe(401);
  });
});

describe("a forged or invalid VAPID token is 403", () => {
  test("signed by another key that claims the registered key", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    const forger = await vapidSigner();
    const jwt = await forger.sign({ aud: ORIGIN, exp: h.nowSeconds + 3600 });
    await expectError(await push(h, registration, { sender, jwt, key: sender.publicKey }), 403);
    await expectError(await push(h, registration, { sender, jwt, key: sender.publicKey, scheme: "webpush" }), 403);
  });

  test("with a valid signature by a key other than the registered one", async () => {
    const h = await harness();
    const { registration } = await subscribed(h, "apns");
    const other = await vapidSigner();
    await expectError(await push(h, registration, { sender: other }), 403);
    await expectError(await push(h, registration, { sender: other, scheme: "webpush" }), 403);
  });

  test("with a tampered claim", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    const jwt = await sender.sign({ aud: ORIGIN, exp: h.nowSeconds + 3600, sub: "mailto:a@sender.test" });
    const [head, , signature] = jwt.split(".");
    const claims = b64url(utf8(JSON.stringify({ aud: ORIGIN, exp: h.nowSeconds + 3600, sub: "mailto:b@sender.test" })));
    await expectError(await push(h, registration, { sender, jwt: `${head}.${claims}.${signature}` }), 403);
  });

  test.each([
    ["an aud with a trailing slash", (_: number) => ({ aud: `${ORIGIN}/` })],
    ["an aud of another origin", (_: number) => ({ aud: "https://other.test" })],
    ["an aud with a path", (_: number) => ({ aud: `${ORIGIN}/push/send` })],
    ["an aud over http", (_: number) => ({ aud: ORIGIN.replace("https:", "http:") })],
    ["no aud", (_: number) => ({ aud: undefined })],
    ["an exp now", (now: number) => ({ exp: now })],
    ["an exp in the past", (now: number) => ({ exp: now - 60 })],
    ["an exp beyond 24 hours and 5 minutes", (now: number) => ({ exp: now + 86400 + 301 })],
    ["no exp", (_: number) => ({ exp: undefined })],
    ["an exp that is not a number", (now: number) => ({ exp: String(now + 60) })],
  ])("with %s", async (_, claims) => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "fcm");
    await expectError(await push(h, registration, { sender, claims: claims(h.nowSeconds) }), 403);
  });

  test("that is not ES256", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    const claims = { aud: ORIGIN, exp: h.nowSeconds + 3600 };
    const hs256 = await sender.sign(claims, { typ: "JWT", alg: "HS256" });
    await expectError(await push(h, registration, { sender, jwt: hs256 }), 403);
    const none = `${b64url(utf8('{"typ":"JWT","alg":"none"}'))}.${b64url(utf8(JSON.stringify(claims)))}.`;
    await expectError(await push(h, registration, { sender, jwt: none }), 403);
  });

  test.each([
    ["not a JWT", "not-a-jwt"],
    ["two parts", "aGVsbG8.d29ybGQ"],
    ["parts that are not JSON", "aGVsbG8.d29ybGQ.c2ln"],
  ])("that is %s", async (_, jwt) => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    await expectError(await push(h, registration, { sender, jwt }), 403);
  });

  test("with t or k missing", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    const jwt = await sender.sign({ aud: ORIGIN, exp: h.nowSeconds + 3600 });
    for (const authorization of [`vapid t=${jwt}`, `vapid k=${sender.publicKey}`, "vapid", `WebPush ${jwt}`]) {
      const response = await call(h, "POST", new URL(registration.endpoint).pathname, {
        headers: { authorization, ttl: "60", "content-encoding": "aes128gcm" },
        body: randomBytes(10),
      });
      await expectError(response, 403);
    }
  });

  test("never reaches APNs or FCM", async () => {
    const h = await harness();
    const { registration } = await subscribed(h, "apns");
    await push(h, registration, { sender: await vapidSigner() });
    expect(h.requests).toHaveLength(0);
  });
});

describe("TTL and Topic", () => {
  test.each([
    ["missing", undefined],
    ["empty", ""],
    ["not digits", "sixty"],
    ["negative", "-1"],
    ["a fraction", "1.5"],
  ])("a TTL that is %s is 400", async (_, ttl) => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    const headers: Record<string, string> = ttl === undefined ? {} : { ttl };
    const response = await call(h, "POST", new URL(registration.endpoint).pathname, {
      headers: {
        authorization: `vapid t=${await sender.sign({ aud: ORIGIN, exp: h.nowSeconds + 3600 })}, k=${sender.publicKey}`,
        "content-encoding": "aes128gcm",
        ...headers,
      },
      body: randomBytes(10),
    });
    await expectError(response, 400);
    expect(h.requests).toHaveLength(0);
  });

  test.each([
    ["longer than 32", "a".repeat(33)],
    ["empty", ""],
    ["with a space", "new mention"],
    ["with base64 padding", "abc="],
    ["with a plus", "a+b"],
  ])("a Topic %s is 400", async (_, topic) => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "fcm");
    await expectError(await push(h, registration, { sender, headers: { topic } }), 400);
    expect(h.requests).toHaveLength(0);
  });

  test("a Topic of 32 base64url characters is accepted", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    expect((await push(h, registration, { sender, headers: { topic: "Ab-_".repeat(8) } })).status).toBe(201);
  });
});
