package io.github.dragjon.eigentone.data

import org.junit.Assert.assertEquals
import org.junit.Test

class TargetFileTest {
    @Test
    fun readsCommaSeparatedCurveWithHeaderAndComments() {
        val text = """
            # saved target
            frequency, level
            20, 2.0
            100, 1.5
            1000, 0.0
            10000, -2.5
            20000, -4.0
        """.trimIndent()
        val points = TargetFile.parse(text)!!
        assertEquals(5, points.size)
        assertEquals(20.0, points.first().hz, 0.0)
        assertEquals(-4.0, points.last().db, 0.0)
    }

    @Test
    fun readsTabsAndSpaces() {
        val points = TargetFile.parse("20\t1\n100 2\n1000   0\n5000 -1")!!
        assertEquals(listOf(20.0, 100.0, 1000.0, 5000.0), points.map { it.hz })
    }

    @Test
    fun rejectsUnusableFiles() {
        assertEquals(null, TargetFile.parse(""))
        assertEquals(null, TargetFile.parse("frequency,level\n20,1\n100,2"))
        assertEquals(null, TargetFile.parse("hello world\nfoo bar"))
    }
}
