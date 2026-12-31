# Lekce 5: Přihlášení a oprávnění

Dočasné heslo z lekce 1 nahradil Keycloak a tokeny. Služby teď vědí, kdo se ptá, a každý vidí jen svoje data.

## Jaký problém řešíme

Jsou to dvě různé otázky a zaměňují se:

- **Autentizace:** kdo jsi? Řeší ji Keycloak.
- **Autorizace:** smíš vidět právě tohle? Tu musí řešit naše služby, protože jen ony vědí, komu data patří.

Platný token na druhou otázku neodpovídá. Petr je přihlášený správně, ale Janinu spotřebu vidět nesmí.

## Jak to teče

```
1. Jana zadá heslo ──► Keycloak
2. Keycloak ──► aplikace: podepsaný token (JWT), platí 5 minut
3. aplikace ──► gateway ──► služby: Authorization: Bearer <token>
4. každá služba ověří podpis veřejným klíčem Keycloaku
5. každá služba ověří, že data patří uživateli z tokenu
```

Naše služby heslo nikdy nevidí. Keycloaku se při požadavku neptají, stačí jim jeho veřejný klíč, který si stáhnou a zapamatují.

## Co kde je

| Soubor | K čemu je |
|---|---|
| `*/SecurityConfig.kt` | ověření tokenu a pomocné `userId` |
| `customer-service`, `V3__add_customer_user_id.sql` | vazba zákazníka na uživatele |
| `infra/keycloak-realm.json` | aplikace a uživatelé `jana` a `petr` (heslo stejné jako jméno) |
| `infra/compose.yaml` | odkud služby berou klíče a co kontrolují |
| `TestJwtConfiguration.kt` | v testech je tokenem přímo jméno uživatele |

## Krok 1: ověření tokenu

`SecurityConfig.kt` je ve všech třech službách stejný:

```kotlin
@Bean
fun securityFilterChain(http: HttpSecurity): SecurityFilterChain {
	http {
		authorizeHttpRequests {
			authorize("/actuator/health/**", permitAll)
			authorize(anyRequest, authenticated)
		}
		oauth2ResourceServer { jwt { } }
		csrf { disable() }
		sessionManagement { sessionCreationPolicy = SessionCreationPolicy.STATELESS }
	}
	return http.build()
}
```

- **`oauth2ResourceServer { jwt { } }`** zapne celé ověření: přečte hlavičku, zkontroluje podpis a platnost a při chybě vrátí 401.
- **`anyRequest, authenticated`** je pravidlo pro vše ostatní. Nový endpoint je tak zavřený, dokud ho někdo výslovně neotevře.
- **`/actuator/health`** je otevřený, protože se na něj ptá Kubernetes bez tokenu.
- **CSRF je vypnuté**, protože token se posílá v hlavičce. Prohlížeč ho na rozdíl od cookie nepřidá sám, takže cizí stránka za uživatele nic neodešle.
- **`STATELESS`**: služba si nedrží přihlášení v paměti. Další požadavek může jít na jinou instanci.

## Krok 2: odkud se berou klíče

`infra/compose.yaml`

```yaml
# iss v tokenu je adresa pro prohlížeč, klíče si služba stahuje vnitřní sítí.
SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI: http://localhost:${KEYCLOAK_PORT:-8180}/realms/selfcare
SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWK_SET_URI: http://keycloak:8080/realms/selfcare/protocol/openid-connect/certs
SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_AUDIENCES: selfcare-api
```

Všimni si dvou různých adres Keycloaku:

- **`ISSUER_URI`** se porovná s údajem `iss` v tokenu. Je v něm `localhost:8180`, protože přes tuhle adresu se přihlašoval uživatel.
- **`JWK_SET_URI`** je adresa, odkud si služba stáhne klíče. Služba běží v Dockeru, kde `localhost` znamená ji samotnou, a proto musí použít `keycloak:8080`.

Když se tyhle dvě adresy popletou, všechny požadavky vrací 401. Při nastavování v Dockeru je to první věc ke kontrole.

**`AUDIENCES`** hlídá, že token byl vydaný pro naše API. Bez toho by prošel i token, který stejný Keycloak vydal úplně jiné aplikaci.

## Krok 3: vazba na zákazníka

`V3__add_customer_user_id.sql`

```sql
-- Služba ještě nikde neběží s daty, proto smí být sloupec rovnou povinný.
-- S daty by to byly tři kroky: přidat nepovinný, doplnit hodnoty, zpovinnit.
alter table customer add column user_id varchar(255) not null;

create unique index customer_user_id_uq on customer (user_id);
```

**User** je účet v Keycloaku, **Customer** je zákazník operátora. `user_id` je spojuje a pochází z údaje `sub` v tokenu. E-mail by se k tomu nehodil, protože se může změnit.

Ostatní služby se vazbu dozví z události `CustomerRegistered`.

## Krok 4: kontrola vlastníka

`CustomerController.kt`

```kotlin
@QueryMapping
fun me(@AuthenticationPrincipal user: Jwt): Customer? = service.findByUser(user.userId)

/** Volá gateway, když potřebuje doplnit pole zákazníka známého jen podle ID. */
@EntityMapping
fun customer(@Argument id: UUID): Customer? = service.find(id)?.takeIf { it.userId == currentUserId() }
```

- **`me` místo `customer(id)`**: uživatel žádné ID nezadává, takže nemůže zadat cizí.
- **`_entities` ale ID přijímá**, a proto se tam vlastník kontroluje výslovně. Na gateway `_entities` není vidět, kdo se ale dostane přímo ke službě, může poslat cokoli.
- **`currentUserId()`** je náhrada, protože `@EntityMapping` neumí `@AuthenticationPrincipal`.

Ostatní služby mají vlastníka přímo v dotazu, například `findByIdInAndOwnerUserId`. Na podmínku v SQL se zapomíná hůř než na `if` za ním.

Cizí objekt vrací **stejnou odpověď jako neexistující**. Jiná chyba by prozradila, že objekt existuje. Chybějící kontrola vlastníka se jmenuje **IDOR** a patří k nejčastějším dírám v API.

## Krok 5: testy bez Keycloaku

`TestJwtConfiguration.kt`

```kotlin
/** V testech je tokenem přímo jméno uživatele: `Authorization: Bearer jana`. */
@TestConfiguration(proxyBeanMethods = false)
class TestJwtConfiguration {

	@Bean
	fun jwtDecoder() = JwtDecoder { token -> Jwt.withTokenValue(token).header("alg", "none").subject(token).build() }
}
```

Nahrazený je jen dekodér, tedy krok „z textu udělej ověřený token“. Pravidla přístupu i kontroly vlastníka běží doopravdy. Cena: nastavení podpisu, `iss` a `aud` testy neprověří.

Třída je v `src/test`, takže se do nasazené aplikace nedostane.

## Vyzkoušej

Příkazy spouštěj ve složce `o2/` při běžícím systému.

**1. Podívej se do tokenu.** Prostřední část je jen zakódovaná, ne zašifrovaná:

```bash
./dev.sh token jana | cut -d. -f2 | python3 -c 'import base64,json,sys; print(json.dumps(json.loads(base64.urlsafe_b64decode(sys.stdin.read().strip() + "==")), indent=2))'
```

Najdi `sub`, `iss`, `aud` a `exp`. Přečte je každý, kdo token získá, takže do něj nepatří nic tajného.

**2. Zkus to bez tokenu** přímo na službě. Vrátí 401:

```bash
curl -s -o /dev/null -w '%{http_code}\n' -H 'Content-Type: application/json' -d '{"query":"{ me { id } }"}' localhost:8084/graphql
```

**3. Totéž přes gateway:**

```bash
curl -s -w '\nHTTP %{http_code}\n' -H 'Content-Type: application/json' -d '{"query":"{ me { id } }"}' localhost:4000
```

HTTP kód je **200** a údaj o 401 najdeš až uvnitř v `errors`. U GraphQL se proto klient ani monitoring nesmí spoléhat jen na HTTP kód.

**4. Zkus být Petr.** Získej token přes `./dev.sh token petr` a pošli `{ me { id } }`. Dokud se Petr nezaregistruje, dostane `null`, Janu neuvidí.

## Testy

| Test | Co ověřuje |
|---|---|
| `CustomerApiTests`: cizí zákazník | `_entities` s cizím ID vrátí `null` |
| `CustomerApiTests`: jeden zákazník | uživatel se nezaregistruje dvakrát |
| `OrderFlowTests`: cizí služba | nejde vidět ani změnit |
| `UsageFlowTests`: cizí spotřeba | nejde vidět |

## Rozhodnutí a jejich cena

- **Token ověřuje každá služba**, ne jen gateway. Kdo se dostane do vnitřní sítě, pořád bez tokenu nic nepřečte.
- **Token platí 5 minut a nejde zrušit.** Služby se Keycloaku neptají, takže o odhlášení nevědí. Krátká platnost je kompromis mezi rychlostí a bezpečností.
- **`./dev.sh token` posílá heslo přímo.** Je to pomůcka pro příkazovou řádku. Skutečná aplikace přesměruje uživatele na stránku Keycloaku, viz [bezpečnost](../technicky/bezpecnost.md).

## Kontrolní otázky

- Co by se stalo bez kontroly `aud`?
- Proč cizí objekt nevrací chybu „nemáš oprávnění“?
- Keycloak na minutu vypadne. Kdo to pozná a kdo ne?
- Proč nestačí ověřit token v gateway?

Víc: [Přihlášení a oprávnění](../technicky/bezpecnost.md)
