// The Worker of mobile.mycroblog.dev: the sign-in documents, and the page that introduces the apps.
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { test } from "node:test";
import { legalLanguages, legalPages } from "./legal.mjs";
import { SHOT, languageOf, shotAt } from "./page.mjs";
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
      assert.ok(/\.(png|webp)$/.test(href) ? existsSync(file) : (await get(href)).ok, href);
    }
    for (const name of legalPages) assert.ok(body.includes(`/${name}"`), `${language}: ${name}`);
    assert.ok(!body.includes("<script"));
  }
});

test("the page has the six screenshots of its language, small and in the size it says", async () => {
  for (const [language, text] of Object.entries(texts)) {
    const body = await (await get(`/${language.toLowerCase()}/`)).text();
    const shown = [...body.matchAll(/<img src="(\/shots\/[^"]*)"/g)].map((match) => match[1]);
    assert.equal(text.shots.length, 6);
    assert.deepEqual(shown, ["home", "thread", "voice", "event", "notifications", "profile"].map((scene) => shotAt(language, scene)));
    for (const path of shown) {
      const file = readFileSync(new URL(`./public${path}`, import.meta.url));
      assert.equal(file.toString("latin1", 8, 16), "WEBPVP8 ", path);
      assert.deepEqual({ width: file.readUInt16LE(26) & 0x3fff, height: file.readUInt16LE(28) & 0x3fff }, SHOT, path);
      assert.ok(file.length < 150_000, `${path} has ${file.length} bytes`);
    }
  }
});

test("each legal page answers in its languages, and in the one that the browser asks for", async () => {
  for (const name of legalPages) {
    for (const [header, language] of [["ja", "ja"], ["de", "en"], [null, "en"]]) {
      assert.equal((await get(`/${name}`, header)).headers.get("content-language"), language);
    }
    const outline = [];
    for (const language of legalLanguages) {
      const response = await get(`/${language}/${name}`, "fr");
      const body = await response.text();
      assert.equal(response.headers.get("content-language"), language);
      assert.ok(body.includes(`<html lang="${language}">`) && !/[{]|undefined/.test(body.slice(body.indexOf("<header>"))));
      for (const [, href] of body.matchAll(/<a href="(\/[^"]*)"/g)) assert.ok((await get(href)).ok, href);
      // Both languages have the same sections, paragraphs and items.
      outline.push([...body.matchAll(/<(h2|p|li|ul)>/g)].map((match) => match[1]).join());
    }
    assert.equal(outline[0], outline[1], name);
  }
  assert.equal((await get("/de/privacy")).status, 404);
  assert.equal((await get("/ja/nothing")).status, 404);
});

test("the child safety standards name the app and the contact for it, the other pages the general one", async () => {
  for (const language of legalLanguages) {
    const safety = await (await get(`/${language}/child-safety`)).text();
    assert.ok(safety.includes("mailto:ops@mycroblog.dev") && safety.includes("mycroblog") && safety.includes("CSAE"));
    for (const name of ["privacy", "terms"]) {
      assert.ok((await (await get(`/${language}/${name}`)).text()).includes("mailto:hello@mycroblog.dev"));
    }
  }
});

test("wrangler serves the pictures from public/", () => {
  assert.match(readFileSync(new URL("./wrangler.jsonc", import.meta.url), "utf8"), /"directory": "public"/);
});
