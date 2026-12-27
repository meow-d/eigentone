package io.github.dragjon.eigentone.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ResultCsvTest {
    @Test
    fun readsRawColumnFromAutoEqResult() {
        val text = """
            frequency,raw,smoothed,error,target
            20.00,-2.50,-2.40,-1.20,1.30
            100.00,-1.00,-1.00,-0.50,0.50
            1000.00,0.00,0.00,0.00,0.00
            10000.00,2.00,2.00,-3.00,5.00
        """.trimIndent()
        val points = ResultCsv.parse(text)!!
        assertEquals(4, points.size)
        assertEquals(-2.5, points.first().db, 0.0)
    }

    @Test
    fun rejectsFilesWithoutRawColumn() {
        assertEquals(null, ResultCsv.parse("frequency,target\n20,1\n100,2"))
    }
}
