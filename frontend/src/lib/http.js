import axios from "axios";

export function apiError(message, details = {}) {
  return Object.assign(new Error(message), details);
}

// Object.prototype.hasOwnProperty.call works on older Android WebView (Object.hasOwn needs Chrome 93+).
export function hasOwn(target, key) {
  return Object.prototype.hasOwnProperty.call(target, key);
}

export function unwrapResponse(response) {
  const body = response.data;
  if (!body || typeof body.code !== "number" || !hasOwn(body, "data")) {
    throw apiError("后端响应格式不正确，请核对 API 地址（应指向 /api/v1）", { status: response.status });
  }
  if (body.code !== 0) {
    throw apiError(body.message || "后端操作失败", {
      code: body.code,
      status: response.status,
      traceId: body.traceId,
    });
  }
  return body.data;
}

// 固化公网入口：后端无论部署在哪台主机，只要用同一 Cloudflare Tunnel token 暴露 8080，
// 都会挂在这个固定域名下，APK 无需修改地址。
export const BUILT_IN_API_BASE_URL = "https://api.yikang666.top/api/v1";
export const API_BASE_URL_KEY = "ftdms.remote.v2.baseUrl";
// 旧版运行时覆盖键（20261223b/c 包）：仅用于升级时清理残留的临时隧道地址
const LEGACY_API_BASE_URL_KEY = "ftdms.remote.v1.baseUrl";
// Build-time default: .env.android 已固定为公网域名，命令行 VITE_API_BASE_URL 可临时覆盖；
// 两者都没有时仍回退到内置公网域名，而不是相对路径。
export const DEFAULT_API_BASE_URL = import.meta.env?.VITE_API_BASE_URL || BUILT_IN_API_BASE_URL;

function defaultStorage() {
  try { return globalThis.localStorage ?? null; } catch { return null; }
}

// Only absolute http(s) URLs are accepted; a bare origin gets the /api/v1 prefix.
export function normalizeBaseUrl(value) {
  if (typeof value !== "string") return null;
  const raw = value.trim();
  if (!/^https?:\/\/\S+$/i.test(raw)) return null;
  let url;
  try { url = new URL(raw); } catch { return null; }
  if (!url.hostname || url.username || url.password || url.search || url.hash) return null;
  const path = url.pathname.replace(/\/+$/, "") || "/api/v1";
  return `${url.origin}${path}`;
}

export function getBaseUrl(storage = defaultStorage()) {
  try {
    const saved = normalizeBaseUrl(storage?.getItem(API_BASE_URL_KEY));
    if (saved) return saved;
    // 旧版本保存的临时地址（serveo / lhr.life / 局域网 IP 等）不再沿用，升级后自动回到内置公网地址
    storage?.removeItem?.(LEGACY_API_BASE_URL_KEY);
    return DEFAULT_API_BASE_URL;
  } catch { return DEFAULT_API_BASE_URL; }
}

// Runtime override persisted on the device; survives restarts without rebuilding the APK.
export function setBaseUrl(value, storage = defaultStorage()) {
  const normalized = normalizeBaseUrl(value);
  if (!normalized) {
    throw apiError("服务器地址格式无效：请填写 http:// 或 https:// 开头的完整地址，例如 https://example.com/api/v1");
  }
  try { storage?.setItem(API_BASE_URL_KEY, normalized); } catch { /* keep in-memory for this session */ }
  api.defaults.baseURL = normalized;
  return normalized;
}

export function resetBaseUrl(storage = defaultStorage()) {
  try { storage?.removeItem(API_BASE_URL_KEY); } catch { /* ignore */ }
  api.defaults.baseURL = DEFAULT_API_BASE_URL;
  return DEFAULT_API_BASE_URL;
}

export function createApi(baseURL = getBaseUrl()) {
  const client = axios.create({
    baseURL,
    timeout: 15000,
    headers: { Accept: "application/json" },
  });
  client.interceptors.response.use(unwrapResponse, (cause) => {
    const body = cause.response?.data;
    let message = body?.message;
    if (!message) {
      if (cause.response?.status === 401) message = "登录已失效，请重新登录";
      else if (cause.response?.status === 403) message = "没有权限执行此操作";
      else if (cause.code === "ECONNABORTED") message = "接口请求超时；写入结果可能已生效，请刷新确认后再重试";
      else if (!cause.response) message = "无法连接后端服务，请检查网络及 API 配置；未切换为演示数据";
      else message = `后端请求失败（${cause.response.status}）`;
    }
    return Promise.reject(apiError(message, {
      status: cause.response?.status,
      code: body?.code,
      traceId: body?.traceId,
      cause,
    }));
  });
  return client;
}

export const api = createApi();
