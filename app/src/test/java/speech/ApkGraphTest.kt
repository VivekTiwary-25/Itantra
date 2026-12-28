package speech

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApkGraphTest {
    private fun entry(key: String, value: String) = byteArrayOf(0x0A, key.length.toByte()) + key.toByteArray() + byteArrayOf(0x12, value.length.toByte()) + value.toByteArray()
    private fun matrix(file: String, at: String) = byteArrayOf(0x6A, 1) + entry("location", file) + byteArrayOf(0x6A, 2) + entry("offset", at) + byteArrayOf(0x6A, 3) + entry("length", "4096")
    private val head = "graph \n offset location ".toByteArray()

    @Test fun `every matrix points into the app`() {
        val graph = head + matrix("4bit.bin", "000000000000") + head + matrix("4bit.bin", "000325816320")
        val right = head + matrix("base.apk", "000700001234") + head + matrix("base.apk", "001025817554")
        assertArrayEquals(right, ApkGraph.pointedAt(graph, 700_001_234))
    }

    @Test fun `the graph itself is not changed`() {
        val graph = head + matrix("4bit.bin", "000000000100")
        val before = graph.copyOf()
        ApkGraph.pointedAt(graph, 5)
        assertArrayEquals(before, graph)
    }

    @Test fun `a graph that was not made for this is refused`() {
        assertNull("no weights outside", ApkGraph.pointedAt(head, 5))
        assertNull("another file", ApkGraph.pointedAt(matrix("other.b8", "000000000000"), 5))
        assertNull("places without twelve digits", ApkGraph.pointedAt(matrix("4bit.bin", "4096"), 5))
        assertNull("one of two", ApkGraph.pointedAt(matrix("4bit.bin", "000000000000") + matrix("4bit.bin", "4096"), 5))
        assertNull("not a number", ApkGraph.pointedAt(matrix("4bit.bin", "00000000000x"), 5))
        assertNull("no place", ApkGraph.pointedAt(matrix("4bit.bin", "000000000000"), -1))
        assertNull("cut off", ApkGraph.pointedAt(matrix("4bit.bin", "000000000000").copyOf(30), 5))
    }

    @Test fun `both names have the same length`() = assertEquals(ApkGraph.APK.length, ApkGraph.WEIGHTS.length)
}
