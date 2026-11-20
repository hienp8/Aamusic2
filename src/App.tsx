import React from 'react';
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
import { QueueScreen } from './components/QueueScreen';
import { ScanScreen } from './components/ScanScreen';
import { SettingsScreen } from './components/SettingsScreen';
import { TagEditorModal } from './components/TagEditorModal';

const AppShell: React.FC = () => {
  const { screen, dominantTint } = useMusic();

  return (
    <div
      className="w-full h-screen overflow-hidden flex flex-col text-white"
      style={{
        background: `linear-gradient(180deg, ${dominantTint} 0%, #0B0D12 100%)`,
      }}
    >
      {screen === 0 && <NowPlayingScreen />}
      {screen === 1 && <LibraryScreen />}
      {screen === 2 && <EqScreen />}
      {screen === 3 && <SettingsScreen />}
      {screen === 4 && <QueueScreen />}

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
