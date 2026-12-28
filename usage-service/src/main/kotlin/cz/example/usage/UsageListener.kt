package cz.example.usage

import org.apache.kafka.clients.consumer.ConsumerRecord
import org.springframework.beans.factory.annotation.Value
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.kafka.listener.BatchListenerFailedException
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant

@Component
class UsageListener(
	private val store: UsageStore,
	private val json: JsonMapper,
	@Value("\${usage.late-days}") private val lateDays: Long,
) {

	@KafkaListener(topics = ["usage.recorded.v1"], batch = "true", concurrency = "\${usage.concurrency}")
	fun onUsage(batch: List<ConsumerRecord<String, String>>) {
		val valid = mutableListOf<UsageRecorded>()
		for ((index, record) in batch.withIndex()) {
			try {
				valid += parse(record.value())
			} catch (e: Exception) {
				// Záznamy před vadným se uloží, vadný půjde stranou a zbytek dávky přijde znovu.
				store.add(valid)
				throw BatchListenerFailedException("Vadný záznam o spotřebě", e, index)
			}
		}
		store.add(valid)
	}

	private fun parse(message: String): UsageRecorded {
		val usage = json.readValue(message, UsageRecorded::class.java)
		val now = Instant.now()
		require(usage.usedKb >= 0) { "Záporná spotřeba" }
		require(usage.occurredAt in now - Duration.ofDays(lateDays)..now + Duration.ofDays(1)) { "Čas mimo povolené okno: ${usage.occurredAt}" }
		return usage
	}
}
