package ru.hse.vyshbuild.analysis.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public final class TestStoreServer implements AutoCloseable {
    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final AtomicInteger calls = new AtomicInteger();
    private volatile HttpHandler handler = exchange -> respond(exchange, 404, "application/json", new byte[0]);
    private volatile String lastPath;

    public TestStoreServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            calls.incrementAndGet();
            lastPath = exchange.getRequestURI().getPath();
            try {
                handler.handle(exchange);
            } catch (IOException ignored) {
                // Клиент вправе разорвать соединение при тайм-ауте или превышении лимита.
            } finally {
                exchange.close();
            }
        });
        server.start();
    }

    public URI baseUrl() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    public int calls() {
        return calls.get();
    }

    public String lastPath() {
        return lastPath;
    }

    public void reset() {
        calls.set(0);
        lastPath = null;
    }

    public void use(HttpHandler handler) {
        this.handler = handler;
    }

    public void binary(byte[] content) {
        use(exchange -> respond(exchange, 200, "application/octet-stream", content));
    }

    public static void respond(HttpExchange exchange, int status, String type, byte[] content) throws IOException {
        if (type != null) {
            exchange.getResponseHeaders().set("Content-Type", type);
        }
        exchange.sendResponseHeaders(status, content.length == 0 ? -1 : content.length);
        exchange.getResponseBody().write(content);
    }

    public static void pause(long milliseconds) throws IOException {
        try {
            Thread.sleep(milliseconds);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("Test server interrupted", exception);
        }
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
