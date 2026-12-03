# Terms of Use — RAG Client (`rag-client`)

**Effective date:** 2026-12-03  
**Application:** RAG Client (`com.meetup.ragclient`)  
**Type:** Non-commercial community / meetup demonstration application

## 1. Meetup & Demonstration Purpose

RAG Client (`com.meetup.ragclient`) is a non-commercial educational and community meetup demonstration app showcasing retrieval-augmented AI character conversations on Android and Supabase. The service is provided on an **"as is"** and **"as available"** basis without commercial SLA, uptime guarantee, or warranty.

## 2. Eligibility & Google Sign-In

Access to chat and notes requires signing in with a Google account via Android Credential Manager and Supabase Auth. You are responsible for maintaining the security of your device and Google account used with the app.

## 3. Fictional AI Characters & Generated Content

- All characters (including fictional story personas) are AI-generated agents grounded in fictional story canon.
- Character messages, mood states, and character notes are generated automatically by large language models and do **not** represent real individuals, factual advice, medical/legal/financial guidance, or human opinions.
- Responses may occasionally be inaccurate, out of character, or unexpected.

## 4. Acceptable Use & Content Safety

You agree not to use RAG Client to:

- Upload, prompt, or generate illegal, abusive, sexually explicit, hateful, or harmful content.
- Attempt to bypass rate limits, daily turn caps, row-level security (RLS), or server-side image safety checks (`chat-image`).
- Abuse or overload the shared meetup backend quota.

Optional image attachments are screened server-side before storage and may be refused automatically (`image_refused` / `review_unavailable`).

## 5. In-App Reporting & Moderation

If an AI-generated reply is inappropriate, unsafe, or broken, you can long-press the assistant message in chat to open **Report this reply** and submit a report to `message_reports`. Because this is a non-commercial meetup demo, reports are logged for operator review and troubleshooting rather than guaranteed real-time human moderation.

## 6. Daily Limits & Account Termination

- The backend enforces a configurable daily turn cap (`chat_config.max_turns_per_day`, UTC day boundary).
- Meetup operators may reset demo databases, suspend abusive accounts, or shut down demo environments at any time.
- You may stop using the app and permanently delete your account and stored data at any time via **Account → Delete Account** (invoking `delete-account`, which removes your stored `chat-images` objects and cascades deletion to all user-owned database rows).

## 7. Privacy

Your use of RAG Client is also governed by the [Privacy Policy](./privacy-policy.md).
