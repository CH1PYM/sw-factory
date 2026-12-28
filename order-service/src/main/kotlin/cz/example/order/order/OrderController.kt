package cz.example.order.order

import cz.example.order.userId
import graphql.GraphQLError
import graphql.GraphqlErrorBuilder
import graphql.schema.DataFetchingEnvironment
import org.springframework.graphql.data.method.annotation.Argument
import org.springframework.graphql.data.method.annotation.GraphQlExceptionHandler
import org.springframework.graphql.data.method.annotation.MutationMapping
import org.springframework.graphql.data.method.annotation.QueryMapping
import org.springframework.graphql.execution.ErrorType
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Controller
import java.util.UUID

data class OrderSubscriptionInput(val requestId: UUID, val tariffCode: String)

data class ChangeTariffInput(val requestId: UUID, val subscriptionId: UUID, val tariffCode: String)

@Controller
class OrderController(private val service: OrderService) {

	@QueryMapping
	fun order(@Argument id: UUID, @AuthenticationPrincipal user: Jwt): Order? = service.find(user.userId, id)

	@MutationMapping
	fun orderSubscription(@Argument input: OrderSubscriptionInput, @AuthenticationPrincipal user: Jwt): Order =
		service.orderSubscription(user.userId, input.requestId, input.tariffCode)

	@MutationMapping
	fun changeTariff(@Argument input: ChangeTariffInput, @AuthenticationPrincipal user: Jwt): Order =
		service.changeTariff(user.userId, input.requestId, input.subscriptionId, input.tariffCode)

	@GraphQlExceptionHandler
	fun handle(e: OrderRefusedException, env: DataFetchingEnvironment): GraphQLError =
		GraphqlErrorBuilder.newError(env)
			.errorType(ErrorType.BAD_REQUEST)
			.message(e.message ?: e.code)
			.extensions(mapOf("code" to e.code))
			.build()
}
