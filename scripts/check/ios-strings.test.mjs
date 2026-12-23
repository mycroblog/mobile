// The texts of the iOS app in every language. The English text is the key, so ja.lproj, which has every key, is the list
// that the others are held against. Android Lint does the same for the texts of the Android app.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { test } from 'node:test';

const RESOURCES = new URL('../../app/ios/App/Resources/', import.meta.url);
const ANDROID = new URL('../../app/and/app/src/main/res/xml/locales_config.xml', import.meta.url);
const languages = readdirSync(RESOURCES).filter((name) => name.endsWith('.lproj')).map((name) => name.slice(0, -6));

const read = (language, file) => {
  const url = new URL(`${language}.lproj/${file}`, RESOURCES);
  return existsSync(url) ? readFileSync(url, 'utf8') : '';
};
const plain = (text) => text.replace(/\\(.)/g, (_, c) => (c === 'n' ? '\n' : c));
const xml = (text) => text.replace(/&(lt|gt|quot|apos|amp);/g, (_, name) => ({ lt: '<', gt: '>', quot: '"', apos: "'", amp: '&' })[name]);

function strings(language, file) {
  const found = new Map();
  for (const line of read(language, file).split('\n')) {
    if (!line.trim() || line.startsWith('//')) continue;
    const pair = line.match(/^"((?:[^"\\]|\\.)*)"\s*=\s*"((?:[^"\\]|\\.)*)";$/);
    assert.ok(pair, `${language}/${file}: cannot be read: ${line}`);
    const [key, text] = [plain(pair[1]), plain(pair[2])];
    assert.ok(!found.has(key), `${language}/${file}: twice: ${key}`);
    assert.ok(text.trim(), `${language}/${file}: empty: ${key}`);
    found.set(key, text);
  }
  return found;
}

/** The plural rules of a language: key to { format, variables: { name: { category: text } } }. */
function plurals(language) {
  const found = new Map();
  const entry = /^\t<key>(.*)<\/key>\n\t<dict>\n([\s\S]*?)^\t<\/dict>$/gm;
  for (const [, key, body] of read(language, 'Localizable.stringsdict').matchAll(entry)) {
    const format = body.match(/<key>NSStringLocalizedFormatKey<\/key>\s*<string>([\s\S]*?)<\/string>/)[1];
    const variables = {};
    for (const [, name, inside] of body.matchAll(/^\t\t<key>(\w+)<\/key>\n\t\t<dict>\n([\s\S]*?)^\t\t<\/dict>$/gm)) {
      const pairs = [...inside.matchAll(/<key>(\w+)<\/key>\s*<string>([\s\S]*?)<\/string>/g)];
      variables[name] = Object.fromEntries(pairs.filter(([, k]) => !k.startsWith('NSString')).map(([, k, v]) => [k, xml(v)]));
    }
    found.set(xml(key), { format: xml(format), variables });
  }
  return found;
}

/** The values that a text puts in, by position. */
function values(text) {
  let next = 0;
  return [...text.matchAll(/%(?:(\d+)\$)?(@|lld)/g)].map(([, position, type]) => `${position ?? (next += 1)}${type}`).sort();
}

const all = new Map([...strings('ja', 'Localizable.strings')]);

test('both apps speak the same languages', () => {
  const android = [...readFileSync(ANDROID, 'utf8').matchAll(/android:name="([^"]+)"/g)].map((match) => match[1]);
  assert.deepEqual(languages.toSorted(), android.toSorted());
});

for (const language of languages) {
  test(`${language} has every text, with the values of the English one`, () => {
    const texts = strings(language, 'Localizable.strings');
    const rules = plurals(language);
    assert.equal(rules.size, (read(language, 'Localizable.stringsdict').match(/NSStringLocalizedFormatKey/g) ?? []).length);
    const problems = [];
    for (const key of all.keys()) {
      // A key that is no English text has its English text in en.lproj.
      const named = /^[a-z-]+\.[a-z-]+$/.test(key);
      if (!texts.has(key) && !rules.has(key) && (language !== 'en' || named)) problems.push(`missing: ${key}`);
    }
    for (const key of [...texts.keys(), ...rules.keys()]) if (!all.has(key)) problems.push(`not in ja: ${key}`);
    for (const [key, text] of texts) {
      if (rules.has(key)) problems.push(`both a text and a plural: ${key}`);
      if (`${values(key)}` !== `${values(text)}`) problems.push(`other values: ${key} => ${text}`);
    }
    const categories = new Intl.PluralRules(language).resolvedOptions().pluralCategories.toSorted();
    for (const [key, { format, variables }] of rules) {
      for (const [name, texts] of Object.entries(variables)) {
        if (`${Object.keys(texts).toSorted()}` !== `${categories}`) problems.push(`${name} needs ${categories}: ${key}`);
      }
      for (const category of categories) {
        const text = format.replace(/%(?:\d+\$)?#@(\w+)@/g, (_, name) => variables[name]?.[category] ?? '');
        if (`${values(key)}` !== `${values(text)}`) problems.push(`other values: ${key} => ${text}`);
      }
    }
    assert.deepEqual(problems, []);
  });

  test(`${language} explains every permission`, () => {
    if (language === 'en') return;
    assert.deepEqual([...strings(language, 'InfoPlist.strings').keys()].toSorted(), [...strings('ja', 'InfoPlist.strings').keys()].toSorted());
  });
}
