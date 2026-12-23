// Draws the SVG pictures of this folder with a local Chrome, after a change to one of them:
// `node tools/shots/render.mjs`. The PNG files are committed, so that a run of the screenshots needs no browser.
import { execFileSync } from 'node:child_process';
import { cpSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { describe, opaque } from './png.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const ROOT = join(HERE, '../..');
const CHROME = process.env.CHROME ?? 'google-chrome';
const scratch = mkdtempSync(join(tmpdir(), 'mycroblog-art-'));

function draw(html, width, height, transparent = false) {
  const [page, out] = [join(scratch, 'page.html'), join(scratch, 'page.png')];
  writeFileSync(page, `<!doctype html><meta charset="utf-8"><style>html,body{margin:0}svg,img{display:block}</style>${html}`);
  execFileSync(CHROME, [
    '--headless=new', '--disable-gpu', '--no-sandbox', '--hide-scrollbars', `--user-data-dir=${join(scratch, 'chrome')}`,
    ...(transparent ? ['--default-background-color=00000000'] : []),
    `--window-size=${width},${height}`, `--screenshot=${out}`, pathToFileURL(page).href,
  ], { stdio: 'pipe' });
  const file = readFileSync(out);
  const size = describe(file);
  if (size.width !== width || size.height !== height) throw new Error(`Chrome drew ${size.width}x${size.height}, not ${width}x${height}`);
  return transparent ? file : opaque(file);
}

try {
  for (const name of readdirSync(join(HERE, 'art')).filter((file) => file.endsWith('.svg'))) {
    const svg = readFileSync(join(HERE, 'art', name), 'utf8');
    const [, width, height] = /width="(\d+)" height="(\d+)"/.exec(svg);
    writeFileSync(join(HERE, 'art', name.replace('.svg', '.png')), draw(svg, Number(width), Number(height), width === '256'));
  }

  // The pictures of the Google Play listing that are not screenshots, from the logo. They have no words, so that they
  // suit every language.
  cpSync(join(ROOT, 'site/public/icon.png'), join(scratch, 'icon.png'));
  // Google Play asks for an icon of 32 bits, unlike every other picture.
  const icon = opaque(draw('<img src="icon.png" width="512" height="512">', 512, 512), true);
  const feature = draw(readFileSync(join(HERE, 'feature.html'), 'utf8'), 1024, 500);
  const listings = join(ROOT, 'fastlane/metadata/android');
  for (const locale of readdirSync(listings)) {
    const images = join(listings, locale, 'images');
    mkdirSync(images, { recursive: true });
    writeFileSync(join(images, 'icon.png'), icon);
    writeFileSync(join(images, 'featureGraphic.png'), feature);
  }
} finally {
  rmSync(scratch, { recursive: true, force: true });
}
