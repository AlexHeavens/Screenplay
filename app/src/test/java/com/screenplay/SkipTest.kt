/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package com.screenplay

import org.junit.Assert.assertEquals
import org.junit.Test

class SkipTest {
    private val book = List(5) { Segment(it * 10_000L, (it + 1) * 10_000L, "p$it") }

    @Test fun theStepIsFifteenSeconds() {
        assertEquals(15_000L, SKIP_MS)
    }

    @Test fun landsOnTheStartOfTheParagraphHoldingTheMomentFifteenSecondsEarlier() {
        assertEquals(10_000L, rewoundTo(book, 25_000)) // 10 s is the start of its paragraph
        assertEquals(10_000L, rewoundTo(book, 34_000)) // 19 s is inside the paragraph that starts at 10 s
        assertEquals(30_000L, rewoundTo(book, 49_999)) // 34.999 s
    }

    @Test fun fromTheStartOfAParagraphItGoesToAnEarlierOne() {
        assertEquals(10_000L, rewoundTo(book, 30_000))
    }

    @Test fun stopsAtTheStartOfTheAudio() {
        assertEquals(0L, rewoundTo(book, 5_000))
        assertEquals(0L, rewoundTo(book, 0))
    }

    @Test fun aBookWithoutAParagraphStaysAtZero() {
        assertEquals(0L, rewoundTo(emptyList(), 60_000))
        assertEquals(60_000L, forwardedTo(emptyList(), 60_000))
    }

    @Test fun forwardLandsOnTheStartOfTheParagraphHoldingTheMomentFifteenSecondsLater() {
        assertEquals(30_000L, forwardedTo(book, 15_000)) // 30 s is the start of its paragraph
        assertEquals(30_000L, forwardedTo(book, 19_000)) // 34 s is inside the paragraph that starts at 30 s
    }

    @Test fun forwardLeavesALongParagraphEvenWhenFifteenSecondsStaysInsideIt() {
        val long = listOf(Segment(0, 60_000, "long"), Segment(60_000, 70_000, "next"))
        assertEquals(60_000L, forwardedTo(long, 10_000))
        assertEquals(60_000L, forwardedTo(long, 0))
    }

    @Test fun forwardInTheLastParagraphStaysWhereItIs() {
        assertEquals(41_000L, forwardedTo(book, 41_000))
        assertEquals(40_000L, forwardedTo(book, 40_000))
    }
}
