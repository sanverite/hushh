package app.hushh.mesh

actual fun heapUsedBytes(): Long? {
    val runtime = Runtime.getRuntime()
    repeat(3) { System.gc() }
    return runtime.totalMemory() - runtime.freeMemory()
}

/** The JIT and ART compile the core as a release build would. */
actual val timesLikeRelease = true
