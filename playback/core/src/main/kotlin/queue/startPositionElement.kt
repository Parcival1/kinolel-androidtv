package org.jellyfin.playback.core.queue

import org.jellyfin.playback.core.element.ElementKey
import org.jellyfin.playback.core.element.element
import kotlin.time.Duration

private val startPositionKey = ElementKey<Duration>("StartPosition")

/**
 * KinoLel: Stelle, an der die Wiedergabe dieses Eintrags beginnt (Weiterhören bei Hörbüchern). Gilt nur beim ersten Start.
 */
var QueueEntry.startPosition by element(startPositionKey)
