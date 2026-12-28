package cz.example.customer_service.customer

import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface CustomerRepository : JpaRepository<Customer, UUID> {
	fun findByUserId(userId: String): Customer?
}
