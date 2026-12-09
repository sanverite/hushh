package app.hushh.mesh

import kotlin.experimental.ExperimentalNativeApi

/** Kotlin/Native has no comparable heap figure; the caps are checked on Android. */
actual fun heapUsedBytes(): Long? = null

/** Test binaries are debug builds, about 8× slower than the app's: their times are only reported. */
@OptIn(ExperimentalNativeApi::class)
actual val timesLikeRelease = !Platform.isDebugBinary
