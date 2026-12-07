package app.swipemail.mail

import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * "Happy eyeballs" for mail servers: resolve every address (IPv6 + IPv4) and race TCP
 * connections, using whichever answers first. Plain java.net only tries the first address,
 * so a broken IPv6 route on mobile data means a timeout even though IPv4 would work.
 */
/**
 * Fallback DNS: when the phone's resolver can't find a mail server (a DNS blocker such as
 * AdGuard/Pi-hole, or a Private DNS provider filtering mail hosts), ask Cloudflare / Google
 * directly over HTTPS by IP address. Results are cached for 10 minutes.
 */
object DohResolver {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()
    private val servers = listOf(
        "https://1.1.1.1/dns-query?type=A&name=",
        "https://8.8.8.8/resolve?type=A&name=",
    )

    fun resolve(host: String): List<InetAddress> {
        cache[host]?.let { (t, a) -> if (System.currentTimeMillis() - t < 600_000) return a }
        for (base in servers) {
            val addrs = runCatching {
                val conn = java.net.URL(base + java.net.URLEncoder.encode(host, "UTF-8")).openConnection() as java.net.HttpURLConnection
                conn.setRequestProperty("accept", "application/dns-json")
                conn.connectTimeout = 5_000
                conn.readTimeout = 5_000
                try {
                    val json = org.json.JSONObject(conn.inputStream.bufferedReader().readText())
                    val answers = json.optJSONArray("Answer") ?: return@runCatching emptyList<InetAddress>()
                    (0 until answers.length()).map { answers.getJSONObject(it) }
                        .filter { it.optInt("type") == 1 }
                        .map { InetAddress.getByAddress(host, InetAddress.getByName(it.getString("data")).address) }
                } finally {
                    conn.disconnect()
                }
            }.getOrDefault(emptyList())
            if (addrs.isNotEmpty()) {
                cache[host] = System.currentTimeMillis() to addrs
                return addrs
            }
        }
        return emptyList()
    }

    /** System DNS first; secure fallback only when it fails. */
    fun lookup(host: String): List<InetAddress> = try {
        InetAddress.getAllByName(host).toList()
    } catch (e: java.net.UnknownHostException) {
        resolve(host).ifEmpty { throw e }
    }
}

object FastConnect {
    /** Per-round wait: a dead address shouldn't cost the full 20 s socket timeout. */
    private const val ROUND_MS = 6_000

    /**
     * Race the phone's DNS answers; if none answers within a few seconds, get more addresses
     * from DNS-over-HTTPS (other resolvers hand out different server IPs) and race those.
     */
    fun pick(host: String, port: Int, timeoutMs: Int): InetAddress {
        val first = DohResolver.lookup(host)
        val wait = minOf(timeoutMs, ROUND_MS)
        val firstError = runCatching { return race(host, first, port, wait) }.exceptionOrNull()
        val more = DohResolver.resolve(host).filterNot { a -> first.any { it.hostAddress == a.hostAddress } }
        if (more.isNotEmpty()) {
            runCatching { return race(host, more, port, wait) }
        }
        throw (firstError as? IOException) ?: SocketTimeoutException("No address of $host answered on port $port")
    }

    private fun race(host: String, addrs: List<InetAddress>, port: Int, timeoutMs: Int): InetAddress {
        if (addrs.isEmpty()) throw java.net.UnknownHostException(host)
        val results = LinkedBlockingQueue<Result<InetAddress>>()
        addrs.forEachIndexed { i, addr ->
            Thread {
                if (i > 0) runCatching { Thread.sleep(150L * minOf(i, 3)) }
                val r = runCatching {
                    Socket().use { it.connect(InetSocketAddress(addr, port), timeoutMs) }
                    addr
                }
                results.offer(r)
            }.apply { isDaemon = true; start() }
        }
        var last: Throwable? = null
        val deadline = System.currentTimeMillis() + timeoutMs + 1_000
        repeat(addrs.size) {
            val wait = deadline - System.currentTimeMillis()
            if (wait <= 0) return@repeat
            val r = results.poll(wait, TimeUnit.MILLISECONDS) ?: return@repeat
            r.getOrNull()?.let { return it }
            last = r.exceptionOrNull()
        }
        throw (last as? IOException) ?: SocketTimeoutException("No address of $host answered on port $port")
    }
}

/** Socket that connects to the fastest address of its host name (TLS is layered on top by JavaMail). */
class RacingSocket : Socket() {
    override fun connect(endpoint: SocketAddress, timeout: Int) {
        val ep = endpoint as? InetSocketAddress ?: return super.connect(endpoint, timeout)
        val host = ep.hostString
        val addr = runCatching { FastConnect.pick(host, ep.port, if (timeout > 0) timeout else 20_000) }
            .getOrElse { e -> throw (e as? IOException ?: IOException(e)) }
        super.connect(InetSocketAddress(addr, ep.port), timeout)
    }
}

class RacingSocketFactory : SocketFactory() {
    override fun createSocket(): Socket = RacingSocket()
    override fun createSocket(host: String, port: Int): Socket =
        RacingSocket().apply { connect(InetSocketAddress(host, port), 20_000) }
    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        getDefault().createSocket(host, port, localHost, localPort)
    override fun createSocket(host: InetAddress, port: Int): Socket = getDefault().createSocket(host, port)
    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        getDefault().createSocket(address, port, localAddress, localPort)
}

/** Human-readable connection report for one host:port. */
fun probeReport(host: String, port: Int): String = buildString {
    append("$host:$port\n")
    val addrs = try {
        InetAddress.getAllByName(host).toList()
    } catch (e: Exception) {
        append("  Phone DNS FAILED: ${e.message}\n")
        append("  → a DNS blocker (AdGuard/Pi-hole/Private DNS) may be blocking $host\n")
        val doh = DohResolver.resolve(host)
        if (doh.isEmpty()) { append("  Fallback DNS (1.1.1.1 / 8.8.8.8): FAILED too\n"); return@buildString }
        append("  Fallback DNS over HTTPS: OK, using it\n")
        doh
    }
    addrs.forEach { a ->
        val kind = if (a is Inet6Address) "IPv6" else "IPv4"
        val t0 = System.currentTimeMillis()
        val r = runCatching { Socket().use { it.connect(InetSocketAddress(a, port), 8_000) } }
        val ms = System.currentTimeMillis() - t0
        append("  $kind ${a.hostAddress}: ")
        append(if (r.isSuccess) "OK (${ms} ms)" else "FAILED after ${ms} ms – ${r.exceptionOrNull()?.javaClass?.simpleName}")
        append('\n')
    }
}
