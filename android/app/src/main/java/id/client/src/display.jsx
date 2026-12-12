import React, { useEffect, useRef, useState } from "react";
import { api } from "./native.js";

const rp = n => "Rp" + Number(n || 0).toLocaleString("id-ID");
const post = (url, body = {}) => api(url, { method: "POST", body: JSON.stringify(body) });
let chain = Promise.resolve();
/* Berurutan, supaya state lama tidak menyalip state baru. Gagal diabaikan. */
export const showState = s => (chain = chain.then(() => post("/api/display/state", s)).catch(() => {}));
export const setAppMode = mode => post("/api/mode", { mode }).then(() => location.reload());

const CSS = `
.cd{position:fixed;inset:0;background:#0d0f0d;color:#fff;display:flex;flex-direction:column;padding:3vmin;gap:2vmin;font-size:clamp(16px,3.4vmin,34px);z-index:100}
.cd h1{margin:0;font-size:1.6em}.cd small{color:#c9cfc6}.cd .list{flex:1;overflow:auto;min-height:0}
.cd .row{display:flex;gap:2vmin;align-items:center;padding:1.2vmin;border-bottom:1px solid #333}.cd .row>span{flex:1;min-width:0;overflow-wrap:anywhere}
.cd .row img{width:9vmin;height:9vmin;object-fit:cover;border-radius:8px}.cd .hl{animation:hl 1.6s}@keyframes hl{from{background:#b98a00}}
.cd .total{font-size:2.2em;font-weight:800;color:#7dffb0}.cd .center{margin:auto;text-align:center;overflow:auto;max-height:100%}
.cd .qr{width:min(60vmin,90vw);background:#fff;padding:2vmin;border-radius:12px}
.cd .net{position:absolute;top:1vmin;right:2vmin;font-size:.6em;color:#ffd24a}.cd .exit{position:absolute;bottom:1vmin;right:2vmin;background:none;border:0;color:#666;font-size:.6em}
.cd .paper{width:min(700px,100%);margin:auto}
@media (orientation:landscape){.cd .pay{display:flex;gap:6vmin;align-items:center}}`;

function Sums({ s }) {
  return <div>{s.discount > 0 && <div className="row"><span>Subtotal {rp(s.subtotal)}</span>Diskon {rp(s.discount)}</div>}
    <div className="row"><span>TOTAL</span><b className="total">{rp(s.total)}</b></div></div>;
}
const Lines = ({ items, changed }) => items.map((x, i) =>
  <div key={`${i}-${x.id ?? x.name}-${x.qty}`} className={"row" + (x.id && x.id === changed ? " hl" : "")}
    ref={x.id && x.id === changed ? el => el?.scrollIntoView({ block: "nearest" }) : null}>
    <span>{x.name}<br/><small>{x.qty} x {rp(x.price)}</small></span><b>{rp(x.total ?? x.price * x.qty)}</b></div>);

export function DisplayScreen() {
  const [feed, setFeed] = useState(null), [cat, setCat] = useState(null), [leaving, setLeaving] = useState(false);
  const list = useRef(null), seen = useRef(-1);
  useEffect(() => {
    let alive = true, timer;
    async function poll() {
      try {
        const f = await api(`/api/display/feed?c=${seen.current}`);
        if (!alive) return;
        if ("catalog" in f) { setCat(f.catalog); seen.current = f.catalogSeq; }
        setFeed(f);
      } catch { /* coba lagi */ }
      if (alive) timer = setTimeout(poll, 500);
    }
    poll();
    return () => { alive = false; clearTimeout(timer); };
  }, []);
  const s = feed?.state || { view: "idle" };
  useEffect(() => {
    if (s.view !== "idle") return;
    let wait = 0;
    const t = setInterval(() => {
      const el = list.current; if (!el) return;
      if (el.scrollTop + el.clientHeight >= el.scrollHeight - 2) { if (++wait > 60) { el.scrollTop = 0; wait = 0; } }
      else el.scrollTop += 1;
    }, 50);
    return () => clearInterval(t);
  }, [s.view]);

  const left = Math.max(0, Math.ceil((s.left || 0) / 1000));
  let body;
  if (s.view === "cart") body = <><h1>Belanjaan Anda</h1><div className="list"><Lines items={s.items} changed={s.changed}/></div><Sums s={s}/>
    {s.received > 0 && <div className="row"><span>Tunai {rp(s.received)}</span>{s.received >= s.total ? `Kembalian ${rp(s.received - s.total)}` : ""}</div>}</>;
  else if (s.view === "pay") body = <div className="center pay">{s.qris && <img className="qr" src={s.qris} alt="QRIS"/>}<div>
    <h1>{s.method === "gopay" ? "QRIS GoPay" : "Pembayaran Manual"}</h1><div className="total">{rp(s.total)}</div>
    {s.method === "gopay" && <><p>Scan dengan GoPay / e-wallet apa pun</p><p>{left ? `Sisa ${String(Math.floor(left / 60)).padStart(2, "0")}:${String(left % 60).padStart(2, "0")}` : "Waktu habis, hubungi kasir"}</p></>}</div></div>;
  else if (s.view === "receipt") body = <div className="list"><div className="paper">
    <div style={{ textAlign: "center" }}><h1>{s.store}</h1><small>{s.address}</small><p><b>{s.copy ? "SALINAN" : "LUNAS"}</b></p></div>
    <small>{s.invoice}<br/>{s.time} · Kasir: {s.cashier}</small><Lines items={s.items}/><Sums s={s}/>
    <div className="row"><span>Metode</span>{s.method === "cash" ? "Tunai" : s.method === "gopay" ? "QRIS GoPay" : "Manual"}</div>
    {s.method === "cash" && <><div className="row"><span>Diterima</span>{rp(s.received)}</div><div className="row"><span>Kembalian</span>{rp(s.received - s.total)}</div></>}
    <p style={{ textAlign: "center" }}>{s.footer}</p></div></div>;
  else body = <><div style={{ textAlign: "center" }}><h1>{cat?.store || "Emy Pos"}</h1><small>{[cat?.address, cat?.phone].filter(Boolean).join(" · ")}</small></div>
    <div className="list" ref={list}>{cat?.items.map((p, i) => <div className="row" key={i}>{p.img && <img src={p.img} alt=""/>}<span>{p.name}<br/><small>{p.category}</small></span><b>{rp(p.price)}</b></div>)}</div></>;

  return <div className="cd"><style>{CSS}</style>
    {!feed?.connected && <div className="net">● Menyambung ulang... {feed?.error}</div>}
    {body}
    {!feed?.connected && s.view === "idle" && <button className="btn secondary" onClick={() => post("/api/display/discoverable").catch(() => {})}>Buat HP ini terlihat untuk dipasangkan</button>}
    <button className="exit" onClick={() => leaving ? setAppMode("cashier") : (setLeaving(true), setTimeout(() => setLeaving(false), 3000))}>{leaving ? "Tekan lagi: Mode Kasir" : "⚙"}</button></div>;
}

function BtPicker({ current, onPick, notify }) {
  const [list, setList] = useState([]), [open, setOpen] = useState(false);
  const load = () => api("/api/bt/devices").then(setList);
  useEffect(() => { if (!open) return; const t = setInterval(() => load().catch(() => {}), 2000); return () => clearInterval(t); }, [open]);
  const act = fn => () => fn().then(() => { setOpen(true); }).catch(e => notify(e.message));
  return <div><div className="qris-actions"><button className="btn secondary small" onClick={act(load)}>Perangkat terpasang</button><button className="btn secondary small" onClick={act(() => post("/api/bt/scan").then(load))}>Cari perangkat baru</button></div>
    {open && <div className="manual-list">{list.map(d => <div key={d.mac}><span>{d.name}<br/><small>{d.mac}{d.paired ? "" : " · belum dipasangkan"}</small></span><button className="btn secondary small" onClick={() => { onPick(d); setOpen(false); }}>{d.mac === current ? "Dipilih" : "Pilih"}</button></div>)}{!list.length && <div>Belum ada perangkat.</div>}</div>}</div>;
}

export function BackupPanel({ notify }) {
  const [last, setLast] = useState(""), [busy, setBusy] = useState(false), [armed, setArmed] = useState(false);
  const load = () => api("/api/backup").then(r => setLast(r.last)).catch(() => {});
  useEffect(() => { load(); }, []);
  async function send() {
    setBusy(true);
    try { notify((await post("/api/backup/send")).message); load(); } catch (e) { notify(e.message); } finally { setBusy(false); }
  }
  return <div className="panel security-panel"><h3>Backup &amp; Pulihkan</h3>
    <p>Backup terakhir: <b>{last ? new Date(last).toLocaleString("id-ID") : "belum pernah"}</b></p>
    <div className="qris-actions"><button className="btn primary small" disabled={busy} onClick={send}>{busy ? "Mengirim…" : "Kirim backup ke Telegram"}</button>
      {!armed ? <button className="btn secondary small" onClick={() => setArmed(true)}>Pulihkan dari file</button>
        : <><button className="btn secondary small" onClick={() => restoreBackup(notify).finally(() => setArmed(false))}>Ya, timpa SEMUA data</button><button className="text-btn" onClick={() => setArmed(false)}>Batal</button></>}</div></div>;
}

export async function restoreBackup(notify) {
  try {
    const r = await post("/api/backup/restore");
    if (r.cancelled) return;
    notify("Data berhasil dipulihkan. Memuat ulang…");
    setTimeout(() => location.reload(), 1500);
  } catch (e) { notify(e.message); }
}

export function DisplaySettings({ notify }) {
  const [c, setC] = useState(null), [products, setProducts] = useState([]), [sure, setSure] = useState(false);
  const load = () => api("/api/display/config").then(setC).catch(() => {});
  useEffect(() => { load(); api("/api/products").then(setProducts).catch(() => {}); const t = setInterval(load, 3000); return () => clearInterval(t); }, []);
  if (!c) return null;
  const run = (url, body) => post(url, body).then(load).catch(e => notify(e.message));
  const toggle = (key, v) => run("/api/display/config", { [key]: c[key].includes(v) ? c[key].filter(x => x !== v) : [...c[key], v] });
  return <div className="panel security-panel"><h3>Layar Pelanggan</h3>
    <p>Status: <b>{c.status}</b>{c.name && ` · ${c.name}`}</p>
    <BtPicker current={c.mac} notify={notify} onPick={d => run("/api/display/config", { mac: d.mac, name: d.name })}/>
    <div className="qris-actions"><button className="btn primary small" onClick={() => run("/api/display/connect")}>Hubungkan</button><button className="btn secondary small" onClick={() => run("/api/display/disconnect")}>Putuskan</button><button className="btn secondary small" onClick={() => run("/api/display/test")}>Tes Tampilan</button></div>
    <label className="set-field">Durasi struk (detik)<input type="number" key={c.seconds} defaultValue={c.seconds} onBlur={e => run("/api/display/config", { seconds: Number(e.target.value) || 12 })}/></label>
    <details><summary>Katalog saat idle (tanpa centang = semua)</summary>
      <b>Kategori</b>{[...new Set(products.map(p => p.category))].map(k => <div key={k}><label><input type="checkbox" checked={c.categories.includes(k)} onChange={() => toggle("categories", k)}/> {k}</label></div>)}
      <b>Produk</b>{products.map(p => <div key={p.id}><label><input type="checkbox" checked={c.products.includes(p.id)} onChange={() => toggle("products", p.id)}/> {p.name}</label></div>)}</details>
    <p><button className="text-btn" onClick={() => sure ? setAppMode("display") : setSure(true)}>{sure ? "Tekan lagi untuk konfirmasi" : "Jadikan HP ini Layar Pelanggan"}</button></p></div>;
}

export function LabelSettings({ notify }) {
  const [c, setC] = useState(null);
  useEffect(() => { api("/api/label/config").then(setC).catch(e => notify(e.message)); }, []);
  if (!c) return null;
  const save = patch => { setC({ ...c, ...patch }); return post("/api/label/config", patch).then(setC).catch(e => notify(e.message)); };
  const num = (k, label) => <label className="set-field">{label}<input type="number" key={c[k]} defaultValue={c[k]} onBlur={e => save({ [k]: e.target.value })}/></label>;
  const pick = (k, label, options) => <label className="set-field">{label}<select value={c[k]} onChange={e => save({ [k]: e.target.value })}>{options.map(([v, t]) => <option key={v} value={v}>{t}</option>)}</select></label>;
  return <div className="panel security-panel"><h3>Printer Label</h3>
    <p>Status: <b>{c.status}</b>{c.label_name && ` · ${c.label_name}`}</p>
    <BtPicker current={c.label_mac} notify={notify} onPick={d => save({ label_mac: d.mac, label_name: d.name })}/>
    {pick("label_lang", "Bahasa printer", [["tspl", "TSPL (printer label)"], ["escpos", "ESC/POS (thermal kecil)"]])}
    <div className="qris-actions">{[[40, 30], [50, 30], [58, 40], [30, 20]].map(([w, h]) => <button key={w} className="btn secondary small" onClick={() => save({ label_w: w, label_h: h })}>{w}x{h}</button>)}</div>
    {num("label_w", "Lebar (mm)")}{num("label_h", "Tinggi (mm)")}{num("label_gap", "Gap (mm)")}{num("label_density", "Density (0–15)")}
    {pick("label_dir", "Arah cetak", [[1, "Normal"], [0, "Terbalik"]])}{pick("label_store", "Nama toko di label", [["1", "Tampilkan"], ["0", "Sembunyikan"]])}
    <div className="qris-actions"><button className="btn primary small" onClick={() => post("/api/label/test").then(() => notify("Tes label dikirim.")).catch(e => notify(e.message))}>Tes cetak label</button></div></div>;
}

export function LabelDialog({ products, close, notify }) {
  const [copies, setCopies] = useState(() => Object.fromEntries(products.map(p => [p.id, p.stock || 1])));
  const [preview, setPreview] = useState(null), [busy, setBusy] = useState(false);
  const items = () => products.map(p => ({ productId: p.id, copies: Number(copies[p.id]) || 0 }));
  const show = id => post("/api/label/preview", { items: [{ productId: id, copies: 1 }] }).then(r => setPreview(r.image)).catch(e => { setPreview(null); notify(e.message); });
  useEffect(() => { show(products[0].id); }, []);
  const run = async (url, ok) => { setBusy(true); try { await post(url, { items: items() }); if (ok) notify(ok); } catch (e) { notify(e.message); } finally { setBusy(false); } };
  return <div className="modal-backdrop" onClick={close}><div className="modal" onClick={e => e.stopPropagation()}><h2>Cetak label</h2>
    {preview && <img src={preview} alt="Pratinjau label" style={{ maxWidth: "100%", border: "1px solid #ccc" }}/>}
    <div className="manual-list">{products.map(p => <div key={p.id}><span onClick={() => show(p.id)}>{p.name}</span><input type="number" min="0" style={{ width: 70 }} value={copies[p.id]} onChange={e => setCopies({ ...copies, [p.id]: e.target.value })}/></div>)}</div>
    <div className="modal-actions"><button className="btn secondary" onClick={close}>Tutup</button><button className="btn secondary" disabled={busy} onClick={() => run("/api/label/pdf")}>PDF / printer lain</button><button className="btn primary" disabled={busy} onClick={() => run("/api/label/print", "Label dikirim ke printer.")}>Cetak</button></div></div></div>;
}
