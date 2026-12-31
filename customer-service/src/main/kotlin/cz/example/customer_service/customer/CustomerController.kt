package cz.example.customer_service.customer

import cz.example.customer_service.currentUserId
import cz.example.customer_service.userId
import graphql.GraphQLError
import graphql.GraphqlErrorBuilder
import graphql.schema.DataFetchingEnvironment
import jakarta.validation.ConstraintViolationException
import jakarta.validation.Valid
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.graphql.data.federation.EntityMapping
import org.springframework.graphql.data.method.annotation.Argument
import org.springframework.graphql.data.method.annotation.GraphQlExceptionHandler
import org.springframework.graphql.data.method.annotation.MutationMapping
import org.springframework.graphql.data.method.annotation.QueryMapping
import org.springframework.graphql.execution.ErrorType
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.stereotype.Controller
import java.util.UUID

data class RegisterCustomerInput(
	@field:NotBlank @field:Size(max = 100) val firstName: String,
	@field:NotBlank @field:Size(max = 100) val lastName: String,
	@field:Email @field:Size(max = 254) val email: String,
)

@Controller
class CustomerController(private val service: CustomerService) {

	@QueryMapping
	fun me(@AuthenticationPrincipal user: Jwt): Customer? = service.findByUser(user.userId)

	/** Volá gateway, když potřebuje doplnit pole zákazníka známého jen podle ID. */
	@EntityMapping
	fun customer(@Argument id: UUID): Customer? = service.find(id)?.takeIf { it.userId == currentUserId() }

	@MutationMapping
	fun registerCustomer(
		@Argument @Valid input: RegisterCustomerInput,
		@AuthenticationPrincipal user: Jwt,
	): Customer = service.register(user.userId, input.firstName, input.lastName, input.email)

	@GraphQlExceptionHandler
	fun handle(e: EmailAlreadyUsedException, env: DataFetchingEnvironment): GraphQLError =
		badRequest(env, "EMAIL_ALREADY_USED", e.message)

	@GraphQlExceptionHandler
	fun handle(e: CustomerAlreadyExistsException, env: DataFetchingEnvironment): GraphQLError =
		badRequest(env, "CUSTOMER_ALREADY_EXISTS", e.message)

	@GraphQlExceptionHandler
	fun handle(e: ConstraintViolationException, env: DataFetchingEnvironment): GraphQLError =
		badRequest(env, "VALIDATION_FAILED", e.message)

	private fun badRequest(env: DataFetchingEnvironment, code: String, message: String?): GraphQLError =
		GraphqlErrorBuilder.newError(env)
			.errorType(ErrorType.BAD_REQUEST)
			.message(message ?: code)
			.extensions(mapOf("code" to code))
			.build()
}
