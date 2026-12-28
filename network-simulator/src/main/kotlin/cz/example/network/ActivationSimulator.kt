package cz.example.network

import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.producer.ProducerRecord
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID

@Component
class ActivationSimulator(
	private val kafka: KafkaTemplate<String, String>,
	private val json: JsonMapper,
	private val properties: SimulatorProperties,
) {

	@KafkaListener(topics = ["activation.requests.v1"])
	fun onRequest(record: ConsumerRecord<String, String>) {
		val event = json.readValue(record.value(), IncomingEvent::class.java)
		if (event.type != "ActivationRequested") return

		val orderId = UUID.fromString(event.data["orderId"].asString())
		val confirmed = Math.floorMod(orderId.hashCode(), 100) >= properties.rejectPercent
		val result = OutgoingEvent(
			// Odvozené z objednávky: opakované zpracování vytvoří stejné ID a příjemce duplicitu pozná.
			eventId = UUID.nameUUIDFromBytes("activation-$orderId".toByteArray()),
			type = "ActivationFinished",
			version = 1,
			occurredAt = Instant.now(),
			data = ActivationFinished(orderId, confirmed, if (confirmed) null else "V místě není dostupný signál"),
		)
		// get(): požadavek se smí označit za přečtený, až když Kafka odpověď přijala.
		val response = ProducerRecord<String, String>(ACTIVATION_RESULTS_TOPIC, record.key(), json.writeValueAsString(result))
		// Odpověď patří do stejné stopy jako požadavek.
		record.headers().lastHeader("traceparent")?.let(response.headers()::add)
		kafka.send(response).get()
	}
}
