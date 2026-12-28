// Složí schémata služeb do jednoho supergraph.graphql, podle kterého router plánuje dotazy.
//   node compose-supergraph.mjs                      složí a zapíše
//   node compose-supergraph.mjs --check              ověří, že zapsaný soubor odpovídá schématům
//   node compose-supergraph.mjs --breaking <soubor>  ověří, že změna nerozbije klienty staré verze
import { readFileSync, writeFileSync } from "node:fs";
import { composeServices } from "@apollo/composition";
import federation from "@apollo/federation-internals";
import { findBreakingChanges, parse } from "graphql";

const services = [
  { name: "customer", url: "http://customer-service:8084/graphql", path: "customer-service" },
  { name: "order", url: "http://order-service:8082/graphql", path: "order-service" },
  { name: "usage", url: "http://usage-service:8083/graphql", path: "usage-service" },
];
const output = new URL("supergraph.graphql", import.meta.url);

const { supergraphSdl, errors } = composeServices(
  services.map(({ name, url, path }) => ({
    name,
    url,
    typeDefs: parse(readFileSync(new URL(`../${path}/src/main/resources/graphql/schema.graphqls`, import.meta.url), "utf8")),
  })),
);
if (errors) fail("Schémata nejdou složit:", errors.map((e) => e.message));

const [mode, baseFile] = process.argv.slice(2);
if (mode === "--check") {
  if (readFileSync(output, "utf8") !== supergraphSdl) fail("supergraph.graphql je zastaralý, spusť npm run compose", []);
  console.log("supergraph.graphql je aktuální");
} else if (mode === "--breaking") {
  const breaking = findBreakingChanges(apiSchema(readFileSync(baseFile, "utf8")), apiSchema(supergraphSdl));
  if (breaking.length) fail("Změna rozbije klienty:", breaking.map((c) => c.description));
  console.log("Žádná rozbíjející změna");
} else {
  writeFileSync(output, supergraphSdl);
  console.log("supergraph.graphql zapsán");
}

/** Schéma tak, jak ho vidí klient, bez federation direktiv. */
function apiSchema(sdl) {
  return federation.Supergraph.build(sdl).apiSchema().toGraphQLJSSchema();
}

function fail(title, lines) {
  console.error([title, ...lines.map((l) => `  - ${l}`)].join("\n"));
  process.exit(1);
}
