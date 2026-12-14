import { createInterface } from 'node:readline/promises';
import { stdin, stdout } from 'node:process';
import { chromium } from 'playwright';
import { readBrowserConfig, sessionKey, sessionPath } from './config.js';
import { saveSession } from './crypto-util.js';
import { waitForReportPage } from './worker.js';

async function capture(): Promise<void> {
  if (!stdin.isTTY) throw new Error('Chạy auth:capture trong terminal tương tác trên máy có giao diện.');
  process.umask(0o077);
  const config = readBrowserConfig();
  const key = sessionKey();
  const browser = await chromium.launch({ headless: false, chromiumSandbox: true, timeout: config.actionTimeoutMs });
  const input = createInterface({ input: stdin, output: stdout });
  const stop = new AbortController();
  const abort = () => stop.abort();
  input.once('SIGINT', abort);
  process.once('SIGINT', abort);
  process.once('SIGTERM', abort);
  browser.once('disconnected', abort);
  try {
    const context = await browser.newContext({ locale: 'vi-VN' });
    const page = await context.newPage();
    await page.goto(config.loginUrl.href, { waitUntil: 'domcontentloaded', timeout: config.actionTimeoutMs });
    await input.question(
      'Đăng nhập Shopee Affiliate trong Chromium và hoàn tất xác minh nếu được yêu cầu. Sau đó nhấn Enter tại đây.\n',
      { signal: stop.signal },
    );
    stop.signal.throwIfAborted();
    const reportPage = await context.newPage();
    await reportPage.goto(config.reportUrl.href, { waitUntil: 'domcontentloaded', timeout: config.actionTimeoutMs });
    await waitForReportPage(reportPage, config);
    const state = await context.storageState({ indexedDB: true });
    if (!state.cookies.length && !state.origins.length) throw new Error('Trình duyệt không có dữ liệu phiên để lưu.');
    stop.signal.throwIfAborted();
    await saveSession(sessionPath, state, key);
    console.log('Đã lưu phiên Shopee mã hóa tại %s', sessionPath);
  } finally {
    input.close();
    process.off('SIGINT', abort);
    process.off('SIGTERM', abort);
    await browser.close().catch(() => undefined);
  }
}

void capture().catch((error: unknown) => {
  console.error(error instanceof Error && error.name === 'AbortError' ? 'Đã hủy thao tác lưu phiên.' :
    error instanceof Error ? error.message : 'Không thể lưu phiên Shopee.');
  process.exitCode = 1;
});
