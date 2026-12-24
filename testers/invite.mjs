// Invites a person to the external testers of TestFlight or Firebase App Distribution (ADR-0014 §3). A person who is
// already in stays in. What does not work is thrown, with the answer of the other side.
import { sign } from "./jwt.mjs";

const APPLE = "https://api.appstoreconnect.apple.com/v1";
const FIREBASE = "https://firebaseappdistribution.googleapis.com/v1";
const TOKENS = "https://oauth2.googleapis.com/token";

async function answer(who, response) {
  const text = await response.text();
  if (!response.ok) throw new Error(`${who} ${response.status}: ${text.replace(/\s+/g, " ").slice(0, 300)}`);
  return text ? JSON.parse(text) : {};
}

function required(env, ...names) {
  const missing = names.filter((name) => !env[name]);
  if (missing.length > 0) throw new Error(`${missing.join(", ")} not set`);
}

async function apple(email, env, { fetch, now }) {
  required(env, "ASC_PRIVATE_KEY", "ASC_KEY_ID", "ASC_ISSUER_ID", "ASC_GROUP_ID");
  const iat = Math.floor(now / 1000);
  const token = await sign(env.ASC_PRIVATE_KEY, { alg: "ES256", kid: env.ASC_KEY_ID, typ: "JWT" },
    { iss: env.ASC_ISSUER_ID, iat, exp: iat + 600, aud: "appstoreconnect-v1" });
  const call = async (path, data) =>
    answer("App Store Connect", await fetch(`${APPLE}${path}`, {
      headers: { authorization: `Bearer ${token}`, "content-type": "application/json" },
      ...(data ? { method: "POST", body: JSON.stringify({ data }) } : {}),
    }));
  // Apple refuses to create a tester whom it knows, for example from another group.
  const search = `/betaTesters?filter[email]=${encodeURIComponent(email)}`;
  const { data: known } = await call(search);
  if (known.length > 0) {
    const { data: inside } = await call(`${search}&filter[betaGroups]=${env.ASC_GROUP_ID}`);
    if (inside.length > 0) return;
    await call(`/betaGroups/${env.ASC_GROUP_ID}/relationships/betaTesters`, known.map(({ id }) => ({ type: "betaTesters", id })));
    return;
  }
  await call("/betaTesters", {
    type: "betaTesters",
    attributes: { email },
    relationships: { betaGroups: { data: [{ type: "betaGroups", id: env.ASC_GROUP_ID }] } },
  });
}

async function firebase(email, env, { fetch, now }) {
  required(env, "FIREBASE_SERVICE_ACCOUNT", "FIREBASE_GROUP");
  const account = JSON.parse(env.FIREBASE_SERVICE_ACCOUNT);
  const iat = Math.floor(now / 1000);
  const assertion = await sign(account.private_key, { alg: "RS256", typ: "JWT" },
    { iss: account.client_email, scope: "https://www.googleapis.com/auth/cloud-platform", aud: TOKENS, iat, exp: iat + 600 });
  const { access_token } = await answer("Google", await fetch(TOKENS, {
    method: "POST",
    body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion }),
  }));
  await answer("Firebase", await fetch(`${FIREBASE}/${env.FIREBASE_GROUP}:batchJoin`, {
    method: "POST",
    headers: { authorization: `Bearer ${access_token}`, "content-type": "application/json" },
    body: JSON.stringify({ emails: [email], createMissingTesters: true }),
  }));
}

export const invite = ({ email, platform }, env, tools) => (platform === "ios" ? apple : firebase)(email, env, tools);
