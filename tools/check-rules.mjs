// Pravidla projektu, která jdou ověřit bez spuštění služeb. Hlášky říkají i to, jak chybu opravit.
//   node tools/check-rules.mjs [--base <větev>]   výchozí je main
//   node tools/check-rules.mjs --hook             jako Stop hook Claude Code
import { execFileSync } from "node:child_process";
import { existsSync, readFileSync } from "node:fs";
import { dirname, join, relative } from "node:path";
import { fileURLToPath } from "node:url";

const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const args = process.argv.slice(2);
const hook = args.includes("--hook");
const base = args.includes("--base") ? args[args.indexOf("--base") + 1] : "main";

// Při druhém pokusu o ukončení agenta už nezdržujeme, jinak by se mohl zacyklit.
if (hook && JSON.parse(readFileSync(0, "utf8") || "{}").stop_hook_active) process.exit(0);

const git = (...a) => execFileSync("git", ["-C", root, ...a], { encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] });
const files = git("ls-files", "-z", "--cached", "--others", "--exclude-standard").split("\0").filter((f) => f && existsSync(join(root, f)));
const read = (file) => readFileSync(join(root, file), "utf8");
const problems = [];
const report = (file, message) => problems.push(`${file}: ${message}`);

/** Zavolá report pro každý řádek, který odpovídá vzoru. */
function forbid(pattern, inFile, message) {
  for (const file of files.filter(inFile)) {
    read(file).split("\n").forEach((line, i) => pattern.test(line) && report(`${file}:${i + 1}`, message));
  }
}

const mainCode = (f) => /^(customer|order|usage)-service\/src\/main\/.*\.kt$/.test(f);
const tests = (f) => /\/src\/test\/.*\.kt$/.test(f);

// Události odchází jen přes outbox. KafkaConfig odkládá vadné zprávy, ty žádnou změnu dat neoznamují.
forbid(/\bKafkaTemplate</, (f) => mainCode(f) && !/\/outbox\/|\/KafkaConfig\.kt$/.test(f),
  "přímé odeslání do Kafky. Zavolej Outbox.append ve stejné transakci jako změnu dat, viz docs/adr/0001.");

forbid(/@(Disabled|Ignore)\b/, tests, "vypnutý test. Oprav příčinu, nebo se zeptej člověka, jestli test ještě platí.");

forbid(/\bprintln\(/, mainCode, "println v produkčním kódu. Použij LoggerFactory a neloguj osobní údaje.");

forbid(/ddl-auto:\s*(?!validate\b)\S/, (f) => f.endsWith(".yaml"), "schéma mění jen Flyway. Vrať ddl-auto: validate a přidej migraci.");

forbid(/com\.h2database/, (f) => f.endsWith(".kts"), "H2 se chová jinak než PostgreSQL. Použij TestcontainersConfiguration.");

// Manifesty v k8s mají zástupnou značku schválně.
forbid(/(image:|FROM)\s+\S+:latest\b/, (f) => /^(infra|\.github)\//.test(f), "image bez pevné verze. Uveď konkrétní značku.");

forbid(/uses:\s+\S+@(?![0-9a-f]{40}\b)/, (f) => f.startsWith(".github/"), "akce bez pevné verze. Značku může autor přesunout, uveď celý commit a značku do komentáře.");

// Stavba kódu. Kdo koho smí používat: balíček vpravo nesmí znát balíček vlevo, jinak vznikne kruh.
const packages = {
  "customer-service": { customer: ["outbox"], outbox: [] },
  "order-service": {
    order: ["subscription", "customer", "messaging", "outbox"],
    customer: ["messaging"],
    subscription: [],
    messaging: [],
    outbox: [],
  },
};
for (const file of files.filter(mainCode)) {
  const [service, , , , , , , ...path] = file.split("/"); // <služba>/src/main/kotlin/cz/example/<kořen>/…
  const own = path.length > 1 ? path[0] : null;
  const allowed = packages[service];
  if (own && !allowed?.[own]) {
    report(file, `nový balíček ${own}. Zapiš ho do packages v tools/check-rules.mjs i s tím, co smí používat, a změnu zdůvodni v úkolu.`);
    continue;
  }
  if (!own) continue;
  read(file).split("\n").forEach((line, i) => {
    const used = line.match(/^import cz\.example\.\w+\.(\w+)\./)?.[1];
    if (used && used !== own && !allowed[own].includes(used)) {
      report(`${file}:${i + 1}`, `balíček ${own} nesmí používat ${used}. Přesuň kód tam, kam patří, nebo předej hodnotu parametrem.`);
    }
  });
}

const controller = (f) => mainCode(f) && f.endsWith("Controller.kt");
forbid(/^import .*\.(JdbcClient|JdbcTemplate|TransactionTemplate|Transactional|KafkaListener|Outbox)$/, controller,
  "controller jen převádí GraphQL na volání. Databázi, transakce a události přesuň do služby nebo úložiště.");

forbid(/^import .*\.(RestClient|RestTemplate|WebClient|HttpClient|HttpServiceProxyFactory)$/, mainCode,
  "přímé volání po síti. Data z jiné služby dostaneš událostí, viz known_customer v order-service.");

const MAX_LINES = 200;
for (const file of files.filter(mainCode)) {
  const lines = read(file).split("\n").length;
  if (lines > MAX_LINES) report(file, `${lines} řádků, nejvýš ${MAX_LINES}. Rozděl soubor podle odpovědnosti, ne na náhodné kusy.`);
}

const outbox = (service, pkg) => ["Outbox.kt", "OutboxRelay.kt", "OutboxMetrics.kt"].map((name) => ({ name, file: `${service}/src/main/kotlin/cz/example/${pkg}/outbox/${name}` }));
const copies = outbox("order-service", "order");
outbox("customer-service", "customer_service").forEach(({ file }, i) => {
  const copy = copies[i].file;
  const code = (f) => (existsSync(join(root, f)) ? read(f).replace(/^package .*\n/, "") : null);
  if (code(file) !== code(copy)) report(copy, `liší se od ${file}. Outbox je záměrná kopie, uprav obě stejně.`);
});

const migrations = "*/src/main/resources/db/migration/*";
try {
  const start = git("merge-base", base, "HEAD").trim();
  for (const file of git("diff", "--name-only", "--no-renames", "--diff-filter=MD", start, "--", migrations).split("\n").filter(Boolean)) {
    report(file, `hotová migrace se změnila. Vrať ji (git restore --source=${base} -- ${file}) a přidej novou s vyšším číslem.`);
  }
} catch (e) {
  report("git", `nejde porovnat s ${base}: ${String(e.stderr || e.message).trim()}. Zadej existující větev přes --base.`);
}

for (const file of files.filter((f) => f.endsWith(".md"))) {
  const text = read(file).replace(/```[\s\S]*?```/g, "").replace(/`[^`\n]*`/g, "");
  for (const [, target] of text.matchAll(/\]\(([^)\s#]+)[^)]*\)/g)) {
    if (/^[a-z]+:/i.test(target)) continue;
    const path = join(root, dirname(file), decodeURIComponent(target));
    if (!existsSync(path)) report(file, `odkaz vede na neexistující ${relative(root, path)}. Oprav cestu, nebo odkaz odstraň.`);
  }
}

if (problems.length) {
  console.error(["Porušená pravidla projektu:", ...problems.map((p) => `  - ${p}`)].join("\n"));
  process.exit(hook ? 2 : 1); // 2 = Claude Code vrátí hlášku agentovi
}
if (!hook) console.log("Pravidla projektu jsou v pořádku");
