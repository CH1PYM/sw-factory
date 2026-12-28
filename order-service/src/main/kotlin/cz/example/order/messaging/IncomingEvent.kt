package cz.example.order.messaging

import tools.jackson.databind.JsonNode
import java.util.UUID

/** Obálka přijaté události. Neznámá pole se ignorují, takže odesílatel smí přidávat nová. */
data class IncomingEvent(val eventId: UUID, val type: String, val version: Int, val data: JsonNode)
