// Puts the pictures that the apps drew where the stores' tools read them: `node tools/shots/arrange.mjs <drawn> <out>
// <device>...` takes <device>-<language>-<scene>.png of each device from the folder <drawn>, refuses what the stores
// refuse, and lays <out> out as fastlane/ is.
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { accept } from './check.mjs';
import { DEVICES, LANGUAGES, files, scenesOf } from './scenes.mjs';

/** Returns what is wrong with the pictures, which are then not all in `out`. */
export function arrange(drawn, out, devices) {
  const wrong = [];
  for (const device of devices) {
    for (const language of Object.keys(LANGUAGES)) {
      for (const scene of scenesOf(device)) {
        const name = `${device}-${language}-${scene}.png`;
        try {
          if (!existsSync(join(drawn, name))) throw new Error('is missing');
          const picture = accept(readFileSync(join(drawn, name)), DEVICES[device]);
          for (const file of files(device, language, scene)) {
            mkdirSync(dirname(join(out, file)), { recursive: true });
            writeFileSync(join(out, file), picture);
          }
        } catch (error) {
          wrong.push(`${name} ${error.message}`);
        }
      }
    }
  }
  return wrong;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const [drawn, out, ...devices] = process.argv.slice(2);
  if (devices.length === 0 || devices.some((device) => !DEVICES[device])) {
    console.error(`usage: arrange.mjs <drawn> <out> <${Object.keys(DEVICES).join('|')}>...`);
    process.exit(2);
  }
  const wrong = arrange(drawn, out, devices);
  for (const one of wrong) console.error(one);
  if (wrong.length > 0) process.exit(1);
}
