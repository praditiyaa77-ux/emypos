import { db } from "./db.js";
import { sendTelegram } from "./telegram.js";

export function markTransactionPaid(invoice, receivedAmount = null) {
  const txn = db.prepare("SELECT * FROM transactions WHERE invoice = ?").get(invoice);
  if (!txn || txn.payment_status === "paid") return { changed: false, transaction: txn };
  if (receivedAmount != null && Number(receivedAmount) !== txn.total) throw new Error("Nominal pembayaran tidak cocok.");
  const apply = db.transaction(() => {
    const current = db.prepare("SELECT * FROM transactions WHERE id=?").get(txn.id);
    if (current.payment_status === "paid") return false;
    const items = db.prepare("SELECT * FROM transaction_items WHERE transaction_id=?").all(txn.id);
    for (const item of items) {
      if (item.product_id) {
        const product = db.prepare("SELECT stock FROM products WHERE id=?").get(item.product_id);
        if (!product || product.stock < item.qty) throw new Error(`Stok tidak cukup untuk ${item.product_name}`);
        db.prepare("UPDATE products SET stock=stock-?, updated_at=CURRENT_TIMESTAMP WHERE id=?").run(item.qty, item.product_id);
        db.prepare("INSERT INTO stock_movements(product_id,change_qty,reason,transaction_id) VALUES(?,?,?,?)").run(item.product_id, -item.qty, "Penjualan", txn.id);
      }
    }
    db.prepare("UPDATE transactions SET payment_status='paid',paid_at=CURRENT_TIMESTAMP WHERE id=? AND payment_status!='paid'").run(txn.id);
    return true;
  });
  const changed = apply();
  if (changed) sendTelegram(`✅ <b>PEMBAYARAN DITERIMA</b>\nInvoice: ${txn.invoice}\nTotal: Rp${txn.total.toLocaleString("id-ID")}\nMetode: ${txn.payment_method}`).catch(console.error);
  return { changed: Boolean(changed), transaction: txn };
}
