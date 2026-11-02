// Standard MIDI file (format 0 and 1) reader: the notes with their times in
// microseconds, grouped in parts (one per track and channel).
// License GPL-2.0 or later.
package org.organovirtuale.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class MidiFile {
  /** A note on or off, already converted to time */
  public static final class Note {
    public final long timeUs;
    public final int part;
    public final int key;
    public final int velocity; // 0 = note off

    Note(long timeUs, int part, int key, int velocity) {
      this.timeUs = timeUs;
      this.part = part;
      this.key = key;
      this.velocity = velocity;
    }
  }

  /** The notes of one track on one channel */
  public static final class Part {
    public final int track;   // 1-based
    public final int channel; // 1..16
    public String name;
    public int nNotes = 0;
    public int lowest = 127;
    public int highest = 0;
    long keySum = 0;

    Part(int track, int channel, String name) {
      this.track = track;
      this.channel = channel;
      this.name = name;
    }

    public double averageKey() {
      return nNotes > 0 ? (double) keySum / nNotes : 60.0;
    }
  }

  public final String title;
  public final List<Part> parts = new ArrayList<>();
  public final List<Note> notes = new ArrayList<>(); // sorted by time
  public final long durationUs;

  private static final class RawNote {
    final long tick;
    final int track;
    final int channel;
    final int key;
    final int velocity;
    final int order;

    RawNote(long tick, int track, int channel, int key, int velocity, int order) {
      this.tick = tick;
      this.track = track;
      this.channel = channel;
      this.key = key;
      this.velocity = velocity;
      this.order = order;
    }
  }

  private static final class Tempo {
    final long tick;
    final int usPerQuarter;

    Tempo(long tick, int usPerQuarter) {
      this.tick = tick;
      this.usPerQuarter = usPerQuarter;
    }
  }

  /** Reads big-endian values and variable length quantities */
  private static final class Reader {
    final byte[] d;
    int pos;
    final int end;

    Reader(byte[] d, int pos, int end) {
      this.d = d;
      this.pos = pos;
      this.end = end;
    }

    int u8() throws IOException {
      if (pos >= end) throw new IOException("File MIDI troncato");
      return d[pos++] & 0xFF;
    }

    int u16() throws IOException {
      return (u8() << 8) | u8();
    }

    long u32() throws IOException {
      return ((long) u16() << 16) | u16();
    }

    int vlq() throws IOException {
      int v = 0;

      for (int i = 0; i < 4; i++) {
        int b = u8();

        v = (v << 7) | (b & 0x7F);
        if ((b & 0x80) == 0) return v;
      }
      throw new IOException("File MIDI non valido");
    }

    String text(int len) throws IOException {
      if (pos + len > end) throw new IOException("File MIDI troncato");

      byte[] b = new byte[len];

      System.arraycopy(d, pos, b, 0, len);
      pos += len;
      return decode(b);
    }
  }

  private static String decode(byte[] b) {
    String utf8 = new String(b, StandardCharsets.UTF_8);

    return utf8.indexOf('�') >= 0 ? new String(b, StandardCharsets.ISO_8859_1).trim() : utf8.trim();
  }

  public MidiFile(byte[] data, String fileName) throws IOException {
    Reader r = new Reader(data, 0, data.length);

    if (data.length < 14 || data[0] != 'M' || data[1] != 'T' || data[2] != 'h' || data[3] != 'd')
      throw new IOException("Non è un file MIDI (.mid)");
    r.pos = 4;

    long headerLen = r.u32();
    int format = r.u16();
    int nTracks = r.u16();
    int division = r.u16();

    r.pos = (int) (8 + headerLen);
    if (format > 1) throw new IOException("Formato MIDI " + format + " non supportato");

    List<RawNote> raw = new ArrayList<>();
    List<Tempo> tempos = new ArrayList<>();
    Map<Integer, String> trackNames = new HashMap<>();
    String firstName = null;
    int order = 0;

    for (int t = 0; t < nTracks && r.pos + 8 <= data.length; t++) {
      boolean isTrack = data[r.pos] == 'M' && data[r.pos + 1] == 'T' && data[r.pos + 2] == 'r' && data[r.pos + 3] == 'k';

      r.pos += 4;

      long len = r.u32();
      int end = (int) Math.min(data.length, r.pos + len);

      if (isTrack) {
        Reader tr = new Reader(data, r.pos, end);
        long tick = 0;
        int running = 0;

        while (tr.pos < tr.end) {
          tick += tr.vlq();

          int status = tr.u8();

          if (status < 0x80) {
            // running status: this byte is the first data byte
            tr.pos--;
            status = running;
          } else if (status < 0xF0) running = status;
          if (status == 0xFF) {
            int type = tr.u8();
            int metaLen = tr.vlq();

            if (type == 0x51 && metaLen == 3)
              tempos.add(new Tempo(tick, (tr.u8() << 16) | (tr.u8() << 8) | tr.u8()));
            else if (type == 0x03) {
              String name = tr.text(metaLen);

              if (!name.isEmpty()) {
                trackNames.put(t + 1, name);
                if (t == 0 && firstName == null) firstName = name;
              }
            } else if (type == 0x2F) tr.pos = tr.end;
            else tr.pos += metaLen;
          } else if (status == 0xF0 || status == 0xF7) {
            tr.pos += tr.vlq();
          } else if (status >= 0x80) {
            int hi = status & 0xF0;
            int ch = (status & 0x0F) + 1;
            int d1 = tr.u8();
            int d2 = (hi == 0xC0 || hi == 0xD0) ? 0 : tr.u8();

            if (hi == 0x90 && d2 > 0) raw.add(new RawNote(tick, t + 1, ch, d1, d2, order++));
            else if (hi == 0x80 || hi == 0x90) raw.add(new RawNote(tick, t + 1, ch, d1, 0, order++));
          } else throw new IOException("File MIDI non valido");
        }
      }
      r.pos = end;
    }

    // ticks -> microseconds
    Collections.sort(tempos, (a, b) -> Long.compare(a.tick, b.tick));
    Collections.sort(
        raw,
        (a, b) ->
            a.tick != b.tick
                ? Long.compare(a.tick, b.tick)
                // a note off first, so that a repeated note is played again
                : a.velocity == 0 && b.velocity != 0 ? -1 : b.velocity == 0 && a.velocity != 0 ? 1 : a.order - b.order);

    boolean isSmpte = (division & 0x8000) != 0;
    double ticksPerSecond = isSmpte ? (256 - ((division >> 8) & 0xFF)) * (division & 0xFF) : 0;
    int ppq = isSmpte ? 1 : Math.max(1, division);
    Map<Integer, Integer> partIndex = new HashMap<>();
    int tempoI = 0;
    int usPerQuarter = 500000;
    long lastTick = 0;
    double lastUs = 0;

    for (RawNote n : raw) {
      double us;

      if (isSmpte) us = n.tick * 1e6 / Math.max(1.0, ticksPerSecond);
      else {
        while (tempoI < tempos.size() && tempos.get(tempoI).tick <= n.tick) {
          Tempo tp = tempos.get(tempoI++);

          lastUs += (double) (tp.tick - lastTick) * usPerQuarter / ppq;
          lastTick = tp.tick;
          usPerQuarter = tp.usPerQuarter;
        }
        us = lastUs + (double) (n.tick - lastTick) * usPerQuarter / ppq;
      }

      int key = n.track * 16 + n.channel - 1;
      Integer idx = partIndex.get(key);

      if (idx == null) {
        String name = trackNames.get(n.track);

        idx = parts.size();
        partIndex.put(key, idx);
        parts.add(new Part(n.track, n.channel, name == null ? "" : name));
      }

      Part p = parts.get(idx);

      if (n.velocity > 0) {
        p.nNotes++;
        p.keySum += n.key;
        p.lowest = Math.min(p.lowest, n.key);
        p.highest = Math.max(p.highest, n.key);
      }
      notes.add(new Note((long) us, idx, n.key, n.velocity));
    }
    durationUs = notes.isEmpty() ? 0 : notes.get(notes.size() - 1).timeUs;
    title = firstName != null && !firstName.isEmpty() ? fileName + " – " + firstName : fileName;
    if (notes.isEmpty()) throw new IOException("Il file MIDI non contiene note");
  }

  private static final String[] NOTE_NAMES = {"Do", "Do#", "Re", "Mib", "Mi", "Fa", "Fa#", "Sol", "Lab", "La", "Sib", "Si"};

  /** Italian note name: MIDI 60 = Do3 */
  public static String noteName(int key) {
    return NOTE_NAMES[key % 12] + (key / 12 - 2);
  }
}
