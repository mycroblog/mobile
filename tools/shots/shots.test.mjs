import assert from 'node:assert/strict';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { crc32, deflateSync } from 'node:zlib';
import { arrange } from './arrange.mjs';
import { accept, problems } from './check.mjs';
import { describe, opaque, pixels } from './png.mjs';
import { DEVICES, LANGUAGES, SCENES, files, scenesOf } from './scenes.mjs';
import { iosScenes } from './ios.mjs';
import { timeless } from './record.mjs';
import { contentOf, saturday } from './stage.mjs';

const ROOT = new URL('../../', import.meta.url);

/** A PNG whose rows have the given filter; `at(x, y)` gives the samples of a pixel. */
function png(width, height, { color = 6, depth = 8, filter = 0, extra = [] }, at) {
  const step = ((color === 6 ? 4 : 3) * depth) / 8;
  const rows = Buffer.alloc(width * height * step);
  for (let y = 0; y < height; y += 1) for (let x = 0; x < width; x += 1) rows.set(at(x, y), (y * width + x) * step);
  const size = width * step;
  const raw = Buffer.alloc(height * (size + 1));
  for (let y = 0; y < height; y += 1) {
    raw[y * (size + 1)] = filter;
    for (let x = 0; x < size; x += 1) {
      const get = (dx, dy) => (x - dx < 0 || y - dy < 0 ? 0 : rows[(y - dy) * size + x - dx]);
      const [a, b, c] = [get(step, 0), get(0, 1), get(step, 1)];
      const p = a + b - c;
      const [pa, pb, pc] = [Math.abs(p - a), Math.abs(p - b), Math.abs(p - c)];
      const paeth = pa <= pb && pa <= pc ? a : pb <= pc ? b : c;
      raw[y * (size + 1) + 1 + x] = rows[y * size + x] - [0, a, b, (a + b) >> 1, paeth][filter];
    }
  }
  const header = Buffer.alloc(13);
  header.writeUInt32BE(width, 0);
  header.writeUInt32BE(height, 4);
  header.set([depth, color], 8);
  const chunk = (type, data) => {
    const body = Buffer.concat([Buffer.from(type), data]);
    const [length, crc] = [Buffer.alloc(4), Buffer.alloc(4)];
    length.writeUInt32BE(data.length);
    crc.writeUInt32BE(crc32(body));
    return Buffer.concat([length, body, crc]);
  };
  return Buffer.concat([
    Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]),
    chunk('IHDR', header),
    ...extra.map(([type, data]) => chunk(type, data)),
    chunk('IDAT', deflateSync(raw)),
    chunk('IEND', Buffer.alloc(0)),
  ]);
}

const colors = (x, y) => [(x * 37) % 256, (y * 91) % 256, (x * y) % 256];

test('the alpha channel goes and the colors stay, whatever the filter of the rows', () => {
  for (const filter of [0, 1, 2, 3, 4]) {
    const file = png(9, 7, { filter, extra: [['sRGB', Buffer.from([0])]] }, (x, y) => [...colors(x, y), 255]);
    const flat = opaque(file);
    assert.deepEqual(describe(flat), { width: 9, height: 7, depth: 8, color: 2, interlaced: false });
    assert.deepEqual(pixels(flat).rows, pixels(png(9, 7, { color: 2 }, colors)).rows);
    assert.ok(flat.includes('sRGB'));
  }
});

test('a picture of 16 bits keeps them', () => {
  const deep = (x, y) => colors(x, y).flatMap((value) => [value, 7]);
  const flat = opaque(png(5, 4, { depth: 16, filter: 4 }, (x, y) => [...deep(x, y), 255, 255]));
  assert.deepEqual(pixels(flat).rows, pixels(png(5, 4, { color: 2, depth: 16 }, deep)).rows);
});

test('an opaque alpha channel can be added', () => {
  const added = opaque(png(5, 4, { color: 2 }, colors), true);
  assert.deepEqual(pixels(added).rows, pixels(png(5, 4, {}, (x, y) => [...colors(x, y), 255])).rows);
});

test('a transparent, an empty and a wrongly sized picture are refused', () => {
  assert.throws(() => opaque(png(4, 4, {}, (x) => [1, 2, 3, x === 2 ? 0 : 255])), /transparent at 2,0/);
  assert.throws(() => accept(png(4, 4, { color: 2 }, () => [255, 255, 255]), { width: 4, height: 4 }), /empty/);
  assert.throws(() => accept(png(4, 4, { color: 2 }, colors), { width: 4, height: 5 }), /4x4 pixels, not 4x5/);
});

test('a missing scene, a wrong size and an alpha channel fail the check of the folder', (t) => {
  const folder = mkdtempSync(join(tmpdir(), 'mycroblog-shots-test-'));
  t.after(() => rmSync(folder, { recursive: true }));
  // Only the header is read here, so that the test does not draw hundreds of large pictures.
  const header = ({ width, height }, color) => {
    const file = png(1, 1, { color }, () => [1, 2, 3, 255].slice(0, color === 6 ? 4 : 3));
    file.writeUInt32BE(width, 16);
    file.writeUInt32BE(height, 20);
    return file;
  };
  const write = (name, file) => {
    mkdirSync(dirname(join(folder, name)), { recursive: true });
    writeFileSync(join(folder, name), file);
  };
  for (const [device, spec] of Object.entries(DEVICES)) {
    for (const language of Object.keys(LANGUAGES)) {
      for (const scene of scenesOf(device)) for (const name of files(device, language, scene)) write(name, header(spec, 2));
    }
  }
  assert.deepEqual(problems(folder, ['ios', 'android']), []);

  const [mexico] = files('ipad-13', 'es', 'event').slice(1);
  rmSync(join(folder, mexico));
  const [small] = files('phone', 'ja', 'home');
  write(small, header({ width: 10, height: 20 }, 2));
  assert.deepEqual(problems(folder, ['ios']), [`${mexico} is missing`]);
  assert.deepEqual(problems(folder, ['android']), [`${small} has 10x20 pixels`]);
  write(small, header(DEVICES.phone, 6));
  assert.deepEqual(problems(folder, ['android']), [`${small} has an alpha channel`]);
});

test('both displays of the iPhone Duo fit into the ten pictures of its row, the inner one first', () => {
  const names = ['duo-outer', 'duo-inner'].flatMap((device) => scenesOf(device).flatMap((scene) => files(device, 'ja', scene)));
  assert.equal(names.length, 10);
  assert.deepEqual(names.sort().map((name) => name.includes('inner')), [...Array(6).fill(true), ...Array(4).fill(false)]);
});

test('a display of the iPhone Duo may be held either way, another device not', () => {
  const picture = png(6, 4, { color: 2 }, colors);
  assert.equal(describe(accept(picture, { width: 4, height: 6, turns: true })).width, 6);
  assert.throws(() => accept(picture, { width: 4, height: 6 }), /6x4 pixels, not 4x6/);
  const scenes = iosScenes('duo-outer', '/tmp/unrecorded.txt').flat();
  assert.deepEqual([scenes.length, scenes[0].hinge, scenes[0].width], [4 * Object.keys(LANGUAGES).length, 0, 1398]);
});

test('the sizes and the numbers of the pictures are what Google Play takes', () => {
  assert.ok(SCENES.length >= 4 && SCENES.length <= 8);
  for (const { platform, width, height } of Object.values(DEVICES)) {
    if (platform === 'android') assert.ok(width >= 1080 && height <= 2 * width);
  }
});

test('the pictures go to the folders of the listings, and to every one of them', () => {
  const folders = (path) =>
    readdirSync(new URL(path, ROOT), { withFileTypes: true }).filter((one) => one.isDirectory()).map(({ name }) => name).toSorted();
  const of = (platform) => Object.values(LANGUAGES).flatMap((language) => language[platform]).toSorted();
  assert.deepEqual(of('ios'), folders('fastlane/metadata/').filter((name) => name !== 'android'));
  assert.deepEqual(of('android'), folders('fastlane/metadata/android/'));
});

test('Google Play has its icon and its feature graphic in every language', () => {
  for (const locale of Object.values(LANGUAGES).flatMap(({ android }) => android)) {
    const read = (name) => describe(readFileSync(new URL(`fastlane/metadata/android/${locale}/images/${name}`, ROOT)));
    assert.deepEqual(read('icon.png'), { width: 512, height: 512, depth: 8, color: 6, interlaced: false });
    assert.deepEqual(read('featureGraphic.png'), { width: 1024, height: 500, depth: 8, color: 2, interlaced: false });
  }
});

test('every language has the same texts, each within what the server and the screens take', () => {
  const shape = (text) => Object.entries(text).map(([key, value]) => [key, typeof value === 'object' ? Object.keys(value) : '']);
  for (const language of Object.keys(LANGUAGES)) {
    const text = contentOf(language);
    assert.deepEqual(shape(text), shape(contentOf('en')), language);
    for (const name of Object.values(text.names)) assert.ok(name && name.length <= 30);
    for (const name of [text.room, text.room2, text.event]) assert.ok(name.length <= 100);
  }
  for (const name of ['cake', 'hana', 'header', 'leo', 'mika', 'noah', 'sea', 'sora', 'stars', 'tea', 'yay']) {
    assert.ok(existsSync(new URL(`tools/shots/art/${name}.png`, ROOT)), name);
  }
});

test('the UI test of the iOS app gets every scene of every language, with what its recording shows', () => {
  const languages = iosScenes('ipad-13', '/tmp/unrecorded.txt');
  assert.equal(languages.length, Object.keys(LANGUAGES).length);
  for (const scenes of languages) {
    assert.equal(scenes.length, SCENES.length);
    for (const { shows } of scenes) assert.ok(shows.length >= 2 && !shows.includes('undefined'), shows);
  }
  const [thread] = languages.flat().filter(({ name }) => name === 'ipad-13-pt-BR-thread');
  const after = (name) => thread.arguments[thread.arguments.indexOf(name) + 1];
  assert.deepEqual([after('-AppleLanguages'), after('-AppleLocale'), after('-storeScene')], ['(pt-BR)', 'pt_BR', 'thread']);
  assert.deepEqual(thread.system, { language: 'pt-BR', locale: 'pt_BR' });
  assert.equal(iosScenes('iphone-69', '/tmp/unrecorded.txt').flat().some(({ system }) => system), false);
  assert.ok(existsSync(after('-storeRecording')) && existsSync(after('-storeArt')));
});

test('the drawn pictures go to the listings, and a missing or an empty one is named', (t) => {
  const folder = mkdtempSync(join(tmpdir(), 'mycroblog-shots-test-'));
  t.after(() => rmSync(folder, { recursive: true }));
  t.after(() => Object.assign(DEVICES.phone, size));
  const size = { ...DEVICES.phone };
  Object.assign(DEVICES.phone, { width: 4, height: 6 });
  const [drawn, out] = [join(folder, 'drawn'), join(folder, 'out')];
  mkdirSync(drawn);
  for (const language of Object.keys(LANGUAGES)) {
    for (const scene of SCENES) writeFileSync(join(drawn, `phone-${language}-${scene}.png`), png(4, 6, {}, (x, y) => [...colors(x, y), 255]));
  }
  assert.deepEqual(arrange(drawn, out, ['phone']), []);
  for (const name of files('phone', 'es', 'event')) assert.equal(describe(readFileSync(join(out, name))).color, 2);

  rmSync(join(drawn, 'phone-ja-home.png'));
  writeFileSync(join(drawn, 'phone-de-event.png'), png(4, 6, {}, () => [255, 255, 255, 255]));
  assert.deepEqual(arrange(drawn, out, ['phone']), ['phone-ja-home.png is missing', 'phone-de-event.png is empty']);
});

test('a recording keeps nothing of the machine and the moment it was made', () => {
  const hour = 3_600_000;
  const began = Date.now() - hour;
  const [met, posted] = [began + 1000, began + 2000];
  const at = (time) => new Date(time).toISOString();
  const answers = {
    avatar: 'http://localhost:4000/media/01a2-b/avatar-small.webp',
    account: '@mika@localhost:4000',
    joined: at(began),
    followed: [at(met), at(met + 500)],
    posted: [at(posted), at(posted + 10)],
    ends: at(began + 48 * hour + 1),
    event: at(saturday(new Date()).getTime()),
  };
  assert.deepEqual(timeless(answers, { host: 'localhost:4000', media: { '01a2-b': 'mika' }, began, met, posted }), {
    avatar: 'https://social.example/media/mika.png',
    account: '@mika@social.example',
    joined: '{{-34560000}}',
    followed: ['{{-172800}}', '{{-86400}}'],
    posted: ['{{-300}}', '{{-120}}'],
    ends: '{{172800}}',
    event: '{{saturday 19:00}}',
  });
  assert.throws(() => timeless({ a: answers.avatar }, { host: 'localhost:4000', media: {}, began, met, posted }), /no picture/);
});

test('every language has a recording of the same answers, without a trace of the server it came from', () => {
  const read = (language) => readFileSync(new URL(`shared/fixtures/store/${language}.json`, ROOT), 'utf8');
  const general = (text) => {
    const { ids, answers } = JSON.parse(text);
    const names = Object.entries(ids);
    return Object.keys(answers).map((path) => names.reduce((left, [name, id]) => left.replaceAll(id, name), path)).toSorted();
  };
  for (const language of Object.keys(LANGUAGES)) {
    const text = read(language);
    assert.deepEqual(general(text), general(read('en')), language);
    assert.ok(!/localhost|127\.0\.0\.1|demo\.test/.test(text), language);
    assert.ok(!/"\d{4}-\d\d-\d\dT/.test(text), language);
    for (const [, name] of text.matchAll(/social\.example\/media\/([^"]+)/g)) {
      assert.ok(existsSync(new URL(`tools/shots/art/${name}`, ROOT)), name);
    }
  }
});

test('the event is on the next Saturday that is at least a day away', () => {
  assert.equal(saturday(new Date('2026-12-23T10:00:00Z')).toISOString(), '2026-12-26T19:00:00.000Z');
  assert.equal(saturday(new Date('2026-12-25T23:00:00Z')).toISOString(), '2026-12-26T19:00:00.000Z');
  assert.equal(saturday(new Date('2026-12-26T10:00:00Z')).toISOString(), '2027-01-02T19:00:00.000Z');
});
