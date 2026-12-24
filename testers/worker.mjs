// The page where the team accepts or rejects those who want to test the betas (ADR-0014 §3 to §5). The form that they
// send is in site/beta.mjs; both Workers share the database.
import { invite } from "./invite.mjs";
import { allowed } from "./jwt.mjs";

const KEPT_DAYS = 90;
const SHOWN = 100;
const NAMES = { ios: "iPhone・iPad", android: "Android" };

const html = (text) => String(text).replace(/[&<>"]/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]);

const HEADERS = {
  "content-type": "text/html; charset=utf-8",
  "cache-control": "no-store",
  "content-security-policy": "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'",
  // Not no-referrer, with which a browser hides the origin of the forms too.
  "referrer-policy": "same-origin",
  "x-content-type-options": "nosniff",
};

function page(rows, count) {
  const list = rows.map(
    ({ id, email, platform, created_at, accepted_at, failure }) => `<li><strong>${html(email)}</strong>
<span>${NAMES[platform]}・${new Date(created_at * 1000).toISOString().slice(0, 10)}</span>
${accepted_at ? `<p>承認済みですが、招待できていません：${html(failure ?? "途中で止まりました")}</p>` : ""}
<form method="post"><input type="hidden" name="id" value="${html(id)}">
<button name="action" value="accept">${accepted_at ? "もう一度招待" : "承認して招待"}</button> <button name="action" value="reject">却下</button></form></li>`,
  );
  return `<!doctype html>
<html lang="ja"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><meta name="color-scheme" content="light dark">
<title>ベータ版の申し込み</title>
<style>body{font-family:system-ui,sans-serif;max-width:44rem;margin:2rem auto;padding:0 1rem;line-height:1.6}ul{list-style:none;padding:0}
li{border-top:1px solid #8886;padding:1rem 0;overflow-wrap:anywhere}span{display:block}p{margin:.25rem 0}button{font:inherit;padding:.4rem 1rem;margin-top:.5rem}</style>
<h1>ベータ版の申し込み</h1>
<p>${count === 0 ? "申し込みはありません。" : `${count} 件${count > rows.length ? `のうち、古い ${rows.length} 件` : ""}`}</p>
<ul>${list.join("\n")}</ul>
</html>
`;
}

async function decide(form, env, tools) {
  const id = String(form.get("id"));
  if (form.get("action") === "reject") {
    await env.DB.prepare("DELETE FROM applications WHERE id = ?").bind(id).run();
    return;
  }
  if (form.get("action") !== "accept") return;
  const application = await env.DB.prepare("SELECT email, platform FROM applications WHERE id = ?").bind(id).first();
  if (!application) return;
  await env.DB.prepare("UPDATE applications SET accepted_at = ?, failure = NULL WHERE id = ?").bind(Math.floor(tools.now / 1000), id).run();
  try {
    await invite(application, env, tools);
  } catch (error) {
    await env.DB.prepare("UPDATE applications SET failure = ? WHERE id = ?").bind(error.message, id).run();
    return;
  }
  await env.DB.prepare("DELETE FROM applications WHERE id = ?").bind(id).run();
}

export async function handle(request, env, tools) {
  const token = request.headers.get("cf-access-jwt-assertion");
  if (!(await allowed(token, { team: env.ACCESS_TEAM, aud: env.ACCESS_AUD, ...tools }))) {
    return new Response("Forbidden\n", { status: 403 });
  }
  const url = new URL(request.url);
  if (url.pathname !== "/") return new Response("Not found\n", { status: 404 });
  if (request.method === "POST") {
    // Another site could make the browser of someone who is logged in send the form.
    if (request.headers.get("origin") !== url.origin) return new Response("Forbidden\n", { status: 403 });
    await decide(await request.formData(), env, tools);
    return new Response(null, { status: 303, headers: { location: "/" } });
  }
  const { results } = await env.DB.prepare("SELECT * FROM applications ORDER BY created_at LIMIT ?").bind(SHOWN).all();
  const { count } = await env.DB.prepare("SELECT count(*) AS count FROM applications").first();
  return new Response(page(results, count), { headers: HEADERS });
}

export default {
  fetch: (request, env) => handle(request, env, { fetch: (...args) => fetch(...args), now: Date.now() }),
  async scheduled({ scheduledTime }, env) {
    await env.DB.prepare("DELETE FROM applications WHERE created_at < ?").bind(Math.floor(scheduledTime / 1000) - KEPT_DAYS * 86_400).run();
  },
};
