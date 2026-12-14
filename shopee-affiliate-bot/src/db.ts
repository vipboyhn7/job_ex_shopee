import { mkdirSync } from 'node:fs';
import { dirname } from 'node:path';
import Database from 'better-sqlite3';
import { dbPath, validateCron, validateTimeZone } from './config.js';
import type { Attachment, Report } from './report.js';

export interface Schedule {
  name: string;
  cron: string;
  timeZone: string;
  jitterSeconds: number;
  enabled: 0 | 1;
}

export interface Run {
  id: string;
  scheduleName: string | null;
  scheduledFor: number | null;
}

export interface Delivery {
  id: number;
  kind: 'text' | 'document';
  content: string;
  attempts: number;
}

type LockName = 'report' | 'telegram';
const leaseMs = 60_000;

export function validateSchedule(schedule: Schedule): void {
  if (!/^[a-zA-Z0-9_-]{1,64}$/.test(schedule.name)) {
    throw new Error('Tên lịch phải gồm 1–64 ký tự chữ, số, gạch ngang hoặc gạch dưới.');
  }
  validateCron(schedule.cron);
  validateTimeZone(schedule.timeZone);
  if (!Number.isInteger(schedule.jitterSeconds) || schedule.jitterSeconds < 0 || schedule.jitterSeconds > 3600) {
    throw new Error('Jitter phải là số giây nguyên trong khoảng 0–3600.');
  }
}

export class BotDb {
  private readonly sql: Database.Database;

  constructor(path = dbPath) {
    mkdirSync(dirname(path), { recursive: true, mode: 0o700 });
    this.sql = new Database(path, { timeout: 5000 });
    try {
      this.sql.pragma('journal_mode = WAL');
      this.sql.pragma('foreign_keys = ON');
      this.sql.exec(`
        CREATE TABLE IF NOT EXISTS schedules (
          name TEXT PRIMARY KEY,
          cron TEXT NOT NULL,
          time_zone TEXT NOT NULL,
          jitter_seconds INTEGER NOT NULL CHECK (jitter_seconds BETWEEN 0 AND 3600),
          enabled INTEGER NOT NULL CHECK (enabled IN (0, 1))
        );
        CREATE TABLE IF NOT EXISTS leases (
          name TEXT PRIMARY KEY,
          owner TEXT NOT NULL,
          expires_at INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS runs (
          id TEXT PRIMARY KEY,
          schedule_name TEXT,
          scheduled_for INTEGER,
          started_at INTEGER NOT NULL,
          finished_at INTEGER,
          status TEXT NOT NULL CHECK (status IN ('running', 'succeeded', 'failed', 'cancelled', 'abandoned')),
          source TEXT,
          order_count INTEGER,
          new_order_count INTEGER,
          error TEXT,
          UNIQUE (schedule_name, scheduled_for)
        );
        CREATE TABLE IF NOT EXISTS affiliate_orders (
          order_id TEXT PRIMARY KEY,
          status TEXT,
          ordered_at TEXT,
          commission_vnd TEXT,
          first_seen_at INTEGER NOT NULL,
          last_seen_at INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS order_history (
          order_id TEXT NOT NULL REFERENCES affiliate_orders (order_id),
          run_id TEXT NOT NULL REFERENCES runs (id),
          observed_at INTEGER NOT NULL,
          status TEXT,
          ordered_at TEXT,
          commission_vnd TEXT,
          PRIMARY KEY (order_id, run_id)
        );
        CREATE TABLE IF NOT EXISTS deliveries (
          id INTEGER PRIMARY KEY,
          run_id TEXT NOT NULL REFERENCES runs (id),
          kind TEXT NOT NULL CHECK (kind IN ('text', 'document')),
          content TEXT NOT NULL,
          attempts INTEGER NOT NULL DEFAULT 0,
          next_attempt_at INTEGER NOT NULL DEFAULT 0,
          sent_at INTEGER,
          last_error TEXT
        );
        CREATE INDEX IF NOT EXISTS delivery_pending ON deliveries (next_attempt_at, id) WHERE sent_at IS NULL;
        CREATE INDEX IF NOT EXISTS delivery_run ON deliveries (run_id, id) WHERE sent_at IS NULL;
      `);
    } catch (error) {
      this.sql.close();
      throw error;
    }
  }

  close(): void {
    this.sql.close();
  }

  seedSchedule(schedule: Schedule): void {
    validateSchedule(schedule);
    this.sql.prepare(`
      INSERT OR IGNORE INTO schedules (name, cron, time_zone, jitter_seconds, enabled)
      VALUES (@name, @cron, @timeZone, @jitterSeconds, @enabled)
    `).run(schedule);
  }

  setSchedule(schedule: Schedule): void {
    validateSchedule(schedule);
    this.sql.prepare(`
      INSERT INTO schedules (name, cron, time_zone, jitter_seconds, enabled)
      VALUES (@name, @cron, @timeZone, @jitterSeconds, @enabled)
      ON CONFLICT (name) DO UPDATE SET cron = excluded.cron, time_zone = excluded.time_zone,
        jitter_seconds = excluded.jitter_seconds, enabled = excluded.enabled
    `).run(schedule);
  }

  enableSchedule(name: string, enabled: boolean): boolean {
    return this.sql.prepare('UPDATE schedules SET enabled = ? WHERE name = ?').run(Number(enabled), name).changes > 0;
  }

  schedules(): Schedule[] {
    return this.sql.prepare(`
      SELECT name, cron, time_zone AS timeZone, jitter_seconds AS jitterSeconds, enabled
      FROM schedules ORDER BY name
    `).all() as Schedule[];
  }

  acquireLease(name: LockName, owner: string, run?: Run): boolean {
    return this.sql.transaction(() => {
      const now = Date.now();
      if (run && run.scheduleName !== null && run.scheduledFor !== null && this.sql.prepare(
        'SELECT 1 FROM runs WHERE schedule_name = ? AND scheduled_for = ?',
      ).get(run.scheduleName, run.scheduledFor)) return false;
      const lock = this.sql.prepare(`
        INSERT INTO leases (name, owner, expires_at) VALUES (?, ?, ?)
        ON CONFLICT(name) DO UPDATE SET owner = excluded.owner, expires_at = excluded.expires_at
        WHERE leases.expires_at <= ?
      `).run(name, owner, now + leaseMs, now);
      if (!lock.changes) return false;
      if (run) {
        this.sql.prepare(`
          UPDATE runs SET status = 'abandoned', finished_at = ?, error = 'Lease hết hạn'
          WHERE status = 'running'
        `).run(now);
        this.sql.prepare(`
          INSERT INTO runs (id, schedule_name, scheduled_for, started_at, status)
          VALUES (@id, @scheduleName, @scheduledFor, @now, 'running')
        `).run({ ...run, now });
      }
      return true;
    }).immediate();
  }

  renewLease(name: LockName, owner: string): boolean {
    const now = Date.now();
    return this.sql.prepare(`
      UPDATE leases SET expires_at = ? WHERE name = ? AND owner = ? AND expires_at > ?
    `).run(now + leaseMs, name, owner, now).changes > 0;
  }

  assertLease(name: LockName, owner: string): void {
    const held = this.sql.prepare('SELECT 1 FROM leases WHERE name = ? AND owner = ? AND expires_at > ?')
      .get(name, owner, Date.now());
    if (!held) throw new Error(`Lease ${name} đã hết hạn.`);
  }

  releaseLease(name: LockName, owner: string): void {
    this.sql.prepare('DELETE FROM leases WHERE name = ? AND owner = ?').run(name, owner);
  }

  completeRun(
    run: Run, report: Report, attachments: Attachment[], summarize: (newOrders: number) => string,
  ): number {
    return this.sql.transaction(() => {
      this.assertLease('report', run.id);
      const now = Date.now();
      let newOrders = 0;
      const find = this.sql.prepare(`
        SELECT status, ordered_at AS orderedAt, commission_vnd AS commission FROM affiliate_orders WHERE order_id = ?
      `);
      const upsert = this.sql.prepare(`
        INSERT INTO affiliate_orders (order_id, status, ordered_at, commission_vnd, first_seen_at, last_seen_at)
        VALUES (@orderId, @status, @orderedAt, @commission, @now, @now)
        ON CONFLICT (order_id) DO UPDATE SET status = excluded.status, ordered_at = excluded.ordered_at,
          commission_vnd = excluded.commission_vnd, last_seen_at = excluded.last_seen_at
      `);
      const history = this.sql.prepare(`
        INSERT INTO order_history (order_id, run_id, observed_at, status, ordered_at, commission_vnd)
        VALUES (@orderId, @runId, @now, @status, @orderedAt, @commission)
      `);
      for (const order of report.orders) {
        const previous = find.get(order.orderId) as Omit<Report['orders'][number], 'orderId'> | undefined;
        const current = {
          orderId: order.orderId,
          status: order.status ?? previous?.status ?? null,
          orderedAt: order.orderedAt ?? previous?.orderedAt ?? null,
          commission: order.commission ?? previous?.commission ?? null,
        };
        if (!previous) newOrders += 1;
        upsert.run({ ...current, now });
        if (!previous || previous.status !== current.status || previous.orderedAt !== current.orderedAt ||
            previous.commission !== current.commission) {
          history.run({ ...current, now, runId: run.id });
        }
      }
      this.sql.prepare(`
        UPDATE runs SET status = 'succeeded', finished_at = ?, source = ?, order_count = ?, new_order_count = ?
        WHERE id = ? AND status = 'running'
      `).run(now, report.source, report.orders.length, newOrders, run.id);
      const enqueue = this.sql.prepare('INSERT INTO deliveries (run_id, kind, content) VALUES (?, ?, ?)');
      enqueue.run(run.id, 'text', summarize(newOrders));
      for (const attachment of attachments) enqueue.run(run.id, 'document', attachment.name);
      return newOrders;
    }).immediate();
  }

  finishRun(runId: string, status: 'failed' | 'cancelled', error: string, alert?: string): void {
    this.sql.transaction(() => {
      const update = this.sql.prepare(`
        UPDATE runs SET status = ?, finished_at = ?, error = ? WHERE id = ? AND status = 'running'
      `).run(status, Date.now(), error, runId);
      if (update.changes && alert) {
        this.sql.prepare('INSERT INTO deliveries (run_id, kind, content) VALUES (?, ?, ?)').run(runId, 'text', alert);
      }
    }).immediate();
  }

  nextDelivery(includeDeferred = false): Delivery | undefined {
    return this.sql.prepare(`
      SELECT id, kind, content, attempts FROM deliveries AS candidate
      WHERE sent_at IS NULL AND next_attempt_at <= ?
        AND NOT EXISTS (
          SELECT 1 FROM deliveries AS prior WHERE prior.run_id = candidate.run_id
            AND prior.id < candidate.id AND prior.sent_at IS NULL
        )
      ORDER BY id LIMIT 1
    `).get(includeDeferred ? Number.MAX_SAFE_INTEGER : Date.now()) as Delivery | undefined;
  }

  recordDelivery(owner: string, id: number, failure?: { message: string; retryAt: number }): void {
    this.sql.transaction(() => {
      this.assertLease('telegram', owner);
      if (failure) {
        this.sql.prepare(`
          UPDATE deliveries SET attempts = attempts + 1, next_attempt_at = ?, last_error = ? WHERE id = ?
        `).run(failure.retryAt, failure.message, id);
      } else {
        this.sql.prepare(`
          UPDATE deliveries SET sent_at = ?, last_error = NULL, attempts = attempts + 1 WHERE id = ?
        `).run(Date.now(), id);
      }
    }).immediate();
  }
}
