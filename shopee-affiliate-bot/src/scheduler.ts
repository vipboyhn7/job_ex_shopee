import { randomInt, randomUUID } from 'node:crypto';
import { setTimeout as wait } from 'node:timers/promises';
import cron, { type ScheduledTask } from 'node-cron';
import { BotDb, validateSchedule, type Run, type Schedule } from './db.js';

export async function withLease(
  db: BotDb, lock: 'report' | 'telegram', owner: string, stop: AbortSignal,
  work: (signal: AbortSignal) => Promise<void>, run?: Run,
): Promise<boolean> {
  stop.throwIfAborted();
  if (!db.acquireLease(lock, owner, run)) return false;
  const lost = new AbortController();
  const heartbeat = setInterval(() => {
    try {
      if (!db.renewLease(lock, owner)) lost.abort(new Error(`Đã mất lease ${lock}.`));
    } catch {
      lost.abort(new Error(`Không thể gia hạn lease ${lock} tại SQLite.`));
    }
  }, 10_000);
  heartbeat.unref();
  try {
    await work(AbortSignal.any([stop, lost.signal]));
    return true;
  } finally {
    clearInterval(heartbeat);
    db.releaseLease(lock, owner);
  }
}

function sameSchedule(a: Schedule | undefined, b: Schedule): boolean {
  return a?.enabled === b.enabled && a.cron === b.cron && a.timeZone === b.timeZone &&
    a.jitterSeconds === b.jitterSeconds;
}

export class Scheduler {
  private readonly tasks = new Map<string, { schedule: Schedule; task: ScheduledTask }>();
  private timer?: NodeJS.Timeout;
  private active?: Promise<boolean>;
  private jitter?: { name: string; stop: AbortController };

  constructor(
    private readonly db: BotDb,
    private readonly stop: AbortSignal,
    private readonly pollMs: number,
    private readonly execute: (run: Run, signal: AbortSignal) => Promise<void>,
  ) {}

  start(): void {
    this.refresh();
    this.timer = setInterval(() => {
      try {
        this.refresh();
      } catch (error) {
        console.error('Không đọc được lịch từ SQLite:', error instanceof Error ? error.message : error);
      }
    }, this.pollMs);
  }

  runNow(): Promise<boolean> {
    return this.trigger(null, null);
  }

  async close(): Promise<void> {
    if (this.timer) clearInterval(this.timer);
    await Promise.allSettled([...this.tasks.values()].map(async ({ task }) => task.destroy()));
    this.tasks.clear();
    await this.active?.catch(() => undefined);
  }

  private refresh(): void {
    if (this.stop.aborted) return;
    const schedules = new Map(this.db.schedules().filter((item) => item.enabled).map((item) => [item.name, item]));
    for (const [name, entry] of this.tasks) {
      const latest = schedules.get(name);
      if (!latest || !sameSchedule(entry.schedule, latest)) {
        if (this.jitter?.name === name) this.jitter.stop.abort();
        void entry.task.destroy();
        this.tasks.delete(name);
      }
    }
    for (const [name, schedule] of schedules) {
      if (this.tasks.has(name)) continue;
      try {
        validateSchedule(schedule);
        const task = cron.schedule(schedule.cron, (context) => {
          // Keep the original tick timestamp even if the callback itself begins late.
          return this.trigger(schedule, context.date.getTime()).then((ran) => {
            if (!ran && !this.stop.aborted) console.log('Bỏ qua lịch %s vì lịch đã đổi hoặc lượt chạy đang bận/đã được nhận.', name);
          }).catch((error: unknown) => {
            if (!this.stop.aborted) console.error('Lịch %s thất bại: %s', name, error instanceof Error ? error.message : error);
          });
        }, { name, timezone: schedule.timeZone });
        this.tasks.set(name, { schedule, task });
        console.log('Đã nạp lịch %s · %s · %s · jitter 0–%ss', name, schedule.cron, schedule.timeZone, schedule.jitterSeconds);
      } catch (error) {
        console.error('Lịch %s không hợp lệ: %s', name, error instanceof Error ? error.message : error);
      }
    }
  }

  private async trigger(schedule: Schedule | null, scheduledFor: number | null): Promise<boolean> {
    if (this.active || this.stop.aborted) return false;
    const attempt = this.run(schedule, scheduledFor);
    this.active = attempt;
    try {
      return await attempt;
    } finally {
      this.active = undefined;
    }
  }

  private async run(schedule: Schedule | null, scheduledFor: number | null): Promise<boolean> {
    if (schedule?.jitterSeconds) {
      const stop = new AbortController();
      this.jitter = { name: schedule.name, stop };
      try {
        await wait(randomInt(0, schedule.jitterSeconds * 1000 + 1), undefined, {
          signal: AbortSignal.any([this.stop, stop.signal]),
        });
      } catch (error) {
        if (stop.signal.aborted) return false;
        throw error;
      } finally {
        this.jitter = undefined;
      }
    }
    if (schedule && !sameSchedule(this.db.schedules().find((item) => item.name === schedule.name), schedule)) {
      return false;
    }
    const run: Run = { id: randomUUID(), scheduleName: schedule?.name ?? null, scheduledFor };
    return withLease(this.db, 'report', run.id, this.stop, (signal) => this.execute(run, signal), run);
  }
}
