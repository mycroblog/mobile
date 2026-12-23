// What keeps the relay in shape while anyone may register: the limit on registrations, and the removal of dead ones.
import { describe, expect, test } from "bun:test";
import { network } from "../src/app";
import { prune } from "../src/prune";
import { createSqlStore } from "../src/store";
import worker, { type Env } from "../src/worker";
import { APNS_TOKEN, FCM_TOKEN, harness, hexToken, patch, push, register, START, subscribed } from "./support/harness";
import { TestDatabase } from "./support/sqlite";

const DAY = 86_400_000;

describe("the limit on registrations", () => {
  const request = (address: string) => ({
    method: "POST",
    headers: { "content-type": "application/json", "cf-connecting-ip": address },
    body: JSON.stringify({ platform: "apns", token: APNS_TOKEN }),
  });

  test("answers 429 with Retry-After and records nothing once an address has had its share", async () => {
    const asked: string[] = [];
    const h = await harness({
      mayRegister: async (address) => {
        asked.push(address);
        return address !== "203.0.113.9";
      },
    });
    const refused = await h.app.request("/push/registrations", request("203.0.113.9"));
    expect(refused.status).toBe(429);
    expect(refused.headers.get("retry-after")).toBe("60");
    expect(h.db.registrations()).toHaveLength(0);
    expect((await h.app.request("/push/registrations", request("198.51.100.1"))).status).toBe(201);
    expect(asked).toEqual(["203.0.113.9", "198.51.100.1"]);
  });

  test("does not touch pushes and changes of registrations", async () => {
    let limited = false;
    const h = await harness({ mayRegister: async () => !limited });
    const { sender, registration } = await subscribed(h, "apns");
    limited = true;
    expect((await push(h, registration, { sender })).status).toBe(201);
    expect((await patch(h, registration.id, registration.secret, { token: hexToken() })).status).toBe(204);
  });

  test.each([
    ["203.0.113.9", "203.0.113.9"],
    ["2001:db8:1:2:3:4:5:6", "2001:db8:1:2::/64"],
    ["2001:DB8:1:2::9", "2001:db8:1:2::/64"],
    ["2001:0db8::1", "2001:db8:0:0::/64"],
    ["::1", "0:0:0:0::/64"],
  ])("counts %s as %s", (address, expected) => {
    expect(network(address)).toBe(expected);
  });

  test("comes from the binding of the Worker", async () => {
    const keys: string[] = [];
    const env: Env = {
      DB: new TestDatabase(),
      REGISTRATION_LIMIT: {
        limit: async ({ key }) => {
          keys.push(key);
          return { success: false };
        },
      },
      ORIGIN: "https://relay.test",
    };
    const response = await worker.fetch(
      new Request("https://relay.test/push/registrations", request("2001:db8:1:2::9")),
      env,
    );
    expect(response.status).toBe(429);
    expect(keys).toEqual(["2001:db8:1:2::/64"]);
  });
});

describe("the daily removal", () => {
  test("removes what was reported gone 30 days ago, unless the device came back", async () => {
    const h = await harness();
    const { sender, registration: gone } = await subscribed(h, "fcm");
    const { sender: other, registration: back } = await subscribed(h, "apns");
    h.fcm = () => Response.json({ error: { details: [{ errorCode: "UNREGISTERED" }] } }, { status: 404 });
    h.apns = () => Response.json({ reason: "Unregistered" }, { status: 410 });
    expect((await push(h, gone, { sender })).status).toBe(410);
    expect((await push(h, back, { sender: other })).status).toBe(410);
    expect((await patch(h, back.id, back.secret, { token: hexToken() })).status).toBe(204);

    const store = createSqlStore(h.db);
    await prune(store, START + 30 * DAY);
    expect(h.db.registrations()).toHaveLength(2);
    await prune(store, START + 30 * DAY + 1000);
    expect(h.db.registrations().map((row) => row.id)).toEqual([back.id]);
    // The app registers anew when it hears that.
    expect((await patch(h, gone.id, gone.secret, { token: FCM_TOKEN })).status).toBe(404);
  });

  test("removes one without a VAPID key after a day, and keeps one that is only quiet", async () => {
    const h = await harness();
    await register(h, "fcm", FCM_TOKEN);
    const { registration: quiet } = await subscribed(h, "apns");
    const store = createSqlStore(h.db);
    await prune(store, START + DAY);
    expect(h.db.registrations()).toHaveLength(2);
    await prune(store, START + 400 * DAY);
    expect(h.db.registrations().map((row) => row.id)).toEqual([quiet.id]);
  });

  test("runs from the cron trigger of the Worker", async () => {
    const h = await harness();
    await register(h, "fcm", FCM_TOKEN);
    const env = { DB: h.db, REGISTRATION_LIMIT: { limit: async () => ({ success: true }) } };
    await worker.scheduled({ scheduledTime: START + 2 * DAY }, env);
    expect(h.db.registrations()).toHaveLength(0);
  });
});
