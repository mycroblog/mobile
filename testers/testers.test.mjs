// The page where the team decides on applications, against fakes of Cloudflare Access, Apple, Google and Firebase.
import assert from "node:assert/strict";
import { generateKeyPairSync } from "node:crypto";
import { test } from "node:test";
import { database } from "./database.mjs";
import { sign } from "./jwt.mjs";
import worker, { handle } from "./worker.mjs";

const TEAM = "https://team.cloudflareaccess.com";
const HOST = "https://testers.mycroblog.dev";
const NOW = Date.parse("2026-12-24T00:00:00Z");
const pem = (key) => key.export({ type: "pkcs8", format: "pem" });
const access = generateKeyPairSync("rsa", { modulusLength: 2048 });
const other = generateKeyPairSync("rsa", { modulusLength: 2048 });
const apple = generateKeyPairSync("ec", { namedCurve: "P-256" });
const CLAIMS = { iss: TEAM, aud: ["app"], exp: NOW / 1000 + 60, nbf: NOW / 1000 - 60 };
const token = (claims = {}, key = access, header = {}) => sign(pem(key.privateKey), { alg: "RS256", kid: "k", ...header }, { ...CLAIMS, ...claims });

const payload = (jwt) => JSON.parse(Buffer.from(jwt.split(".")[1], "base64url"));

/** A world with one application for each platform. `answers` replaces what a host says. */
async function world(answers = {}) {
  const DB = database();
  const add = (id, email, platform, at) =>
    DB.prepare("INSERT INTO applications (id, email, platform, created_at) VALUES (?, ?, ?, ?)").bind(id, email, platform, at).run();
  await add("a", "a+b@example.com", "ios", NOW / 1000 - 10);
  await add("b", "b@example.com", "android", NOW / 1000 - 5);
  const env = {
    DB, ACCESS_TEAM: TEAM, ACCESS_AUD: "app", ASC_GROUP_ID: "G", FIREBASE_GROUP: "projects/1/groups/external",
    ASC_PRIVATE_KEY: pem(apple.privateKey), ASC_KEY_ID: "K", ASC_ISSUER_ID: "I",
    FIREBASE_SERVICE_ACCOUNT: JSON.stringify({ client_email: "s@example.com", private_key: pem(other.privateKey) }),
  };
  const calls = [];
  const fetch = async (url, init = {}) => {
    if (url === `${TEAM}/cdn-cgi/access/certs`) return Response.json({ keys: [{ kid: "k", ...access.publicKey.export({ format: "jwk" }) }] });
    calls.push({ url, body: init.body, authorization: init.headers?.authorization });
    const [, answer] = Object.entries(answers).find(([part]) => url.includes(part)) ?? [];
    if (answer) return answer(url);
    if (url.includes("/betaTesters?")) return Response.json({ data: [] });
    return url.includes("oauth2") ? Response.json({ access_token: "T" }) : Response.json({}, { status: 201 });
  };
  const ask = async (path = "/", init = {}, jwt) =>
    handle(new Request(`${HOST}${path}`, { ...init, headers: { "cf-access-jwt-assertion": jwt ?? (await token()), ...init.headers } }), env, { fetch, now: NOW });
  const press = (action, id, headers = { origin: HOST }) => ask("/", { method: "POST", headers, body: new URLSearchParams({ action, id }) });
  return { env, DB, calls, ask, press };
}

test("only a token of Cloudflare Access for this application opens the page", async () => {
  const { env, ask } = await world();
  assert.equal((await ask()).status, 200);
  for (const [why, jwt] of [
    ["none", ""],
    ["nonsense", "a.b.c"],
    ["another application", await token({ aud: ["other"] })],
    ["another team", await token({ iss: "https://evil.cloudflareaccess.com" })],
    ["expired", await token({ exp: NOW / 1000 - 1 })],
    ["without an end", await token({ exp: undefined })],
    ["another key", await token({}, other)],
    ["an unknown key", await token({}, access, { kid: "x" })],
    ["changed", (await token()).replace(/\.[^.]+\./, `.${Buffer.from(JSON.stringify({ ...CLAIMS, x: 1 })).toString("base64url")}.`)],
  ]) {
    assert.equal((await ask("/", {}, jwt)).status, 403, why);
  }
  env.ACCESS_AUD = "";
  assert.equal((await ask()).status, 403);
});

test("the page lists the applications without letting them add markup", async () => {
  const { DB, ask } = await world();
  await DB.prepare("UPDATE applications SET email = ? WHERE id = 'a'").bind('"<script>@example.com').run();
  const response = await ask();
  const body = await response.text();
  assert.ok(body.includes("&lt;script&gt;@example.com") && !body.includes("<script"));
  assert.ok(body.includes("b@example.com") && body.includes("2 件"));
  assert.equal(response.headers.get("cache-control"), "no-store");
});

test("accepting invites through TestFlight, and the application is gone", async () => {
  const { DB, calls, press } = await world();
  assert.equal((await press("accept", "a")).status, 303);
  assert.deepEqual(DB.rows().map(({ id }) => id), ["b"]);
  assert.ok(calls[0].url.endsWith("/betaTesters?filter[email]=a%2Bb%40example.com"));
  const { data } = JSON.parse(calls[1].body);
  assert.equal(data.attributes.email, "a+b@example.com");
  assert.deepEqual(data.relationships.betaGroups.data, [{ type: "betaGroups", id: "G" }]);
  const claims = payload(calls[1].authorization);
  assert.equal(claims.aud, "appstoreconnect-v1");
  assert.ok(claims.exp - claims.iat <= 1200);
});

test("a tester whom Apple knows joins the group, unless already in it", async () => {
  for (const [inside, last] of [[[], "/betaGroups/G/relationships/betaTesters"], [[{ id: "t" }], "filter[betaGroups]=G"]]) {
    const { DB, calls, press } = await world({
      "filter[betaGroups]": () => Response.json({ data: inside }),
      "/betaTesters?": () => Response.json({ data: [{ id: "t" }] }),
      "/relationships/": () => new Response(null, { status: 204 }),
    });
    await press("accept", "a");
    assert.ok(calls.at(-1).url.endsWith(last), calls.at(-1).url);
    assert.equal(DB.rows().length, 1);
  }
});

test("accepting invites through Firebase", async () => {
  const { DB, calls, press } = await world();
  await press("accept", "b");
  assert.deepEqual(DB.rows().map(({ id }) => id), ["a"]);
  assert.ok(calls[1].url.endsWith("/v1/projects/1/groups/external:batchJoin"));
  assert.equal(calls[1].authorization, "Bearer T");
  assert.deepEqual(JSON.parse(calls[1].body), { emails: ["b@example.com"], createMissingTesters: true });
});

test("an invitation that fails stays with its reason, and can be sent again or rejected", async () => {
  let broken = true;
  const { DB, ask, press } = await world({ batchJoin: () => (broken ? new Response("quota <500>", { status: 429 }) : Response.json({})) });
  await press("accept", "b");
  assert.equal(DB.rows().find(({ id }) => id === "b").failure, "Firebase 429: quota <500>");
  assert.ok((await (await ask()).text()).includes("Firebase 429: quota &lt;500&gt;"));
  broken = false;
  await press("accept", "b");
  await press("reject", "a");
  assert.deepEqual(DB.rows(), []);
});

test("a key that is not set is named, and no key is shown", async () => {
  const { env, DB, press } = await world();
  env.ASC_KEY_ID = undefined;
  await press("accept", "a");
  assert.equal(DB.rows()[0].failure, "ASC_KEY_ID not set");
  env.ASC_KEY_ID = "K";
  env.ASC_PRIVATE_KEY = "SECRET!";
  await press("accept", "a");
  assert.ok(!DB.rows()[0].failure.includes("SECRET"));
});

test("a form of another site changes nothing", async () => {
  const { DB, calls, press } = await world();
  for (const headers of [{ origin: "https://evil.example" }, { origin: "null" }, {}]) {
    assert.equal((await press("accept", "a", headers)).status, 403);
  }
  assert.equal(DB.rows().length, 2);
  assert.deepEqual(calls, []);
});

test("each day the applications older than 90 days go, accepted or not", async () => {
  const { DB } = await world();
  await DB.prepare("UPDATE applications SET created_at = ?, accepted_at = 1 WHERE id = 'a'").bind(NOW / 1000 - 91 * 86_400).run();
  await DB.prepare("UPDATE applications SET created_at = ? WHERE id = 'b'").bind(NOW / 1000 - 89 * 86_400).run();
  await worker.scheduled({ scheduledTime: NOW }, { DB });
  assert.deepEqual(DB.rows().map(({ id }) => id), ["b"]);
});
