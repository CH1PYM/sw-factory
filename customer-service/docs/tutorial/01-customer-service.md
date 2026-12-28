# Lekce 1: základ customer-service

Na konci půjde založit a načíst zákazníka přes GraphQL, data budou v PostgreSQL a chování ohlídají testy.

Kód napíše hlavně Claude. U každého kroku si nejdřív zkus odpovědět na otázku „proč“ a teprve pak čti vysvětlení.

Lekce je v projektu hotová (Spring Boot 4.2.1, Kotlin 2.4.21, JDK 25, PostgreSQL 18). Text popisuje, co se v jednotlivých krocích změnilo a proč. Ukázky zachycují stav na konci lekce 1. Dál je rozšiřuje [lekce 2](02-kafka-outbox.md) (události) a [lekce 5](05-prihlaseni.md) (místo `customer(id)` je `me` a místo hesla token). Příkazy ke spuštění odpovídají současnému stavu.

## Krok 1: oprav sestavení

Vygenerovaný projekt se nesestavil. Chtěl JDK 21, ale na počítači je z JDK jen verze 25. V `build.gradle.kts` se proto změnilo:

```kotlin
languageVersion = JavaLanguageVersion.of(25)
```

V `TestcontainersConfiguration.kt` jsou místo `latest` konkrétní verze:

```kotlin
DockerImageName.parse("apache/kafka-native:4.1.0")
DockerImageName.parse("postgres:18-alpine")
```

**Proč:** `latest` se může změnit přes noc a test pak spadne, aniž by se změnil tvůj kód.

```bash
./gradlew test
```

Potřebuješ běžící Docker. Test si sám spustí PostgreSQL a Kafku a `@ServiceConnection` předá Springu jejich adresy, proto nikde nepíšeš URL databáze.

Služeb bude víc, takže Git repozitář je o složku výš, v `o2/`. Vznikl tímto příkazem, znovu ho nespouštěj:

```text
git -C .. init -b main
```

## Krok 2: konfigurace

`src/main/resources/application.yaml`

```yaml
spring:
  application:
    name: customer-service
  threads:
    virtual:
      enabled: true
  jpa:
    open-in-view: false
    hibernate:
      ddl-auto: validate
    properties:
      hibernate.jdbc.time_zone: UTC
  datasource:
    hikari:
      maximum-pool-size: 10
      connection-timeout: 2000
server:
  shutdown: graceful
management:
  endpoint:
    health:
      probes:
        enabled: true
```

- **`ddl-auto: validate`**: Hibernate jen zkontroluje, že entity sedí na tabulky. Měnit je smí jedině Flyway.
- **`open-in-view: false`**: výchozí `true` drží databázové spojení po celý požadavek a schovává nechtěné dotazy.
- **`maximum-pool-size: 10`**: pokud požadavek drží spojení 5 ms, jedno spojení obslouží asi 200 požadavků/s a deset asi 2 000/s. Větší pool většinou jen přesune frontu do databáze.
- **`connection-timeout: 2000`**: při přetížení radši rychlá chyba než 30 sekund čekání.
- **Virtuální vlákna**: čekání na databázi neblokuje vlákno operačního systému. Počet DB spojení to ale nezvýší, úzké hrdlo zůstává tam.
- **`probes`**: Kubernetes podle nich pozná, jestli službu restartovat, nebo jí jen neposílat provoz.

## Krok 3: databáze

`src/main/resources/db/migration/V1__create_customer.sql`

```sql
create table customer (
    id         uuid         primary key,
    first_name varchar(100) not null,
    last_name  varchar(100) not null,
    email      varchar(254) not null,
    status     varchar(20)  not null,
    version    bigint       not null,
    created_at timestamptz  not null,
    constraint customer_status_check check (status in ('ACTIVE', 'SUSPENDED', 'TERMINATED'))
);

create unique index customer_email_uq on customer (lower(email));
```

- **Unikátnost hlídá databáze.** Kontrola „existuje už e-mail?“ v Kotlinu nestačí: dva souběžné požadavky projdou oba.
- **`lower(email)`**: `Jana@x.cz` a `jana@x.cz` je stejný člověk.
- **`timestamptz`**: ukládá konkrétní okamžik. Obyčejný `timestamp` neví, v jakém je pásmu.
- **Migraci po nasazení neupravuj**, vždy přidej další (`V2__...`). Flyway si pamatuje kontrolní součet.

## Krok 4: entita

`src/main/kotlin/cz/example/customer_service/customer/Customer.kt`

```kotlin
package cz.example.customer_service.customer

import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Version
import org.hibernate.annotations.UuidGenerator
import java.time.Instant
import java.util.UUID

enum class CustomerStatus { ACTIVE, SUSPENDED, TERMINATED }

@Entity
class Customer(
	var firstName: String,
	var lastName: String,
	var email: String,
	val createdAt: Instant,
) {
	@Id
	@UuidGenerator(style = UuidGenerator.Style.VERSION_7)
	var id: UUID? = null
		protected set

	@Enumerated(EnumType.STRING)
	var status: CustomerStatus = CustomerStatus.ACTIVE
		protected set

	@Version
	var version: Long? = null
		protected set
}
```

- **Obyčejná třída, ne `data class`.** Ta by počítala `equals` a `hashCode` ze všech polí, takže by se po změně jména entita „ztratila“ v `HashSet`.
- **UUID verze 7** začíná časem, nové řádky se proto přidávají na konec indexu. Náhodná verze 4 zapisuje na přeskáčku a u velkých tabulek zpomaluje zápis.
- **`@Version`** je optimistické zamykání. Když dva lidé upraví stejného zákazníka, druhý dostane chybu a nepřepíše změnu prvního.
- **`protected set`**: stav nemůže změnit kdokoli zvenku. Později přidáš metody jako `suspend()`, které ohlídají pravidla.

`src/main/kotlin/cz/example/customer_service/customer/CustomerRepository.kt`

```kotlin
package cz.example.customer_service.customer

import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface CustomerRepository : JpaRepository<Customer, UUID>
```

## Krok 5: aplikační logika

`src/main/kotlin/cz/example/customer_service/customer/CustomerService.kt`

```kotlin
package cz.example.customer_service.customer

import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

class EmailAlreadyUsedException : RuntimeException("E-mail je už registrovaný")

@Service
class CustomerService(private val customers: CustomerRepository) {

	@Transactional(readOnly = true)
	fun find(id: UUID): Customer? = customers.findByIdOrNull(id)

	@Transactional
	fun register(firstName: String, lastName: String, email: String): Customer =
		try {
			customers.saveAndFlush(Customer(firstName, lastName, email.trim(), Instant.now()))
		} catch (e: DataIntegrityViolationException) {
			if (e.mostSpecificCause.message?.contains("customer_email_uq") == true) throw EmailAlreadyUsedException()
			throw e
		}
}
```

- **Transakce patří sem**, protože tady začíná a končí jedna obchodní operace.
- **`saveAndFlush`**: samotné `save` by SQL poslalo až při commitu, tedy mimo `try`, a duplicitu bys nechytil.
- **`Customer?`**: Kotlin nutí volajícího řešit, že zákazník nemusí existovat.

## Krok 6: GraphQL

`src/main/resources/graphql/schema.graphqls`

```graphql
type Query {
    customer(id: ID!): Customer
}

type Mutation {
    registerCustomer(input: RegisterCustomerInput!): Customer!
}

type Customer {
    id: ID!
    firstName: String!
    lastName: String!
    email: String!
    status: CustomerStatus!
}

enum CustomerStatus {
    ACTIVE
    SUSPENDED
    TERMINATED
}

input RegisterCustomerInput {
    firstName: String!
    lastName: String!
    email: String!
}
```

Schéma piš jako první, je to smlouva s klientem. `customer` může být `null` (nenalezen), `registerCustomer` vrací `Customer!`, protože při neúspěchu přijde chyba.

`src/main/kotlin/cz/example/customer_service/customer/CustomerController.kt`

```kotlin
package cz.example.customer_service.customer

import graphql.GraphQLError
import graphql.GraphqlErrorBuilder
import graphql.schema.DataFetchingEnvironment
import jakarta.validation.ConstraintViolationException
import jakarta.validation.Valid
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.graphql.data.method.annotation.Argument
import org.springframework.graphql.data.method.annotation.GraphQlExceptionHandler
import org.springframework.graphql.data.method.annotation.MutationMapping
import org.springframework.graphql.data.method.annotation.QueryMapping
import org.springframework.graphql.execution.ErrorType
import org.springframework.stereotype.Controller
import java.util.UUID

data class RegisterCustomerInput(
	@field:NotBlank @field:Size(max = 100) val firstName: String,
	@field:NotBlank @field:Size(max = 100) val lastName: String,
	@field:Email @field:Size(max = 254) val email: String,
)

@Controller
class CustomerController(private val service: CustomerService) {

	@QueryMapping
	fun customer(@Argument id: UUID): Customer? = service.find(id)

	@MutationMapping
	fun registerCustomer(@Argument @Valid input: RegisterCustomerInput): Customer =
		service.register(input.firstName, input.lastName, input.email)

	@GraphQlExceptionHandler
	fun handle(e: EmailAlreadyUsedException, env: DataFetchingEnvironment): GraphQLError =
		badRequest(env, "EMAIL_ALREADY_USED", e.message)

	@GraphQlExceptionHandler
	fun handle(e: ConstraintViolationException, env: DataFetchingEnvironment): GraphQLError =
		badRequest(env, "VALIDATION_FAILED", e.message)

	private fun badRequest(env: DataFetchingEnvironment, code: String, message: String?): GraphQLError =
		GraphqlErrorBuilder.newError(env)
			.errorType(ErrorType.BAD_REQUEST)
			.message(message ?: code)
			.extensions(mapOf("code" to code))
			.build()
}
```

- **`@field:NotBlank`**: cíl `field` jasně říká, že anotace patří na pole, kde ji validátor čte.
- **Vstup je samostatná třída, ne entita.** Klient tak nemůže poslat třeba `status`.
- **`newError(env)`** doplní chybě cestu. Bez ní GraphQL přidá druhou chybu o `null` v povinném poli. Narazil jsem na to při testování této lekce.
- **`code`**: klient se rozhoduje podle kódu, text se může změnit.
- GraphQL vrací i při aplikační chybě HTTP 200. Monitoring proto nesmí sledovat jen HTTP kódy.

## Krok 7: zabezpečení

`src/main/kotlin/cz/example/customer_service/SecurityConfig.kt`

```kotlin
package cz.example.customer_service

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain

@Configuration
class SecurityConfig {

	@Bean
	fun securityFilterChain(http: HttpSecurity): SecurityFilterChain {
		http {
			authorizeHttpRequests {
				authorize("/actuator/health/**", permitAll)
				authorize(anyRequest, authenticated)
			}
			httpBasic { }
			csrf { disable() }
			sessionManagement { sessionCreationPolicy = SessionCreationPolicy.STATELESS }
		}
		return http.build()
	}
}
```

Výchozí stav je „nic bez přihlášení“, výjimkou je jen health check. Basic přihlášení je dočasné, v lekci 5 ho nahradí JWT. CSRF jde vypnout, protože API nepoužívá cookies ani session; prohlížečovou aplikaci s cookies by to ohrozilo.

## Krok 8: testy

`src/test/kotlin/cz/example/customer_service/customer/CustomerApiTests.kt`

```kotlin
package cz.example.customer_service.customer

import cz.example.customer_service.TestcontainersConfiguration
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.graphql.test.autoconfigure.tester.AutoConfigureHttpGraphQlTester
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.graphql.test.tester.HttpGraphQlTester
import org.springframework.security.test.context.support.WithMockUser
import java.util.UUID
import kotlin.test.assertEquals

@Import(TestcontainersConfiguration::class)
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureHttpGraphQlTester
@WithMockUser
class CustomerApiTests(@Autowired private val graphQl: HttpGraphQlTester) {

	private fun register(email: String) = graphQl.document(
		"""
		mutation(${'$'}email: String!) {
		  registerCustomer(input: {firstName: "Jana", lastName: "Nová", email: ${'$'}email}) { id status }
		}
		""",
	).variable("email", email).execute()

	@Test
	fun `registrovaneho zakaznika lze nacist`() {
		val email = "${UUID.randomUUID()}@example.com"
		val id = register(email).path("registerCustomer.id").entity(String::class.java).get()

		graphQl.document("query(${'$'}id: ID!) { customer(id: ${'$'}id) { email status } }")
			.variable("id", id).execute()
			.path("customer.email").entity(String::class.java).isEqualTo(email)
			.path("customer.status").entity(String::class.java).isEqualTo("ACTIVE")
	}

	@Test
	fun `stejny email s jinou velikosti pismen je odmitnut`() {
		val email = "${UUID.randomUUID()}@example.com"
		register(email).errors().verify()

		register(email.uppercase()).errors().satisfy { errors ->
			assertEquals("EMAIL_ALREADY_USED", errors.single().extensions["code"])
		}
	}

	@Test
	fun `neplatny email je odmitnut`() {
		register("tohle-neni-email").errors().satisfy { errors ->
			assertEquals("VALIDATION_FAILED", errors.single().extensions["code"])
		}
	}
}
```

Test jde přes stejné API jako klient, takže vnitřek můžeš přepsat a test pořád platí. Každý test má vlastní e-mail, proto nezáleží na pořadí.

```bash
./gradlew test
```

V této lekci vznikly 4 testy, další přidávají následující lekce.

## Krok 9: vyzkoušej to naživo

```bash
./gradlew bootTestRun
```

Spustí aplikaci i s databází a Kafkou v Dockeru. V tomto režimu je tokenem přímo jméno uživatele:

```bash
curl -H 'Authorization: Bearer jana' -H 'Content-Type: application/json' -d '{"query":"mutation { registerCustomer(input: {firstName: \"Jana\", lastName: \"Nová\", email: \"jana@example.com\"}) { id status } }"}' localhost:8084/graphql
```

Pošli to podruhé jako `Bearer petr` a dostaneš `EMAIL_ALREADY_USED`. Bez hlavičky `Authorization` přijde 401. Po ukončení aplikace data zmizí.

## Krok 10: milion zákazníků

Ve všech testech je pár řádků a všechno je rychlé. Nech aplikaci běžet, zjisti jméno kontejneru a otevři `psql`:

```bash
docker ps --filter ancestor=postgres:18-alpine
```

```bash
docker exec -it JMENO_KONTEJNERU psql -U test test
```

```sql
insert into customer (id, user_id, first_name, last_name, email, status, version, created_at)
select uuidv7(), 'user-' || i, 'Jana', 'Novák' || i, 'user' || i || '@example.com', 'ACTIVE', 0, now()
from generate_series(1, 1000000) i;
analyze customer;

explain analyze select * from customer where email = 'user500000@example.com';
explain analyze select * from customer where lower(email) = 'user500000@example.com';
```

Na tvém počítači mi vyšlo:

| Dotaz | Plán | Čas |
|---|---|---|
| `email = ...` | Parallel Seq Scan, projde celý milion řádků | 46 ms |
| `lower(email) = ...` | Index Scan | 0,05 ms |

Index je nad výrazem `lower(email)`, takže ho použije jen dotaz se stejným výrazem. Těch 46 ms navíc zaměstná tři procesy. Při stovkách dotazů za sekundu by to databázi položilo.

## Úkoly pro tebe

Zkus je bez AI, na nich se to naučíš:

1. Přidej mutaci `suspendCustomer(id)`. Ukončeného zákazníka pozastavit nejde. Začni testem.
2. Napiš test, který upraví stejného zákazníka ze dvou transakcí a ověří, že druhá selže.
3. Přidej migraci `V2` s telefonním číslem. Sloupec musí jít přidat, aniž by spadla stará verze aplikace, která ještě běží.
4. Přidej dotaz `customers(first, after)`. Porovnej přes `explain analyze` stránkování pomocí `offset 900000` a podmínky `where id > ...`.

## Kontrolní otázky

- Proč nestačí ověřit unikátní e-mail v Kotlinu?
- Co by se stalo s `ddl-auto: update` v produkci?
- Proč virtuální vlákna nezvýší propustnost, když je vyčerpaný connection pool?
- Zákazník se uloží do DB a hned potom má odejít událost do Kafky. Co když aplikace mezi tím spadne?

Poslední otázka je téma lekce 2.
