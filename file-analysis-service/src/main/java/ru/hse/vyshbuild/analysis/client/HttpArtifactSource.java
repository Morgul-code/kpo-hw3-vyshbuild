package ru.hse.vyshbuild.analysis.client;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.http.MediaType;
import ru.hse.vyshbuild.analysis.config.StoreClientProperties;
import ru.hse.vyshbuild.contracts.ApiPaths;

import static ru.hse.vyshbuild.analysis.client.ArtifactStoreException.Reason;

public class HttpArtifactSource implements ArtifactSource {
    private final StoreClientProperties properties;

    public HttpArtifactSource(StoreClientProperties properties) {
        this.properties = Objects.requireNonNull(properties, "properties");
    }

    @Override
    public <T> T withContent(UUID artifactId, Function<InputStream, T> action) {
        Objects.requireNonNull(artifactId, "artifactId");
        Objects.requireNonNull(action, "action");
        var base = properties.baseUrl().toString().replaceAll("/+$", "");
        var uri = URI.create(base + ApiPaths.ARTIFACT_CONTENT.replace("{artifactId}", artifactId.toString()));
        long started = System.nanoTime();
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) uri.toURL().openConnection();
            connection.setRequestMethod("GET");
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout((int) Math.min(
                    properties.connectTimeout().toMillis(), properties.downloadTimeout().toMillis()));
            connection.setReadTimeout((int) Math.min(
                    properties.readTimeout().toMillis(), properties.downloadTimeout().toMillis()));
            connection.setRequestProperty("Accept", MediaType.APPLICATION_OCTET_STREAM_VALUE);
            connection.setRequestProperty("Accept-Encoding", "identity");
            validateStatus(connection.getResponseCode());
            validateHeaders(connection);
            try (var input = new RemoteInput(connection.getInputStream(), connection, started)) {
                return action.apply(input);
            }
        } catch (IOException exception) {
            throw new ArtifactStoreException(reason(exception), "Could not read artifact from Store", exception);
        } catch (RuntimeException exception) {
            var failure = remoteFailure(exception);
            if (failure != null) {
                throw new ArtifactStoreException(failure.reason, "Could not finish Store download", exception);
            }
            throw exception;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static void validateStatus(int status) {
        if (status == 200) {
            return;
        }
        var reason = switch (status) {
            case 404 -> Reason.NOT_FOUND;
            case 408, 504 -> Reason.TIMEOUT;
            case 429, 500, 502, 503 -> Reason.UNAVAILABLE;
            default -> Reason.BAD_RESPONSE;
        };
        throw new ArtifactStoreException(reason, "Unexpected Store HTTP status: " + status);
    }

    private static void validateHeaders(HttpURLConnection connection) {
        var type = connection.getContentType();
        try {
            var mediaType = MediaType.parseMediaType(type == null ? "" : type);
            if (!mediaType.getType().equals("application") || !mediaType.getSubtype().equals("octet-stream")) {
                throw new IllegalArgumentException("Unexpected media type");
            }
        } catch (IllegalArgumentException exception) {
            throw new ArtifactStoreException(Reason.BAD_RESPONSE, "Store did not return binary content", exception);
        }
        var encoding = connection.getHeaderField("Content-Encoding");
        if (encoding != null && !encoding.equalsIgnoreCase("identity")) {
            throw new ArtifactStoreException(Reason.BAD_RESPONSE, "Unexpected Store content encoding");
        }
    }

    private static Reason reason(IOException exception) {
        if (exception instanceof RemoteIOException remote) {
            return remote.reason;
        }
        return exception instanceof SocketTimeoutException ? Reason.TIMEOUT : Reason.UNAVAILABLE;
    }

    private static RemoteIOException remoteFailure(Throwable exception) {
        for (int i = 0; exception != null && i < 32; i++, exception = exception.getCause()) {
            if (exception instanceof RemoteIOException remote) {
                return remote;
            }
        }
        return null;
    }

    private final class RemoteInput extends FilterInputStream {
        private final HttpURLConnection connection;
        private final long started;
        private final long expectedSize;
        private long received;

        private RemoteInput(InputStream input, HttpURLConnection connection, long started) {
            super(input);
            this.connection = connection;
            this.started = started;
            expectedSize = connection.getContentLengthLong();
        }

        @Override
        public int read() throws IOException {
            checkDeadline();
            try {
                int value = in.read();
                afterRead(value < 0 ? -1 : 1);
                return value;
            } catch (IOException exception) {
                throw wrap(exception);
            }
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            checkDeadline();
            try {
                int count = in.read(bytes, offset, length);
                afterRead(count);
                return count;
            } catch (IOException exception) {
                throw wrap(exception);
            }
        }

        private void afterRead(int count) throws RemoteIOException {
            checkDeadline();
            if (count < 0) {
                if (expectedSize >= 0 && received != expectedSize) {
                    throw new RemoteIOException(Reason.UNAVAILABLE, "Store response body is truncated", null);
                }
            } else {
                received += count;
            }
        }

        private void checkDeadline() throws RemoteIOException {
            // Проверка между чтениями дополняет socket read timeout: медленная отдача не длится бесконечно.
            if (System.nanoTime() - started > properties.downloadTimeout().toNanos()) {
                throw new RemoteIOException(Reason.TIMEOUT, "Store download time budget exceeded", null);
            }
        }

        private RemoteIOException wrap(IOException exception) {
            return exception instanceof RemoteIOException remote ? remote
                    : new RemoteIOException(reason(exception), "Store stream read failed", exception);
        }

        @Override
        public void close() throws IOException {
            // При отказе по лимиту не дочитываем большой ответ ради повторного использования соединения.
            connection.disconnect();
            super.close();
        }
    }

    private static final class RemoteIOException extends IOException {
        private final Reason reason;

        private RemoteIOException(Reason reason, String message, Throwable cause) {
            super(message, cause);
            this.reason = reason;
        }
    }
}
