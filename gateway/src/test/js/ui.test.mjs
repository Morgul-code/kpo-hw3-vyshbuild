import assert from "node:assert/strict";
import { afterEach, test } from "node:test";
import { api, ApiFailure, request } from "../../main/resources/static/assets/api.mjs";
import { canRetry, checkLabel, filterSubmissions, formatTime, statusLabel, summarize, validAssignment } from "../../main/resources/static/assets/ui.mjs";

const ID = "11111111-1111-1111-1111-111111111111";
const originalFetch = globalThis.fetch;
afterEach(() => { globalThis.fetch = originalFetch; });

function result(status, build = null, artifactId = "artifact") {
    return { submission: { status, artifactId }, report: build ? { status: build } : null };
}

test("summary counts all attempts and separates red builds from technical errors", () => {
    const submissions = [
        result("RECEIVED"), result("STORED"), result("ANALYZING"), result("ERROR"),
        result("COMPLETED", "PASSED"), result("COMPLETED", "PASSED"), result("COMPLETED", "FAILED"),
    ];
    assert.deepEqual(summarize(submissions), { total: 7, pending: 3, completed: 3, errored: 1, passed: 2, failed: 1 });
    assert.equal(submissions.length, 7);
});

test("empty assignment has explicit zero counts", () => {
    assert.deepEqual(summarize([]), { total: 0, pending: 0, completed: 0, errored: 0, passed: 0, failed: 0 });
});

for (const value of [result("COMPLETED"), result("COMPLETED", "UNKNOWN"), result("UNKNOWN")]) {
    test(`inconsistent snapshot is rejected: ${JSON.stringify(value)}`, () => {
        assert.throws(() => summarize([value]), /несогласованные/);
    });
}

test("filters preserve original list and order without mixing technical and build failures", () => {
    const submissions = [result("ERROR"), result("COMPLETED", "FAILED"), result("ANALYZING"), result("COMPLETED", "PASSED")];
    assert.deepEqual(filterSubmissions(submissions, "ALL"), submissions);
    assert.deepEqual(filterSubmissions(submissions, "ERROR"), [submissions[0]]);
    assert.deepEqual(filterSubmissions(submissions, "FAILED"), [submissions[1]]);
    assert.deepEqual(filterSubmissions(submissions, "PENDING"), [submissions[2]]);
    assert.deepEqual(filterSubmissions(submissions, "PASSED"), [submissions[3]]);
    assert.deepEqual(filterSubmissions(submissions, "UNKNOWN"), []);
    assert.equal(submissions.length, 4);
});

for (const status of ["STORED", "ANALYZING", "ERROR"]) {
    test(`retry requires a known artifact: ${status}`, () => {
        assert.equal(canRetry({ status, artifactId: ID }), true);
        assert.equal(canRetry({ status, artifactId: null }), false);
    });
}

test("received and completed submissions never offer another analysis", () => {
    assert.equal(canRetry({ status: "RECEIVED", artifactId: null }), false);
    assert.equal(canRetry({ status: "COMPLETED", artifactId: ID }), false);
});

test("unknown statuses cannot become CSS classes or prototype properties", () => {
    for (const status of ["<script>alert(1)</script>", "__proto__", "constructor", "toString"]) {
        assert.deepEqual(statusLabel(status), ["Неизвестный статус", "neutral"]);
        assert.deepEqual(checkLabel(status), ["Неизвестный статус", "neutral"]);
    }
    assert.deepEqual(checkLabel("SKIPPED"), ["Пропущена", "neutral"]);
});

test("invalid dates have a safe fallback", () => {
    for (const value of [null, undefined, "", "not a date"]) assert.equal(formatTime(value), "—");
    assert.notEqual(formatTime("2026-12-06T12:00:00Z"), "—");
});

for (const value of [null, "", " ", ".", "..", "a/b", "a\\b", "a;b", "hw\n3", "x\u0085", "a".repeat(129)]) {
    test(`unsafe assignment rejected: ${JSON.stringify(value)}`, () => {
        assert.equal(validAssignment(value), false);
    });
}

test("Unicode and special but safe URL characters are supported", async () => {
    const id = "ДЗ ?#%+";
    let path;
    globalThis.fetch = async value => {
        path = value;
        return Response.json({ assignmentId: id, submissions: [] });
    };
    assert.equal(validAssignment(id), true);
    await api.assignment(id);
    assert.equal(path, `/api/assignments/${encodeURIComponent(id)}/reports`);
});

test("unsafe paths are rejected without any HTTP request", () => {
    globalThis.fetch = () => { throw new Error("must not fetch"); };
    assert.throws(() => api.submission("../secret"), ApiFailure);
    assert.throws(() => api.retry("not-a-uuid"), ApiFailure);
    assert.throws(() => api.assignment(".."), ApiFailure);
});

test("upload sends JSON metadata as a multipart part and lets browser set boundary", async () => {
    let captured;
    globalThis.fetch = async (path, options) => {
        captured = { path, options };
        return Response.json({ submission: { submissionId: ID } }, { status: 201 });
    };
    const metadata = { studentId: "студент-1", assignmentId: "ДЗ-3" };
    const file = new File(["zip bytes"], "работа.zip", { type: "application/zip" });
    await api.upload(metadata, file);
    assert.equal(captured.path, "/api/submissions");
    assert.equal(captured.options.method, "POST");
    assert.equal(captured.options.headers["Content-Type"], undefined);
    assert.equal(captured.options.body.get("metadata").type, "application/json");
    assert.deepEqual(JSON.parse(await captured.options.body.get("metadata").text()), metadata);
    assert.equal(captured.options.body.get("file").name, "работа.zip");
});

test("retry sends one POST without another multipart upload", async () => {
    const calls = [];
    globalThis.fetch = async (path, options) => {
        calls.push({ path, options });
        return Response.json({ submission: { submissionId: ID } });
    };
    await api.retry(ID);
    assert.equal(calls.length, 1);
    assert.equal(calls[0].path, `/api/submissions/${ID}/retry`);
    assert.equal(calls[0].options.method, "POST");
    assert.equal(calls[0].options.body, undefined);
});

test("API errors retain safe partial submission ID and field violations", async () => {
    globalThis.fetch = async () => Response.json({
        message: "Сервис недоступен", submissionId: ID, violations: [{ field: "file", message: "Ошибка" }, null],
    }, { status: 503 });
    await assert.rejects(() => request("/api/submissions"), error => {
        assert.equal(error.status, 503);
        assert.equal(error.submissionId, ID);
        assert.equal(error.violations.length, 1);
        return true;
    });
    assert.equal(new ApiFailure("error", { submissionId: "<script>" }).submissionId, null);
});

test("HTML/proxy response is not reflected as an error message", async () => {
    globalThis.fetch = async () => new Response("<script>alert(1)</script>", {
        status: 502, headers: { "Content-Type": "text/html" },
    });
    await assert.rejects(() => request("/api/submissions"), error => {
        assert.equal(error.status, 502);
        assert.doesNotMatch(error.message, /<script>/);
        return true;
    });
});

test("invalid JSON and empty bodies are reported as unexpected responses", async () => {
    for (const body of ["not-json", "null", ""]) {
        globalThis.fetch = async () => new Response(body, { status: 200, headers: { "Content-Type": "application/json" } });
        await assert.rejects(() => request("/api/submissions"), /неожиданного формата/);
    }
});

test("failed POST is never retried and warns about uncertain outcome", async () => {
    let calls = 0;
    globalThis.fetch = async () => { calls++; throw new TypeError("network failure"); };
    await assert.rejects(() => api.retry(ID), /Операция могла выполниться/);
    assert.equal(calls, 1);
});

test("reads use explicit JSON, reject redirects and bypass browser cache", async () => {
    let options;
    globalThis.fetch = async (_, value) => { options = value; return Response.json({}); };
    await api.report(ID);
    assert.equal(options.headers.Accept, "application/json");
    assert.equal(options.redirect, "error");
    assert.equal(options.cache, "no-store");
    assert.equal(options.method, "GET");
    assert.ok(options.signal instanceof AbortSignal);
});
