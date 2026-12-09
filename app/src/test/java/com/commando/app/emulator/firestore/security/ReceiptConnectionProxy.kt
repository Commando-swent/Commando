package com.commando.app.emulator.firestore.security

// AI assistance: OpenAI Codex (real transport interruption for receipt regression tests).
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/** Cuts actual transaction RPCs; Firestore disableNetwork alone does not interrupt them. */
internal class ReceiptConnectionProxy(private val endpoint: Pair<String, Int>) : Closeable {
  private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
  private val workers = Executors.newCachedThreadPool { action ->
    Thread(action, "receipt-test-proxy").apply { isDaemon = true }
  }
  private val lock = Any()
  private val sockets = mutableSetOf<Socket>()
  private var connected = true
  val address: Pair<String, Int> = "127.0.0.1" to server.localPort

  init {
    workers.execute {
      while (!server.isClosed) {
        try {
          val incoming = server.accept()
          synchronized(lock) {
            if (!connected) incoming.close()
            else {
              val outgoing = Socket(endpoint.first, endpoint.second)
              sockets += incoming
              sockets += outgoing
              forward(incoming, outgoing)
              forward(outgoing, incoming)
            }
          }
        } catch (failure: IOException) {
          if (!server.isClosed) throw failure
        }
      }
    }
  }

  private fun forward(from: Socket, to: Socket) {
    workers.execute {
      try {
        from.getInputStream().copyTo(to.getOutputStream())
      } catch (_: IOException) {
        // A broken connection is the fault this fixture deliberately injects.
      } finally {
        from.close()
        to.close()
        synchronized(lock) {
          sockets.remove(from)
          sockets.remove(to)
        }
      }
    }
  }

  fun disconnect() =
      synchronized(lock) {
        connected = false
        sockets.toList().forEach(Socket::close)
        sockets.clear()
      }

  fun reconnect() = synchronized(lock) { connected = true }

  override fun close() {
    disconnect()
    server.close()
    workers.shutdownNow()
  }
}
