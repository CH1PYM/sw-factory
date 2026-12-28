package cz.example.customer_service.outbox

import cz.example.customer_service.TestJwtConfiguration
import cz.example.customer_service.TestcontainersConfiguration
import cz.example.customer_service.customer.CUSTOMER_EVENTS_TOPIC
import cz.example.customer_service.customer.CustomerService
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.kafka.core.ConsumerFactory
import org.springframework.test.annotation.DirtiesContext
import org.testcontainers.kafka.KafkaContainer
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Import(TestcontainersConfiguration::class, TestJwtConfiguration::class)
@SpringBootTest(
	properties = [
		"outbox.poll-interval=1h",
		"spring.kafka.producer.properties.max.block.ms=1000",
		"spring.kafka.producer.properties.request.timeout.ms=1000",
		"spring.kafka.producer.properties.delivery.timeout.ms=2000",
	],
)
@DirtiesContext
class KafkaOutageTests(
	@Autowired private val customers: CustomerService,
	@Autowired private val relay: OutboxRelay,
	@Autowired private val kafka: KafkaContainer,
	@Autowired private val consumers: ConsumerFactory<String, String>,
	@Autowired private val jdbc: JdbcClient,
) {

	@Test
	fun `vypadek Kafky neztrati udalost a neblokuje registraci`() {
		register()
		relay.publishPending()
		assertEquals(0, pendingEvents())

		val docker = kafka.dockerClient
		docker.pauseContainerCmd(kafka.containerId).exec()
		val id = try {
			register().also {
				relay.publishPending()
				assertEquals(1, pendingEvents())
			}
		} finally {
			docker.unpauseContainerCmd(kafka.containerId).exec()
		}

		relay.publishPending()

		assertEquals(0, pendingEvents())
		assertTrue(consumers.readByKeys(CUSTOMER_EVENTS_TOPIC, setOf(id), 1).isNotEmpty())
	}

	private fun register(): String =
		customers.register(UUID.randomUUID().toString(), "Jana", "Nová", "${UUID.randomUUID()}@example.com").id.toString()

	private fun pendingEvents(): Int =
		jdbc.sql("select count(*) from outbox_event").query(Int::class.java).single()
}
