// The pictures of the page of the apps (site/): `node tools/shots/site.mjs` makes small copies of the screenshots of the
// iPhone that task ios:shots took, for Git. It needs cwebp (brew install webp).
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { SHOT, shotAt } from '../../site/page.mjs';
import { LANGUAGES, SCENES, files } from './scenes.mjs';

const ROOT = fileURLToPath(new URL('../../', import.meta.url));
const DEVICE = 'iphone-69';

const copies = Object.keys(LANGUAGES).flatMap((language) =>
  SCENES.map((scene) => ({
    from: join(ROOT, 'fastlane', files(DEVICE, language, scene)[0]),
    to: join(ROOT, 'site/public', shotAt(language, scene)),
  })),
);
const missing = copies.filter(({ from }) => !existsSync(from));
if (missing.length > 0) {
  console.error(`${missing.map(({ from }) => from).join('\n')}\nare missing: run task ios:shots DEVICES=${DEVICE}`);
  process.exit(1);
}
for (const { from, to } of copies) {
  mkdirSync(dirname(to), { recursive: true });
  execFileSync('cwebp', ['-quiet', '-q', '82', '-m', '6', '-resize', String(SHOT.width), String(SHOT.height), from, '-o', to], { stdio: 'inherit' });
}
console.log(`${copies.length} pictures are in site/public/shots`);
