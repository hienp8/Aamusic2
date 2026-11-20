import React, { useRef } from 'react';
import { useMusic } from '../context/MusicContext';
import { Pill, ScreenHeader, Section, SoftBtn, CheckRow } from './UiPrimitives';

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
      className="relative h-[210px] w-8 mx-auto touch-none select-none cursor-pointer"
    >
      {/* Track background */}
      <div
        className="absolute left-1/2 -translate-x-1/2 w-[6px] rounded-full bg-[#2A303C]"
        style={{ top: 14, bottom: 14 }}
      />
      {/* Active fill from bottom */}
      <div
        className="absolute left-1/2 -translate-x-1/2 w-[6px] rounded-full bg-[#FF7A18]"
        style={{
          bottom: 14,
          height: `calc((100% - 28px) * ${frac})`,
        }}
      />
      {/* Zero line */}
      <div
        className="absolute left-1/2 -translate-x-1/2 w-8 h-[1px] bg-white/35 pointer-events-none"
        style={{ top: `calc(14px + (100% - 28px) * ${1 - zeroFrac})` }}
      />
      {/* Thumb */}
      <div
        className="absolute left-1/2 -translate-x-1/2 -translate-y-1/2 w-6 h-6 rounded-full bg-white shadow-md pointer-events-none"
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
        <span className="text-white">{label}</span>
        <span className="text-[#FF7A18] font-mono-num">{valueText}</span>
      </div>
      <input
        type="range"
        min={min}
        max={max}
        value={Math.max(min, Math.min(max, value))}
        onChange={(e) => onChange(Number(e.target.value))}
        style={{
          background: `linear-gradient(to right, #FF7A18 ${pct}%, #1E2430 ${pct}%)`,
        }}
        className="w-full aa-slider h-1 rounded-full"
      />
    </div>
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
  } = useMusic();

  return (
    <div className="w-full h-full flex flex-col max-w-5xl mx-auto">
      <ScreenHeader
        title="Âm thanh"
        onBack={() => setScreen(0)}
        trailing={
          <label className="relative inline-flex items-center cursor-pointer">
            <input
              type="checkbox"
              checked={eqState.enabled}
              onChange={(e) => setEqEnabled(e.target.checked)}
              className="sr-only peer"
            />
            <div className="w-12 h-7 bg-[#1E2430] rounded-full peer peer-checked:bg-[#FF7A18] transition-colors after:content-[''] after:absolute after:top-0.5 after:left-0.5 after:bg-white after:rounded-full after:h-6 after:w-6 after:transition-all peer-checked:after:translate-x-5" />
          </label>
        }
      />

      <div className="flex-1 overflow-y-auto px-4 py-2 flex flex-col gap-3.5 pb-10">
        <Section title="Equalizer 10 dải">
          <div className="flex items-center gap-2 overflow-x-auto no-scrollbar pb-1">
            {eqInfo.presets.map((name, i) => (
              <Pill key={name} text={name} selected={false} onClick={() => useEqPreset(i)} />
            ))}
          </div>

          <div className="w-full grid grid-cols-10 gap-0.5 pt-2">
            {eqInfo.freqsHz.map((hz, b) => {
              const lv = eqState.bands[b] ?? 0;
              return (
                <div key={hz} className="flex flex-col items-center">
                  <span className="text-[10px] text-[#FF7A18] font-mono-num">
                    {Math.round(lv / 100)}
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
            <SoftBtn onClick={resetEqBands}>Đặt lại về 0</SoftBtn>
          </div>
        </Section>

        <Section title="Bass booster">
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

        <Section title="Nâng cao">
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
          <p className="text-xs text-[#8B93A1] leading-relaxed">
            Tiền khuếch đại, cân bằng 10 dải, mở rộng stereo và limiter xử lý trực tiếp trên luồng âm thanh Web Audio; đài Radio online phát trực tiếp không qua bộ lọc CORS để giữ ổn định.
          </p>
        </Section>
      </div>
    </div>
  );
};
