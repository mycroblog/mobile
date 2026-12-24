// The sign-in documents of mobile.mycroblog.dev (ADR-0004 §4), fixed in the Worker, the page of the apps, their
// legal pages, and the form of those who want to test the betas (ADR-0014).
import { apply, beta, betaAt } from "./beta.mjs";
import { legal, legalAt } from "./legal.mjs";
import { languageAt, languageOf, page, pageHeaders } from "./page.mjs";

const HOST = "https://mobile.mycroblog.dev";
const APP_ID = "WWCT3WSFQR.dev.mycroblog.app";
const PACKAGE = "dev.mycroblog.app";
// The certificates whose builds a sign-in may return to.
const ANDROID_SHA256 = [
  // The release keystore: the environment beta-android of GitHub Actions signs with it.
  "F6:D8:8D:C7:BF:B9:D7:28:41:20:3A:1D:F1:5A:D0:49:73:34:F6:FC:7E:E3:C4:1F:A4:3B:0A:ED:92:B8:3B:6C",
  // The release keystore before it, for the builds it signed.
  "20:E9:D6:F3:FE:BB:48:9E:B0:0F:B7:4F:DF:1E:98:26:0F:36:8E:EA:F1:03:F6:80:29:38:50:0B:EA:99:14:EF",
  // The debug keystore of the decider's Mac, for local builds.
  "DE:A0:78:7E:2F:13:9B:F7:F3:D8:4D:F4:8B:AA:AE:39:15:A1:92:79:77:36:00:6D:7B:35:54:13:AB:AD:F3:BA",
];

const CLIENT_ID = `${HOST}/oauth/client-metadata.json`;
const REDIRECT = `${HOST}/oauth/callback`;

const documents = {
  "/.well-known/apple-app-site-association": {
    applinks: { details: [{ appIDs: [APP_ID], components: [{ "/": "/oauth/callback" }] }] },
    webcredentials: { apps: [APP_ID] },
  },
  "/.well-known/assetlinks.json": [
    {
      relation: ["delegate_permission/common.handle_all_urls"],
      target: { namespace: "android_app", package_name: PACKAGE, sha256_cert_fingerprints: ANDROID_SHA256 },
    },
  ],
  "/oauth/client-metadata.json": {
    client_id: CLIENT_ID,
    client_name: "mycroblog",
    client_uri: HOST,
    redirect_uris: [REDIRECT],
    grant_types: ["authorization_code", "refresh_token"],
    response_types: ["code"],
    token_endpoint_auth_method: "none",
  },
};

const callbackPage = `<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width">
<title>mycroblog</title><p>Return to the mycroblog app to finish signing in.</p>`;

export default {
  async fetch(request, env) {
    const { pathname } = new URL(request.url);
    const doc = documents[pathname];
    if (doc) {
      return new Response(JSON.stringify(doc), {
        headers: { "content-type": "application/json", "cache-control": "public, max-age=3600" },
      });
    }
    if (pathname === "/oauth/callback") {
      return new Response(callbackPage, {
        headers: { "content-type": "text/html; charset=utf-8", "cache-control": "no-store" },
      });
    }
    const preferred = languageOf(request.headers.get("accept-language"));
    const form = betaAt(pathname, preferred);
    if (form && request.method === "POST") return apply(request, env, form);
    const policy = legalAt(pathname, preferred);
    const language = form ?? policy?.language ?? (pathname === "/" ? preferred : languageAt(pathname));
    if (language) {
      const body = form ? beta(form, new URL(request.url).search === "?sent" ? "thanks" : undefined) : policy ? legal(language, policy.name) : page(language);
      return new Response(body, {
        headers: { ...pageHeaders(language), "cache-control": "public, max-age=300", vary: "accept-language" },
      });
    }
    return new Response("Not found\n", { status: 404, headers: { "content-type": "text/plain" } });
  },
};
