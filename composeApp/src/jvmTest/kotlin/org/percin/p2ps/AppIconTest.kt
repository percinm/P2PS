package org.percin.p2ps

import kotlin.test.Test
import kotlin.test.assertEquals

class AppIconTest {
    @Test
    fun windowIconLoads() {
        assertEquals(256f, loadAppIcon().intrinsicSize.width)
    }
}
