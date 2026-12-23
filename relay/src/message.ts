// What the relay forwards of a Web Push message, and the data keys both APNs and FCM carry to the device
// (ADR-0005 §4, §6, §7).

import { base64urlEncode } from "./encoding";

export interface PushMessage {
  registrationId: string;
  token: string;
  /** Seconds, already capped to what both APNs and FCM keep. */
  ttl: number;
  topic: string | null;
  /** Sent with a low Urgency: the device shows nothing for it (ADR-0005 §7). */
  quiet: boolean;
  contentEncoding: string | null;
  body: Uint8Array;
  /** The aesgcm Encryption header. */
  encryption: string | null;
  /** The aesgcm Crypto-Key header, without its p256ecdsa parameters. */
  cryptoKey: string | null;
}

export type ForwardResult =
  | { kind: "sent" }
  /** The token is gone for good; the registration ends. */
  | { kind: "gone" }
  /** A failure worth retrying later: 5xx, 429, a network failure, or credentials to renew. */
  | { kind: "retry"; retryAfter: string | null }
  /** A failure retrying does not mend. */
  | { kind: "failed" };

/** The fetch the relay calls APNs, FCM, and Google's token endpoint with. */
export type Fetch = (input: string | URL | Request, init?: RequestInit) => Promise<Response>;

export interface Forwarder {
  forward(message: PushMessage): Promise<ForwardResult>;
}

/**
 * The device's data: always the registration ID; with the body, also its encoding, the base64url body, and the
 * aesgcm headers. Without the body, the device fetches its notifications (ADR-0005 §4). A quiet message says so, as the
 * device cannot tell it by a body that it cannot read.
 */
export function messageData(message: PushMessage, withBody: boolean): Record<string, string> {
  const data: Record<string, string> = { registration: message.registrationId };
  if (message.quiet) data.quiet = "true";
  if (!withBody) return data;
  if (message.contentEncoding) data.encoding = message.contentEncoding;
  data.body = base64urlEncode(message.body);
  if (message.encryption) data.encryption = message.encryption;
  if (message.cryptoKey) data.cryptoKey = message.cryptoKey;
  return data;
}

export function byteLength(text: string): number {
  return new TextEncoder().encode(text).length;
}
