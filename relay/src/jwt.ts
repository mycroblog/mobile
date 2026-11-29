// Signing the JWTs the relay sends: ES256 for the APNs provider token, RS256 for the Google OAuth assertion (RFC 7515).
// WebCrypto's ECDSA signature is r || s, the form JWS ES256 uses (RFC 7518 §3.4).

import { base64urlEncode, pemToDer, utf8 } from "./encoding";

export type SigningAlgorithm = "ES256" | "RS256";

export async function importSigningKey(pem: string, alg: SigningAlgorithm): Promise<CryptoKey> {
  const algorithm =
    alg === "ES256" ? { name: "ECDSA", namedCurve: "P-256" } : { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" };
  return crypto.subtle.importKey("pkcs8", pemToDer(pem), algorithm, false, ["sign"]);
}

export async function signJwt(
  key: CryptoKey,
  header: Record<string, unknown>,
  claims: Record<string, unknown>,
): Promise<string> {
  const input = `${base64urlEncode(utf8(JSON.stringify(header)))}.${base64urlEncode(utf8(JSON.stringify(claims)))}`;
  const algorithm = header.alg === "ES256" ? { name: "ECDSA", hash: "SHA-256" } : { name: "RSASSA-PKCS1-v1_5" };
  const signature = new Uint8Array(await crypto.subtle.sign(algorithm, key, utf8(input)));
  return `${input}.${base64urlEncode(signature)}`;
}
