package rbn.core

/**
 * Keeps items for [maxAgeMillis] after they were added, and never more than [maxSize] of them.
 * Times must come from a clock that does not go backwards.
 */
class RecentBuffer<T>(private val maxAgeMillis: Long, private val maxSize: Int) {
    private class Entry<T>(val addedAt: Long, val item: T)

    private val entries = ArrayDeque<Entry<T>>()

    fun add(item: T, now: Long) {
        entries.addLast(Entry(now, item))
        if (entries.size > maxSize) entries.removeFirst()
        expire(now)
    }

    /** The items still kept at [now], oldest first. */
    fun items(now: Long): List<T> {
        expire(now)
        return entries.map { it.item }
    }

    private fun expire(now: Long) {
        while (entries.isNotEmpty() && now - entries.first().addedAt > maxAgeMillis) entries.removeFirst()
    }
}
