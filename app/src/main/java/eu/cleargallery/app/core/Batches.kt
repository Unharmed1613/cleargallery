package eu.cleargallery.app.core

/** [items] in pieces of at most [size]. Android takes no more than 2000 in one request, to the trash or to write. */
fun <T> batches(items: List<T>, size: Int = 2000): List<List<T>> = items.chunked(size)

private const val DAY_S = 86_400L

/** How many days an item in the trash has left, a started day counting as one. */
fun daysLeft(expiresAtS: Long, nowS: Long): Int =
    ((expiresAtS - nowS).coerceAtLeast(0) + DAY_S - 1).div(DAY_S).toInt()
