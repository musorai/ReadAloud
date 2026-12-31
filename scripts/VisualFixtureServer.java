// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;

/**
 * Minimal loopback HTTP file server for visual-lock fixtures and reference covers.
 * Run with JDK 17+ source launcher: java scripts/VisualFixtureServer.java <port> <rootDir>
 */
public class VisualFixtureServer {
    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        Path root = Path.of(args[1]).toAbsolutePath().normalize();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.createContext("/", exchange -> handle(root, exchange));
        server.start();
    }

    private static void handle(Path root, HttpExchange exchange) throws IOException {
        try {
            String rawPath = exchange.getRequestURI().getPath();
            String rel = java.net.URLDecoder.decode(rawPath, StandardCharsets.UTF_8);
            if (rel.startsWith("/")) {
                rel = rel.substring(1);
            }
            Path file = root.resolve(rel).normalize();
            if (!file.startsWith(root) || !Files.isRegularFile(file)) {
                byte[] body = "not found".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/plain");
                exchange.sendResponseHeaders(404, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
                return;
            }
            byte[] body = Files.readAllBytes(file);
            String name = file.getFileName().toString().toLowerCase();
            String mime = "application/octet-stream";
            if (name.endsWith(".json")) {
                mime = "application/json";
            } else if (name.endsWith(".jpg") || name.endsWith(".jpeg")) {
                mime = "image/jpeg";
            } else if (name.endsWith(".png")) {
                mime = "image/png";
            }
            exchange.getResponseHeaders().set("Content-Type", mime);
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        } catch (Exception e) {
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        }
    }
}
