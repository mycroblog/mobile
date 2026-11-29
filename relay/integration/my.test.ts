// A local my, subscribed through the relay, gets its Web Push accepted and forwarded to a fake APNs (the issue's
// third done-when). The test does what a device does: it makes the subscription's keys, registers with the relay,
// subscribes at my with the relay's endpoint, gives the relay my's VAPID key, and decrypts what reaches APNs.
import { afterAll, beforeAll, expect, test } from "bun:test";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { startRelay } from "../src/local";
import { fromB64url } from "../test/support/bytes";
import { apnsKey, verifyJwt } from "../test/support/jwt";
import { deviceKeys } from "../test/support/webpush";
import { api, registerClient, signIn } from "./my";

const certs = process.env.MY_CERTS;
if (!certs)
  throw new Error("set MY_CERTS to the directory of my's push-service.pem and .key (scripts/check/run.sh does)");

const ca = readFileSync(join(certs, "ca.pem"), "utf8");
const DEVICE_TOKEN = "f0e1d2c3b4a5968778695a4b3c2d1e0f".repeat(2);
const PUSH_TIMEOUT_MS = 45_000;

interface Received {
  path: string;
  headers: Headers;
  body: Record<string, unknown>;
}

const received: Received[] = [];
let waiting: (() => void) | undefined;
const fakeApns = Bun.serve({
  port: 0,
  hostname: "localhost",
  async fetch(request) {
    received.push({
      path: new URL(request.url).pathname,
      headers: request.headers,
      body: (await request.json()) as Record<string, unknown>,
    });
    waiting?.();
    return new Response(null, { status: 200, headers: { "apns-id": crypto.randomUUID() } });
  },
});

const key = await apnsKey();
const relay = startRelay({
  tls: {
    cert: readFileSync(join(certs, "push-service.pem"), "utf8"),
    key: readFileSync(join(certs, "push-service.key"), "utf8"),
  },
  vars: {
    APNS_KEY_ID: "INTEGRATN1",
    APNS_TEAM_ID: "TEAMINTEG1",
    APNS_PRIVATE_KEY: key.pem,
    APNS_ORIGIN: `http://localhost:${fakeApns.port}`,
  },
});

const cleanups: (() => Promise<unknown>)[] = [];
let hana = "";
let marco = "";

beforeAll(async () => {
  const clientId = await registerClient();
  hana = await signIn(clientId, "hana@demo.test", "demo-password-hana");
  marco = await signIn(clientId, "marco@demo.test", "demo-password-marco");
}, 30_000);

afterAll(async () => {
  for (const cleanup of cleanups.reverse()) await cleanup().catch(() => undefined);
  await relay.stop();
  fakeApns.stop(true);
});

function pushArrived(timeoutMs: number): Promise<Received> {
  return new Promise((resolve, reject) => {
    const check = () => {
      const push = received.find((r) => typeof r.body.body === "string");
      if (push) {
        clearTimeout(timer);
        waiting = undefined;
        resolve(push);
      }
    };
    const timer = setTimeout(() => {
      waiting = undefined;
      reject(
        new Error(`no push with a body reached the fake APNs in ${timeoutMs} ms; it saw ${JSON.stringify(received)}`),
      );
    }, timeoutMs);
    waiting = check;
    check();
  });
}

test(
  "a mention in my reaches the fake APNs through the relay, still encrypted for the device",
  async () => {
    expect(relay.origin).toBe(`https://localhost:${relay.port}`);
    const device = await deviceKeys();

    const registered = await fetch(`${relay.origin}/push/registrations`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ platform: "apns", token: DEVICE_TOKEN }),
      tls: { ca },
    });
    expect(registered.status).toBe(201);
    const registration = (await registered.json()) as { id: string; secret: string; endpoint: string };
    expect(registration.endpoint).toStartWith(`${relay.origin}/push/send/`);

    const subscribed = await api(hana, "PUT", "/push/subscription", {
      endpoint: registration.endpoint,
      keys: { p256dh: device.p256dh, auth: device.auth },
      alerts: ["mention"],
    });
    expect(subscribed.status).toBe(200);
    cleanups.push(() => api(hana, "DELETE", "/push/subscription"));
    const subscription = (await subscribed.json()) as { endpoint: string; server_key: string };
    expect(subscription.endpoint).toBe(registration.endpoint);
    expect(fromB64url(subscription.server_key)).toHaveLength(65);

    const patched = await fetch(`${relay.origin}/push/registrations/${registration.id}`, {
      method: "PATCH",
      headers: { "content-type": "application/json", authorization: `Bearer ${registration.secret}` },
      body: JSON.stringify({ vapidKey: subscription.server_key }),
      tls: { ca },
    });
    expect(patched.status).toBe(204);

    const posted = await api(marco, "POST", "/statuses", {
      text: "@hana the relay test says hello",
      visibility: "unlisted",
    });
    expect(posted.status).toBe(201);
    const status = (await posted.json()) as { id: string };
    cleanups.push(() => api(marco, "DELETE", `/statuses/${status.id}`));

    const push = await pushArrived(PUSH_TIMEOUT_MS);
    expect(push.path).toBe(`/3/device/${DEVICE_TOKEN}`);
    expect(push.headers.get("apns-priority")).toBe("10");
    expect(push.headers.get("apns-collapse-id")).toMatch(/^[0-9a-f]{32}$/);
    const authorization = push.headers.get("authorization") ?? "";
    const { claims } = await verifyJwt(authorization.replace(/^bearer /i, ""), key.publicKey, "ES256");
    expect(claims.iss).toBe("TEAMINTEG1");
    expect(push.body.registration).toBe(registration.id);
    expect(push.body.encoding).toBe("aes128gcm");

    const plaintext = await device.decrypt(fromB64url(String(push.body.body)));
    const message = JSON.parse(new TextDecoder().decode(plaintext)) as Record<string, unknown>;
    expect(message.notification_id).toBeString();
    expect(message.type).toBe("mention");

    const notification = await api(hana, "GET", `/notifications/${message.notification_id}`);
    expect(notification.status).toBe(200);
    expect(((await notification.json()) as { type: string }).type).toBe("mention");
  },
  PUSH_TIMEOUT_MS + 15_000,
);
