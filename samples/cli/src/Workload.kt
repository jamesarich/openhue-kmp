import com.sun.management.OperatingSystemMXBean
import io.openhue.kmp.HueClient
import io.openhue.kmp.StoredBridge
import io.openhue.kmp.entertainment.FrameSource
import io.openhue.kmp.entertainment.play
import io.openhue.kmp.entertainment.streamEntertainment
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.management.ManagementFactory
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

private data class Sample(val cpu: Double, val time: Long = System.nanoTime())

private fun remoteCpu(host: String, latest: AtomicReference<Sample?>, stopped: java.util.concurrent.atomic.AtomicBoolean) {
    while (!stopped.get()) {
        try {
            val ssh = ProcessBuilder(
                "ssh", "-n", "-o", "BatchMode=yes", "-o", "ConnectTimeout=4",
                "-o", "ServerAliveInterval=3", "-o", "ServerAliveCountMax=2",
                host, "while head -1 /proc/stat; do sleep 0.25; done",
            ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
            try {
                var last: List<Long>? = null
                ssh.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (stopped.get()) break
                        if (!line.startsWith("cpu ")) continue
                        val ticks = line.split(Regex("\\s+")).drop(1).take(8).map(String::toLong)
                        last?.let { old ->
                            val delta = ticks.zip(old, Long::minus)
                            val total = delta.sum()
                            if (total > 0) latest.set(Sample((1.0 - (delta[3] + delta[4]).toDouble() / total).coerceIn(0.0, 1.0)))
                        }
                        last = ticks
                    }
                }
            } finally {
                ssh.destroy()
            }
        } catch (e: java.io.IOException) {
            System.err.println(e.message)
        }
        if (!stopped.get()) Thread.sleep(3000)
    }
}

private class Meter {
    private val palette = listOf(
        listOf(.04, .10, .34), listOf(.02, .46, .44), listOf(.83, .34, .03), listOf(.90, .045, .02),
    )
    private val neutral = listOf(.20, .17, .14)
    private var target: Double? = null
    private var load = 0.0
    private var rgb = neutral

    fun sample(cpu: Double?) {
        target = cpu
    }

    fun advance(dtMs: Double): List<Double> {
        val cpu = target
        val timeTo90 = if (cpu != null && cpu > load) 600.0 else 2500.0
        val weight = 1 - Math.pow(0.1, dtMs / timeTo90)
        load += ((cpu ?: 0.0) - load) * weight
        val color = if (cpu == null) neutral else {
            val level = cpu * palette.lastIndex
            val low = level.toInt().coerceAtMost(palette.lastIndex - 1)
            palette[low].zip(palette[low + 1]) { a, b -> a + (b - a) * (level - low) }
        }
        rgb = rgb.zip(color) { a, b -> a + (b - a) * weight }
        return rgb
    }
}

internal suspend fun workload(bridge: StoredBridge, seconds: Long) {
    val mac = ManagementFactory.getOperatingSystemMXBean() as OperatingSystemMXBean
    val localName = System.getenv("OPENHUE_LOCAL_HOST") ?: "MacBook"
    val areaName = System.getenv("OPENHUE_WORKLOAD_AREA") ?: "Basement"
    val groups = java.io.File(System.getProperty("user.home"), ".config/openhue-kmp/workload.txt")
        .readLines().filter { it.isNotBlank() }.associate { line ->
            val (service, host) = line.trim().split(Regex("\\s+"), limit = 3)
            require(host.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9._-]*"))) { "Invalid workload host" }
            service to host
        }
    val meters = groups.values.toSet().associateWith { Meter() }
    val latest = (meters.keys - localName).associateWith { AtomicReference<Sample?>() }
    val stopped = java.util.concurrent.atomic.AtomicBoolean()
    HueClient(bridge.address(), bridge.credentials).use { client ->
        val areas = client.entertainmentConfigurations.list()
        val area = areas.single { it.metadata?.name == areaName }
        check(areas.none { it.status?.value == "active" }) { "Hue Sync is busy" }
        val mapping = area.channels.orEmpty().associate {
            requireNotNull(it.channelId) to groups.getValue(requireNotNull(it.members?.single()?.service?.rid))
        }
        require(mapping.size == groups.size && mapping.values.toSet() == meters.keys)
        println("channels=$mapping")
        latest.forEach { (host, sample) ->
            thread(isDaemon = true, name = "cpu-$host") { remoteCpu(host, sample, stopped) }
        }
        var tick = -1L
        var previousMs = 0L
        val source = FrameSource { frame, elapsed ->
            val ms = elapsed.inWholeMilliseconds
            if (ms / 250 != tick) {
                tick = ms / 250
                val local = mac.cpuLoad.takeIf { it in 0.0..1.0 }
                val samples = latest.mapValues { (_, ref) ->
                    ref.get()?.takeIf { System.nanoTime() - it.time < 8_000_000_000L }?.cpu
                } + if (localName in meters) mapOf(localName to local) else emptyMap()
                samples.forEach { (host, cpu) -> meters.getValue(host).sample(cpu) }
                if (tick < 5 || tick % 20 == 0L) println("$ms ms  $samples")
            }
            val colors = meters.mapValues { it.value.advance((ms - previousMs).toDouble()) }
            previousMs = ms
            mapping.forEach { (channel, host) ->
                val (r, g, b) = colors.getValue(host)
                frame.set(channel, r, g, b)
            }
        }
        try {
            client.streamEntertainment(bridge.host, bridge.credentials.clientKey, area.id) {
                withTimeoutOrNull<Unit>(Math.multiplyExact(seconds, 1000L)) { play(source) }
                Unit
            }
        } finally {
            stopped.set(true)
        }
        println("Workload stream stopped")
    }
}
