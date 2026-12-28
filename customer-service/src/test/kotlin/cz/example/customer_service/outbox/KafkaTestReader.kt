package cz.example.customer_service.outbox

import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.common.TopicPartition
import org.springframework.kafka.core.ConsumerFactory
import java.time.Duration

/** Čte topic od začátku, dokud nenajde [count] zpráv s danými klíči, nebo nevyprší čas. */
fun ConsumerFactory<String, String>.readByKeys(
	topic: String,
	keys: Set<String>,
	count: Int,
	timeout: Duration = Duration.ofSeconds(20),
): List<ConsumerRecord<String, String>> =
	createConsumer("test-reader", "").use { consumer ->
		val partitions = consumer.partitionsFor(topic).map { TopicPartition(topic, it.partition()) }
		consumer.assign(partitions)
		consumer.seekToBeginning(partitions)
		val found = mutableListOf<ConsumerRecord<String, String>>()
		val deadline = System.nanoTime() + timeout.toNanos()
		while (found.size < count && System.nanoTime() < deadline) {
			found += consumer.poll(Duration.ofMillis(200)).filter { it.key() in keys }
		}
		found
	}
