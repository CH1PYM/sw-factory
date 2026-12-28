package cz.example.usage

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

const val DEAD_LETTER_TOPIC = "usage-service.dlt"

@Configuration
class KafkaConfig {

	@Bean
	fun deadLetterTopic(@Value("\${kafka.topic-replicas}") replicas: Int): NewTopic =
		TopicBuilder.name(DEAD_LETTER_TOPIC).partitions(1).replicas(replicas).build()

	/** Dočasné chyby zkouší znovu, vadné záznamy odloží stranou. */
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
}
