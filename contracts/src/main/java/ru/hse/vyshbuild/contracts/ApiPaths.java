package ru.hse.vyshbuild.contracts;

public final class ApiPaths {
    public static final String SUBMISSIONS = "/api/submissions";
    public static final String SUBMISSION = SUBMISSIONS + "/{submissionId}";
    public static final String SUBMISSION_RETRY = SUBMISSION + "/retry";
    public static final String SUBMISSION_REPORT = SUBMISSION + "/report";
    public static final String ASSIGNMENT_REPORTS = "/api/assignments/{assignmentId}/reports";
    public static final String ASSIGNMENT_SUMMARY = "/api/assignments/{assignmentId}/summary";

    public static final String ARTIFACTS = "/internal/artifacts";
    public static final String ARTIFACT = ARTIFACTS + "/{artifactId}";
    public static final String ARTIFACT_CONTENT = ARTIFACT + "/content";

    public static final String ANALYSES = "/internal/analyses";
    public static final String BUILD_REPORT = "/internal/reports/{reportId}";
    public static final String BUILD_REPORT_BY_SUBMISSION = "/internal/submissions/{submissionId}/report";
    public static final String BUILD_REPORTS_BY_ASSIGNMENT = "/internal/assignments/{assignmentId}/reports";

    private ApiPaths() {
    }
}
