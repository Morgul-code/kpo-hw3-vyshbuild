package ru.hse.vyshbuild.analysis.service;

public class AnalysisConflictException extends RuntimeException {
    public AnalysisConflictException() {
        super("Submission already has a report for different input");
    }
}
