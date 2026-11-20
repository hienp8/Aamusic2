import type { Song } from '../types';
import { dbStore } from './db';

function encodeWavPcm16(samples: Float32Array, sampleRate: number): Blob {
  const buffer = new ArrayBuffer(44 + samples.length * 2);
  const view = new DataView(buffer);
  const writeStr = (off: number, s: string) => {
    for (let i = 0; i < s.length; i++) view.setUint8(off + i, s.charCodeAt(i));
  };
  writeStr(0, 'RIFF');
  view.setUint32(4, 36 + samples.length * 2, true);
  writeStr(8, 'WAVE');
  writeStr(12, 'fmt ');
  view.setUint32(16, 16, true);
  view.setUint16(20, 1, true);
  view.setUint16(22, 1, true);
  view.setUint32(24, sampleRate, true);
  view.setUint32(28, sampleRate * 2, true);
  view.setUint16(32, 2, true);
  view.setUint16(34, 16, true);
  writeStr(36, 'data');
  view.setUint32(40, samples.length * 2, true);

  let off = 44;
  for (let i = 0; i < samples.length; i++) {
    const clamped = Math.max(-1, Math.min(1, samples[i]));
    view.setInt16(off, clamped < 0 ? clamped * 0x8000 : clamped * 0x7fff, true);
    off += 2;
  }
  return new Blob([buffer], { type: 'audio/wav' });
}

function synthTrack(chords: number[][], durationSec: number, tempoBpm: number): Blob {
  const sr = 22050;
  const total = Math.floor(sr * durationSec);
  const buf = new Float32Array(total);
  const beatSec = 60 / tempoBpm;

  for (let i = 0; i < total; i++) {
    const t = i / sr;
    const beatIdx = Math.floor(t / (beatSec * 2));
    const chord = chords[beatIdx % chords.length];
    const localBeatT = (t % (beatSec * 2)) / (beatSec * 2);
    const env = Math.sin(Math.PI * Math.min(1, localBeatT * 1.15)) * 0.4 + 0.6;

    let sample = 0;
    for (let k = 0; k < chord.length; k++) {
      const f = chord[k];
      sample += Math.sin(2 * Math.PI * f * t) * (k === 0 ? 0.36 : 0.22);
      sample += Math.sin(2 * Math.PI * f * 2 * t) * 0.06;
    }
    // Gentle sub-bass pulse
    const pulseEnv = Math.exp(-((t % beatSec) * 6));
    sample += Math.sin(2 * Math.PI * (chord[0] * 0.5) * t) * 0.28 * pulseEnv;

    const fadeIn = Math.min(1, t / 0.8);
    const fadeOut = Math.min(1, (durationSec - t) / 1.2);
    buf[i] = sample * 0.35 * env * fadeIn * fadeOut;
  }
  return encodeWavPcm16(buf, sr);
}

function renderCoverArt(
  title: string,
  subtitle: string,
  c1: string,
  c2: string,
  accent: string
): Promise<Blob> {
  return new Promise((resolve) => {
    const canvas = document.createElement('canvas');
    canvas.width = 512;
    canvas.height = 512;
    const ctx = canvas.getContext('2d')!;
    const grad = ctx.createLinearGradient(0, 0, 512, 512);
    grad.addColorStop(0, c1);
    grad.addColorStop(1, c2);
    ctx.fillStyle = grad;
    ctx.fillRect(0, 0, 512, 512);

    // Subtle geometric ring motif
    ctx.strokeStyle = accent;
    ctx.lineWidth = 6;
    ctx.globalAlpha = 0.35;
    ctx.beginPath();
    ctx.arc(256, 224, 138, 0, Math.PI * 2);
    ctx.stroke();

    ctx.lineWidth = 2;
    ctx.globalAlpha = 0.2;
    ctx.beginPath();
    ctx.arc(256, 224, 174, 0, Math.PI * 2);
    ctx.stroke();

    ctx.globalAlpha = 1;
    ctx.fillStyle = '#FFFFFF';
    ctx.textAlign = 'center';
    ctx.font = 'bold 110px sans-serif';
    ctx.fillText('♪', 256, 258);

    ctx.font = 'bold 28px sans-serif';
    ctx.fillText(title, 256, 412);
    ctx.fillStyle = 'rgba(255,255,255,0.72)';
    ctx.font = '20px sans-serif';
    ctx.fillText(subtitle, 256, 448);

    canvas.toBlob((b) => resolve(b ?? new Blob()), 'image/jpeg', 0.92);
  });
}

export async function ensureStarterLibrary(): Promise<void> {
  const seeded = await dbStore.getKv<boolean>('starter_seeded_v1');
  if (seeded) return;

  const existing = await dbStore.getAllSongs();
  if (existing.length > 0) {
    await dbStore.setKv('starter_seeded_v1', true);
    return;
  }

  const tracks: Array<{
    song: Song;
    chords: number[][];
    tempo: number;
    lyrics: string;
    coverColors: [string, string, string] | null;
  }> = [
    {
      song: {
        id: 'S:1',
        title: 'Đêm Đô Thị (Night Drive)',
        artist: 'AA Studio',
        album: 'HUD Sessions',
        durationMs: 36000,
        path: '/Music/AA Studio - Dem Do Thi.wav',
        hasLocalBlob: true,
        mtime: Date.now(),
        isStarter: true,
      },
      chords: [
        [220.0, 261.63, 329.63, 392.0],
        [174.61, 220.0, 261.63, 349.23],
        [196.0, 246.94, 293.66, 392.0],
        [164.81, 196.0, 246.94, 329.63],
      ],
      tempo: 92,
      lyrics: [
        '[00:00.50]Đèn đường lướt qua khung kính xe đêm',
        '[00:05.20]Nhịp âm thanh ấm vang trong không gian riêng',
        '[00:10.40]Chạm vào bảng điều khiển ánh cam dịu êm',
        '[00:15.80]Từng dải tần số nâng niu từng giai điệu quen',
        '[00:21.50]Đường dài phía trước vẫn còn rất xa',
        '[00:27.00]Cùng bản nhạc này ta đi qua mọi cung đường',
        '[00:32.20]AA Music đồng hành trên từng chặng hành trình',
      ].join('\n'),
      coverColors: ['#1C1226', '#A8321A', '#FF7A18'],
    },
    {
      song: {
        id: 'S:2',
        title: '月光下的公路',
        artist: '林风 (Lin Feng)',
        album: 'Midnight Horizon',
        durationMs: 36000,
        path: '/Music/Lin Feng - Yue Guang Xia De Gong Lu.wav',
        hasLocalBlob: true,
        mtime: Date.now(),
        isStarter: true,
      },
      chords: [
        [196.0, 246.94, 293.66, 370.0],
        [164.81, 196.0, 246.94, 293.66],
        [220.0, 261.63, 329.63, 440.0],
        [146.83, 220.0, 293.66, 370.0],
      ],
      tempo: 84,
      lyrics: [
        '[00:00.80]月光洒在安静的高速公路',
        '[00:00.80]yuè guāng sǎ zài ān jìng de gāo sù gōng lù',
        '[00:00.80]Ánh trăng trải nhẹ trên con đường cao tốc yên bình',
        '[00:07.50]夜风吹过车窗带来远方的梦',
        '[00:07.50]yè fēng chuī guò chē chuāng dài lái yuǎn fāng de mèng',
        '[00:07.50]Gió đêm thổi qua cửa kính mang theo giấc mơ phương xa',
        '[00:14.80]耳机里的旋律陪我穿过黑夜',
        '[00:14.80]ěr jī lǐ de xuán lǜ péi wǒ chuān guò hēi yè',
        '[00:14.80]Giai điệu vang lên cùng tôi băng qua màn đêm',
        '[00:22.40]星辰在前方为我指引方向',
        '[00:22.40]xīng chén zài qián fāng wèi wǒ zhǐ yǐn fāng xiàng',
        '[00:22.40]Những vì sao phía trước soi lối dẫn đường',
        '[00:29.50]直到黎明微光温柔地亮起',
        '[00:29.50]zhí dào lí míng wēi guāng wēn róu de liàng qǐ',
        '[00:29.50]Cho tới khi ánh bình minh dịu dàng bừng sáng',
      ].join('\n'),
      coverColors: ['#0F1A36', '#6B1F5C', '#FF3D81'],
    },
    {
      song: {
        id: 'S:3',
        title: '03_Track_Demo_Chua_Co_Tag',
        artist: '',
        album: '',
        durationMs: 28000,
        path: '/Download/03_Track_Demo_Chua_Co_Tag.wav',
        hasLocalBlob: true,
        mtime: Date.now(),
        isStarter: true,
      },
      chords: [
        [261.63, 329.63, 392.0, 493.88],
        [220.0, 261.63, 329.63, 392.0],
        [174.61, 220.0, 261.63, 329.63],
        [196.0, 246.94, 293.66, 392.0],
      ],
      tempo: 100,
      lyrics: '',
      coverColors: null,
    },
  ];

  for (const t of tracks) {
    const wav = synthTrack(t.chords, t.song.durationMs / 1000, t.tempo);
    await dbStore.saveSong(t.song);
    await dbStore.saveAudioBlob(t.song.id, wav);
    if (t.lyrics) {
      await dbStore.saveLyricsText(t.song.id, t.lyrics);
    }
    if (t.coverColors) {
      const cover = await renderCoverArt(
        t.song.title.slice(0, 18),
        t.song.artist,
        t.coverColors[0],
        t.coverColors[1],
        t.coverColors[2]
      );
      await dbStore.saveCoverBlob(t.song.id, cover);
    }
  }

  await dbStore.setKv('starter_seeded_v1', true);
}
