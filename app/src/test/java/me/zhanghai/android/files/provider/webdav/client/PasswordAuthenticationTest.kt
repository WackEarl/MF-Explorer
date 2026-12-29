/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav.client

import okhttp3.Interceptor
import okhttp3.Protocol as HttpProtocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
class PasswordAuthenticationTest {
    private data class Case(
        val name: String,
        val server: Authority,
        val requestUrl: String,
        val expectPassword: Boolean
    )

    private fun authority(protocol: Protocol, host: String, port: Int = protocol.defaultPort) =
        Authority(protocol, host, port, "user")

    private val cases = listOf(
        Case("same host, port and scheme",
            authority(Protocol.DAVS, "a.example.com"), "https://a.example.com/", true),
        Case("host in other case",
            authority(Protocol.DAVS, "A.Example.COM"), "https://a.example.com/", true),
        Case("same custom port",
            authority(Protocol.DAV, "a.example.com", 8080), "http://a.example.com:8080/", true),
        Case("IPv6 exactly equal",
            authority(Protocol.DAV, "[2001:db8::1]"), "http://[2001:db8::1]/", true),
        Case("upgrade to https",
            authority(Protocol.DAV, "a.example.com"), "https://a.example.com/", true),
        Case("other host",
            authority(Protocol.DAVS, "a.example.com"), "https://b.example.com/", false),
        Case("other host under two-label public suffix",
            authority(Protocol.DAVS, "x.co.uk"), "https://y.co.uk/", false),
        Case("other port",
            authority(Protocol.DAVS, "a.example.com"), "https://a.example.com:8443/", false),
        Case("downgrade to http",
            authority(Protocol.DAVS, "a.example.com"), "http://a.example.com/", false),
        Case("upgrade to other port",
            authority(Protocol.DAV, "a.example.com"), "https://a.example.com:8443/", false),
        Case("upgrade from custom port",
            authority(Protocol.DAV, "a.example.com", 8080), "https://a.example.com/", false),
        Case("upgrade to other host",
            authority(Protocol.DAV, "a.example.com"), "https://b.example.com/", false),
        Case("IPv4 with same last two octets",
            authority(Protocol.DAV, "192.168.1.10"), "http://10.0.1.10/", false)
    )

    @Test
    fun passwordIsSentOnAuthenticationOnlyToTheServer() {
        // Collect all mismatches so that one run names every failing case.
        val failures = cases.mapNotNull { case ->
            val interceptor = createInterceptor(case.server)
            val actual = interceptor.authenticate(null, unauthorized(case.requestUrl))
                ?.header("Authorization")
            val expected = if (case.expectPassword) BASIC else null
            "${case.name}: expected $expected but was $actual".takeIf { actual != expected }
        }
        assertEquals(emptyList<String>(), failures)
    }

    @Test
    fun passwordIsSentAheadOnlyToTheServer() {
        val failures = cases.mapNotNull { case ->
            val interceptor = createInterceptor(case.server)
            // Over HTTP, the handler sends ahead only after the server has asked for it.
            interceptor.authenticate(null, unauthorized(case.server.url))
            val actual = interceptor.send(case.requestUrl)
            val expected = if (case.expectPassword) BASIC else null
            "${case.name}: expected $expected but was $actual".takeIf { actual != expected }
        }
        assertEquals(emptyList<String>(), failures)
    }

    @Test
    fun passwordIsNotSentAheadOverHttpBeforeTheServerAsks() {
        val interceptor = createInterceptor(authority(Protocol.DAV, "a.example.com"))
        assertNull(interceptor.send("http://a.example.com/"))
    }

    @Test
    fun digestIsAnsweredOnlyForTheServer() {
        val server = authority(Protocol.DAVS, "a.example.com")
        val challenge = "Digest realm=\"x\", nonce=\"n\", qop=\"auth\""

        val request = createInterceptor(server)
            .authenticate(null, unauthorized("https://a.example.com/", challenge))
        assertNotNull(request)
        assertTrue(request!!.header("Authorization")!!.startsWith("Digest "))
        assertNull(
            createInterceptor(server)
                .authenticate(null, unauthorized("https://b.example.com/", challenge))
        )
    }

    @Test
    fun authenticationIsKeptAfterAnotherHostAsks() {
        val interceptor = createInterceptor(authority(Protocol.DAV, "a.example.com"))
        interceptor.authenticate(null, unauthorized("http://a.example.com/"))

        assertNull(interceptor.authenticate(null, unauthorized("http://b.example.com/")))

        assertEquals(BASIC, interceptor.send("http://a.example.com/"))
    }

    private val Authority.url: String
        get() = "${protocol.httpScheme}://$host:$port/"

    private fun createInterceptor(server: Authority): AuthenticatorInterceptor =
        PasswordAuthentication("secret").createAuthenticatorInterceptor(server)

    private fun unauthorized(url: String, challenge: String = "Basic realm=\"x\""): Response =
        response(Request.Builder().url(url).build(), 401)
            .newBuilder()
            .header("WWW-Authenticate", challenge)
            .build()

    private fun response(request: Request, code: Int): Response =
        Response.Builder()
            .request(request)
            .protocol(HttpProtocol.HTTP_1_1)
            .code(code)
            .message("")
            .build()

    /** Returns the Authorization header of the request that goes out. */
    private fun AuthenticatorInterceptor.send(url: String): String? {
        val request = Request.Builder().url(url).build()
        var proceeded: Request? = null
        val chain = Proxy.newProxyInstance(
            Interceptor.Chain::class.java.classLoader, arrayOf(Interceptor.Chain::class.java)
        ) { _, method, args ->
            when (method.name) {
                "request" -> request
                "proceed" -> {
                    val sent = args[0] as Request
                    proceeded = sent
                    response(sent, 200)
                }
                else -> throw UnsupportedOperationException(method.name)
            }
        } as Interceptor.Chain
        intercept(chain)
        return proceeded!!.header("Authorization")
    }

    private companion object {
        // "user:secret"
        const val BASIC = "Basic dXNlcjpzZWNyZXQ="
    }
}
