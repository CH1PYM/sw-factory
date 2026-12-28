package cz.example.order.order

import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.Version
import org.hibernate.annotations.UuidGenerator
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant
import java.util.UUID

enum class OrderType { NEW_SUBSCRIPTION, CHANGE_TARIFF }

enum class OrderStatus { PENDING, COMPLETED, REJECTED }

@Entity
@Table(name = "customer_order")
class Order(
	val requestId: UUID,
	val customerId: UUID,
	val ownerUserId: String,
	@Enumerated(EnumType.STRING) val type: OrderType,
	val subscriptionId: UUID,
	val tariffCode: String,
	val createdAt: Instant,
) {
	@Id
	@UuidGenerator(style = UuidGenerator.Style.VERSION_7)
	var id: UUID? = null
		protected set

	@Enumerated(EnumType.STRING)
	var status: OrderStatus = OrderStatus.PENDING
		protected set

	var rejectionReason: String? = null
		protected set

	@Version
	var version: Long? = null
		protected set

	fun complete() = finish(OrderStatus.COMPLETED)

	fun reject(reason: String) {
		finish(OrderStatus.REJECTED)
		rejectionReason = reason.take(200)
	}

	private fun finish(result: OrderStatus) {
		check(status == OrderStatus.PENDING) { "Objednávka $id už je $status" }
		status = result
	}
}

interface OrderRepository : JpaRepository<Order, UUID> {
	fun findByOwnerUserIdAndRequestId(ownerUserId: String, requestId: UUID): Order?
}
