package cz.example.order.messaging

import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.common.TopicPartition
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.kafka.config.TopicBuilder
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer
import org.springframework.kafka.listener.DefaultErrorHandler
import org.springframework.util.backoff.ExponentialBackOff
import tools.jackson.core.JacksonException
import java.time.Duration

const val DEAD_LETTER_TOPIC = "order-service.dlt"
const val ACTIVATION_REQUESTS_TOPIC = "activation.requests.v1"
const val ACTIVATION_RESULTS_TOPIC = "activation.results.v1"
const val SUBSCRIPTION_EVENTS_TOPIC = "subscription.events.v1"

@Configuration
class KafkaConfig(@Value("\${kafka.topic-replicas}") private val replicas: Int) {

	@Bean
	fun activationRequestsTopic(): NewTopic = topic(ACTIVATION_REQUESTS_TOPIC, 6)

	@Bean
	fun subscriptionEventsTopic(): NewTopic = topic(SUBSCRIPTION_EVENTS_TOPIC, 6)

	@Bean
	fun deadLetterTopic(): NewTopic = topic(DEAD_LETTER_TOPIC, 1)

	/**
	 * Dočasnou chybu (výpadek databáze) zkouší znovu s rostoucí pauzou, nečitelnou zprávu rovnou odloží.
	 * Bez odložení by jediná vadná zpráva navždy zastavila celou partition.
	 */
	@Bean
	fun kafkaErrorHandler(
		kafka: KafkaTemplate<String, String>,
		@Value("\${kafka.retry-max-elapsed}") maxElapsed: Duration,
	): DefaultErrorHandler {
		val deadLetters = DeadLetterPublishingRecoverer(kafka) { _, _ -> TopicPartition(DEAD_LETTER_TOPIC, -1) }
		val backOff = ExponentialBackOff(500, 2.0).apply {
			maxInterval = 10_000
			maxElapsedTime = maxElapsed.toMillis()
		}
		return DefaultErrorHandler(deadLetters, backOff).apply {
			addNotRetryableExceptions(JacksonException::class.java, IllegalArgumentException::class.java)
		}
	}

	private fun topic(name: String, partitions: Int) = TopicBuilder.name(name).partitions(partitions).replicas(replicas).build()
}
