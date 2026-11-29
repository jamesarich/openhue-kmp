import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals

class LocalOnlyTest {
    // Catches a refusal that answers 401 but lets the call run on into the MCP handler, which would then act on the
    // request of a caller without the token or from a web page.
    @Test
    fun refusedRequestsNeverReachTheRoute() {
        val reached = AtomicInteger()
        val server = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            install(localOnly("s3cret"))
            routing {
                post("/mcp") {
                    reached.incrementAndGet()
                    call.respondText("ok")
                }
            }
        }.start(wait = false)
        try {
            val port = runBlocking { server.engine.resolvedConnectors().first().port }
            val http = HttpClient.newHttpClient()
            fun post(vararg headers: String): Int {
                val request = HttpRequest.newBuilder(URI("http://127.0.0.1:$port/mcp"))
                    .POST(HttpRequest.BodyPublishers.ofString("{}"))
                if (headers.isNotEmpty()) request.headers(*headers)
                return http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode()
            }

            assertEquals(401, post())
            assertEquals(401, post("Authorization", "Bearer wrong"))
            assertEquals(401, post("Authorization", "Bearer s3cret", "Origin", "https://evil.example"))
            assertEquals(401, post("Authorization", "Bearer s3cret", "Origin", "null"))
            assertEquals(401, post("Authorization", "Bearer s3cret", "Origin", "evil"))
            assertEquals(401, post("Authorization", "Bearer s3cret", "Origin", "file:///tmp/x.html"))
            assertEquals(0, reached.get())
            assertEquals(200, post("Authorization", "Bearer s3cret", "Origin", "http://localhost:6274"))
            assertEquals(1, reached.get())
        } finally {
            server.stop(0, 0)
        }
    }
}
