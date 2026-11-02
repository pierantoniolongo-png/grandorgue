// Plays a MIDI file on the loaded organ: every part of the file goes to a
// manual or to the pedal; the registration stays in the hands of the player.
// License GPL-2.0 or later.
package org.organovirtuale.app;

import android.os.Process;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public final class MidiFilePlayer {
  private static MidiFilePlayer sInstance;

  public static synchronized MidiFilePlayer get() {
    if (sInstance == null) sInstance = new MidiFilePlayer();
    return sInstance;
  }

  /** A manual of the loaded organ */
  public static final class ManualInfo {
    public final int id;    // engine manual index
    public final int odf;   // 0 = pedal
    public final String label;
    final int firstNote;
    final int nKeys;

    ManualInfo(int id, int odf, String name, int firstNote, int nKeys) {
      this.id = id;
      this.odf = odf;
      this.label = (odf == 0 ? "Pedaliera" : "Manuale " + odf) + " (" + name + ")";
      this.firstNote = firstNote;
      this.nKeys = nKeys;
    }

    /** Moves a note by octaves into the compass of the manual */
    int fold(int key) {
      int k = key;

      if (nKeys >= 12) {
        while (k < firstNote) k += 12;
        while (k > firstNote + nKeys - 1) k -= 12;
      }
      return k;
    }
  }

  private MidiFile mSong;
  private String mOrganPath;
  private final List<ManualInfo> mManuals = new ArrayList<>();
  private int[] mAssign = new int[0]; // part -> index in mManuals, -1 = silent
  private int[][] mHeld = new int[0][128];

  private boolean mIsPlaying = false;
  private float mSpeed = 1.0f;
  private int mNext = 0;           // next note to play
  private double mAnchorUs = 0;    // song position at mAnchorNanos
  private long mAnchorNanos = 0;
  private Thread mThread;

  private MidiFilePlayer() {}

  public synchronized MidiFile song() {
    return mSong;
  }

  public synchronized boolean hasSong() {
    return mSong != null;
  }

  public synchronized boolean isPlaying() {
    return mIsPlaying;
  }

  public synchronized float speed() {
    return mSpeed;
  }

  public synchronized List<ManualInfo> manuals() {
    return new ArrayList<>(mManuals);
  }

  /** Index in manuals() of the manual playing a part, -1 = silent */
  public synchronized int assignment(int part) {
    return part < mAssign.length ? mAssign[part] : -1;
  }

  /** Reads the manuals of the loaded organ; a new organ resets the assignments */
  public synchronized void syncOrgan() {
    if (OrganState.isLoaded() && (mOrganPath == null || !mOrganPath.equals(OrganState.path) || mManuals.isEmpty())) {
      stopLocked();
      mOrganPath = OrganState.path;
      mManuals.clear();

      JSONArray manuals = OrganState.description.optJSONArray("manuals");

      for (int i = 0; manuals != null && i < manuals.length(); i++) {
        JSONObject m = manuals.optJSONObject(i);

        mManuals.add(new ManualInfo(m.optInt("id"), m.optInt("odf"), m.optString("name"), m.optInt("firstNote", 36), m.optInt("keys", 61)));
      }
      mHeld = new int[mManuals.size()][128];
      if (mSong != null) guessAssignments();
    }
  }

  public synchronized void setSong(MidiFile song) {
    stopLocked();
    mSong = song;
    syncOrgan();
    guessAssignments();
  }

  public synchronized void setAssignment(int part, int manualIndex) {
    if (part < mAssign.length) {
      boolean wasPlaying = mIsPlaying;

      releaseAll();
      mAssign[part] = manualIndex;
      if (wasPlaying) chase();
    }
  }

  private int manualByOdf(int odf) {
    int found = -1;

    for (int i = 0; i < mManuals.size(); i++)
      if (mManuals.get(i).odf == odf) found = i;
    return found;
  }

  private static boolean hasWord(String s, String... words) {
    boolean isFound = false;

    for (String w : words) isFound = isFound || (" " + s + " ").contains(" " + w + " ");
    return isFound;
  }

  /** Pedal for the bass part, the other parts on the manuals in order */
  private void guessAssignments() {
    int nParts = mSong == null ? 0 : mSong.parts.size();
    int pedal = manualByOdf(0);
    List<Integer> manuals = new ArrayList<>();
    int pedalPart = -1;

    mAssign = new int[nParts];
    Arrays.fill(mAssign, -1);
    if (nParts == 0 || mManuals.isEmpty()) return;
    for (int i = 0; i < mManuals.size(); i++)
      if (mManuals.get(i).odf != 0) manuals.add(i);
    manuals.sort((a, b) -> mManuals.get(a).odf - mManuals.get(b).odf);

    // the pedal: a part named so, otherwise the lowest part when there are several
    for (int p = 0; p < nParts && pedal >= 0; p++) {
      String n = mSong.parts.get(p).name.toLowerCase(Locale.ROOT);

      if (pedalPart < 0 && (n.contains("ped") || hasWord(n, "bass", "basso", "bassi")))
        pedalPart = p;
    }
    if (pedalPart < 0 && pedal >= 0 && nParts >= 2) {
      double lowest = 1000;

      for (int p = 0; p < nParts; p++) {
        double avg = mSong.parts.get(p).averageKey();

        if (avg < lowest) {
          lowest = avg;
          pedalPart = p;
        }
      }
      if (lowest > 55) pedalPart = -1;
    }
    if (pedalPart >= 0) mAssign[pedalPart] = pedal;

    int next = 0;

    for (int p = 0; p < nParts; p++) {
      if (p == pedalPart) continue;

      String n = mSong.parts.get(p).name.toLowerCase(Locale.ROOT).replaceAll("[^a-zà-ü0-9]+", " ");
      int byName = -1;

      if (hasWord(n, "ii", "2", "swell", "recit", "récit", "positiv", "positif", "oberwerk", "schwellwerk"))
        byName = manualByOdf(2);
      else if (hasWord(n, "iii", "3")) byName = manualByOdf(3);
      else if (hasWord(n, "i", "1", "great", "grand", "hauptwerk", "grand orgue"))
        byName = manualByOdf(1);
      if (byName >= 0) mAssign[p] = byName;
      else if (!manuals.isEmpty()) mAssign[p] = manuals.get(next++ % manuals.size());
      else mAssign[p] = pedal;
    }
  }

  public synchronized long positionUs() {
    return (long) currentUs();
  }

  private double currentUs() {
    return mIsPlaying ? mAnchorUs + (System.nanoTime() - mAnchorNanos) / 1000.0 * mSpeed : mAnchorUs;
  }

  public synchronized void play() {
    if (mSong != null && !mIsPlaying && OrganState.isLoaded()) {
      syncOrgan();
      if (mNext >= mSong.notes.size()) seekLocked(0);
      mAnchorNanos = System.nanoTime();
      mIsPlaying = true;
      chase();
      ensureThread();
      notifyAll();
    }
  }

  public synchronized void pause() {
    if (mIsPlaying) {
      mAnchorUs = currentUs();
      mIsPlaying = false;
      releaseAll();
      notifyAll();
    }
  }

  public synchronized void stop() {
    stopLocked();
  }

  private void stopLocked() {
    mIsPlaying = false;
    releaseAll();
    mAnchorUs = 0;
    mNext = 0;
    notifyAll();
  }

  public synchronized void seek(long us) {
    seekLocked(us);
  }

  private void seekLocked(long us) {
    if (mSong != null) {
      boolean wasPlaying = mIsPlaying;

      releaseAll();
      mAnchorUs = Math.max(0, Math.min(us, mSong.durationUs));
      mAnchorNanos = System.nanoTime();
      mNext = 0;
      while (mNext < mSong.notes.size() && mSong.notes.get(mNext).timeUs < mAnchorUs) mNext++;
      if (wasPlaying) chase();
      notifyAll();
    }
  }

  public synchronized void setSpeed(float speed) {
    mAnchorUs = currentUs();
    mAnchorNanos = System.nanoTime();
    mSpeed = Math.max(0.1f, Math.min(2.0f, speed));
    notifyAll();
  }

  /** Releases every sounding note (the held state is forgotten) */
  private void releaseAll() {
    for (int m = 0; m < mHeld.length; m++)
      for (int k = 0; k < 128; k++)
        if (mHeld[m][k] > 0) {
          NativeEngine.noteOn(mManuals.get(m).id, k, 0);
          mHeld[m][k] = 0;
        }
  }

  /** Presses the notes held at the current position (after a pause or a jump) */
  private void chase() {
    if (mSong != null) {
      for (int i = 0; i < mNext; i++) count(mSong.notes.get(i));
      for (int m = 0; m < mHeld.length; m++)
        for (int k = 0; k < 128; k++)
          if (mHeld[m][k] > 0) NativeEngine.noteOn(mManuals.get(m).id, k, 80);
    }
  }

  /** Updates the held notes; returns the manual and key to send, or null */
  private int[] count(MidiFile.Note n) {
    int[] send = null;
    int m = n.part < mAssign.length ? mAssign[n.part] : -1;

    if (m >= 0 && m < mManuals.size()) {
      int key = mManuals.get(m).fold(n.key);

      if (key >= 0 && key < 128) {
        if (n.velocity > 0) {
          if (mHeld[m][key]++ == 0) send = new int[] {m, key};
        } else if (mHeld[m][key] > 0 && --mHeld[m][key] == 0) send = new int[] {m, key};
      }
    }
    return send;
  }

  private void ensureThread() {
    if (mThread == null) {
      mThread = new Thread(this::loop, "midi-file-player");
      mThread.setDaemon(true);
      mThread.start();
    }
  }

  private void loop() {
    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
    synchronized (this) {
      while (true) {
        try {
          if (!mIsPlaying || mSong == null) {
            wait();
            continue;
          }

          double now = currentUs();
          List<MidiFile.Note> notes = mSong.notes;

          while (mNext < notes.size() && notes.get(mNext).timeUs <= now) {
            MidiFile.Note n = notes.get(mNext++);
            int[] send = count(n);

            if (send != null) NativeEngine.noteOn(mManuals.get(send[0]).id, send[1], n.velocity);
          }
          if (mNext >= notes.size()) {
            // the end: the position stays at the end until play or a jump
            mIsPlaying = false;
            mAnchorUs = mSong.durationUs;
            releaseAll();
            continue;
          }

          double waitUs = (notes.get(mNext).timeUs - now) / mSpeed;
          long waitMs = (long) Math.min(20, Math.max(0, waitUs / 1000));
          int waitNs = waitMs == 0 ? (int) Math.max(100_000, Math.min(999_999, waitUs * 1000)) : 0;

          wait(waitMs, waitNs);
        } catch (InterruptedException e) {
          return;
        }
      }
    }
  }

  /** mm:ss */
  public static String formatTime(long us) {
    long s = us / 1_000_000;

    return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
  }
}
