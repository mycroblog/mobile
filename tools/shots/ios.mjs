// What the UI test of the iOS app (ScreenshotTests) opens, as JSON: `node tools/shots/ios.mjs <device> <unrecorded>`
// prints the scenes of each language with the launch arguments that play its recording (shared/fixtures/store).
// <unrecorded> is the file in which the app names what it asked for and the recording lacks.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { LANGUAGES, SCENES } from './scenes.mjs';
import { contentOf } from './stage.mjs';

const at = (path) => fileURLToPath(new URL(`../../${path}`, import.meta.url));

/** What the screen of each scene shows once it has loaded: an identifier, or a part of a label. */
const shown = (ids, text) => ({
  home: `timeline-entry-${ids.sea}`,
  thread: `thread-post-${ids.reply}`,
  voice: text.names.noah,
  event: text.place,
  notifications: `notification-${ids.notification}`,
  profile: text.note.slice(0, 16),
});

export function iosScenes(device, unrecorded) {
  return Object.entries(LANGUAGES).map(([language, { region }]) => {
    const recording = at(`shared/fixtures/store/${language}.json`);
    const shows = shown(JSON.parse(readFileSync(recording, 'utf8')).ids, contentOf(language));
    return SCENES.map((scene) => ({
      name: `${device}-${language}-${scene}`,
      shows: shows[scene],
      arguments: [
        '-AppleLanguages', `(${language})`,
        '-AppleLocale', `${language.replace('-BR', '').replace('-', '_')}_${region}`,
        '-accountsForTesting', 'https://social.example access refresh',
        '-storeRecording', recording,
        '-storeArt', at('tools/shots/art'),
        '-storeScene', scene,
        '-storeUnrecorded', unrecorded,
      ],
    }));
  });
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const [device, unrecorded] = process.argv.slice(2);
  console.log(JSON.stringify(iosScenes(device, unrecorded)));
}
