import { rm } from 'node:fs/promises';
import {
  integer, readScheduleDefaults, readTelegramConfig, readWorkerConfig, validateCron, validateTimeZone,
} from './config.js';
import { BotDb, type Run } from './db.js';
import { deliverPending, reportSummary } from './notifier.js';
import { writeReports, type Attachment } from './report.js';
import { Scheduler } from './scheduler.js';
import { fetchReport, SessionExpiredError } from './worker.js';

const usage = [
  'npm start',
  'npm run report:run',
  'npm run report:deliver',
  'npm run schedule -- list',
  "npm run schedule -- set <tên> '<cron>' [múi-giờ] [jitter-giây]",
  'npm run schedule -- pause <tên>',
  'npm run schedule -- resume <tên>',
].join('\n');

function errorMessage(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}

function scheduleCommand(db: BotDb, args: string[], defaults: ReturnType<typeof readScheduleDefaults>): void {
  const [command, name, expression, timeZone, jitter, ...rest] = args;
  if (command === 'list' && args.length === 1) {
    console.table(db.schedules());
    return;
  }
  if (command === 'set' && name && expression && !rest.length) {
    const previous = db.schedules().find((schedule) => schedule.name === name);
    db.setSchedule({
      name, cron: validateCron(expression),
      timeZone: validateTimeZone(timeZone ?? previous?.timeZone ?? defaults.timeZone),
      jitterSeconds: jitter === undefined ? previous?.jitterSeconds ?? defaults.jitterSeconds :
        integer(jitter, 'Jitter', 0, 3600),
      enabled: 1,
    });
    console.log('Đã lưu và bật lịch %s.', name);
    return;
  }
  if ((command === 'pause' || command === 'resume') && name && args.length === 2) {
    if (!db.enableSchedule(name, command === 'resume')) throw new Error(`Không tìm thấy lịch ${name}.`);
    console.log(command === 'pause' ? 'Đã tạm dừng lịch %s.' : 'Đã bật lại lịch %s.', name);
    return;
  }
  throw new Error(usage);
}

async function collect(
  db: BotDb, run: Run, worker: ReturnType<typeof readWorkerConfig>, timeout: number, lease: AbortSignal,
  stop: AbortSignal,
): Promise<void> {
  const now = new Date();
  const signal = AbortSignal.any([lease, AbortSignal.timeout(timeout)]);
  let attachments: Attachment[] = [];
  let committed = false;
  try {
    const report = await fetchReport(worker, now, signal);
    signal.throwIfAborted();
    attachments = await writeReports(report.orders, worker.format, run.id, now, signal);
    signal.throwIfAborted();
    const newOrders = db.completeRun(run, report, attachments, (count) =>
      reportSummary(report, now, worker.reportTimeZone, count));
    committed = true;
    console.log('Đã lưu %s đơn từ %s, gồm %s đơn mới. Lượt %s.', report.orders.length, report.source, newOrders, run.id);
  } catch (error) {
    const cancelled = stop.aborted;
    const reason = signal.aborted && !cancelled ? errorMessage(signal.reason) : errorMessage(error);
    const alert = error instanceof SessionExpiredError ? error.message :
      'Không tạo được báo cáo Shopee Affiliate. Chi tiết nằm trong log của bot.';
    if (!committed) {
      db.finishRun(run.id, cancelled ? 'cancelled' : 'failed', reason.slice(0, 2000), cancelled ? undefined : alert);
    }
    throw new Error(reason);
  } finally {
    if (!committed) await Promise.allSettled(attachments.map(({ path }) => rm(path, { force: true })));
  }
}

async function main(): Promise<void> {
  const [command = 'start', ...args] = process.argv.slice(2);
  if (command === 'help' || command === '--help') {
    console.log(usage);
    return;
  }
  if (command !== 'schedule' && (!['start', 'run', 'deliver'].includes(command) || args.length)) {
    throw new Error(usage);
  }
  process.umask(0o077);
  const defaults = readScheduleDefaults();
  const db = new BotDb();
  const stop = new AbortController();
  let scheduler: Scheduler | undefined;
  let delivery: Promise<void> | undefined;
  let deliveryTimer: NodeJS.Timeout | undefined;
  const shutdown = (signal: string) => {
    if (stop.signal.aborted) return;
    console.log('Đang dừng bot (%s).', signal);
    stop.abort(new Error(`Đã nhận ${signal}.`));
  };
  process.once('SIGINT', shutdown);
  process.once('SIGTERM', shutdown);
  try {
    db.seedSchedule({ name: 'default', ...defaults, enabled: 1 });
    if (command === 'schedule') {
      scheduleCommand(db, args, defaults);
      return;
    }
    const telegram = readTelegramConfig();
    if (command === 'deliver') {
      if (!(await deliverPending(db, telegram, stop.signal, true))) throw new Error('Tiến trình khác đang gửi Telegram.');
      console.log('Đã xử lý hàng đợi Telegram.');
      return;
    }

    const worker = readWorkerConfig();
    const pump = () => {
      if (delivery || stop.signal.aborted) return;
      delivery = deliverPending(db, telegram, stop.signal).then(() => undefined).catch((error: unknown) => {
        if (!stop.signal.aborted) console.error(errorMessage(error));
      }).finally(() => { delivery = undefined; });
    };
    scheduler = new Scheduler(db, stop.signal, defaults.pollMs, async (run, signal) => {
      try {
        await collect(db, run, worker, defaults.runTimeoutMs, signal, stop.signal);
      } finally {
        if (command === 'start') pump();
      }
    });
    if (command === 'run') {
      let ran: boolean;
      try {
        ran = await scheduler.runNow();
      } catch (error) {
        if (!stop.signal.aborted) {
          await deliverPending(db, telegram, stop.signal).catch((problem: unknown) => console.error(errorMessage(problem)));
        }
        throw error;
      }
      if (!ran) throw new Error('Đã có lượt lấy báo cáo đang chạy.');
      if (!(await deliverPending(db, telegram, stop.signal))) console.log('Tiến trình khác đang gửi hàng đợi Telegram.');
      return;
    }

    scheduler.start();
    pump();
    deliveryTimer = setInterval(pump, defaults.pollMs);
    await new Promise<void>((resolve) => {
      if (stop.signal.aborted) resolve();
      else stop.signal.addEventListener('abort', () => resolve(), { once: true });
    });
  } finally {
    if (deliveryTimer) clearInterval(deliveryTimer);
    await scheduler?.close();
    await delivery;
    process.off('SIGINT', shutdown);
    process.off('SIGTERM', shutdown);
    db.close();
  }
}

void main().catch((error: unknown) => {
  console.error(errorMessage(error));
  process.exitCode = 1;
});
