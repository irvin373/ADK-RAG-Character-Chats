import { describe, expect, it } from 'vitest';
import { checkUpload, targetSize } from '@/lib/image-resize';

describe('image limits', () => {
  it('scales the long edge to 1280 and never upscales', () => {
    expect(targetSize(4000, 3000)).toEqual({ width: 1280, height: 960 });
    expect(targetSize(3000, 4000)).toEqual({ width: 960, height: 1280 });
    expect(targetSize(640, 480)).toEqual({ width: 640, height: 480 });
    expect(targetSize(5000, 1)).toEqual({ width: 1280, height: 1 });
  });

  it('rejects oversized bytes or bad dimensions', () => {
    expect(checkUpload(1000, 100, 100)).toBeNull();
    expect(checkUpload(6 * 1024 * 1024 + 1, 100, 100)).toBe('image_too_large');
    expect(checkUpload(1000, 0, 100)).toBe('bad_dimensions');
    expect(checkUpload(1000, 5000, 100)).toBe('bad_dimensions');
  });
});
