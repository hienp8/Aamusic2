import type { EqSettingsData } from './db';

export const EQ_FREQS = [31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000] as const;

export const EQ_PRESETS: Array<{ name: string; gainsDb: number[] }> = [
  { name: 'Phẳng', gainsDb: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0] },
  { name: 'Bass mạnh', gainsDb: [6, 5, 4, 2, 0, 0, 0, 0, 0, 0] },
  { name: 'Treble', gainsDb: [0, 0, 0, 0, 0, 1, 2, 4, 5, 6] },
  { name: 'Giọng hát', gainsDb: [-2, -2, -1, 1, 3, 4, 3, 1, 0, -1] },
  { name: 'Rock', gainsDb: [5, 4, 3, 1, -1, -1, 1, 3, 4, 5] },
  { name: 'Pop', gainsDb: [-1, 1, 3, 4, 3, 0, -1, -1, 1, 2] },
  { name: 'Jazz', gainsDb: [3, 2, 1, 2, -1, -1, 0, 1, 2, 3] },
  { name: 'Cổ điển', gainsDb: [4, 3, 2, 1, 0, 0, 0, 1, 2, 3] },
  { name: 'Điện tử', gainsDb: [5, 4, 1, 0, -2, 2, 1, 1, 4, 5] },
];

export class WebAudioEngine {
  private localAudio: HTMLAudioElement;
  private streamAudio: HTMLAudioElement;
  private usingStream = false;

  private ctx: AudioContext | null = null;
  private preampNode: GainNode | null = null;
  private eqNodes: BiquadFilterNode[] = [];
  private bassNode: BiquadFilterNode | null = null;
  private splitter: ChannelSplitterNode | null = null;
  private merger: ChannelMergerNode | null = null;
  private crossL: GainNode | null = null;
  private crossR: GainNode | null = null;
  private directL: GainNode | null = null;
  private directR: GainNode | null = null;
  private loudNode: GainNode | null = null;
  private limiterNode: DynamicsCompressorNode | null = null;

  private currentUrl: string | null = null;
  private isStreamSource = false;
  private lastEq: EqSettingsData | null = null;
  private allowSeek = true;
  private loadGen = 0;
  private bypassWebAudioForLocal = false;
  private stallTimer: ReturnType<typeof setTimeout> | null = null;

  public onTimeUpdate?: (posMs: number, durMs: number) => void;
  public onEnded?: () => void;
  public onPlayState?: (playing: boolean) => void;
  public onError?: () => void;

  private clearStallTimer() {
    if (this.stallTimer !== null) {
      clearTimeout(this.stallTimer);
      this.stallTimer = null;
    }
  }

  private armStallTimer(gen: number, el: HTMLAudioElement) {
    this.clearStallTimer();
    this.stallTimer = setTimeout(() => {
      this.stallTimer = null;
      if (gen !== this.loadGen) return;
      if (!el.src || el.paused || el.ended) return;
      if (el.readyState < 3 && el.currentTime === 0) {
        this.onError?.();
      }
    }, 10000);
  }

  constructor() {
    this.localAudio = new Audio();
    this.localAudio.crossOrigin = 'anonymous';
    this.localAudio.preload = 'auto';

    this.streamAudio = new Audio();
    this.streamAudio.preload = 'metadata';

    const wireEvents = (el: HTMLAudioElement, isStream: boolean) => {
      el.addEventListener('timeupdate', () => {
        if (this.usingStream !== isStream) return;
        this.clearStallTimer();
        const dur = Number.isFinite(el.duration) && el.duration > 0 ? Math.round(el.duration * 1000) : 0;
        this.onTimeUpdate?.(Math.round(el.currentTime * 1000), dur);
      });
      el.addEventListener('loadedmetadata', () => {
        if (this.usingStream !== isStream) return;
        const dur = Number.isFinite(el.duration) && el.duration > 0 ? Math.round(el.duration * 1000) : 0;
        this.onTimeUpdate?.(Math.round(el.currentTime * 1000), dur);
      });
      el.addEventListener('canplay', () => {
        if (this.usingStream !== isStream) return;
        this.clearStallTimer();
      });
      el.addEventListener('playing', () => {
        if (this.usingStream !== isStream) return;
        this.clearStallTimer();
        this.onPlayState?.(true);
      });
      el.addEventListener('ended', () => {
        if (this.usingStream !== isStream) return;
        this.clearStallTimer();
        this.onEnded?.();
      });
      el.addEventListener('play', () => {
        if (this.usingStream !== isStream) return;
        this.onPlayState?.(true);
      });
      el.addEventListener('pause', () => {
        if (this.usingStream !== isStream) return;
        this.clearStallTimer();
        this.onPlayState?.(false);
      });
      el.addEventListener('error', () => {
        if (this.usingStream !== isStream) return;
        this.clearStallTimer();
        if (!el.src) return;
        this.onError?.();
      });
    };

    wireEvents(this.localAudio, false);
    wireEvents(this.streamAudio, true);
  }

  public setLocalDirectFallback(on: boolean) {
    this.bypassWebAudioForLocal = on;
  }

  private async ensureAudioGraph() {
    if (this.ctx) {
      if (this.ctx.state === 'suspended') {
        await this.ctx.resume().catch(() => {});
      }
      return;
    }
    const AudioCtx = window.AudioContext || (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
    if (!AudioCtx) return;

    const ctx = new AudioCtx();
    const src = ctx.createMediaElementSource(this.localAudio);

    const preamp = ctx.createGain();
    const eqNodes = EQ_FREQS.map((freq, idx) => {
      const f = ctx.createBiquadFilter();
      f.type = idx === 0 ? 'lowshelf' : idx === EQ_FREQS.length - 1 ? 'highshelf' : 'peaking';
      f.frequency.value = freq;
      f.Q.value = 1.4;
      f.gain.value = 0;
      return f;
    });

    const bass = ctx.createBiquadFilter();
    bass.type = 'lowshelf';
    bass.frequency.value = 85;
    bass.gain.value = 0;

    // Stereo virtualizer via cross-channel widening matrix
    const splitter = ctx.createChannelSplitter(2);
    const merger = ctx.createChannelMerger(2);
    const directL = ctx.createGain();
    const directR = ctx.createGain();
    const crossL = ctx.createGain();
    const crossR = ctx.createGain();
    directL.gain.value = 1;
    directR.gain.value = 1;
    crossL.gain.value = 0;
    crossR.gain.value = 0;

    const loud = ctx.createGain();
    const limiter = ctx.createDynamicsCompressor();
    limiter.threshold.value = -1.5;
    limiter.knee.value = 1;
    limiter.ratio.value = 20;
    limiter.attack.value = 0.002;
    limiter.release.value = 0.08;

    src.connect(preamp);
    let tail: AudioNode = preamp;
    for (const node of eqNodes) {
      tail.connect(node);
      tail = node;
    }
    tail.connect(bass);
    bass.connect(splitter);

    splitter.connect(directL, 0);
    splitter.connect(crossL, 1);
    splitter.connect(directR, 1);
    splitter.connect(crossR, 0);

    directL.connect(merger, 0, 0);
    crossL.connect(merger, 0, 0);
    directR.connect(merger, 0, 1);
    crossR.connect(merger, 0, 1);

    merger.connect(loud);
    loud.connect(limiter);
    limiter.connect(ctx.destination);

    this.ctx = ctx;
    this.preampNode = preamp;
    this.eqNodes = eqNodes;
    this.bassNode = bass;
    this.splitter = splitter;
    this.merger = merger;
    this.directL = directL;
    this.directR = directR;
    this.crossL = crossL;
    this.crossR = crossR;
    this.loudNode = loud;
    this.limiterNode = limiter;

    if (this.lastEq) this.applyEq(this.lastEq);
    if (ctx.state === 'suspended') {
      await ctx.resume().catch(() => {});
    }
  }

  private hasActiveEq(eq: EqSettingsData | null): boolean {
    if (!eq) return false;
    const anyBand = eq.enabled && eq.bands.some((b) => Math.abs(b) > 0);
    return (
      anyBand ||
      eq.bassStrength > 0 ||
      eq.virtStrength > 0 ||
      eq.loudGain !== 0 ||
      eq.preamp !== 0
    );
  }

  public applyEq(eq: EqSettingsData) {
    this.lastEq = eq;
    if (!this.ctx) return;

    const now = this.ctx.currentTime;
    const maxPosDb = eq.enabled
      ? Math.max(0, ...eq.bands.map((b) => b / 100))
      : 0;
    const preampDb = eq.preamp / 100 - maxPosDb * 0.5;
    if (this.preampNode) {
      this.preampNode.gain.setTargetAtTime(Math.pow(10, preampDb / 20), now, 0.015);
    }

    this.eqNodes.forEach((node, idx) => {
      const db = eq.enabled ? (eq.bands[idx] ?? 0) / 100 : 0;
      node.gain.setTargetAtTime(db, now, 0.015);
    });

    if (this.bassNode) {
      const bassDb = (eq.bassStrength / 1000) * 12;
      this.bassNode.gain.setTargetAtTime(bassDb, now, 0.015);
    }

    if (this.directL && this.directR && this.crossL && this.crossR) {
      const w = (eq.virtStrength / 1000) * 0.45;
      this.directL.gain.setTargetAtTime(1 + w, now, 0.015);
      this.directR.gain.setTargetAtTime(1 + w, now, 0.015);
      this.crossL.gain.setTargetAtTime(-w, now, 0.015);
      this.crossR.gain.setTargetAtTime(-w, now, 0.015);
    }

    if (this.loudNode) {
      const loudDb = eq.loudGain / 100;
      this.loudNode.gain.setTargetAtTime(Math.pow(10, loudDb / 20), now, 0.015);
    }

    if (this.limiterNode) {
      this.limiterNode.ratio.setTargetAtTime(eq.limiterOn ? 20 : 1, now, 0.015);
      this.limiterNode.threshold.setTargetAtTime(eq.limiterOn ? -1.5 : 0, now, 0.015);
    }
  }

  public async loadSource(url: string, isStream: boolean, startPosMs = 0, autoPlay = false, allowSeek = !isStream) {
    const gen = ++this.loadGen;
    this.clearStallTimer();
    this.localAudio.pause();
    this.streamAudio.pause();
    if (this.currentUrl && this.currentUrl.startsWith('blob:') && this.currentUrl !== url) {
      URL.revokeObjectURL(this.currentUrl);
    }
    this.currentUrl = url;
    this.isStreamSource = isStream;
    this.allowSeek = allowSeek;

    // Only build WebAudio AudioContext when actually playing with an active EQ/effect (never on cold preloads without user gesture)
    const wantWebAudio =
      !isStream &&
      !this.bypassWebAudioForLocal &&
      (Boolean(this.ctx) || (autoPlay && this.hasActiveEq(this.lastEq)));

    if (wantWebAudio) {
      try {
        await this.ensureAudioGraph();
      } catch {
        this.bypassWebAudioForLocal = true;
      }
      if (gen !== this.loadGen) return;
      if (this.ctx && this.ctx.state === 'suspended' && !autoPlay) {
        // Suspended AudioContext without user gesture: use direct HTMLAudioElement until user taps play
      }
    }

    const activeUseStream =
      isStream ||
      this.bypassWebAudioForLocal ||
      !wantWebAudio ||
      Boolean(this.ctx && this.ctx.state === 'suspended' && !autoPlay);
    this.usingStream = activeUseStream;
    const target = activeUseStream ? this.streamAudio : this.localAudio;
    const other = activeUseStream ? this.localAudio : this.streamAudio;
    if (other.src) {
      other.removeAttribute('src');
      other.load();
    }

    target.preload = allowSeek ? 'auto' : 'none';
    target.src = url;
    if (allowSeek && startPosMs > 0) {
      const onLoaded = () => {
        if (gen === this.loadGen && Number.isFinite(target.duration) && target.duration > 0) {
          const targetSec = startPosMs / 1000;
          target.currentTime =
            targetSec >= target.duration - 1.5
              ? 0
              : Math.max(0, Math.min(targetSec, target.duration - 0.5));
        }
        target.removeEventListener('loadedmetadata', onLoaded);
      };
      target.addEventListener('loadedmetadata', onLoaded);
    }
    if (autoPlay) {
      this.armStallTimer(gen, target);
      try {
        await target.play();
        if (!activeUseStream && this.ctx && this.ctx.state === 'suspended') {
          await this.ctx.resume().catch(() => {});
          if (gen === this.loadGen && this.ctx.state === 'suspended') {
            // AudioContext refused to resume (autoplay lock) — switch to direct streamAudio so audio is audible
            const pos = target.currentTime || 0;
            this.bypassWebAudioForLocal = true;
            this.usingStream = true;
            this.localAudio.pause();
            this.localAudio.removeAttribute('src');
            this.streamAudio.preload = allowSeek ? 'auto' : 'none';
            this.streamAudio.src = url;
            if (pos > 0) this.streamAudio.currentTime = pos;
            await this.streamAudio.play();
          }
        }
      } catch (err) {
        if (gen !== this.loadGen) return;
        this.clearStallTimer();
        const name = err instanceof Error ? err.name : '';
        if (name === 'AbortError') return;
        if (!activeUseStream && !this.bypassWebAudioForLocal && (name === 'NotAllowedError' || name === 'NotSupportedError')) {
          this.bypassWebAudioForLocal = true;
          this.usingStream = true;
          this.localAudio.pause();
          this.localAudio.removeAttribute('src');
          this.streamAudio.preload = allowSeek ? 'auto' : 'none';
          this.streamAudio.src = url;
          this.armStallTimer(gen, this.streamAudio);
          try {
            await this.streamAudio.play();
            return;
          } catch (retryErr) {
            if (gen !== this.loadGen) return;
            this.clearStallTimer();
            const rName = retryErr instanceof Error ? retryErr.name : '';
            if (rName === 'AbortError') return;
          }
        }
        this.onPlayState?.(false);
        this.onError?.();
      }
    }
  }

  public async play() {
    const gen = this.loadGen;
    // If user enabled EQ while paused on direct streamAudio, upgrade local track to localAudio + AudioContext inside user gesture
    if (
      this.usingStream &&
      !this.isStreamSource &&
      !this.bypassWebAudioForLocal &&
      this.currentUrl &&
      this.hasActiveEq(this.lastEq)
    ) {
      // Only upgrade local blob/file or loopback localhost URLs when EQ is actively enabled
      try {
        const pos = this.streamAudio.currentTime || 0;
        this.streamAudio.pause();
        this.streamAudio.removeAttribute('src');
        this.usingStream = false;
        this.localAudio.preload = this.allowSeek ? 'auto' : 'none';
        this.localAudio.src = this.currentUrl;
        if (pos > 0) this.localAudio.currentTime = pos;
        await this.ensureAudioGraph();
      } catch {
        this.bypassWebAudioForLocal = true;
        this.usingStream = true;
        this.streamAudio.src = this.currentUrl;
      }
    }

    const target = this.usingStream ? this.streamAudio : this.localAudio;
    if (!this.usingStream && this.ctx && this.ctx.state === 'suspended') {
      await this.ctx.resume().catch(() => {});
    }
    if (target.src) {
      this.armStallTimer(gen, target);
      try {
        await target.play();
        if (!this.usingStream && this.ctx && this.ctx.state === 'suspended') {
          await this.ctx.resume().catch(() => {});
          if (gen === this.loadGen && this.ctx.state === 'suspended' && this.currentUrl) {
            const pos = target.currentTime || 0;
            this.bypassWebAudioForLocal = true;
            this.usingStream = true;
            this.localAudio.pause();
            this.localAudio.removeAttribute('src');
            this.streamAudio.preload = this.allowSeek ? 'auto' : 'none';
            this.streamAudio.src = this.currentUrl;
            if (pos > 0) this.streamAudio.currentTime = pos;
            await this.streamAudio.play();
          }
        }
      } catch (err) {
        if (gen !== this.loadGen) return;
        this.clearStallTimer();
        const name = err instanceof Error ? err.name : '';
        if (name === 'AbortError') return;
        if (!this.usingStream && this.currentUrl) {
          this.bypassWebAudioForLocal = true;
          this.usingStream = true;
          const pos = target.currentTime || 0;
          this.localAudio.pause();
          this.localAudio.removeAttribute('src');
          this.streamAudio.src = this.currentUrl;
          if (pos > 0) this.streamAudio.currentTime = pos;
          this.armStallTimer(gen, this.streamAudio);
          try {
            await this.streamAudio.play();
            return;
          } catch (retryErr) {
            if (gen !== this.loadGen) return;
            this.clearStallTimer();
            const rName = retryErr instanceof Error ? retryErr.name : '';
            if (rName === 'AbortError') return;
          }
        }
        this.onPlayState?.(false);
        this.onError?.();
      }
    }
  }

  public pause() {
    this.clearStallTimer();
    this.localAudio.pause();
    this.streamAudio.pause();
  }

  public stop() {
    this.clearStallTimer();
    this.pause();
    this.localAudio.currentTime = 0;
    this.streamAudio.currentTime = 0;
  }

  public seekTo(posMs: number) {
    if (!this.allowSeek) return;
    const el = this.usingStream ? this.streamAudio : this.localAudio;
    if (Number.isFinite(el.duration) && el.duration > 0) {
      el.currentTime = Math.max(0, Math.min(posMs / 1000, el.duration));
    }
  }

  public get positionMs(): number {
    const el = this.usingStream ? this.streamAudio : this.localAudio;
    return Math.round(el.currentTime * 1000);
  }

  public get isPlaying(): boolean {
    const el = this.usingStream ? this.streamAudio : this.localAudio;
    return !el.paused && !el.ended;
  }

  public dispose() {
    this.loadGen++;
    this.stop();
    this.localAudio.removeAttribute('src');
    this.streamAudio.removeAttribute('src');
    if (this.currentUrl?.startsWith('blob:')) {
      URL.revokeObjectURL(this.currentUrl);
    }
    this.currentUrl = null;
    if (this.ctx) {
      void this.ctx.close();
      this.ctx = null;
    }
  }
}
