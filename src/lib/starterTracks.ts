import { dbStore, prefsStore } from './db';

const DEMO_IDS = new Set(['S:1', 'S:2', 'S:3']);
const DEMO_PATHS = new Set([
  '/Music/AA Studio - Dem Do Thi.wav',
  '/Music/Lin Feng - Yue Guang Xia De Gong Lu.wav',
  '/Download/03_Track_Demo_Chua_Co_Tag.wav',
]);

export async function cleanupDemoTracks(): Promise<void> {
  try {
    const existing = await dbStore.getAllSongs();
    const demoSongs = existing.filter(
      (s) => s.isStarter === true || DEMO_IDS.has(s.id) || DEMO_PATHS.has(s.path)
    );
    if (demoSongs.length > 0) {
      const demoIdList = demoSongs.map((s) => s.id);
      const removeSet = new Set(demoIdList);
      await dbStore.deleteSongsBatch(demoIdList);

      const lists = prefsStore.getLists();
      const nextPlaylists: Record<string, string[]> = {};
      for (const [k, v] of Object.entries(lists.playlists)) {
        nextPlaylists[k] = v.filter((id) => !removeSet.has(id));
      }
      prefsStore.saveLists({
        ...lists,
        favorites: lists.favorites.filter((id) => !removeSet.has(id)),
        playlists: nextPlaylists,
        hidden: lists.hidden.filter((id) => !removeSet.has(id)),
      });

      const pb = prefsStore.getPlayback();
      prefsStore.savePlayback({
        ...pb,
        queueIds: pb.queueIds.filter((id) => !removeSet.has(id)),
        lastId: removeSet.has(pb.lastId) ? '' : pb.lastId,
      });

      const scan = prefsStore.getScan();
      if (scan.states.length > 0 || scan.proposals.length > 0) {
        prefsStore.saveScan(
          scan.states.filter((st) => !removeSet.has(st.id) && !DEMO_PATHS.has(st.path)),
          scan.proposals.filter((p) => !removeSet.has(p.songId))
        );
      }
    }
    await dbStore.setKv('starter_seeded_v1', true);
  } catch {
    // ignore cleanup failure
  }
}
