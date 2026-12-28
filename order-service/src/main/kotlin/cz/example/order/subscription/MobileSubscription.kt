package cz.example.order.subscription

import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.Version
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.UUID

/** `Subscription` je v GraphQL vyhrazené jméno pro odběr změn, proto delší název. */
@Entity
@Table(name = "subscription")
class MobileSubscription(
	@Id val id: UUID,
	val customerId: UUID,
	val ownerUserId: String,
	val phoneNumber: String,
	var tariffCode: String,
	val activatedAt: Instant,
) {
	@Version
	var version: Long? = null
		protected set
}

interface SubscriptionRepository : JpaRepository<MobileSubscription, UUID> {
	fun findByCustomerIdAndOwnerUserIdOrderByActivatedAt(customerId: UUID, ownerUserId: String): List<MobileSubscription>

	fun findByIdInAndOwnerUserId(ids: Collection<UUID>, ownerUserId: String): List<MobileSubscription>

	@Query(value = "select '+420' || nextval('phone_number_seq')", nativeQuery = true)
	fun nextPhoneNumber(): String
}
