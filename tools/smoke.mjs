// Spouštěj přes ./dev.sh smoke, ten zná porty této kopie.
// Projde běžící systém přes gateway jako skutečný zákazník: přihlášení, registrace, objednávka, přehled.
import { randomUUID } from "node:crypto";

const GATEWAY = `http://localhost:${process.env.GATEWAY_PORT ?? 4000}/`;
const TOKEN_URL = `http://localhost:${process.env.KEYCLOAK_PORT ?? 8180}/realms/selfcare/protocol/openid-connect/token`;
const TIMEOUT_MS = 60_000;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

async function login(user) {
  const body = new URLSearchParams({ grant_type: "password", client_id: "selfcare-app", username: user, password: user });
  const response = await fetch(TOKEN_URL, { method: "POST", body });
  if (!response.ok) throw new Error(`Keycloak vrátil ${response.status}`);
  return (await response.json()).access_token;
}

async function graphql(token, query, variables) {
  const headers = { "Content-Type": "application/json", ...(token && { Authorization: `Bearer ${token}` }) };
  return (await fetch(GATEWAY, { method: "POST", headers, body: JSON.stringify({ query, variables }) })).json();
}

/** Opakuje pokus, dokud nevrátí hodnotu. Při neúspěchu ukáže poslední odpověď. */
async function eventually(attempt) {
  const deadline = Date.now() + TIMEOUT_MS;
  let last;
  while (Date.now() < deadline) {
    try {
      last = await attempt();
      if (last.done) return last.done;
    } catch (e) {
      last = { error: e.message };
    }
    await sleep(500);
  }
  throw new Error(`nestalo se do ${TIMEOUT_MS / 1000} s, poslední odpověď: ${JSON.stringify(last)}`);
}

async function step(name, action) {
  try {
    const result = await action();
    console.log(`ok     ${name}`);
    return result;
  } catch (e) {
    console.error(`CHYBA  ${name}: ${e.message}\nJak hledat příčinu: docs/agents/debugging.md`);
    process.exit(1);
  }
}

const jana = await step("přihlášení", () => eventually(async () => ({ done: await login("jana") })));

await step("registrace", () =>
  eventually(async () => {
    const existing = await graphql(jana, "{ me { id } }");
    if (existing.data?.me) return { done: true };
    const response = await graphql(jana, 'mutation { registerCustomer(input: {firstName: "Jana", lastName: "Nová", email: "jana@example.com"}) { id } }');
    return { done: response.data?.registerCustomer?.id, response };
  }));

const requestId = randomUUID();
const order = await step("objednávka", () =>
  eventually(async () => {
    const response = await graphql(jana, 'mutation($r: ID!) { orderSubscription(input: {requestId: $r, tariffCode: "START"}) { id subscriptionId } }', { r: requestId });
    return { done: response.data?.orderSubscription, response };
  }));

await step("aktivace v síti", () =>
  eventually(async () => {
    const response = await graphql(jana, "query($id: ID!) { order(id: $id) { status } }", { id: order.id });
    return { done: response.data?.order?.status === "COMPLETED", response };
  }));

await step("přehled ze tří služeb", () =>
  eventually(async () => {
    const response = await graphql(jana, "{ me { firstName subscriptions { id tariff { code } usage { remainingMb } } } }");
    const subscription = response.data?.me?.subscriptions?.find((s) => s.id === order.subscriptionId);
    return { done: subscription?.tariff.code === "START" && subscription.usage !== null, response };
  }));

await step("cizí objednávka není vidět", async () => {
  const response = await graphql(await login("petr"), "query($id: ID!) { order(id: $id) { id } }", { id: order.id });
  if (response.errors || response.data.order !== null) throw new Error(JSON.stringify(response));
});

await step("bez přihlášení nejsou data", async () => {
  const response = await graphql(null, "{ me { id } }");
  if (response.data?.me || !response.errors) throw new Error(JSON.stringify(response));
});
