import { pinyin } from 'pinyin-pro';
import { Chinese, Lrc, foldText, hasHan, isVietnameseText } from './lrc';

const PINYIN_TONE_RE = /[āǎēěīǐōǒūǔǖǘǚǜĀǍĒĚĪǏŌǑŪǓǕǗǙǛ]/;
const ANY_PINYIN_MARKED_VOWEL_RE = /[āáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜ]/i;
const VI_LYRIC_STOPWORDS = new Set([
  'anh',
  'em',
  'toi',
  'ta',
  'minh',
  'nguoi',
  'ban',
  'yeu',
  'thuong',
  'nho',
  'khong',
  'chua',
  'chang',
  'da',
  'se',
  'van',
  'dang',
  'cua',
  'va',
  'voi',
  'cung',
  'cho',
  'trong',
  'ngoai',
  'tren',
  'duoi',
  'khi',
  'luc',
  'neu',
  'vi',
  'boi',
  'nen',
  'nhung',
  'ma',
  'thi',
  'la',
  'mot',
  'hai',
  'ba',
  'dem',
  'ngay',
  'thang',
  'nam',
  'nay',
  'kia',
  'do',
  'ay',
  'nay',
  'long',
  'tim',
  'mua',
  'gio',
  'may',
  'troi',
  'dat',
  'song',
  'bien',
  'doi',
  'dau',
  'buon',
  'vui',
  'cuoi',
  'khoc',
  'quen',
  'di',
  've',
  'lai',
  'con',
  'mat',
  'het',
  'roi',
]);

// Matches a valid folded Mandarin pinyin syllable (with optional er-ization suffix 'r)
const PINYIN_SYLLABLE_RE =
  /^(?:[bpmfdtnlgkhjqxrzcsyw]|zh|ch|sh)?(?:a|o|e|ai|ei|ao|ou|an|en|ang|eng|er|i|ia|ie|iao|iu|ian|in|iang|ing|iong|u|ua|uo|uai|ui|uan|un|uang|ueng|v|ve|van|vn|n|ng)r?$/i;

export function hasPinyinToneMarks(s: string): boolean {
  return PINYIN_TONE_RE.test(s);
}

export function isPinyinLine(raw: string): boolean {
  const s = raw.trim();
  if (!s || hasHan(s) || isVietnameseText(s)) return false;
  if (PINYIN_TONE_RE.test(s)) return true;

  // Check tokens without punctuation
  const stripped = s
    .replace(/\[[^\]]*\]/g, ' ')
    .replace(/[^\p{L}\p{N}\s']/gu, ' ')
    .trim();
  if (!stripped) return false;
  const tokens = stripped.split(/\s+/).filter(Boolean);
  if (tokens.length === 0) return false;

  // Reject if common Vietnamese words appear
  let viHits = 0;
  let pyHits = 0;
  for (const tok of tokens) {
    const cleanTok = tok.replace(/[üǖǘǚǜ]/gi, 'v');
    const folded = foldText(cleanTok).toLowerCase();
    if (VI_LYRIC_STOPWORDS.has(folded)) viHits++;
    if (PINYIN_SYLLABLE_RE.test(folded)) pyHits++;
  }
  if (viHits >= 2 && viHits >= Math.ceil(tokens.length * 0.3)) return false;

  if (ANY_PINYIN_MARKED_VOWEL_RE.test(s)) {
    return pyHits / tokens.length >= 0.65 && viHits === 0;
  }
  return tokens.length >= 3 && pyHits / tokens.length >= 0.85 && viHits === 0;
}

export function isViTranslationLine(raw: string): boolean {
  const s = raw.trim();
  if (!s || hasHan(s) || isPinyinLine(s)) return false;
  if (isVietnameseText(s)) return true;
  // ASCII-folded or short English/Vietnamese non-pinyin annotation
  return /\p{L}/u.test(s);
}

/**
 * Convert a single Chinese line into clean lowercase Mandarin Pinyin with tone marks.
 */
export function zhToPinyinLine(line: string): string {
  const trimmed = line.trim();
  if (!trimmed || !hasHan(trimmed)) return '';
  const raw = pinyin(trimmed, {
    toneType: 'symbol',
    type: 'string',
    nonZh: 'consecutive',
  });
  return raw
    .replace(/ü/g, 'ü')
    .replace(/\s*([，,。\.？\?！!；;：:、（）\(\)《》「」『』“”"'])\s*/g, (_m, p: string) => {
      const asciiMap: Record<string, string> = {
        '，': ', ',
        '。': '. ',
        '？': '? ',
        '！': '! ',
        '；': '; ',
        '：': ': ',
        '、': ', ',
        '（': ' (',
        '）': ') ',
        '《': ' «',
        '》': '» ',
        '「': ' "',
        '」': '" ',
        '『': ' "',
        '』': '" ',
        '“': ' "',
        '”': '" ',
      };
      return asciiMap[p] ?? (p === '(' ? ' (' : p === ')' ? ') ' : `${p} `);
    })
    .replace(/\s+([,.?!;:])/g, '$1')
    .replace(/\s+/g, ' ')
    .replace(/\.\s*$/, '')
    .trim();
}

const TS_PREFIX_RE = /^((?:\[\d{1,3}:\d{1,2}(?:[.:,]\d{1,3})?\])+)\s*(.*)$/;
const TS_SINGLE_RE = /\[(\d{1,3}):(\d{1,2})(?:[.:,](\d{1,3}))?\]/;
const LRC_META_TAG_RE = /^\[(ti|ar|al|by|offset|re|ve|length|id):/i;

function parseFirstTsMs(prefix: string): number | null {
  const m = TS_SINGLE_RE.exec(prefix);
  if (!m) return null;
  const min = Number(m[1]);
  const sec = Number(m[2]);
  const fr = m[3] ?? '';
  const frac = fr === '' ? 0 : Number(fr.padEnd(3, '0').slice(0, 3));
  return min * 60000 + sec * 1000 + frac;
}

/**
 * Automatically ensures every Chinese line in lyrics (both synced LRC and plain text)
 * has a Pinyin line directly underneath it. Completely idempotent: skips lines that already have Pinyin.
 */
export function ensurePinyinInLyrics(text: string): string {
  if (!text || !text.trim() || !hasHan(text)) return text;

  const isSynced = Lrc.parse(text).length > 0;
  const lines = text.split(/\r?\n/);

  if (!isSynced) {
    const out: string[] = [];
    for (let i = 0; i < lines.length; i++) {
      const cur = lines[i];
      const trimmed = cur.trim();
      out.push(cur);
      if (!trimmed || !hasHan(trimmed)) continue;

      let nextPinyinExists = false;
      for (let j = i + 1; j < lines.length && j <= i + 3; j++) {
        const nxt = lines[j].trim();
        if (!nxt) continue;
        if (hasHan(nxt)) break;
        if (!LRC_META_TAG_RE.test(nxt) && isPinyinLine(nxt)) {
          nextPinyinExists = true;
          break;
        }
      }
      if (!nextPinyinExists) {
        const py = zhToPinyinLine(trimmed);
        if (py) out.push(py);
      }
    }
    return out.join('\n').trimEnd();
  }

  const parsedLines = lines.map((raw) => {
    const trimmed = raw.trim();
    const m = TS_PREFIX_RE.exec(trimmed);
    if (m) {
      return {
        raw,
        isTimed: true,
        prefix: m[1],
        timeMs: parseFirstTsMs(m[1]),
        content: m[2].trim(),
      };
    }
    return {
      raw,
      isTimed: false,
      prefix: '',
      timeMs: null as number | null,
      content: trimmed,
    };
  });

  const hasPinyinAtTime = new Set<number>();
  for (const item of parsedLines) {
    if (item.isTimed && item.timeMs !== null && item.content && isPinyinLine(item.content) && !LRC_META_TAG_RE.test(item.content)) {
      hasPinyinAtTime.add(item.timeMs);
    }
  }

  const out: string[] = [];
  for (let i = 0; i < parsedLines.length; i++) {
    const item = parsedLines[i];
    out.push(item.raw);

    if (!item.isTimed) {
      if (item.content && !LRC_META_TAG_RE.test(item.content) && hasHan(item.content)) {
        const nextRaw = parsedLines[i + 1];
        if (nextRaw && !nextRaw.isTimed && isPinyinLine(nextRaw.content) && !LRC_META_TAG_RE.test(nextRaw.content)) {
          // pinyin subline exists
        } else {
          const py = zhToPinyinLine(item.content);
          if (py) out.push(py);
        }
      }
      continue;
    }

    if (item.timeMs === null || !item.content || !hasHan(item.content)) continue;
    if (hasPinyinAtTime.has(item.timeMs)) continue;

    const next = parsedLines[i + 1];
    if (next && next.isTimed && next.timeMs === item.timeMs && isPinyinLine(next.content) && !LRC_META_TAG_RE.test(next.content)) {
      continue;
    }

    const py = zhToPinyinLine(item.content);
    if (py) {
      out.push(`${item.prefix}${py}`);
      hasPinyinAtTime.add(item.timeMs);
    }
  }

  return out.join('\n').trimEnd();
}

/**
 * Strip existing Pinyin / translation extra lines from lyrics before running DeepSeek or fresh translation
 * so every source Hanzi line gets paired freshly without duplicating old extras.
 */
export function extractSourceLyricLines(text: string): {
  synced: boolean;
  items: Array<{ timeMs: number | null; text: string; existingPy?: string; existingVi?: string }>;
} {
  const parsed = Lrc.parse(text);
  if (parsed.length > 0) {
    const items = parsed.map((l) => {
      let existingPy = '';
      let existingVi = '';
      for (const ex of l.extras) {
        if (!existingPy && isPinyinLine(ex)) existingPy = ex.trim();
        else if (!existingVi && isViTranslationLine(ex)) existingVi = ex.trim();
      }
      return {
        timeMs: l.timeMs,
        text: l.text.trim(),
        existingPy: existingPy || undefined,
        existingVi: existingVi || undefined,
      };
    });
    return { synced: true, items };
  }

  const rawLines = text.split(/\r?\n/);
  const items: Array<{ timeMs: number | null; text: string; existingPy?: string; existingVi?: string }> = [];
  for (let i = 0; i < rawLines.length; i++) {
    const cur = rawLines[i].trim();
    if (!cur) {
      items.push({ timeMs: null, text: '' });
      continue;
    }
    if (hasHan(cur)) {
      let existingPy: string | undefined;
      let existingVi: string | undefined;
      let consume = 0;
      for (let j = i + 1; j < rawLines.length && j <= i + 2; j++) {
        const nxt = rawLines[j].trim();
        if (!nxt || hasHan(nxt)) break;
        if (!existingPy && isPinyinLine(nxt)) {
          existingPy = nxt;
          consume++;
        } else if (!existingVi && isViTranslationLine(nxt)) {
          existingVi = nxt;
          consume++;
        } else {
          break;
        }
      }
      items.push({ timeMs: null, text: cur, existingPy, existingVi });
      i += consume;
    } else {
      items.push({ timeMs: null, text: cur });
    }
  }
  return { synced: false, items };
}

export function lyricsAlreadyTranslated(text: string): boolean {
  const { items } = extractSourceLyricLines(text);
  const hanItems = items.filter((it) => hasHan(it.text));
  if (hanItems.length === 0) return false;
  const viCount = hanItems.filter((it) => Boolean(it.existingVi)).length;
  return viCount > 0 && viCount >= Math.ceil(hanItems.length * 0.5);
}

const POETIC_PHRASE_RULES: Array<[RegExp, string]> = [
  [/đi lên đi xuống (?:trong|giữa) biển người/gi, 'chìm nổi giữa biển người'],
  [/(?:nổi|lên) xuống (?:trong|giữa) biển người/gi, 'chìm nổi giữa biển người'],
  [/biển người mênh mông biển người/gi, 'giữa biển người mênh mông'],
  [/mỗi người (?:đi )?du lịch riêng/gi, 'mỗi người một phương'],
  [/du lịch một mình/gi, 'mỗi người tự bước'],
  [/đi du lịch riêng/gi, 'mỗi người một phương'],
  [/chân trời góc biển/gi, 'chân trời góc bể'],
  [/đầu trắng răng long/gi, 'đầu bạc răng long'],
  [/biển khô đá nát/gi, 'biển cạn đá mòn'],
  [/thế giới bụi đỏ/gi, 'cõi hồng trần'],
  [/bụi đỏ/gi, 'hồng trần'],
  [/không bao giờ nhìn lại/gi, 'chẳng ngoảnh đầu lại'],
  [/không nhìn lại nữa/gi, 'chẳng ngoảnh lại nữa'],
  [/không quay đầu lại nữa/gi, 'chẳng còn ngoảnh lại'],
  [/tôi nhớ bạn rất nhiều/gi, 'ta nhớ người khôn nguôi'],
  [/tôi rất nhớ bạn/gi, 'ta rất nhớ người'],
  [/tôi yêu bạn/gi, 'ta yêu người'],
  [/của bạn/gi, 'của người'],
  [/bên bạn/gi, 'bên người'],
  [/cùng bạn/gi, 'cùng người'],
  [/cho bạn/gi, 'cho người'],
  [/vì bạn/gi, 'vì người'],
  [/với bạn/gi, 'cùng người'],
  [/nhớ bạn/gi, 'nhớ người'],
  [/yêu bạn/gi, 'yêu người'],
  [/thương bạn/gi, 'thương người'],
  [/mơ thấy bạn/gi, 'mơ thấy người'],
  [/gặp bạn/gi, 'gặp người'],
  [/đợi bạn/gi, 'đợi người'],
  [/chờ bạn/gi, 'chờ người'],
  [/mất bạn/gi, 'mất người'],
  [/xa bạn/gi, 'xa người'],
  [/quên bạn/gi, 'quên người'],
  [/nhìn bạn/gi, 'nhìn người'],
  [/ôm bạn/gi, 'ôm người'],
  [/bên cạnh bạn/gi, 'bên cạnh người'],
  [/ở bên bạn/gi, 'ở bên người'],
  [/bạn ở đâu/gi, 'người ở phương nào'],
  [/trái tim của tôi/gi, 'trái tim này'],
  [/cuộc đời của tôi/gi, 'cuộc đời ta'],
  [/thời gian trôi qua rất nhanh/gi, 'thời gian thấm thoắt thoi đưa'],
  [/nước mắt rơi xuống/gi, 'lệ tuôn rơi'],
  [/rơi nước mắt/gi, 'lệ rơi'],
  [/trong trái tim tôi/gi, 'trong tim ta'],
  [/trong tim tôi/gi, 'trong tim ta'],
];

const HANZI_DIRECT_IDIOMS: Array<[RegExp, string]> = [
  [/各自旅行/g, 'mỗi người một hành trình'],
  [/不再回头/g, 'chẳng ngoảnh đầu lại'],
  [/人海浮沉/g, 'chìm nổi giữa biển người'],
  [/白头偕老/g, 'đầu bạc răng long'],
  [/海枯石烂/g, 'biển cạn đá mòn'],
  [/天涯海角/g, 'chân trời góc bể'],
  [/念念不忘/g, 'nhớ mãi khôn nguôi'],
];

export function polishViLyricLine(rawVi: string, zhSource = ''): string {
  let out = rawVi.trim();
  if (!out) return '';

  // Remove weird line numbers if any slipped through
  out = out.replace(/^\d+[.)]\s*/, '').trim();

  // Fix awkward spacing before punctuation & strip trailing sentence period typical of machine translation
  out = out
    .replace(/\s+([,.!?;:])/g, '$1')
    .replace(/\s+/g, ' ')
    .replace(/[。．.]+$/g, '')
    .trim();

  // Direct Chinese idiom polish hints when the MT output sounded stiff
  for (const [zhRe, viPref] of HANZI_DIRECT_IDIOMS) {
    if (zhRe.test(zhSource)) {
      if (zhRe.source === '人海浮沉' && /biển người/i.test(out)) {
        out = out
          .replace(/(?:chìm\s*nổi|nổi\s*trôi|đi\s*lên\s*đi\s*xuống|lên\s*xuống)[^,.;!?]*biển người/gi, viPref)
          .replace(/biển người\s*(?:dâng\s*lên\s*(?:và\s*)?chìm\s*xuống|chìm\s*nổi|nổi\s*trôi)/gi, viPref);
      }
      if (zhRe.source === '各自旅行' && /du lịch|lữ hành/i.test(out)) {
        out = out.replace(/(?:mỗi người\s*)?(?:tự\s*)?(?:đi\s*)?(?:du lịch|lữ hành)(?:\s*một mình|\s*riêng)?/gi, viPref);
      }
      if (zhRe.source === '不再回头' && /quay lại|nhìn lại|quay đầu/i.test(out)) {
        out = out.replace(/(?:không|chẳng)\s*(?:còn\s*)?(?:bao giờ\s*)?(?:quay|nhìn)(?:\s*đầu)?\s*lại(?:\s*nữa)?/gi, viPref);
      }
    }
  }

  for (const [re, rep] of POETIC_PHRASE_RULES) {
    out = out.replace(re, rep);
  }

  // Smooth standalone "tôi" -> "ta" in romantic/reflective lyrics when paired with "người"
  if (/(?:^|[\s,.;:!?])người(?=$|[\s,.;:!?])/i.test(out)) {
    out = out.replace(/(^|[\s,.;:!?])tôi(?=$|[\s,.;:!?])/gi, '$1ta');
  }

  // Capitalize first letter cleanly using Vietnamese locale
  if (out.length > 0) {
    out = out.charAt(0).toLocaleUpperCase('vi-VN') + out.slice(1);
  }
  return out;
}

export function formatTimePrefix(timeMs: number | null): string {
  return timeMs !== null ? Chinese.fmtTag(timeMs) : '';
}

export function formatLrcTag(ms: number): string {
  return Chinese.fmtTag(Math.max(0, Math.round(ms)));
}

export function isLrcMetaTagLine(line: string): boolean {
  return LRC_META_TAG_RE.test(line.trim());
}

export function extractLeadingLrcTag(line: string): string | null {
  const m = TS_PREFIX_RE.exec(line.trim());
  if (!m) return null;
  const ms = parseFirstTsMs(m[1]);
  return ms !== null ? formatLrcTag(ms) : null;
}

export function stripLeadingLrcTags(line: string): string {
  const trimmed = line.trim();
  const m = TS_PREFIX_RE.exec(trimmed);
  return m ? m[2].trim() : trimmed;
}

/**
 * Stamp `[mm:ss.xx]` onto the start of `lines[lineIndex]`.
 * When `syncSublines` is true and the target line is Chinese (Hanzi),
 * immediately following Pinyin / Vietnamese sub-lines that are untimed or shared
 * the exact previous timestamp are stamped with the same timestamp automatically.
 */
export function stampLyricLineTimestamp(
  text: string,
  lineIndex: number,
  timeMs: number,
  syncSublines = true
): string {
  const lines = text.split(/\r?\n/);
  if (lineIndex < 0 || lineIndex >= lines.length) return text;

  const raw = lines[lineIndex];
  const trimmed = raw.trim();
  if (!trimmed || LRC_META_TAG_RE.test(trimmed)) return text;

  const m = TS_PREFIX_RE.exec(trimmed);
  const oldTimeMs = m ? parseFirstTsMs(m[1]) : null;
  const content = m ? m[2].trim() : trimmed;
  if (!content) return text;

  const newTag = formatLrcTag(timeMs);
  lines[lineIndex] = `${newTag}${content}`;

  if (syncSublines && hasHan(content)) {
    for (let j = lineIndex + 1; j < lines.length && j <= lineIndex + 2; j++) {
      const subTrimmed = lines[j].trim();
      if (!subTrimmed || LRC_META_TAG_RE.test(subTrimmed)) break;
      const sm = TS_PREFIX_RE.exec(subTrimmed);
      const subTimeMs = sm ? parseFirstTsMs(sm[1]) : null;
      const subContent = sm ? sm[2].trim() : subTrimmed;
      if (!subContent || hasHan(subContent)) break;
      if (!isPinyinLine(subContent) && !isViTranslationLine(subContent)) break;

      if (subTimeMs === null || (oldTimeMs !== null && subTimeMs === oldTimeMs)) {
        lines[j] = `${newTag}${subContent}`;
      }
    }
  }

  return lines.join('\n');
}

/**
 * Remove leading `[mm:ss.xx]` timestamp(s) from `lines[lineIndex]` (and matching sublines).
 */
export function clearLyricLineTimestamp(text: string, lineIndex: number): string {
  const lines = text.split(/\r?\n/);
  if (lineIndex < 0 || lineIndex >= lines.length) return text;

  const trimmed = lines[lineIndex].trim();
  if (!trimmed || LRC_META_TAG_RE.test(trimmed)) return text;

  const m = TS_PREFIX_RE.exec(trimmed);
  if (!m) return text;
  const oldTimeMs = parseFirstTsMs(m[1]);
  const content = m[2].trim();
  lines[lineIndex] = content;

  if (hasHan(content) && oldTimeMs !== null) {
    for (let j = lineIndex + 1; j < lines.length && j <= lineIndex + 2; j++) {
      const subTrimmed = lines[j].trim();
      if (!subTrimmed || LRC_META_TAG_RE.test(subTrimmed)) break;
      const sm = TS_PREFIX_RE.exec(subTrimmed);
      if (!sm) break;
      const subTimeMs = parseFirstTsMs(sm[1]);
      const subContent = sm[2].trim();
      if (!subContent || hasHan(subContent)) break;
      if (subTimeMs === oldTimeMs && (isPinyinLine(subContent) || isViTranslationLine(subContent))) {
        lines[j] = subContent;
      }
    }
  }

  return lines.join('\n');
}

