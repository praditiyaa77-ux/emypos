import React, { useEffect, useMemo, useRef, useState } from "react";
import {
  LayoutDashboard, ShoppingCart, Package, Boxes, ReceiptText, ChartNoAxesCombined,
  Settings, Search, Plus, Minus, Trash2, LogOut, Bell, Menu, X, ArrowUpRight,
  Wallet, TrendingUp, AlertTriangle, CreditCard, Banknote, QrCode, CheckCircle2,
  Clock3, ImagePlus, RefreshCw, ExternalLink, ScanBarcode
} from "lucide-react";
import { api, isNative } from "./native.js";
import { DisplayScreen, showState, setAppMode, restoreBackup } from "./display.jsx";
import { money, Logo, Status, Transactions, SettingsPage, Modal, sendReceipt } from "./features.jsx";

function Login({ onLogin }) {
  const [username,setUsername] = useState("admin"), [password,setPassword] = useState(""), [error,setError] = useState(""), [busy,setBusy] = useState(false);
  async function submit(e) {
    e.preventDefault(); setBusy(true); setError("");
    try { const d = await api("/api/auth/login", { method:"POST", body:JSON.stringify({username,password}) }); localStorage.setItem("emypos_token",d.token); onLogin(d.user); }
    catch(e) { setError(e.message); } finally { setBusy(false); }
  }
  return <main className="login-wrap"><div className="login-art"><Logo/><div><span className="eyebrow">POINT OF SALE / INVENTORY</span><h1>Make every<br/>sale count.</h1><p>Operasional toko, lebih rapi. Dari transaksi pertama sampai laporan penjualan.</p></div><span className="login-foot">EMY POS · 2026</span></div><form className="login-card" onSubmit={submit}><span className="eyebrow">WELCOME BACK</span><h2>Masuk ke Emy Pos</h2><p className="muted">Gunakan akun administrator toko.</p><label>Username<input value={username} onChange={e=>setUsername(e.target.value)} autoComplete="username"/></label><label>Password<input type="password" value={password} onChange={e=>setPassword(e.target.value)} autoComplete="current-password"/></label>{error&&<div className="error">{error}</div>}<button className="btn primary full" disabled={busy}>{busy?"Memeriksa…":"Masuk ke dashboard"} <ArrowUpRight size={16}/></button>{isNative&&<button type="button" className="btn secondary full" onClick={()=>setAppMode("display")}>Mode Layar Pelanggan (HP ini)</button>}{isNative&&<button type="button" className="btn secondary full" onClick={()=>restoreBackup(setError)}>Pulihkan dari file backup</button>}<small className="muted">{isNative?"Login pertama kali: username dan password yang kamu isi menjadi akun kasir di HP ini (password minimal 6 karakter).":"Kredensial awal mengikuti ADMIN_USERNAME dan ADMIN_PASSWORD di .env."}</small></form></main>;
}

export default function App() {
  const [user,setUser] = useState(null), [page,setPage] = useState("dashboard"), [mobileNav,setMobileNav] = useState(false);
  const [summary,setSummary] = useState(null), [products,setProducts] = useState([]), [transactions,setTransactions] = useState([]);
  const [query,setQuery] = useState(""), [cart,setCart] = useState([]), [modal,setModal] = useState(null), [toast,setToast] = useState("");
  const [busy,setBusy] = useState(false);
  const [cash,setCash] = useState("");
  const [mode,setMode] = useState(isNative?null:"cashier");
  const changed = useRef(null), hadCart = useRef(false), checkedOut = useRef(false);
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
  useEffect(()=>{ if(!user || !isNative) return; const t=setInterval(()=>api("/api/receipt/notice").then(r=>{if(r?.message) notify(r.message);}).catch(()=>{}),4000); return ()=>clearInterval(t); },[user]);
  useEffect(()=>{ if(isNative) api("/api/mode").then(r=>setMode(r.mode)).catch(()=>setMode("cashier")); },[]);
  useEffect(()=>{
    if(!user || !isNative) return;
    if(cart.length) { hadCart.current=true; showState({view:"cart",items:cart.map(x=>({id:x.id,name:x.name,qty:x.qty,price:x.price})),subtotal:cartTotal,discount:0,total:cartTotal,received:Number(cash)||0,changed:changed.current}); }
    else if(hadCart.current) { hadCart.current=false; if(!checkedOut.current) showState({view:"idle"}); checkedOut.current=false; }
  },[cart,cash]);
  const filtered = useMemo(()=>products.filter(p=>(p.name+" "+p.sku+" "+p.category).toLowerCase().includes(query.toLowerCase())),[products,query]);
  const cartTotal = cart.reduce((s,x)=>s+x.price*x.qty,0);
  function addCart(p) { changed.current=p.id; setCart(old=>{const found=old.find(x=>x.id===p.id); return found?old.map(x=>x.id===p.id?{...x,qty:x.qty+1}:x):[...old,{...p,qty:1}];}); }
  function changeQty(id,delta) { changed.current=id; setCart(old=>old.map(x=>x.id===id?{...x,qty:x.qty+delta}:x).filter(x=>x.qty>0)); }
  async function checkout(method) {
    if(!cart.length) return;
    setBusy(true);
    try {
      const result = await api("/api/checkout",{method:"POST",body:JSON.stringify({items:cart.map(x=>({productId:x.id,qty:x.qty})),paymentMethod:method,discount:0,...(method==="cash"&&cash?{cashReceived:Number(cash)}:{})})});
      checkedOut.current=true; setCart([]); setCash(""); setModal(method==="gopay"?{type:"gopay",data:result}:method==="manual"?{type:"manual",data:result}:{type:"success",data:result});
      refresh();
    } catch(e) { notify(e.message); if(/QRIS belum diatur/.test(e.message)) setPage("settings"); } finally { setBusy(false); }
  }
  async function scanToCart() {
    try {
      const r = await api("/api/native/scan",{method:"POST",body:"{}"});
      if(!r.code) return;
      const p = products.find(x=>(x.sku||"")===r.code || (/^\d{12}$/.test(x.sku||"") && r.code.length===13 && r.code.startsWith(x.sku)));
      if(!p) return notify(`Barcode ${r.code} belum terdaftar. Tambahkan di menu Produk.`);
      if(p.stock<=0) return notify(`Stok ${p.name} habis.`);
      addCart(p); notify(`${p.name} ditambahkan.`);
    } catch(e) { notify(e.message); }
  }
  if(mode===null) return null;
  if(mode==="display") return <DisplayScreen/>;
  if(!user) return <Login onLogin={setUser}/>;
  const nav = [
    ["dashboard","Overview",LayoutDashboard],["cashier","Kasir",ShoppingCart],["products","Produk",Package],
    ["inventory","Inventaris",Boxes],["transactions","Transaksi",ReceiptText],["reports","Laporan",ChartNoAxesCombined],["settings","Pengaturan",Settings]
  ];
  return <div className="app-shell">
    <aside className={`sidebar ${mobileNav?"open":""}`}><div className="brand"><Logo/><div><b>Emy Pos</b><small>RETAIL OPERATING SYSTEM</small></div><button className="icon-btn mobile-close" onClick={()=>setMobileNav(false)}><X/></button></div><div className="store-switch"><div className="store-avatar">E</div><div><b>Emy Pos</b><small>Single store</small></div><span className="online-dot"/></div><span className="nav-label">WORKSPACE</span><nav>{nav.map(([id,label,Icon])=><button key={id} className={`nav-item ${page===id?"active":""}`} onClick={()=>{setPage(id);setMobileNav(false);}}><Icon size={18}/><span>{label}</span>{id==="cashier"&&<kbd>F2</kbd>}</button>)}</nav><div className="sidebar-bottom"><div className="help-card"><span className="help-icon">✳</span><b>Butuh bantuan?</b><p>Lihat panduan penggunaan EmyPOS.</p><span>GoPay Merchant · Android listener</span></div><button className="profile" onClick={()=>{localStorage.removeItem("emypos_token");setUser(null);}}><div className="profile-avatar">A</div><div><b>{user.username}</b><small>Administrator</small></div><LogOut size={16}/></button></div></aside>
    {mobileNav&&<div className="scrim" onClick={()=>setMobileNav(false)}/>}
    <main className="main-area"><header className="topbar"><div className="top-left"><button className="icon-btn mobile-menu" onClick={()=>setMobileNav(true)}><Menu/></button><div><span className="eyebrow">{new Date().toLocaleDateString("id-ID",{weekday:"long",day:"numeric",month:"long",year:"numeric"}).toUpperCase()}</span><h2>{nav.find(x=>x[0]===page)?.[1]}</h2></div></div><div className="top-actions"><span className="status-pill"><i/> Sistem berjalan</span><button className="icon-btn" title="Refresh" onClick={refresh}><RefreshCw size={17}/></button><button className="icon-btn notification"><Bell size={17}/></button></div></header>
      <div className="page-content">
        {page==="dashboard"&&<Dashboard summary={summary} transactions={transactions} products={products} onGo={setPage}/>}
        {page==="cashier"&&<section className="cashier-layout"><div className="catalog"><div className="section-head"><div><span className="eyebrow">POINT OF SALE</span><h1>Mulai transaksi.</h1></div><span className="count-label">{products.length} produk</span></div><div className="search-box"><Search size={17}/><input placeholder="Cari nama, barcode/SKU, kategori…" value={query} onChange={e=>setQuery(e.target.value)}/>{isNative?<button className="scan-btn" title="Scan barcode produk" onClick={scanToCart}><ScanBarcode size={17}/></button>:<kbd>⌘ K</kbd>}</div><div className="product-grid">{filtered.map(p=><button className="product-card" key={p.id} onClick={()=>addCart(p)}><div className="product-photo">{p.image_url?<img src={p.image_url} alt={p.name}/>:<Package size={25}/>}<span className="add-product"><Plus size={16}/></span></div><div className="product-meta"><span>{p.category}</span><b>{p.name}</b><strong>{money(p.price)}</strong><small>{p.stock} tersedia</small></div></button>)}</div>{!filtered.length&&<div className="empty">Belum ada produk yang cocok.</div>}</div><aside className="cart-panel"><div className="cart-title"><div><span className="eyebrow">CURRENT ORDER</span><h3>Keranjang <span>{cart.length}</span></h3></div><button className="text-btn" onClick={()=>setCart([])}>Kosongkan</button></div><div className="cart-lines">{cart.map(x=><div className="cart-line" key={x.id}><div className="cart-thumb">{x.image_url?<img src={x.image_url} alt=""/>:<Package size={17}/>}</div><div className="cart-line-info"><b>{x.name}</b><small>{money(x.price)}</small><div className="qty-control"><button onClick={()=>changeQty(x.id,-1)}><Minus size={12}/></button><span>{x.qty}</span><button onClick={()=>changeQty(x.id,1)}><Plus size={12}/></button></div></div><strong>{money(x.price*x.qty)}</strong></div>)}{!cart.length&&<div className="cart-empty"><ShoppingCart size={28}/><b>Keranjang masih kosong</b><span>Pilih produk untuk memulai transaksi.</span></div>}</div><div className="cart-summary"><div><span>Subtotal</span><b>{money(cartTotal)}</b></div><div><span>Diskon</span><b>{money(0)}</b></div><div className="grand-total"><span>Total pembayaran</span><strong>{money(cartTotal)}</strong></div><label className="set-field">Uang diterima (tunai, kosong = uang pas)<input inputMode="numeric" value={cash} onChange={e=>setCash(e.target.value.replace(/\D/g,""))}/></label>{cash&&<div><span>Kembalian</span><b>{Number(cash)>=cartTotal?money(Number(cash)-cartTotal):"Uang kurang"}</b></div>}<button className="btn primary full" disabled={!cart.length||busy} onClick={()=>checkout("gopay")}><CreditCard size={17}/> GoPay Merchant</button><div className="payment-actions"><button className="btn secondary" disabled={!cart.length||busy} onClick={()=>checkout("cash")}><Banknote size={16}/> Tunai</button><button className="btn secondary" disabled={!cart.length||busy} onClick={()=>checkout("manual")}><CreditCard size={16}/> Manual</button></div></div></aside></section>}
        {page==="products"&&<Products products={products} refresh={refresh} notify={notify} onAdd={()=>setModal({type:"product"})} onEdit={p=>setModal({type:"product",product:p})} onLabel={list=>setModal({type:"label",products:list})}/>}
        {page==="inventory"&&<Inventory products={products}/>}
        {page==="transactions"&&<Transactions sendReceipt={id=>sendReceipt(id,notify)} transactions={transactions} refresh={refresh} notify={notify} TransactionTable={TransactionTable} setModal={setModal}/>}
        {page==="reports"&&<Reports summary={summary} transactions={transactions}/>}
        {page==="settings"&&<SettingsPage notify={notify}/>}
      </div>
    </main>
    {modal&&<Modal key={modal.data?.id||modal.product?.id||"new"} modal={modal} close={()=>setModal(null)} refresh={refresh} notify={notify} onGo={setPage}/>}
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

function Products({products,refresh,notify,onAdd,onEdit,onLabel}) {
  const [q,setQ]=useState(""), [sel,setSel]=useState([]);
  const rows=products.filter(p=>p.name.toLowerCase().includes(q.toLowerCase())||(p.sku||"").toLowerCase().includes(q.toLowerCase()));
  return <><div className="welcome-row"><div><span className="eyebrow">CATALOG MANAGEMENT</span><h1>Produk toko.</h1><p className="muted">Kelola katalog, harga, dan foto produk.</p></div><button className="btn primary" onClick={onAdd}><Plus size={16}/> Tambah produk</button></div><div className="panel"><div className="list-toolbar"><div className="search-box compact"><Search size={16}/><input placeholder="Cari produk…" value={q} onChange={e=>setQ(e.target.value)}/></div><span className="muted">{rows.length} produk</span>{isNative&&sel.length>0&&<button className="btn primary small" onClick={()=>onLabel(products.filter(p=>sel.includes(p.id)))}>Cetak label ({sel.length})</button>}</div><div className="product-table">{rows.map(p=><div className="product-row" key={p.id}>{isNative&&<input type="checkbox" checked={sel.includes(p.id)} onChange={()=>setSel(sel.includes(p.id)?sel.filter(i=>i!==p.id):[...sel,p.id])}/>}<div className="row-product-img">{p.image_url?<img src={p.image_url} alt=""/>:<Package/>}</div><div className="row-product-name"><b>{p.name}</b><small>{p.sku||"Tanpa SKU"} · {p.category}</small></div><div><small className="muted">HARGA JUAL</small><b>{money(p.price)}</b></div><div><small className="muted">STOK</small><b>{p.stock} unit</b></div><button className="btn secondary small" onClick={()=>onEdit(p)}>Edit</button></div>)}</div>{!rows.length&&<div className="empty">Belum ada produk. Tambahkan produk pertama.</div>}</div></>;
}

function Inventory({products}) {
  return <><div className="welcome-row"><div><span className="eyebrow">STOCK CONTROL</span><h1>Inventaris.</h1><p className="muted">Ringkasan ketersediaan produk saat ini.</p></div></div><div className="stat-grid three"><div className="stat-card"><span>Total SKU</span><strong>{products.length}</strong><small>Produk aktif</small></div><div className="stat-card"><span>Total unit</span><strong>{products.reduce((a,p)=>a+p.stock,0)}</strong><small>Akumulasi stok</small></div><div className="stat-card"><span>Perlu restock</span><strong>{products.filter(p=>p.stock<=5).length}</strong><small>Stok lima atau kurang</small></div></div><div className="panel"><div className="panel-head"><h3>Posisi stok</h3><span className="muted">Batas stok rendah: 5 unit</span></div><div className="table-wrap"><table><thead><tr><th>PRODUK</th><th>SKU</th><th>KATEGORI</th><th>STOK</th><th>KONDISI</th></tr></thead><tbody>{products.map(p=><tr key={p.id}><td><b>{p.name}</b></td><td>{p.sku||"—"}</td><td>{p.category}</td><td><b>{p.stock}</b></td><td>{p.stock<=5?<span className="badge bad">Perlu restock</span>:<span className="badge good">Aman</span>}</td></tr>)}</tbody></table></div></div></>;
}

function Reports({summary,transactions}) {
  const paid=transactions.filter(x=>x.payment_status==="paid");
  const total=paid.reduce((a,x)=>a+x.total,0);
  const methods=["gopay","cash","manual"].map(m=>({m,n:paid.filter(x=>x.payment_method===m).length}));
  return <><div className="welcome-row"><div><span className="eyebrow">BUSINESS INTELLIGENCE</span><h1>Laporan penjualan.</h1><p className="muted">Ringkasan dari transaksi yang sudah lunas.</p></div></div><div className="stat-grid three"><div className="stat-card"><span>Omzet tercatat</span><strong>{money(total)}</strong><small>Dari transaksi yang dimuat</small></div><div className="stat-card"><span>Transaksi lunas</span><strong>{paid.length}</strong><small>Semua metode</small></div><div className="stat-card"><span>Rata-rata transaksi</span><strong>{money(paid.length?Math.round(total/paid.length):0)}</strong><small>Nilai rata-rata</small></div></div><div className="panel report-panel"><div className="panel-head"><h3>Komposisi metode pembayaran</h3></div>{methods.map(x=><div className="method-row"><span>{x.m==="gopay"?"GoPay Merchant":x.m==="cash"?"Tunai":"Manual"}</span><div className="bar-track"><i style={{width:`${paid.length?x.n/paid.length*100:0}%`}}/></div><b>{x.n}</b></div>)}<p className="muted report-foot">Catatan: laporan ini menghitung transaksi yang saat ini dimuat (maksimal 100 transaksi terbaru). Untuk laporan periode panjang, gunakan ekspor/endpoint laporan pada pengembangan berikutnya.</p></div></>;
}
