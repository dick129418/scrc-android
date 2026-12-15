package com.scrc.android

import org.junit.Assert.assertEquals
import org.junit.Test

class WirelessPeerTest {
    private fun peer(name: String, host: String, pair: Int = 0, connect: Int = 0) =
        WirelessPeer(name, host, pair, connect)

    @Test
    fun emptyCodeUsesTheOnlyConnectPort() {
        val only = peer("a", "10.0.0.2", connect = 37123)
        assertEquals(only, pickWirelessPeer(listOf(only), ""))
    }

    @Test
    fun codeUsesThePairingPhone() {
        val pairing = peer("a", "10.0.0.2", pair = 41000, connect = 37123)
        val other = peer("b", "10.0.0.3", connect = 38000)
        assertEquals(pairing, pickWirelessPeer(listOf(other, pairing), "123456"))
    }

    @Test
    fun twoPhonesNeedOneWirelessScreen() {
        val peers = listOf(
            peer("a", "10.0.0.2", connect = 1),
            peer("b", "10.0.0.3", connect = 2),
        )
        val message = runCatching { pickWirelessPeer(peers, "") }.exceptionOrNull()?.message.orEmpty()
        assertEquals(true, message.contains("多台"))
    }

    @Test
    fun pairingWindowWithoutCodeAsksForDigits() {
        val message = runCatching {
            pickWirelessPeer(listOf(peer("a", "10.0.0.2", pair = 9)), "")
        }.exceptionOrNull()?.message.orEmpty()
        assertEquals(true, message.contains("配对码"))
    }
}
