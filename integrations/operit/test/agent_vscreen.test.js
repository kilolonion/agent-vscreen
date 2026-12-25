"use strict";
// The package against local HTTP fixtures: who gets the onboarding code, and what is sent afterwards. Run: node --test integrations/operit/test/agent_vscreen.test.js
const test = require("node:test");
const assert = require("node:assert");
const http = require("node:http");
const crypto = require("node:crypto");
const path = require("node:path");

const PKG = path.join(__dirname, "../dist/packages/agent_vscreen.js");
const CODE = "avc_" + "c".repeat(24);
const TOKEN = "avs_abc123_" + "s".repeat(24);
const sha = s => crypto.createHash("sha256").update(s).digest("hex");
const KEY = sha("s".repeat(24));

/** An app on this phone. A real one holds the token and redeems the code; any other only says it is Agent-VScreen. */
async function app(port, real) {
    const seen = [];
    const me = { seen: seen };
    const srv = http.createServer((req, res) => {
        let body = "";
        req.on("data", d => { body += d; });
        req.on("end", () => {
            const u = new URL(req.url, "http://x");
            seen.push({ path: u.pathname, body: body, headers: req.headers });
            const reply = (status, o) => { res.writeHead(status, { "Content-Type": "application/json" }); res.end(JSON.stringify(o)); };
            if (u.pathname === "/v2/ping") {
                const o = { ok: true, app: "agent-vscreen" };
                const n = u.searchParams.get("n");
                if (real && n) o.you = sha(KEY + "\n" + n + "\nping\n" + KEY);
                return reply(200, o);
            }
            if (u.pathname === "/v2/pair/exchange") return real && JSON.parse(body).code === CODE ? reply(200, { ok: true, token: TOKEN }) : reply(401, { code: "CODE_INVALID_OR_EXPIRED" });
            if (me.refuse) return reply(me.refuse.status, { ok: false, code: me.refuse.code });
            const h = req.headers;
            const want = sha([KEY, h["x-vscreen-time"], h["x-vscreen-nonce"], req.method, req.url, sha(body), KEY].join("\n"));
            return real && h["x-vscreen-key"] === "abc123" && h["x-vscreen-sign"] === want ? reply(200, { ok: true, text: "ready" }) : reply(401, { code: "BAD_SIGNATURE" });
        });
    });
    await new Promise((ok, no) => { srv.once("error", no); srv.listen(port, "127.0.0.1", ok); });
    return Object.assign(me, { port: srv.address().port, url: "http://127.0.0.1:" + srv.address().port, close: () => new Promise(r => { srv.closeAllConnections(); srv.close(r); }) });
}

/** Two apps on neighbouring ports, the first one on the lower port. */
async function neighbours(t, firstReal, secondReal) {
    for (let i = 0; i < 50; i += 1) {
        const a = await app(0, firstReal);
        const b = await app(a.port + 1, secondReal).catch(() => null);
        if (b) { t.after(() => Promise.all([a.close(), b.close()])); return [a, b]; }
        await a.close();
    }
    throw new Error("no two neighbouring free ports");
}

/** Operit's side: environment variables and its HTTP tool. */
function load(env) {
    global.getLang = () => "en";
    global.getEnv = k => env[k];
    global.Tools = {
        SoftwareSettings: { writeEnvironmentVariable: async (k, v) => { env[k] = v; } },
        Net: { http: o => new Promise((ok, no) => {
            const r = http.request(o.url, { method: o.method, headers: o.headers }, res => {
                let c = "";
                res.on("data", d => { c += d; });
                res.on("end", () => ok({ statusCode: res.statusCode, content: c }));
            });
            r.on("error", no);
            r.end(o.body);
        }) }
    };
    delete require.cache[PKG];
    return require(PKG);
}
const leaked = (a, secret) => a.seen.some(r => JSON.stringify(r).includes(secret));

test("the code goes to the given address, not to an app before or after it", async t => {
    for (const realFirst of [true, false]) {
        const [a, b] = await neighbours(t, realFirst, !realFirst);
        const real = realFirst ? a : b, other = realFirst ? b : a;
        const env = {};
        const out = await load(env).vscreen_configure({ code: CODE, base_url: real.url });
        assert.match(out, /Saved and connected/);
        assert.strictEqual(env.VSCREEN_TOKEN, TOKEN);
        assert.strictEqual(env.VSCREEN_URL, real.url);
        assert.ok(!leaked(other, CODE));
    }
});

test("nothing answers at the given address: a neighbour that says it is Agent-VScreen gets nothing", async t => {
    const [a, b] = await neighbours(t, false, false);
    await a.close();
    const env = {};
    const out = await load(env).vscreen_configure({ code: CODE, base_url: a.url });
    assert.match(out, /Check the address/);
    assert.deepStrictEqual(b.seen, []);
    assert.deepStrictEqual(env, {});
});

test("a code without an address is not sent anywhere", async () => {
    const pkg = load({});
    let calls = 0;
    global.Tools.Net.http = async () => { calls += 1; throw new Error("not expected"); };
    for (const p of [{ code: CODE }, { token: CODE }]) assert.match(await pkg.vscreen_configure(p), /The code was not sent/);
    assert.strictEqual(calls, 0);
});

test("an address the user has set in Operit counts as given", async t => {
    const [a] = await neighbours(t, true, false);
    const env = { VSCREEN_URL: a.url };
    assert.match(await load(env).vscreen_configure({ code: CODE }), /Saved and connected/);
});

test("the token is never sent, and the service is found on either side of the saved port", async t => {
    for (const realFirst of [true, false]) {
        const [a, b] = await neighbours(t, realFirst, !realFirst);
        const other = realFirst ? b : a;
        const out = await load({ VSCREEN_URL: other.url, VSCREEN_TOKEN: TOKEN }).vscreen({ command: "status" });
        assert.strictEqual(out, "ready");
        for (const x of [a, b]) assert.ok(!leaked(x, "s".repeat(24)));
        assert.ok(other.seen.every(r => r.path === "/v2/ping"));
    }
});

test("the port changes after setup: the service is found again, whatever is on the old port now", async t => {
    for (const oldPortTaken of [false, true]) {
        const [a, b] = await neighbours(t, true, false);
        const env = {};
        const pkg = load(env);
        await pkg.vscreen_configure({ code: CODE, base_url: a.url });
        assert.strictEqual(await pkg.vscreen({ command: "status" }), "ready");
        await Promise.all([a.close(), b.close()]);
        const moved = await app(b.port, true);
        const other = oldPortTaken ? await app(a.port, false) : null;
        t.after(() => Promise.all([moved.close(), other && other.close()]));
        assert.strictEqual(await pkg.vscreen({ command: "status" }), "ready");
        assert.strictEqual(await load(env).vscreen({ command: "status" }), "ready");
    }
});

test("a refusal by the service itself is passed on and not sent twice", async t => {
    const [a] = await neighbours(t, true, false);
    const pkg = load({ VSCREEN_URL: a.url, VSCREEN_TOKEN: TOKEN });
    assert.strictEqual(await pkg.vscreen({ command: "status" }), "ready");
    a.refuse = { status: 403, code: "PEER_DENIED" };
    a.seen.length = 0;
    assert.match(await pkg.vscreen({ command: "status" }), /PEER_DENIED/);
    assert.strictEqual(a.seen.filter(r => r.path === "/v2/run").length, 1);
});
