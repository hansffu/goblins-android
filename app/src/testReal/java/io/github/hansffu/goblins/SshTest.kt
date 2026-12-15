@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package io.github.hansffu.goblins

import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSchException
import io.github.hansffu.goblins.domain.ConnectionFailure
import java.net.SocketException
import java.net.SocketTimeoutException
import java.security.interfaces.RSAPublicKey
import io.github.hansffu.goblins.domain.Connection
import java.io.DataInputStream
import java.security.*
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest

class SshTest {
    private val bytes = byteArrayOf(0, 0, 0, 11) + "ssh-ed25519".toByteArray() +
        byteArrayOf(0, 0, 0, 32) + ByteArray(32)
    private val expected = "SHA256:kmYcvdi2GkPeWxB6XLjrZB8JHsy2Hm8luHMFp9GMvqk"

    @Test fun pinMustBeExplicitAndExact() {
        val pin = Pin("")
        assertEquals(HostKeyRepository.CHANGED, pin.check("test", bytes))
        val fingerprint = assertIs<Connection.Verify>(pin.failure).fingerprint
        assertEquals(expected, fingerprint)
        assertEquals(Connection.Verify(expected, "ssh-ed25519"), pin.failure)
        val saved = Pin(fingerprint)
        assertEquals(HostKeyRepository.OK, saved.check("alias", bytes))
        assertEquals(HostKeyRepository.CHANGED, saved.check("test", byteArrayOf(1)))
        assertEquals(Connection.KeyChanged, saved.failure)
    }

    @Test fun onlyVerifiedAuthTimeoutOrRefusalStopsNetworkRetries() {
        val pin = Pin(expected)
        val timeout = JSchException("read", SocketTimeoutException())
        assertNull(signInFailure(pin, timeout, false))
        pin.check("test", bytes)
        assertEquals(Connection.SignInFailed, signInFailure(pin, timeout, false))
        assertEquals(Connection.SignInFailed, signInFailure(pin, SocketException(), true))
        assertEquals(Connection.SignInFailed, signInFailure(pin, JSchException("Auth fail for methods 'publickey'"), false))
        assertNull(signInFailure(pin, SocketException("Connection reset"), false))
        assertNull(signInFailure(pin, JSchException("Welcome! Visit https://example.invalid"), false))
        pin.check("test", byteArrayOf(1))
        assertEquals(Connection.KeyChanged, signInFailure(pin, timeout, true))
    }

    @Test fun execDisconnectRemainsRetryable() {
        val reset = SocketException("reset")
        assertSame(reset, execFailure(reset, -1))
        assertEquals(Connection.NoServer, assertIs<ConnectionFailure>(execFailure(reset, 127)).state)
        val denial = JSchException("failed to send channel request")
        assertEquals(Connection.NoServer, assertIs<ConnectionFailure>(execFailure(denial, -1)).state)
    }

    @Test fun copiedLineUsesOrdinaryPublicKeyAndRetainsRevocationComment() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val public = pair.public as RSAPublicKey
        val line = authorizedKey(public, "goblins-phone-test")
        assertTrue(line.startsWith("ssh-rsa "))
        assertTrue(line.endsWith(" goblins-phone-test"))
        assertFailsWith<IllegalArgumentException> { authorizedKey(public, "goblins-phone-test\nother") }
    }

    @Test fun rsaSignatureUsesSshEncodingAndRejectsSha1() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val key = PhoneKey("test", pair)
        val data = "challenge".toByteArray()
        assertNull(key.getSignature(data, "ssh-rsa"))
        for (bits in listOf(256, 512)) {
            val alg = "rsa-sha2-$bits"
            val signed = DataInputStream(key.getSignature(data, alg)!!.inputStream())
            assertEquals(alg, signed.readNBytes(signed.readInt()).decodeToString())
            val verifier = Signature.getInstance("SHA${bits}withRSA")
            verifier.initVerify(pair.public)
            verifier.update(data)
            assertTrue(verifier.verify(signed.readNBytes(signed.readInt())))
            assertEquals(-1, signed.read())
        }
    }

    @Test fun delayedExitAfterEmptyStdoutIdentifiesMissingServer() = runTest {
        var status = -1
        launch {
            delay(40)
            status = 127
        }
        val failure = assertFailsWith<ConnectionFailure> { checkInitialEof({ status }, { false }) }
        assertEquals(Connection.NoServer, failure.state)
        assertEquals(40L, testScheduler.currentTime)
    }

    @Test fun unconfirmedEofStopsOnClosureOrDeadlineAndRemainsTransportLoss() = runTest {
        checkInitialEof({ -1 }, { testScheduler.currentTime >= 20 })
        assertEquals(20L, testScheduler.currentTime)
        checkInitialEof({ -1 }, { false })
        assertEquals(270L, testScheduler.currentTime)
    }

    @Test fun cancellationInterruptsExitStatusWait() = runTest {
        val reading = async(start = CoroutineStart.UNDISPATCHED) {
            checkInitialEof({ -1 }, { false })
        }
        delay(15)
        reading.cancelAndJoin()
        assertTrue(reading.isCancelled)
        assertEquals(15L, testScheduler.currentTime)
    }
}
