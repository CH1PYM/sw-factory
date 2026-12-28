package cz.example.customer_service.customer

import cz.example.customer_service.outbox.Outbox
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

class EmailAlreadyUsedException : RuntimeException("E-mail je už registrovaný")

class CustomerAlreadyExistsException : RuntimeException("Uživatel už zákazníka má")

@Service
class CustomerService(private val customers: CustomerRepository, private val outbox: Outbox) {

	@Transactional(readOnly = true)
	fun find(id: UUID): Customer? = customers.findByIdOrNull(id)

	@Transactional(readOnly = true)
	fun findByUser(userId: String): Customer? = customers.findByUserId(userId)

	@Transactional
	fun register(userId: String, firstName: String, lastName: String, email: String): Customer {
		val customer = save(Customer(userId, firstName, lastName, email.trim(), Instant.now()))
		val id = checkNotNull(customer.id)
		outbox.append(
			topic = CUSTOMER_EVENTS_TOPIC,
			key = id.toString(),
			type = "CustomerRegistered",
			version = 1,
			data = CustomerRegistered(id, userId, customer.status),
		)
		return customer
	}

	private fun save(customer: Customer): Customer =
		try {
			customers.saveAndFlush(customer)
		} catch (e: DataIntegrityViolationException) {
			val message = e.mostSpecificCause.message.orEmpty()
			throw when {
				"customer_email_uq" in message -> EmailAlreadyUsedException()
				"customer_user_id_uq" in message -> CustomerAlreadyExistsException()
				else -> e
			}
		}
}
