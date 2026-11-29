// What a device does with Web Push (RFC 8291): it makes a P-256 key pair and an authentication secret per
// subscription, and decrypts an aes128gcm message (RFC 8188) of a single record with them.
import { b64url, concat, randomBytes, utf8 } from "./bytes";

export interface DeviceKeys {
  /** The device's public key, uncompressed P-256, base64url (`keys.p256dh`). */
  p256dh: string;
  /** The 16-byte authentication secret, base64url (`keys.auth`). */
  auth: string;
  decrypt(message: Uint8Array): Promise<Uint8Array>;
}

export interface Secrets {
  privateKey: CryptoKey;
  /** The device's public key, uncompressed. */
  uaPublic: Uint8Array<ArrayBuffer>;
  authSecret: Uint8Array<ArrayBuffer>;
}

async function hkdf(
  salt: Uint8Array<ArrayBuffer>,
  ikm: Uint8Array<ArrayBuffer>,
  info: Uint8Array<ArrayBuffer>,
  bytes: number,
): Promise<Uint8Array<ArrayBuffer>> {
  const key = await crypto.subtle.importKey("raw", ikm, "HKDF", false, ["deriveBits"]);
  return new Uint8Array(await crypto.subtle.deriveBits({ name: "HKDF", hash: "SHA-256", salt, info }, key, bytes * 8));
}

/** Decrypts an aes128gcm Web Push message of a single record (RFC 8291 §3.4, RFC 8188 §2). */
export async function decryptAes128gcm(message: Uint8Array, { privateKey, uaPublic, authSecret }: Secrets) {
  const view = new DataView(message.buffer, message.byteOffset, message.byteLength);
  const salt = message.slice(0, 16);
  const recordSize = view.getUint32(16);
  const idLength = message[20] ?? 0;
  const asPublic = message.slice(21, 21 + idLength);
  const ciphertext = message.slice(21 + idLength);
  if (idLength !== 65) throw new Error(`the keyid is ${idLength} bytes, not an uncompressed P-256 key`);
  if (ciphertext.length > recordSize) throw new Error("more than one record");

  const senderKey = await crypto.subtle.importKey("raw", asPublic, { name: "ECDH", namedCurve: "P-256" }, false, []);
  const ecdhSecret = new Uint8Array(
    await crypto.subtle.deriveBits({ name: "ECDH", public: senderKey }, privateKey, 256),
  );
  const ikm = await hkdf(authSecret, ecdhSecret, concat(utf8("WebPush: info\0"), uaPublic, asPublic), 32);
  const cek = await hkdf(salt, ikm, utf8("Content-Encoding: aes128gcm\0"), 16);
  const nonce = await hkdf(salt, ikm, utf8("Content-Encoding: nonce\0"), 12);
  const key = await crypto.subtle.importKey("raw", cek, "AES-GCM", false, ["decrypt"]);
  const padded = new Uint8Array(await crypto.subtle.decrypt({ name: "AES-GCM", iv: nonce }, key, ciphertext));

  let end = padded.length - 1;
  while (end >= 0 && padded[end] === 0) end--;
  if (padded[end] !== 2) throw new Error("the record is not the last record (no 0x02 delimiter)");
  return padded.slice(0, end);
}

export async function deviceKeys(): Promise<DeviceKeys> {
  const pair = await crypto.subtle.generateKey({ name: "ECDH", namedCurve: "P-256" }, true, ["deriveBits"]);
  const secrets: Secrets = {
    privateKey: pair.privateKey,
    uaPublic: new Uint8Array(await crypto.subtle.exportKey("raw", pair.publicKey)),
    authSecret: randomBytes(16),
  };
  return {
    p256dh: b64url(secrets.uaPublic),
    auth: b64url(secrets.authSecret),
    decrypt: (message) => decryptAes128gcm(message, secrets),
  };
}
