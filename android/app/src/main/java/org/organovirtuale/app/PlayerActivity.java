// MIDI file player screen: opens a .mid file, assigns its parts to the
// manuals and the pedal, plays it with an adjustable speed.
// License GPL-2.0 or later.
package org.organovirtuale.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.View;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

public class PlayerActivity extends Activity {
  private static final int REQ_OPEN = 1;
  private static final int MAX_FILE_BYTES = 16 * 1024 * 1024;

  private final Handler mUi = new Handler(Looper.getMainLooper());
  private TextView mTitle;
  private LinearLayout mParts;
  private Button mPlay;
  private SeekBar mPosition;
  private TextView mTime;
  private TextView mSpeedLabel;
  private SeekBar mSpeed;
  private boolean mIsSeeking = false;
  private boolean mIsPolling = false;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    if (!OrganState.isLoaded()) {
      finish();
      return;
    }
    MidiFilePlayer.get().syncOrgan();
    build();
    showSong();
  }

  @Override
  protected void onResume() {
    super.onResume();
    mIsPolling = true;
    mUi.removeCallbacks(mPoll);
    mUi.post(mPoll);
  }

  @Override
  protected void onPause() {
    super.onPause();
    mIsPolling = false;
  }

  private void build() {
    LinearLayout root = Ui.column(this);
    int pad = Ui.dp(this, 16);

    root.setBackgroundColor(Ui.WOOD);
    root.setPadding(pad, pad, pad, pad);
    Ui.fitSystemBars(root, pad);
    root.addView(Ui.text(this, "Lettore MIDI", 24, true));

    LinearLayout top = Ui.row(this);
    Button open = Ui.button(this, "Apri file MIDI (.mid)");
    Button back = Ui.button(this, "Torna all'organo");

    open.setOnClickListener(v -> openFile());
    back.setOnClickListener(v -> finish());
    top.addView(open, Ui.wrap(this, 3));
    top.addView(back, Ui.wrap(this, 3));
    root.addView(top);

    mTitle = Ui.text(this, "", 16, true);
    root.addView(mTitle, Ui.fill(this, 6));

    // transport
    LinearLayout transport = Ui.row(this);
    Button stop = Ui.button(this, "■ Stop");

    mPlay = Ui.button(this, "▶ Suona");
    mPlay.setOnClickListener(
        v -> {
          MidiFilePlayer p = MidiFilePlayer.get();

          if (p.isPlaying()) p.pause();
          else p.play();
          refreshTransport();
        });
    stop.setOnClickListener(
        v -> {
          MidiFilePlayer.get().stop();
          refreshTransport();
        });
    transport.addView(mPlay, Ui.wrap(this, 3));
    transport.addView(stop, Ui.wrap(this, 3));
    mTime = Ui.text(this, "", 16, true);
    transport.addView(mTime, Ui.wrap(this, 8));
    root.addView(transport);

    mPosition = new SeekBar(this);
    mPosition.setMax(1000);
    mPosition.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          @Override
          public void onProgressChanged(SeekBar s, int value, boolean fromUser) {
            MidiFile song = MidiFilePlayer.get().song();

            if (fromUser && song != null)
              mTime.setText(timeText(song.durationUs * value / 1000, song.durationUs));
          }

          @Override
          public void onStartTrackingTouch(SeekBar s) {
            mIsSeeking = true;
          }

          @Override
          public void onStopTrackingTouch(SeekBar s) {
            MidiFile song = MidiFilePlayer.get().song();

            if (song != null) MidiFilePlayer.get().seek(song.durationUs * s.getProgress() / 1000);
            mIsSeeking = false;
          }
        });
    root.addView(mPosition, Ui.fill(this, 4));

    // speed
    mSpeedLabel = Ui.text(this, "", 14, false);
    root.addView(mSpeedLabel, Ui.fill(this, 2));
    mSpeed = new SeekBar(this);
    mSpeed.setMax(150); // 25% .. 175%
    mSpeed.setProgress(Math.round(MidiFilePlayer.get().speed() * 100) - 25);
    mSpeed.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          @Override
          public void onProgressChanged(SeekBar s, int value, boolean fromUser) {
            if (fromUser) MidiFilePlayer.get().setSpeed((value + 25) / 100f);
            showSpeed();
          }

          @Override
          public void onStartTrackingTouch(SeekBar s) {}

          @Override
          public void onStopTrackingTouch(SeekBar s) {}
        });
    root.addView(mSpeed, Ui.fill(this, 2));
    showSpeed();

    // parts
    ScrollView scroll = new ScrollView(this);

    mParts = Ui.column(this);
    scroll.addView(mParts);
    root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
    root.addView(
        Ui.text(
            this,
            "I registri si scelgono nella schermata dell'organo, anche mentre il brano suona:"
                + " il lettore resta attivo. Le note fuori dall'estensione di una tastiera vengono spostate d'ottava.",
            12,
            false),
        Ui.fill(this, 4));
    setContentView(root);
  }

  private void showSpeed() {
    mSpeedLabel.setText("Velocità: " + (mSpeed.getProgress() + 25) + "%");
  }

  private static String timeText(long pos, long total) {
    return MidiFilePlayer.formatTime(pos) + " / " + MidiFilePlayer.formatTime(total);
  }

  private void refreshTransport() {
    MidiFilePlayer p = MidiFilePlayer.get();
    MidiFile song = p.song();

    mPlay.setText(p.isPlaying() ? "❚❚ Pausa" : "▶ Suona");
    mPlay.setEnabled(song != null);
    if (song != null && !mIsSeeking) {
      long pos = p.positionUs();

      mPosition.setProgress(song.durationUs > 0 ? (int) (pos * 1000 / song.durationUs) : 0);
      mTime.setText(timeText(pos, song.durationUs));
    }
  }

  private final Runnable mPoll =
      new Runnable() {
        @Override
        public void run() {
          if (!mIsPolling) return;
          refreshTransport();
          mUi.postDelayed(this, 200);
        }
      };

  private void showSong() {
    MidiFilePlayer p = MidiFilePlayer.get();
    MidiFile song = p.song();

    mParts.removeAllViews();
    if (song == null) {
      mTitle.setText("Nessun brano: apri un file MIDI.");
      mParts.addView(
          Ui.text(
              this,
              "Ogni traccia (o canale) del file viene assegnata a una tastiera: la parte più grave va alla"
                  + " pedaliera, le altre ai manuali. Puoi cambiare le assegnazioni prima o durante l'esecuzione.",
              14,
              false));
      refreshTransport();
      return;
    }
    mTitle.setText(song.title + "   (" + MidiFilePlayer.formatTime(song.durationUs) + ")");
    mParts.addView(Ui.text(this, "Parti del brano", 18, true), Ui.fill(this, 4));

    List<MidiFilePlayer.ManualInfo> manuals = p.manuals();
    List<String> choices = new ArrayList<>();

    choices.add("Non suonare");
    for (MidiFilePlayer.ManualInfo m : manuals) choices.add(m.label);
    for (int i = 0; i < song.parts.size(); i++) {
      MidiFile.Part part = song.parts.get(i);

      if (part.nNotes == 0) continue;

      final int partI = i;
      LinearLayout box = Ui.column(this);
      String name = part.name.isEmpty() ? "Traccia " + part.track : "Traccia " + part.track + ": " + part.name;
      TextView label =
          Ui.text(
              this,
              name + "\ncanale " + part.channel + " · " + part.nNotes + " note · "
                  + MidiFile.noteName(part.lowest) + "–" + MidiFile.noteName(part.highest),
              14,
              false);
      Spinner spinner = new Spinner(this);
      ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, choices);

      adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
      spinner.setAdapter(adapter);
      spinner.setSelection(p.assignment(partI) + 1);
      spinner.setOnItemSelectedListener(
          new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
              if (MidiFilePlayer.get().assignment(partI) != position - 1)
                MidiFilePlayer.get().setAssignment(partI, position - 1);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
          });
      box.addView(label);
      box.addView(spinner, Ui.fill(this, 2));
      box.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
      mParts.addView(box, Ui.fill(this, 2));
    }
    refreshTransport();
  }

  private void openFile() {
    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);

    i.addCategory(Intent.CATEGORY_OPENABLE);
    i.setType("*/*");
    i.putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"audio/midi", "audio/x-midi", "audio/mid", "application/x-midi", "application/octet-stream"});
    startActivityForResult(i, REQ_OPEN);
  }

  @Override
  protected void onActivityResult(int requestCode, int resultCode, Intent data) {
    super.onActivityResult(requestCode, resultCode, data);
    if (requestCode == REQ_OPEN && resultCode == RESULT_OK && data != null && data.getData() != null)
      load(data.getData());
  }

  private String displayName(Uri uri) {
    String name = null;

    try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
      if (c != null && c.moveToFirst()) {
        int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);

        if (idx >= 0) name = c.getString(idx);
      }
    } catch (Exception ignored) {
      // a generic name
    }
    if (name == null || name.isEmpty()) name = "brano.mid";
    return name.replaceAll("(?i)\\.(mid|midi|kar)$", "");
  }

  private void load(Uri uri) {
    try (InputStream in = getContentResolver().openInputStream(uri)) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buf = new byte[1 << 16];
      int n;

      while (in != null && (n = in.read(buf)) > 0) {
        out.write(buf, 0, n);
        if (out.size() > MAX_FILE_BYTES) throw new java.io.IOException("Il file è troppo grande per un file MIDI");
      }
      MidiFilePlayer.get().setSong(new MidiFile(out.toByteArray(), displayName(uri)));
      showSong();
    } catch (Exception e) {
      new AlertDialog.Builder(this)
          .setTitle("Impossibile aprire il file")
          .setMessage(e.getMessage() == null ? e.toString() : e.getMessage())
          .setPositiveButton("OK", null)
          .show();
    }
  }
}
