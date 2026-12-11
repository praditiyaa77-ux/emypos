import React, { useEffect, useMemo, useState } from "react";
import {
  LayoutDashboard, ShoppingCart, Package, Boxes, ReceiptText, ChartNoAxesCombined,
  Settings, Search, Plus, Minus, Trash2, LogOut, Bell, Menu, X, ArrowUpRight,
  Wallet, TrendingUp, AlertTriangle, CreditCard, Banknote, QrCode, CheckCircle2,
  Clock3, ImagePlus, RefreshCw, ExternalLink
} from "lucide-react";

const money = n => new Intl.NumberFormat("id-ID", { style: "currency", currency: "IDR", maximumFractionDigits: 0 }).format(Number(n || 0));
const api = async (url, options = {}) => {
  const token = localStorage.getItem("emypos_token");
  const res = await fetch(url, { ...options, headers: { "Content-Type": "application/json", ...(token ? { Authorization: `Bearer ${token}` } : {}), ...(options.headers || {}) } });
  const data = res.status === 204 ? null : await res.json().catch(() => ({}));
  if (res.status === 401) { localStorage.removeItem("emypos_token"); location.reload(); }
  if (!res.ok) throw new Error(data?.error || "Permintaan gagal.");
  return data;
};

function Login({ onLogin }) {
  const [username,setUsername] = useState("admin"), [password,setPassword] = useState(""), [error,setError] = useState(""), [busy,setBusy] = useState(false);
  async function submit(e) {
    e.preventDefault(); setBusy(true); setError("");
    try { const d = await api("/api/auth/login", { method:"POST", body:JSON.stringify({username,password}) }); localStorage.setItem("emypos_token",d.token); onLogin(d.user); }
    catch(e) { setError(e.message); } finally { setBusy(false); }
  }
  return <main className="login-wrap"><div className="login-art"><div className="brand-mark">e.</div><div><span className="eyebrow">POINT OF SALE / INVENTORY</span><h1>Make every<br/>sale count.</h1><p>Operasional toko, lebih rapi. Dari transaksi pertama sampai laporan penjualan.</p></div><span className="login-foot">EMY POS · 2026</span></div><form className="login-card" onSubmit={submit}><span className="eyebrow">WELCOME BACK</span><h2>Masuk ke EmyPOS</h2><p className="muted">Gunakan akun administrator toko.</p><label>Username<input value={username} onChange={e=>setUsername(e.target.value)} autoComplete="username"/></label><label>Password<input type="password" value={password} onChange={e=>setPassword(e.target.value)} autoComplete="current-password"/></label>{error&&<div className="error">{error}</div>}<button className="btn primary full" disabled={busy}>{busy?"Memeriksa…":"Masuk ke dashboard"} <ArrowUpRight size={16}/></button><small className="muted">Kredensial awal mengikuti ADMIN_USERNAME dan ADMIN_PASSWORD di .env.</small></form></main>;
}

export default function App() {
  const [user,setUser] = useState(null), [page,setPage] = useState("dashboard"), [mobileNav,setMobileNav] = useState(false);
  const [summary,setSummary] = useState(null), [products,setProducts] = useState([]), [transactions,setTransactions] = useState([]);
  const [query,setQuery] = useState(""), [cart,setCart] = useState([]), [modal,setModal] = useState(null), [toast,setToast] = useState("");
  const [busy,setBusy] = useState(false);
  const notify = msg => { setToast(msg); setTimeout(()=>setToast(""),3200); };
  async function refresh() {
    try {
      const [s,p,t] = await Promise.all([api("/api/summary"),api("/api/products"),api("/api/transactions")]);
      setSummary(s); setProducts(p); setTransactions(t);
    } catch(e) { notify(e.message); }
  }
  useEffect(()=>{ if(localStorage.getItem("emypos_token")) api("/api/auth/me").then(d=>setUser(d.user)).catch(()=>{}); },[]);
  useEffect(()=>{ if(user) refresh(); },[user]);
  useEffect(()=>{ if(!user || page!=="transactions") return; const timer=setInterval(()=>refresh(),5000); return ()=>clearInterval(timer); },[user,page]);
  const filtered = useMemo(()=>products.filter(p=>(p.name+" "+p.sku+" "+p.category).toLowerCase().includes(query.toLowerCase())),[products,query]);
  const cartTotal = cart.reduce((s,x)=>s+x.price*x.qty,0);
  function addCart(p) { setCart(old=>{const found=old.find(x=>x.id===p.id); return found?old.map(x=>x.id===p.id?{...x,qty:x.qty+1}:x):[...old,{...p,qty:1}];}); }
  function changeQty(id,delta) { setCart(old=>old.map(x=>x.id===id?{...x,qty:x.qty+delta}:x).filter(x=>x.qty>0)); }
  async function checkout(method) {
    if(!cart.length) return;
    setBusy(true);
    try {
      const result = await api("/api/checkout",{method:"POST",body:JSON.stringify({items:cart.map(x=>({productId:x.id,qty:x.qty})),paymentMethod:method,discount:0})});
      setCart([]); setModal(method==="gopay"?{type:"gopay",data:result}:method==="manual"?{type:"manual",data:result}:{type:"success",data:result});
      refresh();
    } catch(e) { notify(e.message); } finally { setBusy(false); }
  }
  if(!user) return <Login onLogin={setUser}/>;
  const nav = [
    ["dashboard","Overview",LayoutDashboard],["cashier","Kasir",ShoppingCart],["products","Produk",Package],
    ["inventory","Inventaris",Boxes],["transactions","Transaksi",ReceiptText],["reports","Laporan",ChartNoAxesCombined],["settings","Pengaturan",Settings]
  ];
  return <div className="app-shell">
    <aside className={`sidebar ${mobileNav?"open":""}`}><div className="brand"><div className="brand-mark">e.</div><div><b>emypos</b><small>RETAIL OPERATING SYSTEM</small></div><button className="icon-btn mobile-close" onClick={()=>setMobileNav(false)}><X/></button></div><div className="store-switch"><div className="store-avatar">E</div><div><b>Emy Store</b><small>Single store</small></div><span className="online-dot"/></div><span className="nav-label">WORKSPACE</span><nav>{nav.map(([id,label,Icon])=><button key={id} className={`nav-item ${page===id?"active":""}`} onClick={()=>{setPage(id);setMobileNav(false);}}><Icon size={18}/><span>{label}</span>{id==="cashier"&&<kbd>F2</kbd>}</button>)}</nav><div className="sidebar-bottom"><div className="help-card"><span className="help-icon">✳</span><b>Butuh bantuan?</b><p>Lihat panduan penggunaan EmyPOS.</p><span>GoPay Merchant · Android listener</span></div><button className="profile" onClick={()=>{localStorage.removeItem("emypos_token");setUser(null);}}><div className="profile-avatar">A</div><div><b>{user.username}</b><small>Administrator</small></div><LogOut size={16}/></button></div></aside>
    {mobileNav&&<div className="scrim" onClick={()=>setMobileNav(false)}/>}
    <main className="main-area"><header className="topbar"><div className="top-left"><button className="icon-btn mobile-menu" onClick={()=>setMobileNav(true)}><Menu/></button><div><span className="eyebrow">MONDAY, 12 DECEMBER 2026</span><h2>{nav.find(x=>x[0]===page)?.[1]}</h2></div></div><div className="top-actions"><span className="status-pill"><i/> Sistem berjalan</span><button className="icon-btn" title="Refresh" onClick={refresh}><RefreshCw size={17}/></button><button className="icon-btn notification"><Bell size={17}/></button></div></header>
      <div className="page-content">
        {page==="dashboard"&&<Dashboard summary={summary} transactions={transactions} products={products} onGo={setPage}/>}
        {page==="cashier"&&<section className="cashier-layout"><div className="catalog"><div className="section-head"><div><span className="eyebrow">POINT OF SALE</span><h1>Mulai transaksi.</h1></div><span className="count-label">{products.length} produk</span></div><div className="search-box"><Search size={17}/><input placeholder="Cari nama produk, SKU, kategori…" value={query} onChange={e=>setQuery(e.target.value)}/><kbd>⌘ K</kbd></div><div className="product-grid">{filtered.map(p=><button className="product-card" key={p.id} onClick={()=>addCart(p)}><div className="product-photo">{p.image_url?<img src={p.image_url} alt={p.name}/>:<Package size={25}/>}<span className="add-product"><Plus size={16}/></span></div><div className="product-meta"><span>{p.category}</span><b>{p.name}</b><strong>{money(p.price)}</strong><small>{p.stock} tersedia</small></div></button>)}</div>{!filtered.length&&<div className="empty">Belum ada produk yang cocok.</div>}</div><aside className="cart-panel"><div className="cart-title"><div><span className="eyebrow">CURRENT ORDER</span><h3>Keranjang <span>{cart.length}</span></h3></div><button className="text-btn" onClick={()=>setCart([])}>Kosongkan</button></div><div className="cart-lines">{cart.map(x=><div className="cart-line" key={x.id}><div className="cart-thumb">{x.image_url?<img src={x.image_url} alt=""/>:<Package size={17}/>}</div><div className="cart-line-info"><b>{x.name}</b><small>{money(x.price)}</small><div className="qty-control"><button onClick={()=>changeQty(x.id,-1)}><Minus size={12}/></button><span>{x.qty}</span><button onClick={()=>changeQty(x.id,1)}><Plus size={12}/></button></div></div><strong>{money(x.price*x.qty)}</strong></div>)}{!cart.length&&<div className="cart-empty"><ShoppingCart size={28}/><b>Keranjang masih kosong</b><span>Pilih produk untuk memulai transaksi.</span></div>}</div><div className="cart-summary"><div><span>Subtotal</span><b>{money(cartTotal)}</b></div><div><span>Diskon</span><b>{money(0)}</b></div><div className="grand-total"><span>Total pembayaran</span><strong>{money(cartTotal)}</strong></div><button className="btn primary full" disabled={!cart.length||busy} onClick={()=>checkout("gopay")}><CreditCard size={17}/> GoPay Merchant</button><div className="payment-actions"><button className="btn secondary" disabled={!cart.length||busy} onClick={()=>checkout("cash")}><Banknote size={16}/> Tunai</button><button className="btn secondary" disabled={!cart.length||busy} onClick={()=>checkout("manual")}><CreditCard size={16}/> Manual</button></div></div></aside></section>}
        {page==="products"&&<Products products={products} refresh={refresh} notify={notify} onAdd={()=>setModal({type:"product"})} onEdit={p=>setModal({type:"product",product:p})}/>}
        {page==="inventory"&&<Inventory products={products}/>}
        {page==="transactions"&&<Transactions transactions={transactions} refresh={refresh} notify={notify}/>}
        {page==="reports"&&<Reports summary={summary} transactions={transactions}/>}
        {page==="settings"&&<SettingsPage notify={notify}/>}
      </div>
    </main>
    {modal&&<Modal modal={modal} close={()=>setModal(null)} refresh={refresh} notify={notify}/>}
    {toast&&<div className="toast">{toast}</div>}
  </div>;
}

function Dashboard({summary,transactions,products,onGo}) {
  const stats=[["Omzet hari ini",money(summary?.today?.revenue),"Transaksi lunas hari ini",Wallet],["Transaksi hari ini",summary?.today?.count||0,"Semua metode pembayaran",ReceiptText],["Produk terdaftar",summary?.productCount||0,"Katalog toko",Package],["Stok perlu dicek",summary?.lowStock||0,"Stok ≤ 5 unit",AlertTriangle]];
  return <><div className="welcome-row"><div><span className="eyebrow">STORE OVERVIEW / TODAY</span><h1>Selamat datang kembali.</h1><p className="muted">Pantau aktivitas toko dan kelola operasional hari ini.</p></div><button className="btn primary" onClick={()=>onGo("cashier")}><Plus size={16}/> Transaksi baru</button></div><div className="stat-grid">{stats.map(([label,value,desc,Icon],i)=><div className="stat-card" key={label}><div className="stat-top"><span>{label}</span><div className={`stat-icon s${i}`}><Icon size={18}/></div></div><strong>{value}</strong><small>{desc}</small></div>)}</div><div className="dashboard-grid"><section className="panel sales-panel"><div className="panel-head"><div><span className="eyebrow">RECENT ACTIVITY</span><h3>Transaksi terbaru</h3></div><button className="text-btn" onClick={()=>onGo("transactions")}>Lihat semua <ArrowUpRight size={14}/></button></div><TransactionTable rows={transactions.slice(0,6)}/></section><section className="panel quick-panel"><span className="eyebrow">QUICK ACCESS</span><h3>Apa yang ingin kamu lakukan?</h3><button onClick={()=>onGo("cashier")}><div className="quick-icon"><ShoppingCart/></div><span><b>Buka kasir</b><small>Mulai penjualan baru</small></span><ArrowUpRight size={16}/></button><button onClick={()=>onGo("products")}><div className="quick-icon"><Package/></div><span><b>Kelola produk</b><small>Tambah dan perbarui katalog</small></span><ArrowUpRight size={16}/></button><button onClick={()=>onGo("inventory")}><div className="quick-icon"><Boxes/></div><span><b>Cek inventaris</b><small>Periksa ketersediaan stok</small></span><ArrowUpRight size={16}/></button></section></div><div className="bottom-note"><div><CheckCircle2 size={17}/><span><b>Semua sistem operasional.</b> Database lokal dan API siap digunakan.</span></div><span>EMY POS · v1.0.0</span></div></>;
}

function TransactionTable({rows}) {
  if(!rows?.length) return <div className="empty table-empty">Belum ada transaksi.</div>;
  return <div className="table-wrap"><table><thead><tr><th>INVOICE</th><th>WAKTU</th><th>METODE</th><th>TOTAL</th><th>STATUS</th></tr></thead><tbody>{rows.map(r=><tr key={r.id||r.invoice}><td><b>{r.invoice}</b></td><td>{new Date(r.created_at).toLocaleString("id-ID",{dateStyle:"medium",timeStyle:"short"})}</td><td>{r.payment_method==="gopay"?"GoPay Merchant":r.payment_method==="cash"?"Tunai":"Manual"}</td><td><b>{money(r.total)}</b></td><td><Status status={r.payment_status}/></td></tr>)}</tbody></table></div>;
}
function Status({status}) { const map={paid:["Lunas","good"],pending:["Menunggu GoPay","wait"],pending_manual:["Verifikasi manual","wait"]}; const [label,cls]=map[status]||[status,"wait"]; return <span className={`badge ${cls}`}>{label}</span>; }

function Products({products,refresh,notify,onAdd,onEdit}) {
  const [q,setQ]=useState("");
  const rows=products.filter(p=>p.name.toLowerCase().includes(q.toLowerCase())||(p.sku||"").toLowerCase().includes(q.toLowerCase()));
  return <><div className="welcome-row"><div><span className="eyebrow">CATALOG MANAGEMENT</span><h1>Produk toko.</h1><p className="muted">Kelola katalog, harga, dan foto produk.</p></div><button className="btn primary" onClick={onAdd}><Plus size={16}/> Tambah produk</button></div><div className="panel"><div className="list-toolbar"><div className="search-box compact"><Search size={16}/><input placeholder="Cari produk…" value={q} onChange={e=>setQ(e.target.value)}/></div><span className="muted">{rows.length} produk</span></div><div className="product-table">{rows.map(p=><div className="product-row" key={p.id}><div className="row-product-img">{p.image_url?<img src={p.image_url} alt=""/>:<Package/>}</div><div className="row-product-name"><b>{p.name}</b><small>{p.sku||"Tanpa SKU"} · {p.category}</small></div><div><small className="muted">HARGA JUAL</small><b>{money(p.price)}</b></div><div><small className="muted">STOK</small><b>{p.stock} unit</b></div><button className="btn secondary small" onClick={()=>onEdit(p)}>Edit</button></div>)}</div>{!rows.length&&<div className="empty">Belum ada produk. Tambahkan produk pertama.</div>}</div></>;
}

function Inventory({products}) {
  return <><div className="welcome-row"><div><span className="eyebrow">STOCK CONTROL</span><h1>Inventaris.</h1><p className="muted">Ringkasan ketersediaan produk saat ini.</p></div></div><div className="stat-grid three"><div className="stat-card"><span>Total SKU</span><strong>{products.length}</strong><small>Produk aktif</small></div><div className="stat-card"><span>Total unit</span><strong>{products.reduce((a,p)=>a+p.stock,0)}</strong><small>Akumulasi stok</small></div><div className="stat-card"><span>Perlu restock</span><strong>{products.filter(p=>p.stock<=5).length}</strong><small>Stok lima atau kurang</small></div></div><div className="panel"><div className="panel-head"><h3>Posisi stok</h3><span className="muted">Batas stok rendah: 5 unit</span></div><div className="table-wrap"><table><thead><tr><th>PRODUK</th><th>SKU</th><th>KATEGORI</th><th>STOK</th><th>KONDISI</th></tr></thead><tbody>{products.map(p=><tr key={p.id}><td><b>{p.name}</b></td><td>{p.sku||"—"}</td><td>{p.category}</td><td><b>{p.stock}</b></td><td>{p.stock<=5?<span className="badge bad">Perlu restock</span>:<span className="badge good">Aman</span>}</td></tr>)}</tbody></table></div></div></>;
}
function Transactions({transactions,refresh,notify}) {
  async function confirm(id) { try { await api(`/api/transactions/${id}/confirm`,{method:"POST",body:"{}"}); notify("Pembayaran dikonfirmasi."); refresh(); } catch(e){notify(e.message);} }
  return <><div className="welcome-row"><div><span className="eyebrow">SALES LEDGER</span><h1>Semua transaksi.</h1><p className="muted">Riwayat pembayaran dan status pesanan.</p></div><button className="btn secondary" onClick={refresh}><RefreshCw size={15}/> Refresh</button></div><div className="panel"><TransactionTable rows={transactions}/><div className="manual-list">{transactions.filter(x=>["pending_manual","pending"].includes(x.payment_status)).map(x=><div key={x.id}><span>{x.invoice} · {money(x.total)}</span><button className="btn primary small" onClick={()=>confirm(x.id)}>Konfirmasi pembayaran</button></div>)}</div></div></>;
}
function Reports({summary,transactions}) {
  const paid=transactions.filter(x=>x.payment_status==="paid");
  const total=paid.reduce((a,x)=>a+x.total,0);
  const methods=["gopay","cash","manual"].map(m=>({m,n:paid.filter(x=>x.payment_method===m).length}));
  return <><div className="welcome-row"><div><span className="eyebrow">BUSINESS INTELLIGENCE</span><h1>Laporan penjualan.</h1><p className="muted">Ringkasan dari transaksi yang sudah lunas.</p></div></div><div className="stat-grid three"><div className="stat-card"><span>Omzet tercatat</span><strong>{money(total)}</strong><small>Dari transaksi yang dimuat</small></div><div className="stat-card"><span>Transaksi lunas</span><strong>{paid.length}</strong><small>Semua metode</small></div><div className="stat-card"><span>Rata-rata transaksi</span><strong>{money(paid.length?Math.round(total/paid.length):0)}</strong><small>Nilai rata-rata</small></div></div><div className="panel report-panel"><div className="panel-head"><h3>Komposisi metode pembayaran</h3></div>{methods.map(x=><div className="method-row"><span>{x.m==="gopay"?"GoPay Merchant":x.m==="cash"?"Tunai":"Manual"}</span><div className="bar-track"><i style={{width:`${paid.length?x.n/paid.length*100:0}%`}}/></div><b>{x.n}</b></div>)}<p className="muted report-foot">Catatan: laporan ini menghitung transaksi yang saat ini dimuat (maksimal 100 transaksi terbaru). Untuk laporan periode panjang, gunakan ekspor/endpoint laporan pada pengembangan berikutnya.</p></div></>;
}
function SettingsPage({notify}) {
  const [state,setState]=useState(null);
  useEffect(()=>{api("/api/settings/integrations").then(setState).catch(e=>notify(e.message));},[]);
  async function test(){try{await api("/api/settings/telegram/test",{method:"POST",body:"{}"});notify("Pesan tes Telegram berhasil dikirim.");}catch(e){notify(e.message);}}
  return <><div className="welcome-row"><div><span className="eyebrow">SYSTEM CONFIGURATION</span><h1>Pengaturan.</h1><p className="muted">Status koneksi layanan eksternal.</p></div></div><div className="settings-grid"><div className="panel integration-card"><div className="integration-icon telegram">✈</div><div><h3>Telegram Bot</h3><p className="muted">Notifikasi transaksi dan perintah monitoring.</p><Status status={state?.telegram?"paid":"pending"}/></div><button className="btn secondary small" onClick={test}>Kirim tes</button></div><div className="panel integration-card"><div className="integration-icon gateway"><CreditCard/></div><div><h3>GoPay Merchant Listener</h3><p className="muted">Menerima notifikasi pembayaran dari aplikasi Android pendamping.</p><Status status={state?.gopayListener?"paid":"pending"}/><small className="muted">APK tersedia di GitHub Actions → emypos-android.</small></div></div><div className="panel security-panel"><h3>Android companion</h3><p>Install APK EmyPOS GoPay Listener pada HP kasir, masukkan URL server dan device token, lalu aktifkan Notification Access. Gunakan HTTPS dan package name aplikasi merchant yang benar.</p></div></div></>;
}

function Modal({modal,close,refresh,notify}) {
  const [form,setForm]=useState(modal.product?{...modal.product}:{name:"",sku:"",category:"Umum",price:"",cost:"",stock:"",image_url:""});
  const [search,setSearch]=useState(""),[images,setImages]=useState([]),[loading,setLoading]=useState(false);
  const set=(k,v)=>setForm(x=>({...x,[k]:v}));
  async function save(e){e.preventDefault();setLoading(true);try{const body={...form,price:Number(form.price),cost:Number(form.cost||0),stock:Number(form.stock||0)};await api(modal.product?`/api/products/${modal.product.id}`:"/api/products",{method:modal.product?"PUT":"POST",body:JSON.stringify(body)});notify("Produk berhasil disimpan.");refresh();close();}catch(e){notify(e.message);}finally{setLoading(false);}}
  async function findImages(){setLoading(true);try{setImages(await api(`/api/images/search?q=${encodeURIComponent(search)}`));}catch(e){notify(e.message);}finally{setLoading(false);}}
  if(["gopay","success","manual"].includes(modal.type)) return <div className="modal-backdrop" onClick={close}><div className="modal payment-modal" onClick={e=>e.stopPropagation()}><button className="modal-close" onClick={close}><X/></button>{modal.type==="gopay"?<><div className="payment-mark"><CreditCard/></div><span className="eyebrow">GOPAY MERCHANT</span><h2>Menunggu notifikasi pembayaran.</h2><p className="muted">Selesaikan pembayaran pada aplikasi GoPay Merchant. Listener Android akan mencocokkan nominal jika notifikasi pembayaran berhasil diterima.</p><strong className="pay-total">{money(modal.data.total)}</strong><small className="muted">Invoice {modal.data.invoice}</small><p className="tiny-note">Jangan tandai lunas hanya berdasarkan tampilan di HP pelanggan. Periksa aplikasi merchant jika status belum berubah.</p></>:modal.type==="manual"?<><div className="payment-mark"><Clock3/></div><h2>Menunggu verifikasi.</h2><p className="muted">Invoice {modal.data.invoice} dicatat sebagai pembayaran manual dan belum mengurangi stok.</p><strong className="pay-total">{money(modal.data.total)}</strong><p className="tiny-note">Konfirmasi pembayaran melalui menu Transaksi setelah pembayaran benar-benar diterima.</p></>:<><div className="payment-mark"><CheckCircle2/></div><h2>Pembayaran tunai tercatat.</h2><p className="muted">Invoice {modal.data.invoice}</p><strong className="pay-total">{money(modal.data.total)}</strong><p className="tiny-note">Stok telah diperbarui.</p></>}<button className="btn secondary full" onClick={close}>Selesai</button></div></div>;
  return <div className="modal-backdrop" onClick={close}><form className="modal product-modal" onSubmit={save} onClick={e=>e.stopPropagation()}><div className="modal-head"><div><span className="eyebrow">PRODUCT CATALOG</span><h2>{modal.product?"Edit produk":"Produk baru"}</h2></div><button type="button" className="modal-close" onClick={close}><X/></button></div><label>Nama produk<input required value={form.name} onChange={e=>set("name",e.target.value)}/></label><div className="form-row"><label>SKU<input value={form.sku||""} onChange={e=>set("sku",e.target.value)}/></label><label>Kategori<input value={form.category} onChange={e=>set("category",e.target.value)}/></label></div><div className="form-row"><label>Harga jual (Rp)<input required type="number" min="0" value={form.price} onChange={e=>set("price",e.target.value)}/></label><label>Harga modal (Rp)<input type="number" min="0" value={form.cost} onChange={e=>set("cost",e.target.value)}/></label></div><label>Stok<input type="number" min="0" value={form.stock} onChange={e=>set("stock",e.target.value)}/></label><label>URL foto produk<input value={form.image_url||""} onChange={e=>set("image_url",e.target.value)} placeholder="https://…"/></label><div className="image-search"><div className="search-box compact"><Search size={15}/><input placeholder="Cari foto produk di Google…" value={search} onChange={e=>setSearch(e.target.value)}/></div><button type="button" className="btn secondary small" onClick={findImages} disabled={!search||loading}><ImagePlus size={14}/> Cari</button></div>{images.length>0&&<div className="image-results">{images.map((im,i)=><button type="button" key={i} onClick={()=>set("image_url",im.image)} title={im.title}><img src={im.thumbnail||im.image} alt={im.title}/></button>)}</div>}<small className="tiny-note">Pencarian memerlukan Google Custom Search API dan Search Engine ID. Pastikan hak penggunaan gambar dan atribusi sumber sebelum digunakan.</small><div className="modal-actions"><button type="button" className="btn secondary" onClick={close}>Batal</button><button className="btn primary" disabled={loading}>{loading?"Menyimpan…":"Simpan produk"}</button></div></form></div>;
}