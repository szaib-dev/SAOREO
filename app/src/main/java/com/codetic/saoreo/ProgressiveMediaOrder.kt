package com.codetic.saoreo

/** Group by first chronological occurrence; order authenticated album slots, not transfer arrival. */
internal fun progressiveMediaOrder(messages: List<PairedMessage>): List<PairedMessage> {
    val unique = messages.distinctBy { it.outgoing to it.id }
    val grouped = unique.filter { it.attachment?.album != null }.groupBy { it.outgoing to it.attachment?.album }
    val seen = mutableSetOf<Pair<Boolean, String?>>()
    return buildList {
        for (message in unique) {
            val album = message.attachment?.album
            if (album == null) add(message)
            else if (seen.add(message.outgoing to album)) addAll(
                grouped[message.outgoing to album].orEmpty().sortedWith(compareBy({ it.attachment?.albumIndex ?: Int.MAX_VALUE }, { it.time }))
            )
        }
    }
}
