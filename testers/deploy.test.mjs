// The deploy of the page of the testers and of the site: its order, the keys it refuses, and what stops it.
import assert from "node:assert/strict";
import { generateKeyPairSync } from "node:crypto";
import { existsSync, readFileSync, statSync } from "node:fs";
import { test } from "node:test";
import { FORM, PAGE, deploy, readKeys } from "./deploy.mjs";

const pem = (type, options) => generateKeyPairSync(type, options).privateKey.export({ type: "pkcs8", format: "pem" });
const KEYS = {
  ASC_PRIVATE_KEY: `${pem("ec", { namedCurve: "P-256" })}\n`,
  ASC_KEY_ID: "K\n",
  ASC_ISSUER_ID: "I",
  FIREBASE_SERVICE_ACCOUNT: JSON.stringify({ client_email: "s@example.com", private_key: pem("rsa", { modulusLength: 2048 }) }),
};
const LOGIN = () => new Response(null, { status: 302, headers: { location: "https://team.cloudflareaccess.com/cdn-cgi/access/login" } });

function world(answers = {}) {
  const calls = [];
  let secrets;
  const tools = {
    wrangler(folder, ...args) {
      const file = args.includes("--secrets-file") && args.at(-1);
      if (file) secrets = { file, mode: statSync(file).mode & 0o777, content: JSON.parse(readFileSync(file, "utf8")) };
      calls.push(`${folder} ${args.filter((one) => one !== file).join(" ")}`);
    },
    fetch: async (url) => (calls.push(url), (answers[url] ?? (url === PAGE ? LOGIN : () => new Response("ok")))()),
    sleep: async () => {},
  };
  return { calls, tools, secrets: () => secrets };
}

test("the site follows the page, once the page asks for a login", async () => {
  const { calls, tools, secrets } = world();
  await deploy(KEYS, tools);
  assert.deepEqual(calls, ["testers d1 migrations apply mobile-testers --remote", "testers deploy --secrets-file", PAGE, "site deploy", FORM]);
  assert.equal(secrets().mode, 0o600);
  assert.equal(secrets().content.ASC_KEY_ID, "K");
  assert.ok(!existsSync(secrets().file));
});

test("a page that opens without a login, or never answers, keeps the site as it is", async () => {
  for (const [answer, error] of [[() => new Response("page"), /without a login/], [() => new Response("", { status: 403 }), /answers "403/]]) {
    const { calls, tools } = world({ [PAGE]: answer });
    await assert.rejects(deploy(KEYS, tools), error);
    assert.ok(!calls.includes("site deploy"));
  }
});

test("a new host may take a while to answer", async () => {
  let asked = 0;
  const { calls, tools } = world({ [PAGE]: () => { if (++asked < 3) throw new Error("no address"); return LOGIN(); } });
  await deploy(KEYS, tools);
  assert.ok(calls.includes("site deploy"));
});

test("a missing or wrong key stops before anything is deployed, and is not shown", async () => {
  for (const name of Object.keys(KEYS)) await assert.rejects(readKeys({ ...KEYS, [name]: " " }), new RegExp(`${name} is not set`));
  for (const name of ["ASC_PRIVATE_KEY", "FIREBASE_SERVICE_ACCOUNT"]) {
    const { calls, tools } = world();
    await assert.rejects(deploy({ ...KEYS, [name]: "SECRET" }, tools), (error) => error.message.startsWith(`${name} is not`) && !error.message.includes("SECRET"));
    assert.deepEqual(calls, []);
  }
});
