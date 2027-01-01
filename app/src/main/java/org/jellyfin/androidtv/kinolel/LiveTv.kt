package org.jellyfin.androidtv.kinolel

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.liveTvApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.ItemSortBy
import org.jellyfin.sdk.model.api.PlaystateCommand
import java.time.Duration
import java.time.LocalDateTime
import java.util.UUID

/**
 * Live-TV: freie Sender, die der Server anbietet. Eigene Senderseite ([LiveSeiteFragment]) und eigener kleiner Player
 * ([LiveSpielerFragment]) wie in der Samsung-App (Lel 01.01.2027), der Player für Filme bleibt unberührt.
 */
object LiveTv {
	private const val VORSCHAU_STUNDEN = 6L
	private const val PROGRAMM_GILT_S = 60L
	private const val PROGRAMM_LIMIT = 400

	/** Zuletzt gesehener Sender: die Senderseite setzt den Fokus nach dem Player wieder dorthin. */
	var zuletzt: UUID? = null

	/** Laufender Live-Player für die Fernsteuerung vom Server; null, wenn keiner läuft. */
	var fernsteuerung: ((PlaystateCommand) -> Unit)? = null

	private var programm: Map<UUID, List<BaseItemDto>> = emptyMap()
	private var programmStand: LocalDateTime? = null

	suspend fun sender(api: ApiClient): List<BaseItemDto> = withContext(Dispatchers.IO) {
		api.liveTvApi.getLiveTvChannels(
			sortBy = setOf(ItemSortBy.SORT_NAME),
			enableImages = false,
			enableUserData = false,
			addCurrentProgram = false,
		).content.items.sortedBy { it.nummer.toIntOrNull() ?: Int.MAX_VALUE }
	}

	/** Je Sender die laufende und die nächsten Sendungen; höchstens einmal je Minute vom Server. */
	suspend fun programm(api: ApiClient): Map<UUID, List<BaseItemDto>> {
		val jetzt = LocalDateTime.now()
		if (programmStand?.isAfter(jetzt.minusSeconds(PROGRAMM_GILT_S)) == true) return programm
		val neu = withContext(Dispatchers.IO) {
			api.liveTvApi.getLiveTvPrograms(
				minEndDate = jetzt,
				maxStartDate = jetzt.plusHours(VORSCHAU_STUNDEN),
				sortBy = setOf(ItemSortBy.START_DATE),
				enableImages = false,
				enableUserData = false,
				limit = PROGRAMM_LIMIT,
			).content.items
		}.filter { it.channelId != null }.groupBy { it.channelId!! }
		programm = neu
		programmStand = jetzt
		return neu
	}

	fun laufende(sendungen: List<BaseItemDto>?): BaseItemDto? {
		val jetzt = LocalDateTime.now()
		return sendungen?.firstOrNull { it.startDate?.isAfter(jetzt) == false && it.endDate?.isAfter(jetzt) == true }
	}

	fun naechste(sendungen: List<BaseItemDto>?): BaseItemDto? {
		val jetzt = LocalDateTime.now()
		return sendungen?.firstOrNull { it.startDate?.isAfter(jetzt) == true }
	}

	/** Wie weit die Sendung ist, 0..1 */
	fun anteil(sendung: BaseItemDto?): Float {
		val von = sendung?.startDate ?: return 0f
		val bis = sendung.endDate ?: return 0f
		val ganz = Duration.between(von, bis).seconds
		return if (ganz <= 0) 0f else (Duration.between(von, LocalDateTime.now()).seconds.toFloat() / ganz).coerceIn(0f, 1f)
	}
}

val BaseItemDto.nummer: String get() = channelNumber ?: number.orEmpty()
