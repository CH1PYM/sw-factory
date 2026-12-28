package cz.example.customer_service

import org.springframework.boot.graphql.autoconfigure.GraphQlSourceBuilderCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.graphql.data.federation.FederationSchemaFactory

@Configuration
class FederationConfig {

	@Bean
	fun federationSchemaFactory() = FederationSchemaFactory()

	/** Doplní do schématu `_entities` a `_service`, přes které se gateway ptá služby. */
	@Bean
	fun federationCustomizer(factory: FederationSchemaFactory) =
		GraphQlSourceBuilderCustomizer { it.schemaFactory(factory::createGraphQLSchema) }
}
