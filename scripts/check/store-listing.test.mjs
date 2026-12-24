// The texts of the listings in fastlane/metadata: every language of the apps, within the limits of both stores.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { test } from 'node:test';

const ROOT = new URL('../../', import.meta.url);
const APPLE = new URL('fastlane/metadata/', ROOT);
const PLAY = new URL('fastlane/metadata/android/', ROOT);
const REVIEW = new URL('fastlane/review/', ROOT);
// The names that the stores give to the languages of the apps.
const LOCALES = {
  en: ['en-US', 'en-US'],
  ja: ['ja', 'ja-JP'],
  de: ['de-DE', 'de-DE'],
  es: ['es-ES', 'es-ES'],
  fr: ['fr-FR', 'fr-FR'],
  'pt-BR': ['pt-BR', 'pt-BR'],
  'zh-Hans': ['zh-Hans', 'zh-CN'],
  'zh-Hant': ['zh-Hant', 'zh-TW'],
};
// The same Spanish texts for Latin America, which the stores would otherwise show in English.
const COPIES = [[APPLE, 'es-ES', 'es-MX'], [PLAY, 'es-ES', 'es-419']];
const letters = (text) => [...text].length;
const bytes = (text) => Buffer.byteLength(text);
const APPLE_TEXTS = {
  'name.txt': [30, letters],
  'subtitle.txt': [30, letters],
  'keywords.txt': [100, bytes],
  'promotional_text.txt': [170, letters],
  'description.txt': [4000, letters],
  'release_notes.txt': [4000, letters],
  'support_url.txt': [255, letters],
  'marketing_url.txt': [255, letters],
  'privacy_url.txt': [255, letters],
};
const PLAY_TEXTS = {
  'title.txt': [30, letters],
  'short_description.txt': [80, letters],
  'full_description.txt': [4000, letters],
  'changelogs/default.txt': [500, letters],
};

const folders = (url) =>
  readdirSync(url, { withFileTypes: true }).filter((one) => one.isDirectory()).map((one) => one.name).toSorted();

function problems(base, locales, texts, rival) {
  const found = [];
  for (const locale of locales) {
    for (const [file, [limit, measure]] of Object.entries(texts)) {
      const url = new URL(`${locale}/${file}`, base);
      const text = existsSync(url) ? readFileSync(url, 'utf8').trim() : '';
      if (!text) found.push(`${locale}/${file} is missing or empty`);
      if (measure(text) > limit) found.push(`${locale}/${file} has ${measure(text)} ${measure.name}, and ${limit} are allowed`);
      if (file.endsWith('_url.txt') && !/^https:\/\/\S+$/.test(text)) found.push(`${locale}/${file} is no https address`);
      if (rival.test(text)) found.push(`${locale}/${file} names the other platform`);
    }
  }
  return found;
}

test('the listings are in every language of the apps, and in no other', () => {
  const resources = new URL('app/ios/App/Resources/', ROOT);
  const languages = folders(resources).filter((name) => name.endsWith('.lproj')).map((name) => name.slice(0, -6));
  assert.deepEqual(Object.keys(LOCALES).toSorted(), languages);
  assert.deepEqual(folders(APPLE), [...Object.values(LOCALES).map(([apple]) => apple), 'es-MX', 'android'].toSorted());
  assert.deepEqual(folders(PLAY), [...Object.values(LOCALES).map(([, play]) => play), 'es-419'].toSorted());
});

test('the texts of the App Store are complete and fit', () => {
  const locales = Object.values(LOCALES).map(([apple]) => apple);
  assert.deepEqual(problems(APPLE, locales, APPLE_TEXTS, /android|google play/i), []);
});

test('the texts of Google Play are complete and fit', () => {
  const locales = Object.values(LOCALES).map(([, play]) => play);
  assert.deepEqual(problems(PLAY, locales, PLAY_TEXTS, /iphone|ipad|\bios\b|app store/i), []);
});

test('Latin America reads the Spanish texts', () => {
  for (const [base, from, to] of COPIES) {
    for (const file of Object.keys(base === APPLE ? APPLE_TEXTS : PLAY_TEXTS)) {
      const read = (locale) => readFileSync(new URL(`${locale}/${file}`, base), 'utf8');
      assert.equal(read(to), read(from), `copy ${from}/${file} to ${to}`);
    }
  }
});

test('both apps have the same version, and the App Store a copyright', () => {
  const read = (file) => readFileSync(new URL(file, ROOT), 'utf8');
  const versions = [
    ...read('app/ios/project.yml').matchAll(/MARKETING_VERSION: "(.+)"/g),
    ...read('app/and/app/build.gradle.kts').matchAll(/versionName = "(.+)"/g),
  ].map((match) => match[1]);
  assert.equal(versions.length, 4);
  assert.equal(new Set(versions).size, 1, versions.join());
  assert.match(read('fastlane/metadata/copyright.txt'), /^\d{4} \S/);
});

test('the notes for the reviewers fit', () => {
  for (const file of ['app-store.txt', 'google-play.txt']) {
    const text = readFileSync(new URL(file, REVIEW), 'utf8');
    assert.ok(bytes(text) <= 4000, `${file} has more than 4000 bytes`);
    assert.ok(text.includes('https://rc.mycroblog.dev'), `${file} does not say where the account for the review is`);
  }
});
