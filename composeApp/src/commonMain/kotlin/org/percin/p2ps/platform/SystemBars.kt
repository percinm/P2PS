package org.percin.p2ps.platform

import androidx.compose.runtime.Composable

/** Durum / gezinme çubuğu simgelerini uygulamanın temasına uydurur (yalnızca Android). */
@Composable
expect fun SystemBarsAppearance(dark: Boolean)
