package org.jellyfin.androidtv.kinolel

import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.extensions.ticks
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Hörbücher laufen in der Musik-Oberfläche (Lel 31.12.2026: „Das Wiedergabeinterface für Hörbücher soll genauso aussehen
 * wie bei Musik.“). Vor/Zurück springt kapitelweise, ohne Kapitel in Schritten von [SCHRITT].
 */
object Hoerbuch {
	val SCHRITT = 5.minutes
	private val KULANZ = 3.seconds

	@JvmStatic
	fun ist(item: BaseItemDto?) = item?.type == BaseItemKind.AUDIO_BOOK

	/** Anfänge der Kapitel; leer, wenn es keine brauchbaren gibt. */
	fun marken(item: BaseItemDto): List<Duration> =
		item.chapters.orEmpty().map { it.startPositionTicks.ticks }.takeIf { it.size > 1 }.orEmpty()

	/** Index des Kapitels an der Stelle, -1 ohne Kapitel. */
	fun kapitel(marken: List<Duration>, stelle: Duration) = marken.indexOfLast { it <= stelle }

	fun vor(marken: List<Duration>, stelle: Duration, laenge: Duration): Duration? = when {
		marken.isEmpty() -> (stelle + SCHRITT).takeIf { it < laenge }
		else -> marken.firstOrNull { it > stelle }
	}

	/** Kurz nach einem Kapitelanfang ins vorige, sonst an den Anfang des laufenden Kapitels. */
	fun zurueck(marken: List<Duration>, stelle: Duration): Duration = when {
		marken.isEmpty() -> (stelle - SCHRITT).coerceAtLeast(Duration.ZERO)
		else -> marken.lastOrNull { it < stelle - KULANZ } ?: Duration.ZERO
	}

	/** Zeile unter dem Titel: Name des laufenden Kapitels. */
	@JvmStatic
	fun kapitelname(item: BaseItemDto, stelleMs: Long): String {
		val marken = marken(item)
		if (marken.isEmpty()) return ""
		val i = kapitel(marken, (stelleMs * 10_000).ticks)
		val name = item.chapters?.getOrNull(i)?.name.orEmpty()
		return if (name.isEmpty()) "${i + 1} / ${marken.size}" else "$name / ${marken.size}"
	}
}
