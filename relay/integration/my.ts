// A client of the local my that signs a person in without a browser: OAuth 2 with PKCE (RFC 7636) through my's HTML
// sign-in and consent screens. my sets __Host- cookies, which a cookie jar would not send over http, so this keeps
// and sends them itself. my rate-limits registration and sign-in by client IP and by account: every request of a run
// comes from one random private IP, which the demo my takes from X-Forwarded-For as it is sent from this machine, so
// that runs do not share the IP limits; and the people these tests sign in (hana, marco) are theirs alone, at most once
// per run, under the account limit.
import { b64url, randomBytes, utf8 } from "../test/support/bytes";

export const MY_URL = process.env.MY_URL ?? "http://localhost:8790";
const REDIRECT_URI = "http://127.0.0.1/callback";
const SCOPE = "read write push";
const CLIENT_IP = `10.${[...randomBytes(3)].join(".")}`;

class Session {
  private readonly cookies = new Map<string, string>();

  async fetch(path: string, init: RequestInit = {}): Promise<Response> {
    const headers = new Headers(init.headers);
    headers.set("x-forwarded-for", CLIENT_IP);
    if (this.cookies.size > 0) {
      headers.set("cookie", [...this.cookies].map(([name, value]) => `${name}=${value}`).join("; "));
    }
    const response = await fetch(new URL(path, MY_URL), { ...init, headers, redirect: "manual" });
    for (const cookie of response.headers.getSetCookie()) {
      const pair = cookie.split(";", 1)[0] ?? "";
      const at = pair.indexOf("=");
      if (at > 0) this.cookies.set(pair.slice(0, at), pair.slice(at + 1));
    }
    return response;
  }

  /** Follows a 303 and answers the next response. */
  async follow(response: Response): Promise<Response> {
    const location = response.headers.get("location");
    if (response.status !== 303 || !location) {
      throw new Error(`expected a 303 from ${response.url}, got ${response.status}: ${await response.text()}`);
    }
    return this.fetch(location);
  }

  form(path: string, fields: Record<string, string>): Promise<Response> {
    return this.fetch(path, {
      method: "POST",
      headers: {
        "content-type": "application/x-www-form-urlencoded",
        origin: new URL(MY_URL).origin,
        "sec-fetch-site": "same-origin",
      },
      body: new URLSearchParams(fields),
    });
  }
}

interface AuthScreen {
  screen: string;
  csrfToken: string;
  returnTo?: string;
  consent?: Record<string, string>;
}

async function screen(response: Response): Promise<AuthScreen> {
  const html = await response.text();
  const match = html.match(/<script type="application\/json" id="auth">([\s\S]*?)<\/script>/);
  if (!match?.[1]) throw new Error(`no auth data in ${response.status} ${response.url}: ${html.slice(0, 400)}`);
  return JSON.parse(match[1]) as AuthScreen;
}

export async function registerClient(): Promise<string> {
  const response = await fetch(new URL("/oauth/register", MY_URL), {
    method: "POST",
    headers: { "content-type": "application/json", "x-forwarded-for": CLIENT_IP },
    body: JSON.stringify({ client_name: "relay integration test", redirect_uris: [REDIRECT_URI], scope: SCOPE }),
  });
  if (!response.ok) throw new Error(`/oauth/register answered ${response.status}: ${await response.text()}`);
  return ((await response.json()) as { client_id: string }).client_id;
}

/** Signs a person in and answers an access token with the scopes read, write and push. */
export async function signIn(clientId: string, email: string, password: string): Promise<string> {
  const session = new Session();
  const verifier = b64url(randomBytes(32));
  const challenge = b64url(new Uint8Array(await crypto.subtle.digest("SHA-256", utf8(verifier))));
  const state = b64url(randomBytes(16));
  const authorize = `/oauth/authorize?${new URLSearchParams({
    response_type: "code",
    client_id: clientId,
    redirect_uri: REDIRECT_URI,
    code_challenge: challenge,
    code_challenge_method: "S256",
    scope: SCOPE,
    state,
  })}`;

  const signInScreen = await screen(await session.follow(await session.fetch(authorize)));
  const signedIn = await session.form("/auth/sign_in", {
    csrf_token: signInScreen.csrfToken,
    return_to: signInScreen.returnTo ?? authorize,
    email,
    password,
  });
  const consentScreen = await screen(await session.follow(signedIn));
  const consent = consentScreen.consent;
  if (consentScreen.screen !== "authorize" || !consent) {
    throw new Error(`expected the consent screen, got ${JSON.stringify(consentScreen)}`);
  }
  const approved = await session.form("/oauth/authorize", {
    csrf_token: consentScreen.csrfToken,
    client_id: consent.clientId ?? "",
    redirect_uri: consent.redirectUri ?? "",
    scope: consent.scope ?? "",
    state: consent.state ?? "",
    code_challenge: consent.codeChallenge ?? "",
    code_challenge_method: consent.codeChallengeMethod ?? "",
    response_type: consent.responseType ?? "",
    decision: "approve",
  });
  const location = approved.headers.get("location");
  if (approved.status !== 303 || !location) {
    throw new Error(`the consent answered ${approved.status}: ${await approved.text()}`);
  }
  const callback = new URL(location);
  if (callback.searchParams.get("state") !== state) throw new Error(`the state came back wrong: ${location}`);
  const code = callback.searchParams.get("code");
  if (!code) throw new Error(`no code in ${location}`);

  const token = await fetch(new URL("/oauth/token", MY_URL), {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "authorization_code",
      code,
      redirect_uri: REDIRECT_URI,
      client_id: clientId,
      code_verifier: verifier,
    }),
  });
  if (!token.ok) throw new Error(`/oauth/token answered ${token.status}: ${await token.text()}`);
  return ((await token.json()) as { access_token: string }).access_token;
}

/** Calls the client API of my as the person of `token`. */
export function api(token: string, method: string, path: string, body?: unknown): Promise<Response> {
  return fetch(new URL(`/api/v1${path}`, MY_URL), {
    method,
    headers: {
      authorization: `Bearer ${token}`,
      ...(body === undefined ? {} : { "content-type": "application/json" }),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
}
