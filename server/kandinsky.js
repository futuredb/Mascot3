const { Readable } = require("node:stream");
const { pipeline } = require("node:stream/promises");

const PREFIX = "/v1/kandinsky/";
const MODES = new Set(["kandinsky-6.5-t2i", "kandinsky-6.5-i2i", "kandinsky-6.5-video"]);
const RESULT_TYPES = new Set(["image/png", "video/mp4"]);

async function handleKandinsky({ req, res, url, token, readBody, send }) {
  const match = url.pathname.slice(PREFIX.length).match(/^tasks\/([a-zA-Z0-9_-]{1,128}(?:\.[a-zA-Z0-9_-]+)*)(\/result)?$/);
  const submitting = req.method === "POST" && match && !match[2] && MODES.has(match[1]);
  if (!match || (!submitting && req.method !== "GET")) {
    return send(res, 404, { error: "Маршрут Kandinsky не найден" });
  }
  if (!token) return send(res, 503, { error: "Заполните KANDINSKY_API_TOKEN в серверном .env" });

  const headers = { Authorization: `Bearer ${token}` };
  const request = { method: req.method, headers, redirect: "error", signal: AbortSignal.timeout(90_000) };
  if (submitting) {
    const { params } = await readBody(req, 17 * 1024 * 1024);
    if (!params || typeof params.query !== "string" || !params.query.trim()) {
      return send(res, 400, { error: "Укажите описание для Kandinsky" });
    }
    headers["Content-Type"] = "application/json";
    request.body = JSON.stringify({ censor: true, params });
  }

  let upstream;
  try {
    upstream = await fetch(`https://kandinskyapi.sberdevices.ru/v1/tasks/${match[1]}${match[2] || ""}`, request);
  } catch {
    return send(res, 502, { error: "Сервер Kandinsky недоступен" });
  }
  if (!upstream.ok) {
    await upstream.body?.cancel();
    const messages = {
      401: "Kandinsky отклонил токен",
      403: "У токена Kandinsky нет доступа к этому режиму или задаче",
      404: "Задача Kandinsky или её результат недоступны",
      422: "Kandinsky отклонил параметры генерации",
      429: "Kandinsky ограничил частоту запросов",
    };
    return send(res, upstream.status, { error: messages[upstream.status] || `Kandinsky HTTP ${upstream.status}` });
  }
  const type = upstream.headers.get("content-type")?.split(";")[0];
  if (!match[2] && type === "application/json") {
    const data = await upstream.json().catch(() => null);
    if (data) return send(res, upstream.status, data);
  } else if (match[2] && RESULT_TYPES.has(type) && upstream.body) {
    res.writeHead(200, { "Content-Type": type, "Cache-Control": "no-store" });
    await pipeline(Readable.fromWeb(upstream.body), res);
    return;
  } else {
    await upstream.body?.cancel();
  }
  return send(res, 502, { error: "Kandinsky вернул неожиданный формат ответа" });
}

module.exports = { PREFIX, handleKandinsky };
