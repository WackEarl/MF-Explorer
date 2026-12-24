/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.util.Base64
import java.util.Properties

/**
 * Pins how the SFTP host key store remembers one fingerprint per host and key type, so that the
 * client can prefer the known key type and a type change on the server is not mistaken for a
 * changed key.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HostKeysTest {
    private val host = "sftp.example.test"
    private val port = 22
    private val ed25519 = "ssh-ed25519"
    private val ecdsa = "ecdsa-sha2-nistp256"
    private val rsa = "ssh-rsa"

    @Before
    fun setUp() {
        // HostKeys reads application.filesDir; install the Robolectric application like the edit tests.
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        HostKeys.replaceText(null)
    }

    @After
    fun tearDown() {
        HostKeys.replaceText(null)
    }

    // The JDK has no portable Ed25519 key here, so EC P-256 stands in for the stored type and RSA
    // for a different one; the store only sees the type name that SSHJ derives from the key.
    private fun ecKey(): PublicKey =
        KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair().public

    private fun rsaKey(): PublicKey =
        KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().public

    private fun fingerprint(key: PublicKey): String =
        Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(key.encoded))

    private fun storedProperties(): Properties =
        Properties().apply { load(HostKeys.exportText().orEmpty().reader()) }

    @Test
    fun firstContactTrustsTheKeyAndRemembersItsType() {
        val key = ecKey()

        assertTrue(HostKeys.verify(host, port, key))

        assertEquals(listOf(ecdsa), HostKeys.findExistingAlgorithms(host, port))
        assertTrue(HostKeys.verify(host, port, key))
    }

    @Test
    fun anotherKeyOfTheSameTypeIsRejected() {
        assertTrue(HostKeys.verify(host, port, ecKey()))

        assertFalse(HostKeys.verify(host, port, ecKey()))
    }

    @Test
    fun aKeyOfAnotherTypeForAKnownHostIsRejected() {
        assertTrue(HostKeys.verify(host, port, ecKey()))

        assertFalse(HostKeys.verify(host, port, rsaKey()))
        assertEquals(listOf(ecdsa), HostKeys.findExistingAlgorithms(host, port))
    }

    @Test
    fun findExistingAlgorithmsListsTheStoredTypes() {
        assertEquals(emptyList<String>(), HostKeys.findExistingAlgorithms(host, port))
        assertTrue(HostKeys.verify(host, port, rsaKey()))

        assertEquals(listOf(rsa), HostKeys.findExistingAlgorithms(host, port))
        assertEquals(emptyList<String>(), HostKeys.findExistingAlgorithms(host, 2222))
        assertEquals(emptyList<String>(), HostKeys.findExistingAlgorithms("other.example.test", port))
    }

    @Test
    fun anEntryWithoutATypeIsMigratedWhenTheFingerprintMatches() {
        val key = ecKey()
        HostKeys.replaceText("sftp.example.test\\:22=${fingerprint(key)}\n")

        assertTrue(HostKeys.verify(host, port, key))

        assertEquals(listOf(ecdsa), HostKeys.findExistingAlgorithms(host, port))
        assertFalse(storedProperties().containsKey("$host:$port"))
        assertTrue(HostKeys.verify(host, port, key))
        assertFalse(HostKeys.verify(host, port, ecKey()))
    }

    @Test
    fun anEntryWithoutATypeIsRejectedWhenTheFingerprintDiffers() {
        val text = "sftp.example.test\\:22=${fingerprint(ecKey())}\n"
        HostKeys.replaceText(text)

        assertFalse(HostKeys.verify(host, port, ecKey()))

        assertEquals(text, HostKeys.exportText())
        assertEquals(emptyList<String>(), HostKeys.findExistingAlgorithms(host, port))
    }

    @Test
    fun forgetRemovesEveryTypeOfTheHostOnly() {
        assertTrue(HostKeys.verify(host, port, ecKey()))
        assertTrue(HostKeys.verify(host, 2222, rsaKey()))
        HostKeys.replaceText(
            HostKeys.exportText() + "sftp.example.test\\:22\\#$ed25519=AAAA\n" +
                "sftp.example.test\\:22=BBBB\n"
        )
        assertEquals(setOf(ecdsa, ed25519), HostKeys.findExistingAlgorithms(host, port).toSet())

        HostKeys.forget(host, port)

        assertEquals(emptyList<String>(), HostKeys.findExistingAlgorithms(host, port))
        assertEquals(listOf(rsa), HostKeys.findExistingAlgorithms(host, 2222))
        assertTrue(HostKeys.verify(host, port, ecKey()))
    }

    @Test
    fun exportAndReplaceTextKeepTheEntries() {
        val key = ecKey()
        assertTrue(HostKeys.verify(host, port, key))
        val text = HostKeys.exportText()

        HostKeys.replaceText(null)
        assertEquals(emptyList<String>(), HostKeys.findExistingAlgorithms(host, port))
        HostKeys.replaceText(text)

        assertEquals(text, HostKeys.exportText())
        assertEquals(listOf(ecdsa), HostKeys.findExistingAlgorithms(host, port))
        assertTrue(HostKeys.verify(host, port, key))
        assertFalse(HostKeys.verify(host, port, ecKey()))
    }
}
