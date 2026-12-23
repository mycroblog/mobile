// What the stores refuse, found before the upload: `node tools/shots/check.mjs <folder> <ios|android|both>` fails unless
// the folder has every scene in every language and size, each without an alpha channel.
import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { blank, describe, opaque } from './png.mjs';
import { DEVICES, LANGUAGES, files, scenesOf } from './scenes.mjs';

const LARGEST = 8 * 1024 * 1024; // Google Play takes no larger screenshot.

const fits = (size, { width, height, turns }) =>
  (size.width === width && size.height === height) || (turns === true && size.width === height && size.height === width);

/** The screenshot as the stores take it. */
export function accept(file, spec) {
  const { width, height, platform } = spec;
  const size = describe(file);
  if (!fits(size, spec)) {
    throw new Error(`has ${size.width}x${size.height} pixels, not ${width}x${height}`);
  }
  const picture = opaque(file);
  if (blank(picture)) throw new Error('is empty');
  if (platform === 'android' && picture.length > LARGEST) throw new Error(`has ${picture.length} bytes`);
  return picture;
}

export function problems(folder, platforms) {
  const found = [];
  for (const [device, spec] of Object.entries(DEVICES)) {
    if (!platforms.includes(spec.platform)) continue;
    for (const language of Object.keys(LANGUAGES)) {
      for (const scene of scenesOf(device)) {
        for (const name of files(device, language, scene)) {
          const path = join(folder, name);
          if (!existsSync(path)) {
            found.push(`${name} is missing`);
            continue;
          }
          const { width, height, color } = describe(readFileSync(path));
          if (!fits({ width, height }, spec)) found.push(`${name} has ${width}x${height} pixels`);
          if (color !== 2) found.push(`${name} has an alpha channel`);
        }
      }
    }
  }
  return found;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const [folder, platform] = process.argv.slice(2);
  const platforms = { ios: ['ios'], android: ['android'], both: ['ios', 'android'] }[platform];
  if (!folder || !platforms) {
    console.error('usage: check.mjs <folder> <ios|android|both>');
    process.exit(2);
  }
  const found = problems(folder, platforms);
  for (const problem of found) console.error(problem);
  if (found.length > 0) process.exit(1);
  console.log('the screenshots are complete');
}
