package dev.plume

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class KeyTransferTest {
    @Test fun localFormAcceptsOneSameOriginKey() {
        val address = InetAddress.getByName("127.0.0.1")
        val received = LinkedBlockingQueue<String>()
        val form = KeyForm("Test", "Copy the key.", listOf(KeyField("key", "Test key", "[a-f0-9]{32}", 32)))
        val transfer = KeyTransfer(address, form) { received.add(it.getValue("key")) }
        try {
            Qr.encode(transfer.url)
            val url = URI(transfer.url)
            fun request(method: String, headers: String = "", body: String = ""): String =
                Socket(address, url.port).use { phone ->
                    phone.soTimeout = 2000
                    phone.getOutputStream().write(("$method ${url.path} HTTP/1.1\r\nHost: ${url.authority}\r\n" +
                        headers + "\r\n" + body).encodeToByteArray())
                    phone.getInputStream().bufferedReader().readText()
                }

            val form = request("GET")
            assertTrue(form.contains("""<form method="post">"""))
            assertTrue(form.contains("Referrer-Policy: same-origin\r\n"))
            val key = "0123456789abcdef0123456789abcdef"
            val formHeaders = "Content-Length: 36\r\nContent-Type: application/x-www-form-urlencoded\r\n"
            assertTrue(request("POST", formHeaders + "Origin: http://other.test\r\n", "key=$key").startsWith("HTTP/1.1 400"))
            assertNull(received.poll())
            val response = request("POST", formHeaders + "Origin: http://${url.authority}\r\n", "key=$key")
            assertTrue(response.startsWith("HTTP/1.1 200"))
            assertTrue(response.contains("<h1>Key sent</h1>"))
            assertTrue(key !in response)
            assertEquals(key, received.poll(2, TimeUnit.SECONDS))
            try {
                Socket(address, url.port).use { throw AssertionError("The receiver still accepts connections") }
            } catch (_: java.net.ConnectException) {
                // The receiver closed before delivering the key.
            }
        } finally {
            transfer.stop()
        }
    }

    @Test fun formParsesEncodedFieldsAndRefusesExtras() {
        val form = KeyForm("Seerr", "", listOf(
            KeyField("url", "Address", "https?://[^\\s]{3,200}", 200, kind = KeyKind.ADDRESS),
            KeyField("key", "API key", "[A-Za-z0-9+/=_-]{16,128}", 128),
        ))
        val values = form.parse("url=http%3A%2F%2F192.168.20.5%3A5055&key=MTY4NDk%2BabcdEFGH%3D%3D")
        assertEquals("http://192.168.20.5:5055", values?.get("url"))
        assertEquals("MTY4NDk+abcdEFGH==", values?.get("key"))
        assertNull("a missing field", form.parse("url=http%3A%2F%2Fx.lan"))
        assertNull("an extra field", form.parse("url=http%3A%2F%2Fx.lan&key=MTY4NDkabcdEFGH12&more=1"))
        assertNull("an invalid value", form.parse("url=ftp%3A%2F%2Fx&key=MTY4NDkabcdEFGH12"))
    }

    @Test fun aFieldThatMayBeEmptyIsNotRequired() {
        org.junit.Assert.assertFalse(KeyField("password", "Password", "[^\\n]{0,256}", 256).required)
        org.junit.Assert.assertTrue(KeyField("user", "User name", "[^\\n]{1,128}", 128, kind = KeyKind.TEXT).required)
    }
}
