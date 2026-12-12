// Jembatan ke aplikasi Android. Di dalam app, semua panggilan /api/* ditangani langsung oleh
// kode native (SQLite di HP). Di browser biasa, tetap memakai fetch ke server Express lama.
const pending = new Map();
let seq = 0;

if (typeof window !== "undefined") {
  window.__emyResolve = (id, status, json) => {
    const done = pending.get(id);
    if (!done) return;
    pending.delete(id);
    let data = null;
    try { data = json ? JSON.parse(json) : null; } catch { data = null; }
    done({ status, data });
  };
}

export const isNative = typeof window !== "undefined" && !!window.EmyNative;

export async function api(url, options = {}) {
  const token = localStorage.getItem("emypos_token");
  let status, data;
  if (isNative) {
    const r = await new Promise(resolve => {
      const id = String(++seq);
      pending.set(id, resolve);
      window.EmyNative.request(id, (options.method || "GET").toUpperCase(), url, options.body || "", token || "");
    });
    status = r.status; data = r.data;
  } else {
    const res = await fetch(url, { ...options, headers: { "Content-Type": "application/json", ...(token ? { Authorization: `Bearer ${token}` } : {}), ...(options.headers || {}) } });
    status = res.status;
    data = res.status === 204 ? null : await res.json().catch(() => ({}));
  }
  if (status === 401 && !url.startsWith("/api/auth/login")) { localStorage.removeItem("emypos_token"); location.reload(); }
  if (status < 200 || status >= 300) throw new Error(data?.error || "Permintaan gagal.");
  return data;
}
