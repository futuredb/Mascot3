package com.generativemascot.app.data

import android.content.Context
import android.content.SharedPreferences
import com.generativemascot.app.BuildConfig
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

internal object ProviderRoutePreferences {
    @Volatile
    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences("provider_route", Context.MODE_PRIVATE)
    }

    fun usesRelay(): Boolean = preferences?.getBoolean("use_mascot_proxy", true) ?: true

    fun setUsesRelay(enabled: Boolean) {
        preferences?.edit()?.putBoolean("use_mascot_proxy", enabled)?.apply()
    }
}

internal fun OkHttpClient.Builder.useProviderRelay(
    serverUrl: String = BuildConfig.API_BASE_URL,
    token: String = BuildConfig.MASCOT3_CLIENT_TOKEN,
): OkHttpClient.Builder {
    val base = serverUrl.toHttpUrlOrNull()
    if (base?.isHttps != true || token.isBlank()) return this

    return addInterceptor { chain ->
        val request = chain.request()
        val url = request.url
        if (!ProviderRoutePreferences.usesRelay() || !url.isHttps || url.port != 443 || !isRelayProvider(url)) {
            chain.proceed(request)
        } else {
            val relayed = base.newBuilder()
                .encodedPath(base.encodedPath.trimEnd('/') + "/v1/provider/" + url.host + url.encodedPath)
                .encodedQuery(url.encodedQuery)
                .build()
            chain.proceed(request.newBuilder()
                .url(relayed)
                .header("X-Mascot-Client-Token", token)
                .build())
        }
    }
}

private fun isRelayProvider(url: HttpUrl): Boolean = when (url.host) {
    "openrouter.ai", "queue.fal.run", "api.reactor.inc" -> true
    else -> validFalVideoUrl(url.toString())
}
