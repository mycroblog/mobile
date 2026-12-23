// The push relay of ADR-0005 as a Hono app, built from injected dependencies so the same code runs on Cloudflare
// Workers (src/worker.ts) and Bun (src/local.ts), and tests can inject fakes. It serves only /push/ (ADR-0005 §9):
//
// - POST   /push/registrations       {platform, token, vapidKey?} -> 201 {id, secret, endpoint}, or 429
// - PATCH  /push/registrations/{id}  Bearer secret, {token?, vapidKey?} -> 204
// - DELETE /push/registrations/{id}  Bearer secret -> 204
// - POST   /push/send/{id}           a Web Push message (RFC 8030 §5) with VAPID (RFC 8292) -> 201, forwarded
//
// It keeps no message body and logs none (ADR-0005 §2).

import { Hono } from "hono";
import { createApnsForwarder } from "./apns";
import type { Config } from "./config";
import { base64urlDecode, base64urlEncode, randomId, sha256 } from "./encoding";
import { createFcmForwarder } from "./fcm";
import type { Fetch, Forwarder, PushMessage } from "./message";
import type { Platform, Registration, Store } from "./store";
import { cryptoKeyForDevice, isP256PublicKey, readCredentials, verifyCredentials } from "./vapid";

export interface Dependencies {
  store: Store;
  config: Config;
  /** The fetch for calls to APNs, FCM, and Google's token endpoint. Defaults to the global fetch. */
  fetch?: Fetch;
  /** Milliseconds since the Unix epoch. Defaults to Date.now. */
  clock?: () => number;
  /** Whether the client at an address may register once more now. Without it there is no limit. */
  mayRegister?: (address: string) => Promise<boolean>;
}

/** RFC 8030 §7.2: a push service must accept a body of 4096 bytes. */
export const MAX_BODY_BYTES = 4096;
/** The longest TTL both APNs (30 days) and FCM (28 days) keep a message for; longer TTLs are answered with this. */
export const MAX_TTL_SECONDS = 2_419_200;
const MAX_REGISTRATION_BYTES = 8192;
const MAX_TOKEN_LENGTH = 4096;
const TOKEN_PATTERNS: Record<Platform, RegExp> = {
  // The device token is hexadecimal bytes in the APNs request path.
  apns: /^[0-9A-Fa-f]+$/,
  fcm: /^[A-Za-z0-9_:.-]+$/,
};

export function createApp(deps: Dependencies): Hono {
  const { store, config } = deps;
  const fetcher: Fetch = deps.fetch ?? ((input, init) => fetch(input, init));
  const clock = deps.clock ?? (() => Date.now());
  const seconds = () => Math.floor(clock() / 1000);
  const forwarders: Partial<Record<Platform, Forwarder>> = {};
  if (config.apns) forwarders.apns = createApnsForwarder(config.apns, fetcher, clock);
  if (config.fcm) forwarders.fcm = createFcmForwarder(config.fcm, fetcher, clock);

  const app = new Hono();

  app.post("/push/registrations", async (c) => {
    // Cloudflare sets the header and replaces what a client sent. The address goes nowhere but into the limit.
    const address = c.req.header("cf-connecting-ip");
    if (deps.mayRegister && address && !(await deps.mayRegister(network(address)))) {
      c.header("retry-after", "60");
      return c.json({ error: "too many registrations; try again later" }, 429);
    }
    const input = await readJson(c.req.raw);
    if (!input) return c.json({ error: "the body must be a JSON object" }, 400);
    const { platform, token, vapidKey } = input;
    if (platform !== "apns" && platform !== "fcm") return c.json({ error: "platform must be apns or fcm" }, 400);
    if (!forwarders[platform]) return c.json({ error: `this relay does not forward to ${platform}` }, 400);
    if (!validToken(platform, token)) return c.json({ error: "token is not a device token" }, 400);
    const key = await normalizeVapidKey(vapidKey);
    if (key === false) return c.json({ error: "vapidKey must be an uncompressed P-256 public key, base64url" }, 400);

    const id = randomId(16);
    const secret = randomId(32);
    await store.create({ id, secretHash: await sha256(secret), platform, token, vapidKey: key, createdAt: seconds() });
    c.header("location", `${config.origin}/push/registrations/${id}`);
    return c.json({ id, secret, endpoint: `${config.origin}/push/send/${id}` }, 201);
  });

  app.patch("/push/registrations/:id", async (c) => {
    const registration = await authorize(store, c.req.param("id"), c.req.header("authorization"));
    if (registration instanceof Response) return registration;
    const input = await readJson(c.req.raw);
    if (!input) return c.json({ error: "the body must be a JSON object" }, 400);
    const { token, vapidKey } = input;
    if (token === undefined && vapidKey === undefined) return c.json({ error: "give token or vapidKey" }, 400);
    if (token !== undefined && !validToken(registration.platform, token)) {
      return c.json({ error: "token is not a device token" }, 400);
    }
    const key = await normalizeVapidKey(vapidKey);
    if (key === false || (vapidKey !== undefined && key === null)) {
      return c.json({ error: "vapidKey must be an uncompressed P-256 public key, base64url" }, 400);
    }
    await store.update(registration.id, {
      ...(typeof token === "string" ? { token } : {}),
      ...(key ? { vapidKey: key } : {}),
    });
    return c.body(null, 204);
  });

  app.delete("/push/registrations/:id", async (c) => {
    const registration = await authorize(store, c.req.param("id"), c.req.header("authorization"));
    if (registration instanceof Response) return registration;
    await store.delete(registration.id);
    return c.body(null, 204);
  });

  app.post("/push/send/:id", async (c) => {
    const registration = await store.get(c.req.param("id"));
    if (!registration) return c.json({ error: "no such subscription" }, 404);
    if (registration.endedAt !== null) return c.json({ error: "the subscription has ended" }, 410);

    if (!registration.vapidKey) return c.json({ error: "the subscription has no VAPID key yet" }, 403);
    // RFC 8292 §4.2: no VAPID authentication is 401; invalid authentication, or a different key, is 403.
    const credentials = readCredentials(c.req.raw.headers);
    if (!credentials) {
      c.header("www-authenticate", "vapid");
      return c.json({ error: "VAPID authentication is required" }, 401);
    }
    const verified = await verifyCredentials(credentials, registration.vapidKey, config.origin, seconds());
    if (!verified.ok) return c.json({ error: `invalid VAPID authentication: ${verified.reason}` }, 403);

    // RFC 8030 §5.2: TTL is required; §5.4: Topic is at most 32 base64url characters.
    const ttlHeader = c.req.header("ttl")?.trim();
    if (!ttlHeader || !/^\d+$/.test(ttlHeader)) return c.json({ error: "TTL is required" }, 400);
    const ttl = Math.min(Number(ttlHeader), MAX_TTL_SECONDS);
    const topic = c.req.header("topic")?.trim() ?? null;
    if (topic !== null && !/^[A-Za-z0-9_-]{1,32}$/.test(topic)) {
      return c.json({ error: "Topic must be at most 32 base64url characters" }, 400);
    }

    const body = await readBody(c.req.raw, MAX_BODY_BYTES);
    if (!body) return c.json({ error: `the body is larger than ${MAX_BODY_BYTES} bytes` }, 413);

    await store.recordPush(registration.id, seconds(), verified.subject);

    const forwarder = forwarders[registration.platform];
    if (!forwarder) return c.json({ error: "this relay no longer forwards to the subscription's platform" }, 502);
    const message: PushMessage = {
      registrationId: registration.id,
      token: registration.token,
      ttl,
      topic,
      quiet: isQuiet(c.req.header("urgency")),
      contentEncoding: c.req.header("content-encoding")?.trim() || null,
      body,
      encryption: c.req.header("encryption")?.trim() || null,
      cryptoKey: cryptoKeyForDevice(c.req.header("crypto-key") ?? null),
    };
    const result = await forwarder.forward(message);
    switch (result.kind) {
      case "sent":
        c.header("location", `${config.origin}/push/messages/${randomId(16)}`);
        c.header("ttl", String(ttl));
        return c.body(null, 201);
      case "gone":
        await store.end(registration.id, seconds());
        return c.json({ error: "the subscription has ended" }, 410);
      case "retry":
        if (result.retryAfter) c.header("retry-after", result.retryAfter);
        return c.json({ error: "the device's push service is unavailable; retry later" }, 503);
      case "failed":
        return c.json({ error: "the device's push service refused the message" }, 502);
    }
  });

  return app;
}

/** RFC 8030 §5.3: a missing or unknown Urgency is normal. */
function isQuiet(urgency: string | undefined): boolean {
  return ["low", "very-low"].includes(urgency?.trim().toLowerCase() ?? "");
}

/** The IPv4 address, or the /64 network of an IPv6 address: one device has as many addresses of it as it likes. */
export function network(address: string): string {
  if (!address.includes(":")) return address;
  const [head = "", tail] = address.toLowerCase().split("::", 2);
  const groups = head ? head.split(":") : [];
  if (tail !== undefined) {
    const last = tail ? tail.split(":") : [];
    while (groups.length + last.length < 8) groups.push("0");
    groups.push(...last);
  }
  return `${groups
    .slice(0, 4)
    .map((group) => group.replace(/^0+(?=.)/, ""))
    .join(":")}::/64`;
}

async function authorize(
  store: Store,
  id: string,
  authorization: string | undefined,
): Promise<Registration | Response> {
  const registration = await store.get(id);
  if (!registration) return Response.json({ error: "no such registration" }, { status: 404 });
  const match = authorization?.match(/^Bearer\s+(\S+)$/i);
  if (!match?.[1] || (await sha256(match[1])) !== registration.secretHash) {
    return Response.json(
      { error: "the registration's secret is required" },
      { status: 401, headers: { "www-authenticate": "Bearer" } },
    );
  }
  return registration;
}

function validToken(platform: Platform, token: unknown): token is string {
  return typeof token === "string" && token.length <= MAX_TOKEN_LENGTH && TOKEN_PATTERNS[platform].test(token);
}

/** null when absent, false when invalid, else the key in unpadded base64url. */
async function normalizeVapidKey(value: unknown): Promise<string | null | false> {
  if (value === undefined || value === null) return null;
  if (typeof value !== "string" || !(await isP256PublicKey(value))) return false;
  const bytes = base64urlDecode(value);
  return bytes ? base64urlEncode(bytes) : false;
}

async function readJson(request: Request): Promise<Record<string, unknown> | null> {
  const bytes = await readBody(request, MAX_REGISTRATION_BYTES);
  if (!bytes) return null;
  try {
    const value: unknown = JSON.parse(new TextDecoder().decode(bytes));
    return typeof value === "object" && value !== null && !Array.isArray(value)
      ? (value as Record<string, unknown>)
      : null;
  } catch {
    return null;
  }
}

/** The body, or null when it is longer than limit bytes; it stops reading past the limit. */
async function readBody(request: Request, limit: number): Promise<Uint8Array | null> {
  const declared = Number(request.headers.get("content-length"));
  if (Number.isFinite(declared) && declared > limit) return null;
  if (!request.body) return new Uint8Array();
  const reader = request.body.getReader();
  const chunks: Uint8Array[] = [];
  let length = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    length += value.length;
    if (length > limit) {
      await reader.cancel();
      return null;
    }
    chunks.push(value);
  }
  const body = new Uint8Array(length);
  let offset = 0;
  for (const chunk of chunks) {
    body.set(chunk, offset);
    offset += chunk.length;
  }
  return body;
}
