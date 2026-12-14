import { config as loadDotenv } from 'dotenv';
import { join, resolve } from 'node:path';
import cron from 'node-cron';

loadDotenv({ quiet: true });

export const SHOPEE_ORIGIN = 'https://affiliate.shopee.vn';
export const dataDir = resolve(process.env.BOT_DATA_DIR?.trim() || './data');
export const dbPath = join(dataDir, 'affiliate-bot.db');
export const sessionPath = join(dataDir, 'session.enc');
export const reportsDir = join(dataDir, 'reports');

export type ReportFormat = 'csv' | 'xlsx' | 'both';
type ReportSource = 'auto' | 'api' | 'export';

function env(name: string): string | undefined {
  return process.env[name]?.trim() || undefined;
}

function required(name: string): string {
  const value = env(name);
  if (!value) throw new Error(`Thiếu biến môi trường ${name}.`);
  return value;
}

export function integer(value: string, label: string, min: number, max: number): number {
  const parsed = Number(value);
  if (!/^\d+$/.test(value) || !Number.isSafeInteger(parsed) || parsed < min || parsed > max) {
    throw new Error(`${label} phải là số nguyên trong khoảng ${min}–${max}.`);
  }
  return parsed;
}

function setting(name: string, fallback: number, min: number, max: number): number {
  return integer(env(name) ?? String(fallback), name, min, max);
}

function flag(name: string, fallback: boolean): boolean {
  const value = env(name) ?? String(fallback);
  if (value !== 'true' && value !== 'false') throw new Error(`${name} phải là true hoặc false.`);
  return value === 'true';
}

function choice<T extends string>(name: string, fallback: T, values: readonly T[]): T {
  const value = env(name) ?? fallback;
  const match = values.find((option) => option === value);
  if (!match) throw new Error(`${name} phải là một trong các giá trị ${values.join(', ')}.`);
  return match;
}

function shopeeUrl(name: string, fallback: string): URL {
  let url: URL;
  try {
    url = new URL(env(name) ?? fallback, SHOPEE_ORIGIN);
  } catch {
    throw new Error(`${name} phải là URL hợp lệ.`);
  }
  if (url.origin !== SHOPEE_ORIGIN || url.username || url.password) {
    throw new Error(`${name} phải trỏ tới ${SHOPEE_ORIGIN}.`);
  }
  return url;
}

export function validateCron(expression: string): string {
  const normalized = expression.trim().replace(/\s+/g, ' ');
  if (![5, 6].includes(normalized.split(' ').length) || !cron.validate(normalized)) {
    throw new Error(`Biểu thức cron không hợp lệ: ${expression}`);
  }
  return normalized;
}

export function validateTimeZone(timeZone: string): string {
  try {
    new Intl.DateTimeFormat('en', { timeZone }).format();
  } catch {
    throw new Error(`Múi giờ IANA không hợp lệ: ${timeZone}`);
  }
  return timeZone;
}

export function sessionKey(): Buffer {
  const value = required('SESSION_ENCRYPTION_KEY');
  if (!/^[a-f\d]{64}$/i.test(value)) {
    throw new Error('SESSION_ENCRYPTION_KEY phải gồm đúng 64 ký tự hex (32 byte).');
  }
  return Buffer.from(value, 'hex');
}

export function readScheduleDefaults() {
  return {
    cron: validateCron(env('DEFAULT_CRON') ?? '0 8,12,20 * * *'),
    timeZone: validateTimeZone(env('BOT_TIMEZONE') ?? 'Asia/Ho_Chi_Minh'),
    jitterSeconds: setting('DEFAULT_JITTER_SECONDS', 30, 0, 3600),
    pollMs: setting('SCHEDULE_POLL_SECONDS', 15, 1, 3600) * 1000,
    runTimeoutMs: setting('BOT_RUN_TIMEOUT_SECONDS', 600, 10, 7200) * 1000,
  };
}

export function readBrowserConfig() {
  return {
    loginUrl: shopeeUrl('SHOPEE_LOGIN_URL', '/'),
    reportUrl: shopeeUrl('SHOPEE_REPORT_URL', '/report/conversion_report'),
    readySelector: env('SHOPEE_REPORT_READY_SELECTOR'),
    actionTimeoutMs: setting('SHOPEE_ACTION_TIMEOUT_SECONDS', 25, 1, 300) * 1000,
  };
}

export function readWorkerConfig() {
  const fromSelector = env('SHOPEE_FROM_SELECTOR');
  const toSelector = env('SHOPEE_TO_SELECTOR');
  const searchSelector = env('SHOPEE_SEARCH_SELECTOR');
  const lookbackDays = setting('SHOPEE_LOOKBACK_DAYS', 0, 0, 90);
  if (lookbackDays && (!fromSelector || !toSelector || !searchSelector)) {
    throw new Error('SHOPEE_LOOKBACK_DAYS cần SHOPEE_FROM_SELECTOR, SHOPEE_TO_SELECTOR và SHOPEE_SEARCH_SELECTOR.');
  }
  const dateFormat = choice('SHOPEE_DATE_FORMAT', 'YYYY-MM-DD', ['YYYY-MM-DD', 'DD/MM/YYYY']);
  const apiPattern = env('SHOPEE_API_PATH_REGEX') ?? '(?:^|/)get_conversion_report/?$';
  let apiPath: RegExp;
  try {
    apiPath = new RegExp(apiPattern, 'i');
  } catch {
    throw new Error('SHOPEE_API_PATH_REGEX không phải biểu thức chính quy hợp lệ.');
  }

  return {
    ...readBrowserConfig(),
    encryptionKey: sessionKey(),
    headless: flag('SHOPEE_HEADLESS', true),
    chromiumSandbox: flag('SHOPEE_CHROMIUM_SANDBOX', true),
    source: choice<ReportSource>('SHOPEE_REPORT_SOURCE', 'auto', ['auto', 'api', 'export']),
    format: choice<ReportFormat>('REPORT_FORMAT', 'csv', ['csv', 'xlsx', 'both']),
    lookbackDays,
    dateFormat,
    reportTimeZone: validateTimeZone(env('BOT_TIMEZONE') ?? 'Asia/Ho_Chi_Minh'),
    fromSelector,
    toSelector,
    searchSelector,
    busySelector: env('SHOPEE_REPORT_BUSY_SELECTOR'),
    exportSelector: env('SHOPEE_EXPORT_SELECTOR'),
    exportConfirmSelector: env('SHOPEE_EXPORT_CONFIRM_SELECTOR'),
    exportDownloadSelector: env('SHOPEE_EXPORT_DOWNLOAD_SELECTOR'),
    exportTimeoutMs: setting('SHOPEE_EXPORT_TIMEOUT_SECONDS', 90, 1, 600) * 1000,
    nextSelector: env('SHOPEE_NEXT_SELECTOR'),
    apiPath,
    apiOperation: env('SHOPEE_API_OPERATION'),
    apiRowsPath: env('SHOPEE_API_ROWS_PATH'),
    apiHasMorePath: env('SHOPEE_API_HAS_MORE_PATH'),
    apiTotalPagesPath: env('SHOPEE_API_TOTAL_PAGES_PATH'),
    apiSinglePage: flag('SHOPEE_API_SINGLE_PAGE', false),
    apiAmountDivisor: setting('SHOPEE_API_AMOUNT_DIVISOR', 1, 1, 1_000_000_000),
    nativeNumberLocale: choice('SHOPEE_EXPORT_NUMBER_LOCALE', 'auto', ['auto', 'vi-VN', 'en-US']),
    fieldMap: env('SHOPEE_FIELD_MAP'),
    maxPages: setting('SHOPEE_MAX_PAGES', 100, 1, 1000),
  };
}

export function readTelegramConfig() {
  const token = required('TELEGRAM_BOT_TOKEN');
  if (!/^\d+:[a-zA-Z0-9_-]+$/.test(token)) throw new Error('TELEGRAM_BOT_TOKEN sai định dạng.');
  const chatId = required('TELEGRAM_CHAT_ID');
  if (!/^(?:-?\d+|@[a-zA-Z0-9_]+)$/.test(chatId)) throw new Error('TELEGRAM_CHAT_ID sai định dạng.');
  return { token, chatId };
}
