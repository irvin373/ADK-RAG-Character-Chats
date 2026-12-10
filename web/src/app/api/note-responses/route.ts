import { forwardToFunction } from '@/lib/proxy';

export const runtime = 'nodejs';
export const dynamic = 'force-dynamic';

export const POST = (request: Request) => forwardToFunction('note-responses', request);
