// Writes emoji.json: every emoji of Unicode with its group, its skin tones, and its names and keywords in English and
// Japanese. Run it with `task emoji:generate`. The versions are pinned here; my takes the same list of emoji for its
// reactions (my ADR-0051 §6), so raise them together with it, and not before the font can draw the new ones.
import { createHash } from "node:crypto";
import { writeFileSync } from "node:fs";

const EMOJI = "18.0";
const CLDR = "49.0.0";
const cldr = `https://raw.githubusercontent.com/unicode-org/cldr-json/${CLDR}/cldr-json`;
const SOURCES = {
  list: [`https://unicode.org/Public/${EMOJI}.0/emoji/emoji-test.txt`, "8f3735cda1f92a779d78af67cf86066bb1f07143dc22f2ac29394d9bc57ab21a"],
  en: [`${cldr}/cldr-annotations-full/annotations/en/annotations.json`, "6b6b6e0e5f211bc31cf3fa39f385d80dea6cd19ee19bbc6db9071fce3ae5d360"],
  enDerived: [`${cldr}/cldr-annotations-derived-full/annotationsDerived/en/annotations.json`, "7aad034f689cb6553f8d7366bfee8c4ea2818c7776907bc5118aab575223dea3"],
  ja: [`${cldr}/cldr-annotations-full/annotations/ja/annotations.json`, "e42dacabf2eee0aab36c168c995efeaf8add896f8940c5ee86a809d85c2816e7"],
  jaDerived: [`${cldr}/cldr-annotations-derived-full/annotationsDerived/ja/annotations.json`, "3d83cf7e4093f7fe77055dc21b1a3a65cd8f48a0249127552d58d3b058dbe4cd"],
};
const TONES = ["1F3FB", "1F3FC", "1F3FD", "1F3FE", "1F3FF"].map((code) => String.fromCodePoint(parseInt(code, 16)));

async function fetchPinned([url, digest]) {
  const response = await fetch(url);
  if (!response.ok) throw new Error(`${url}: ${response.status}`);
  const text = await response.text();
  const found = createHash("sha256").update(text).digest("hex");
  if (found !== digest) throw new Error(`${url} is not the pinned file: ${found}`);
  return text;
}

const names = Object.keys(SOURCES);
const texts = await Promise.all(names.map((name) => fetchPinned(SOURCES[name])));
const source = Object.fromEntries(names.map((name, index) => [name, texts[index]]));

const plain = (emoji) => emoji.replaceAll("\uFE0F", "");
function annotations(language) {
  const base = JSON.parse(source[language]).annotations.annotations;
  const derived = JSON.parse(source[`${language}Derived`]).annotationsDerived.annotations;
  return (emoji) => {
    const found = [base[emoji], base[plain(emoji)], derived[emoji], derived[plain(emoji)]].filter(Boolean);
    const name = found.find((entry) => entry.tts)?.tts[0];
    if (!name) throw new Error(`CLDR has no name for ${emoji} in ${language}`);
    const words = new Set(found.flatMap((entry) => entry.default ?? []));
    words.delete(name);
    return [name, [...words].join("|")];
  };
}
const english = annotations("en");
const japanese = annotations("ja");

const groups = [];
const bases = new Map();
const toned = [];
for (const line of source.list.split("\n")) {
  if (line.startsWith("# group: ")) {
    const id = line.slice(9).trim().toLowerCase().replace(/[^a-z]+/g, "-");
    groups.push({ id, emoji: [] });
    continue;
  }
  const match = /^([0-9A-F ]+?)\s*; fully-qualified/.exec(line);
  if (!match) continue;
  const emoji = String.fromCodePoint(...match[1].split(" ").map((code) => parseInt(code, 16)));
  const used = new Set(TONES.filter((tone) => emoji.includes(tone)));
  if (used.size === 0) {
    const entry = { e: emoji, en: english(emoji), ja: japanese(emoji) };
    groups.at(-1).emoji.push(entry);
    bases.set(plain(emoji), entry);
  } else if (used.size === 1) {
    toned.push([emoji, [...used][0]]);
  }
}
// The same tone for everyone in an emoji: `t` has the five of them, from light to dark.
for (const [emoji, tone] of toned) {
  const stripped = plain(emoji).replaceAll(tone, "");
  // Two people holding hands have a code point of their own without a tone, and a sequence with one.
  const joined = {
    "\u{1F9D1}\u200D\u{1F91D}\u200D\u{1F9D1}": "\u{1F9D1}\u200D\u{1F91D}\u200D\u{1F9D1}",
    "\u{1FAF1}\u200D\u{1FAF2}": "\u{1F91D}",
  }[stripped];
  const entry = bases.get(stripped) ?? bases.get(joined);
  // Two people of whom only one has a tone are no choice of the picker.
  if (!entry) throw new Error(`no emoji without a tone for ${emoji}`);
  const place = TONES.indexOf(tone);
  entry.t ??= [];
  const count = [...emoji].filter((scalar) => scalar === tone).length;
  const before = entry.t[place];
  if (!before || [...before].filter((scalar) => scalar === tone).length < count) entry.t[place] = emoji;
}
const result = groups.filter((group) => group.emoji.length > 0);
for (const entry of result.flatMap((group) => group.emoji)) {
  if (entry.t && (entry.t.length !== 5 || entry.t.includes(undefined))) throw new Error(`${entry.e} lacks a tone`);
}
const lines = result.map(
  (group) => `{"id":${JSON.stringify(group.id)},"emoji":[\n${group.emoji.map((entry) => JSON.stringify(entry)).join(",\n")}\n]}`,
);
writeFileSync(
  new URL("emoji.json", import.meta.url),
  `{"version":${JSON.stringify(EMOJI)},"groups":[\n${lines.join(",\n")}\n]}\n`,
);
console.log(result.map((group) => `${group.id} ${group.emoji.length}`).join("\n"));
