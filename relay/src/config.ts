// The relay's configuration, read from string variables: Worker vars and secrets on Workers, the environment locally.
// A platform whose credentials are not all given is off: registrations for it are refused.

export interface ApnsConfig {
  origin: string;
  topic: string;
  keyId: string;
  teamId: string;
  /** The .p8 signing key, PKCS#8 PEM. */
  privateKey: string;
}

export interface FcmConfig {
  origin: string;
  tokenUrl: string;
  projectId: string;
  clientEmail: string;
  /** The service account's private key, PKCS#8 PEM. */
  privateKey: string;
}

export interface Config {
  /** The relay's origin, e.g. https://mobile.mycroblog.dev: endpoints are built from it and VAPID "aud" must equal it. */
  origin: string;
  apns: ApnsConfig | null;
  fcm: FcmConfig | null;
}

export type ConfigVars = Record<string, string | undefined>;

export const DEFAULTS = {
  APNS_ORIGIN: "https://api.push.apple.com",
  APNS_TOPIC: "dev.mycroblog.app",
  FCM_ORIGIN: "https://fcm.googleapis.com",
  OAUTH_TOKEN_URL: "https://oauth2.googleapis.com/token",
} as const;

/**
 * Reads ORIGIN; APNS_KEY_ID, APNS_TEAM_ID, APNS_PRIVATE_KEY, and optionally APNS_ORIGIN and APNS_TOPIC; and
 * FCM_SERVICE_ACCOUNT (the service account JSON), and optionally FCM_ORIGIN and OAUTH_TOKEN_URL.
 */
export function readConfig(vars: ConfigVars): Config {
  const origin = vars.ORIGIN;
  if (!origin) throw new Error("ORIGIN is not set: set it to the relay's origin, e.g. https://mobile.mycroblog.dev");
  if (new URL(origin).origin !== origin) throw new Error(`ORIGIN must be an origin, without a path: ${origin}`);

  const apns =
    vars.APNS_KEY_ID && vars.APNS_TEAM_ID && vars.APNS_PRIVATE_KEY
      ? {
          origin: vars.APNS_ORIGIN || DEFAULTS.APNS_ORIGIN,
          topic: vars.APNS_TOPIC || DEFAULTS.APNS_TOPIC,
          keyId: vars.APNS_KEY_ID,
          teamId: vars.APNS_TEAM_ID,
          privateKey: vars.APNS_PRIVATE_KEY,
        }
      : null;

  let fcm: FcmConfig | null = null;
  if (vars.FCM_SERVICE_ACCOUNT) {
    const account = JSON.parse(vars.FCM_SERVICE_ACCOUNT) as Record<string, unknown>;
    const { project_id, client_email, private_key } = account;
    if (typeof project_id !== "string" || typeof client_email !== "string" || typeof private_key !== "string") {
      throw new Error("FCM_SERVICE_ACCOUNT must be a service account JSON with project_id, client_email, private_key");
    }
    fcm = {
      origin: vars.FCM_ORIGIN || DEFAULTS.FCM_ORIGIN,
      tokenUrl: vars.OAUTH_TOKEN_URL || DEFAULTS.OAUTH_TOKEN_URL,
      projectId: project_id,
      clientEmail: client_email,
      privateKey: private_key,
    };
  }
  return { origin, apns, fcm };
}
