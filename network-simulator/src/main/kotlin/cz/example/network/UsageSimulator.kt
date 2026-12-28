package cz.example.network

import org.springframework.kafka.annotation.KafkaListener
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.random.Random

@Component
class UsageSimulator(
	private val kafka: KafkaTemplate<String, String>,
	private val json: JsonMapper,
	private val properties: SimulatorProperties,
) {
	private val active = CopyOnWriteArraySet<UUID>()
	private val synthetic = List(properties.syntheticSubscriptions) { UUID.nameUUIDFromBytes("synthetic-$it".toByteArray()) }

	/** Náhodná skupina: po každém startu si celý topic přečte znovu a obnoví seznam v paměti. */
	@KafkaListener(topics = ["subscription.events.v1"], groupId = "network-simulator-usage-#{T(java.util.UUID).randomUUID()}")
	fun onSubscription(message: String) {
		val event = json.readValue(message, IncomingEvent::class.java)
		if (event.type == "SubscriptionChanged") active += UUID.fromString(event.data["subscriptionId"].asString())
	}

	@Scheduled(fixedRate = 100)
	fun generate() {
		val subscriptions = synthetic + active
		if (subscriptions.isEmpty()) return
		repeat(properties.usagePerSecond / 10) {
			val subscriptionId = subscriptions.random()
			val usage = UsageRecorded(UUID.randomUUID(), subscriptionId, Random.nextLong(100, 5_000), Instant.now())
			kafka.send(USAGE_TOPIC, subscriptionId.toString(), json.writeValueAsString(usage))
		}
	}
}
