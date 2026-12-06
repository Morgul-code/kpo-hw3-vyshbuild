package ru.hse.vyshbuild.gateway.controller;

import jakarta.validation.Valid;
import java.io.IOException;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import ru.hse.vyshbuild.contracts.ApiPaths;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;
import ru.hse.vyshbuild.contracts.submission.SubmissionResponse;
import ru.hse.vyshbuild.contracts.submission.SubmissionResult;
import ru.hse.vyshbuild.gateway.client.ArtifactUpload;
import ru.hse.vyshbuild.gateway.service.SubmissionRegistry;
import ru.hse.vyshbuild.gateway.service.SubmissionService;

@RestController
public class SubmissionController {
    private final SubmissionService service;
    private final SubmissionRegistry registry;

    public SubmissionController(SubmissionService service, SubmissionRegistry registry) {
        this.service = service;
        this.registry = registry;
    }

    @PostMapping(
            path = ApiPaths.SUBMISSIONS,
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<SubmissionResult> submit(
            @Valid @RequestPart("metadata") SubmissionMetadata metadata,
            @RequestPart("file") MultipartFile file
    ) throws IOException {
        try (var input = file.getInputStream()) {
            var upload = new ArtifactUpload(file.getOriginalFilename(), file.getContentType(), input);
            var result = service.submit(metadata, upload, file.getSize());
            return ResponseEntity.created(URI.create(ApiPaths.SUBMISSIONS + "/" + result.submission().submissionId()))
                    .body(result);
        }
    }

    @GetMapping(path = ApiPaths.SUBMISSION, produces = MediaType.APPLICATION_JSON_VALUE)
    public SubmissionResponse get(@PathVariable UUID submissionId) {
        return registry.get(submissionId);
    }

    @PostMapping(path = ApiPaths.SUBMISSION_RETRY, produces = MediaType.APPLICATION_JSON_VALUE)
    public SubmissionResult retry(@PathVariable UUID submissionId) {
        return service.retry(submissionId);
    }
}
