import express from 'express';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createServer as createViteServer } from 'vite';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const UA = 'AAMusicHud/3.0 (https://github.com/hienp8/AAMusicHUD)';
const blockedUntil = new Map<string, number>();

function isHan(ch: string): boolean {
  const code = ch.charCodeAt(0);
  return (code >= 0x4e00 && code <= 0x9fff) || (code >= 0x3400 && code <= 0x4dbf);
}

function norm(s: string): string {
  return s
    .toLowerCase()
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/đ/g, 'd')
    .replace(/[^a-z0-9]/g, '');
}

function similar(a: string, b: string): boolean {
  const x = norm(a);
  const y = norm(b);
  return x.length > 0 && y.length > 0 && (x.includes(y) || y.includes(x));
}

function decodeHtmlEntities(html: string): string {
  return html
    .replace(/<br\s*\/?>/gi, '\n')
    .replace(/<\/?(p|div|li|tr|h[1-6])[^>]*>/gi, '\n')
    .replace(/<[^>]+>/g, '')
    .replace(/&nbsp;/g, ' ')
    .replace(/&amp;/g, '&')
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/&#(\d+);/g, (_, d) => String.fromCharCode(Number(d)));
}

function extractLrc(html: string): string | null {
  const tsRe = /^\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?\]/;
  const plain = decodeHtmlEntities(html);
  const lines = plain
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter((l) => tsRe.test(l));
  return lines.length >= 6 ? lines.join('\n') : null;
}

function absUrl(base: string, href: string): string {
  if (href.startsWith('http')) return href;
  if (href.startsWith('//')) return `https:${href}`;
  if (href.startsWith('/')) return base + href;
  return `${base}/${href}`;
}

async function fetchTextWithTimeout(url: string, timeoutMs = 10000): Promise<{ status: number; text: string | null }> {
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), timeoutMs);
  try {
    const res = await fetch(url, {
      signal: ctrl.signal,
      headers: {
        'User-Agent': UA,
        'Accept-Language': 'vi,en;q=0.8,zh;q=0.6',
      },
    });
    if (!res.ok) return { status: res.status, text: null };
    return { status: res.status, text: await res.text() };
  } catch {
    return { status: -1, text: null };
  } finally {
    clearTimeout(timer);
  }
}

function blockSource(name: string, code: number): void {
  if (code === 403 || code === 429 || code === 503) {
    blockedUntil.set(name, Date.now() + 10 * 60 * 1000);
  }
}

async function tryWebSource(
  name: string,
  base: string,
  searchUrl: string,
  linkPattern: RegExp,
  title: string,
  notes: string[]
): Promise<string | null> {
  const until = blockedUntil.get(name) ?? 0;
  if (until > Date.now()) {
    notes.push(`${name}: đang tạm ngừng (bị chặn)`);
    return null;
  }
  const { status, text: html } = await fetchTextWithTimeout(searchUrl, 10000);
  if (!html) {
    blockSource(name, status);
    notes.push(`${name}: ${status > 0 ? `HTTP ${status}` : 'không kết nối được'}`);
    return null;
  }
  const linkRe = /<a\b[^>]*?href=["']([^"']+)["'][^>]*>([\s\S]*?)<\/a>/gi;
  const cands: Array<{ href: string; label: string }> = [];
  let m: RegExpExecArray | null;
  while ((m = linkRe.exec(html)) !== null) {
    const href = m[1];
    if (!linkPattern.test(href)) continue;
    if (cands.some((c) => c.href === href)) continue;
    cands.push({ href, label: decodeHtmlEntities(m[2]).trim() });
  }
  if (cands.length === 0) {
    notes.push(`${name}: không có kết quả`);
    return null;
  }
  const ordered = cands
    .sort((a, b) => {
      const sa = similar(a.label, title) || similar(a.href, title) ? 1 : 0;
      const sb = similar(b.label, title) || similar(b.href, title) ? 1 : 0;
      return sb - sa;
    })
    .slice(0, 3);

  const dlRe = /href=["']([^"']*(?:\.lrc|\/lrc\/|download)[^"']*)["']/i;
  for (const cand of ordered) {
    const { status: c2, text: page } = await fetchTextWithTimeout(absUrl(base, cand.href), 10000);
    if (!page) {
      blockSource(name, c2);
      continue;
    }
    const direct = extractLrc(page);
    if (direct) return direct;
    const dlMatch = dlRe.exec(page);
    if (dlMatch?.[1]) {
      const { text: dlText } = await fetchTextWithTimeout(absUrl(base, dlMatch[1]), 10000);
      if (dlText) {
        const ext = extractLrc(dlText);
        if (ext) return ext;
      }
    }
    await new Promise((r) => setTimeout(r, 400));
  }
  notes.push(`${name}: có trang nhưng không thấy lời có mốc thời gian`);
  return null;
}

function isAllowedRemoteUrl(rawUrl: string): boolean {
  try {
    const u = new URL(rawUrl);
    if (u.protocol !== 'https:' && u.protocol !== 'http:') return false;
    const h = u.hostname.toLowerCase();
    if (
      h === 'localhost' ||
      h === '127.0.0.1' ||
      h === '0.0.0.0' ||
      h.startsWith('10.') ||
      h.startsWith('192.168.') ||
      h.startsWith('169.254.') ||
      h.endsWith('.local')
    ) {
      return false;
    }
    return true;
  } catch {
    return false;
  }
}

async function startServer() {
  const app = express();
  app.use(express.json({ limit: '2mb' }));

  // iTunes Search API proxy
  app.get('/api/itunes', async (req, res) => {
    const term = String(req.query.term ?? '').trim();
    if (!term) {
      res.json({ results: [] });
      return;
    }
    try {
      const url = `https://itunes.apple.com/search?term=${encodeURIComponent(term)}&media=music&entity=song&limit=15`;
      const { text } = await fetchTextWithTimeout(url, 10000);
      if (!text) {
        res.json({ results: [] });
        return;
      }
      const data = JSON.parse(text) as { results?: Array<Record<string, unknown>> };
      const results = (data.results ?? []).map((o) => {
        const thumb = typeof o.artworkUrl100 === 'string' && o.artworkUrl100 ? o.artworkUrl100 : null;
        const artUrl = thumb ? thumb.replace('100x100bb', '600x600bb') : null;
        return {
          title: String(o.trackName ?? ''),
          artist: String(o.artistName ?? ''),
          album: String(o.collectionName ?? ''),
          artUrl,
          thumbUrl: thumb,
        };
      });
      res.json({ results });
    } catch {
      res.json({ results: [] });
    }
  });

  // LRCLIB API proxy
  app.get('/api/lrclib', async (req, res) => {
    const title = String(req.query.title ?? '').trim();
    const artist = String(req.query.artist ?? '').trim();
    const album = String(req.query.album ?? '').trim();
    const duration = Number(req.query.duration ?? 0) || 0;
    if (!title) {
      res.json({ lyric: null });
      return;
    }
    const toLyr = (o: Record<string, unknown> | null) => {
      if (!o) return null;
      const syn = typeof o.syncedLyrics === 'string' ? o.syncedLyrics : '';
      if (syn.trim()) return { text: syn, synced: true, source: 'LRCLIB' };
      const pl = typeof o.plainLyrics === 'string' ? o.plainLyrics : '';
      if (pl.trim()) return { text: pl, synced: false, source: 'LRCLIB' };
      return null;
    };
    try {
      if (artist && duration > 0) {
        const getUrl =
          `https://lrclib.net/api/get?track_name=${encodeURIComponent(title)}` +
          `&artist_name=${encodeURIComponent(artist)}` +
          `&album_name=${encodeURIComponent(album)}` +
          `&duration=${Math.round(duration)}`;
        const { text: g } = await fetchTextWithTimeout(getUrl, 10000);
        if (g) {
          const hit = toLyr(JSON.parse(g) as Record<string, unknown>);
          if (hit) {
            res.json({ lyric: hit });
            return;
          }
        }
      }
      const searchUrl = `https://lrclib.net/api/search?q=${encodeURIComponent(`${title} ${artist}`.trim())}`;
      const { text: s } = await fetchTextWithTimeout(searchUrl, 10000);
      if (s) {
        const arr = JSON.parse(s) as Array<Record<string, unknown>>;
        let plain: { text: string; synced: boolean; source: string } | null = null;
        for (const item of arr) {
          const l = toLyr(item);
          if (!l) continue;
          if (l.synced) {
            res.json({ lyric: l });
            return;
          }
          if (!plain) plain = l;
        }
        res.json({ lyric: plain });
        return;
      }
    } catch {
      // ignore
    }
    res.json({ lyric: null });
  });

  // Kugeci + Lyricsify fallback proxy (matching LyricsWeb.kt)
  app.get('/api/lyricsweb', async (req, res) => {
    const title = String(req.query.title ?? '').trim();
    const artist = String(req.query.artist ?? '').trim();
    if (!title) {
      res.json({ lyric: null, notes: '' });
      return;
    }
    const notes: string[] = [];
    const q = encodeURIComponent(`${title} ${artist}`.trim());
    const han = Array.from(`${title}${artist}`).some(isHan);
    const order = han ? ['kugeci', 'lyricsify'] : ['lyricsify', 'kugeci'];

    for (const src of order) {
      const r =
        src === 'kugeci'
          ? await tryWebSource(
              'Kugeci',
              'https://www.kugeci.com',
              `https://www.kugeci.com/search?q=${q}`,
              /\/(song|lrc|lyric)s?\//,
              title,
              notes
            )
          : await tryWebSource(
              'Lyricsify',
              'https://www.lyricsify.com',
              `https://www.lyricsify.com/search?q=${q}`,
              /\/lyrics?\//,
              title,
              notes
            );
      if (r) {
        res.json({
          lyric: { text: r, synced: true, source: src === 'kugeci' ? 'Kugeci' : 'Lyricsify' },
          notes: notes.join('; '),
        });
        return;
      }
    }
    res.json({ lyric: null, notes: notes.join('; ') });
  });

  // Image proxy to avoid CORS issues when saving covers into ID3 or extracting palette colors
  app.get('/api/image', async (req, res) => {
    const url = String(req.query.url ?? '').trim();
    if (!url || !isAllowedRemoteUrl(url)) {
      res.status(400).send('Invalid image URL');
      return;
    }
    try {
      const ctrl = new AbortController();
      const timer = setTimeout(() => ctrl.abort(), 12000);
      const upstream = await fetch(url, {
        signal: ctrl.signal,
        headers: { 'User-Agent': UA },
      });
      clearTimeout(timer);
      if (!upstream.ok) {
        res.status(upstream.status).send('Image fetch failed');
        return;
      }
      const ct = upstream.headers.get('content-type') || 'image/jpeg';
      if (!ct.startsWith('image/')) {
        res.status(400).send('Not an image');
        return;
      }
      const buf = Buffer.from(await upstream.arrayBuffer());
      if (buf.length > 10 * 1024 * 1024) {
        res.status(413).send('Image too large');
        return;
      }
      res.setHeader('Content-Type', ct);
      res.setHeader('Cache-Control', 'public, max-age=3600');
      res.send(buf);
    } catch {
      res.status(502).send('Failed to proxy image');
    }
  });

  // DeepSeek Chinese pinyin + Vietnamese translation proxy (matching DeepSeek.kt)
  app.post('/api/deepseek', async (req, res) => {
    const body = req.body as { key?: string; lines?: string[] };
    const apiKey = (body.key || process.env.DEEPSEEK_API_KEY || '').trim();
    const lines = Array.isArray(body.lines) ? body.lines : [];
    if (!apiKey) {
      res.status(400).json({ error: 'Chưa nhập DeepSeek API key (Cài đặt > Nâng cao > Lời bài hát)' });
      return;
    }
    if (lines.length === 0) {
      res.json({ lines: [] });
      return;
    }
    const sys =
      'Bạn là chuyên gia dịch lời bài hát tiếng Trung sang tiếng Việt. Bạn nhận một mảng JSON gồm các dòng lời. ' +
      'Với MỖI dòng, trả về pinyin có dấu thanh (các âm tiết cách nhau bằng khoảng trắng, viết thường) ' +
      'và bản dịch tiếng Việt mượt mà, tự nhiên, giữ ý thơ và cảm xúc của lời hát. ' +
      'Chỉ trả về JSON đúng dạng {"lines":[{"pinyin":"...","vi":"..."}]} ' +
      'với số phần tử đúng bằng số dòng đầu vào và đúng thứ tự.';
    const user = `Các dòng lời (JSON): ${JSON.stringify(lines)}`;
    try {
      const ctrl = new AbortController();
      const timer = setTimeout(() => ctrl.abort(), 120000);
      const upstream = await fetch('https://api.deepseek.com/chat/completions', {
        method: 'POST',
        signal: ctrl.signal,
        headers: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${apiKey}`,
        },
        body: JSON.stringify({
          model: 'deepseek-chat',
          temperature: 1.0,
          stream: false,
          response_format: { type: 'json_object' },
          messages: [
            { role: 'system', content: sys },
            { role: 'user', content: user },
          ],
        }),
      });
      clearTimeout(timer);
      const txt = await upstream.text();
      if (!upstream.ok) {
        const suffix =
          upstream.status === 401
            ? ' (API key sai)'
            : upstream.status === 402
              ? ' (hết số dư tài khoản)'
              : upstream.status === 429
                ? ' (gửi quá nhanh, thử lại sau)'
                : '';
        res.status(upstream.status).json({ error: `DeepSeek: HTTP ${upstream.status}${suffix}` });
        return;
      }
      const parsed = JSON.parse(txt) as {
        choices?: Array<{ message?: { content?: string } }>;
      };
      const content = parsed.choices?.[0]?.message?.content ?? '{}';
      const inner = JSON.parse(content) as { lines?: Array<{ pinyin?: string; vi?: string }> };
      const out = inner.lines ?? [];
      if (out.length !== lines.length) {
        res.status(502).json({
          error: `DeepSeek trả về sai số dòng (${out.length}/${lines.length}), thử lại`,
        });
        return;
      }
      res.json({
        lines: out.map((x) => ({
          pinyin: String(x.pinyin ?? ''),
          vi: String(x.vi ?? ''),
        })),
      });
    } catch (err) {
      const msg = err instanceof Error ? err.message : 'Unknown error';
      res.status(502).json({ error: `DeepSeek: lỗi ${msg}` });
    }
  });

  if (process.env.NODE_ENV !== 'production') {
    const vite = await createViteServer({
      server: { middlewareMode: true },
      appType: 'spa',
    });
    app.use(vite.middlewares);
  } else {
    const distDir = path.join(__dirname, 'dist');
    app.use(express.static(distDir));
    app.get('*', (_req, res) => {
      res.sendFile(path.join(distDir, 'index.html'));
    });
  }

  app.listen(3000, '0.0.0.0', () => {
    console.log('AA Music server running at http://0.0.0.0:3000');
  });
}

startServer();
