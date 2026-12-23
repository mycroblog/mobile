// What the store screenshots are: their scenes, languages, devices and folders. The order of the scenes is their order
// in the stores.
export const SCENES = ['home', 'thread', 'voice', 'event', 'notifications', 'profile'];

/** Each language of the apps with the folders of its listing, and the region whose formats its pictures use. */
export const LANGUAGES = {
  en: { region: 'US', ios: ['en-US'], android: ['en-US'] },
  ja: { region: 'JP', ios: ['ja'], android: ['ja-JP'] },
  de: { region: 'DE', ios: ['de-DE'], android: ['de-DE'] },
  es: { region: 'ES', ios: ['es-ES', 'es-MX'], android: ['es-ES', 'es-419'] },
  fr: { region: 'FR', ios: ['fr-FR'], android: ['fr-FR'] },
  'pt-BR': { region: 'BR', ios: ['pt-BR'], android: ['pt-BR'] },
  'zh-Hans': { region: 'CN', ios: ['zh-Hans'], android: ['zh-CN'] },
  'zh-Hant': { region: 'TW', ios: ['zh-Hant'], android: ['zh-TW'] },
};

/**
 * The App Store shows both displays of the iPhone Duo in one row, sorted by file name, which takes ten pictures: the
 * six scenes on the inner display, then four on the outer one. The store takes each display also turned, and `turns` says
 * that the pictures may be so: which way up a display is belongs to the simulator. `dated` says that the status bar has
 * the date, which is in the language of the system and not of the app.
 */
export const DEVICES = {
  'iphone-69': { platform: 'ios', width: 1320, height: 2868 },
  'iphone-63': { platform: 'ios', width: 1206, height: 2622 },
  'ipad-13': { platform: 'ios', width: 2064, height: 2752, dated: true },
  'duo-inner': { platform: 'ios', width: 2853, height: 2007, turns: true, hinge: Math.PI },
  'duo-outer': { platform: 'ios', width: 1398, height: 2034, turns: true, hinge: 0, scenes: ['home', 'thread', 'voice', 'notifications'] },
  phone: { platform: 'android', width: 1080, height: 1920, folder: 'phoneScreenshots' },
  'tablet-7': { platform: 'android', width: 1200, height: 1920, folder: 'sevenInchScreenshots' },
  'tablet-10': { platform: 'android', width: 1600, height: 2560, folder: 'tenInchScreenshots' },
};

/** The scenes that are photographed on the device. */
export const scenesOf = (device) => DEVICES[device].scenes ?? SCENES;

/** Where the pictures of a scene go: the folders that deliver and supply read, laid out as in fastlane/. */
export function files(device, language, scene) {
  const { platform, folder } = DEVICES[device];
  const number = SCENES.indexOf(scene) + 1;
  return LANGUAGES[language][platform].map((locale) =>
    platform === 'ios'
      ? `screenshots/${locale}/${device}_${number}_${scene}.png`
      : `metadata/android/${locale}/images/${folder}/${number}_${scene}.png`,
  );
}
