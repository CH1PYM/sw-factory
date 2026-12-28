package cz.example.network

import org.apache.kafka.clients.admin.NewTopic
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.kafka.config.TopicBuilder
import tools.jackson.databind.JsonNode
import java.time.Instant
import java.util.UUID

data class IncomingEvent(val type: String, val data: JsonNode)

data class OutgoingEvent(val eventId: UUID, val type: String, val version: Int, val occurredAt: Instant, val data: Any)

data class ActivationFinished(val orderId: UUID, val confirmed: Boolean, val reason: String?)

/** Záznamů je hodně, proto nemají obálku: každé pole navíc se násobí stovkami milionů. */
data class UsageRecorded(val recordId: UUID, val subscriptionId: UUID, val usedKb: Long, val occurredAt: Instant)

const val ACTIVATION_RESULTS_TOPIC = "activation.results.v1"
const val USAGE_TOPIC = "usage.recorded.v1"

@Configuration
class TopicsConfig(@Value("\${kafka.topic-replicas}") private val replicas: Int) {

	@Bean
	fun activationResultsTopic(): NewTopic = TopicBuilder.name(ACTIVATION_RESULTS_TOPIC).partitions(6).replicas(replicas).build()

	@Bean
	fun usageTopic(): NewTopic = TopicBuilder.name(USAGE_TOPIC).partitions(12).replicas(replicas).build()
}
