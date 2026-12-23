package io.github.norbertque.pixeltone.playback

import kotlin.random.Random

/*
 * Shuffling, by Windows' rules (`pp-engine` queue.rs): the queue is always in the order it
 * plays. Shuffling moves its tracks (the one that plays leads, everything else follows in random
 * order) and remembers the original order, which turning shuffle off brings back.
 */

/** The shuffled order of [count] tracks: their indices, [first] (the one that plays) leading. */
fun shuffledOrder(count: Int, first: Int, random: Random = Random): List<Int> {
    val rest = (0 until count).filterTo(ArrayList(count)) { it != first }
    rest.shuffle(random)
    if (first in 0 until count) rest.add(0, first)
    return rest
}

/**
 * How to put the shuffled [queue] back in its [original] order: the queue's indices in that order.
 * What was added since keeps its place behind the track it follows (Play next), or at the end.
 */
fun <T> unshuffledOrder(queue: List<T>, original: List<T>): List<Int> {
    // The same track can be in the queue more than once: each one takes a place of its own.
    val places = HashMap<T, ArrayDeque<Int>>()
    original.forEachIndexed { place, track -> places.getOrPut(track) { ArrayDeque() } += place }
    val placeOf = queue.map { places[it]?.removeFirstOrNull() }
    val end = placeOf.indexOfLast { it != null } + 1
    val followers = HashMap<Int?, ArrayList<Int>>()
    var before: Int? = null
    for (i in 0 until end) {
        if (placeOf[i] != null) before = i else followers.getOrPut(before) { ArrayList() } += i
    }
    val order = ArrayList<Int>(queue.size)
    order += followers[null].orEmpty()
    for (i in (0 until end).filter { placeOf[it] != null }.sortedBy { placeOf[it] }) {
        order += i
        order += followers[i].orEmpty()
    }
    order += end until queue.size
    return order
}
