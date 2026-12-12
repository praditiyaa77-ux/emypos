import React, { useEffect, useId, useState } from "react";
import {
  X, Search, ImagePlus, CreditCard, Clock3, CheckCircle2, RefreshCw, QrCode, ScanBarcode,
  Upload, Camera, Images, Trash2, AlertTriangle, BellRing, BatteryCharging
} from "lucide-react";
import { api, isNative } from "./native.js";
import { showState, DisplaySettings, LabelSettings, LabelDialog, BackupPanel } from "./display.jsx";

export const money = n => new Intl.NumberFormat("id-ID", { style: "currency", currency: "IDR", maximumFractionDigits: 0 }).format(Number(n || 0));

export function Logo() {
  const id = "lg" + useId().replace(/:/g, "");
  return <div className="brand-mark logo-mark"><svg viewBox="0 0 96 96" width="36" height="36" aria-label="Emy Pos"><defs><linearGradient id={id} x1="0" y1="0" x2="1" y2="1"><stop offset="0" stopColor="#4f78f0"/><stop offset="1" stopColor="#2849b8"/></linearGradient></defs><rect width="96" height="96" rx="24" fill={`url(#${id})`}/><path d="M28 48H68A20 20 0 1 0 62.14 62.14" fill="none" stroke="#fff" strokeWidth="9" strokeLinecap="round" strokeLinejoin="round"/><circle cx="73" cy="24" r="5.5" fill="#ffd166"/></svg></div>;
}

export function Status({ status }) {
  const map = { paid: ["Lunas", "good"], pending: ["Menunggu QRIS", "wait"], pending_manual: ["Menunggu konfirmasi", "wait"], cancelled: ["Dibatalkan", "bad"] };
  const [label, cls] = map[status] || [status, "wait"];
  return <span className={`badge ${cls}`}>{label}</span>;
}
const Pill = ({ on, yes = "Aktif", no = "Belum aktif" }) => <span className={`badge ${on ? "good" : "wait"}`}>{on ? yes : no}</span>;
const methodLabel = m => m === "gopay" ? "GoPay Merchant" : m === "cash" ? "Tunai" : "Manual";

const mmss = ms => { const s = Math.ceil(ms / 1000); return String(Math.floor(s / 60)).padStart(2, "0") + ":" + String(s % 60).padStart(2, "0"); };

export async function sendReceipt(id, notify) {
  notify("Mengirim struk…");
  try { await api(`/api/transactions/${id}/receipt`, { method: "POST", body: "{}" }); notify("Struk terkirim ke Telegram."); }
  catch (e) { notify("Struk gagal dikirim: " + e.message); }
}

/* ───────────── Pembayaran ───────────── */
function PaymentModal({ modal, close, refresh, notify, onGo }) {
  const d = modal.data, type = modal.type;
  const [paid, setPaid] = useState(type === "success");
  const [auto, setAuto] = useState(false);
  const [cancelled, setCancelled] = useState(false);
  const [armed, setArmed] = useState(false);
  const [busy, setBusy] = useState(false);
  const [note, setNote] = useState("");
  const [listener, setListener] = useState(true);
  const [left, setLeft] = useState(() => type === "gopay" ? Math.max(0, d.expiresAt - Date.now()) : 0);
  const active = !paid && !cancelled;

  useEffect(() => { if (type === "gopay") api("/api/settings/integrations").then(s => setListener(!!s.gopayListener)).catch(() => {}); }, []);
  useEffect(() => {
    if (type !== "gopay" || !active) return;
    const tick = setInterval(() => setLeft(Math.max(0, d.expiresAt - Date.now())), 1000);
    const poll = setInterval(async () => {
      try {
        const t = await api(`/api/transactions/${d.id}`);
        if (t.payment_status === "paid") { setAuto(true); setPaid(true); refresh(); }
        else if (t.payment_status === "cancelled") { setCancelled(true); refresh(); }
      } catch { /* abaikan, coba lagi */ }
    }, 2000);
    return () => { clearInterval(tick); clearInterval(poll); };
  }, [active]);

  useEffect(() => {
    if (isNative && type !== "success" && active) showState({ view: "pay", txId: d.id, method: type, total: d.total, qris: d.qris || "", ...(type === "gopay" ? { expiresAt: d.expiresAt } : {}) });
  }, []);
  const dismiss = () => { if (isNative && type !== "success" && active) showState({ view: "idle" }); close(); };

  async function confirmPaid() {
    setBusy(true);
    try { await api(`/api/transactions/${d.id}/confirm`, { method: "POST", body: JSON.stringify({ note }) }); setPaid(true); refresh(); }
    catch (e) { notify(e.message); setArmed(false); } finally { setBusy(false); }
  }
  async function cancelTx() {
    setBusy(true);
    try { await api(`/api/transactions/${d.id}/cancel`, { method: "POST", body: "{}" }); setCancelled(true); refresh(); }
    catch (e) { notify(e.message); } finally { setBusy(false); }
  }
  const shell = children => <div className="modal-backdrop" onClick={dismiss}><div className="modal payment-modal" onClick={e => e.stopPropagation()}><button className="modal-close" onClick={dismiss}><X/></button>{children}</div></div>;

  if (paid) return shell(<>
    <div className="payment-mark ok"><CheckCircle2/></div>
    <span className="eyebrow">{type === "success" ? "TUNAI" : "PEMBAYARAN DITERIMA"}</span>
    <h2>{type === "success" ? "Pembayaran tunai tercatat." : "Pembayaran diterima."}</h2>
    <strong className="pay-total">{money(d.total)}</strong>
    <small className="muted">Invoice {d.invoice}</small>
    <p className="payment-state paid">{type === "success" ? "Lunas · stok sudah diperbarui." : auto ? "Terdeteksi otomatis dari notifikasi GoPay Merchant. Stok sudah diperbarui." : "Dikonfirmasi manual. Stok sudah diperbarui."}</p>
    {isNative && <button className="btn secondary full" onClick={() => sendReceipt(d.id, notify)}>Kirim Struk ke Telegram</button>}
    <button className="btn primary full" onClick={close}>Selesai</button>
  </>);

  if (cancelled) return shell(<>
    <div className="payment-mark bad"><X/></div>
    <h2>Transaksi dibatalkan.</h2>
    <p className="muted">Invoice {d.invoice} tidak dihitung sebagai penjualan dan stok tidak berubah.</p>
    <button className="btn secondary full" onClick={close}>Selesai</button>
  </>);

  if (type === "gopay") {
    const expired = left <= 0;
    return shell(<>
      <span className="eyebrow">QRIS · GOPAY MERCHANT</span>
      <h2>Scan untuk membayar.</h2>
      {d.merchant && <small className="muted">{d.merchant}</small>}
      <div className="qr-frame">{d.qris ? <img src={d.qris} alt="QRIS pembayaran"/> : <QrCode/>}</div>
      <strong className="pay-total">{money(d.total)}</strong>
      <small className="muted">Invoice {d.invoice}</small>
      <p className="payment-state">{expired ? "Waktu 15 menit habis. Jika pelanggan sudah bayar, cek aplikasi GoPay Merchant lalu konfirmasi manual." : `Menunggu pembayaran… sisa ${mmss(left)}`}</p>
      {!listener && <div className="warn-box"><AlertTriangle size={15}/><span>Akses notifikasi belum aktif, jadi pembayaran <b>tidak akan terdeteksi otomatis</b>. <button className="text-btn" onClick={() => { close(); onGo("settings"); }}>Aktifkan di Pengaturan</button></span></div>}
      {!armed ? <>
        <p className="tiny-note">Nominal sudah terisi di QR. Begitu notifikasi “QRIS diterima” masuk dari GoPay Merchant, layar ini berubah sendiri jadi lunas.</p>
        <div className="pay-actions">
          <button className="btn secondary" onClick={() => setArmed(true)}>Sudah bayar? Konfirmasi manual</button>
          <button className="btn secondary" onClick={dismiss}>Tutup (tetap menunggu)</button>
          <button className="text-btn danger" disabled={busy} onClick={cancelTx}>Batalkan transaksi</button>
        </div>
      </> : <>
        <p className="tiny-note strong">Pastikan uang {money(d.total)} sudah terlihat masuk di aplikasi GoPay Merchant. Jangan hanya percaya layar HP pelanggan.</p>
        <div className="pay-actions">
          <button className="btn primary" disabled={busy} onClick={confirmPaid}>{busy ? "Memproses…" : "Ya, uang sudah masuk"}</button>
          <button className="btn secondary" onClick={() => setArmed(false)}>Kembali</button>
        </div>
      </>}
    </>);
  }

  // manual
  return shell(<>
    <div className="payment-mark"><Clock3/></div>
    <span className="eyebrow">PEMBAYARAN MANUAL</span>
    <h2>Terima pembayaran, lalu konfirmasi.</h2>
    <strong className="pay-total">{money(d.total)}</strong>
    <small className="muted">Invoice {d.invoice}</small>
    <ol className="steps">
      <li><b>1</b><span>Minta pelanggan membayar <u>tepat {money(d.total)}</u> (transfer bank, e-wallet lain, atau cara lain yang kamu terima).</span></li>
      <li><b>2</b><span>Cek sendiri di aplikasi bank / e-wallet kamu bahwa uangnya benar-benar sudah masuk.</span></li>
      <li><b>3</b><span>Tekan <b>Uang sudah diterima</b>. Transaksi jadi lunas dan stok baru berkurang saat itu.</span></li>
    </ol>
    <label className="note-field">Catatan bukti (opsional)<input value={note} onChange={e => setNote(e.target.value)} maxLength={120} placeholder="mis. Transfer BCA a.n. Budi, 10.15"/></label>
    <div className="pay-actions">
      <button className="btn primary full" disabled={busy} onClick={confirmPaid}>{busy ? "Memproses…" : "Uang sudah diterima — tandai lunas"}</button>
      <button className="btn secondary" onClick={dismiss}>Bayar nanti</button>
      <button className="text-btn danger" disabled={busy} onClick={cancelTx}>Batalkan transaksi</button>
    </div>
    <p className="tiny-note">“Bayar nanti” menyimpan transaksi di menu Transaksi sebagai <b>Menunggu konfirmasi</b>; kamu bisa melunasinya di sana.</p>
  </>);
}

/* ───────────── Produk ───────────── */
function ProductModal({ modal, close, refresh, notify }) {
  const [labelOpen, setLabelOpen] = useState(false);
  const [form, setForm] = useState(modal.product ? { ...modal.product } : { name: "", sku: "", category: "Umum", price: "", cost: "", stock: "", image_url: "" });
  const [search, setSearch] = useState(""), [images, setImages] = useState([]), [loading, setLoading] = useState(false);
  const [source, setSource] = useState("google"), [searching, setSearching] = useState(false), [saving, setSaving] = useState(false);
  const set = (k, v) => setForm(x => ({ ...x, [k]: v }));

  async function save(e) {
    e.preventDefault(); setLoading(true);
    try {
      const body = { ...form, price: Number(form.price), cost: Number(form.cost || 0), stock: Number(form.stock || 0) };
      await api(modal.product ? `/api/products/${modal.product.id}` : "/api/products", { method: modal.product ? "PUT" : "POST", body: JSON.stringify(body) });
      notify("Produk berhasil disimpan."); refresh(); close();
    } catch (e) { notify(e.message); } finally { setLoading(false); }
  }
  async function findImages(q = search, src = source) {
    if (!q.trim()) return;
    setSearching(true); setImages([]);
    try {
      const r = await api(`/api/images/search?q=${encodeURIComponent(q)}&source=${src}`);
      setImages(r);
      if (r[0] && r[0].via !== src) notify(`${src === "google" ? "Google" : "Pinterest"} tidak merespons, hasil dari ${r[0].via}.`);
    } catch (e) { notify(e.message); } finally { setSearching(false); }
  }
  async function chooseImage(im) {
    if (!isNative) return set("image_url", im.image);
    setSaving(true);
    try { const r = await api("/api/images/save", { method: "POST", body: JSON.stringify({ url: im.image, fallback: im.thumbnail }) }); set("image_url", r.url); notify("Foto disimpan di HP."); }
    catch (e) { notify(e.message); } finally { setSaving(false); }
  }
  async function pickPhoto(source) {
    setSaving(true);
    try {
      const r = await api("/api/native/photo", { method: "POST", body: JSON.stringify({ source }) });
      if (r.url) { set("image_url", r.url); notify("Foto disimpan di HP."); }
    } catch (e) { notify(e.message); } finally { setSaving(false); }
  }
  async function scan() {
    try {
      const r = await api("/api/native/scan", { method: "POST", body: "{}" });
      if (!r.code) return;
      set("sku", r.code);
      const info = await api(`/api/barcode/lookup?code=${encodeURIComponent(r.code)}`);
      if (info.local && (!modal.product || info.local.id !== modal.product.id)) { notify(`Barcode ini sudah dipakai: ${info.local.name}`); return; }
      const name = form.name.trim() || info.name || "";
      if (!form.name.trim() && info.name) set("name", info.name);
      notify(info.found ? `Barcode ${r.code} · ${info.name}` : `Barcode ${r.code} tersimpan di SKU.`);
      const q = name || r.code; setSearch(q); findImages(q, source);
    } catch (e) { notify(e.message); }
  }

  if (labelOpen) return <LabelDialog products={[modal.product]} close={() => setLabelOpen(false)} notify={notify}/>;
  return <div className="modal-backdrop" onClick={close}><form className="modal product-modal" onSubmit={save} onClick={e => e.stopPropagation()}>
    <div className="modal-head"><div><span className="eyebrow">PRODUCT CATALOG</span><h2>{modal.product ? "Edit produk" : "Produk baru"}</h2></div><button type="button" className="modal-close" onClick={close}><X/></button></div>
    <label>Nama produk<input required value={form.name} onChange={e => set("name", e.target.value)}/></label>
    <div className="form-row">
      <label>Barcode / SKU<span className="input-with-btn"><input value={form.sku || ""} onChange={e => set("sku", e.target.value)} inputMode="numeric" placeholder="Kosongkan = dibuat otomatis"/>{isNative && <button type="button" className="btn secondary small" onClick={scan} title="Scan barcode"><ScanBarcode size={15}/></button>}</span></label>
      <label>Kategori<input value={form.category} onChange={e => set("category", e.target.value)}/></label>
    </div>
    <div className="form-row"><label>Harga jual (Rp)<input required type="number" min="0" value={form.price} onChange={e => set("price", e.target.value)}/></label><label>Harga modal (Rp)<input type="number" min="0" value={form.cost} onChange={e => set("cost", e.target.value)}/></label></div>
    <label>Stok<input type="number" min="0" value={form.stock} onChange={e => set("stock", e.target.value)}/></label>
    <label>Foto produk<span className="input-with-btn">{form.image_url && <img className="photo-preview" src={form.image_url} alt=""/>}<input value={form.image_url || ""} onChange={e => set("image_url", e.target.value)} placeholder="https://… atau cari di bawah"/></span></label>
    {isNative && <div className="qris-actions"><button type="button" className="btn secondary small" disabled={saving} onClick={() => pickPhoto("camera")}><Camera size={14}/> Foto dengan kamera</button><button type="button" className="btn secondary small" disabled={saving} onClick={() => pickPhoto("gallery")}><Images size={14}/> Pilih dari galeri</button></div>}
    <div className="seg"><button type="button" className={source === "google" ? "on" : ""} onClick={() => { setSource("google"); findImages(search, "google"); }}>Google</button><button type="button" className={source === "pinterest" ? "on" : ""} onClick={() => { setSource("pinterest"); findImages(search, "pinterest"); }}>Pinterest</button></div>
    <div className="image-search"><div className="search-box compact"><Search size={15}/><input placeholder={`Cari foto produk di ${source === "google" ? "Google" : "Pinterest"}…`} value={search} onChange={e => setSearch(e.target.value)} onKeyDown={e => { if (e.key === "Enter") { e.preventDefault(); findImages(); } }}/></div><button type="button" className="btn secondary small" onClick={() => findImages()} disabled={!search || searching}><ImagePlus size={14}/> {searching ? "Mencari…" : "Cari"}</button></div>
    {saving && <small className="tiny-note">Mengunduh foto…</small>}
    {images.length > 0 && <div className="image-results">{images.map((im, i) => <button type="button" key={i} onClick={() => chooseImage(im)} title={im.title} className={form.image_url && form.image_url.includes((im.image || "").slice(-12)) ? "picked" : ""}><img src={im.thumbnail || im.image} alt={im.title} referrerPolicy="no-referrer"/></button>)}</div>}
    <small className="tiny-note">Pencarian tanpa API key (membaca hasil pencarian {source === "google" ? "Google" : "Pinterest"}). Foto yang dipilih disimpan di HP supaya tetap tampil saat offline. Pastikan hak penggunaan gambar.</small>
    <div className="modal-actions">{isNative && modal.product && <button type="button" className="btn secondary" onClick={() => setLabelOpen(true)}>Cetak label</button>}<button type="button" className="btn secondary" onClick={close}>Batal</button><button className="btn primary" disabled={loading || saving}>{loading ? "Menyimpan…" : "Simpan produk"}</button></div>
  </form></div>;
}

export function Modal(props) {
  if (props.modal.type === "label") return <LabelDialog products={props.modal.products} close={props.close} notify={props.notify}/>;
  return ["gopay", "success", "manual"].includes(props.modal.type) ? <PaymentModal {...props}/> : <ProductModal {...props}/>;
}

/* ───────────── Transaksi ───────────── */
export function Transactions({ transactions, refresh, notify, TransactionTable, setModal, sendReceipt }) {
  const [armed, setArmed] = useState(null);
  const [notifs, setNotifs] = useState([]);
  useEffect(() => { if (isNative) api("/api/gopay-notifications").then(setNotifs).catch(() => {}); }, [transactions]);
  async function confirm(id) {
    if (armed !== id) { setArmed(id); return; }
    try { await api(`/api/transactions/${id}/confirm`, { method: "POST", body: "{}" }); notify("Pembayaran dikonfirmasi."); setArmed(null); refresh(); } catch (e) { notify(e.message); }
  }
  async function cancel(id) { try { await api(`/api/transactions/${id}/cancel`, { method: "POST", body: "{}" }); notify("Transaksi dibatalkan."); refresh(); } catch (e) { notify(e.message); } }
  async function showQr(x) { try { const r = await api(`/api/transactions/${x.id}/qris`); setModal({ type: "gopay", data: { id: x.id, invoice: x.invoice, total: x.total, ...r } }); } catch (e) { notify(e.message); } }
  const pending = transactions.filter(x => ["pending_manual", "pending"].includes(x.payment_status));
  const matchLabel = { matched: "Cocok", matched_fifo: "Cocok (urutan)", unmatched: "Tidak ada transaksi cocok", unreadable: "Nominal tak terbaca", error: "Gagal diproses" };
  return <><div className="welcome-row"><div><span className="eyebrow">SALES LEDGER</span><h1>Semua transaksi.</h1><p className="muted">Riwayat pembayaran dan status pesanan.</p></div><button className="btn secondary" onClick={refresh}><RefreshCw size={15}/> Refresh</button></div>
    <div className="panel"><TransactionTable rows={transactions}/>
      {pending.length > 0 && <div className="manual-head"><b>Belum lunas ({pending.length})</b><small className="muted">Konfirmasi hanya setelah uang benar-benar masuk.</small></div>}
      <div className="manual-list">{pending.map(x => <div key={x.id}><span>{x.invoice} · {money(x.total)} · {methodLabel(x.payment_method)}</span><span className="row-actions">
        {x.payment_method === "gopay" && <button className="btn secondary small" onClick={() => showQr(x)}><QrCode size={13}/> Lihat QR</button>}
        <button className="btn primary small" onClick={() => confirm(x.id)}>{armed === x.id ? "Yakin, uang sudah masuk" : "Konfirmasi pembayaran"}</button>
        <button className="text-btn danger" onClick={() => cancel(x.id)}>Batalkan</button></span></div>)}</div></div>
    {isNative && transactions.some(x => x.payment_status === "paid") && <div className="panel"><div className="panel-head"><h3>Struk digital</h3></div><div className="manual-list">{transactions.filter(x => x.payment_status === "paid").slice(0, 30).map(x => <div key={x.id}><span>{x.invoice} · {money(x.total)}</span><button className="btn secondary small" onClick={() => sendReceipt(x.id)}>Kirim Struk ke Telegram</button><button className="btn secondary small" onClick={() => api(`/api/display/receipt/${x.id}`, { method: "POST", body: "{}" }).catch(e => notify(e.message))}>Tampilkan Struk di Layar Pelanggan</button></div>)}</div></div>}
    {notifs.length > 0 && <div className="panel"><div className="panel-head"><div><span className="eyebrow">NOTIFIKASI GOPAY MERCHANT</span><h3>Uang masuk terdeteksi</h3></div></div><div className="manual-list">{notifs.slice(0, 8).map(n => <div key={n.id}><span>{new Date(n.received_at).toLocaleString("id-ID", { dateStyle: "short", timeStyle: "short" })} · {n.amount ? money(n.amount) : "—"}{n.matched_invoice ? ` · ${n.matched_invoice}` : ""}</span><span className={`badge ${n.match_status.startsWith("matched") ? "good" : "wait"}`}>{matchLabel[n.match_status] || n.match_status}</span></div>)}</div></div>}
  </>;
}

/* ───────────── Pengaturan ───────────── */
function StoreSettings({ notify }) {
  const [f, setF] = useState(null);
  useEffect(() => { api("/api/settings/store").then(setF).catch(e => notify(e.message)); }, []);
  if (!f) return null;
  const field = (key, label, hint) => <label className="set-field">{label}<input value={f[key]} placeholder={hint} onChange={e => setF({ ...f, [key]: e.target.value })}/></label>;
  async function save() {
    try { setF(await api("/api/settings/store", { method: "POST", body: JSON.stringify(f) })); notify("Info toko disimpan."); }
    catch (e) { notify(e.message); }
  }
  return <div className="panel security-panel"><h3>Info Toko &amp; Struk</h3>
    {field("store_name", "Nama toko")}{field("store_address", "Alamat")}{field("store_phone", "Telepon")}
    {field("store_footer", "Teks footer struk", "Terima kasih sudah berbelanja.")}
    <p className="tiny-note">Struk dikirim ke Chat ID admin di bagian Telegram Bot.</p>
    <label><input type="checkbox" checked={f.receipt_auto} onChange={e => setF({ ...f, receipt_auto: e.target.checked })}/> Kirim struk otomatis ke Telegram setelah lunas</label>
    <div className="qris-actions"><button className="btn primary small" onClick={save}>Simpan</button></div>
  </div>;
}

export function SettingsPage({ notify }) {
  const [s, setS] = useState(null), [tg, setTg] = useState({ token: "", chatId: "" }), [pkg, setPkg] = useState("");
  const [testQr, setTestQr] = useState(null), [busy, setBusy] = useState(false);
  const load = () => api("/api/settings/integrations").then(r => { setS(r); setPkg(r.listenerPackage || ""); setTg(t => ({ ...t, chatId: r.telegramChat || "" })); }).catch(e => notify(e.message));
  useEffect(() => { load(); const t = setInterval(load, 4000); return () => clearInterval(t); }, []);
  const run = async (fn, okMsg) => { setBusy(true); try { const r = await fn(); if (okMsg) notify(okMsg); return r; } catch (e) { notify(e.message); } finally { setBusy(false); } };
  async function importQris(source) {
    const r = await run(() => api("/api/qris/import", { method: "POST", body: JSON.stringify({ source }) }));
    if (!r || r.cancelled) return;
    notify(r.warning || "QRIS tersimpan. Siap diubah jadi QRIS dinamis."); setTestQr(null); load();
  }
  const q = s?.qris;
  return <><div className="welcome-row"><div><span className="eyebrow">SYSTEM CONFIGURATION</span><h1>Pengaturan.</h1><p className="muted">QRIS toko, listener GoPay Merchant, dan notifikasi.</p></div></div>
    <div className="settings-grid">
      {isNative && <><BackupPanel notify={notify}/><StoreSettings notify={notify}/><DisplaySettings notify={notify}/><LabelSettings notify={notify}/></>}
      <div className="panel security-panel qris-panel">
        <div className="qris-head"><div className="integration-icon gateway"><QrCode/></div><div><h3>QRIS Toko (GoPay Merchant)</h3><p className="muted">Unggah QRIS statis sekali saja. Setiap transaksi, nominalnya otomatis dimasukkan ke QR jadi pelanggan tinggal scan dan bayar.</p></div><Pill on={q?.configured} yes="Tersimpan" no="Belum diunggah"/></div>
        {!isNative && <p className="tiny-note">Fitur QRIS dinamis hanya tersedia di aplikasi Android Emy Pos.</p>}
        {isNative && <div className="qris-body">
          <div className="qris-preview">{q?.image ? <img src={q.image} alt="QRIS statis"/> : <div className="qris-empty"><QrCode size={30}/><span>Belum ada QRIS</span></div>}</div>
          <div className="qris-info">
            {q?.configured ? <><b>{q.merchant || "—"}</b><small className="muted">NMID: {q.nmid || "tidak terbaca"}</small>{!q.isGopay && <small className="warn-text">Tidak terdeteksi sebagai QRIS GoPay.</small>}</> : <small className="muted">Buka GoPay Merchant → menu QRIS → simpan/screenshot QR statis toko, lalu unggah di sini.</small>}
            <div className="qris-actions">
              <button className="btn primary small" disabled={busy} onClick={() => importQris("image")}><Upload size={13}/> Unggah gambar QRIS</button>
              <button className="btn secondary small" disabled={busy} onClick={() => importQris("camera")}><Camera size={13}/> Scan pakai kamera</button>
              {q?.configured && <button className="btn secondary small" disabled={busy} onClick={async () => { const r = await run(() => api("/api/qris/preview", { method: "POST", body: JSON.stringify({ amount: 1000 }) })); if (r) setTestQr(r.qris); }}>Tes QR Rp1.000</button>}
              {q?.configured && <button className="text-btn danger" disabled={busy} onClick={async () => { await run(() => api("/api/qris", { method: "DELETE" }), "QRIS dihapus."); setTestQr(null); load(); }}><Trash2 size={13}/> Hapus</button>}
            </div>
            {testQr && <div className="test-qr"><img src={testQr} alt="Tes QRIS dinamis"/><small className="tiny-note">Contoh QRIS dinamis Rp1.000. Scan dari HP lain: nominal harus sudah terisi dan nama toko benar. (Bayar Rp1.000 sungguhan untuk uji listener.)</small></div>}
          </div>
        </div>}
      </div>

      <div className="panel integration-card"><div className="integration-icon gateway"><BellRing/></div><div><h3>Listener GoPay Merchant</h3><p className="muted">Membaca notifikasi “QRIS diterima” di HP ini dan melunasi transaksi yang nominalnya cocok.</p><Pill on={s?.gopayListener} yes="Akses notifikasi aktif" no="Akses notifikasi belum aktif"/>
        <label className="set-field">Package aplikasi GoPay Merchant<input value={pkg} onChange={e => setPkg(e.target.value)} placeholder="com.gojek.gopaymerchant"/></label>
        <div className="qris-actions"><button className="btn primary small" onClick={() => run(() => api("/api/settings/notification-access", { method: "POST", body: "{}" }))}>{s?.gopayListener ? "Kelola akses notifikasi" : "Aktifkan akses notifikasi"}</button><button className="btn secondary small" disabled={busy} onClick={() => run(() => api("/api/settings/listener", { method: "POST", body: JSON.stringify({ package: pkg }) }).then(load), "Package disimpan.")}>Simpan package</button><button className="btn secondary small" onClick={() => run(() => api("/api/settings/battery", { method: "POST", body: "{}" }))}><BatteryCharging size={13}/> Izinkan di latar belakang</button></div>
        {s?.lastSeen && <small className="muted last-seen">Terakhir terbaca: <b>{s.lastSeen.title || s.lastSeen.package}</b> — {s.lastSeen.verdict}</small>}
      </div></div>

      <div className="panel integration-card"><div className="integration-icon telegram">✈</div><div><h3>Telegram Bot</h3><p className="muted">Notifikasi transaksi + stok menipis, dan perintah admin lewat chat (laporan omzet/laba, tambah produk dengan foto). Ketik /help ke bot.</p><Pill on={s?.telegram}/>{s?.botStatus && <small className="muted last-seen">Status bot: <b>{s.botStatus}</b></small>}
        <label className="set-field">Bot token<input type="password" value={tg.token} onChange={e => setTg({ ...tg, token: e.target.value })} placeholder={s?.telegramTokenSet ? "•••••• (tersimpan)" : "123456:ABC…"}/></label>
        <label className="set-field">Chat ID admin (boleh lebih dari satu, pisahkan koma)<input value={tg.chatId} onChange={e => setTg({ ...tg, chatId: e.target.value })} placeholder="mis. 123456789, 987654321"/></label>
        <div className="qris-actions"><button className="btn primary small" disabled={busy} onClick={() => run(() => api("/api/settings/telegram", { method: "POST", body: JSON.stringify(tg) }).then(() => { setTg(t => ({ ...t, token: "" })); load(); }), "Telegram disimpan.")}>Simpan</button><button className="btn secondary small" disabled={busy} onClick={() => run(() => api("/api/settings/telegram/test", { method: "POST", body: "{}" }), "Pesan tes Telegram terkirim.")}>Kirim tes</button></div>
      </div></div>

      <div className="panel security-panel"><h3>Cara kerja pembayaran</h3><p><b>GoPay Merchant (QRIS):</b> kasir pilih produk → tampil QR dengan nominal terisi → pelanggan scan &amp; bayar → notifikasi masuk ke HP ini → transaksi lunas otomatis. Bila ada beberapa transaksi dengan nominal sama, yang paling lama menunggu dilunasi lebih dulu.<br/><b>Manual:</b> untuk transfer/e-wallet lain. Terima uangnya, cek sendiri, lalu tekan “Uang sudah diterima”.<br/><b>Tunai:</b> langsung lunas.<br/>Notifikasi Android bukan API resmi dan bisa terlambat/berubah format; untuk nominal besar, cek saldo di aplikasi GoPay Merchant.</p></div>
    </div></>;
}
