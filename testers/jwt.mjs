// The JSON Web Tokens (RFC 7515) of the page: the ones it signs for Apple and Google, and the one of Cloudflare Access
// that it verifies.
const encode = (bytes) => btoa(String.fromCharCode(...bytes)).replaceAll("+", "-").replaceAll("/", "_").replace(/=+$/, "");
const decode = (text) => Uint8Array.from(atob(text.replaceAll("-", "+").replaceAll("_", "/")), (one) => one.charCodeAt(0));
const utf8 = (text) => new TextEncoder().encode(text);

const ALGORITHMS = {
  ES256: [{ name: "ECDSA", namedCurve: "P-256" }, { name: "ECDSA", hash: "SHA-256" }],
  RS256: [{ name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, { name: "RSASSA-PKCS1-v1_5" }],
};

/** Signs the claims with a PKCS#8 key in PEM. */
export async function sign(pem, header, claims) {
  const [imported, signed] = ALGORITHMS[header.alg];
  const der = Uint8Array.from(atob(pem.replace(/-----[^-]+-----|\s/g, "")), (one) => one.charCodeAt(0));
  const key = await crypto.subtle.importKey("pkcs8", der, imported, false, ["sign"]);
  const input = [header, claims].map((part) => encode(utf8(JSON.stringify(part)))).join(".");
  return `${input}.${encode(new Uint8Array(await crypto.subtle.sign(signed, key, utf8(input))))}`;
}

/** Whether Cloudflare Access let this request through to the application `aud` of the team, by the token that it adds. */
export async function allowed(token, { team, aud, fetch, now }) {
  if (!team || !aud || !token) return false;
  try {
    const [head, body, signature] = token.split(".");
    const [header, claims] = [head, body].map((part) => JSON.parse(new TextDecoder().decode(decode(part))));
    const seconds = now / 1000;
    if (header.alg !== "RS256" || claims.iss !== team || ![claims.aud].flat().includes(aud)) return false;
    if (!(claims.exp > seconds) || claims.nbf > seconds) return false;
    const answer = await fetch(`${team}/cdn-cgi/access/certs`);
    const jwk = (await answer.json()).keys.find(({ kid }) => kid === header.kid);
    if (!jwk) return false;
    const [imported, verified] = ALGORITHMS.RS256;
    const { kty, n, e } = jwk;
    const key = await crypto.subtle.importKey("jwk", { kty, n, e }, imported, false, ["verify"]);
    return await crypto.subtle.verify(verified, key, decode(signature), utf8(`${head}.${body}`));
  } catch {
    return false;
  }
}
