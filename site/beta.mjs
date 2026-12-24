// The form of those who want to test the betas (ADR-0014 §2). It only stores the application: testers/ has the page
// where the team decides on it, and the keys.
import { TEXT } from "./legal.mjs";
import { HOST, STYLE, html, languageAt, pageHeaders } from "./page.mjs";
import { texts } from "./texts.mjs";

const PLATFORMS = { ios: "iPhone / iPad", android: "Android" };
const EMAIL = /^[^\s@<>()",;:\\]+@[^\s@<>()",;:\\]+\.[^\s@<>()",;:\\.]+$/;
const LARGEST = 2048;

const at = (language) => `/${language.toLowerCase()}/beta`;

/** The language of /beta, which asks the browser, or of an address like /ja/beta. Undefined for others. */
export function betaAt(pathname, preferred) {
  if (pathname === "/beta") return preferred;
  return pathname.endsWith("/beta") ? languageAt(pathname.slice(0, -"beta".length)) : undefined;
}

const FORM = `
form{margin:2rem 0;display:grid;gap:1.25rem;max-width:28rem}
fieldset{border:0;margin:0;padding:0}
label,legend{font-weight:600;padding:0}
fieldset label{display:block;font-weight:400;padding:.35rem 0}
input[type=email]{display:block;width:100%;margin-top:.35rem;padding:.7rem .9rem;font:inherit;color:inherit;background:transparent;border:2px solid var(--soft);border-radius:.75rem}
button{justify-self:start;font:inherit;font-weight:700;padding:.7rem 1.75rem;border:0;border-radius:1rem;background:var(--coral);color:#2a1210;cursor:pointer}
input:focus-visible,button:focus-visible{outline:3px solid var(--link);outline-offset:3px}
.text .problem{color:var(--link);font-weight:600}
`;

/** The page in a language: the form, the form with the problem "wrong" or "busy", or the thanks. */
export function beta(language, state) {
  const { beta: t, legal, languages } = texts[language];
  const thanks = state === "thanks";
  const title = thanks ? t.thanks[0] : t.title;
  const choices = Object.entries(PLATFORMS).map(
    ([value, name]) => `<label><input type="checkbox" name="platform" value="${value}"> ${name}</label>`,
  );
  const links = Object.entries(texts).map(
    ([one, { name }]) => `<li><a href="${at(one)}" lang="${one}" hreflang="${one}"${one === language ? ' aria-current="page"' : ""}>${name}</a></li>`,
  );
  const body = thanks
    ? `<p>${html(t.thanks[1])}</p>`
    : `<p>${html(t.lead)}</p>
${state ? `<p class="problem" role="alert">${html(t[state])}</p>` : ""}
<form method="post" action="${at(language)}">
<label>${html(t.email)}<input type="email" name="email" autocomplete="email" maxlength="254" required></label>
<fieldset><legend>${html(t.system)}</legend>${choices.join("")}</fieldset>
<button>${html(t.send)}</button>
</form>
<p>${html(t.hint)}</p>
<p>${html(t.note)}</p>
<p><a href="/${language === "ja" ? "ja" : "en"}/privacy">${html(legal[0])}</a></p>`;
  return `<!doctype html>
<html lang="${language}">
<meta charset="utf-8">
<meta name="viewport" content="width=device-width">
<meta name="color-scheme" content="light dark">
<title>${html(title)} – mycroblog</title>
<meta name="description" content="${html(t.lead)}">
<link rel="icon" href="/icon.png">
<link rel="canonical" href="${HOST}${at(language)}">
<style>${STYLE}${TEXT}${FORM}</style>
<header><div class="in top"><a href="/${language.toLowerCase()}/">mycroblog</a></div></header>
<main class="in"><article class="text">
<h1>${html(title)}</h1>
${body}
</article></main>
<footer class="in"><nav aria-label="${html(languages)}"><ul>${links.join("")}</ul></nav></footer>
</html>
`;
}

/** An address, or the /64 network of an IPv6 one, where each home has at least that many addresses. */
export function network(address) {
  if (!address.includes(":")) return address;
  const [head, tail] = address.toLowerCase().split("::", 2);
  const groups = head ? head.split(":") : [];
  if (tail !== undefined) {
    const last = tail ? tail.split(":") : [];
    while (groups.length + last.length < 8) groups.push("0");
    groups.push(...last);
  }
  return `${groups.slice(0, 4).map((group) => group.replace(/^0+(?=.)/, "")).join(":")}::/64`;
}

async function read(request) {
  if (Number(request.headers.get("content-length") ?? 0) > LARGEST) return undefined;
  const body = await request.text();
  if (body.length > LARGEST) return undefined;
  const form = new URLSearchParams(body);
  const email = (form.get("email") ?? "").trim();
  const platforms = [...new Set(form.getAll("platform"))];
  if (platforms.length === 0 || !platforms.every((one) => Object.hasOwn(PLATFORMS, one))) return undefined;
  return email.length <= 254 && EMAIL.test(email) ? { email, platforms } : undefined;
}

/** Takes an application, as one for each platform. One that is there already gets the same answer as a new one, and changes nothing. */
export async function apply(request, env, language) {
  const refuse = (state, status) =>
    new Response(beta(language, state), { status, headers: { ...pageHeaders(language), "cache-control": "no-store" } });
  // Cloudflare sets the header and replaces what a client sent. The address goes nowhere but into the limit.
  const address = request.headers.get("cf-connecting-ip") ?? "";
  if (!(await env.APPLICATION_LIMIT.limit({ key: network(address) })).success) return refuse("busy", 429);
  const application = await read(request);
  if (!application) return refuse("wrong", 400);
  for (const platform of application.platforms) {
    await env.DB.prepare("INSERT INTO applications (id, email, platform, created_at) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING")
      .bind(crypto.randomUUID(), application.email, platform, Math.floor(Date.now() / 1000))
      .run();
  }
  return new Response(null, { status: 303, headers: { location: `${at(language)}?sent`, "cache-control": "no-store" } });
}
