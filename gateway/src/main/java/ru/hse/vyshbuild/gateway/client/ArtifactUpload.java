package ru.hse.vyshbuild.gateway.client;

import java.io.InputStream;
import java.util.Objects;
import org.springframework.http.MediaType;

public record ArtifactUpload(String filename, String contentType, InputStream content) {
    public ArtifactUpload {
        if (!ResponseContracts.filename(filename)) {
            throw new IllegalArgumentException("Invalid upload filename");
        }
        Objects.requireNonNull(content, "content");
        if (contentType == null || contentType.isBlank()) {
            contentType = MediaType.APPLICATION_OCTET_STREAM_VALUE;
        }
        if (contentType.length() > 255 || contentType.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid upload content type");
        }
        var type = MediaType.parseMediaType(contentType);
        if (type.isWildcardType() || type.isWildcardSubtype()) {
            throw new IllegalArgumentException("Upload media type must not contain a wildcard");
        }
        contentType = type.toString();
    }
}
