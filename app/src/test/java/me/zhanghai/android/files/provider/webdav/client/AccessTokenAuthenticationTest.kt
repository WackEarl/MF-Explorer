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
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
class AccessTokenAuthenticationTest {
    private data class Case(
        val name: String,
        val server: Authority,
        val requestUrl: String,
        val expectToken: Boolean
    )

    private fun authority(protocol: Protocol, host: String, port: Int = protocol.defaultPort) =
        Authority(protocol, host, port, "user")

    private val cases = listOf(
        Case("same host, port and scheme",
            authority(Protocol.DAVS, "a.example.com"), "https://a.example.com/dav/", true),
        Case("host in other case",
            authority(Protocol.DAVS, "A.Example.COM"), "https://a.example.com/dav/", true),
        Case("explicit default port",
            authority(Protocol.DAVS, "a.example.com"), "https://a.example.com:443/dav/", true),
        Case("same custom port",
            authority(Protocol.DAV, "a.example.com", 8080), "http://a.example.com:8080/", true),
        Case("sibling subdomain",
            authority(Protocol.DAVS, "a.example.com"), "https://evil.example.com/dav/", false),
        Case("sibling under two-label public suffix",
            authority(Protocol.DAVS, "x.co.uk"), "https://evil.co.uk/", false),
        Case("sub-subdomain of the server",
            authority(Protocol.DAVS, "example.com"), "https://evil.example.com/", false),
        Case("other port",
            authority(Protocol.DAVS, "a.example.com"), "https://a.example.com:8443/", false),
        Case("other scheme http for davs",
            authority(Protocol.DAVS, "a.example.com"), "http://a.example.com:443/", false),
        Case("other scheme https for dav",
            authority(Protocol.DAV, "a.example.com"), "https://a.example.com:80/", false),
        Case("same default port number, other scheme",
            authority(Protocol.DAV, "a.example.com"), "https://a.example.com/", false),
        Case("IPv4 with same last two octets",
            authority(Protocol.DAV, "192.168.1.10"), "http://10.0.1.10/", false),
        Case("IPv4 exactly equal",
            authority(Protocol.DAV, "192.168.1.10"), "http://192.168.1.10/", true),
        Case("IPv6 exactly equal",
            authority(Protocol.DAV, "[2001:db8::1]"), "http://[2001:db8::1]/", true),
        Case("IPv6 other address",
            authority(Protocol.DAV, "[2001:db8::1]"), "http://[2001:db8::2]/", false),
        Case("localhost exactly equal",
            authority(Protocol.DAV, "localhost", 8080), "http://localhost:8080/", true),
        Case("localhost with other host",
            authority(Protocol.DAV, "localhost", 8080), "http://other.localhost:8080/", false)
    )

    @Test
    fun tokenIsSentOnlyToExactServer() {
        // Collect all mismatches so that one run names every failing case.
        val failures = cases.mapNotNull { case ->
            val sent = intercept(case.server, Request.Builder().url(case.requestUrl).build())
            val expected = if (case.expectToken) "Bearer secret" else null
            val actual = sent.header("Authorization")
            "${case.name}: expected $expected but was $actual".takeIf { actual != expected }
        }
        assertEquals(emptyList<String>(), failures)
    }

    @Test
    fun existingAuthorizationHeaderIsKeptWhenNoTokenIsSent() {
        val request = Request.Builder()
            .url("https://evil.example.com/")
            .header("Authorization", "Basic abc")
            .build()
        val sent = intercept(authority(Protocol.DAVS, "a.example.com"), request)
        assertEquals("Basic abc", sent.header("Authorization"))
    }

    @Test
    fun noAuthorizationHeaderIsAddedForForeignHost() {
        val sent = intercept(
            authority(Protocol.DAVS, "a.example.com"),
            Request.Builder().url("https://evil.example.com/").build()
        )
        assertNull(sent.header("Authorization"))
    }

    private fun intercept(server: Authority, request: Request): Request {
        val interceptor = AccessTokenAuthentication("secret").createAuthenticatorInterceptor(server)
        var proceeded: Request? = null
        val chain = Proxy.newProxyInstance(
            Interceptor.Chain::class.java.classLoader, arrayOf(Interceptor.Chain::class.java)
        ) { _, method, args ->
            when (method.name) {
                "request" -> request
                "proceed" -> {
                    val sent = args[0] as Request
                    proceeded = sent
                    Response.Builder()
                        .request(sent)
                        .protocol(HttpProtocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .build()
                }
                else -> throw UnsupportedOperationException(method.name)
            }
        } as Interceptor.Chain
        interceptor.intercept(chain)
        return proceeded!!
    }
}
