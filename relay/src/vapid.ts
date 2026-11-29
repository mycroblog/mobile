// VAPID (RFC 8292): reading the sender's credentials from a push request and checking them against the key the
// registration is restricted to (§4.2). Two forms are read: "Authorization: vapid t=<JWT>, k=<key>" (§3), and the
// older draft form "Authorization: WebPush <JWT>" with "Crypto-Key: p256ecdsa=<key>", which Mastodon sends with aesgcm.

import { base64urlDecode, equalBytes, fromUtf8, utf8 } from "./encoding";

/** How far ahead of the relay's clock a sender's clock may be when it sets "exp" to 24 hours. */
const EXPIRY_SKEW_SECONDS = 300;
const MAX_EXPIRY_SECONDS = 24 * 60 * 60;

export interface VapidCredentials {
  token: string;
  key: string;
}

/**
 * The credentials of a request, or null when it carries no VAPID authentication at all. A request in either form
 * with a missing token or key yields empty strings, which verification refuses.
 */
export function readCredentials(headers: Headers): VapidCredentials | null {
  const authorization = headers.get("authorization")?.trim();
  if (!authorization) return null;
  const space = authorization.search(/\s/);
  const scheme = (space < 0 ? authorization : authorization.slice(0, space)).toLowerCase();
  const rest = space < 0 ? "" : authorization.slice(space).trim();
  if (scheme === "vapid") {
    const params = parseParams(rest, ",");
    return { token: params.get("t") ?? "", key: params.get("k") ?? "" };
  }
  if (scheme === "webpush") {
    return { token: rest, key: cryptoKeyParam(headers.get("crypto-key"), "p256ecdsa") ?? "" };
  }
  return null;
}

/** The Crypto-Key header without its p256ecdsa parameters, which must not reach the device (RFC 8292 §4.2). */
export function cryptoKeyForDevice(value: string | null): string | null {
  if (!value) return null;
  const kept = value
    .split(",")
    .map((entry) =>
      entry
        .split(";")
        .map((param) => param.trim())
        .filter((param) => param !== "" && !/^p256ecdsa\s*=/i.test(param))
        .join(";"),
    )
    .filter((entry) => entry !== "");
  return kept.length > 0 ? kept.join(",") : null;
}

export type VapidResult = { ok: true; subject: string | null } | { ok: false; reason: string };

/**
 * Checks a VAPID token: its key is the registered one, it is ES256 and signed by that key, "aud" is the relay's
 * origin, and "exp" is in the future and at most 24 hours ahead (RFC 8292 §2, §4.2).
 */
export async function verifyCredentials(
  credentials: VapidCredentials,
  registeredKey: string,
  origin: string,
  nowSeconds: number,
): Promise<VapidResult> {
  const key = base64urlDecode(credentials.key);
  const registered = base64urlDecode(registeredKey);
  if (!key || !registered || !equalBytes(key, registered)) return { ok: false, reason: "key mismatch" };

  const parts = credentials.token.split(".");
  if (parts.length !== 3) return { ok: false, reason: "malformed token" };
  const [headerPart, claimsPart, signaturePart] = parts as [string, string, string];
  const header = decodeJson(headerPart);
  const claims = decodeJson(claimsPart);
  const signature = base64urlDecode(signaturePart);
  if (!header || !claims || !signature) return { ok: false, reason: "malformed token" };
  if (header.alg !== "ES256") return { ok: false, reason: "not ES256" };

  let publicKey: CryptoKey;
  try {
    publicKey = await crypto.subtle.importKey("raw", key, { name: "ECDSA", namedCurve: "P-256" }, false, ["verify"]);
  } catch {
    return { ok: false, reason: "invalid key" };
  }
  const signed = await crypto.subtle.verify(
    { name: "ECDSA", hash: "SHA-256" },
    publicKey,
    signature,
    utf8(`${headerPart}.${claimsPart}`),
  );
  if (!signed) return { ok: false, reason: "bad signature" };

  if (claims.aud !== origin) return { ok: false, reason: "audience" };
  const exp = claims.exp;
  if (typeof exp !== "number" || exp <= nowSeconds) return { ok: false, reason: "expired" };
  if (exp > nowSeconds + MAX_EXPIRY_SECONDS + EXPIRY_SKEW_SECONDS) return { ok: false, reason: "expiry too far" };
  return { ok: true, subject: typeof claims.sub === "string" ? claims.sub.slice(0, 256) : null };
}

/** Whether a base64url string is an uncompressed P-256 public key. */
export async function isP256PublicKey(text: string): Promise<boolean> {
  const bytes = base64urlDecode(text);
  if (bytes?.length !== 65 || bytes[0] !== 0x04) return false;
  try {
    await crypto.subtle.importKey("raw", bytes, { name: "ECDSA", namedCurve: "P-256" }, false, ["verify"]);
    return true;
  } catch {
    return false;
  }
}

function decodeJson(part: string): Record<string, unknown> | null {
  const bytes = base64urlDecode(part);
  if (!bytes) return null;
  try {
    const value: unknown = JSON.parse(fromUtf8(bytes));
    return typeof value === "object" && value !== null && !Array.isArray(value)
      ? (value as Record<string, unknown>)
      : null;
  } catch {
    return null;
  }
}

function parseParams(text: string, separator: string): Map<string, string> {
  const params = new Map<string, string>();
  for (const param of text.split(separator)) {
    const eq = param.indexOf("=");
    if (eq < 0) continue;
    const name = param.slice(0, eq).trim().toLowerCase();
    const value = param
      .slice(eq + 1)
      .trim()
      .replace(/^"(.*)"$/, "$1");
    if (!params.has(name)) params.set(name, value);
  }
  return params;
}

function cryptoKeyParam(value: string | null, name: string): string | null {
  if (!value) return null;
  for (const entry of value.split(",")) {
    const found = parseParams(entry, ";").get(name);
    if (found) return found;
  }
  return null;
}
