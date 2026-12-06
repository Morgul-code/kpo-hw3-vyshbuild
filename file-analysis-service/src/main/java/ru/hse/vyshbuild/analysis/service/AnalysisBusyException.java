package ru.hse.vyshbuild.analysis.service;

public class AnalysisBusyException extends RuntimeException {
    public AnalysisBusyException() {
        super("All analysis slots are occupied");
    }
}
