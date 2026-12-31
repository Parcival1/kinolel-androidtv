package org.jellyfin.androidtv.kinolel

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class HoerbuchTests : FunSpec({
	val marken = listOf(Duration.ZERO, 5.minutes, 10.minutes)

	test("mit Kapiteln: vor und zurück") {
		Hoerbuch.vor(marken, 1.minutes, 14.minutes) shouldBe 5.minutes
		Hoerbuch.vor(marken, 5.minutes, 14.minutes) shouldBe 10.minutes
		Hoerbuch.vor(marken, 11.minutes, 14.minutes) shouldBe null
		Hoerbuch.zurueck(marken, 7.minutes) shouldBe 5.minutes
		Hoerbuch.zurueck(marken, 5.minutes + 2.seconds) shouldBe Duration.ZERO
		Hoerbuch.zurueck(marken, 1.seconds) shouldBe Duration.ZERO
		Hoerbuch.kapitel(marken, 5.minutes) shouldBe 1
	}

	test("ohne Kapitel: 5 Minuten") {
		Hoerbuch.vor(emptyList(), 1.minutes, 14.minutes) shouldBe 6.minutes
		Hoerbuch.vor(emptyList(), 12.minutes, 14.minutes) shouldBe null
		Hoerbuch.zurueck(emptyList(), 2.minutes) shouldBe Duration.ZERO
		Hoerbuch.kapitel(emptyList(), 2.minutes) shouldBe -1
	}
})
