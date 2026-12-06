package ru.hse.vyshbuild.gateway.client;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import ru.hse.vyshbuild.contracts.error.ApiError;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.gateway.config.ServiceClientProperties;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class GatewayHttpTransport implements AutoCloseable {
    @FunctionalInterface
    public interface ResponseAction<T> {
        T apply(Response response) throws IOException;
    }

    private final RemoteService service;
    private final OkHttpClient http;
    private final HttpUrl base;
    private final JsonMapper mapper;
    private final long maxJsonSize;

    public GatewayHttpTransport(
            RemoteService service, ServiceClientProperties.Endpoint endpoint, long maxJsonSize, JsonMapper mapper
    ) {
        this.service = service;
        this.mapper = mapper;
        this.maxJsonSize = maxJsonSize;
        base = HttpUrl.get(endpoint.baseUrl());
        http = new OkHttpClient.Builder()
                .connectTimeout(endpoint.connectTimeout().toMillis(), TimeUnit.MILLISECONDS)
                .readTimeout(endpoint.readTimeout().toMillis(), TimeUnit.MILLISECONDS)
                .writeTimeout(endpoint.writeTimeout().toMillis(), TimeUnit.MILLISECONDS)
                .callTimeout(endpoint.callTimeout().toMillis(), TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(false)
                .followRedirects(false)
                .followSslRedirects(false)
                .build();
    }

    public HttpUrl url(String... segments) {
        var builder = base.newBuilder();
        for (var segment : segments) {
            if (segment == null || segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("Invalid URL path segment");
            }
            builder.addPathSegment(segment);
        }
        return builder.build();
    }

    public <T> T exchange(Request request, Set<Integer> statuses, ResponseAction<T> action) {
        var call = http.newCall(request);
        try {
            try (var response = call.execute()) {
                if (!statuses.contains(response.code())) {
                    throw remoteError(response, request);
                }
                return action.apply(response);
            } finally {
                call.cancel();
            }
        } catch (IOException exception) {
            var local = cause(exception, ArtifactUploadException.class);
            if (local != null) {
                throw local;
            }
            throw failure(exception instanceof InterruptedIOException
                    ? ErrorCode.DEPENDENCY_TIMEOUT : ErrorCode.DEPENDENCY_UNAVAILABLE, request, exception);
        } catch (RuntimeException exception) {
            var remote = cause(exception, RemoteReadIOException.class);
            if (remote != null) {
                throw failure(remote.getCause() instanceof InterruptedIOException
                        ? ErrorCode.DEPENDENCY_TIMEOUT : ErrorCode.DEPENDENCY_UNAVAILABLE, request, exception);
            }
            throw exception;
        }
    }

    public JsonNode json(Response response, Request request) throws IOException {
        requireType(response, "json", request);
        var bytes = limited(response, maxJsonSize, request, ErrorCode.DEPENDENCY_BAD_RESPONSE);
        try {
            var node = mapper.readTree(bytes);
            if (node == null) {
                throw new IllegalArgumentException("Empty JSON response");
            }
            return node;
        } catch (RuntimeException exception) {
            throw badResponse(request, exception);
        }
    }

    public <T> T decode(JsonNode node, Class<T> type, Request request) {
        try {
            return mapper.treeToValue(node, type);
        } catch (RuntimeException exception) {
            throw badResponse(request, exception);
        }
    }

    public byte[] encode(Object value) {
        return mapper.writeValueAsBytes(value);
    }

    public <T> T binary(Response response, Request request, long limit, Function<InputStream, T> action) throws IOException {
        requireType(response, "octet-stream", request);
        if (response.body().contentLength() > limit) {
            throw failure(ErrorCode.PAYLOAD_TOO_LARGE, request, null);
        }
        try (var input = new FilterInputStream(response.body().byteStream()) {
            private long received;

            @Override
            public int read() throws IOException {
                try {
                    int value = in.read();
                    count(value < 0 ? 0 : 1);
                    return value;
                } catch (IOException exception) {
                    throw new RemoteReadIOException(exception);
                }
            }

            @Override
            public int read(byte[] bytes, int offset, int length) throws IOException {
                try {
                    int count = in.read(bytes, offset, length);
                    count(Math.max(count, 0));
                    return count;
                } catch (IOException exception) {
                    throw new RemoteReadIOException(exception);
                }
            }

            private void count(int count) {
                if (count > limit - received) {
                    throw failure(ErrorCode.PAYLOAD_TOO_LARGE, request, null);
                }
                received += count;
            }

            @Override
            public long skip(long count) throws IOException {
                if (count <= 0) {
                    return 0;
                }
                var buffer = new byte[(int) Math.min(8192, count)];
                long skipped = 0;
                while (skipped < count) {
                    int read = read(buffer, 0, (int) Math.min(buffer.length, count - skipped));
                    if (read < 0) {
                        break;
                    }
                    skipped += read;
                }
                return skipped;
            }
        }) {
            return action.apply(input);
        }
    }

    public RemoteServiceException badResponse(Request request, Throwable cause) {
        return failure(ErrorCode.DEPENDENCY_BAD_RESPONSE, request, cause);
    }

    private RemoteServiceException failure(ErrorCode code, Request request, Throwable cause) {
        return new RemoteServiceException(service, code, request.method().equals("POST"), cause);
    }

    private void requireType(Response response, String subtype, Request request) {
        var type = response.body().contentType();
        var encoding = response.header("Content-Encoding");
        if (type == null || !type.type().equals("application") || !type.subtype().equals(subtype)
                || (encoding != null && !encoding.equalsIgnoreCase("identity"))) {
            throw badResponse(request, null);
        }
    }

    private byte[] limited(Response response, long limit, Request request, ErrorCode code) throws IOException {
        if (response.body().contentLength() > limit) {
            throw failure(code, request, null);
        }
        var result = new ByteArrayOutputStream();
        try (var input = response.body().byteStream()) {
            var buffer = new byte[8192];
            long size = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (count > limit - size) {
                    throw failure(code, request, null);
                }
                result.write(buffer, 0, count);
                size += count;
            }
        }
        return result.toByteArray();
    }

    private RemoteServiceException remoteError(Response response, Request request) {
        ApiError envelope = null;
        try {
            requireType(response, "json", request);
            var bytes = limited(response, 16 * 1024, request, ErrorCode.DEPENDENCY_BAD_RESPONSE);
            var wire = mapper.readTree(bytes);
            if (wire != null && wire.has("status") && wire.get("status").isIntegralNumber()
                    && wire.get("status").intValue() == response.code()) {
                envelope = mapper.treeToValue(wire, ApiError.class);
            }
        } catch (IOException | RuntimeException ignored) {
            // Не доверяем HTML, большим телам и произвольным сообщениям ошибок чужого сервиса.
        }
        int status = response.code();
        boolean valid = envelope != null && envelope.status() == status;
        ErrorCode code = switch (status) {
            case 400, 404, 409, 413, 415 -> valid ? envelope.code() : ErrorCode.DEPENDENCY_BAD_RESPONSE;
            case 408, 504 -> ErrorCode.DEPENDENCY_TIMEOUT;
            case 429 -> ErrorCode.SERVICE_BUSY;
            case 502 -> ErrorCode.DEPENDENCY_BAD_RESPONSE;
            case 503 -> valid && envelope.code() == ErrorCode.SERVICE_BUSY
                    ? ErrorCode.SERVICE_BUSY : ErrorCode.DEPENDENCY_UNAVAILABLE;
            default -> status >= 500 ? ErrorCode.DEPENDENCY_UNAVAILABLE : ErrorCode.DEPENDENCY_BAD_RESPONSE;
        };
        boolean unknown = request.method().equals("POST") && !(status >= 400 && status < 500)
                && !(valid && envelope.code() == ErrorCode.SERVICE_BUSY);
        return new RemoteServiceException(service, code, unknown, null);
    }

    private static <T extends Throwable> T cause(Throwable exception, Class<T> type) {
        for (int i = 0; exception != null && i < 32; i++, exception = exception.getCause()) {
            if (type.isInstance(exception)) {
                return type.cast(exception);
            }
        }
        return null;
    }

    @Override
    public void close() {
        http.dispatcher().cancelAll();
        http.dispatcher().executorService().shutdown();
        http.connectionPool().evictAll();
    }

    private static final class RemoteReadIOException extends IOException {
        private RemoteReadIOException(IOException cause) {
            super("Remote binary stream failed", cause);
        }
    }
}
