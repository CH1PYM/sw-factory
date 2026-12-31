# Lekce 8: CI a nasazení

Každá změna se má sama otestovat, zabalit a být připravená k nasazení. A změna, která by rozbila klienty, se nemá dostat do hlavní větve.

> **Stav:** workflow ani manifesty zatím nikde neběžely. Repozitář není na GitHubu a nemáme cluster. Ověřená je jejich syntaxe a každý krok, který jde spustit lokálně.

## Co kde je

| Soubor | K čemu je |
|---|---|
| `.github/workflows/ci.yaml` | testy, image, kontrola schémat a manifestů |
| `infra/Dockerfile` | společný image pro všechny služby |
| `k8s/` | nasazení služeb do Kubernetes |
| `gateway/compose-supergraph.mjs` | kontrola schémat z lekce 4 |

## Krok 1: co běží při pull requestu

```
pull request ─┬─ service    4× souběžně: testy → image
              ├─ rules      pravidla projektu (outbox, migrace, vypnuté testy…)
              ├─ schema     schémata jdou složit a nerozbijí klienty
              └─ manifests  soubory pro Kubernetes jsou platné

main ─────────── totéž a po úspěchu všeho publish vydá image
```

`.github/workflows/ci.yaml`, testy a image:

```yaml
strategy:
  fail-fast: false
  matrix:
    service: [customer-service, order-service, usage-service, network-simulator]
env:
  IMAGE: ${{ matrix.service }}:${{ github.sha }}
steps:
  - uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1 # v7
  - uses: actions/setup-java@d1374f8ac74474200d16ef8ecee22c7ae7a51880 # v6
    with: { distribution: temurin, java-version: 25 }
  - uses: gradle/actions/setup-gradle@e8fca55a592a1b6a1217db26eec54c8faaf5aceb # v6
  # Testcontainers si PostgreSQL a Kafku spustí samy, runner má Docker.
  - run: ./gradlew build
    working-directory: ${{ matrix.service }}
  - name: Image
    run: docker build -f infra/Dockerfile -t "$IMAGE" ${{ matrix.service }}/build/libs
```

- **`matrix`** spustí stejný postup pro každou službu zvlášť a souběžně.
- **`fail-fast: false`**: chyba v jedné službě nezastaví ostatní, takže uvidíš všechny problémy najednou.
- **Testy potřebují jen Docker.** PostgreSQL a Kafku si spustí Testcontainers, stejně jako u tebe.
- **Značka image je commit** (`github.sha`), ne `latest`. Vždy je jasné, co běží, a jde se vrátit ke konkrétní verzi.
- **Akce jsou připnuté na commit.** Značku `v7` může její autor kdykoli přesunout na jiný kód, commit ne.

Publikování má vlastní úlohu:

```yaml
# Právo publikovat má jen tahle úloha a běží až po sloučení, nikdy na kódu z pull requestu.
publish:
  if: github.ref == 'refs/heads/main'
  needs: [service, rules, schema, manifests]
  runs-on: ubuntu-latest
  timeout-minutes: 10
  permissions:
    contents: read
    packages: write
```

Právo zapisovat image dostane jen tahle úloha. Testy spouští kód z pull requestu, a kdyby ho měly taky, mohl by cizí kód vydat vlastní image. U změn od agentů to platí dvojnásob.

## Krok 2: ochrana klientů

```yaml
- name: Schémata jdou složit a supergraph je aktuální
  run: npm run check
  working-directory: gateway
- name: Změna nerozbije stávající klienty
  if: github.event_name == 'pull_request'
  working-directory: gateway
  run: |
    git show "origin/${{ github.base_ref }}:gateway/supergraph.graphql" > "$RUNNER_TEMP/base.graphql"
    node compose-supergraph.mjs --breaking "$RUNNER_TEMP/base.graphql"
```

První krok hlídá, že někdo změnil schéma a zapomněl znovu složit supergraph. Druhý porovná nové schéma s hlavní větví a odebrané pole nebo změněný typ odmítne.

Mobilní aplikaci nejde aktualizovat všem naráz, takže staré verze musí fungovat dál. Pole se proto nejdřív označí `@deprecated`, počká se, až ho nikdo nepoužívá, a teprve pak se smaže. Pro takové záměrné smazání ale naše kontrola zatím výjimku nemá.

## Krok 3: image

`infra/Dockerfile`

```dockerfile
# Společný pro všechny služby. Kontext je <služba>/build/libs s jedním spustitelným jarem.
FROM eclipse-temurin:25-jre-noble AS layers
WORKDIR /build
COPY *.jar app.jar
RUN java -Djarmode=tools -jar app.jar extract --layers --destination out

FROM eclipse-temurin:25-jre-noble
WORKDIR /app
# Knihovny se mění málo, proto mají vlastní vrstvu a při nasazení se znovu nepřenáší.
COPY --from=layers /build/out/dependencies/ ./
COPY --from=layers /build/out/spring-boot-loader/ ./
COPY --from=layers /build/out/snapshot-dependencies/ ./
COPY --from=layers /build/out/application/ ./
USER 10001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-jar", "app.jar"]
```

- **Dvě části:** první jar rozbalí, druhá převezme jen výsledek.
- **Vrstvy:** knihovny mají asi 103 MB, náš kód 78 kB. Když se změní jen kód, přenáší se jen ta malá vrstva.
- **`USER 10001`**: aplikace neběží jako root.
- **`MaxRAMPercentage=70`**: Java použije na haldu 70 % paměti kontejneru. Zbytek potřebují vlákna a další části JVM.

## Krok 4: Kubernetes

`k8s/order-service.yaml`, nejdůležitější část:

```yaml
resources:
  requests: { cpu: 500m, memory: 768Mi }
  limits: { memory: 768Mi } # limit na CPU chybí schválně, zpomaloval by start a GC
startupProbe:
  httpGet: { path: /actuator/health/liveness, port: 8082 }
  periodSeconds: 3
  failureThreshold: 40
livenessProbe: # selže → restart, proto nesmí záviset na databázi
  httpGet: { path: /actuator/health/liveness, port: 8082 }
readinessProbe: # selže → jen nedostává provoz
  httpGet: { path: /actuator/health/readiness, port: 8082 }
  periodSeconds: 5
```

Tři sondy se snadno zamění a každá dělá něco jiného:

| Sonda | Když selže |
|---|---|
| `startupProbe` | aplikace ještě startuje, ostatní sondy čekají |
| `livenessProbe` | kontejner se **restartuje** |
| `readinessProbe` | instance jen přestane dostávat provoz |

Liveness nesmí záviset na databázi. Její výpadek by jinak restartoval všechny služby naráz a problém jen zhoršil.

Dál v souborech najdeš:

- **`maxUnavailable: 0`**: nejdřív naběhne nová instance, pak se vypne stará.
- **`terminationGracePeriodSeconds: 45`** a `server.shutdown: graceful`: služba před koncem dokončí rozdělané požadavky.
- **HPA** přidává instance podle procesoru. U `usage-service` nejvýš 4, protože 4 × 3 vlákna je právě 12 partitions.
- **Hesla v repozitáři nejsou**, jen odkaz na Secret.

Chybí gateway, databáze a Kafka. Ty ve firmě obvykle dodává platforma.

## Vyzkoušej

Všechno z CI, co jde spustit bez GitHubu.

**1. Všechny kontroly jedním příkazem** (ve složce `o2/`):

```bash
./dev.sh check
```

Další body jsou jeho části zvlášť.

**2. Kontrola schémat:**

```bash
npm --prefix gateway run check
```

**3. Kontrola manifestů:**

```bash
docker run --rm -v "$PWD/k8s:/k8s:ro" ghcr.io/yannh/kubeconform:v0.7.0 -strict -summary /k8s
```

Má vypsat 13 platných objektů a žádnou chybu. Kontroluje jen tvar, ne jestli by nasazení fungovalo.

**4. Vrstvy image** a jejich velikost, po `./dev.sh up`:

```bash
docker history selfcare-order-service
```

**5. Sondy** při běžícím systému:

```bash
curl localhost:8082/actuator/health/readiness
```

## Co by následovalo ve firmě

1. Repozitář na GitHubu a první skutečný běh CI.
2. Pravidlo, že do `main` se dostane jen zelený pull request.
3. Automatické nasazení do testovacího prostředí a potom do produkce, například přes Argo CD.
4. Kontrola zranitelností v knihovnách a image.

První dva body se budou hodit ve fázi 2: agent potřebuje kontroly, které nemůže obejít.

## Kontrolní otázky

- Proč je značka `latest` v produkci problém?
- Co se stane, když bude liveness kontrolovat databázi a ta na minutu vypadne?
- Proč se nové pole nasazuje nejdřív ve službě a až pak v supergraphu?
- Proč nemá `usage-service` víc než 4 instance?

Víc: [Provoz](../technicky/provoz.md)
