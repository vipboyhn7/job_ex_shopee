import { createHash } from 'node:crypto';
import { stat } from 'node:fs/promises';
import { extname } from 'node:path';
import { parse, isLosslessNumber } from 'lossless-json';
import { chromium, type Locator, type Page, type Response } from 'playwright';
import { sessionPath, SHOPEE_ORIGIN, type readBrowserConfig, type readWorkerConfig } from './config.js';
import { loadSession } from './crypto-util.js';
import { normalizeApi, pathValue, readExport, record, type Report } from './report.js';

type BrowserConfig = ReturnType<typeof readBrowserConfig>;
type WorkerConfig = ReturnType<typeof readWorkerConfig>;

export class SessionExpiredError extends Error {
  constructor() {
    super('Phiên Shopee chưa đăng nhập hoặc cần xác minh lại. Chạy npm run auth:capture trên máy local.');
    this.name = 'SessionExpiredError';
  }
}

function exportButton(page: Page, selector?: string): Locator {
  if (selector) return page.locator(selector);
  const label = /^(?:xuất(?: dữ liệu| báo cáo)?|export(?: data| report)?|download(?: report)?)$/i;
  return page.getByRole('button', { name: label }).or(page.getByRole('link', { name: label })).first();
}

async function checkLocation(page: Page, config: BrowserConfig): Promise<void> {
  const current = new URL(page.url());
  if (current.origin !== SHOPEE_ORIGIN || /\/(?:login|signin|sign-in|verify|captcha)(?:\/|$)/i.test(current.pathname) ||
      await page.locator('input[type="password"]:visible').count()) {
    throw new SessionExpiredError();
  }
  const path = current.pathname.replace(/\/$/, '');
  if (path !== config.reportUrl.pathname.replace(/\/$/, '')) {
    throw new Error('Shopee đã chuyển sang trang khác. Kiểm tra quyền Affiliate và SHOPEE_REPORT_URL.');
  }
}

export async function waitForReportPage(page: Page, config: BrowserConfig): Promise<void> {
  await checkLocation(page, config);
  const marker = config.readySelector ? page.locator(config.readySelector) :
    exportButton(page).or(page.getByRole('heading', { name: /báo cáo chuyển đổi|conversion report/i }))
      .or(page.getByRole('button', { name: /^(?:tìm kiếm|search)$/i })).first();
  try {
    await marker.waitFor({ state: 'visible', timeout: config.actionTimeoutMs });
  } catch {
    await checkLocation(page, config);
    throw new Error('Không thấy giao diện Báo cáo chuyển đổi. Kiểm tra SHOPEE_REPORT_READY_SELECTOR và xác minh trong trình duyệt.');
  }
  await checkLocation(page, config);
}

function filterDates(config: WorkerConfig, now: Date): Report['dateRange'] {
  if (!config.lookbackDays) return undefined;
  const parts = new Intl.DateTimeFormat('en-GB', {
    timeZone: config.reportTimeZone, year: 'numeric', month: '2-digit', day: '2-digit',
  }).formatToParts(now);
  const part = (type: Intl.DateTimeFormatPartTypes) => Number(parts.find((item) => item.type === type)?.value);
  const day = part('day');
  const today = Date.UTC(part('year'), part('month') - 1, day);
  const first = Date.UTC(part('year'), part('month') - 1, day - config.lookbackDays + 1);
  return { from: new Date(first).toISOString().slice(0, 10), to: new Date(today).toISOString().slice(0, 10) };
}

async function setDates(page: Page, config: WorkerConfig, range: Report['dateRange']): Promise<void> {
  if (!range || !config.fromSelector || !config.toSelector) return;
  const fill = async (selector: string, date: string) => {
    const input = page.locator(selector);
    const type = await input.getAttribute('type');
    const value = type === 'date' || config.dateFormat === 'YYYY-MM-DD' ? date : date.split('-').reverse().join('/');
    await input.fill(value);
    await input.blur();
  };
  await fill(config.fromSelector, range.from);
  await fill(config.toSelector, range.to);
}

function matchesReport(response: Response, config: WorkerConfig): boolean {
  const url = new URL(response.url());
  if (url.origin !== SHOPEE_ORIGIN || !config.apiPath.test(url.pathname)) return false;
  if (!['xhr', 'fetch'].includes(response.request().resourceType())) return false;
  if (!config.apiOperation) return true;
  if (url.searchParams.get('operationName') === config.apiOperation) return true;
  try {
    return record(response.request().postDataJSON())?.operationName === config.apiOperation;
  } catch {
    return false;
  }
}

async function reportResponse(page: Page, config: WorkerConfig, action: () => Promise<unknown>): Promise<Response> {
  const pending = page.waitForResponse((response) => matchesReport(response, config), { timeout: config.actionTimeoutMs });
  try {
    const [response] = await Promise.all([pending, action()]);
    await checkLocation(page, config);
    if (response.status() === 401 || response.status() === 403) throw new SessionExpiredError();
    if (!response.ok()) throw new Error(`API báo cáo Shopee trả về HTTP ${response.status()}.`);
    return response;
  } catch (error) {
    if (!page.isClosed()) await checkLocation(page, config);
    if (error instanceof Error && error.name === 'TimeoutError') {
      throw new Error('Không nhận được phản hồi API báo cáo. Kiểm tra bộ lọc, SHOPEE_API_PATH_REGEX và SHOPEE_API_OPERATION.');
    }
    throw error;
  }
}

async function goToReport(page: Page, config: BrowserConfig): Promise<void> {
  const response = await page.goto(config.reportUrl.href, { waitUntil: 'domcontentloaded' });
  await checkLocation(page, config);
  if (response && (response.status() === 401 || response.status() === 403)) throw new SessionExpiredError();
  if (response && !response.ok()) throw new Error(`Trang Báo cáo chuyển đổi trả về HTTP ${response.status()}.`);
}

const rowPaths = [
  'data.conversionReport.nodes', 'data.conversion_report.list', 'data.conversionReport.list',
  'data.list', 'data.items', 'data.records', 'data.rows', 'data.orders', 'data.conversion_list', 'data',
  'list', 'items', 'records', 'rows', 'orders',
];
const paginationPaths = [
  'data.conversionReport.pageInfo', 'data.conversion_report.pagination', 'data.pagination', 'data.pageInfo',
  'data.page_info', 'pagination', 'pageInfo', 'page_info', 'data', '',
];

function numberValue(input: unknown): number | undefined {
  const value = isLosslessNumber(input) ? input.value : input;
  if (typeof value !== 'number' && (typeof value !== 'string' || !/^\d+$/.test(value))) return undefined;
  const parsed = Number(value);
  return Number.isSafeInteger(parsed) && parsed >= 0 ? parsed : undefined;
}

function booleanValue(value: unknown): boolean | undefined {
  if (value === true || value === 'true' || numberValue(value) === 1) return true;
  if (value === false || value === 'false' || numberValue(value) === 0) return false;
  return undefined;
}

function paginationValue<T>(
  json: unknown, keys: string[], convert: (value: unknown) => T | undefined,
): T | undefined {
  for (const path of paginationPaths) {
    const container = path ? pathValue(json, path) : json;
    const object = record(container);
    if (!object) continue;
    for (const key of keys) {
      const value = convert(object[key]);
      if (value !== undefined) return value;
    }
  }
  return undefined;
}

async function readJson(response: Response): Promise<unknown> {
  let json: unknown;
  try {
    json = parse(await response.text());
  } catch {
    throw new Error('API báo cáo không trả về JSON hợp lệ.');
  }
  const errors = pathValue(json, 'errors');
  const errorCode = pathValue(json, 'error_code') ?? pathValue(json, 'error');
  const zero = numberValue(errorCode) === 0 || errorCode === false || errorCode === '';
  if ((errorCode !== undefined && errorCode !== null && !zero) || (Array.isArray(errors) && errors.length > 0) ||
      pathValue(json, 'success') === false) {
    throw new Error('Shopee báo lỗi khi truy vấn dữ liệu chuyển đổi.');
  }
  return json;
}

async function morePages(
  json: unknown, pageNumber: number, receivedRows: number, next: Locator, config: WorkerConfig,
): Promise<boolean> {
  const hasMore = config.apiHasMorePath ? booleanValue(pathValue(json, config.apiHasMorePath)) :
    paginationValue(json, ['has_more', 'hasMore', 'hasNextPage', 'has_next_page'], booleanValue);
  const totalPages = config.apiTotalPagesPath ? numberValue(pathValue(json, config.apiTotalPagesPath)) :
    paginationValue(json, ['total_pages', 'totalPages', 'page_count', 'pageCount'], numberValue);
  const totalRows = paginationValue(json, ['total_count', 'totalCount', 'total'], numberValue);
  if (config.apiHasMorePath && hasMore === undefined) throw new Error('SHOPEE_API_HAS_MORE_PATH không trỏ tới cờ phân trang hợp lệ.');
  if (config.apiTotalPagesPath && totalPages === undefined) throw new Error('SHOPEE_API_TOTAL_PAGES_PATH không trỏ tới số trang hợp lệ.');
  if (hasMore !== undefined) return hasMore;
  if (totalPages !== undefined) return pageNumber < totalPages;
  if (totalRows !== undefined) return receivedRows < totalRows;
  if (await next.isVisible()) return !(await next.isDisabled());
  if (config.apiSinglePage) return false;
  throw new Error('Không xác định được phân trang API. Kiểm tra cấu hình phân trang hoặc dùng file xuất từ Shopee.');
}

async function viaApi(page: Page, config: WorkerConfig, range: Report['dateRange'], signal: AbortSignal): Promise<Report> {
  let response: Response;
  if (config.searchSelector) {
    await goToReport(page, config);
    await setDates(page, config, range);
    response = await reportResponse(page, config, () => page.locator(config.searchSelector!).click());
  } else {
    response = await reportResponse(page, config, () => goToReport(page, config));
  }
  const next = config.nextSelector ? page.locator(config.nextSelector) :
    page.getByRole('button', { name: /^(?:next(?: page)?|trang (?:kế tiếp|tiếp theo))$/i })
      .or(page.locator('[aria-label="Next Page"], [title="Next Page"]')).first();
  const rows: unknown[] = [];
  const seen = new Set<string>();
  for (let pageNumber = 1; pageNumber <= config.maxPages; pageNumber += 1) {
    signal.throwIfAborted();
    const json = await readJson(response);
    const batch = config.apiRowsPath ? pathValue(json, config.apiRowsPath) :
      Array.isArray(json) ? json : rowPaths.map((path) => pathValue(json, path)).find(Array.isArray);
    if (!Array.isArray(batch)) throw new Error('Không nhận diện được danh sách đơn trong API. Kiểm tra SHOPEE_API_ROWS_PATH.');
    const signature = createHash('sha256').update(JSON.stringify(batch)).digest('hex');
    if (seen.has(signature)) throw new Error('API Shopee trả về trang trùng lặp, dừng để tránh tính trùng hoa hồng.');
    seen.add(signature);
    for (const row of batch) rows.push(row);
    if (!(await morePages(json, pageNumber, rows.length, next, config))) {
      return { source: 'api', orders: normalizeApi(rows, config.apiAmountDivisor, config.fieldMap), dateRange: range };
    }
    if (pageNumber === config.maxPages) break;
    if (!batch.length) throw new Error('API báo trang tiếp theo sau một trang rỗng.');
    if (await next.isDisabled()) throw new Error('API còn trang nhưng nút Trang tiếp theo đang bị vô hiệu hóa.');
    response = await reportResponse(page, config, () => next.click());
  }
  throw new Error('Đã chạm giới hạn SHOPEE_MAX_PAGES khi báo cáo vẫn còn trang.');
}

async function viaExport(page: Page, config: WorkerConfig, range: Report['dateRange']): Promise<Report> {
  await goToReport(page, config);
  await setDates(page, config, range);
  if (config.searchSelector) {
    const search = page.locator(config.searchSelector);
    if (config.busySelector) {
      await search.click();
    } else {
      await readJson(await reportResponse(page, config, () => search.click()));
    }
  }
  if (config.busySelector) await page.locator(config.busySelector).waitFor({ state: 'hidden' });
  const pending = page.waitForEvent('download', { timeout: config.exportTimeoutMs });
  const clickExport = async () => {
    await exportButton(page, config.exportSelector).click();
    if (config.exportConfirmSelector) await page.locator(config.exportConfirmSelector).click();
    if (config.exportDownloadSelector) {
      await page.locator(config.exportDownloadSelector).click({ timeout: config.exportTimeoutMs });
    }
  };
  const [download] = await Promise.all([pending, clickExport()]);
  const source = extname(download.suggestedFilename()).toLowerCase().slice(1);
  if (source !== 'csv' && source !== 'xlsx') throw new Error('Tệp Shopee tải xuống phải có đuôi .csv hoặc .xlsx.');
  const path = await download.path();
  if ((await stat(path)).size > 50_000_000) throw new Error('File Shopee vượt 50 MB. Hãy thu hẹp khoảng thời gian.');
  return { source, orders: await readExport(path, source, config.nativeNumberLocale, config.fieldMap), dateRange: range };
}

export async function fetchReport(config: WorkerConfig, now: Date, signal: AbortSignal): Promise<Report> {
  signal.throwIfAborted();
  const state = await loadSession(sessionPath, config.encryptionKey);
  signal.throwIfAborted();
  const browser = await chromium.launch({
    headless: config.headless, chromiumSandbox: config.chromiumSandbox, timeout: config.actionTimeoutMs,
  });
  const onAbort = () => { void browser.close().catch(() => undefined); };
  signal.addEventListener('abort', onAbort, { once: true });
  try {
    signal.throwIfAborted();
    const context = await browser.newContext({
      storageState: state, acceptDownloads: true, locale: 'vi-VN', timezoneId: config.reportTimeZone,
    });
    const page = await context.newPage();
    page.setDefaultTimeout(config.actionTimeoutMs);
    page.setDefaultNavigationTimeout(config.actionTimeoutMs);
    const range = filterDates(config, now);
    if (config.source === 'api') return await viaApi(page, config, range, signal);
    try {
      return await viaExport(page, config, range);
    } catch (error) {
      signal.throwIfAborted();
      if (config.source === 'export' || error instanceof SessionExpiredError) throw error;
      const reason = error instanceof Error ? error.message.split('\n')[0] : 'Lỗi không xác định';
      console.warn('Không lấy được file xuất Shopee (%s). Đang thử đọc phản hồi API báo cáo.', reason);
      // A fresh page discards any modal and pending download listener from the export flow.
      await page.close();
      const apiPage = await context.newPage();
      apiPage.setDefaultTimeout(config.actionTimeoutMs);
      apiPage.setDefaultNavigationTimeout(config.actionTimeoutMs);
      return await viaApi(apiPage, config, range, signal);
    }
  } finally {
    signal.removeEventListener('abort', onAbort);
    await browser.close().catch(() => undefined);
  }
}
