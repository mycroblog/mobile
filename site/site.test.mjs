// The Worker of mobile.mycroblog.dev: the sign-in documents, and the page that introduces the apps.
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { test } from "node:test";
import { languageOf } from "./page.mjs";
import { texts } from "./texts.mjs";
import worker from "./worker.mjs";

const get = (path, language) =>
  worker.fetch(new Request(`https://mobile.mycroblog.dev${path}`, { headers: language ? { "accept-language": language } : {} }));

test("the sign-in documents and the callback answer apart from the page", async () => {
  for (const path of ["/.well-known/apple-app-site-association", "/.well-known/assetlinks.json", "/oauth/client-metadata.json"]) {
    const response = await get(path);
    assert.equal(response.headers.get("content-type"), "application/json");
    await response.json();
  }
  assert.equal((await get("/oauth/callback?code=1")).headers.get("cache-control"), "no-store");
  assert.equal((await get("/nothing")).status, 404);
  assert.equal((await get("/en/nothing")).status, 404);
});

test("the page is in the language of its address, or in the one that the browser asks for", async () => {
  for (const [header, language] of [
    [null, "en"],
    ["ko, *;q=0.5", "en"],
    ["en;q=0.5, ja", "ja"],
    ["de-AT,de;q=0.9", "de"],
    ["pt-PT", "pt-BR"],
    ["zh-TW,zh;q=0.8", "zh-Hant"],
    ["zh", "zh-Hans"],
    ["fr;q=0, es", "es"],
  ]) {
    assert.equal(languageOf(header), language, header);
  }
  assert.equal((await get("/", "ja")).headers.get("content-language"), "ja");
  assert.equal((await get("/zh-hant/", "ja")).headers.get("content-language"), "zh-Hant");
  assert.equal((await get("/fr")).headers.get("content-language"), "fr");
});

test("every language has every text, and the page shows them with links that exist", async () => {
  const shape = (value) =>
    typeof value === "string" ? "text" : Array.isArray(value) ? value.map(shape) : Object.fromEntries(Object.entries(value).map(([k, v]) => [k, shape(v)]));
  for (const [language, text] of Object.entries(texts)) {
    assert.deepEqual(shape(text), shape(texts.en), language);
    const body = await (await get(`/${language.toLowerCase()}/`)).text();
    assert.ok(body.includes(`<html lang="${language}">`) && body.includes(text.features[5][0]) && body.includes(text.soon));
    for (const [, href] of body.matchAll(/(?:href|src)="(\/[^"]*)"/g)) {
      const file = new URL(`./public${href}`, import.meta.url);
      assert.ok(href.endsWith("/") ? (await get(href)).ok : existsSync(file), href);
    }
    assert.ok(!body.includes("<script"));
  }
});

test("wrangler serves the icon from public/", () => {
  assert.match(readFileSync(new URL("./wrangler.jsonc", import.meta.url), "utf8"), /"directory": "public"/);
});
