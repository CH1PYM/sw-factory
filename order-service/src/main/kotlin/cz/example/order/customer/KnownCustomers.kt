package cz.example.order.customer

import cz.example.order.messaging.IncomingEvent
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

data class CustomerRegistered(val customerId: UUID, val userId: String)

@Component
class KnownCustomers(private val jdbc: JdbcClient, private val json: JsonMapper) {

	fun findIdByUser(userId: String): UUID? =
		jdbc.sql("select customer_id from known_customer where user_id = :userId").param("userId", userId)
			.query(UUID::class.java).optional().orElse(null)

	/** Druhé doručení nic nezmění, proto tu není potřeba evidence zpracovaných událostí. */
	@KafkaListener(topics = ["customer.events.v1"])
	fun onCustomerEvent(message: String) {
		val event = json.readValue(message, IncomingEvent::class.java)
		if (event.type != "CustomerRegistered") return

		val customer = json.treeToValue(event.data, CustomerRegistered::class.java)
		jdbc.sql("insert into known_customer (customer_id, user_id) values (:id, :userId) on conflict do nothing")
			.param("id", customer.customerId).param("userId", customer.userId).update()
	}
}
