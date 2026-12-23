// The relay in-process with fake APNs, FCM and Google OAuth behind its injected fetch, an injected clock, and an
// in-memory database. The fakes record every request and answer what a test sets.
import { createApp } from "../../src/app";
import { readConfig } from "../../src/config";
import { createSqlStore } from "../../src/store";
import { b64url, randomBytes } from "./bytes";
import { apnsKey, type Json, serviceAccountKey, type VapidSigner, vapidSigner } from "./jwt";
import { TestDatabase } from "./sqlite";

export const ORIGIN = "https://relay.test";
export const APNS_ORIGIN = "https://apns.fake";
export const FCM_ORIGIN = "https://fcm.fake";
export const OAUTH_TOKEN_URL = "https://oauth.fake/token";
export const APNS_KEY_ID = "ABC123DEFG";
export const APNS_TEAM_ID = "TEAM987654";
export const FCM_PROJECT = "mycroblog-test";
export const FCM_CLIENT_EMAIL = "relay@mycroblog-test.iam.gserviceaccount.test";
/** 2026-11-29T12:00:00Z, a whole second. */
export const START = Date.UTC(2026, 10, 29, 12, 0, 0);

export interface Recorded {
  url: URL;
  method: string;
  headers: Headers;
  body: string;
}

type Answer = (request: Recorded) => Response | Promise<Response>;

export const ok = (): Response => new Response(null, { status: 200 });

const keys = Promise.all([apnsKey(), serviceAccountKey()]);

export interface Harness {
  app: ReturnType<typeof createApp>;
  db: TestDatabase;
  /** Epoch milliseconds the relay's clock answers; tests move it. */
  now: number;
  readonly nowSeconds: number;
  apnsPublicKey: CryptoKey;
  fcmPublicKey: CryptoKey;
  requests: Recorded[];
  apns: Answer;
  fcm: Answer;
  oauth: Answer;
  apnsRequests(): Recorded[];
  fcmRequests(): Recorded[];
  oauthRequests(): Recorded[];
}

export interface Options {
  apns?: boolean;
  fcm?: boolean;
  vars?: Record<string, string | undefined>;
  mayRegister?: (address: string) => Promise<boolean>;
}

export async function harness(options: Options = {}): Promise<Harness> {
  const [apnsKeys, fcmKeys] = await keys;
  const vars: Record<string, string | undefined> = { ORIGIN };
  if (options.apns ?? true) {
    Object.assign(vars, {
      APNS_KEY_ID,
      APNS_TEAM_ID,
      APNS_PRIVATE_KEY: apnsKeys.pem,
      APNS_ORIGIN,
    });
  }
  if (options.fcm ?? true) {
    Object.assign(vars, {
      FCM_SERVICE_ACCOUNT: JSON.stringify({
        type: "service_account",
        project_id: FCM_PROJECT,
        client_email: FCM_CLIENT_EMAIL,
        private_key: fcmKeys.pem,
      }),
      FCM_ORIGIN,
      OAUTH_TOKEN_URL,
    });
  }
  Object.assign(vars, options.vars);

  const db = new TestDatabase();
  const requests: Recorded[] = [];
  const h: Harness = {
    app: undefined as unknown as Harness["app"],
    db,
    now: START,
    get nowSeconds() {
      return Math.floor(h.now / 1000);
    },
    apnsPublicKey: apnsKeys.publicKey,
    fcmPublicKey: fcmKeys.publicKey,
    requests,
    apns: ok,
    fcm: () => Response.json({ name: `projects/${FCM_PROJECT}/messages/1` }),
    oauth: () => Response.json({ access_token: "ya29.fake-access-token", expires_in: 3599, token_type: "Bearer" }),
    apnsRequests: () => requests.filter((r) => r.url.origin === APNS_ORIGIN),
    fcmRequests: () => requests.filter((r) => r.url.origin === FCM_ORIGIN),
    oauthRequests: () => requests.filter((r) => r.url.href === OAUTH_TOKEN_URL),
  };
  const fetch = async (input: string | URL | Request, init?: RequestInit): Promise<Response> => {
    const request = new Request(input, init);
    const recorded: Recorded = {
      url: new URL(request.url),
      method: request.method,
      headers: request.headers,
      body: await request.text(),
    };
    requests.push(recorded);
    if (recorded.url.origin === APNS_ORIGIN) return h.apns(recorded);
    if (recorded.url.origin === FCM_ORIGIN) return h.fcm(recorded);
    if (recorded.url.href === OAUTH_TOKEN_URL) return h.oauth(recorded);
    throw new TypeError(`fetch failed: no fake answers ${request.url}`);
  };
  h.app = createApp({
    store: createSqlStore(db),
    config: readConfig(vars),
    fetch,
    clock: () => h.now,
    ...(options.mayRegister ? { mayRegister: options.mayRegister } : {}),
  });
  return h;
}

export const APNS_TOKEN = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90";
export const FCM_TOKEN = "fcm-token_1:APA91bExample.Token-abc";

export interface Registration {
  id: string;
  secret: string;
  endpoint: string;
}

export function call(h: Harness, method: string, path: string, init: RequestInit = {}): Promise<Response> {
  return Promise.resolve(h.app.fetch(new Request(new URL(path, ORIGIN), { method, ...init })));
}

export function postJson(h: Harness, path: string, body: unknown, headers: Record<string, string> = {}) {
  return call(h, "POST", path, {
    headers: { "content-type": "application/json", ...headers },
    body: typeof body === "string" ? body : JSON.stringify(body),
  });
}

export async function register(
  h: Harness,
  platform: "apns" | "fcm",
  token: string,
  vapidKey?: string,
): Promise<Registration> {
  const response = await postJson(h, "/push/registrations", { platform, token, ...(vapidKey ? { vapidKey } : {}) });
  if (response.status !== 201) throw new Error(`registration answered ${response.status}: ${await response.text()}`);
  return (await response.json()) as Registration;
}

export function patch(h: Harness, id: string, secret: string | undefined, body: unknown): Promise<Response> {
  return call(h, "PATCH", `/push/registrations/${id}`, {
    headers: {
      "content-type": "application/json",
      ...(secret === undefined ? {} : { authorization: `Bearer ${secret}` }),
    },
    body: JSON.stringify(body),
  });
}

/** A registration with a sender's VAPID key registered, ready to receive. */
export async function subscribed(
  h: Harness,
  platform: "apns" | "fcm",
  token = platform === "apns" ? APNS_TOKEN : FCM_TOKEN,
) {
  const sender = await vapidSigner();
  const registration = await register(h, platform, token, sender.publicKey);
  return { sender, registration };
}

export interface PushOptions {
  sender?: VapidSigner;
  /** How the VAPID token is sent: RFC 8292 `vapid`, the older draft `WebPush` with Crypto-Key, or not at all. */
  scheme?: "vapid" | "webpush" | "none";
  /** Claims to send instead of the default valid ones, merged over them; `undefined` removes a claim. */
  claims?: Json;
  /** The key to name in the Authorization header instead of the sender's. */
  key?: string;
  /** A token to send as is, instead of one signed by the sender. */
  jwt?: string;
  body?: Uint8Array<ArrayBuffer>;
  headers?: Record<string, string>;
}

export function defaultClaims(h: Harness): Json {
  return { aud: ORIGIN, exp: h.nowSeconds + 12 * 3600, sub: "mailto:push@sender.test" };
}

export async function push(h: Harness, registration: Registration, options: PushOptions = {}): Promise<Response> {
  const headers: Record<string, string> = { ttl: "60", "content-encoding": "aes128gcm", ...options.headers };
  const scheme = options.scheme ?? "vapid";
  if (scheme !== "none") {
    const sender = options.sender;
    if (!sender) throw new Error("a signed push needs a sender");
    const claims = Object.fromEntries(
      Object.entries({ ...defaultClaims(h), ...options.claims }).filter(([, v]) => v !== undefined),
    );
    const jwt = options.jwt ?? (await sender.sign(claims));
    const key = options.key ?? sender.publicKey;
    if (scheme === "vapid") {
      headers.authorization = `vapid t=${jwt}, k=${key}`;
    } else {
      headers.authorization = `WebPush ${jwt}`;
      headers["crypto-key"] = headers["crypto-key"] ? `${headers["crypto-key"]};p256ecdsa=${key}` : `p256ecdsa=${key}`;
    }
  }
  return call(h, "POST", new URL(registration.endpoint).pathname, {
    headers,
    body: options.body ?? randomBytes(120),
  });
}

export function json(recorded: Recorded): Json {
  return JSON.parse(recorded.body) as Json;
}

export function newVapidKey(): Promise<string> {
  return vapidSigner().then((s) => s.publicKey);
}

export function hexToken(): string {
  return Buffer.from(randomBytes(32)).toString("hex");
}

export { b64url };
