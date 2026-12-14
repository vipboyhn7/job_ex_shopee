import { mkdir, readFile, rename, rm, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { parse as parseCsv } from 'csv-parse/sync';
import { stringify } from 'csv-stringify/sync';
import Decimal from 'decimal.js';
import { isLosslessNumber } from 'lossless-json';
import { reportsDir, type ReportFormat } from './config.js';

const Money = Decimal.clone({ precision: 40 });

export type ReportSource = 'api' | 'csv' | 'xlsx';
type NumberLocale = 'auto' | 'vi-VN' | 'en-US';
type RecordData = Record<string, unknown>;

export interface AffiliateOrder {
  orderId: string;
  status: string | null;
  orderedAt: string | null;
  commission: string | null;
}

export interface Report {
  source: ReportSource;
  orders: AffiliateOrder[];
  dateRange?: { from: string; to: string };
}

export interface Attachment {
  name: string;
  path: string;
}

const defaultFields = {
  orderId: ['order_id', 'orderId', 'ID đơn hàng', 'order_sn', 'Mã đơn hàng', 'Mã đơn'],
  status: ['order_status', 'orderStatus', 'conversion_status', 'status', 'Trạng thái đơn hàng', 'Trạng thái đơn', 'Trạng thái'],
  orderedAt: ['purchase_time', 'order_time', 'orderTime', 'order_date', 'create_time', 'Thời gian đặt hàng', 'Ngày đặt hàng'],
  orderCommission: [
    'order_commission', 'orderCommission', 'total_order_commission', 'total_commission', 'totalCommission',
    'Total Order Commission (₫)', 'Tổng hoa hồng đơn hàng (₫)', 'Tổng hoa hồng của đơn hàng (₫)', 'Hoa hồng (VND)',
  ],
  lineCommission: [
    'item_commission', 'itemCommission', 'product_commission', 'item_total_commission', 'commission',
    'Total Product Commission (₫)', 'Tổng hoa hồng sản phẩm (₫)', 'Hoa hồng sản phẩm (₫)',
  ],
} satisfies Record<string, string[]>;

type FieldMap = typeof defaultFields;

export function record(value: unknown): RecordData | undefined {
  if (value && typeof value === 'object' && !Array.isArray(value) && !isLosslessNumber(value)) {
    return value as RecordData;
  }
  return undefined;
}

export function pathValue(value: unknown, path: string): unknown {
  for (const key of path.split('.')) {
    const entry = record(value);
    if (!entry || !Object.hasOwn(entry, key)) return undefined;
    value = entry[key];
  }
  return value;
}

function keyFor(value: string): string {
  return value.toLowerCase().normalize('NFD').replace(/\p{M}/gu, '').replaceAll('đ', 'd')
    .replace(/\s*\(\s*(?:₫|đ|d|vnd)\s*\)/gu, '').replace(/[^a-z0-9]/g, '');
}

function readFieldMap(overrides?: string): FieldMap {
  if (!overrides) return defaultFields;
  let input: RecordData | undefined;
  try {
    input = record(JSON.parse(overrides));
  } catch {
    throw new Error('SHOPEE_FIELD_MAP phải là JSON hợp lệ.');
  }
  if (!input) throw new Error('SHOPEE_FIELD_MAP phải là một đối tượng JSON.');
  const fields = { ...defaultFields };
  for (const [key, aliases] of Object.entries(input)) {
    if (!Object.hasOwn(fields, key) || !Array.isArray(aliases) || !aliases.length ||
        !aliases.every((alias): alias is string => typeof alias === 'string' && Boolean(keyFor(alias)))) {
      throw new Error(`Danh sách tên trường trong SHOPEE_FIELD_MAP không hợp lệ tại ${key}.`);
    }
    const field = key as keyof FieldMap;
    fields[field] = [...aliases, ...fields[field]];
  }
  return fields;
}

function lookup(row: RecordData, aliases: string[]): unknown {
  for (const alias of aliases) {
    const value = row[keyFor(alias)];
    if (value !== undefined && value !== null && value !== '') return value;
  }
  return undefined;
}

function asText(value: unknown): string | null {
  if (value instanceof Date) return value.toISOString();
  if (isLosslessNumber(value) || typeof value === 'string' || typeof value === 'number') {
    return String(value).trim() || null;
  }
  return null;
}

function orderIdFrom(value: unknown): string {
  const id = asText(value);
  if (!id || (typeof value === 'number' && !Number.isSafeInteger(value)) || /^\d+(?:\.\d+)?e\+?\d+$/i.test(id)) {
    throw new Error('Báo cáo chứa dòng thiếu mã đơn hoặc mã đơn đã mất độ chính xác.');
  }
  return id;
}

function parseMoney(value: unknown, locale: NumberLocale, divisor: number): Decimal | null {
  const text = asText(value);
  if (!text || /^(?:-|–|—|n\/a)$/i.test(text)) return null;
  let amount = text.replace(/[\s₫đ]/giu, '').replace(/vnd/giu, '').replace(/^\((.*)\)$/, '-$1');
  if (typeof value === 'string') {
    if (locale === 'vi-VN' || (locale === 'auto' && amount.lastIndexOf(',') > amount.lastIndexOf('.') &&
        (amount.includes('.') || !/^[+-]?\d{1,3}(,\d{3})+$/.test(amount)))) {
      amount = amount.replaceAll('.', '').replace(',', '.');
    } else {
      if (locale === 'auto' && /^[+-]?\d{1,3}(\.\d{3}){2,}$/.test(amount)) amount = amount.replaceAll('.', '');
      amount = amount.replaceAll(',', '');
    }
  }
  if (!/^[+-]?(?:\d+(?:\.\d+)?|\.\d+)(?:e[+-]?\d{1,2})?$/i.test(amount)) {
    throw new Error('Gặp giá trị hoa hồng sai định dạng. Kiểm tra mapping và định dạng số của báo cáo.');
  }
  return new Money(amount).div(divisor);
}

interface RowContext {
  fields: FieldMap;
  locale: NumberLocale;
  divisor: number;
}

interface OrderAmounts {
  order: AffiliateOrder;
  orderCommission: Decimal | null;
  lineCommission: Decimal | null;
  missingLine: boolean;
}

function normalizedRow(row: RecordData): RecordData {
  return Object.fromEntries(Object.entries(row).map(([key, value]) => [keyFor(key), value]));
}

function normalizeOrders(rows: RecordData[], options: RowContext): AffiliateOrder[] {
  const { fields, locale, divisor } = options;
  const orders = new Map<string, OrderAmounts>();
  let hasCommissionField = false;
  function add(input: RecordData, parent?: RecordData): void {
    const childOrders = input.orders ?? input.order_list ?? input.orderList;
    if (Array.isArray(childOrders) && childOrders.length) {
      // A conversion may span several orders. Its total cannot be attributed to one order.
      const conversion = normalizedRow(input);
      for (const alias of fields.orderCommission) delete conversion[keyFor(alias)];
      for (const alias of fields.orderId) delete conversion[keyFor(alias)];
      for (const child of childOrders) {
        const entry = record(child);
        if (!entry) throw new Error('Báo cáo API chứa đơn hàng sai định dạng.');
        add(entry, conversion);
      }
      return;
    }
    const row = { ...parent, ...normalizedRow(input) };
    const orderId = orderIdFrom(lookup(row, fields.orderId));
    const status = asText(lookup(row, fields.status));
    const orderedAt = asText(lookup(row, fields.orderedAt));
    const orderCommission = parseMoney(lookup(row, fields.orderCommission), locale, divisor);
    let current = orders.get(orderId);
    if (!current) {
      current = {
        order: { orderId, status, orderedAt, commission: null },
        orderCommission: null, lineCommission: null, missingLine: false,
      };
      orders.set(orderId, current);
    }
    current.order.status ??= status;
    current.order.orderedAt ??= orderedAt;
    if (orderCommission) {
      if (current.orderCommission && !current.orderCommission.equals(orderCommission)) {
        throw new Error('Một đơn có nhiều giá trị hoa hồng cấp đơn. Kiểm tra SHOPEE_FIELD_MAP.');
      }
      current.orderCommission = orderCommission;
    }
    if (fields.orderCommission.some((alias) => Object.hasOwn(row, keyFor(alias)))) hasCommissionField = true;
    const items = input.items ?? input.order_items ?? input.orderItems ?? input.item_list ?? input.itemList;
    const lines = Array.isArray(items) && items.length ? items : [input];
    for (const item of lines) {
      const entry = record(item);
      if (!entry) throw new Error('Báo cáo API chứa sản phẩm sai định dạng.');
      const line = normalizedRow(entry);
      if (fields.lineCommission.some((alias) => Object.hasOwn(line, keyFor(alias)))) hasCommissionField = true;
      const value = parseMoney(lookup(line, fields.lineCommission), locale, divisor);
      if (value) current.lineCommission = (current.lineCommission ?? new Money(0)).plus(value);
      else current.missingLine = true;
    }
  }
  for (const row of rows) add(row);
  if (orders.size && !hasCommissionField) {
    throw new Error('Không tìm thấy trường hoa hồng trong dữ liệu báo cáo. Kiểm tra SHOPEE_FIELD_MAP.');
  }
  return [...orders.values()].map(({ order, orderCommission, lineCommission, missingLine }) => ({
    ...order,
    commission: (orderCommission ?? (missingLine ? null : lineCommission))?.toFixed() ?? null,
  }));
}

export function normalizeApi(rows: unknown[], divisor: number, fieldMap?: string): AffiliateOrder[] {
  const records = rows.map((value) => {
    const row = record(value);
    if (!row) throw new Error('Báo cáo API chứa dòng sai định dạng.');
    return row;
  });
  return normalizeOrders(records, { fields: readFieldMap(fieldMap), locale: 'auto', divisor });
}

function tableRows(table: unknown[][], fields: FieldMap): RecordData[] | undefined {
  const ids = new Set(fields.orderId.map(keyFor));
  const commission = new Set([...fields.orderCommission, ...fields.lineCommission].map(keyFor));
  const headerIndex = table.findIndex((line) => {
    const keys = line.map((value) => keyFor(asText(value) ?? ''));
    return keys.some((key) => ids.has(key)) && keys.some((key) => commission.has(key));
  });
  if (headerIndex === -1) return undefined;
  const headers = table[headerIndex]!.map((value) => asText(value) ?? '');
  return table.slice(headerIndex + 1)
    .filter((line) => line.some((value) => asText(value) !== null))
    .map((line) => Object.fromEntries(headers.map((header, index) => [header, line[index]])));
}

export async function readExport(
  path: string, source: 'csv' | 'xlsx', locale: NumberLocale, fieldMap?: string,
): Promise<AffiliateOrder[]> {
  const fields = readFieldMap(fieldMap);
  let rows: RecordData[] | undefined;
  if (source === 'csv') {
    const bytes = await readFile(path);
    const encoding = bytes[0] === 0xff && bytes[1] === 0xfe ? 'utf-16le' :
      bytes[0] === 0xfe && bytes[1] === 0xff ? 'utf-16be' : 'utf-8';
    const text = new TextDecoder(encoding, { fatal: true }).decode(bytes);
    for (const delimiter of [',', ';', '\t']) {
      let table: unknown[][];
      try {
        table = parseCsv(text, { delimiter, bom: true, relax_column_count: true, skip_empty_lines: true });
      } catch {
        continue;
      }
      rows = tableRows(table, fields);
      if (rows) break;
    }
  } else {
    const { default: readWorkbook } = await import('read-excel-file/node');
    for (const sheet of await readWorkbook(path)) {
      rows = tableRows(sheet.data, fields);
      if (rows) break;
    }
  }
  if (!rows) throw new Error('Không nhận diện được cột mã đơn và hoa hồng trong file Shopee. Kiểm tra SHOPEE_FIELD_MAP.');
  return normalizeOrders(rows, { fields, locale, divisor: 1 });
}

export function sumCommission(orders: AffiliateOrder[]): string {
  return orders.reduce((sum, order) => sum.plus(order.commission ?? '0'), new Money(0)).toFixed();
}

const headers = ['Mã đơn hàng', 'Trạng thái', 'Thời gian đặt hàng', 'Hoa hồng (VND)'];

function spreadsheetText(value: string | null): string {
  const text = value ?? '';
  return /^[\s\uFEFF]*[=+\-@]|^[\t\r\n]/u.test(text) ? `'${text}` : text;
}

export async function writeReports(
  orders: AffiliateOrder[], format: ReportFormat, id: string, now: Date, signal: AbortSignal,
): Promise<Attachment[]> {
  const timestamp = now.toISOString().replace(/[:.]/g, '-');
  const formats = format === 'both' ? ['csv', 'xlsx'] as const : [format];
  const attachments: Attachment[] = [];
  await mkdir(reportsDir, { recursive: true, mode: 0o700 });
  try {
    for (const ext of formats) {
      signal.throwIfAborted();
      const name = `shopee-conversion-${timestamp}-${id}.${ext}`;
      const path = join(reportsDir, name);
      const temporaryPath = `${path}.tmp`;
      try {
        if (ext === 'csv') {
          const rows = orders.map((order) => [
            spreadsheetText(order.orderId), spreadsheetText(order.status), spreadsheetText(order.orderedAt),
            order.commission ?? '',
          ]);
          await writeFile(temporaryPath, stringify([headers, ...rows], { bom: true }), { mode: 0o600, flag: 'wx' });
        } else {
          const { default: writeWorkbook } = await import('write-excel-file/node');
          const rows = orders.map((order) => [
            order.orderId, order.status, order.orderedAt, order.commission === null ? null : Number(order.commission),
          ]);
          await writeWorkbook([headers.map((value) => ({ value, fontWeight: 'bold' as const })), ...rows], {
            sheet: 'Chuyển đổi',
            columns: headers.map(() => ({ width: 27 })),
            stickyRowsCount: 1,
          }).toFile(temporaryPath);
        }
        signal.throwIfAborted();
        await rename(temporaryPath, path);
        attachments.push({ name, path });
      } finally {
        await rm(temporaryPath, { force: true });
      }
    }
    return attachments;
  } catch (error) {
    await Promise.allSettled(attachments.map(({ path }) => rm(path, { force: true })));
    throw error;
  }
}
