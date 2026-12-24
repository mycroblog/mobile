// The page that introduces the apps, in the languages of texts.mjs. It has no script and loads only the icon and
// the screenshots.
import { CONTACT, DISCUSSIONS, texts } from "./texts.mjs";

export const HOST = "https://mobile.mycroblog.dev";

/** The address of each listing, or null until the store has published the app. */
const STORES = [
  { name: "App Store", url: null },
  { name: "Google Play", url: null },
];

export const html = (text) => text.replace(/[&<>"]/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]);
export const link = (url, text) => `<a href="${url}">${html(text)}</a>`;

/** The language of texts.mjs that a language tag reads best, or undefined. */
function known(tag) {
  const [language, ...rest] = tag.toLowerCase().split("-");
  if (language === "zh") return rest.some((part) => ["hant", "tw", "hk", "mo"].includes(part)) ? "zh-Hant" : "zh-Hans";
  if (language === "pt") return "pt-BR";
  return Object.keys(texts).find((one) => one === language);
}

/** The best language for an Accept-Language header. */
export function languageOf(header) {
  const wanted = (header ?? "")
    .split(",")
    .map((entry) => {
      const [tag, ...parameters] = entry.trim().split(";");
      const quality = parameters.map((one) => one.trim()).find((one) => one.startsWith("q="));
      return { tag, quality: quality ? Number(quality.slice(2)) || 0 : 1 };
    })
    .filter(({ quality }) => quality > 0)
    .sort((a, b) => b.quality - a.quality);
  return wanted.map(({ tag }) => known(tag)).find(Boolean) ?? "en";
}

/** The language of an address like /ja/, or undefined. */
export const languageAt = (pathname) =>
  Object.keys(texts).find((one) => pathname === `/${one.toLowerCase()}/` || pathname === `/${one.toLowerCase()}`);

const at = (language) => `/${language.toLowerCase()}/`;

/** The headers of every page, besides how long it may be kept. */
export const pageHeaders = (language) => ({
  "content-type": "text/html; charset=utf-8",
  "content-language": language,
  "content-security-policy":
    "default-src 'none'; style-src 'unsafe-inline'; img-src 'self'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'",
  "referrer-policy": "no-referrer",
  "x-content-type-options": "nosniff",
});

/** The scenes of the screenshots, in the order of `shots` in texts.mjs, and the size of their copies in public/. */
const SCENES = ["home", "thread", "voice", "event", "notifications", "profile"];
export const SHOT = { width: 660, height: 1434 };
export const shotAt = (language, scene) => `/shots/${language.toLowerCase()}/${scene}.webp`;

export const STYLE = `
:root{--coral:#ff6b6b;--ink:#2a1210;--page:#fffaf7;--text:#2a1210;--soft:#6d4f4a;--line:#f0dcd5;--link:#b3261e}
@media(prefers-color-scheme:dark){:root{--page:#1b1110;--text:#f8ebe7;--soft:#c7aaa4;--line:#402a27;--link:#ff9d94}}
*{box-sizing:border-box}
html{-webkit-text-size-adjust:100%}
body{margin:0;background:var(--page);color:var(--text);line-height:1.7;overflow-wrap:break-word;
font-family:ui-rounded,system-ui,"Noto Sans",sans-serif}
:root:lang(ja) body{font-family:ui-rounded,"Hiragino Maru Gothic ProN",system-ui,"Noto Sans JP",sans-serif}
:lang(ja){line-break:strict;word-break:auto-phrase}
header{background:var(--coral);color:var(--ink)}
.in{max-width:68rem;margin-inline:auto;padding-inline:1.5rem}
.hero{display:grid;gap:0 2rem;align-items:center;padding-block:1rem 3.5rem}
.hero img{width:15rem;height:auto;aspect-ratio:8/5;object-fit:cover;margin-left:-2.6rem;display:block}
h1{font-size:1.05rem;font-weight:600;margin:0 0 .75rem}
.lead{font-size:clamp(2rem,6vw,3.5rem);line-height:1.2;font-weight:800;letter-spacing:-.02em;margin:0 0 1.25rem;text-wrap:balance}
.about{max-width:38rem;margin:0 0 2rem;font-size:1.05rem}
.stores{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,15rem),1fr));max-width:33rem;gap:.75rem;margin:0;padding:0;list-style:none}
.stores>li>*{display:block;height:100%;padding:.7rem 1.25rem;border-radius:1rem;border:2px solid var(--ink);color:inherit;text-decoration:none}
.stores a{background:var(--ink);color:#fff}
.beta{margin:1.25rem 0 0}
.beta a{color:inherit;font-weight:600}
.stores strong{display:block;font-size:1.15rem;line-height:1.4}
.stores small{display:block;font-size:.85rem;line-height:1.5}
main{padding-block:3.5rem}
.shots{display:flex;gap:1.25rem;margin:0;padding:3.5rem max(1.5rem,(100% - 65rem)/2) 1rem;list-style:none;overflow-x:auto;scroll-snap-type:x proximity;scroll-padding-inline:max(1.5rem,(100% - 65rem)/2)}
.shots:focus-visible{outline:3px solid var(--link);outline-offset:-3px}
.shots li{flex:none;scroll-snap-align:start}
.shots img{display:block;width:15rem;height:auto;border:1px solid var(--line);border-radius:1.75rem}
.features{display:grid;gap:2rem 3rem;margin:0;padding:0;list-style:none;grid-template-columns:repeat(auto-fit,minmax(min(100%,17rem),1fr))}
.features h2{font-size:1.2rem;line-height:1.4;margin:0 0 .35rem}
.features p,.help p{margin:0;color:var(--soft)}
.help{display:grid;gap:2rem 3rem;margin-top:3.5rem;padding-top:2.5rem;border-top:1px solid var(--line);
grid-template-columns:repeat(auto-fit,minmax(min(100%,22rem),1fr))}
.help h2{font-size:1.4rem;margin:0 0 .5rem}
.help p+p{margin-top:.75rem}
a{color:var(--link);text-underline-offset:.2em}
a:focus-visible{outline:3px solid currentColor;outline-offset:3px;border-radius:.3rem}
footer{padding-bottom:3rem;font-size:.95rem}
footer nav{border-top:1px solid var(--line);padding-top:2rem}
footer ul{display:flex;flex-wrap:wrap;gap:.25rem 1.25rem;margin:0 0 1rem;padding:0;list-style:none}
footer a{display:inline-block;padding:.35rem 0}
[aria-current]{color:inherit;font-weight:700;text-decoration:none}
@media(min-width:52rem){.hero{grid-template-columns:1fr 24rem;padding-block:3.5rem}
.hero img{order:1;width:30rem;max-width:none;margin:0 -3rem}}
`;

export function page(language) {
  const t = texts[language];
  const stores = STORES.map(({ name, url }, i) => {
    const inside = `<strong>${name}</strong><small>${html(url ? t.get : t.soon)}</small><small>${html(t.needs[i])}</small>`;
    return `<li>${url ? `<a href="${url}">${inside}</a>` : `<div>${inside}</div>`}</li>`;
  });
  // The pages of legal.mjs, which are in English and Japanese.
  const legal = ["privacy", "terms", "child-safety"].map(
    (name, i) => `<li>${link(`/${language === "ja" ? "ja" : "en"}/${name}`, t.legal[i])}</li>`,
  );
  const features = t.features.map(([title, text]) => `<li><h2>${html(title)}</h2><p>${html(text)}</p></li>`);
  const shots = SCENES.map((scene, i) => {
    const size = `width="${SHOT.width}" height="${SHOT.height}"`;
    return `<li><img src="${shotAt(language, scene)}" ${size} loading="lazy" alt="${html(t.shots[i])}"></li>`;
  });
  const languages = Object.entries(texts).map(([one, { name }]) => {
    const current = one === language ? ' aria-current="page"' : "";
    return `<li><a href="${at(one)}" lang="${one}" hreflang="${one}"${current}>${name}</a></li>`;
  });
  const alternates = Object.keys(texts).map((one) => `<link rel="alternate" hreflang="${one}" href="${HOST}${at(one)}">`);
  return `<!doctype html>
<html lang="${language}">
<meta charset="utf-8">
<meta name="viewport" content="width=device-width">
<meta name="color-scheme" content="light dark">
<title>${html(t.title)}</title>
<meta name="description" content="${html(t.about)}">
<meta property="og:title" content="${html(t.title)}">
<meta property="og:description" content="${html(t.lead)}">
<meta property="og:image" content="${HOST}/icon.png">
<link rel="icon" href="/icon.png">
<link rel="canonical" href="${HOST}${at(language)}">
${alternates.join("\n")}
<link rel="alternate" hreflang="x-default" href="${HOST}/">
<style>${STYLE}</style>
<header><div class="in hero">
<img src="/icon.png" width="1024" height="1024" alt="">
<div>
<h1>${html(t.title)}</h1>
<p class="lead">${html(t.lead)}</p>
<p class="about">${html(t.about)}</p>
<ul class="stores">${stores.join("")}</ul>
<p class="beta"><a href="${at(language)}beta">${html(t.beta.link)}</a></p>
</div></div></header>
<ul class="shots" tabindex="0" aria-label="${html(t.screens)}">${shots.join("\n")}</ul>
<main class="in">
<ul class="features">${features.join("\n")}</ul>
<div class="help">
<section id="support"><h2>${html(t.support)}</h2>
<p>${html(t.help[0])}${link(`mailto:${CONTACT}`, CONTACT)}${html(t.help[1])}${link(DISCUSSIONS, t.discussions)}${html(t.help[2])}</p>
<p>${html(t.server)}</p></section>
<section id="delete-account"><h2>${html(t.leave)}</h2><p>${html(t.leaving)}</p></section>
</div>
</main>
<footer class="in">
<nav aria-label="${html(t.languages)}"><ul>${languages.join("")}</ul></nav>
<ul>${legal.join("")}</ul>
<ul><li>${link("https://mycroblog.dev/", t.project)}</li><li>${link("https://github.com/mycroblog/mobile", t.source)}</li></ul>
</footer>
</html>
`;
}
