// The form of those who want to test the betas (ADR-0014 §2).
import assert from "node:assert/strict";
import { test } from "node:test";
import { database } from "../testers/database.mjs";
import { network } from "./beta.mjs";
import { texts } from "./texts.mjs";
import worker from "./worker.mjs";

const HOST = "https://mobile.mycroblog.dev";

function world(success = true) {
  const DB = database();
  const keys = [];
  const env = { DB, APPLICATION_LIMIT: { limit: async ({ key }) => (keys.push(key), { success }) } };
  const send = (fields, path = "/ja/beta") =>
    worker.fetch(new Request(`${HOST}${path}`, { method: "POST", body: new URLSearchParams(fields), headers: { "cf-connecting-ip": "2001:db8:1:2:3::4" } }), env);
  return { DB, keys, send };
}

test("every language has the form and the thanks, and only links that exist", async () => {
  for (const [language, { beta }] of Object.entries(texts)) {
    const path = `/${language.toLowerCase()}/beta`;
    const response = await worker.fetch(new Request(`${HOST}${path}`));
    const body = await response.text();
    assert.equal(response.headers.get("content-language"), language);
    assert.ok(body.includes(`<form method="post" action="${path}">`) && body.includes(beta.send) && !body.includes("<script"));
    assert.ok(response.headers.get("content-security-policy").includes("form-action 'self'"));
    for (const [, href] of body.matchAll(/<a href="(\/[^"]*)"/g)) assert.ok((await worker.fetch(new Request(`${HOST}${href}`))).ok, href);
    const thanks = await (await worker.fetch(new Request(`${HOST}${path}?sent`))).text();
    assert.ok(thanks.includes(beta.thanks[0]) && !thanks.includes("<form"));
  }
  const asked = await worker.fetch(new Request(`${HOST}/beta`, { headers: { "accept-language": "de" } }));
  assert.equal(asked.headers.get("content-language"), "de");
  assert.equal((await worker.fetch(new Request(`${HOST}/xx/beta`))).status, 404);
});

test("an application is stored once, and the second gets the same answer", async () => {
  const { DB, keys, send } = world();
  const answers = [];
  for (const email of [" Mika@example.com ", "mika@example.com"]) {
    const response = await send({ email, platform: "ios" });
    answers.push([response.status, response.headers.get("location"), await response.text()]);
  }
  assert.deepEqual(answers[0], [303, "/ja/beta?sent", ""]);
  assert.deepEqual(answers[1], answers[0]);
  await send({ email: "mika@example.com", platform: "android" });
  assert.deepEqual(DB.rows().map(({ email, platform }) => [email, platform]), [["Mika@example.com", "ios"], ["mika@example.com", "android"]]);
  assert.deepEqual(Object.keys(DB.rows()[0]), ["id", "email", "platform", "created_at", "accepted_at", "failure"]);
  assert.equal(keys[0], "2001:db8:1:2::/64");
});

test("one application can be for both platforms, also when one of them is there already", async () => {
  const { DB, send } = world();
  const both = [["email", "mika@example.com"], ["platform", "ios"], ["platform", "android"], ["platform", "ios"]];
  await send([both[0], both[2]]);
  assert.equal((await send(both)).status, 303);
  assert.deepEqual(DB.rows().map(({ platform }) => platform).sort(), ["android", "ios"]);
  assert.equal((await send([both[0], both[1], ["platform", "windows"]])).status, 400);
});

test("what is no application is refused in the language of the page, and nothing is stored", async () => {
  const { DB, send } = world();
  for (const fields of [
    {}, { email: "mika@example.com" }, { email: "mika@example.com", platform: "toString" }, { email: "mika", platform: "ios" },
    { email: "a@example.com,b@example.com", platform: "ios" }, { email: "a@example.com\nb", platform: "ios" },
    { email: `${"a".repeat(250)}@example.com`, platform: "ios" }, { email: "mika@example.com", platform: "ios", more: "x".repeat(3000) },
  ]) {
    const response = await send(fields, "/fr/beta");
    assert.equal(response.status, 400, JSON.stringify(fields));
    assert.ok((await response.text()).includes(texts.fr.beta.wrong));
  }
  assert.deepEqual(DB.rows(), []);
});

test("too many applications from one network are refused", async () => {
  const { DB, send } = world(false);
  const response = await send({ email: "mika@example.com", platform: "ios" });
  assert.equal(response.status, 429);
  assert.ok((await response.text()).includes(texts.ja.beta.busy));
  assert.deepEqual(DB.rows(), []);
  assert.equal(network("192.0.2.1"), "192.0.2.1");
});
