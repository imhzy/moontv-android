package tv.moon.redmi

internal data class BufferTarget(val refillSeconds: Int, val maxSeconds: Int, val targetMiB: Int)

internal enum class BufferMode(val label: String) {
    AGGRESSIVE("激进"), BALANCED("均衡"), ORIGINAL("原有");

    fun target(live: Boolean, economy: Boolean, heapMiB: Int): BufferTarget {
        val originalMiB = if (economy) 22 else 48
        if (live) return BufferTarget(4, 12, originalMiB)
        // Leave room for the UI, artwork and other allocations on small heaps.
        val budget = (heapMiB * 3 / 8).coerceAtLeast(1)
        return when (this) {
            AGGRESSIVE -> BufferTarget(120, 180, minOf(96, budget))
            BALANCED -> BufferTarget(45, 90, minOf(48, budget))
            ORIGINAL -> BufferTarget(10, if (economy) 24 else 40, originalMiB)
        }
    }

    companion object {
        fun from(value: String?) = entries.find { it.name == value } ?: AGGRESSIVE
    }
}
