package cz.example.order.subscription

import jakarta.persistence.Entity
import jakarta.persistence.Id
import org.springframework.data.jpa.repository.JpaRepository
import java.math.BigDecimal

@Entity
class Tariff(
	@Id val code: String,
	val name: String,
	val monthlyPriceCzk: BigDecimal,
	val dataLimitMb: Int,
)

interface TariffRepository : JpaRepository<Tariff, String>
