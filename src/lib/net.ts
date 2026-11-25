import { Capacitor } from '@capacitor/core';
import type { LyricResult, TrackSearchResult } from '../types';
import {
  Chinese,
  Lrc,
  foldText,
  formatViWithCnTag,
  guessFromPath,
  hasHan,
  isVietnameseText,
  normCompare,
  splitCamelCase,
  splitViCnTag,
  toTitleCaseWords,
} from './lrc';
import { searchOnlineTracks } from './onlineMusic';
import {
  extractSourceLyricLines,
  formatTimePrefix,
  lyricsAlreadyTranslated,
  polishViLyricLine,
  zhToPinyinLine,
} from './pinyinLyrics';

const isNative = () => Capacitor.isNativePlatform();

function upgradeItunesArt(url?: string): { artUrl: string | null; thumbUrl: string | null } {
  if (!url) return { artUrl: null, thumbUrl: null };
  return {
    artUrl: url.replace('100x100bb', '600x600bb'),
    thumbUrl: url,
  };
}

export interface TrackSuggestionInput {
  title?: string;
  artist?: string;
  album?: string;
  query?: string;
  path?: string;
}

export interface TrackSuggestionOutcome {
  best: TrackSearchResult | null;
  confidence: 'high' | 'medium' | 'none';
  candidates: TrackSearchResult[];
  hanTitleHint?: string;
  hanArtistHint?: string;
  verifiedChinese?: boolean;
}

interface CandidateItem extends TrackSearchResult {
  origin: 'itunes' | 'online';
}

const NOISE_PARENS_RE =
  /\s*[\[(][^)\]]*(?:official|mv|m\/v|video|lyric|lyrics|audio|live|hd|4k|320kbps|128kbps|mp3|flac|lossless|ost|ver\.?|version|cover|remix|dj)[^)\]]*[\])]/gi;

function stripMusicNoise(s: string): string {
  return s
    .replace(NOISE_PARENS_RE, ' ')
    .replace(/\s*[-–—|]\s*(?:official|mv|lyric|audio|live).*$/i, '')
    .replace(/\s+/g, ' ')
    .trim();
}

function extractHanRuns(s: string): string {
  const m = s.match(/[\u3400-\u4DBF\u4E00-\u9FFF\uF900-\uFAFF]+/g);
  return m ? m.join('') : '';
}

function extractParts(raw: string): string[] {
  const out: string[] = [];
  const push = (val: string) => {
    const clean = stripMusicNoise(val).trim();
    if (clean && !out.some((x) => x.toLowerCase() === clean.toLowerCase())) {
      out.push(clean);
    }
  };
  const trimmed = raw.trim();
  if (!trimmed) return out;
  push(trimmed);

  // Pull inside-parenthesis / bracket segments separately, e.g. "Trần Hiểu Trúc (Chen XiaoZhu)"
  for (const m of trimmed.matchAll(/[(\[]([^()\[\]]+)[)\]]/g)) {
    if (m[1]) push(m[1]);
  }
  const withoutParens = trimmed.replace(/\s*[(\[][^()\[\]]+[)\]]/g, ' ').trim();
  if (withoutParens) push(withoutParens);

  // Split on '/', '|', ';', ',', 'feat.', 'ft.'
  const expanded = [...out];
  for (const base of expanded) {
    for (const seg of base.split(/\s*[\/|;,]\s*|\s+(?:feat\.?|ft\.?|x)\s+/i)) {
      if (seg.trim()) push(seg);
    }
  }

  // Extract pure Hanzi run if mixed in a single segment
  for (const base of [...out]) {
    if (hasHan(base)) {
      const han = extractHanRuns(base);
      if (han && han.length >= 2) push(han);
      const nonHan = base
        .replace(/[\u3400-\u4DBF\u4E00-\u9FFF\uF900-\uFAFF]+/g, ' ')
        .replace(/\s+/g, ' ')
        .trim();
      if (nonHan && nonHan.length >= 2) push(nonHan);
    }
  }

  // If a Latin artist/title has >= 5 words (e.g. "Tran Hieu Truc Chen Xiao Zhu"), include trailing 2-3 words too
  for (const base of [...out]) {
    if (!hasHan(base)) {
      const words = base.split(/\s+/).filter(Boolean);
      if (words.length >= 5) {
        push(words.slice(-3).join(' '));
        push(words.slice(-2).join(' '));
        push(words.slice(0, words.length - 3).join(' '));
      }
    }
  }

  return out;
}

function tokenizeWords(s: string): string[] {
  const spaced = foldText(hasHan(s) ? s : splitCamelCase(s))
    .toLowerCase()
    .replace(/[^\p{L}\p{N}]+/gu, ' ')
    .trim();
  return spaced ? spaced.split(/\s+/).filter(Boolean) : [];
}

function scoreFieldMatch(
  inputs: string[],
  targets: string[],
  exactBase = 95,
  subBase = 68,
  tokBase = 82
): number {
  let best = 0;
  for (const rawIn of inputs) {
    const nIn = normCompare(rawIn);
    if (!nIn) continue;
    const wIn = tokenizeWords(rawIn);
    for (const rawTgt of targets) {
      const nTgt = normCompare(rawTgt);
      if (!nTgt) continue;
      if (nIn === nTgt) {
        best = Math.max(best, exactBase);
        continue;
      }

      const bothHan = hasHan(nIn) && hasHan(nTgt);
      const minLen = Math.min(nIn.length, nTgt.length);
      if ((bothHan ? minLen >= 2 : minLen >= 3) && (nTgt.includes(nIn) || nIn.includes(nTgt))) {
        const ratio = minLen / Math.max(nIn.length, nTgt.length);
        best = Math.max(best, Math.round(subBase + ratio * 24));
      }

      const wTgt = tokenizeWords(rawTgt);
      if (wIn.length > 0 && wTgt.length > 0) {
        const setTgt = new Set(wTgt);
        let hit = 0;
        for (const w of wIn) {
          if (w.length < 2 && wIn.length > 1) continue;
          if (setTgt.has(w)) hit++;
        }
        const denom = Math.max(
          wIn.filter((w) => w.length >= 2 || wIn.length === 1).length,
          wTgt.filter((w) => w.length >= 2 || wTgt.length === 1).length
        );
        if (hit > 0 && denom > 0) {
          const overlap = hit / denom;
          // Require all-word match for full score, partial proportional otherwise
          const tokScore = Math.round(overlap * tokBase);
          best = Math.max(best, tokScore);
        }
      }
    }
  }
  return best;
}

// Stricter scorer for machine-translated Chinese->Vietnamese glosses so unrelated words like "của tôi" or "đen" never falsely match Vietnamese songs
function scoreGlossMatch(inputs: string[], glosses: string[]): number {
  let best = 0;
  for (const rawIn of inputs) {
    const nIn = normCompare(rawIn);
    if (!nIn || hasHan(rawIn)) continue;
    const wIn = tokenizeWords(rawIn).filter((w) => w.length >= 2);
    for (const rawG of glosses) {
      const nG = normCompare(rawG);
      if (!nG) continue;
      if (nIn === nG) {
        best = Math.max(best, 86);
        continue;
      }
      const wG = tokenizeWords(rawG).filter((w) => w.length >= 2);
      if (wIn.length >= 2 && wG.length >= 2) {
        const setG = new Set(wG);
        let hit = 0;
        for (const w of wIn) {
          if (setG.has(w)) hit++;
        }
        const denom = Math.max(wIn.length, wG.length);
        const overlap = denom > 0 ? hit / denom : 0;
        if (hit >= 2 && overlap >= 0.72) {
          best = Math.max(best, Math.min(72, Math.round(overlap * 74)));
        }
      }
    }
  }
  return best;
}

function parseTranslateRmResponse(arr: unknown[]): { translated: string; romanized: string } {
  const segs = Array.isArray(arr[0]) ? (arr[0] as unknown[]) : [];
  const translated = segs
    .map((s) => (Array.isArray(s) && typeof s[0] === 'string' ? s[0] : ''))
    .join('')
    .trim();
  const romanized = segs
    .map((s) => (Array.isArray(s) && s[0] === null && typeof s[3] === 'string' ? s[3] : ''))
    .filter(Boolean)
    .join('\n')
    .trim();
  return { translated, romanized };
}

export const Net = {
  async translateZhInfo(text: string): Promise<{ translated: string; romanized: string }> {
    const clean = text.trim();
    if (!clean) return { translated: '', romanized: '' };
    try {
      if (isNative()) {
        const url =
          `https://translate.googleapis.com/translate_a/single?client=gtx&sl=zh-CN&tl=vi&dt=t&dt=rm&q=${encodeURIComponent(clean)}`;
        const res = await fetch(url);
        if (!res.ok) return { translated: '', romanized: '' };
        const arr = (await res.json()) as unknown[];
        return parseTranslateRmResponse(arr);
      }
      const res = await fetch(`/api/translate?sl=zh-CN&tl=vi&rm=1&q=${encodeURIComponent(clean)}`);
      if (!res.ok) return { translated: '', romanized: '' };
      const data = (await res.json()) as { translated?: string; romanized?: string };
      return {
        translated: (data.translated ?? '').trim(),
        romanized: (data.romanized ?? '').trim(),
      };
    } catch {
      return { translated: '', romanized: '' };
    }
  },

  async searchTracks(q: string): Promise<TrackSearchResult[]> {
    const term = q.trim();
    if (!term) return [];
    try {
      if (isNative()) {
        const res = await fetch(
          `https://itunes.apple.com/search?term=${encodeURIComponent(term)}&media=music&entity=song&limit=15`
        );
        if (!res.ok) return [];
        const data = (await res.json()) as {
          results?: Array<{
            trackName?: string;
            artistName?: string;
            collectionName?: string;
            artworkUrl100?: string;
          }>;
        };
        return (data.results ?? []).map((item) => {
          const { artUrl, thumbUrl } = upgradeItunesArt(item.artworkUrl100);
          return {
            title: item.trackName ?? '',
            artist: item.artistName ?? '',
            album: item.collectionName ?? '',
            artUrl,
            thumbUrl,
          };
        });
      }
      const res = await fetch(`/api/itunes?term=${encodeURIComponent(term)}`);
      if (!res.ok) return [];
      const data = (await res.json()) as { results?: TrackSearchResult[] };
      return data.results ?? [];
    } catch {
      return [];
    }
  },

  async suggestForTrack(input: TrackSuggestionInput): Promise<TrackSuggestionOutcome> {
    const guessed = input.path ? guessFromPath(input.path) : { title: '', artist: '' };
    const rawTitle = (input.title ?? '').trim() || guessed.title;
    const rawArtist = (input.artist ?? '').trim() || guessed.artist;
    const rawQuery = (input.query ?? '').trim();

    const titleParts = extractParts(rawTitle);
    const artistParts = extractParts(rawArtist);
    const queryParts = extractParts(rawQuery);

    // If only a freeform query was provided without title/artist split, split hyphenated pieces too
    if (titleParts.length === 0 && artistParts.length === 0 && rawQuery.includes('-')) {
      const idx = rawQuery.indexOf('-');
      titleParts.push(...extractParts(rawQuery.slice(0, idx)));
      artistParts.push(...extractParts(rawQuery.slice(idx + 1)));
    }

    const inputTitles = Array.from(new Set([...titleParts, ...(artistParts.length === 0 ? queryParts : [])]));
    const inputArtists = Array.from(new Set(artistParts));

    // Build focused, safe iTunes queries (NEVER chop down to single short Latin syllables like "A")
    const itunesQueries: string[] = [];
    const pushQ = (q: string) => {
      const clean = q.replace(/\s+/g, ' ').trim();
      if (!clean) return;
      const han = hasHan(clean);
      const nonSpace = clean.replace(/\s+/g, '');
      if (!han && nonSpace.length < 3) return;
      if (han && extractHanRuns(clean).length < 2) return;
      if (!itunesQueries.some((x) => x.toLowerCase() === clean.toLowerCase())) {
        itunesQueries.push(clean);
      }
    };

    // 1. Prioritize any pure Hanzi title directly (iTunes finds "各自旅行" and "阿爸阿妈" directly when unmixed with Vi artist!)
    for (const p of [...titleParts, ...queryParts]) {
      const han = extractHanRuns(p);
      if (han.length >= 2) pushQ(han);
    }
    // 2. Clean title + artist combo
    const cleanT = stripMusicNoise(splitViCnTag(rawTitle).vi || rawTitle);
    const cleanA = stripMusicNoise(splitViCnTag(rawArtist).vi || rawArtist);
    if (cleanT && cleanA) {
      pushQ(`${cleanT} ${cleanA}`);
    } else if (rawQuery && !hasHan(rawQuery)) {
      pushQ(stripMusicNoise(rawQuery));
    }
    // 3. Clean title & artist variants separately (this finds artist catalogs like "Qi Long" -> "阿爸阿妈 - Qi Long" & "XiaoZhu Chen" -> "各自旅行 - XiaoZhu Chen")
    for (const a of artistParts) pushQ(a);
    for (const t of titleParts) {
      if (hasHan(t) || t.split(/\s+/).filter(Boolean).length >= 2 || t.length >= 4) {
        pushQ(t);
      }
    }
    if (rawQuery) pushQ(stripMusicNoise(rawQuery));

    const querySlice = itunesQueries.slice(0, 6);
    const onlineQ = (
      rawQuery
        ? stripMusicNoise(rawQuery)
        : cleanT && cleanA
          ? `${cleanT} ${cleanA}`
          : cleanT || cleanA
    ).trim();

    // Run iTunes queries and Online search (YouTube Music, Zing MP3, NhacCuaTui) in parallel
    const [itunesBuckets, onlineHits] = await Promise.all([
      Promise.all(querySlice.map((q) => this.searchTracks(q))),
      onlineQ ? searchOnlineTracks('all', onlineQ).catch(() => []) : Promise.resolve([]),
    ]);

    const pool: CandidateItem[] = [];
    const seen = new Set<string>();
    const addCandidate = (c: CandidateItem) => {
      const k = `${normCompare(c.title)}|${normCompare(c.artist)}`;
      if (!c.title.trim()) return;
      if (!seen.has(k)) {
        seen.add(k);
        pool.push(c);
      } else {
        // Prefer iTunes metadata/art if it matches an already-seen online item
        const existingIdx = pool.findIndex((p) => `${normCompare(p.title)}|${normCompare(p.artist)}` === k);
        if (existingIdx >= 0 && pool[existingIdx].origin === 'online' && c.origin === 'itunes') {
          pool[existingIdx] = {
            ...c,
            album: c.album || pool[existingIdx].album,
            artUrl: c.artUrl || pool[existingIdx].artUrl,
            thumbUrl: c.thumbUrl || pool[existingIdx].thumbUrl,
          };
        }
      }
    };

    for (const bucket of itunesBuckets) {
      for (const item of bucket) {
        addCandidate({ ...item, origin: 'itunes' });
      }
    }
    for (const item of onlineHits) {
      addCandidate({
        title: item.title,
        artist: item.artist,
        album: item.album,
        artUrl: item.artworkUrl || null,
        thumbUrl: item.artworkUrl || null,
        origin: 'online',
      });
    }

    // Stage 2: Bridge discovery!
    // If online search (e.g. NhacCuaTui "A Ba A Ma / 阿爸阿妈 - Qi Long" or "Các Tự Lữ Hành / 各自旅行 - Trần Hiểu Trúc")
    // revealed Hanzi title or alternative artist name not yet queried on iTunes, fetch those on iTunes too!
    const bridgeTerms: string[] = [];
    const queryWordsAll = tokenizeWords(`${rawTitle} ${rawArtist} ${rawQuery}`);
    for (const c of onlineHits.slice(0, 12)) {
      const cWords = new Set(tokenizeWords(`${c.title} ${c.artist}`));
      let shared = 0;
      for (const w of queryWordsAll) {
        if (w.length >= 2 && cWords.has(w)) shared++;
      }
      if (shared >= 2 || hasHan(c.title)) {
        const hanT = extractHanRuns(c.title);
        if (hanT.length >= 2 && !itunesQueries.some((x) => x.includes(hanT))) {
          bridgeTerms.push(hanT);
        }
        for (const p of extractParts(c.artist)) {
          if (p.length >= 4 && !hasHan(p) && !itunesQueries.some((x) => x.toLowerCase() === p.toLowerCase())) {
            bridgeTerms.push(p);
          }
        }
      }
    }

    const uniqueBridge = Array.from(new Set(bridgeTerms)).slice(0, 3);
    if (uniqueBridge.length > 0) {
      const bridgedBuckets = await Promise.all(uniqueBridge.map((q) => this.searchTracks(q)));
      for (const bucket of bridgedBuckets) {
        for (const item of bucket) {
          addCandidate({ ...item, origin: 'itunes' });
        }
      }
    }

    if (pool.length === 0) {
      return { best: null, confidence: 'none', candidates: [] };
    }

    // Batch-romanize (Pinyin + Vietnamese) all unique Hanzi strings in pool so Latin/Pinyin inputs match Hanzi titles/artists!
    const hanLinesSet = new Set<string>();
    for (const c of pool) {
      const hT = extractHanRuns(c.title);
      const hA = extractHanRuns(c.artist);
      if (hT) hanLinesSet.add(hT);
      if (hA) hanLinesSet.add(hA);
    }
    const hanList = Array.from(hanLinesSet).slice(0, 40);
    const zhLookup = new Map<string, { vi: string; py: string }>();
    if (hanList.length > 0) {
      const info = await this.translateZhInfo(hanList.join('\n'));
      const viLines = info.translated ? info.translated.split(/\r?\n/) : [];
      const pyLines = info.romanized ? info.romanized.split(/\r?\n/) : [];
      if (viLines.length === hanList.length || pyLines.length === hanList.length) {
        hanList.forEach((h, i) => {
          zhLookup.set(h, {
            vi: viLines[i]?.trim() ?? '',
            py: pyLines[i]?.trim() ?? '',
          });
        });
      }
    }

    const expandCandidateForms = (s: string): { primary: string[]; gloss: string[] } => {
      const primary = extractParts(s);
      const gloss: string[] = [];
      const h = extractHanRuns(s);
      const z = h ? zhLookup.get(h) : undefined;
      if (z?.py) primary.push(z.py);
      if (z?.vi) gloss.push(z.vi);
      return {
        primary: Array.from(new Set(primary)),
        gloss: Array.from(new Set(gloss)),
      };
    };

    const queryTargets = queryParts.length > 0 ? queryParts : inputTitles;
    const inputHasHan = hasHan(rawTitle) || hasHan(rawArtist) || hasHan(rawQuery);
    const inputLooksVi =
      !inputHasHan && (isVietnameseText(rawTitle) || isVietnameseText(rawArtist) || isVietnameseText(rawQuery));

    const scored = pool.map((c) => {
      const tForms = expandCandidateForms(c.title);
      const aForms = expandCandidateForms(c.artist);
      const cTitleForms = tForms.primary;
      const cArtistForms = aForms.primary;
      const cCombinedForms = Array.from(new Set([...cTitleForms, ...cArtistForms]));

      const scoreWithGloss = (inputs: string[], primary: string[], gloss: string[]) => {
        const pScore = scoreFieldMatch(inputs, primary);
        const gScore = scoreGlossMatch(inputs, gloss);
        return { score: Math.max(pScore, gScore), glossOnly: gScore > pScore && pScore < 45 };
      };

      let titleScore = 0;
      let artistScore = 0;
      let titleFromGlossOnly = false;

      if (inputTitles.length > 0 && inputArtists.length > 0) {
        // Normal direction: title -> cTitle, artist -> cArtist
        const dirT = scoreWithGloss(inputTitles, cTitleForms, tForms.gloss);
        const dirA = scoreWithGloss(inputArtists, cArtistForms, aForms.gloss);
        // Swapped direction (for filenames formatted "Artist - Title" like "Qi Long - A Ba A Ma")
        const swapT = scoreWithGloss(inputArtists, cTitleForms, tForms.gloss);
        const swapA = scoreWithGloss(inputTitles, cArtistForms, aForms.gloss);

        if (swapT.score + swapA.score > dirT.score + dirA.score + 10) {
          titleScore = swapT.score;
          artistScore = swapA.score;
          titleFromGlossOnly = swapT.glossOnly;
        } else {
          titleScore = dirT.score;
          artistScore = dirA.score;
          titleFromGlossOnly = dirT.glossOnly;
        }
      } else {
        // Single query input: match title against query AND extract remaining artist affinity
        const singleT = scoreWithGloss(queryTargets, cTitleForms, tForms.gloss);
        const singleA = scoreWithGloss(queryTargets, cArtistForms, aForms.gloss);
        titleScore = singleT.score;
        artistScore = singleA.score;
        titleFromGlossOnly = singleT.glossOnly;
      }

      // Bonus for matching combined query tokens across candidate native + Pinyin forms (never loose Vi glosses)
      const combinedForms: string[] = [`${c.title} ${c.artist}`];
      for (const tf of cTitleForms.slice(0, 3)) {
        for (const af of cArtistForms.slice(0, 3)) {
          combinedForms.push(`${tf} ${af}`);
          combinedForms.push(`${af} ${tf}`);
        }
      }
      const combinedScore = scoreFieldMatch(queryTargets, [
        ...combinedForms,
        ...cCombinedForms,
      ]);

      // Quality tie-breaker: official iTunes metadata wins ties; never prefer Hanzi over pure non-Hanzi when input is Vietnamese
      const scriptBonus = inputHasHan
        ? (hasHan(c.title) ? 3 : 0)
        : inputLooksVi
          ? (!hasHan(c.title) && !hasHan(c.artist) ? 4 : 0)
          : 0;
      const sourceBonus =
        (c.origin === 'itunes' ? 8 : 0) +
        (c.artUrl ? 3 : 0) +
        (c.album && c.album !== 'NhacCuaTui' ? 2 : 0) +
        scriptBonus;

      const totalScore =
        titleScore * 1.35 + artistScore * 1.15 + combinedScore * 0.55 + sourceBonus;
      return {
        item: c,
        titleScore,
        artistScore,
        combinedScore,
        totalScore,
        cTitleForms,
        cArtistForms,
        titleFromGlossOnly,
      };
    });

    scored.sort((a, b) => b.totalScore - a.totalScore);
    const top = scored[0];

    // Strict relevance decision: NEVER blindly overwrite fields with unrelated top results!
    const hasArtistConstraint = inputArtists.length > 0;
    const glossGuardOk =
      !top.titleFromGlossOnly ||
      (!hasArtistConstraint ? top.titleScore >= 86 : top.artistScore >= 50 && top.titleScore >= 68);
    const isHigh =
      glossGuardOk &&
      ((top.titleScore >= 65 && (!hasArtistConstraint || top.artistScore >= 45)) ||
        (top.titleScore >= 95 && (!hasArtistConstraint || top.artistScore >= 25)) ||
        (top.titleScore >= 55 && top.artistScore >= 75) ||
        (top.combinedScore >= 75 &&
          (!hasArtistConstraint || top.artistScore >= 40) &&
          (top.titleScore >= 30 || top.artistScore >= 40)));
    const isMedium =
      !isHigh &&
      (!top.titleFromGlossOnly || top.artistScore >= 45) &&
      ((top.titleScore >= 45 && top.artistScore >= 35) ||
        (top.artistScore >= 75 && top.titleScore >= 35) ||
        (top.titleScore >= 58 && !hasArtistConstraint) ||
        (top.combinedScore >= 60 &&
          (!hasArtistConstraint || top.artistScore >= 30) &&
          (top.titleScore >= 25 || top.artistScore >= 30)));

    const confidence: 'high' | 'medium' | 'none' = isHigh ? 'high' : isMedium ? 'medium' : 'none';
    let best: CandidateItem | null = confidence !== 'none' ? { ...top.item } : null;

    // Collect Hanzi hints & enrich official iTunes album/600x600 art ONLY from strictly matching candidates
    let hanTitleHint = best && hasHan(best.title) ? extractHanRuns(best.title) : '';
    let hanArtistHint = best && hasHan(best.artist) ? extractHanRuns(best.artist) : '';
    const bestIsPureLatinItunes =
      Boolean(best) &&
      best!.origin === 'itunes' &&
      !inputHasHan &&
      !hasHan(best!.title) &&
      !hasHan(best!.artist);

    if (best) {
      const refArtists = Array.from(
        new Set([...(best.artist ? [best.artist] : []), ...inputArtists].filter(Boolean))
      );
      for (const s of scored.slice(0, 12)) {
        const sameSongTitle =
          (hanTitleHint && extractHanRuns(s.item.title) === hanTitleHint) ||
          scoreFieldMatch([best.title, ...(hanTitleHint ? [hanTitleHint] : [])], s.cTitleForms) >= 75;
        if (!sameSongTitle && s.titleScore < 60) continue;

        const artistMatches =
          refArtists.length === 0 ||
          scoreFieldMatch(refArtists, s.cArtistForms) >= 60 ||
          s.artistScore >= 55;
        if (!artistMatches) continue;

        if (!bestIsPureLatinItunes) {
          if (!hanTitleHint && hasHan(s.item.title) && !s.titleFromGlossOnly) {
            hanTitleHint = extractHanRuns(s.item.title);
          }
          if (!hanArtistHint && hasHan(s.item.artist)) {
            hanArtistHint = extractHanRuns(s.item.artist);
          }
        }
        if (s.item.origin === 'itunes') {
          if ((!best.album || best.album === 'NhacCuaTui') && s.item.album) {
            best.album = s.item.album;
          }
          if ((!best.artUrl || best.origin === 'online') && s.item.artUrl) {
            best.artUrl = s.item.artUrl;
            best.thumbUrl = s.item.thumbUrl || s.item.artUrl;
          }
        }
      }
    }

    const bestHasHan = Boolean(best && (hasHan(best.title) || hasHan(best.artist)));
    const verifiedChinese =
      inputHasHan ||
      (confidence === 'high' &&
        (bestHasHan || Boolean(hanTitleHint)) &&
        !bestIsPureLatinItunes &&
        (!top.titleFromGlossOnly || top.artistScore >= 60) &&
        (!hasArtistConstraint || top.artistScore >= 45));

    // Only keep relevant or at least partially related candidates; put best matches first
    const filteredCandidates = scored
      .filter((s) => s.titleScore >= 25 || s.artistScore >= 45 || s.combinedScore >= 35)
      .slice(0, 12)
      .map(({ item }) => ({
        title: item.title,
        artist: item.artist,
        album: item.album,
        artUrl: item.artUrl,
        thumbUrl: item.thumbUrl,
      }));

    return {
      best: best
        ? {
            title: best.title,
            artist: best.artist,
            album: best.album,
            artUrl: best.artUrl,
            thumbUrl: best.thumbUrl,
          }
        : null,
      confidence,
      candidates:
        filteredCandidates.length > 0
          ? filteredCandidates
          : scored.slice(0, 8).map(({ item }) => ({
              title: item.title,
              artist: item.artist,
              album: item.album,
              artUrl: item.artUrl,
              thumbUrl: item.thumbUrl,
            })),
      hanTitleHint: hanTitleHint || undefined,
      hanArtistHint: hanArtistHint || undefined,
      verifiedChinese,
    };
  },

  async smartSearchTracks(q: string, hintTitle?: string, hintArtist?: string): Promise<TrackSearchResult[]> {
    const outcome = await this.suggestForTrack({
      query: q,
      title: hintTitle,
      artist: hintArtist,
    });
    return outcome.candidates;
  },

  async searchLoose(q: string): Promise<TrackSearchResult[]> {
    return this.smartSearchTracks(q);
  },

  async lyrics(title: string, artist: string, album: string, durationSec: number): Promise<LyricResult | null> {
    try {
      if (isNative()) {
        const tSplit = splitViCnTag(title);
        const aSplit = splitViCnTag(artist);
        const cleanTitle =
          tSplit.cn ||
          title.replace(/\s*\([^)]*\)/g, '').replace(/\s*\[[^\]]*\]/g, '').trim() ||
          title;
        const cleanArtist =
          aSplit.cn ||
          artist.replace(/\s*\([^)]*\)/g, '').replace(/\s*\[[^\]]*\]/g, '').trim() ||
          artist;

        const queries: Array<[string, string]> = [[cleanTitle, cleanArtist]];
        if (tSplit.cn && aSplit.vi && aSplit.vi !== cleanArtist) {
          queries.push([tSplit.cn, '']);
        } else if (hasHan(cleanTitle) && cleanArtist && !hasHan(cleanArtist)) {
          queries.push([cleanTitle, '']);
        }
        if (tSplit.vi && tSplit.cn && tSplit.vi !== cleanTitle) {
          queries.push([tSplit.vi, cleanArtist]);
        }

        let plainFallback: LyricResult | null = null;
        for (const [qt, qa] of queries) {
          if (qa) {
            const params = new URLSearchParams({
              track_name: qt,
              artist_name: qa,
              ...(album ? { album_name: album } : {}),
              ...(durationSec > 0 ? { duration: String(Math.round(durationSec)) } : {}),
            });
            const direct = await fetch(`https://lrclib.net/api/get?${params.toString()}`);
            if (direct.ok) {
              const item = (await direct.json()) as { syncedLyrics?: string; plainLyrics?: string };
              if (item.syncedLyrics?.trim()) {
                return { text: item.syncedLyrics.trim(), synced: true, source: 'LRCLIB' };
              }
              if (!plainFallback && item.plainLyrics?.trim()) {
                plainFallback = { text: item.plainLyrics.trim(), synced: false, source: 'LRCLIB' };
              }
            }
          }
          const searchParams = new URLSearchParams({
            q: `${qt} ${qa}`.trim(),
          });
          const sr = await fetch(`https://lrclib.net/api/search?${searchParams.toString()}`);
          if (sr.ok) {
            const arr = (await sr.json()) as Array<{ syncedLyrics?: string; plainLyrics?: string }>;
            const synced = arr.find((x) => x.syncedLyrics?.trim());
            if (synced?.syncedLyrics) {
              return { text: synced.syncedLyrics.trim(), synced: true, source: 'LRCLIB' };
            }
            const plain = arr.find((x) => x.plainLyrics?.trim());
            if (!plainFallback && plain?.plainLyrics) {
              plainFallback = { text: plain.plainLyrics.trim(), synced: false, source: 'LRCLIB' };
            }
          }
        }
        return plainFallback;
      }

      const tryServerLrclib = async (qt: string, qa: string): Promise<LyricResult | null> => {
        const params = new URLSearchParams({
          title: qt,
          artist: qa,
          album,
          duration: String(Math.round(durationSec)),
        });
        const res = await fetch(`/api/lrclib?${params.toString()}`);
        if (!res.ok) return null;
        const data = (await res.json()) as { lyric?: LyricResult | null };
        return data.lyric ?? null;
      };

      const tSplit = splitViCnTag(title);
      const aSplit = splitViCnTag(artist);
      const primaryT = tSplit.cn || title;
      const primaryA = aSplit.cn || artist;
      let res = await tryServerLrclib(primaryT, primaryA);
      if (res?.synced) return res;

      if (hasHan(primaryT) && primaryA && !hasHan(primaryA)) {
        const alt = await tryServerLrclib(primaryT, '');
        if (alt && (alt.synced || !res)) res = alt;
        if (res?.synced) return res;
      }
      if (tSplit.vi && tSplit.cn) {
        const alt2 = await tryServerLrclib(tSplit.vi, aSplit.vi || artist);
        if (alt2 && (alt2.synced || !res)) res = alt2;
      }
      return res;
    } catch {
      return null;
    }
  },

  async lyricsWeb(title: string, artist: string): Promise<{ lyric: LyricResult | null; notes: string }> {
    if (isNative()) {
      return { lyric: null, notes: '' };
    }
    try {
      const params = new URLSearchParams({ title, artist });
      const res = await fetch(`/api/lyricsweb?${params.toString()}`);
      if (!res.ok) return { lyric: null, notes: '' };
      const data = (await res.json()) as { lyric?: LyricResult | null; notes?: string };
      return { lyric: data.lyric ?? null, notes: data.notes ?? '' };
    } catch {
      return { lyric: null, notes: '' };
    }
  },

  async lyricsAll(
    title: string,
    artist: string,
    album: string,
    durationSec: number,
    webSrcEnabled: boolean
  ): Promise<LyricResult | null> {
    const r = await this.lyrics(title, artist, album, durationSec);
    if (r && r.synced) return r;
    if (!webSrcEnabled) return r;
    const tSplit = splitViCnTag(title);
    const aSplit = splitViCnTag(artist);
    const web = await this.lyricsWeb(tSplit.cn || title, aSplit.cn || artist);
    return web.lyric ?? r;
  },

  async fetchImageBytes(url: string): Promise<Uint8Array | null> {
    try {
      const target =
        url.startsWith('data:') || url.startsWith('blob:') || isNative()
          ? url
          : `/api/image?url=${encodeURIComponent(url)}`;
      const res = await fetch(target);
      if (!res.ok) return null;
      const buf = await res.arrayBuffer();
      return new Uint8Array(buf);
    } catch {
      return null;
    }
  },

  async annotateDeepSeek(text: string, apiKey: string): Promise<{ result: string | null; message: string }> {
    const { items: src } = extractSourceLyricLines(text);
    const hanIdx = src
      .map((item, idx) => (hasHan(item.text) ? idx : -1))
      .filter((idx) => idx >= 0);

    if (hanIdx.length === 0) {
      return { result: null, message: 'Không có chữ Hán trong lời' };
    }
    if (lyricsAlreadyTranslated(text)) {
      return { result: null, message: 'Lời đã có phiên âm và bản dịch tiếng Việt' };
    }

    const py = new Map<number, string>();
    const vi = new Map<number, string>();

    for (let start = 0; start < hanIdx.length; start += 40) {
      const chunk = hanIdx.slice(start, start + 40);
      const payloadLines = chunk.map((i) => src[i].text);
      try {
        if (isNative()) {
          if (!apiKey.trim()) {
            return {
              result: null,
              message: 'Chưa nhập DeepSeek API key trong Cài đặt (bạn có thể dùng nút Dịch lời Miễn phí bên cạnh)',
            };
          }
          const sys =
            'Bạn là chuyên gia dịch lời bài hát tiếng Trung sang tiếng Việt. ' +
            'Trả về JSON {"items":[{"pinyin":"...","vi":"..."}]} giữ nguyên thứ tự và số lượng phần tử. ' +
            'Bản dịch tiếng Việt mượt mà, giàu chất thơ và đúng ngữ cảnh bài hát.';
          const prompt =
            'Với mỗi dòng lời bài hát tiếng Trung được đánh số dưới đây, trả về {"items":[{"pinyin":"...","vi":"..."}]}:\n' +
            payloadLines.map((l, idx) => `${idx + 1}. ${l}`).join('\n');
          const res = await fetch('https://api.deepseek.com/chat/completions', {
            method: 'POST',
            headers: {
              'Content-Type': 'application/json',
              Authorization: `Bearer ${apiKey.trim()}`,
            },
            body: JSON.stringify({
              model: 'deepseek-chat',
              temperature: 0.9,
              messages: [
                { role: 'system', content: sys },
                { role: 'user', content: prompt },
              ],
              response_format: { type: 'json_object' },
            }),
          });
          if (!res.ok) {
            const detail =
              res.status === 401
                ? ' (API key không hợp lệ)'
                : res.status === 402
                  ? ' (tài khoản API hết số dư — hãy dùng nút Dịch lời Miễn phí bên cạnh)'
                  : res.status === 429
                    ? ' (gửi quá nhanh, thử lại sau)'
                    : '';
            return { result: null, message: `DeepSeek: HTTP ${res.status}${detail}` };
          }
          const json = (await res.json()) as {
            choices?: Array<{ message?: { content?: string } }>;
          };
          const raw = json.choices?.[0]?.message?.content ?? '{}';
          const parsedBody = JSON.parse(raw) as { items?: Array<{ pinyin?: string; vi?: string }> };
          const items = parsedBody.items ?? [];
          chunk.forEach((idx, k) => {
            py.set(idx, items[k]?.pinyin?.trim() || src[idx].existingPy || zhToPinyinLine(src[idx].text));
            vi.set(idx, polishViLyricLine(items[k]?.vi ?? '', src[idx].text));
          });
        } else {
          const res = await fetch('/api/deepseek', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ key: apiKey.trim(), lines: payloadLines }),
          });
          const data = (await res.json()) as {
            error?: string;
            lines?: Array<{ pinyin: string; vi: string }>;
          };
          if (!res.ok || !data.lines) {
            return { result: null, message: data.error || `DeepSeek: HTTP ${res.status}` };
          }
          chunk.forEach((idx, k) => {
            py.set(idx, data.lines![k]?.pinyin?.trim() || src[idx].existingPy || zhToPinyinLine(src[idx].text));
            vi.set(idx, polishViLyricLine(data.lines![k]?.vi ?? '', src[idx].text));
          });
        }
      } catch (err) {
        return {
          result: null,
          message: `DeepSeek: lỗi ${err instanceof Error ? err.message : 'kết nối'}`,
        };
      }
    }

    const out: string[] = [];
    src.forEach((p, i) => {
      const prefix = formatTimePrefix(p.timeMs);
      out.push(`${prefix}${p.text}`);
      if (py.has(i) || vi.has(i)) {
        const pLine = (py.get(i) || p.existingPy || zhToPinyinLine(p.text)).trim();
        const vLine = (vi.get(i) || p.existingVi || '').trim();
        if (pLine) out.push(`${prefix}${pLine}`);
        if (vLine) out.push(`${prefix}${vLine}`);
      } else if (p.existingPy || p.existingVi) {
        if (p.existingPy) out.push(`${prefix}${p.existingPy}`);
        if (p.existingVi) out.push(`${prefix}${p.existingVi}`);
      }
    });

    return {
      result: out.join('\n').trimEnd(),
      message: 'Đã thêm phiên âm và bản dịch (DeepSeek)',
    };
  },

  async translateZhToVi(text: string): Promise<string> {
    const info = await this.translateZhInfo(text);
    return info.translated;
  },

  async localizeZhTrackMeta(
    rawTitle: string,
    rawArtist: string,
    preferredViTitle?: string,
    preferredViArtist?: string
  ): Promise<{
    isChinese: boolean;
    tagTitle: string;
    tagArtist: string;
    fileTitle: string;
    fileArtist: string;
  }> {
    const isCorrupt = (v: string) =>
      /[\uFFFD\u2200-\u27BF\uE000-\uF8FF\u0000-\u001F\u007F-\u009F]/.test(v);
    const safeTitle = isCorrupt(rawTitle) ? '' : rawTitle;
    const safeArtist = isCorrupt(rawArtist) ? '' : rawArtist;
    const tSplit = splitViCnTag(safeTitle);
    const aSplit = splitViCnTag(safeArtist);
    const isChinese = hasHan(safeTitle) || hasHan(safeArtist);
    if (!isChinese) {
      const cleanT = toTitleCaseWords(safeTitle);
      const cleanA = toTitleCaseWords(safeArtist);
      return {
        isChinese: false,
        tagTitle: cleanT,
        tagArtist: cleanA,
        fileTitle: cleanT,
        fileArtist: cleanA,
      };
    }

    const cnTitle = tSplit.cn || (hasHan(tSplit.vi) ? tSplit.vi : '');
    const cnArtist = aSplit.cn || (hasHan(aSplit.vi) ? aSplit.vi : '');

    let viTitle =
      (tSplit.vi && !hasHan(tSplit.vi) ? tSplit.vi : '') ||
      (preferredViTitle && isVietnameseText(preferredViTitle) && !hasHan(preferredViTitle)
        ? preferredViTitle
        : '');
    let viArtist =
      (aSplit.vi && !hasHan(aSplit.vi) ? aSplit.vi : '') ||
      (preferredViArtist && isVietnameseText(preferredViArtist) && !hasHan(preferredViArtist)
        ? preferredViArtist
        : '');

    if (!viTitle && cnTitle) {
      viTitle = (await this.translateZhToVi(cnTitle)) || cnTitle;
    }
    if (!viArtist && cnArtist) {
      viArtist = (await this.translateZhToVi(cnArtist)) || cnArtist;
    }

    const stripAliasParen = (v: string) => {
      const m = v.match(/^(.+?)\s*\(([^()]+)\)\s*$/);
      if (m && isVietnameseText(m[1]) && !hasHan(m[2]) && !/(remix|live|cover|ver|feat|ft|ost)/i.test(m[2])) {
        return m[1].trim();
      }
      return v;
    };

    const fileTitle = toTitleCaseWords(viTitle || rawTitle.trim());
    const fileArtist = toTitleCaseWords(stripAliasParen(viArtist || rawArtist.trim()));
    const tagTitle = cnTitle ? formatViWithCnTag(fileTitle, cnTitle) : fileTitle;
    const tagArtist = cnArtist ? formatViWithCnTag(fileArtist, cnArtist) : fileArtist;

    return {
      isChinese: true,
      tagTitle,
      tagArtist,
      fileTitle,
      fileArtist,
    };
  },

  async annotateFreeZhToVi(text: string): Promise<{ result: string | null; message: string }> {
    const { items: src } = extractSourceLyricLines(text);
    const hanIdx = src
      .map((item, idx) => (hasHan(item.text) ? idx : -1))
      .filter((idx) => idx >= 0);

    if (hanIdx.length === 0) {
      return { result: null, message: 'Không có chữ Hán trong lời' };
    }

    // Translate in cohesive 8-line stanzas so pronouns and poetic mood stay consistent across lines
    const viMap = new Map<number, string>();
    for (let start = 0; start < hanIdx.length; start += 8) {
      const chunk = hanIdx.slice(start, start + 8);
      const joined = chunk.map((idx) => src[idx].text).join('\n');
      const translatedBlock = await this.translateZhToVi(joined);
      const split = translatedBlock ? translatedBlock.split(/\r?\n/) : [];
      if (split.length === chunk.length) {
        chunk.forEach((idx, k) => {
          const lineVi = polishViLyricLine(split[k] ?? '', src[idx].text);
          if (lineVi && lineVi !== src[idx].text) viMap.set(idx, lineVi);
        });
      } else {
        // Retry in pairs of 2 for context, falling back cleanly per line
        for (let p = 0; p < chunk.length; p += 2) {
          const pair = chunk.slice(p, p + 2);
          if (pair.length === 2) {
            const pairBlock = await this.translateZhToVi(`${src[pair[0]].text}\n${src[pair[1]].text}`);
            const pairSplit = pairBlock ? pairBlock.split(/\r?\n/) : [];
            if (pairSplit.length === 2) {
              pair.forEach((idx, k) => {
                const lineVi = polishViLyricLine(pairSplit[k] ?? '', src[idx].text);
                if (lineVi && lineVi !== src[idx].text) viMap.set(idx, lineVi);
              });
              continue;
            }
          }
          await Promise.all(
            pair.map(async (idx) => {
              const rawVi = (await this.translateZhToVi(src[idx].text)).trim();
              const lineVi = polishViLyricLine(rawVi, src[idx].text);
              if (lineVi && lineVi !== src[idx].text) viMap.set(idx, lineVi);
            })
          );
        }
      }
    }

    if (viMap.size === 0) {
      return { result: null, message: 'Không dịch được lời tiếng Trung lúc này' };
    }

    const out: string[] = [];
    src.forEach((p, i) => {
      const prefix = formatTimePrefix(p.timeMs);
      out.push(`${prefix}${p.text}`);
      const isHanLine = hasHan(p.text);
      const pyLine = isHanLine ? (p.existingPy || zhToPinyinLine(p.text)).trim() : '';
      const vLine = (viMap.get(i) || p.existingVi || '').trim();
      if (pyLine) out.push(`${prefix}${pyLine}`);
      if (vLine) out.push(`${prefix}${vLine}`);
    });

    return {
      result: out.join('\n').trimEnd(),
      message: 'Đã thêm Pinyin và bản dịch tiếng Việt mượt mà (miễn phí)',
    };
  },
};

