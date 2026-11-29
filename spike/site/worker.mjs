// Spike #2: the sign-in documents of mobile.mycroblog.dev, fixed in the Worker.
const HOST = "https://mobile.mycroblog.dev";
const APP_ID = "WWCT3WSFQR.dev.mycroblog.app";
const PACKAGE = "dev.mycroblog.app";
// The debug keystore of the decider's Mac; only the throwaway spike builds are signed with it.
const ANDROID_SHA256 = [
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
  fetch(request) {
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
    return new Response("Not found\n", { status: 404, headers: { "content-type": "text/plain" } });
  },
};
