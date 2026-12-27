package org.percin.p2ps.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** 24×24 çizgi simgeler. Renk, `Icon` bileşeninin `tint` değerinden gelir. */
internal object P2PIcons {
    val Send = stroke("send", "M12 19V5M5 12l7-7 7 7")
    val Receive = stroke("receive", "M12 5v14M5 12l7 7 7-7")
    val Settings = stroke("settings", "M4 7h9M19 7h1M4 17h1M11 17h9M16 4.5v5M8 14.5v5")
    val File = stroke("file", "M14 3H7a2 2 0 0 0 -2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2 -2V8zM14 3v5h5")
    val Files = stroke("files", "M16 3h-6a2 2 0 0 0 -2 2v10a2 2 0 0 0 2 2h8a2 2 0 0 0 2 -2V7zM16 3v4h4M4 8v11a2 2 0 0 0 2 2h9")
    val Folder = stroke("folder", "M3 7a2 2 0 0 1 2 -2h4l2 2.5h8a2 2 0 0 1 2 2V17a2 2 0 0 1 -2 2H5a2 2 0 0 1 -2 -2z")
    val Close = stroke("close", "M6 6l12 12M18 6L6 18")
    val Check = stroke("check", "M5 12.5l4.5 4.5L19 7")
    val Refresh = stroke("refresh", "M20 11a8 8 0 1 0 -2.3 6.3M20 5v6h-6")
    val ChevronDown = stroke("chevron", "M6 9l6 6 6-6")
    val Computer = stroke("computer", "M4 5h16v11H4zM9 20h6M12 16v4")
    val Phone = stroke("phone", "M8 3h8a1 1 0 0 1 1 1v16a1 1 0 0 1 -1 1H8a1 1 0 0 1 -1 -1V4a1 1 0 0 1 1 -1zM11 18h2")
    val Inbox = stroke("inbox", "M12 3v10M8 9.5l4 4 4-4M4 14v3a3 3 0 0 0 3 3h10a3 3 0 0 0 3 -3v-3")

    private fun stroke(name: String, path: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(
            pathData = addPathNodes(path),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ).build()
}
