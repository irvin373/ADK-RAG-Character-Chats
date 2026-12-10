// Same rule as android EmojiMessage.kt: 1 to 3 emoji and nothing else.
// The platform knows the emoji set, so no code point tables are needed.
// Built with RegExp() because the `v` flag literal needs a newer TS target.
const EMOJI = new RegExp('^\\p{RGI_Emoji}$', 'v');

export function isEmojiOnlyMessage(text: string): boolean {
  let count = 0;
  for (const { segment } of new Intl.Segmenter().segment(text)) {
    if (!segment.trim()) continue;
    if (!EMOJI.test(segment) || ++count > 3) return false;
  }
  return count > 0;
}
