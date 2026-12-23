// Forwarding to FCM HTTP v1 as a data message (Firebase: "projects.messages", "ErrorCode", "Manage registration
// tokens"), authorized by an OAuth 2.0 access token from a service account JWT (Google: "Using OAuth 2.0 for
// Server to Server Applications").

import type { FcmConfig } from "./config";
import { importSigningKey, signJwt } from "./jwt";
import { byteLength, type Fetch, type Forwarder, type ForwardResult, messageData, type PushMessage } from "./message";

/** The largest FCM message payload, in bytes; the relay counts its data map as JSON, which is at least as large. */
export const FCM_MAX_DATA = 4096;
const SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
/** Google: an assertion's exp is at most 1 hour after iat. */
const ASSERTION_LIFETIME_SECONDS = 3600;
/** Renew the access token this long before it expires. */
const RENEW_BEFORE_SECONDS = 300;

export function createFcmForwarder(config: FcmConfig, fetcher: Fetch, now: () => number): Forwarder {
  let key: Promise<CryptoKey> | null = null;
  let access: { value: string; expiresAt: number } | null = null;

  async function accessToken(): Promise<string | null> {
    const seconds = Math.floor(now() / 1000);
    if (access && seconds < access.expiresAt - RENEW_BEFORE_SECONDS) return access.value;
    key ??= importSigningKey(config.privateKey, "RS256");
    const assertion = await signJwt(
      await key,
      { alg: "RS256", typ: "JWT" },
      {
        iss: config.clientEmail,
        scope: SCOPE,
        aud: config.tokenUrl,
        iat: seconds,
        exp: seconds + ASSERTION_LIFETIME_SECONDS,
      },
    );
    const response = await fetcher(config.tokenUrl, {
      method: "POST",
      headers: { "content-type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion }),
    });
    if (!response.ok) {
      console.warn(`fcm: the token endpoint answered ${response.status}`);
      return null;
    }
    const body = (await response.json()) as { access_token?: unknown; expires_in?: unknown };
    if (typeof body.access_token !== "string") return null;
    const expiresIn = typeof body.expires_in === "number" ? body.expires_in : ASSERTION_LIFETIME_SECONDS;
    access = { value: body.access_token, expiresAt: seconds + expiresIn };
    return access.value;
  }

  return {
    async forward(message: PushMessage): Promise<ForwardResult> {
      let data = messageData(message, true);
      if (byteLength(JSON.stringify(data)) > FCM_MAX_DATA) data = messageData(message, false);
      // FCM keeps messages of only four keys for an unreachable device, so the Topic is no key, and what shows nothing
      // has the only one (ADR-0005 §7).
      const ttl = `${message.ttl}s`;
      const android = message.quiet ? { priority: "NORMAL", ttl, collapse_key: "quiet" } : { priority: "HIGH", ttl };

      let response: Response;
      try {
        const token = await accessToken();
        if (!token) return { kind: "retry", retryAfter: null };
        response = await fetcher(`${config.origin}/v1/projects/${config.projectId}/messages:send`, {
          method: "POST",
          headers: { authorization: `Bearer ${token}`, "content-type": "application/json" },
          body: JSON.stringify({ message: { token: message.token, data, android } }),
        });
      } catch {
        return { kind: "retry", retryAfter: null };
      }
      if (response.ok) return { kind: "sent" };

      const code = await readErrorCode(response);
      console.warn(`fcm: ${response.status} ${code ?? ""} for ${message.registrationId}`);
      // Only the FcmError code, not a bare 404, which a wrong project ID would also give for every token.
      if (code === "UNREGISTERED") return { kind: "gone" };
      if (response.status === 401) {
        access = null;
        return { kind: "retry", retryAfter: null };
      }
      if (response.status === 429 || response.status >= 500) {
        return { kind: "retry", retryAfter: response.headers.get("retry-after") };
      }
      return { kind: "failed" };
    },
  };
}

/** The FcmError code in the details of a google.rpc error response. */
async function readErrorCode(response: Response): Promise<string | null> {
  try {
    const body = (await response.json()) as { error?: { details?: unknown } };
    const details = Array.isArray(body.error?.details) ? body.error.details : [];
    for (const detail of details as Record<string, unknown>[]) {
      const code = detail.errorCode ?? detail.error_code;
      if (typeof code === "string") return code;
    }
    return null;
  } catch {
    return null;
  }
}
