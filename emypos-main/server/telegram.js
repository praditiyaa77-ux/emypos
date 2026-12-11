import TelegramBot from "node-telegram-bot-api";

let bot = null;
let offset = 0;
let pollingTimer = null;

export function telegramReady() {
  return Boolean(process.env.TELEGRAM_BOT_TOKEN && process.env.TELEGRAM_CHAT_ID);
}
export async function sendTelegram(message) {
  if (!telegramReady()) return { skipped: true };
  const token = process.env.TELEGRAM_BOT_TOKEN;
  const chatId = process.env.TELEGRAM_CHAT_ID;
  const response = await fetch(`https://api.telegram.org/bot${token}/sendMessage`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ chat_id: chatId, text: message, parse_mode: "HTML", disable_web_page_preview: true })
  });
  const result = await response.json();
  if (!result.ok) throw new Error(result.description || "Telegram send failed");
  return result;
}
async function reply(chatId, text) {
  const token = process.env.TELEGRAM_BOT_TOKEN;
  await fetch(`https://api.telegram.org/bot${token}/sendMessage`, {
    method: "POST", headers: { "content-type": "application/json" },
    body: JSON.stringify({ chat_id: chatId, text, parse_mode: "HTML" })
  });
}
export function startTelegramPolling() {
  const token = process.env.TELEGRAM_BOT_TOKEN;
  if (!token || process.env.TELEGRAM_POLLING === "false" || pollingTimer) return;
  const poll = async () => {
    try {
      const r = await fetch(`https://api.telegram.org/bot${token}/getUpdates?timeout=20&offset=${offset}`, { signal: AbortSignal.timeout(25000) });
      const data = await r.json();
      if (data.ok) {
        for (const update of data.result) {
          offset = update.update_id + 1;
          const msg = update.message;
          if (!msg?.text) continue;
          const cmd = msg.text.trim().split(/\s+/)[0].split("@")[0];
          if (cmd === "/start" || cmd === "/help") {
            await reply(msg.chat.id, "EmyPOS Bot\\n/status — status sistem\\n/today — ringkasan penjualan hari ini\\n/lowstock — produk stok rendah\\n\\nBot ini hanya untuk notifikasi dan monitoring.");
          } else if (cmd === "/status") {
            await reply(msg.chat.id, "EmyPOS aktif. Waktu server: " + new Date().toLocaleString("id-ID", { timeZone: "Asia/Jakarta" }));
          } else if (cmd === "/today" || cmd === "/lowstock") {
            // Read-only reports are served by the API process via SQLite.
            const { db } = await import("./db.js");
            if (cmd === "/today") {
              const row = db.prepare("SELECT COUNT(*) count, COALESCE(SUM(total),0) revenue FROM transactions WHERE payment_status='paid' AND date(created_at,'localtime')=date('now','localtime')").get();
              await reply(msg.chat.id, `Penjualan hari ini\\nTransaksi: ${row.count}\\nOmzet: Rp${Number(row.revenue).toLocaleString("id-ID")}`);
            } else {
              const rows = db.prepare("SELECT name,stock FROM products WHERE stock <= 5 ORDER BY stock ASC LIMIT 20").all();
              await reply(msg.chat.id, rows.length ? "Stok rendah:\\n" + rows.map(x => `${x.name}: ${x.stock}`).join("\\n") : "Tidak ada stok rendah.");
            }
          }
        }
      }
    } catch (e) {
      console.error("[Telegram polling]", e.message);
    }
    pollingTimer = setTimeout(poll, 1000);
  };
  poll();
}
