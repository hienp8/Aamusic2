import React, { useRef } from 'react';
import { AudioWaveform, RotateCcw, Sliders, Volume2 } from 'lucide-react';
import { useMusic } from '../context/MusicContext';
import { CheckRow, Pill, ScreenHeader, Section, SoftBtn } from './UiPrimitives';

const VSlider: React.FC<{
  value: number;
  min: number;
  max: number;
  onChange: (val: number) => void;
}> = ({ value, min, max, onChange }) => {
  const trackRef = useRef<HTMLDivElement>(null);

  const calcFromClientY = (clientY: number) => {
    const rect = trackRef.current?.getBoundingClientRect();
    if (!rect || rect.height <= 0) return;
    const pad = 14;
    const usable = Math.max(1, rect.height - 2 * pad);
    const f = 1 - Math.max(0, Math.min(1, (clientY - rect.top - pad) / usable));
    onChange(Math.round(min + f * (max - min)));
  };

  const frac = Math.max(0, Math.min(1, (value - min) / (max - min)));
  const zeroFrac = Math.max(0, Math.min(1, (0 - min) / (max - min)));

  return (
    <div
      ref={trackRef}
      onPointerDown={(e) => {
        e.currentTarget.setPointerCapture(e.pointerId);
        calcFromClientY(e.clientY);
      }}
      onPointerMove={(e) => {
        if (e.buttons > 0) calcFromClientY(e.clientY);
      }}
      className="relative h-[200px] w-8 mx-auto touch-none select-none cursor-pointer"
    >
      <div
        className="absolute left-1/2 -translate-x-1/2 w-[5px] rounded-full bg-white/[0.08]"
        style={{ top: 14, bottom: 14 }}
      />
      <div
        className="absolute left-1/2 -translate-x-1/2 w-[5px] rounded-full"
        style={{
          bottom: 14,
          height: `calc((100% - 28px) * ${frac})`,
          background: 'linear-gradient(180deg, #FF3D81 0%, #FF7A18 100%)',
        }}
      />
      <div
        className="absolute left-1/2 -translate-x-1/2 w-6 h-[1px] bg-white/30 pointer-events-none"
        style={{ top: `calc(14px + (100% - 28px) * ${1 - zeroFrac})` }}
      />
      <div
        className="absolute left-1/2 -translate-x-1/2 -translate-y-1/2 w-5 h-5 rounded-full bg-white border-2 border-[#FF7A18] shadow-md pointer-events-none"
        style={{ top: `calc(14px + (100% - 28px) * ${1 - frac})` }}
      />
    </div>
  );
};

const LabeledSlider: React.FC<{
  label: string;
  valueText: string;
  value: number;
  min: number;
  max: number;
  onChange: (val: number) => void;
}> = ({ label, valueText, value, min, max, onChange }) => {
  const pct = Math.max(0, Math.min(100, ((value - min) / (max - min)) * 100));
  return (
    <div className="w-full flex flex-col gap-1.5">
      <div className="flex items-center justify-between text-[13px]">
        <span className="text-white/95">{label}</span>
        <span className="text-[#FF7A18] font-mono-num font-medium">{valueText}</span>
      </div>
      <input
        type="range"
        min={min}
        max={max}
        value={Math.max(min, Math.min(max, value))}
        onChange={(e) => onChange(Number(e.target.value))}
        style={{
          background: `linear-gradient(to right, #FF7A18 ${pct}%, rgba(255,255,255,0.12) ${pct}%)`,
        }}
        className="w-full aa-slider h-1.5 rounded-full"
      />
    </div>
  );
};

const EqCurveSvg: React.FC<{ bands: number[]; min: number; max: number; enabled: boolean }> = ({
  bands,
  min,
  max,
  enabled,
}) => {
  const width = 400;
  const height = 56;
  const pts = bands.map((lv, i) => {
    const x = (i / Math.max(1, bands.length - 1)) * (width - 24) + 12;
    const norm = (lv - min) / (max - min);
    const y = height - 8 - norm * (height - 16);
    return `${x},${y}`;
  });
  const d = pts.length > 0 ? `M ${pts.join(' L ')}` : '';
  return (
    <svg viewBox={`0 0 ${width} ${height}`} className="w-full h-14 overflow-visible">
      <line x1="0" y1={height / 2} x2={width} y2={height / 2} stroke="rgba(255,255,255,0.08)" strokeDasharray="4 4" />
      <path
        d={d}
        fill="none"
        stroke={enabled ? '#FF7A18' : '#8B93A1'}
        strokeWidth="2.5"
        strokeLinecap="round"
        strokeLinejoin="round"
        opacity={enabled ? 0.95 : 0.4}
      />
    </svg>
  );
};

export const EqScreen: React.FC = () => {
  const {
    eqInfo,
    eqState,
    setScreen,
    setEqEnabled,
    setEqBand,
    useEqPreset,
    resetEqBands,
    setBassStrength,
    setPreamp,
    setVirtualizer,
    setLoudness,
    setLimiter,
    topChromeCollapsed,
    handleListScroll,
  } = useMusic();

  return (
    <div className="w-full h-full flex flex-col max-w-6xl mx-auto">
      <ScreenHeader
        title="Âm thanh"
        onBack={() => setScreen(0)}
        collapsed={topChromeCollapsed}
        trailing={
          <label className="inline-flex items-center gap-2.5 cursor-pointer">
            <span className="text-xs font-medium text-[#8B93A1]">
              {eqState.enabled ? 'Đang bật' : 'Đã tắt'}
            </span>
            <input
              type="checkbox"
              checked={eqState.enabled}
              onChange={(e) => setEqEnabled(e.target.checked)}
              className="sr-only peer"
            />
            <div className="relative w-12 h-7 bg-white/[0.1] border border-white/[0.1] rounded-full peer peer-checked:bg-[#FF7A18] transition-colors after:content-[''] after:absolute after:top-0.5 after:left-0.5 after:bg-white after:rounded-full after:h-[22px] after:w-[22px] after:transition-all peer-checked:after:translate-x-5" />
          </label>
        }
      />

      <div
        onScroll={(e) => handleListScroll(e.currentTarget)}
        className="flex-1 overflow-y-auto px-4 py-2 flex flex-col gap-4 pb-10"
      >
        <Section title="Equalizer 10 dải" icon={<Sliders size={18} />}>
          <div className="flex items-center gap-2 overflow-x-auto no-scrollbar pb-1">
            {eqInfo.presets.map((name, i) => (
              <Pill key={name} text={name} selected={false} onClick={() => useEqPreset(i)} />
            ))}
          </div>

          <EqCurveSvg
            bands={eqState.bands}
            min={eqInfo.min}
            max={eqInfo.max}
            enabled={eqState.enabled}
          />

          <div className="w-full grid grid-cols-10 gap-0.5 pt-1">
            {eqInfo.freqsHz.map((hz, b) => {
              const lv = eqState.bands[b] ?? 0;
              return (
                <div key={hz} className="flex flex-col items-center">
                  <span className="text-[10px] text-[#FF7A18] font-mono-num">
                    {lv > 0 ? `+${Math.round(lv / 100)}` : Math.round(lv / 100)}
                  </span>
                  <VSlider
                    value={lv}
                    min={eqInfo.min}
                    max={eqInfo.max}
                    onChange={(v) => setEqBand(b, v)}
                  />
                  <span className="text-[10px] text-[#8B93A1] font-mono-num">
                    {hz >= 1000 ? `${hz / 1000}k` : String(hz)}
                  </span>
                </div>
              );
            })}
          </div>

          <div className="pt-1">
            <SoftBtn onClick={resetEqBands}>
              <RotateCcw size={14} />
              <span>Đặt lại về 0</span>
            </SoftBtn>
          </div>
        </Section>

        <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
          <Section title="Bass booster" icon={<AudioWaveform size={18} />}>
            <LabeledSlider
              label="Mức bass"
              valueText={`${Math.round(eqState.bassStrength / 10)}%`}
              value={eqState.bassStrength}
              min={0}
              max={1000}
              onChange={setBassStrength}
            />
            <p className="text-xs text-[#8B93A1]">
              Tăng dải trầm qua bộ lọc low-shelf Web Audio theo thời gian thực.
            </p>
          </Section>

          <Section title="Nâng cao" icon={<Volume2 size={18} />}>
            <LabeledSlider
              label="Tiền khuếch đại (preamp)"
              valueText={`${eqState.preamp >= 0 ? '+' : ''}${(eqState.preamp / 100).toFixed(1)} dB`}
              value={eqState.preamp}
              min={-1200}
              max={1200}
              onChange={setPreamp}
            />
            <CheckRow
              text="Chống vỡ tiếng (limiter)"
              checked={eqState.limiterOn}
              onChange={setLimiter}
            />
            <LabeledSlider
              label="Âm trường (mở rộng stereo)"
              valueText={`${Math.round(eqState.virtStrength / 10)}%`}
              value={eqState.virtStrength}
              min={0}
              max={1000}
              onChange={setVirtualizer}
            />
            <LabeledSlider
              label="Tăng âm lượng"
              valueText={`+${(eqState.loudGain / 100).toFixed(1)} dB`}
              value={eqState.loudGain}
              min={0}
              max={1200}
              onChange={setLoudness}
            />
          </Section>
        </div>
      </div>
    </div>
  );
};
