package io.github.usernamealreadytakensht.messagesapp.p2p.bluetooth

import io.github.usernamealreadytakensht.messagesapp.p2p.Keys
import io.github.usernamealreadytakensht.messagesapp.p2p.bluetooth.BluetoothTransport.Beacon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BeaconTest {
    private val id = Keys.fingerprint(Keys.generate().publicKey)

    @Test
    fun `a beacon survives the air and fits a scan response`() {
        val encoded = Beacon(id, "Pixel", 0x00C1).encode()

        // A scan response holds 31 bytes, 4 of which frame the manufacturer data.
        assertTrue(encoded.size <= 27)
        assertEquals(Beacon(id, "Pixel", 0x00C1), Beacon.decode(encoded))
    }

    @Test
    fun `a long name is cut on a character boundary`() {
        val encoded = Beacon(id, "Téléphone d'Éloïse", 0x0081).encode()

        assertTrue(encoded.size <= 27)
        assertEquals("Téléph", Beacon.decode(encoded)?.name)
    }

    @Test
    fun `an empty name falls back on the id, and junk is ignored`() {
        assertEquals(id.take(8), Beacon.decode(Beacon(id, "", 0x0081).encode())?.name)
        assertNull(Beacon.decode(byteArrayOf(1, 2, 3)))
        assertNull(Beacon.decode(ByteArray(27) { 9 }))
    }
}
