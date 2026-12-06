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
object FastConnect {
    fun pick(host: String, port: Int, timeoutMs: Int): InetAddress {
        val addrs = InetAddress.getAllByName(host).toList()
        if (addrs.size == 1) return addrs[0]
        val results = LinkedBlockingQueue<Result<InetAddress>>()
        addrs.forEachIndexed { i, addr ->
            Thread {
                // Give IPv4 a tiny head start only when it isn't first; keeps order fair otherwise.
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
        append("  DNS failed: ${e.message}\n"); return@buildString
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
