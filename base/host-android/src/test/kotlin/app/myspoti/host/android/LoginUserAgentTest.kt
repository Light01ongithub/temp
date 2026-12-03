package app.myspoti.host.android

import org.junit.Assert.assertEquals
import org.junit.Test

class LoginUserAgentTest {
    @Test fun `strips WebView marker and Version token from Android default UA`() {
        val raw = "Mozilla/5.0 (Linux; Android 14; 23127PN0CG Build/UKQ1.230804.001; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.200 Mobile Safari/537.36"
        val expected = "Mozilla/5.0 (Linux; Android 14; 23127PN0CG Build/UKQ1.230804.001) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.200 Mobile Safari/537.36"
        assertEquals(expected, WebPlayerHost.loginUserAgent(raw))
    }

    @Test fun `leaves standard Mobile Chrome UA unchanged`() {
        val chrome = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        assertEquals(chrome, WebPlayerHost.loginUserAgent(chrome))
    }
}
