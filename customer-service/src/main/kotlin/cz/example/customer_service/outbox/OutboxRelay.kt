package cz.example.customer_service.outbox

import org.apache.kafka.clients.producer.ProducerRecord
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.kafka.support.SendResult
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.util.concurrent.CompletableFuture

@Configuration
@EnableScheduling
class OutboxConfig

private data class PendingEvent(val seq: Long, val topic: String, val messageKey: String, val payload: String, val traceparent: String?)

private fun PendingEvent.toRecord() = ProducerRecord<String, String>(topic, messageKey, payload).also { record ->
	traceparent?.let { record.headers().add("traceparent", it.toByteArray()) }
}

@Component
class OutboxRelay(
	private val jdbc: JdbcClient,
	private val kafka: KafkaTemplate<String, String>,
	private val transaction: TransactionTemplate,
) {
	private val log = LoggerFactory.getLogger(javaClass)

	@Scheduled(fixedDelayString = "\${outbox.poll-interval}")
	fun publishPending() {
		while (transaction.execute { publishBatch() } == true) {
			// další dávka, dokud je co posílat a Kafka odpovídá
		}
	}

	private fun publishBatch(): Boolean {
		val batch = lockBatch()
		if (batch.isEmpty()) return false

		val inFlight = mutableListOf<Pair<PendingEvent, CompletableFuture<SendResult<String, String>>>>()
		var failure: Exception? = null
		for (event in batch) {
			try {
				inFlight += event to kafka.send(event.toRecord())
			} catch (e: Exception) {
				failure = e
				break
			}
		}

		val delivered = inFlight.mapNotNull { (event, result) ->
			try {
				result.get()
				event.seq
			} catch (e: Exception) {
				failure = e
				null
			}
		}
		if (delivered.isNotEmpty()) {
			jdbc.sql("delete from outbox_event where seq in (:seqs)").param("seqs", delivered).update()
		}

		failure?.let { log.warn("Odesláno {} z {} událostí, zbytek se zkusí znovu: {}", delivered.size, batch.size, it.message) }
		return failure == null
	}

	/**
	 * Z každého klíče bere jen nejstarší událost, takže se pořadí v rámci klíče zachová
	 * i při více instancích a při částečném selhání dávky.
	 */
	private fun lockBatch(): List<PendingEvent> =
		jdbc.sql(
			"""
			select e.seq, e.topic, e.message_key, e.payload, e.traceparent
			from outbox_event e
			where not exists (
			    select 1 from outbox_event older
			    where older.message_key = e.message_key and older.seq < e.seq
			)
			order by e.seq
			limit 100
			for update of e skip locked
			""",
		).query { rs, _ ->
			PendingEvent(
				rs.getLong("seq"),
				rs.getString("topic"),
				rs.getString("message_key"),
				rs.getString("payload"),
				rs.getString("traceparent"),
			)
		}.list()
}
