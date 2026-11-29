// Spike #2: lets a phone on the LAN reach the local my over https. my listens on 127.0.0.1 and believes it is
// localhost:8790; a phone refuses its sign-in page over plain http (secure-context APIs, Secure cookies).
// node spike/lan-proxy.mjs <host name> <lan ip> <port> <cert.pem> <key.pem>
import http from "node:http";
import https from "node:https";
import { readFileSync } from "node:fs";

const [name, lan, portArg, cert, key] = process.argv.slice(2);
const port = Number(portArg);
const target = { host: "127.0.0.1", port: 8790 };
const inner = "localhost:8790";
const outer = `${name}:${port}`;
const swap = (v, from, to) => (typeof v === "string" ? v.split(from).join(to) : v);

https
  .createServer({ cert: readFileSync(cert), key: readFileSync(key) }, (req, res) => {
    const headers = { ...req.headers, host: inner };
    for (const h of ["origin", "referer"]) if (headers[h]) headers[h] = swap(headers[h], `https://${outer}`, `http://${inner}`);
    const up = http.request({ ...target, method: req.method, path: req.url, headers }, (r) => {
      const out = { ...r.headers };
      const fix = (v) =>
        swap(swap(v, `http://${inner}`, `https://${outer}`), encodeURIComponent(`http://${inner}`), encodeURIComponent(`https://${outer}`));
      if (out.location) out.location = fix(out.location);
      if (out["content-security-policy"]) out["content-security-policy"] = fix(out["content-security-policy"]);
      console.log(req.method, req.url.split("?")[0], r.statusCode, out.location ?? "");
      const type = String(out["content-type"] ?? "");
      if (!/text\/html|json/.test(type) || out["content-encoding"]) {
        res.writeHead(r.statusCode, out);
        r.pipe(res);
        return;
      }
      const chunks = [];
      r.on("data", (c) => chunks.push(c));
      r.on("end", () => {
        const body = Buffer.from(fix(Buffer.concat(chunks).toString("utf8")));
        delete out["content-length"];
        res.writeHead(r.statusCode, { ...out, "content-length": body.length });
        res.end(body);
      });
    });
    up.on("error", (e) => res.writeHead(502).end(String(e)));
    req.pipe(up);
  })
  .listen(port, lan, () => console.log(`https://${outer} -> http://${inner}`));
