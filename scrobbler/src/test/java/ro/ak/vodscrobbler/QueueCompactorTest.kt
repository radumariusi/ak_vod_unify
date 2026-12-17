package ro.ak.vodscrobbler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueCompactorTest {
    private fun ev(
        id: String,
        playId: String,
        reason: String,
        pos: Long,
        at: Long,
        fields: Map<String, String> = emptyMap(),
    ) = QueuedEvent(
        id = id,
        pkg = "com.amazon.amazonvideo.livingroom",
        app = "Prime Video",
        reason = reason,
        state = if (reason == "pause") "paused" else "playing",
        positionMs = pos,
        durationMs = 6_000_000L,
        at = at,
        playId = playId,
        estimated = false,
        fields = fields,
    )

    @Test
    fun compactsConsecutiveTicksSamePlayIdWhileKeepingFieldsAndPauses() {
        var queue = emptyList<QueuedEvent>()
        queue = QueueCompactor.append(queue, ev("1", "p1", "tick", 60_000, 100, mapOf("prime_gti" to "g1")))
        queue = QueueCompactor.append(queue, ev("2", "p1", "tick", 120_000, 200, mapOf("title" to "Film")))
        assertEquals(1, queue.size)
        assertEquals("2", queue.single().id)
        assertEquals(120_000L, queue.single().positionMs)
        assertEquals("g1", queue.single().fields["prime_gti"])
        assertEquals("Film", queue.single().fields["title"])

        // Pauza nu este suprascrisă de tick-uri ulterioare și nu dispare.
        queue = QueueCompactor.append(queue, ev("3", "p1", "pause", 180_000, 300))
        queue = QueueCompactor.append(queue, ev("4", "p1", "tick", 240_000, 400))
        assertEquals(listOf("2", "3", "4"), queue.map { it.id })
    }

    @Test
    fun preservesStopAndSeparatePlayIds() {
        var queue = emptyList<QueuedEvent>()
        queue = QueueCompactor.append(queue, ev("1", "p1", "pause", 100_000, 100))
        queue = QueueCompactor.append(queue, ev("2", "p1", "stop", 200_000, 200))
        queue = QueueCompactor.append(queue, ev("3", "p2", "tick", 60_000, 300))
        assertEquals(listOf("1", "2", "3"), queue.map { it.id })
    }

    @Test
    fun appendIgnoresBlankFieldsFromIncomingEventAndPreservesPreviousNonBlankFields() {
        var queue = emptyList<QueuedEvent>()
        queue = QueueCompactor.append(
            queue,
            ev("1", "p1", "tick", 60_000, 100, mapOf("title" to "Film", "prime_gti" to "g1")),
        )
        queue = QueueCompactor.append(
            queue,
            ev("2", "p1", "tick", 120_000, 200, mapOf("title" to "   ", "director" to "Director")),
        )
        assertEquals(1, queue.size)
        assertEquals("Film", queue.single().fields["title"])
        assertEquals("g1", queue.single().fields["prime_gti"])
        assertEquals("Director", queue.single().fields["director"])
    }

    @Test
    fun appendHandlesEmptyFieldsAllWhitespaceAndTrimsAtMaxSize() {
        var queue = emptyList<QueuedEvent>()

        // 1. Append with completely empty fields map
        queue = QueueCompactor.append(queue, ev("1", "p1", "tick", 10_000, 100, emptyMap()))
        assertEquals(1, queue.size)
        assertTrue(queue.single().fields.isEmpty())

        // 2. Incoming tick with fields where values are spaces, tabs, or newlines
        queue = QueueCompactor.append(
            queue,
            ev("2", "p1", "tick", 20_000, 200, mapOf("k1" to "  ", "k2" to "\t\n", "k3" to "valid")),
        )
        assertEquals(1, queue.size)
        assertEquals(1, queue.single().fields.size)
        assertEquals("valid", queue.single().fields["k3"])

        // 3. Max size trimming: append 25 distinct playId events with maxSize = 10
        var cappedQueue = emptyList<QueuedEvent>()
        for (i in 1..25) {
            cappedQueue = QueueCompactor.append(
                cappedQueue,
                ev("id_$i", "play_$i", "tick", i * 1000L, i * 100L),
                maxSize = 10,
            )
        }
        assertEquals(10, cappedQueue.size)
        // Kept the most recent 10 (ids 16 through 25)
        assertEquals((16..25).map { "id_$it" }, cappedQueue.map { it.id })
    }
}
