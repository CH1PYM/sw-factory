package cz.example.customer_service.outbox

import io.micrometer.tracing.Tracer
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID

data class EventEnvelope(
	val eventId: UUID,
	val type: String,
	val version: Int,
	val occurredAt: Instant,
	val data: Any,
)

@Component
class Outbox(private val jdbc: JdbcClient, private val json: JsonMapper, private val tracer: Tracer) {

	/** MANDATORY: bez transakce volajícího by událost mohla existovat bez změny, kterou popisuje. */
	@Transactional(propagation = Propagation.MANDATORY)
	fun append(topic: String, key: String, type: String, version: Int, data: Any) {
		val envelope = EventEnvelope(UUID.randomUUID(), type, version, Instant.now(), data)
		jdbc.sql("insert into outbox_event (topic, message_key, payload, traceparent) values (:topic, :key, :payload, :traceparent)")
			.param("topic", topic)
			.param("key", key)
			.param("payload", json.writeValueAsString(envelope))
			.param("traceparent", currentTraceparent())
			.update()
	}

	/** Odesílá jiné vlákno v jiném čase, proto se stopa požadavku ukládá vedle události (formát W3C). */
	private fun currentTraceparent(): String? =
		tracer.currentSpan()?.context()?.let { "00-${it.traceId()}-${it.spanId()}-${if (it.sampled() == true) "01" else "00"}" }
}
