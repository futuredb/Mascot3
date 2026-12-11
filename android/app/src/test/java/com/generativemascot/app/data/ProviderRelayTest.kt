package com.generativemascot.app.data

import android.app.Application
import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ProviderRelayTest {
    @Test fun proxyDefaultsOnAndChangingTheSettingUpdatesAnExistingClient() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("provider_route", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        ProviderRoutePreferences.initialize(context)
        val client = OkHttpClient.Builder()
            .useProviderRelay("https://mascot.example", "client-token")
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("".toResponseBody()).build()
            }.build()

        fun request(url: String): Request =
            client.newCall(Request.Builder().url(url).build()).execute().use { it.request }

        try {
            assertTrue(ProviderRoutePreferences.usesRelay())
            val provider = "https://fal.media/clip.mp4?signature=a%2Fb"
            val relayed = request(provider)
            assertEquals("https://mascot.example/v1/provider/fal.media/clip.mp4?signature=a%2Fb", relayed.url.toString())
            assertEquals("client-token", relayed.header("X-Mascot-Client-Token"))
            assertNull(request("https://example.com/clip.mp4").header("X-Mascot-Client-Token"))

            ProviderRoutePreferences.setUsesRelay(false)
            ProviderRoutePreferences.initialize(context)
            val direct = request(provider)
            assertEquals(provider, direct.url.toString())
            assertNull(direct.header("X-Mascot-Client-Token"))

            ProviderRoutePreferences.setUsesRelay(true)
            assertEquals(relayed.url, request(provider).url)
        } finally {
            prefs.edit().clear().commit()
        }
    }
}
