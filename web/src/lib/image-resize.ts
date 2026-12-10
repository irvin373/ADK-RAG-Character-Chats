// Same limits as android ChatImageRepository.kt and the chat-image function (R14).
export const MAX_LONG_EDGE_PX = 1280;
export const JPEG_QUALITY = 0.82;
export const MAX_UPLOAD_BYTES = 6 * 1024 * 1024;
export const MAX_SERVER_DIMENSION = 4096;

export function targetSize(width: number, height: number) {
  const scale = Math.min(1, MAX_LONG_EDGE_PX / Math.max(width, height));
  return {
    width: Math.max(1, Math.round(width * scale)),
    height: Math.max(1, Math.round(height * scale)),
  };
}

export function checkUpload(bytes: number, width: number, height: number) {
  const ok = (n: number) => n >= 1 && n <= MAX_SERVER_DIMENSION;
  if (!ok(width) || !ok(height)) return 'bad_dimensions';
  return bytes > MAX_UPLOAD_BYTES ? 'image_too_large' : null;
}

/** Browser only: re-encodes to JPEG and returns raw base64 (no data: prefix). */
export async function resizeToJpegBase64(file: Blob) {
  const bitmap = await createImageBitmap(file, { imageOrientation: 'from-image' });
  const { width, height } = targetSize(bitmap.width, bitmap.height);
  const canvas = new OffscreenCanvas(width, height);
  canvas.getContext('2d')!.drawImage(bitmap, 0, 0, width, height);
  bitmap.close();

  const blob = await canvas.convertToBlob({ type: 'image/jpeg', quality: JPEG_QUALITY });
  const problem = checkUpload(blob.size, width, height);
  if (problem) throw new Error(problem);

  const bytes = new Uint8Array(await blob.arrayBuffer());
  let binary = '';
  for (let i = 0; i < bytes.length; i += 0x8000) binary += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return { base64: btoa(binary), width, height };
}
