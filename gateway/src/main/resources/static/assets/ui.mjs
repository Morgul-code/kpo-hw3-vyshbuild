export const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

const submissionStatuses = {
    RECEIVED: ["Принята", "pending"],
    STORED: ["Файл сохранён", "pending"],
    ANALYZING: ["Проверяется", "pending"],
    COMPLETED: ["Завершена", "neutral"],
    ERROR: ["Техническая ошибка", "warning"],
};
const checkStatuses = {
    PASSED: ["Пройдена", "good"],
    FAILED: ["Не пройдена", "bad"],
    SKIPPED: ["Пропущена", "neutral"],
};

export function statusLabel(status) {
    return Object.hasOwn(submissionStatuses, status) ? submissionStatuses[status] : ["Неизвестный статус", "neutral"];
}

export function resultLabel(report) {
    if (!report) return ["Нет отчёта", "neutral"];
    return report.status === "PASSED" ? ["Проверки пройдены", "good"] : ["Проверки не пройдены", "bad"];
}

export function checkLabel(status) {
    return Object.hasOwn(checkStatuses, status) ? checkStatuses[status] : ["Неизвестный статус", "neutral"];
}

export function validAssignment(id) {
    return typeof id === "string" && id.trim().length > 0 && id.length <= 128 && ![".", ".."].includes(id)
        && !/[/\\;\u0000-\u001f\u007f-\u009f]/.test(id);
}

export function canRetry(submission) {
    return Boolean(submission.artifactId) && ["STORED", "ANALYZING", "ERROR"].includes(submission.status);
}

export function filterSubmissions(submissions, filter) {
    return submissions.filter(({ submission, report }) => {
        switch (filter) {
            case "ALL": return true;
            case "PENDING": return ["RECEIVED", "STORED", "ANALYZING"].includes(submission.status);
            case "ERROR": return submission.status === "ERROR";
            case "PASSED": return submission.status === "COMPLETED" && report?.status === "PASSED";
            case "FAILED": return submission.status === "COMPLETED" && report?.status === "FAILED";
            default: return false;
        }
    });
}

export function summarize(submissions) {
    const summary = { total: submissions.length, pending: 0, completed: 0, errored: 0, passed: 0, failed: 0 };
    for (const { submission, report } of submissions) {
        if (submission.status === "ERROR") summary.errored++;
        else if (["RECEIVED", "STORED", "ANALYZING"].includes(submission.status)) summary.pending++;
        else if (submission.status === "COMPLETED" && ["PASSED", "FAILED"].includes(report?.status)) {
            summary.completed++;
            summary[report.status === "PASSED" ? "passed" : "failed"]++;
        } else {
            throw new Error("Получены несогласованные данные сдач. Обновите список.");
        }
    }
    return summary;
}

export function formatTime(value) {
    const time = new Date(value);
    if (!value || Number.isNaN(time.getTime())) return "—";
    return new Intl.DateTimeFormat("ru-RU", { dateStyle: "short", timeStyle: "medium" }).format(time);
}

// Данные API никогда не вставляются через innerHTML или шаблоны HTML.
export function element(tag, text, className) {
    const node = document.createElement(tag);
    if (text !== undefined) node.textContent = text;
    if (className) node.className = className;
    return node;
}

export function badge([text, tone]) {
    return element("span", text, `badge badge-${tone}`);
}

export function renderSummary(container, submissions) {
    const counts = summarize(submissions);
    container.replaceChildren();
    for (const [key, label, tone] of [
        ["total", "Всего попыток", ""], ["pending", "Ожидают / проверяются", ""],
        ["completed", "Завершены", ""], ["errored", "Технические ошибки", "warning"],
        ["passed", "Успешные проверки", "good"], ["failed", "Не прошли проверки", "bad"],
    ]) {
        const stat = element("div", undefined, `stat stat-${tone}`);
        stat.append(element("span", String(counts[key]), "stat-value"), element("span", label, "stat-label"));
        container.append(stat);
    }
}
