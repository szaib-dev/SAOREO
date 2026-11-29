package com.codetic.saoreo

/** The last row is a bottom sentinel; the preceding message may be partly visible. */
internal fun chatNearBottom(count: Int, lastIndex: Int, lastEnd: Int, viewportEnd: Int, tolerance: Int): Boolean =
    count > 0 && lastIndex >= count - 2 && lastEnd - viewportEnd <= tolerance
