import { randomUUID } from 'node:crypto';
import { openAsBlob } from 'node:fs';
import { basename, extname, join } from 'node:path';
import { reportsDir, type readTelegramConfig } from './config.js';
import type { BotDb, Delivery } from './db.js';
import { sumCommission, type Report } from './report.js';
import { withLease } from './scheduler.js';

type TelegramConfig = ReturnType<typeof readTelegramConfig>;

class TelegramError extends Error {
  constructor(message: string, readonly retryAfterSeconds = 0) {
    super(message);
  }
}

function formatVnd(amount: string): string {
  const [integer, fraction] = amount.split('.');
  const grouped = integer!.replace(/\B(?=(\d{3})+(?!\d))/g, '.');
  return fraction ? `${grouped},${fraction} ₫` : `${grouped} ₫`;
}

export function reportSummary(report: Report, time: Date, timeZone: string, newOrders: number): string {
  const runTime = time.toLocaleString('vi-VN', { timeZone, dateStyle: 'short', timeStyle: 'short' });
  const missing = report.orders.filter((order) => order.commission === null).length;
  const total = report.orders.length > 0 && missing === report.orders.length
    ? 'Chưa có số liệu' : formatVnd(sumCommission(report.orders));
  return [
    'Báo cáo chuyển đổi Shopee Affiliate',
    `Thời gian chạy: ${runTime} (${timeZone})`,
    report.dateRange ? `Ngày đặt hàng: ${report.dateRange.from} đến ${report.dateRange.to}` : 'Kỳ báo cáo: bộ lọc mặc định trên Shopee',
    `Số đơn trong báo cáo: ${report.orders.length}`,
    `Đơn mới ghi nhận: ${newOrders}`,
    `Hoa hồng theo báo cáo (mọi trạng thái): ${total}`,
    ...(missing ? [`Đơn chưa có số liệu hoa hồng: ${missing}`] : []),
  ].join('\n');
}

async function callTelegram(
  config: TelegramConfig, method: 'sendMessage' | 'sendDocument', body: BodyInit, signal: AbortSignal,
): Promise<void> {
  const requestSignal = AbortSignal.any([signal, AbortSignal.timeout(45_000)]);
  let response: Response;
  try {
    response = await fetch(`https://api.telegram.org/bot${config.token}/${method}`, {
      method: 'POST', redirect: 'error', body, signal: requestSignal,
      headers: typeof body === 'string' ? { 'Content-Type': 'application/json' } : undefined,
    });
  } catch {
    signal.throwIfAborted();
    throw new TelegramError(`Không kết nối được Telegram hoặc yêu cầu ${method} đã hết thời gian.`);
  }
  const result = await response.json().catch(() => undefined) as {
    ok?: boolean; error_code?: number; parameters?: { retry_after?: number };
  } | undefined;
  signal.throwIfAborted();
  if (!response.ok || result?.ok !== true) {
    const code = Number.isInteger(result?.error_code) ? result?.error_code : response.status;
    const retryAfter = result?.parameters?.retry_after;
    throw new TelegramError(
      `Telegram ${method} thất bại (mã ${code}).`,
      typeof retryAfter === 'number' && Number.isSafeInteger(retryAfter) && retryAfter > 0 ? retryAfter : 0,
    );
  }
}

async function send(config: TelegramConfig, delivery: Delivery, signal: AbortSignal): Promise<void> {
  if (delivery.kind === 'text') {
    await callTelegram(config, 'sendMessage', JSON.stringify({
      chat_id: config.chatId, text: delivery.content,
    }), signal);
    return;
  }
  const name = delivery.content;
  const extension = extname(name);
  if (name !== basename(name) || (extension !== '.csv' && extension !== '.xlsx')) {
    throw new TelegramError('Tên tệp trong hàng đợi Telegram không hợp lệ.');
  }
  const type = extension === '.csv' ? 'text/csv' : 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet';
  const attachment = await openAsBlob(join(reportsDir, name), { type });
  if (attachment.size > 50_000_000) throw new TelegramError('Tệp báo cáo vượt giới hạn 50 MB của Telegram.');
  const payload = new FormData();
  payload.append('chat_id', config.chatId);
  payload.append('document', attachment, name);
  await callTelegram(config, 'sendDocument', payload, signal);
}

export async function deliverPending(
  db: BotDb, config: TelegramConfig, stop: AbortSignal, includeDeferred = false,
): Promise<boolean> {
  if (!db.nextDelivery(includeDeferred)) return true;
  const owner = randomUUID();
  return withLease(db, 'telegram', owner, stop, async (signal) => {
    for (let delivery = db.nextDelivery(includeDeferred); delivery; delivery = db.nextDelivery(includeDeferred)) {
      signal.throwIfAborted();
      db.assertLease('telegram', owner);
      try {
        await send(config, delivery, signal);
      } catch (error) {
        signal.throwIfAborted();
        const reason = error instanceof TelegramError ? error.message : 'Không đọc được tệp báo cáo đã lưu.';
        const backoff = Math.min(900, 30 * 2 ** Math.min(5, delivery.attempts));
        const retryAfter = error instanceof TelegramError ? error.retryAfterSeconds : 0;
        db.recordDelivery(owner, delivery.id, { message: reason, retryAt: Date.now() + Math.max(backoff, retryAfter) * 1000 });
        throw new Error(`${reason} Mục này còn trong hàng đợi gửi.`);
      }
      db.recordDelivery(owner, delivery.id);
    }
  });
}
