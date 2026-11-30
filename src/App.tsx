import React from 'react';
import { Disc3, Globe, Library, Settings, Sliders } from 'lucide-react';
import { MusicProvider, useMusic } from './context/MusicContext';
import {
  DeleteConfirmDialog,
  LockLyricsModal,
  NewPlaylistDialog,
  PlaylistPickerModal,
} from './components/Dialogs';
import { EqScreen } from './components/EqScreen';
import { LibraryScreen } from './components/LibraryScreen';
import { NowPlayingScreen } from './components/NowPlayingScreen';
import { OnlineMusicPanel } from './components/OnlineMusicPanel';
import { QueueScreen } from './components/QueueScreen';
import { ScanScreen } from './components/ScanScreen';
import { SettingsScreen } from './components/SettingsScreen';
import { TagEditorModal } from './components/TagEditorModal';
import { AppBrandIcon, MiniPlayer, PlayingBars, ScreenHeader } from './components/UiPrimitives';
import type { ScreenId } from './types';

const NAV_ITEMS: Array<{
  index: ScreenId;
  label: string;
  mobileLabel: string;
  icon: React.FC<{ size?: number; className?: string }>;
}> = [
  { index: 0, label: 'Đang phát', mobileLabel: 'Phát', icon: Disc3 },
  { index: 1, label: 'Thư viện', mobileLabel: 'Thư viện', icon: Library },
  { index: 2, label: 'Âm thanh', mobileLabel: 'EQ', icon: Sliders },
  { index: 5, label: 'Online', mobileLabel: 'Online', icon: Globe },
  { index: 3, label: 'Cài đặt', mobileLabel: 'Cài đặt', icon: Settings },
];

const AppShell: React.FC = () => {
  const { screen, setScreen, dominantTint, current, isPlaying, topChromeCollapsed } = useMusic();

  return (
    <div
      className="w-full h-[100dvh] overflow-hidden flex flex-col text-white"
      style={{
        background: `radial-gradient(circle at 50% -10%, ${dominantTint} 0%, #090B10 62%)`,
      }}
    >
      {/* Unified Responsive Top Navigation Bar (auto-hides on mobile when scrolling lists down) */}
      <header
        className={`w-full shrink-0 border-b bg-[#090B10]/70 backdrop-blur-xl z-20 overflow-hidden transition-all duration-200 ${
          topChromeCollapsed
            ? 'max-h-0 opacity-0 border-transparent pointer-events-none md:max-h-16 md:opacity-100 md:border-white/[0.07] md:pointer-events-auto'
            : 'max-h-16 opacity-100 border-white/[0.07]'
        }`}
      >
        <div className="w-full max-w-6xl mx-auto h-13 sm:h-14 px-4 flex items-center justify-between gap-4">
          {/* Left: Brand */}
          <button
            type="button"
            onClick={() => setScreen(0)}
            className="flex items-center gap-2.5 shrink-0 cursor-pointer group"
          >
            <AppBrandIcon size={30} />
            <span className="text-[15px] font-bold tracking-tight text-white whitespace-nowrap">
              Amusic
            </span>
          </button>

          {/* Center: Desktop Primary Navigation */}
          <nav className="hidden md:flex items-center gap-1" aria-label="Điều hướng chính">
            {NAV_ITEMS.map(({ index, label, icon: Icon }) => {
              const active = screen === index || (index === 0 && screen === 4);
              return (
                <button
                  key={index}
                  type="button"
                  onClick={() => setScreen(index)}
                  className={`relative inline-flex items-center gap-2 px-3.5 py-2 rounded-xl text-[13px] font-medium whitespace-nowrap transition-colors cursor-pointer ${
                    active
                      ? 'text-white bg-white/[0.08]'
                      : 'text-[#8B93A1] hover:text-white hover:bg-white/[0.04]'
                  }`}
                >
                  <Icon size={15} className={active ? 'text-[#FF7A18]' : ''} />
                  <span>{label}</span>
                  {index === 0 && current && isPlaying && (
                    <PlayingBars />
                  )}
                  {active && (
                    <span className="absolute left-3 right-3 -bottom-[9px] h-[2px] rounded-full bg-gradient-to-r from-[#FF7A18] to-[#FF3D81]" />
                  )}
                </button>
              );
            })}
          </nav>

          {/* Right spacer for balanced layout */}
          <div className="hidden md:block w-8 shrink-0" />
        </div>
      </header>

      {/* Active Screen Viewport */}
      <main className="flex-1 min-h-0 flex flex-col overflow-hidden">
        {screen === 0 && <NowPlayingScreen />}
        {screen === 1 && <LibraryScreen />}
        {screen === 2 && <EqScreen />}
        {screen === 3 && <SettingsScreen />}
        {screen === 4 && <QueueScreen />}
        {screen === 5 && (
          <div className="w-full h-full flex flex-col max-w-6xl mx-auto">
            <ScreenHeader
              title="Nhạc Online"
              onBack={() => setScreen(0)}
              collapsed={topChromeCollapsed}
            />
            <OnlineMusicPanel />
          </div>
        )}
      </main>

      {/* Persistent Mini Player on all non-player screens when a track is loaded */}
      {screen !== 0 && <MiniPlayer />}

      {/* Mobile Bottom Navigation Bar (in-flow so it never overlaps screen controls) */}
      <nav
        className="md:hidden shrink-0 h-[56px] z-30 bg-[#0D1017]/95 backdrop-blur-xl border-t border-white/[0.08] flex items-center justify-around px-1"
        aria-label="Điều hướng di động"
      >
        {NAV_ITEMS.map(({ index, mobileLabel, icon: Icon }) => {
          const active = screen === index || (index === 0 && screen === 4);
          return (
            <button
              key={index}
              type="button"
              onClick={() => setScreen(index)}
              className={`relative flex-1 h-full flex flex-col items-center justify-center gap-0.5 cursor-pointer transition-colors ${
                active ? 'text-[#FF7A18]' : 'text-[#8B93A1]'
              }`}
            >
              <Icon size={18} />
              <span className="text-[10px] font-medium whitespace-nowrap">{mobileLabel}</span>
              {active && (
                <span className="absolute top-0 left-1/4 right-1/4 h-[2px] rounded-full bg-gradient-to-r from-[#FF7A18] to-[#FF3D81]" />
              )}
            </button>
          );
        })}
      </nav>

      <ScanScreen />
      <TagEditorModal />
      <PlaylistPickerModal />
      <NewPlaylistDialog />
      <DeleteConfirmDialog />
      <LockLyricsModal />
    </div>
  );
};

export function App() {
  return (
    <MusicProvider>
      <AppShell />
    </MusicProvider>
  );
}

export default App;
