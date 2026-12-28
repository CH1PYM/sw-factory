package cz.example.usage

import org.springframework.graphql.data.federation.EntityMapping
import org.springframework.graphql.data.method.annotation.Argument
import org.springframework.stereotype.Controller
import java.util.UUID

data class MobileSubscription(val id: UUID, val usage: Usage)

data class Usage(val usedMb: Int, val limitMb: Int) {
	val remainingMb: Int get() = (limitMb - usedMb).coerceAtLeast(0)
}

@Controller
class UsageController(private val store: UsageStore) {

	/** Gateway pošle všechny služby najednou, takže stačí jeden dotaz do databáze. */
	@EntityMapping
	fun mobileSubscription(@Argument idList: List<UUID>): List<MobileSubscription?> {
		val found = store.currentMonth(idList, currentUserId()).associateBy { it.subscriptionId }
		return idList.map { id -> found[id]?.let { MobileSubscription(id, Usage((it.usedKb / 1024).toInt(), it.limitMb)) } }
	}
}
