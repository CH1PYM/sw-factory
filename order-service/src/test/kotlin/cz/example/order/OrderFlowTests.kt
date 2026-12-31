package cz.example.order

import cz.example.order.messaging.ACTIVATION_REQUESTS_TOPIC
import cz.example.order.messaging.ACTIVATION_RESULTS_TOPIC
import cz.example.order.messaging.DEAD_LETTER_TOPIC
import cz.example.order.messaging.SUBSCRIPTION_EVENTS_TOPIC
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.common.TopicPartition
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.graphql.test.autoconfigure.tester.AutoConfigureHttpGraphQlTester
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.graphql.test.tester.GraphQlTester
import org.springframework.graphql.test.tester.HttpGraphQlTester
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.kafka.core.ConsumerFactory
import org.springframework.kafka.core.KafkaTemplate
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture
import kotlin.test.assertEquals

@Import(TestcontainersConfiguration::class, TestJwtConfiguration::class)
@SpringBootTest(properties = ["kafka.retry-max-elapsed=1s"])
@AutoConfigureMockMvc
@AutoConfigureHttpGraphQlTester
class OrderFlowTests(
	@Autowired private val graphQl: HttpGraphQlTester,
	@Autowired private val kafka: KafkaTemplate<String, String>,
	@Autowired private val consumers: ConsumerFactory<String, String>,
	@Autowired private val jdbc: JdbcClient,
) {
	private val user = UUID.randomUUID().toString()
	private val customerId = UUID.randomUUID()

	@Test
	fun `potvrzena aktivace vytvori jednu sluzbu i pri dvojim doruceni`() {
		registerCustomer()
		val order = orderSubscription()
		assertEquals("PENDING", order.status)
		assertEquals(1, read(ACTIVATION_REQUESTS_TOPIC) { it.key() == order.subscriptionId }.size)

		val result = activationResult(order.id, confirmed = true)
		repeat(2) { kafka.send(ACTIVATION_RESULTS_TOPIC, order.subscriptionId, result).get() }
		kafka.send(ACTIVATION_RESULTS_TOPIC, order.subscriptionId, activationResult(order.id, confirmed = true)).get()
		awaitStatus(order.id, "COMPLETED")

		// Další zpráva se stejným klíčem projde až po duplicitách, takže ty už jsou zpracované.
		val change = changeTariff(order.subscriptionId)
		kafka.send(ACTIVATION_RESULTS_TOPIC, order.subscriptionId, activationResult(change.id, confirmed = true)).get()
		awaitStatus(change.id, "COMPLETED")

		asUser(user).document("query(${'$'}r: [_Any!]!) { _entities(representations: ${'$'}r) { ... on Customer { subscriptions { id tariff { code } } } } }")
			.variable("r", listOf(mapOf("__typename" to "Customer", "id" to customerId.toString()))).execute()
			.path("_entities[0].subscriptions").entityList(Any::class.java).hasSize(1)
			.path("_entities[0].subscriptions[0].tariff.code").entity(String::class.java).isEqualTo("MAX")
		asUser(user).document("query(${'$'}r: [_Any!]!) { _entities(representations: ${'$'}r) { ... on MobileSubscription { phoneNumber } } }")
			.variable("r", listOf(mapOf("__typename" to "MobileSubscription", "id" to order.subscriptionId))).execute()
			.path("_entities[0].phoneNumber").hasValue()
		assertEquals(2, read(SUBSCRIPTION_EVENTS_TOPIC, 2) { it.key() == order.subscriptionId }.size)
	}

	@Test
	fun `odmitnuta aktivace sluzbu nevytvori`() {
		registerCustomer()
		val order = orderSubscription()
		kafka.send(ACTIVATION_RESULTS_TOPIC, order.subscriptionId, activationResult(order.id, confirmed = false)).get()

		awaitStatus(order.id, "REJECTED")
		assertEquals(0, count("subscription"))
	}

	@Test
	fun `soubezne opakovani stejneho pozadavku vrati jednu objednavku`() {
		registerCustomer()
		val requestId = UUID.randomUUID()
		val ids = List(8) { CompletableFuture.supplyAsync { orderSubscription(requestId).id } }.map { it.join() }

		assertEquals(1, ids.toSet().size)
		assertEquals(1, count("customer_order"))
	}

	@Test
	fun `cizi sluzbu nejde videt ani zmenit`() {
		registerCustomer()
		val order = orderSubscription()
		kafka.send(ACTIVATION_RESULTS_TOPIC, order.subscriptionId, activationResult(order.id, confirmed = true)).get()
		awaitStatus(order.id, "COMPLETED")

		val stranger = UUID.randomUUID().toString()
		kafka.send("customer.events.v1", customerRegistered(UUID.randomUUID(), stranger)).get()
		await().atMost(TIMEOUT).until { knows(stranger) }

		asUser(stranger).document("query(${'$'}id: ID!) { order(id: ${'$'}id) { id } }").variable("id", order.id).execute()
			.path("order").valueIsNull()
		asUser(stranger).document("query(${'$'}r: [_Any!]!) { _entities(representations: ${'$'}r) { ... on Customer { subscriptions { id } } } }")
			.variable("r", listOf(mapOf("__typename" to "Customer", "id" to customerId.toString()))).execute()
			.path("_entities[0].subscriptions").entityList(Any::class.java).hasSize(0)
		change(asUser(stranger), order.subscriptionId).errors().satisfy {
			assertEquals("UNKNOWN_SUBSCRIPTION", it.single().extensions["code"])
		}
	}

	@Test
	fun `vadna zprava skonci stranou a neblokuje dalsi`() {
		registerCustomer()
		val order = orderSubscription()
		val garbage = "tohle neni JSON $customerId"
		kafka.send(ACTIVATION_RESULTS_TOPIC, order.subscriptionId, garbage).get()
		kafka.send(ACTIVATION_RESULTS_TOPIC, order.subscriptionId, activationResult(order.id, confirmed = true)).get()

		awaitStatus(order.id, "COMPLETED")
		assertEquals(1, read(DEAD_LETTER_TOPIC) { it.value() == garbage }.size)
	}

	private data class PlacedOrder(val id: String, val status: String, val subscriptionId: String)

	private fun asUser(user: String) = graphQl.mutate().headers { it.setBearerAuth(user) }.build()

	private fun orderSubscription(requestId: UUID = UUID.randomUUID()): PlacedOrder =
		asUser(user).document("mutation(${'$'}r: ID!) { orderSubscription(input: {requestId: ${'$'}r, tariffCode: \"START\"}) { id status subscriptionId } }")
			.variable("r", requestId).execute().path("orderSubscription").entity(PlacedOrder::class.java).get()

	private fun change(tester: GraphQlTester, subscriptionId: String) =
		tester.document(
			"""
			mutation(${'$'}r: ID!, ${'$'}s: ID!) {
			  changeTariff(input: {requestId: ${'$'}r, subscriptionId: ${'$'}s, tariffCode: "MAX"}) { id status subscriptionId }
			}
			""",
		)
			.variable("r", UUID.randomUUID()).variable("s", subscriptionId).execute()

	private fun changeTariff(subscriptionId: String) =
		change(asUser(user), subscriptionId).path("changeTariff").entity(PlacedOrder::class.java).get()

	private fun registerCustomer() {
		kafka.send("customer.events.v1", customerId.toString(), customerRegistered(customerId, user)).get()
		await().atMost(TIMEOUT).until { knows(user) }
	}

	private fun knows(userId: String) =
		jdbc.sql("select count(*) from known_customer where user_id = :u").param("u", userId).query(Int::class.java).single() == 1

	private fun count(table: String): Int =
		jdbc.sql("select count(*) from $table where owner_user_id = :u").param("u", user).query(Int::class.java).single()

	private fun awaitStatus(orderId: String, status: String) = await().atMost(TIMEOUT).untilAsserted {
		asUser(user).document("query(${'$'}id: ID!) { order(id: ${'$'}id) { status } }").variable("id", orderId).execute()
			.path("order.status").entity(String::class.java).isEqualTo(status)
	}

	private fun customerRegistered(id: UUID, userId: String) =
		event("CustomerRegistered", """{"customerId":"$id","userId":"$userId","status":"ACTIVE","nove_pole":1}""")

	private fun activationResult(orderId: String, confirmed: Boolean) =
		event("ActivationFinished", """{"orderId":"$orderId","confirmed":$confirmed,"reason":null}""")

	private fun event(type: String, data: String) =
		"""{"eventId":"${UUID.randomUUID()}","type":"$type","version":1,"occurredAt":"2026-12-27T10:00:00Z","data":$data}"""

	private fun read(topic: String, count: Int = 1, filter: (ConsumerRecord<String, String>) -> Boolean) =
		consumers.createConsumer("test-reader", "").use { consumer ->
			val partitions = consumer.partitionsFor(topic).map { TopicPartition(topic, it.partition()) }
			consumer.assign(partitions)
			consumer.seekToBeginning(partitions)
			val found = mutableListOf<ConsumerRecord<String, String>>()
			val deadline = System.nanoTime() + TIMEOUT.toNanos()
			while (found.size < count && System.nanoTime() < deadline) found += consumer.poll(Duration.ofMillis(200)).filter(filter)
			found
		}

	private companion object {
		val TIMEOUT: Duration = Duration.ofSeconds(20)
	}
}
