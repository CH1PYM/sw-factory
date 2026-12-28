package cz.example.usage

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

data class IncomingEvent(val type: String, val data: JsonNode)

data class SubscriptionChanged(val subscriptionId: UUID, val ownerUserId: String, val dataLimitMb: Int)

@Component
class KnownSubscriptions(private val jdbc: JdbcClient, private val json: JsonMapper) {

	/** Událost nese celý stav, takže opakované zpracování skončí stejně. */
	@KafkaListener(topics = ["subscription.events.v1"])
	fun onSubscriptionEvent(message: String) {
		val event = json.readValue(message, IncomingEvent::class.java)
		if (event.type != "SubscriptionChanged") return

		val subscription = json.treeToValue(event.data, SubscriptionChanged::class.java)
		jdbc.sql(
			"""
			insert into known_subscription (subscription_id, owner_user_id, data_limit_mb)
			values (:id, :owner, :limit)
			on conflict (subscription_id) do update set data_limit_mb = excluded.data_limit_mb
			""",
		).param("id", subscription.subscriptionId)
			.param("owner", subscription.ownerUserId)
			.param("limit", subscription.dataLimitMb)
			.update()
	}
}
