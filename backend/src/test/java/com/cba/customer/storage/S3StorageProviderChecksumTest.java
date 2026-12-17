package com.cba.customer.storage;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An S3-compatible store (endpoint override) must receive uploads the way SDK versions before 2.30 sent them:
 * no default CRC checksum ({@code x-amz-checksum-*}, {@code x-amz-sdk-checksum-algorithm}, {@code x-amz-trailer}).
 * Since 2.30 the SDK adds one to every upload unless told otherwise, and some S3-compatible stores (GCS's XML
 * API, older MinIO) reject it. (Over plain HTTP both 2.26 and 2.60 sign the body in {@code aws-chunked} form —
 * SigV4 streaming, not a checksum — so the fake store decodes it, as S3 does.)
 *
 * <p>A plain local HTTP server stands in for the store and records the request; s3mock can't prove this,
 * because it accepts checksums either way. Removing the {@code WHEN_REQUIRED} settings from
 * {@link S3StorageProvider} makes this test fail.
 */
@DisplayName("S3StorageProvider — no default checksums for S3-compatible stores")
class S3StorageProviderChecksumTest {

    private HttpServer server;
    private final List<Map<String, List<String>>> requestHeaders = new CopyOnWriteArrayList<>();
    private final List<String> requestBodies = new CopyOnWriteArrayList<>();

    @BeforeEach
    void startStore() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            requestHeaders.add(Map.copyOf(exchange.getRequestHeaders()));
            byte[] body = exchange.getRequestBody().readAllBytes();
            String encoding = exchange.getRequestHeaders().getFirst("Content-Encoding");
            if (encoding != null && encoding.contains("aws-chunked")) {
                body = decodeAwsChunked(body);     // SigV4 streaming over plain HTTP — both 2.26 and 2.60 do it
            }
            requestBodies.add(new String(body, StandardCharsets.ISO_8859_1));
            // Like S3: the ETag of a simple upload is the MD5 of what arrived (the SDK compares it).
            exchange.getResponseHeaders().add("ETag", "\"" + md5Hex(body) + "\"");
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
    }

    /** {@code <hex size>[;chunk-signature=…]\r\n<data>\r\n} … ending with a zero-size chunk (trailers after it are ignored). */
    private static byte[] decodeAwsChunked(byte[] body) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int i = 0;
        while (i < body.length) {
            int lineEnd = indexOfCrlf(body, i);
            String header = new String(body, i, lineEnd - i, StandardCharsets.ISO_8859_1);
            int size = Integer.parseInt(header.split(";", 2)[0].trim(), 16);
            if (size == 0) {
                break;
            }
            out.write(body, lineEnd + 2, size);
            i = lineEnd + 2 + size + 2;
        }
        return out.toByteArray();
    }

    private static int indexOfCrlf(byte[] b, int from) {
        for (int i = from; i < b.length - 1; i++) {
            if (b[i] == '\r' && b[i + 1] == '\n') {
                return i;
            }
        }
        throw new IllegalStateException("malformed aws-chunked body");
    }

    private static String md5Hex(byte[] data) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("MD5").digest(data));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterEach
    void stopStore() {
        server.stop(0);
    }

    @Test
    @DisplayName("an upload carries no x-amz-checksum / aws-chunked encoding, and the bytes arrive as sent")
    void uploadWithoutDefaultChecksums() {
        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
        S3StorageProvider provider = new S3StorageProvider("cba-images", "us-east-1", "test", "test", endpoint);

        byte[] image = "not-really-a-jpeg".getBytes(StandardCharsets.ISO_8859_1);
        provider.store(UUID.randomUUID(), "photo.jpg", "image/jpeg", image);

        assertThat(requestHeaders).hasSize(1);
        Map<String, List<String>> headers = requestHeaders.get(0);
        assertThat(headers.keySet())
                .as("no default checksum headers")
                .noneSatisfy(name -> assertThat(name.toLowerCase()).startsWith("x-amz-checksum-"))
                .noneSatisfy(name -> assertThat(name.toLowerCase()).isEqualTo("x-amz-sdk-checksum-algorithm"))
                .noneSatisfy(name -> assertThat(name.toLowerCase()).isEqualTo("x-amz-trailer"));
        assertThat(requestBodies.get(0)).isEqualTo(new String(image, StandardCharsets.ISO_8859_1));
    }
}
