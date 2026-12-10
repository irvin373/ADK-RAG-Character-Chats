// Wording follows android data/ChatErrors.kt.
const MESSAGES: Record<string, string> = {
  daily_chat_limit_reached: 'Daily chat limit reached. Try again tomorrow.',
  not_authenticated: 'Please sign in to continue.',
  http_401: 'Please sign in to continue.',
  session_not_found: 'Conversation not found.',
  character_unavailable: 'This character is currently unavailable.',
  empty_message: 'Message cannot be empty.',
  message_too_long: 'Message is too long.',
  bad_attachment: 'Attachment could not be attached to this conversation.',
  image_refused: 'This image could not be accepted.',
  review_unavailable: 'Image check is temporarily unavailable. Try again.',
  image_too_large: 'Image exceeds the 6 MB or 4096 px limit.',
  unsupported_image_type: 'Only JPEG, PNG, and WebP images are supported.',
  bad_dimensions: 'Image dimensions are invalid.',
  generation_failed: 'Reply failed. Tap to retry.',
  stream_interrupted: 'Reply failed. Tap to retry.',
  upstream_unavailable: 'Chat service unreachable. Is the edge function running?',
  debug_disabled: 'Prompt debugging is off. Set DEBUG_PROMPTS=true and restart the edge functions.',
  prompt_not_logged: 'No prompt was logged for this reply.',
};

export const errorMessage = (code: string): string => MESSAGES[code] ?? code;
