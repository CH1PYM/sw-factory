package cz.example.order.order

import cz.example.order.messaging.ACTIVATION_RESULTS_TOPIC
import cz.example.order.messaging.IncomingEvent
import cz.example.order.messaging.ProcessedEvents
import cz.example.order.messaging.SUBSCRIPTION_EVENTS_TOPIC
import cz.example.order.outbox.Outbox
import cz.example.order.subscription.MobileSubscription
import cz.example.order.subscription.SubscriptionRepository
import cz.example.order.subscription.TariffRepository
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID

data class ActivationFinished(val orderId: UUID, val confirmed: Boolean, val reason: String?)

/** Nese celý aktuální stav, ne jen změnu. Příjemci tak stačí poslední událost. */
data class SubscriptionChanged(val subscriptionId: UUID, val ownerUserId: String, val tariffCode: String, val dataLimitMb: Int)

/** Druhá polovina ságy: podle odpovědi sítě objednávku dokončí, nebo zamítne. */
@Component
class ActivationResultListener(
	private val orders: OrderRepository,
	private val subscriptions: SubscriptionRepository,
	private val tariffs: TariffRepository,
	private val processed: ProcessedEvents,
	private val outbox: Outbox,
	private val json: JsonMapper,
) {

	@KafkaListener(topics = [ACTIVATION_RESULTS_TOPIC])
	@Transactional
	fun onActivationResult(message: String) {
		val event = json.readValue(message, IncomingEvent::class.java)
		if (event.type != "ActivationFinished" || !processed.markProcessed(event.eventId)) return

		val result = json.treeToValue(event.data, ActivationFinished::class.java)
		val order = orders.findById(result.orderId).orElseThrow { IllegalArgumentException("Neznámá objednávka ${result.orderId}") }
		// Síť mohla odpovědět podruhé s jiným eventId.
		if (order.status != OrderStatus.PENDING) return

		if (result.confirmed) {
			order.complete()
			publishChange(applyTo(order))
		} else {
			order.reject(result.reason ?: "Síť aktivaci odmítla")
		}
	}

	private fun applyTo(order: Order): MobileSubscription = when (order.type) {
		OrderType.NEW_SUBSCRIPTION -> subscriptions.save(
			MobileSubscription(
				order.subscriptionId, order.customerId, order.ownerUserId,
				subscriptions.nextPhoneNumber(), order.tariffCode, Instant.now(),
			),
		)
		OrderType.CHANGE_TARIFF -> subscriptions.getReferenceById(order.subscriptionId).apply { tariffCode = order.tariffCode }
	}

	private fun publishChange(subscription: MobileSubscription) {
		val tariff = tariffs.getReferenceById(subscription.tariffCode)
		outbox.append(
			topic = SUBSCRIPTION_EVENTS_TOPIC,
			key = subscription.id.toString(),
			type = "SubscriptionChanged",
			version = 1,
			data = SubscriptionChanged(subscription.id, subscription.ownerUserId, tariff.code, tariff.dataLimitMb),
		)
	}
}
