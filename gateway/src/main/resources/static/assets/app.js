import { api } from "./api.mjs";
import { badge, canRetry, checkLabel, element, filterSubmissions, formatTime, renderSummary, resultLabel, statusLabel } from "./ui.mjs";

const byId = id => document.getElementById(id);
let busy = false;
let currentSubmission = null;
let errorSubmissionId = null;
let assignmentSubmissions = [];

function showNotice(message, error = false, details = []) {
    const notice = byId("notice");
    notice.hidden = false;
    notice.className = error ? "notice notice-error" : "notice";
    byId("notice-message").textContent = message;
    const list = byId("notice-violations");
    list.replaceChildren();
    for (const violation of details) {
        list.append(element("li", `${violation.field ?? "Поле"}: ${violation.message ?? "Некорректное значение"}`));
    }
    list.hidden = details.length === 0;
}

async function perform(message, action) {
    if (busy) return;
    busy = true;
    byId("notice").hidden = true;
    byId("notice-open").hidden = true;
    errorSubmissionId = null;
    document.querySelectorAll("button").forEach(button => { button.disabled = true; });
    byId("main").setAttribute("aria-busy", "true");
    byId("progress").textContent = message;
    byId("progress").hidden = false;
    try {
        await action();
    } catch (error) {
        showNotice(error.message || "Не удалось выполнить операцию.", true, error.violations ?? []);
        errorSubmissionId = error.submissionId ?? null;
        byId("notice-open").hidden = !errorSubmissionId;
        byId("notice").focus();
    } finally {
        busy = false;
        document.querySelectorAll("button").forEach(button => { button.disabled = false; });
        byId("main").setAttribute("aria-busy", "false");
        byId("progress").hidden = true;
    }
}

function clearAssignment() {
    byId("assignment-panel").hidden = true;
    assignmentSubmissions = [];
    byId("submission-rows").replaceChildren();
    byId("summary").replaceChildren();
}

function showDetails({ submission, report }, focus = true) {
    currentSubmission = submission;
    byId("submission-id").value = submission.submissionId;
    byId("detail-panel").hidden = false;
    byId("detail-status").replaceChildren(badge(statusLabel(submission.status)), badge(resultLabel(report)));
    byId("retry-analysis").hidden = !canRetry(submission);
    const metadata = byId("detail-metadata");
    metadata.replaceChildren();
    for (const [label, value, mono] of [
        ["Студент", submission.metadata.studentId], ["Задание", submission.metadata.assignmentId],
        ["Время сдачи", formatTime(submission.submittedAt)], ["UUID сдачи", submission.submissionId, true],
        ["UUID артефакта", submission.artifactId ?? "Неизвестен", true],
        ["UUID отчёта", submission.reportId ?? "Не закреплён", true],
    ]) {
        const item = element("div");
        item.append(element("dt", label), element("dd", value, mono ? "mono" : ""));
        metadata.append(item);
    }
    const checks = byId("check-rows");
    checks.replaceChildren();
    byId("checks-panel").hidden = !report;
    if (report) {
        byId("report-note").textContent = `Отчёт от ${formatTime(report.completedAt)}. Это эвристическая проверка, не компиляция.`;
        for (const check of report.checks) {
            const row = element("tr");
            const status = element("td");
            status.append(badge(checkLabel(check.status)));
            row.append(element("td", check.code, "mono"), status, element("td", check.message));
            checks.append(row);
        }
    } else {
        byId("report-note").textContent = submission.status === "COMPLETED"
            ? "Отчёт ещё не загружен или недоступен. Обновите карточку."
            : submission.artifactId
                ? "Отчёт пока не закреплён. Повтор анализа сначала проверит, не был ли он уже сохранён."
                : "Артефакт ещё не сохранён либо его UUID неизвестен. Повтор без известного артефакта невозможен.";
    }
    if (focus) byId("detail-title").focus();
}

async function openSubmission(id) {
    byId("detail-panel").hidden = true;
    const submission = await api.submission(id);
    showDetails({ submission, report: null });
    if (submission.status === "COMPLETED") {
        const report = await api.report(id);
        showDetails({ submission, report }, false);
    }
}

function renderRows() {
    const rows = byId("submission-rows");
    rows.replaceChildren();
    const filtered = filterSubmissions(assignmentSubmissions, byId("status-filter").value);
    byId("empty-results").hidden = filtered.length !== 0;
    byId("empty-results").textContent = assignmentSubmissions.length === 0
        ? "По этому заданию пока нет сдач." : "Нет попыток, соответствующих фильтру.";
    for (const result of filtered) {
        const { submission, report } = result;
        const row = element("tr");
        const status = element("td");
        status.append(badge(statusLabel(submission.status)));
        const outcome = element("td");
        outcome.append(badge(resultLabel(report)));
        const actions = element("td");
        const open = element("button", "Карточка", "button secondary");
        open.type = "button";
        open.disabled = busy;
        open.setAttribute("aria-label", `Открыть сдачу ${submission.submissionId}`);
        open.addEventListener("click", () => {
            if (!busy) showDetails(result);
        });
        actions.append(open);
        row.append(element("td", submission.metadata.studentId), element("td", formatTime(submission.submittedAt)),
            status, outcome, actions);
        rows.append(row);
    }
}

byId("upload-form").addEventListener("submit", event => {
    event.preventDefault();
    perform("Сохраняем ZIP и ждём анализ. Не отправляйте форму повторно…", async () => {
        const metadata = { studentId: byId("student-id").value, assignmentId: byId("upload-assignment").value };
        const file = byId("archive").files[0];
        if (!file || !file.name.toLowerCase().endsWith(".zip")) throw new Error("Выберите ZIP-архив с расширением .zip.");
        clearAssignment();
        byId("detail-panel").hidden = true;
        const result = await api.upload(metadata, file);
        byId("assignment-id").value = metadata.assignmentId;
        showDetails(result);
        showNotice("Сдача зарегистрирована, проверка завершена. Цвет отчёта показывает результат проверок.");
    });
});

byId("assignment-form").addEventListener("submit", event => {
    event.preventDefault();
    perform("Получаем сдачи и отчёты задания…", async () => {
        const id = byId("assignment-id").value;
        clearAssignment();
        const response = await api.assignment(id);
        if (response.assignmentId !== id || !Array.isArray(response.submissions)) {
            throw new Error("Gateway вернул неожиданные данные задания.");
        }
        // Таблица и счётчики строятся из одного снимка: параллельные сдачи не рассинхронизируют два GET.
        renderSummary(byId("summary"), response.submissions);
        assignmentSubmissions = response.submissions;
        byId("assignment-title").textContent = `Задание: ${id}`;
        byId("status-filter").value = "ALL";
        renderRows();
        byId("assignment-panel").hidden = false;
        byId("assignment-title").focus();
    });
});

byId("lookup-form").addEventListener("submit", event => {
    event.preventDefault();
    perform("Получаем карточку сдачи…", () => openSubmission(byId("submission-id").value));
});
byId("status-filter").addEventListener("change", renderRows);
byId("refresh-detail").addEventListener("click", () => {
    if (currentSubmission) perform("Обновляем карточку…", () => openSubmission(currentSubmission.submissionId));
});
byId("retry-analysis").addEventListener("click", () => {
    if (!currentSubmission || !canRetry(currentSubmission)) return;
    perform("Ищем сохранённый отчёт; при его отсутствии повторяем анализ…", async () => {
        clearAssignment();
        const result = await api.retry(currentSubmission.submissionId);
        showDetails(result);
        showNotice("Сдача восстановлена. Артефакт не загружался повторно.");
    });
});
byId("notice-open").addEventListener("click", () => {
    if (errorSubmissionId) {
        const id = errorSubmissionId;
        perform("Получаем состояние зарегистрированной сдачи…", () => openSubmission(id));
    }
});
