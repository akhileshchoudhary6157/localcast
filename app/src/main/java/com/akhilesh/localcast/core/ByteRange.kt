package com.akhilesh.localcast.core

/** An inclusive byte range, as in the HTTP Range header. */
data class ByteRange(val start: Long, val end: Long) {
    val length: Long get() = end - start + 1

    sealed interface Result
    data object Whole : Result
    data object Unsatisfiable : Result
    data class Part(val range: ByteRange) : Result

    companion object {
        private val PATTERN = Regex("""bytes=(\d*)-(\d*)""")

        fun parse(header: String?, size: Long): Result {
            // Anything we don't understand (including several ranges at once) gets the whole file.
            val match = header?.let { PATTERN.matchEntire(it.trim()) } ?: return Whole
            val from = match.groupValues[1].toLongOrNull()
            val to = match.groupValues[2].toLongOrNull()
            return when {
                from == null && to == null -> Whole
                from == null -> {
                    if (to == 0L || size == 0L) Unsatisfiable
                    else Part(ByteRange(maxOf(0, size - to!!), size - 1))
                }
                from >= size -> Unsatisfiable
                to != null && to < from -> Whole
                else -> Part(ByteRange(from, minOf(to ?: (size - 1), size - 1)))
            }
        }
    }
}
