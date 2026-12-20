package com.nowcent.mc.component.http

import com.mojang.logging.LogUtils
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

data class HttpResponse(val status: Int, val body: String = "", val contentType: String? = null)

object ServerHttp {
    private val logger = LogUtils.getLogger()
    private var listener: HttpServer? = null
    private var executor: ExecutorService? = null

    fun start(
        port: Int,
        routes: Map<String, () -> HttpResponse>,
        requestRoutes: Map<String, (HttpExchange) -> HttpResponse> = emptyMap()
    ) {
        if (port == 0) return
        val server = try {
            HttpServer.create(InetSocketAddress(port), 0)
        } catch (e: IOException) {
            logger.error("[ServerHttp] Could not listen on port $port", e)
            return
        }
        val workers = Executors.newVirtualThreadPerTaskExecutor()
        server.executor = workers
        server.createContext("/") { exchange ->
            exchange.use {
                val path = exchange.requestURI.path
                val route = routes[path]
                val response = requestRoutes[path]?.invoke(exchange)
                    ?: if (exchange.requestMethod == "GET" && route != null) route() else HttpResponse(404)
                response.contentType?.let { exchange.responseHeaders.set("Content-Type", it) }
                val body = response.body.toByteArray(Charsets.UTF_8)
                exchange.sendResponseHeaders(response.status, if (body.isEmpty()) -1 else body.size.toLong())
                if (body.isNotEmpty()) exchange.responseBody.write(body)
            }
        }
        server.start()
        listener = server
        executor = workers
        logger.info("[ServerHttp] HTTP server started on port $port")
    }

    fun stop() {
        listener?.stop(0)
        executor?.shutdownNow()
        listener = null
        executor = null
    }
}
