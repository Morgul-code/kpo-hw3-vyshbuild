package ru.hse.vyshbuild.gateway.client;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import okhttp3.Headers;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.Request;
import okhttp3.RequestBody;
import okio.BufferedSink;
import org.springframework.http.ContentDisposition;
import ru.hse.vyshbuild.contracts.artifact.ArtifactResponse;
import ru.hse.vyshbuild.contracts.error.ErrorCode;

public class HttpStoreClient implements StoreClient {
    private final GatewayHttpTransport transport;
    private final long maxUploadSize;
    private final long maxDownloadSize;

    public HttpStoreClient(GatewayHttpTransport transport, long maxUploadSize, long maxDownloadSize) {
        this.transport = transport;
        this.maxUploadSize = maxUploadSize;
        this.maxDownloadSize = maxDownloadSize;
    }

    @Override
    public ArtifactResponse upload(ArtifactUpload upload) {
        Objects.requireNonNull(upload, "upload");
        var content = new UploadBody(upload);
        var disposition = ContentDisposition.formData().name("file").filename(upload.filename()).build().toString();
        var headers = new Headers.Builder().addUnsafeNonAscii("Content-Disposition", disposition).build();
        var multipart = new MultipartBody.Builder().setType(MultipartBody.FORM).addPart(headers, content).build();
        var request = new Request.Builder().url(transport.url("internal", "artifacts"))
                .header("Accept", "application/json").header("Accept-Encoding", "identity")
                .post(multipart).build();
        return transport.exchange(request, Set.of(201), response -> {
            var artifact = transport.decode(transport.json(response, request), ArtifactResponse.class, request);
            if (!ResponseContracts.artifact(artifact) || !artifact.originalFilename().equals(upload.filename())
                    || !artifact.contentType().equals(upload.contentType()) || artifact.size() != content.written) {
                throw transport.badResponse(request, null);
            }
            return artifact;
        });
    }

    @Override
    public ArtifactResponse metadata(UUID artifactId) {
        Objects.requireNonNull(artifactId, "artifactId");
        var request = new Request.Builder().url(transport.url("internal", "artifacts", artifactId.toString()))
                .header("Accept", "application/json").header("Accept-Encoding", "identity").get().build();
        return transport.exchange(request, Set.of(200), response -> {
            var artifact = transport.decode(transport.json(response, request), ArtifactResponse.class, request);
            if (!ResponseContracts.artifact(artifact) || !artifactId.equals(artifact.artifactId())) {
                throw transport.badResponse(request, null);
            }
            return artifact;
        });
    }

    @Override
    public <T> T withContent(UUID artifactId, Function<InputStream, T> action) {
        Objects.requireNonNull(artifactId, "artifactId");
        Objects.requireNonNull(action, "action");
        var request = new Request.Builder().url(transport.url("internal", "artifacts", artifactId.toString(), "content"))
                .header("Accept", "application/octet-stream").header("Accept-Encoding", "identity").get().build();
        return transport.exchange(request, Set.of(200),
                response -> transport.binary(response, request, maxDownloadSize, action));
    }

    @Override
    public void close() {
        transport.close();
    }

    private final class UploadBody extends RequestBody {
        private final ArtifactUpload upload;
        private long written = -1;

        private UploadBody(ArtifactUpload upload) {
            this.upload = upload;
        }

        @Override
        public MediaType contentType() {
            return MediaType.get(upload.contentType());
        }

        @Override
        public boolean isOneShot() {
            return true;
        }

        @Override
        public void writeTo(BufferedSink sink) throws IOException {
            var buffer = new byte[8192];
            long size = 0;
            while (true) {
                final int count;
                try {
                    count = upload.content().read(buffer);
                } catch (IOException exception) {
                    throw new IOException("Local upload input failed",
                            new ArtifactUploadException(ErrorCode.INTERNAL_ERROR, exception));
                }
                if (count < 0) {
                    break;
                }
                if (count > maxUploadSize - size) {
                    throw new IOException("Local upload limit exceeded",
                            new ArtifactUploadException(ErrorCode.PAYLOAD_TOO_LARGE, null));
                }
                sink.write(buffer, 0, count);
                size += count;
            }
            written = size;
        }
    }
}
