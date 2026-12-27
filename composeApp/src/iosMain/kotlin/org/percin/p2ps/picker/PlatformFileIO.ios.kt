package org.percin.p2ps.picker

import okio.Source

actual fun openFileSource(file: PickedFile, offset: Long): Source = openPathSource(file, offset)

actual fun refreshPickedFile(file: PickedFile): PickedFile = refreshFromPath(file)
