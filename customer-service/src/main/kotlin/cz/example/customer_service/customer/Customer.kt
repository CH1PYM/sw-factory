package cz.example.customer_service.customer

import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Version
import org.hibernate.annotations.UuidGenerator
import java.time.Instant
import java.util.UUID

enum class CustomerStatus { ACTIVE, SUSPENDED, TERMINATED }

@Entity
class Customer(
	val userId: String,
	var firstName: String,
	var lastName: String,
	var email: String,
	val createdAt: Instant,
) {
	@Id
	@UuidGenerator(style = UuidGenerator.Style.VERSION_7)
	var id: UUID? = null
		protected set

	@Enumerated(EnumType.STRING)
	var status: CustomerStatus = CustomerStatus.ACTIVE
		protected set

	@Version
	var version: Long? = null
		protected set
}
