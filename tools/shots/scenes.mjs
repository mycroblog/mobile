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

export const DEVICES = {
  'iphone-69': { platform: 'ios', width: 1320, height: 2868 },
  'iphone-63': { platform: 'ios', width: 1206, height: 2622 },
  'ipad-13': { platform: 'ios', width: 2064, height: 2752 },
  phone: { platform: 'android', width: 1080, height: 1920, folder: 'phoneScreenshots' },
  'tablet-7': { platform: 'android', width: 1200, height: 1920, folder: 'sevenInchScreenshots' },
  'tablet-10': { platform: 'android', width: 1600, height: 2560, folder: 'tenInchScreenshots' },
};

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
