package ru.hse.vyshbuild.store.controller;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import ru.hse.vyshbuild.contracts.ApiPaths;
import ru.hse.vyshbuild.contracts.artifact.ArtifactResponse;
import ru.hse.vyshbuild.store.service.ArtifactService;

@RestController
public class ArtifactController {
    private final ArtifactService service;

    public ArtifactController(ArtifactService service) {
        this.service = service;
    }

    @PostMapping(
            path = ApiPaths.ARTIFACTS,
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<ArtifactResponse> upload(@RequestPart("file") MultipartFile file) throws IOException {
        try (var input = file.getInputStream()) {
            var artifact = service.store(file.getOriginalFilename(), file.getContentType(), input);
            return ResponseEntity.created(URI.create(ApiPaths.ARTIFACTS + "/" + artifact.artifactId())).body(artifact);
        }
    }

    @GetMapping(path = ApiPaths.ARTIFACT, produces = MediaType.APPLICATION_JSON_VALUE)
    public ArtifactResponse metadata(@PathVariable UUID artifactId) {
        return service.get(artifactId);
    }

    @GetMapping(path = ApiPaths.ARTIFACT_CONTENT, produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public void download(@PathVariable UUID artifactId, HttpServletResponse response) throws IOException {
        // Открываем файл до установки успешных заголовков, чтобы отсутствие файла не превратилось в 200.
        try (var download = service.open(artifactId)) {
            response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
            response.setContentLengthLong(download.metadata().size());
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                    .filename(download.metadata().originalFilename(), StandardCharsets.UTF_8)
                    .build().toString());
            response.setHeader("X-Content-Type-Options", "nosniff");
            download.content().transferTo(response.getOutputStream());
        }
    }
}
