// Forwarding (ADR-0005 §4, §6, §7): the ciphertext as it arrived when it fits, else only the registration ID; any
// Content-Encoding carried with its headers; high priority, or nothing shown for a low Urgency; TTL to the expiry, Topic to the
// collapse ID of APNs alone; and the provider tokens, verified on the fake side with the keys the test generated.
import { describe, expect, test } from "bun:test";
import { APNS_ALERT_LOC_KEY, APNS_MAX_PAYLOAD } from "../src/apns";
import { MAX_BODY_BYTES, MAX_TTL_SECONDS } from "../src/app";
import { FCM_MAX_DATA } from "../src/fcm";
import { fromB64url, randomBytes } from "./support/bytes";
import {
  APNS_KEY_ID,
  APNS_TEAM_ID,
  APNS_TOKEN,
  FCM_CLIENT_EMAIL,
  FCM_PROJECT,
  FCM_TOKEN,
  harness,
  json,
  OAUTH_TOKEN_URL,
  push,
  type Recorded,
  subscribed,
} from "./support/harness";
import { verifyJwt } from "./support/jwt";

type Data = Record<string, string>;

function apnsData(request: Recorded | undefined): Data {
  if (!request) throw new Error("APNs received nothing");
  const { aps, ...data } = json(request);
  expect(aps).toEqual({ alert: { "loc-key": "push.new-notification" }, sound: "default", "mutable-content": 1 });
  return data as Data;
}

interface FcmMessage {
  token: string;
  data: Data;
  android: { priority: string; ttl: string };
}

function fcmMessage(request: Recorded | undefined): FcmMessage {
  if (!request) throw new Error("FCM received nothing");
  return (json(request) as { message: FcmMessage }).message;
}

const everyByte = Uint8Array.from({ length: 256 }, (_, i) => i);

describe("the constants of the interface", () => {
  test("match ADR-0005 §4 and the providers' limits", () => {
    expect(MAX_BODY_BYTES).toBe(4096);
    expect(MAX_TTL_SECONDS).toBe(28 * 86400);
    expect(APNS_ALERT_LOC_KEY).toBe("push.new-notification");
    expect(APNS_MAX_PAYLOAD).toBe(4096);
    expect(FCM_MAX_DATA).toBeLessThanOrEqual(4096);
  });
});

describe.each(["apns", "fcm"] as const)("%s: bodies", (platform) => {
  const forwarded = async (h: Awaited<ReturnType<typeof harness>>): Promise<Data> =>
    platform === "apns" ? apnsData(h.apnsRequests().at(-1)) : fcmMessage(h.fcmRequests().at(-1)).data;

  test("an aes128gcm body arrives byte for byte, with its encoding and no aesgcm headers", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, platform);
    expect((await push(h, registration, { sender, body: everyByte })).status).toBe(201);
    const data = await forwarded(h);
    expect(data).toEqual({
      registration: registration.id,
      encoding: "aes128gcm",
      body: expect.any(String),
    });
    expect(fromB64url(data.body ?? "")).toEqual(everyByte);
  });

  test("an aesgcm body arrives with Encryption and Crypto-Key, without the VAPID key (WebPush scheme)", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, platform);
    const body = randomBytes(300);
    const headers = {
      "content-encoding": "aesgcm",
      encryption: "salt=lngarbyKfMoi9Z75xYXmkg",
      "crypto-key": "dh=BDgp",
    };
    expect((await push(h, registration, { sender, scheme: "webpush", body, headers })).status).toBe(201);
    const data = await forwarded(h);
    expect(data).toEqual({
      registration: registration.id,
      encoding: "aesgcm",
      body: expect.any(String),
      encryption: "salt=lngarbyKfMoi9Z75xYXmkg",
      cryptoKey: "dh=BDgp",
    });
    expect(fromB64url(data.body ?? "")).toEqual(body);
  });

  test("an aesgcm body arrives with its headers under the vapid scheme too", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, platform);
    const headers = { "content-encoding": "aesgcm", encryption: "salt=c2FsdA", "crypto-key": "dh=BDgp" };
    expect((await push(h, registration, { sender, headers })).status).toBe(201);
    const data = await forwarded(h);
    expect(data.encryption).toBe("salt=c2FsdA");
    expect(data.cryptoKey).toBe("dh=BDgp");
  });

  test("an unknown Content-Encoding is carried, not refused", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, platform);
    expect((await push(h, registration, { sender, headers: { "content-encoding": "x-future" } })).status).toBe(201);
    expect((await forwarded(h)).encoding).toBe("x-future");
  });

  test("a body too large for the payload is forwarded with only the registration ID", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, platform);
    for (const size of [3500, MAX_BODY_BYTES]) {
      const headers = { "content-encoding": "aesgcm", encryption: "salt=c2FsdA", "crypto-key": "dh=BDgp" };
      expect((await push(h, registration, { sender, body: randomBytes(size), headers })).status).toBe(201);
      expect(await forwarded(h)).toEqual({ registration: registration.id });
    }
    if (platform === "apns") expect(h.apnsRequests().at(-1)?.body.length).toBeLessThanOrEqual(APNS_MAX_PAYLOAD);
  });

  test("a body over 4096 bytes is 413 and not forwarded", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, platform);
    const response = await push(h, registration, { sender, body: randomBytes(MAX_BODY_BYTES + 1) });
    expect(response.status).toBe(413);
    expect(((await response.json()) as { error: unknown }).error).toBeString();
    expect(h.requests).toHaveLength(0);
  });
});

describe("APNs: the header mapping", () => {
  test("sends an alert of high priority to the token, the expiry from TTL, the collapse ID from Topic", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    const headers = { ttl: "172800", topic: "0193b0c27e1a7b3c9d2e4f5a6b7c8d9e", urgency: "normal" };
    const response = await push(h, registration, { sender, headers });
    expect(response.status).toBe(201);
    expect(response.headers.get("ttl")).toBe("172800");
    const request = h.apnsRequests()[0];
    expect(request?.method).toBe("POST");
    expect(request?.url.pathname).toBe(`/3/device/${APNS_TOKEN}`);
    expect(request?.headers.get("apns-topic")).toBe("dev.mycroblog.app");
    expect(request?.headers.get("apns-push-type")).toBe("alert");
    expect(request?.headers.get("apns-priority")).toBe("10");
    expect(request?.headers.get("apns-expiration")).toBe(String(h.nowSeconds + 172800));
    expect(request?.headers.get("apns-collapse-id")).toBe("0193b0c27e1a7b3c9d2e4f5a6b7c8d9e");
    expect(request?.headers.get("content-type")).toStartWith("application/json");
  });

  test.each(["normal", "high", "urgent", ""])("Urgency %p is an alert of priority 10", async (urgency) => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    expect((await push(h, registration, { sender, headers: { urgency } })).status).toBe(201);
    expect(h.apnsRequests()[0]?.headers.get("apns-priority")).toBe("10");
    expect(apnsData(h.apnsRequests()[0]).quiet).toBeUndefined();
  });

  test.each(["low", "very-low", "Low"])("Urgency %s is a background notification that is not kept", async (urgency) => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    const response = await push(h, registration, { sender, body: everyByte, headers: { ttl: "172800", urgency } });
    expect(response.status).toBe(201);
    const [request] = h.apnsRequests();
    expect(request?.headers.get("apns-push-type")).toBe("background");
    expect(request?.headers.get("apns-priority")).toBe("5");
    expect(request?.headers.get("apns-expiration")).toBe("0");
    const { aps, ...data } = json(request as Recorded);
    expect(aps).toEqual({ "content-available": 1 });
    expect(data).toMatchObject({ registration: registration.id, quiet: "true", encoding: "aes128gcm" });
    expect(fromB64url((data as Data).body ?? "")).toEqual(everyByte);
  });

  test("TTL 0 is expiration 0, and no Topic sends no collapse ID", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    const response = await push(h, registration, { sender, headers: { ttl: "0" } });
    expect(response.headers.get("ttl")).toBe("0");
    expect(h.apnsRequests()[0]?.headers.get("apns-expiration")).toBe("0");
    expect(h.apnsRequests()[0]?.headers.has("apns-collapse-id")).toBe(false);
  });

  test("a TTL over 28 days is capped, and the answer says so", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    const response = await push(h, registration, { sender, headers: { ttl: "99999999999" } });
    expect(response.headers.get("ttl")).toBe(String(MAX_TTL_SECONDS));
    expect(h.apnsRequests()[0]?.headers.get("apns-expiration")).toBe(String(h.nowSeconds + MAX_TTL_SECONDS));
  });

  test("the configured topic is sent", async () => {
    const h = await harness({ vars: { APNS_TOPIC: "dev.mycroblog.app.beta" } });
    const { sender, registration } = await subscribed(h, "apns");
    await push(h, registration, { sender });
    expect(h.apnsRequests()[0]?.headers.get("apns-topic")).toBe("dev.mycroblog.app.beta");
  });
});

describe("APNs: the provider token", () => {
  test("is an ES256 JWT of the key ID and team, verified with the public key, reused for 50 minutes", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "apns");
    const issued = h.nowSeconds;
    await push(h, registration, { sender });
    const first = h.apnsRequests()[0]?.headers.get("authorization") ?? "";
    expect(first).toStartWith("bearer ");
    const { header, claims } = await verifyJwt(first.slice("bearer ".length), h.apnsPublicKey, "ES256");
    expect(header).toEqual({ alg: "ES256", kid: APNS_KEY_ID });
    expect(claims).toEqual({ iss: APNS_TEAM_ID, iat: issued });

    h.now += 49 * 60_000;
    await push(h, registration, { sender });
    expect(h.apnsRequests()[1]?.headers.get("authorization")).toBe(first);

    h.now += 12 * 60_000;
    await push(h, registration, { sender });
    const renewed = h.apnsRequests()[2]?.headers.get("authorization") ?? "";
    expect(renewed).not.toBe(first);
    const again = await verifyJwt(renewed.slice("bearer ".length), h.apnsPublicKey, "ES256");
    expect(again.claims).toEqual({ iss: APNS_TEAM_ID, iat: h.nowSeconds });
  });
});

describe("FCM: the header mapping", () => {
  test("sends the token's message of high priority, the ttl from TTL, and no collapse key from Topic", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "fcm");
    const headers = { ttl: "172800", topic: "0193b0c27e1a7b3c9d2e4f5a6b7c8d9e", urgency: "normal" };
    const response = await push(h, registration, { sender, headers });
    expect(response.status).toBe(201);
    expect(response.headers.get("ttl")).toBe("172800");
    const request = h.fcmRequests()[0];
    expect(request?.method).toBe("POST");
    expect(request?.url.pathname).toBe(`/v1/projects/${FCM_PROJECT}/messages:send`);
    const message = fcmMessage(request);
    expect(message.token).toBe(FCM_TOKEN);
    expect(message.android).toEqual({ priority: "HIGH", ttl: "172800s" });
    for (const value of Object.values(message.data)) expect(value).toBeString();
  });

  test.each(["normal", "high"])("Urgency %s is HIGH", async (urgency) => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "fcm");
    await push(h, registration, { sender, headers: { urgency } });
    expect(fcmMessage(h.fcmRequests()[0]).android.priority).toBe("HIGH");
    expect(fcmMessage(h.fcmRequests()[0]).data.quiet).toBeUndefined();
  });

  test("a low Urgency is of normal priority with the one collapse key, and says that it is quiet, also without its body", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "fcm");
    await push(h, registration, { sender, headers: { urgency: "low", topic: "notifications_read" } });
    const quiet = { priority: "NORMAL", ttl: "60s", collapse_key: "quiet" };
    expect(fcmMessage(h.fcmRequests()[0]).android).toEqual(quiet);
    expect(fcmMessage(h.fcmRequests()[0]).data.quiet).toBe("true");
    await push(h, registration, { sender, body: randomBytes(MAX_BODY_BYTES), headers: { urgency: "low" } });
    expect(fcmMessage(h.fcmRequests()[1]).data).toEqual({ registration: registration.id, quiet: "true" });
    expect(fcmMessage(h.fcmRequests()[1]).android).toEqual(quiet);
  });

  test("TTL 0 is 0s, and a long TTL is capped", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "fcm");
    await push(h, registration, { sender, headers: { ttl: "0" } });
    expect(fcmMessage(h.fcmRequests()[0]).android).toEqual({ priority: "HIGH", ttl: "0s" });
    const response = await push(h, registration, { sender, headers: { ttl: "3000000" } });
    expect(response.headers.get("ttl")).toBe(String(MAX_TTL_SECONDS));
    expect(fcmMessage(h.fcmRequests()[1]).android.ttl).toBe(`${MAX_TTL_SECONDS}s`);
  });
});

describe("FCM: the access token", () => {
  test("comes from an RS256 assertion of the service account, verified with its public key, and is cached", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "fcm");
    await push(h, registration, { sender });
    expect(h.oauthRequests()).toHaveLength(1);
    const request = h.oauthRequests()[0];
    expect(request?.method).toBe("POST");
    expect(request?.headers.get("content-type")).toStartWith("application/x-www-form-urlencoded");
    const form = new URLSearchParams(request?.body);
    expect(form.get("grant_type")).toBe("urn:ietf:params:oauth:grant-type:jwt-bearer");
    const { header, claims } = await verifyJwt(form.get("assertion") ?? "", h.fcmPublicKey, "RS256");
    expect(header.alg).toBe("RS256");
    expect(claims.iss).toBe(FCM_CLIENT_EMAIL);
    expect(claims.scope).toBe("https://www.googleapis.com/auth/firebase.messaging");
    expect(claims.aud).toBe(OAUTH_TOKEN_URL);
    expect(claims.iat).toBe(h.nowSeconds);
    expect(claims.exp).toBeGreaterThan(h.nowSeconds);
    expect(claims.exp).toBeLessThanOrEqual(h.nowSeconds + 3600);
    expect(h.fcmRequests()[0]?.headers.get("authorization")).toBe("Bearer ya29.fake-access-token");

    h.now += 30 * 60_000;
    await push(h, registration, { sender });
    expect(h.oauthRequests()).toHaveLength(1);
    expect(h.fcmRequests()[1]?.headers.get("authorization")).toBe("Bearer ya29.fake-access-token");
  });

  test("is fetched again once it expired", async () => {
    const h = await harness();
    const { sender, registration } = await subscribed(h, "fcm");
    await push(h, registration, { sender });
    h.oauth = () => Response.json({ access_token: "ya29.second", expires_in: 3599, token_type: "Bearer" });
    h.now += 2 * 3600_000;
    await push(h, registration, { sender });
    expect(h.oauthRequests()).toHaveLength(2);
    const { claims } = await verifyJwt(
      new URLSearchParams(h.oauthRequests()[1]?.body).get("assertion") ?? "",
      h.fcmPublicKey,
      "RS256",
    );
    expect(claims.iat).toBe(h.nowSeconds);
    expect(h.fcmRequests()[1]?.headers.get("authorization")).toBe("Bearer ya29.second");
  });
});
