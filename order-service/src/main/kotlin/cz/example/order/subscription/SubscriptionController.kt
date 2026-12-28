package cz.example.order.subscription

import cz.example.order.currentUserId
import cz.example.order.userId
import org.springframework.graphql.data.federation.EntityMapping
import org.springframework.graphql.data.method.annotation.Argument
import org.springframework.graphql.data.method.annotation.BatchMapping
import org.springframework.graphql.data.method.annotation.QueryMapping
import org.springframework.graphql.data.method.annotation.SchemaMapping
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Controller
import java.util.UUID

/** Zástupce zákazníka z customer-service: známe jen ID, které pošle gateway. */
data class Customer(val id: UUID)

@Controller
class SubscriptionController(
	private val subscriptions: SubscriptionRepository,
	private val tariffs: TariffRepository,
) {

	@QueryMapping
	fun tariffs(): List<Tariff> = tariffs.findAll().sortedBy { it.dataLimitMb }

	@EntityMapping
	fun customer(@Argument id: UUID) = Customer(id)

	@EntityMapping
	fun mobileSubscription(@Argument idList: List<UUID>): List<MobileSubscription?> {
		val found = subscriptions.findByIdInAndOwnerUserId(idList, currentUserId()).associateBy { it.id }
		return idList.map { found[it] }
	}

	/** Vlastníka ověřuje dotaz, protože ID zákazníka může přijít od kohokoli. */
	@SchemaMapping
	fun subscriptions(customer: Customer, @AuthenticationPrincipal user: Jwt): List<MobileSubscription> =
		subscriptions.findByCustomerIdAndOwnerUserIdOrderByActivatedAt(customer.id, user.userId)

	/** Jeden dotaz pro všechny služby najednou, místo jednoho dotazu na každou (problém N+1). */
	@BatchMapping
	fun tariff(subscriptions: List<MobileSubscription>): Map<MobileSubscription, Tariff> {
		val byCode = tariffs.findAllById(subscriptions.map { it.tariffCode }.toSet()).associateBy { it.code }
		return subscriptions.associateWith { byCode.getValue(it.tariffCode) }
	}
}
