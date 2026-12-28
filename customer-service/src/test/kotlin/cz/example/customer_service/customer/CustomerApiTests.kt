package cz.example.customer_service.customer

import cz.example.customer_service.TestJwtConfiguration
import cz.example.customer_service.TestcontainersConfiguration
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.graphql.test.autoconfigure.tester.AutoConfigureHttpGraphQlTester
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.graphql.test.tester.GraphQlTester
import org.springframework.graphql.test.tester.HttpGraphQlTester
import java.util.UUID
import kotlin.test.assertEquals

@Import(TestcontainersConfiguration::class, TestJwtConfiguration::class)
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureHttpGraphQlTester
class CustomerApiTests(@Autowired private val graphQl: HttpGraphQlTester) {

	private fun asUser(user: String) = graphQl.mutate().headers { it.setBearerAuth(user) }.build()

	private fun register(email: String, user: String = UUID.randomUUID().toString()) = asUser(user).document(
		"""
		mutation(${'$'}email: String!) {
		  registerCustomer(input: {firstName: "Jana", lastName: "Nová", email: ${'$'}email}) { id status }
		}
		""",
	).variable("email", email).execute()

	private fun GraphQlTester.Response.verifyErrorCode(code: String) {
		errors().satisfy { errors -> assertEquals(code, errors.single().extensions["code"]) }
	}

	@Test
	fun `uzivatel vidi po registraci sam sebe`() {
		val user = UUID.randomUUID().toString()
		val email = "$user@example.com"
		register(email, user).errors().verify()

		asUser(user).document("{ me { email status } }").execute()
			.path("me.email").entity(String::class.java).isEqualTo(email)
			.path("me.status").entity(String::class.java).isEqualTo("ACTIVE")
	}

	@Test
	fun `cizi zakaznik nejde nacist ani pres gateway dotaz`() {
		val owner = UUID.randomUUID().toString()
		val id = register("$owner@example.com", owner).path("registerCustomer.id").entity(String::class.java).get()
		val entity = """query(${'$'}r: [_Any!]!) { _entities(representations: ${'$'}r) { ... on Customer { email } } }"""
		val representations = listOf(mapOf("__typename" to "Customer", "id" to id))

		asUser(owner).document(entity).variable("r", representations).execute()
			.path("_entities[0].email").entity(String::class.java).isEqualTo("$owner@example.com")
		asUser("nekdo-jiny").document(entity).variable("r", representations).execute()
			.errors().filter { true }.verify()
			.path("_entities[0]").valueIsNull()
	}

	@Test
	fun `stejny email s jinou velikosti pismen je odmitnut`() {
		val email = "${UUID.randomUUID()}@example.com"
		register(email).errors().verify()
		register(email.uppercase()).verifyErrorCode("EMAIL_ALREADY_USED")
	}

	@Test
	fun `uzivatel muze mit jen jednoho zakaznika`() {
		val user = UUID.randomUUID().toString()
		register("a-$user@example.com", user).errors().verify()
		register("b-$user@example.com", user).verifyErrorCode("CUSTOMER_ALREADY_EXISTS")
	}

	@Test
	fun `neplatny email je odmitnut`() {
		register("tohle-neni-email").verifyErrorCode("VALIDATION_FAILED")
	}
}
