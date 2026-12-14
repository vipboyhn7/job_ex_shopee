import { createCipheriv, createDecipheriv, randomBytes, randomUUID } from 'node:crypto';
import { mkdir, readFile, rename, unlink, writeFile } from 'node:fs/promises';
import { dirname } from 'node:path';
import type { BrowserContext } from 'playwright';

export type StorageState = Awaited<ReturnType<BrowserContext['storageState']>>;

const marker = Buffer.from('SHOPEE-SESSION-v1\n', 'ascii');
const ivLength = 12;
const tagLength = 16;

export function encrypt(data: string, key: Buffer): Buffer {
  const iv = randomBytes(ivLength);
  const cipher = createCipheriv('aes-256-gcm', key, iv, { authTagLength: tagLength });
  cipher.setAAD(marker);
  const ciphertext = Buffer.concat([cipher.update(data, 'utf8'), cipher.final()]);
  return Buffer.concat([marker, iv, cipher.getAuthTag(), ciphertext]);
}

export function decrypt(data: Buffer, key: Buffer): string {
  const tagStart = marker.length + ivLength;
  const bodyStart = tagStart + tagLength;
  if (data.length <= bodyStart || !data.subarray(0, marker.length).equals(marker)) {
    throw new Error('Tệp phiên đăng nhập sai định dạng.');
  }
  try {
    const decipher = createDecipheriv('aes-256-gcm', key, data.subarray(marker.length, tagStart), {
      authTagLength: tagLength,
    });
    decipher.setAAD(marker);
    decipher.setAuthTag(data.subarray(tagStart, bodyStart));
    return Buffer.concat([decipher.update(data.subarray(bodyStart)), decipher.final()]).toString('utf8');
  } catch {
    throw new Error('Không xác thực được tệp phiên. Kiểm tra khóa hoặc chạy lại npm run auth:capture.');
  }
}

export async function saveSession(path: string, state: StorageState, key: Buffer): Promise<void> {
  await mkdir(dirname(path), { recursive: true, mode: 0o700 });
  const temporaryPath = `${path}.${randomUUID()}.tmp`;
  try {
    await writeFile(temporaryPath, encrypt(JSON.stringify(state), key), { mode: 0o600, flag: 'wx' });
    await rename(temporaryPath, path);
  } finally {
    await unlink(temporaryPath).catch(() => undefined);
  }
}

export async function loadSession(path: string, key: Buffer): Promise<StorageState> {
  const data = await readFile(path).catch((error: NodeJS.ErrnoException) => {
    if (error.code === 'ENOENT') throw new Error('Chưa có phiên đăng nhập. Chạy npm run auth:capture trên máy local.');
    throw error;
  });
  const state = JSON.parse(decrypt(data, key)) as Partial<StorageState> | null;
  if (!state || !Array.isArray(state.cookies) || !Array.isArray(state.origins)) {
    throw new Error('Dữ liệu phiên Playwright không hợp lệ.');
  }
  return { cookies: state.cookies, origins: state.origins };
}
