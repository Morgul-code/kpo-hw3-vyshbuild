package ru.hse.vyshbuild.contracts.submission;

public enum SubmissionStatus {
    RECEIVED,
    STORED,
    ANALYZING,
    // Анализ завершён: результат может быть как PASSED, так и FAILED.
    COMPLETED,
    // Техническая ошибка хранения или анализа, а не отрицательный результат проверки.
    ERROR
}
