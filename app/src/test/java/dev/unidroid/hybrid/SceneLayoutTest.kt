package dev.unidroid.hybrid

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SceneLayoutTest {
    private fun layout(): ByteArray {
        val b = ByteBuffer.allocate(164).order(ByteOrder.LITTLE_ENDIAN)
        b.put("USH1".toByteArray()).putInt(22).putInt(2)
        for (id in listOf(150, 142)) {
            b.putInt(id).putInt(68).putInt(id).put(0).putShort(0).put(ByteArray(16))
                .putInt(1).putInt(1).put(ByteArray(32)).put(0).putInt(0)
        }
        return b.array()
    }
    @Test fun validLayoutAndMalformedBounds() {
        val data = layout(); assertEquals(22, SceneLayout.parse(data).format)
        assertThrows(IllegalArgumentException::class.java) { SceneLayout.parse(data.copyOf(data.size - 1)) }
        assertThrows(IllegalArgumentException::class.java) { SceneLayout.parse(data + byteArrayOf(0)) }
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putInt(20 + 23, Int.MAX_VALUE)
        assertThrows(IllegalArgumentException::class.java) { SceneLayout.parse(data) }
    }
}
