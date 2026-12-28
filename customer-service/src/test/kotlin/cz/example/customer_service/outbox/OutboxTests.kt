package cz.example.customer_service.outbox

import cz.example.customer_service.TestJwtConfiguration
import cz.example.customer_service.TestcontainersConfiguration
import cz.example.customer_service.customer.CUSTOMER_EVENTS_TOPIC
import cz.example.customer_service.customer.CustomerService
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.kafka.core.ConsumerFactory
import org.springframework.transaction.IllegalTransactionStateException
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.json.JsonMapper
import java.util.UUID
import java.util.concurrent.CompletableFuture
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

@Import(TestcontainersConfiguration::class, TestJwtConfiguration::class)
@SpringBootTest
class OutboxTests(
	@Autowired private val customers: CustomerService,
	@Autowired private val outbox: Outbox,
	@Autowired private val relay: OutboxRelay,
	@Autowired private val consumers: ConsumerFactory<String, String>,
	@Autowired private val transaction: TransactionTemplate,
	@Autowired private val jdbc: JdbcClient,
	@Autowired private val json: JsonMapper,
) {

	@Test
	fun `registrace posle udalost bez osobnich udaju`() {
		val email = "${UUID.randomUUID()}@example.com"
		val id = customers.register(UUID.randomUUID().toString(), "Jana", "Nová", email).id.toString()

		val record = consumers.readByKeys(CUSTOMER_EVENTS_TOPIC, setOf(id), 1).single()
		val event = json.readTree(record.value())

		assertEquals("CustomerRegistered", event["type"].asString())
		assertEquals(1, event["version"].asInt())
		assertEquals(id, event["data"]["customerId"].asString())
		assertFalse(record.value().contains(email))
	}

	@Test
	fun `rollback zahodi zakaznika i udalost`() {
		val id = transaction.execute { status ->
			val customer = customers.register(UUID.randomUUID().toString(), "Petr", "Malý", "${UUID.randomUUID()}@example.com")
			assertEquals(1, pendingEvents(customer.id.toString()))
			status.setRollbackOnly()
			customer.id!!
		}

		assertNull(customers.find(id))
		assertEquals(0, pendingEvents(id.toString()))
	}

	@Test
	fun `udalost nejde zapsat mimo transakci`() {
		assertThrows<IllegalTransactionStateException> {
			outbox.append(CUSTOMER_EVENTS_TOPIC, "key", "Test", 1, emptyMap<String, String>())
		}
	}

	@Test
	fun `soubezne relay zachovaji poradi v ramci klice a nic nezdvoji`() {
		val keys = List(20) { UUID.randomUUID().toString() }
		transaction.executeWithoutResult {
			repeat(20) { n -> keys.forEach { outbox.append(CUSTOMER_EVENTS_TOPIC, it, "Test", 1, n) } }
		}

		List(4) { CompletableFuture.runAsync(relay::publishPending) }.forEach { it.join() }

		val records = consumers.readByKeys(CUSTOMER_EVENTS_TOPIC, keys.toSet(), 400)
		val numbersByKey = records.groupBy({ it.key() }, { json.readTree(it.value())["data"].asInt() })
		assertEquals(keys.associateWith { (0 until 20).toList() }, numbersByKey)
	}

	private fun pendingEvents(key: String): Int =
		jdbc.sql("select count(*) from outbox_event where message_key = :key").param("key", key)
			.query(Int::class.java).single()
}
