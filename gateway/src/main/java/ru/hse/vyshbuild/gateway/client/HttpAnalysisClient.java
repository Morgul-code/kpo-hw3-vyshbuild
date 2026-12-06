package ru.hse.vyshbuild.gateway.client;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okio.BufferedSink;
import ru.hse.vyshbuild.contracts.analysis.AnalysisRequest;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;
import tools.jackson.databind.JsonNode;

public class HttpAnalysisClient implements AnalysisClient {
    private final GatewayHttpTransport transport;

    public HttpAnalysisClient(GatewayHttpTransport transport) {
        this.transport = transport;
    }

    @Override
    public BuildReportResponse analyze(AnalysisRequest request) {
        ResponseContracts.request(request);
        var content = RequestBody.create(transport.encode(request), MediaType.get("application/json"));
        var once = new RequestBody() {
            @Override
            public MediaType contentType() {
                return content.contentType();
            }

            @Override
            public long contentLength() throws IOException {
                return content.contentLength();
            }

            @Override
            public boolean isOneShot() {
                return true;
            }

            @Override
            public void writeTo(BufferedSink sink) throws IOException {
                content.writeTo(sink);
            }
        };
        var http = json(transport.url("internal", "analyses")).post(once).build();
        return transport.exchange(http, Set.of(200, 201), response -> {
            var report = report(transport.json(response, http), http);
            if (!report.submissionId().equals(request.submissionId()) || !report.artifactId().equals(request.artifactId())
                    || !report.metadata().equals(request.metadata())) {
                throw transport.badResponse(http, null);
            }
            return report;
        });
    }

    @Override
    public BuildReportResponse report(UUID reportId) {
        Objects.requireNonNull(reportId, "reportId");
        var http = json(transport.url("internal", "reports", reportId.toString())).get().build();
        return transport.exchange(http, Set.of(200), response -> {
            var report = report(transport.json(response, http), http);
            if (!reportId.equals(report.reportId())) {
                throw transport.badResponse(http, null);
            }
            return report;
        });
    }

    @Override
    public Optional<BuildReportResponse> findBySubmission(UUID submissionId) {
        Objects.requireNonNull(submissionId, "submissionId");
        var http = json(transport.url("internal", "submissions", submissionId.toString(), "report")).get().build();
        try {
            return Optional.of(transport.exchange(http, Set.of(200), response -> {
                var report = report(transport.json(response, http), http);
                if (!submissionId.equals(report.submissionId())) {
                    throw transport.badResponse(http, null);
                }
                return report;
            }));
        } catch (RemoteServiceException exception) {
            if (exception.getCode() == ErrorCode.NOT_FOUND) {
                return Optional.empty();
            }
            throw exception;
        }
    }

    @Override
    public List<BuildReportResponse> reportsByAssignment(String assignmentId) {
        ResponseContracts.assignment(assignmentId);
        var http = json(transport.url("internal", "assignments", assignmentId, "reports")).get().build();
        return transport.exchange(http, Set.of(200), response -> {
            var wire = transport.json(response, http);
            if (!wire.isArray()) {
                throw transport.badResponse(http, null);
            }
            var reports = new ArrayList<BuildReportResponse>();
            var ids = new HashSet<UUID>();
            var submissions = new HashSet<UUID>();
            for (var entry : wire) {
                var report = report(entry, http);
                if (!assignmentId.equals(report.metadata().assignmentId())
                        || !ids.add(report.reportId()) || !submissions.add(report.submissionId())) {
                    throw transport.badResponse(http, null);
                }
                reports.add(report);
            }
            return List.copyOf(reports);
        });
    }

    private BuildReportResponse report(JsonNode wire, Request request) {
        var report = transport.decode(wire, BuildReportResponse.class, request);
        if (!ResponseContracts.report(report, wire)) {
            throw transport.badResponse(request, null);
        }
        return report;
    }

    private Request.Builder json(okhttp3.HttpUrl url) {
        return new Request.Builder().url(url).header("Accept", "application/json").header("Accept-Encoding", "identity");
    }

    @Override
    public void close() {
        transport.close();
    }
}
