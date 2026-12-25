// Run: node test.mjs   (mocks Workers AI, no deploy needed)
import worker from "./worker.js";

let pass = 0, fail = 0;
const ok = (name, cond, extra = "") => {
  if (cond) { pass++; console.log("PASS", name); }
  else { fail++; console.log("FAIL", name, extra); }
};

const env = (aiFn, token = "secret") => ({ APP_TOKEN: token, AI: { run: aiFn } });
let currentEnv, captured;
const call = (path, body, token = "secret") =>
  worker.fetch(new Request("https://x" + path, {
    method: "POST",
    headers: token ? { Authorization: "Bearer " + token } : {},
    body: body === undefined ? undefined : (typeof body === "string" ? body : JSON.stringify(body)),
  }), currentEnv);

// auth / routing / body guards
currentEnv = env(async () => ({ response: "important" }));
ok("401 on bad token", (await call("/classify", { text: "hi" }, "wrong")).status === 401);
currentEnv = env(async () => ({ response: "important" }));
ok("400 on bad body", (await call("/classify", "not json")).status === 400);
currentEnv = env(async () => ({ response: "important" }));
ok("404 on unknown path", (await call("/nope", {})).status === 404);

// classify: result + few-shot wiring + model + injection guard
currentEnv = env(async (model, opts) => { captured = { model, opts }; return { response: "spam" }; });
let r = await call("/classify", {
  text: "WIN a prize, click here now",
  examples: [{ text: "Call me back about the invoice", label: "important" }],
});
ok("classify returns spam", (await r.json()).label === "spam");
ok("uses 8b model", captured.model === "@cf/meta/llama-3-8b-instruct", captured.model);
const m = captured.opts.messages;
ok("untrusted-data defense present", m[0].role === "system" && /untrusted data/.test(m[0].content));
ok("few-shot example injected", m[1].role === "user" && m[1].content.includes("invoice") && m[2].content === "important");
ok("live text is last turn", m.at(-1).role === "user" && m.at(-1).content.includes("WIN a prize"));

// fail-safe + passthrough
currentEnv = env(async () => ({ response: "" }));
ok("empty output -> important (fail-safe)", (await (await call("/classify", { text: "x" })).json()).label === "important");
currentEnv = env(async () => ({ response: "routine" }));
ok("routine passthrough", (await (await call("/classify", { text: "ok talk later" })).json()).label === "routine");
currentEnv = env(async () => ({ response: "delivery" }));
ok("delivery passthrough", (await (await call("/classify", { text: "Courier at gate" })).json()).label === "delivery");

// summary + prompt covers spam/review
currentEnv = env(async (model, opts) => { captured = { model, opts }; return { response: "2 screened, 1 important..." }; });
ok("summary returned", (await (await call("/summary", { events: [{ type: "screened" }] })).json()).summary.length > 0);
ok("summary prompt covers spam/review", /review/i.test(captured.opts.messages[0].content) && /spam/i.test(captured.opts.messages[0].content));

// truncation
currentEnv = env(async (model, opts) => { captured = { model, opts }; return { response: "routine" }; });
await call("/classify", { text: "x".repeat(5000) });
ok("input truncated to 2000", captured.opts.messages.at(-1).content.length === 2000);

console.log(`\n${pass} passed, ${fail} failed`);
process.exit(fail ? 1 : 0);
