/*
 * Copyright (c) 2024 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav.client

import android.os.Parcelable
import android.util.Log
import at.bitfire.dav4jvm.BasicDigestAuthHandler
import kotlinx.parcelize.Parcelize
import okhttp3.Authenticator
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route

sealed class Authentication : Parcelable {
    abstract fun createAuthenticatorInterceptor(authority: Authority): AuthenticatorInterceptor
}

interface AuthenticatorInterceptor : Authenticator, Interceptor

// Normalized the same way as WebDavPath.url, so that host case, IPv6 brackets and the default
// port compare equal to what OkHttp reports for the request.
private fun Authority.toServerUrl(): HttpUrl =
    HttpUrl.Builder()
        .scheme(protocol.httpScheme)
        .host(host)
        .port(port)
        .build()

private fun HttpUrl.hasSameServerAs(other: HttpUrl): Boolean =
    scheme == other.scheme && host == other.host && port == other.port

@Parcelize
data object NoneAuthentication : Authentication() {
    override fun createAuthenticatorInterceptor(authority: Authority): AuthenticatorInterceptor =
        object : AuthenticatorInterceptor {
            override fun authenticate(route: Route?, response: Response): Request? = null

            override fun intercept(chain: Interceptor.Chain): Response =
                chain.proceed(chain.request())
        }
}

@Parcelize
data class PasswordAuthentication(
    val password: String
) : Authentication() {
    override fun createAuthenticatorInterceptor(authority: Authority): AuthenticatorInterceptor =
        object : AuthenticatorInterceptor {
            // Without a domain, the server is checked here before the handler is called, so that
            // other requests leave its remembered authentication alone.
            private val basicDigestAuthHandler =
                BasicDigestAuthHandler(null, authority.username, password.toCharArray())

            private val serverUrl = authority.toServerUrl()

            override fun authenticate(route: Route?, response: Response): Request? =
                if (isServer(response.request.url)) {
                    basicDigestAuthHandler.authenticate(route, response)
                } else {
                    null
                }

            override fun intercept(chain: Interceptor.Chain): Response =
                if (isServer(chain.request().url)) {
                    basicDigestAuthHandler.intercept(chain)
                } else {
                    chain.proceed(chain.request())
                }

            // The configured server, or its upgrade from HTTP to HTTPS on the default ports.
            private fun isServer(url: HttpUrl): Boolean {
                val isServer = url.hasSameServerAs(serverUrl) || (serverUrl.scheme == "http"
                    && serverUrl.port == HttpUrl.defaultPort("http") && url.isHttps
                    && url.port == HttpUrl.defaultPort("https") && url.host == serverUrl.host)
                if (!isServer) {
                    // No host names in logcat.
                    Log.w(LOG_TAG, "Not authenticating against a host other than the server")
                }
                return isServer
            }
        }

    companion object {
        private val LOG_TAG = PasswordAuthentication::class.java.simpleName
    }
}

@Parcelize
data class AccessTokenAuthentication(
    val accessToken: String
) : Authentication() {
    override fun createAuthenticatorInterceptor(authority: Authority): AuthenticatorInterceptor =
        object : AuthenticatorInterceptor {
            override fun authenticate(route: Route?, response: Response): Request? = null

            private val serverUrl = authority.toServerUrl()

            override fun intercept(chain: Interceptor.Chain): Response {
                val request = chain.request()
                val url = request.url
                // Only the exact server gets the token, not other hosts of the same domain.
                if (!url.hasSameServerAs(serverUrl)) {
                    // No host names in logcat.
                    Log.w(LOG_TAG, "Not authenticating against a host other than the server")
                    return chain.proceed(request)
                }
                val newRequest = request.newBuilder()
                    .header("Authorization", "Bearer $accessToken")
                    .build()
                return chain.proceed(newRequest)
            }
        }

    companion object {
        private val LOG_TAG = AccessTokenAuthentication::class.java.simpleName
    }
}
