package cz.example.network

import org.apache.kafka.common.TopicPartition
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.kafka.core.ConsumerFactory
import org.springframework.kafka.core.KafkaTemplate
import org.testcontainers.kafka.KafkaContainer
import org.testcontainers.utility.DockerImageName
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals

@SpringBootTest
class ActivationSimulatorTests(
	@Autowired private val kafka: KafkaTemplate<String, String>,
	@Autowired private val consumers: ConsumerFactory<String, String>,
) {

	@Test
	fun `opakovany pozadavek dostane odpoved se stejnym eventId`() {
		val key = UUID.randomUUID().toString()
		val request = """{"eventId":"${UUID.randomUUID()}","type":"ActivationRequested","version":1,"data":{"orderId":"${UUID.randomUUID()}"}}"""
		repeat(2) { kafka.send("activation.requests.v1", key, request).get() }

		val eventIds = mutableListOf<String>()
		consumers.createConsumer("test-reader", "").use { consumer ->
			val partitions = consumer.partitionsFor(ACTIVATION_RESULTS_TOPIC).map { TopicPartition(it.topic(), it.partition()) }
			consumer.assign(partitions)
			consumer.seekToBeginning(partitions)
			val deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos()
			while (eventIds.size < 2 && System.nanoTime() < deadline) {
				consumer.poll(Duration.ofMillis(200)).forEach { eventIds += it.value().substringAfter("\"eventId\":\"").substringBefore("\"") }
			}
		}

		assertEquals(2, eventIds.size)
		assertEquals(1, eventIds.toSet().size)
	}

	@TestConfiguration(proxyBeanMethods = false)
	class Containers {
		@Bean
		@ServiceConnection
		fun kafka() = KafkaContainer(DockerImageName.parse("apache/kafka-native:4.1.0"))
	}
}
