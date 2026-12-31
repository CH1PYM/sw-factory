// Hlavní obrazovka aplikace přes gateway: profil, služby, tarif a spotřeba jedním dotazem.
//   k6 run -e RATE=120 load/prehled.js
import http from "k6/http";
import { check, sleep } from "k6";

const GATEWAY = `http://localhost:${__ENV.GATEWAY_PORT || 4000}/`;
const TOKEN_URL = `http://localhost:${__ENV.KEYCLOAK_PORT || 8180}/realms/selfcare/protocol/openid-connect/token`;
const OVERVIEW = "{ me { firstName subscriptions { phoneNumber tariff { name } usage { remainingMb } } } }";

export const options = {
  scenarios: {
    prehled: {
      // Posílá stálý počet dotazů za sekundu bez ohledu na rychlost odpovědí, jako skuteční uživatelé.
      executor: "constant-arrival-rate",
      rate: Number(__ENV.RATE || 120),
      timeUnit: "1s",
      duration: __ENV.DURATION || "30s",
      preAllocatedVUs: 50,
      maxVUs: 500,
    },
  },
  thresholds: {
    http_req_duration: ["p(95)<200"],
    checks: ["rate>0.999"],
    dropped_iterations: ["count==0"],
  },
};

function graphql(token, query) {
  return http.post(GATEWAY, JSON.stringify({ query }), {
    headers: { "Content-Type": "application/json", Authorization: `Bearer ${token}` },
  });
}

export function setup() {
  const login = { grant_type: "password", client_id: "selfcare-app", username: "jana", password: "jana" };
  const token = http.post(TOKEN_URL, login).json("access_token");

  graphql(token, 'mutation { registerCustomer(input: {firstName: "Jana", lastName: "Nová", email: "jana@example.com"}) { id } }');
  for (let attempt = 0; attempt < 20; attempt++) {
    const subscriptions = graphql(token, OVERVIEW).json("data.me.subscriptions");
    if (subscriptions && subscriptions.length > 0 && subscriptions[0].usage) return { token };
    graphql(token, 'mutation { orderSubscription(input: {requestId: "00000000-0000-4000-8000-000000000001", tariffCode: "PLUS"}) { id } }');
    sleep(1);
  }
  throw new Error("Zákazníka se službou se nepodařilo připravit");
}

export default function ({ token }) {
  const response = graphql(token, OVERVIEW);
  check(response, {
    "odpověď je úplná": (r) => {
      const body = r.json();
      return !body.errors && body.data.me.subscriptions[0].usage !== null;
    },
  });
}
