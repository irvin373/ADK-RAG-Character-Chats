// Port of android domain/model. Timestamps are ISO 8601 strings.

export type SegmentType = 'dialogue' | 'narration';

export interface MessageSegment {
  type: SegmentType;
  text: string;
}

export type MessageRole = 'user' | 'assistant';

/** `key` is stable on the client; `serverId` arrives on confirmation (V2). */
export interface ChatMessage {
  key: string;
  serverId: string | null;
  isPending: boolean;
  role: MessageRole;
  segments: MessageSegment[];
  rawText: string;
  attachmentPath?: string | null;
  attachmentWidth?: number | null;
  attachmentHeight?: number | null;
  noteQuote?: string | null;
  createdAt: string;
}

/** Row of `chat_session_view`, plus `last_read_at` from `chat_sessions`. */
export interface ChatSession {
  id: string;
  user_id: string;
  character_id: string;
  scenario_id: string | null;
  version_id: string;
  state: string;
  mood: string;
  mood_label: string;
  mood_dot: string;
  updated_at: string;
  last_read_at?: string | null;
}

/** Row of `recent_conversations()`. */
export interface ConversationSummary {
  session_id: string;
  character_id: string;
  character_slug: string;
  character_name: string;
  portrait_asset: string | null;
  story_title: string | null;
  last_message: string;
  last_message_at: string;
  unread_count: number;
}

export type NoteTone = 'drama' | 'petty' | 'romantic' | 'awkward' | 'mundane' | 'funny' | 'vulnerable';

/** Row of `live_character_notes()`. */
export interface CharacterNote {
  id: string;
  character_id: string;
  character_slug: string;
  character_name: string;
  portrait_asset: string | null;
  kind: 'text' | 'music';
  body: string | null;
  song_title: string | null;
  artist: string | null;
  posted_at: string;
  tone: NoteTone | null;
}

/** Row of `my_note()`. */
export interface UserNote {
  id: string;
  body: string;
  posted_at: string;
  expires_at: string;
  answered: boolean;
}

export interface ChatCharacter {
  id: string;
  story_id: number;
  slug: string;
  display_name: string;
  portrait_asset: string | null;
  active: boolean;
}

export interface ChatScenario {
  id: string;
  version_id: string;
  character_id: string;
  slug: string;
  title: string;
  location: string | null;
  story_time_order: number | null;
  opening_segments_json: MessageSegment[];
  active: boolean;
}

/** Response of `POST /functions/v1/chat-image`. */
export interface UploadedImage {
  path: string;
  width: number;
  height: number;
}
