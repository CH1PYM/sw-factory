package cz.example.order.order

import cz.example.order.customer.KnownCustomers
import cz.example.order.messaging.ACTIVATION_REQUESTS_TOPIC
import cz.example.order.outbox.Outbox
import cz.example.order.subscription.SubscriptionRepository
import cz.example.order.subscription.TariffRepository
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.UUID

/** Očekávaná chyba zadání, klient se rozhoduje podle [code]. */
class OrderRefusedException(val code: String, message: String) : RuntimeException(message)

data class ActivationRequested(val orderId: UUID, val type: OrderType, val tariffCode: String)

@Service
class OrderService(
	private val orders: OrderRepository,
	private val subscriptions: SubscriptionRepository,
	private val tariffs: TariffRepository,
	private val customers: KnownCustomers,
	private val outbox: Outbox,
	private val transaction: TransactionTemplate,
) {

	fun find(userId: String, id: UUID): Order? = orders.findByIdOrNull(id)?.takeIf { it.ownerUserId == userId }

	fun orderSubscription(userId: String, requestId: UUID, tariffCode: String): Order =
		place(userId, requestId, OrderType.NEW_SUBSCRIPTION, UUID.randomUUID(), tariffCode)

	fun changeTariff(userId: String, requestId: UUID, subscriptionId: UUID, tariffCode: String): Order =
		place(userId, requestId, OrderType.CHANGE_TARIFF, subscriptionId, tariffCode)

	private fun place(userId: String, requestId: UUID, type: OrderType, subscriptionId: UUID, tariffCode: String): Order {
		orders.findByOwnerUserIdAndRequestId(userId, requestId)?.let { return it }
		return try {
			transaction.execute { create(userId, requestId, type, subscriptionId, tariffCode) }
		} catch (e: DataIntegrityViolationException) {
			val message = e.mostSpecificCause.message.orEmpty()
			when {
				// Souběžně prošel stejný požadavek, platí ten první.
				"customer_order_request_uq" in message -> checkNotNull(orders.findByOwnerUserIdAndRequestId(userId, requestId))
				"customer_order_pending_uq" in message ->
					throw OrderRefusedException("ORDER_ALREADY_PENDING", "Předchozí objednávka se ještě zpracovává")
				else -> throw e
			}
		}
	}

	private fun create(userId: String, requestId: UUID, type: OrderType, subscriptionId: UUID, tariffCode: String): Order {
		val customerId = customers.findIdByUser(userId)
			?: throw OrderRefusedException("CUSTOMER_NOT_READY", "Zákazník není registrovaný, nebo se registrace ještě zpracovává")
		if (!tariffs.existsById(tariffCode)) throw OrderRefusedException("UNKNOWN_TARIFF", "Tarif neexistuje")
		if (type == OrderType.CHANGE_TARIFF) {
			val subscription = subscriptions.findByIdOrNull(subscriptionId)?.takeIf { it.ownerUserId == userId }
				?: throw OrderRefusedException("UNKNOWN_SUBSCRIPTION", "Služba neexistuje")
			if (subscription.tariffCode == tariffCode) throw OrderRefusedException("SAME_TARIFF", "Tarif už je aktivní")
		}

		val order = orders.saveAndFlush(Order(requestId, customerId, userId, type, subscriptionId, tariffCode, Instant.now()))
		outbox.append(
			topic = ACTIVATION_REQUESTS_TOPIC,
			key = subscriptionId.toString(),
			type = "ActivationRequested",
			version = 1,
			data = ActivationRequested(checkNotNull(order.id), type, tariffCode),
		)
		return order
	}
}
