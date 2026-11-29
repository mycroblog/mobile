// JSON Web Tokens signed and verified with WebCrypto: the VAPID tokens a push service receives (RFC 8292), and the
// provider tokens the fakes of APNs and FCM verify.
import { b64url, fromB64url, utf8 } from "./bytes";

export type Alg = "ES256" | "RS256";
export type Json = Record<string, unknown>;

function params(alg: Alg): EcdsaParams | AlgorithmIdentifier {
  return alg === "ES256" ? { name: "ECDSA", hash: "SHA-256" } : { name: "RSASSA-PKCS1-v1_5" };
}

export async function signJwt(header: Json, claims: Json, key: CryptoKey, alg: Alg): Promise<string> {
  const input = `${b64url(utf8(JSON.stringify(header)))}.${b64url(utf8(JSON.stringify(claims)))}`;
  const signature = new Uint8Array(await crypto.subtle.sign(params(alg), key, utf8(input)));
  return `${input}.${b64url(signature)}`;
}

/** Verifies the signature of `jwt` with `key` and returns its parts; throws when it is malformed or forged. */
export async function verifyJwt(jwt: string, key: CryptoKey, alg: Alg): Promise<{ header: Json; claims: Json }> {
  const parts = jwt.split(".");
  if (parts.length !== 3) throw new Error(`not a JWT: ${jwt}`);
  const [h, c, s] = parts as [string, string, string];
  const ok = await crypto.subtle.verify(params(alg), key, fromB64url(s), utf8(`${h}.${c}`));
  if (!ok) throw new Error("the JWT signature does not verify");
  const decode = (part: string) => JSON.parse(new TextDecoder().decode(fromB64url(part))) as Json;
  return { header: decode(h), claims: decode(c) };
}

/** A VAPID key pair of an application server, as my or Mastodon holds one. */
export interface VapidSigner {
  /** The public key, uncompressed P-256, base64url. */
  publicKey: string;
  sign(claims: Json, header?: Json): Promise<string>;
}

export async function vapidSigner(): Promise<VapidSigner> {
  const pair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const raw = new Uint8Array(await crypto.subtle.exportKey("raw", pair.publicKey));
  return {
    publicKey: b64url(raw),
    sign: (claims, header = { typ: "JWT", alg: "ES256" }) => signJwt(header, claims, pair.privateKey, "ES256"),
  };
}

export function pem(label: string, der: ArrayBuffer): string {
  const lines = btoa(String.fromCharCode(...new Uint8Array(der))).match(/.{1,64}/g) ?? [];
  return `-----BEGIN ${label}-----\n${lines.join("\n")}\n-----END ${label}-----\n`;
}

/** A P-256 key for APNs token authentication: the private key as PKCS#8 PEM, as Apple's .p8 file holds it. */
export async function apnsKey(): Promise<{ pem: string; publicKey: CryptoKey }> {
  const pair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  return {
    pem: pem("PRIVATE KEY", await crypto.subtle.exportKey("pkcs8", pair.privateKey)),
    publicKey: pair.publicKey,
  };
}

/** An RSA key of a Google service account: the private key as PKCS#8 PEM, as its JSON key file holds it. */
export async function serviceAccountKey(): Promise<{ pem: string; publicKey: CryptoKey }> {
  const pair = await crypto.subtle.generateKey(
    { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
    true,
    ["sign", "verify"],
  );
  return {
    pem: pem("PRIVATE KEY", await crypto.subtle.exportKey("pkcs8", pair.privateKey)),
    publicKey: pair.publicKey,
  };
}
