import { UUID_PATTERN, validAssignment } from "./ui.mjs";

export class ApiFailure extends Error {
    constructor(message, { status = 0, submissionId = null, violations = [] } = {}) {
        super(message);
        this.status = status;
        this.submissionId = UUID_PATTERN.test(submissionId ?? "") ? submissionId : null;
        this.violations = Array.isArray(violations) ? violations.filter(item => item && typeof item === "object") : [];
    }
}

export async function request(path, { method = "GET", body } = {}) {
    let response;
    try {
        response = await fetch(path, {
            method, body, headers: { Accept: "application/json" },
            signal: AbortSignal.timeout(130_000), redirect: "error", cache: "no-store",
        });
    } catch {
        throw new ApiFailure(method === "POST"
            ? "Ответ Gateway не получен. Операция могла выполниться. Не отправляйте файл повторно вслепую: сначала проверьте известную сдачу."
            : "Не удалось получить ответ Gateway. Проверьте соединение и обновите данные вручную.");
    }
    const type = response.headers.get("Content-Type")?.split(";")[0].trim().toLowerCase();
    let data;
    try {
        if (type !== "application/json") throw new Error("not JSON");
        data = await response.json();
        if (!data || typeof data !== "object") throw new Error("empty JSON");
    } catch {
        throw new ApiFailure(`Gateway вернул ответ неожиданного формата (HTTP ${response.status}).`
            + (method === "POST" ? " Операция могла выполниться; не повторяйте загрузку автоматически." : ""),
        { status: response.status });
    }
    if (!response.ok) {
        throw new ApiFailure(typeof data.message === "string" ? data.message : `Ошибка HTTP ${response.status}`, {
            status: response.status, submissionId: data.submissionId, violations: data.violations,
        });
    }
    return data;
}

function submissionPath(id) {
    if (!UUID_PATTERN.test(id)) throw new ApiFailure("Укажите UUID сдачи в стандартном формате.");
    return `/api/submissions/${encodeURIComponent(id)}`;
}

export const api = {
    submission: id => request(submissionPath(id)),
    report: id => request(`${submissionPath(id)}/report`),
    retry: id => request(`${submissionPath(id)}/retry`, { method: "POST" }),
    assignment(id) {
        requireAssignment(id);
        return request(`/api/assignments/${encodeURIComponent(id)}/reports`);
    },
    upload(metadata, file) {
        requireAssignment(metadata.assignmentId);
        const body = new FormData();
        body.append("metadata", new Blob([JSON.stringify(metadata)], { type: "application/json" }));
        body.append("file", file);
        // Content-Type с boundary устанавливает браузер, не вызывающий код.
        return request("/api/submissions", { method: "POST", body });
    },
};

function requireAssignment(id) {
    if (!validAssignment(id)) throw new ApiFailure("Укажите безопасный идентификатор задания длиной от 1 до 128 символов.");
}
