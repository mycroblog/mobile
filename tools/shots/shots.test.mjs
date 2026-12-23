import assert from 'node:assert/strict';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { crc32, deflateSync } from 'node:zlib';
import { accept, problems } from './check.mjs';
import { describe, opaque, pixels } from './png.mjs';
import { DEVICES, LANGUAGES, SCENES, files } from './scenes.mjs';
import { androidScenes, iosScenes, labelsOf, pace, takeAll } from './shoot.mjs';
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
      for (const scene of SCENES) for (const name of files(device, language, scene)) write(name, header(spec, 2));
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
    for (const [key, value] of Object.entries(androidScenes(text))) assert.ok(value.length >= 2, `${language} ${key}`);
  }
  for (const name of ['cake', 'hana', 'header', 'leo', 'mika', 'noah', 'sea', 'sora', 'stars', 'tea', 'yay']) {
    assert.ok(existsSync(new URL(`tools/shots/art/${name}.png`, ROOT)), name);
  }
});

test('the iOS app has every scene under a label of its own in every language', () => {
  const ids = { sea: '1', thread: '2', reply: '3', cake: '4', notification: '5' };
  for (const language of Object.keys(LANGUAGES)) {
    const label = labelsOf(language);
    const scenes = iosScenes(ids, contentOf(language), label);
    assert.deepEqual(scenes.map(({ name }) => name), SCENES);
    // The first element with the label is tapped, so no two destinations of the scenes may share one, nor with More.
    const labels = [...new Set(['Home', 'Voice Chat', 'Events', 'Notifications', 'Profile', 'More'].map(label))];
    assert.equal(labels.length, 6, language);
  }
  assert.equal(labelsOf('ja')('Home'), 'ホーム');
});

test('only the scenes that are missing get a second try, on a stage of its own', async (t) => {
  const folder = mkdtempSync(join(tmpdir(), 'mycroblog-shots-test-'));
  t.after(() => rmSync(folder, { recursive: true }));
  const tries = [];
  const reports = [];
  let [opened, closed] = [0, 0];
  const taking = (take) =>
    takeAll({
      language: 'en',
      folder,
      take: async (_language, _stage, _folder, scenes) => (tries.push(scenes), take(scenes)),
      report: (text) => reports.push(text),
      open: async () => ((opened += 1), { close: async () => (closed += 1) }),
    });
  await taking((scenes) => {
    for (const scene of scenes) if (tries.length > 1 || scene !== 'voice') writeFileSync(join(folder, `${scene}.png`), '');
    if (tries.length === 1) throw Object.assign(new Error('failed'), { stdout: 'shot home 9 s\nno room' });
    return 'shot voice 12 s\n';
  });
  assert.deepEqual(tries, [SCENES, ['voice']]);
  assert.deepEqual(reports, ['home 9 s\nshot home 9 s\nno room', 'voice missing, trying again', 'voice 12 s']);
  assert.deepEqual([opened, closed], [2, 2]);

  rmSync(join(folder, 'event.png'));
  tries.length = 0;
  await taking(() => '');
  assert.deepEqual(tries, [['event'], ['event']]);
  assert.equal(reports.at(-1), 'event missing, failed');
});

test('the time of each scene is read from what the tests say', () => {
  assert.equal(pace('INSTRUMENTATION\nshot home 9 s\r\nshot voice 21 s unsettled\nOK (1 test)\n'), 'home 9 s, voice 21 s unsettled');
  assert.equal(pace('OK (1 test)'), '');
});

test('the event is on the next Saturday that is at least a day away', () => {
  assert.equal(saturday(new Date('2026-12-23T10:00:00Z')).toISOString(), '2026-12-26T19:00:00.000Z');
  assert.equal(saturday(new Date('2026-12-25T23:00:00Z')).toISOString(), '2026-12-26T19:00:00.000Z');
  assert.equal(saturday(new Date('2026-12-26T10:00:00Z')).toISOString(), '2027-01-02T19:00:00.000Z');
});
