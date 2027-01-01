// The console: drawstops grouped by manual, generals, enclosures, volume.
// License GPL-2.0 or later.
package org.organovirtuale.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class OrganActivity extends Activity {
  private static final int REQ_WIZARD = 1;

  private final Handler mUi = new Handler(Looper.getMainLooper());
  private final Map<Integer, Button> mStopButtons = new HashMap<>();
  private byte[] mShownStates = new byte[0];
  private TextView mStatus;
  private TextView mHint;
  private boolean mIsPolling = false;

  /** A position shown with a slider that follows the MIDI pedal */
  private static final class Gauge {
    SeekBar bar;
    TextView value;
    boolean isTouching = false;
  }

  private final Map<Integer, Gauge> mEnclosureGauges = new HashMap<>();
  private Gauge mCrescendoGauge;
  private final Button[] mCombinationButtons = new Button[Combinations.NAMES.length];
  private int mCombinationTick = 0;
  private Button mSongPlay;
  private Button mSongStop;
  private TextView mSongInfo;
  private int mCrescendoSteps = 0;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    if (!OrganState.isLoaded()) {
      finish();
      return;
    }
    build();
  }

  @Override
  protected void onResume() {
    super.onResume();
    mIsPolling = true;
    mUi.removeCallbacks(mPoll);
    mUi.post(mPoll);
    if (mHint != null)
      mHint.setVisibility(MidiMapping.get(this).hasKeyboards() ? View.GONE : View.VISIBLE);
  }

  @Override
  protected void onActivityResult(int requestCode, int resultCode, Intent data) {
    super.onActivityResult(requestCode, resultCode, data);
    // the pedal labels show the new assignments
    if (requestCode == REQ_WIZARD && resultCode == RESULT_OK) recreate();
  }

  @Override
  protected void onPause() {
    super.onPause();
    mIsPolling = false;
  }

  private final Runnable mPoll =
      new Runnable() {
        @Override
        public void run() {
          if (!mIsPolling) return;
          syncStates();
          syncGauges();
          if (mCombinationTick-- <= 0) {
            syncCombinations();
            mCombinationTick = 4;
          }
          syncSong();
          List<String> devices = MidiHub.get(OrganActivity.this).deviceNames();

          mStatus.setText(
              (devices.isEmpty() ? "Nessun dispositivo MIDI" : "MIDI: " + String.join(", ", devices))
                  + "   ·   voci: " + NativeEngine.activeVoices()
                  + "   ·   " + NativeEngine.sampleRate() + " Hz / " + NativeEngine.bufferFrames());
          mUi.postDelayed(this, 100);
        }
      };

  private void syncStates() {
    byte[] states = NativeEngine.drawstopStates();

    if (states.length == 0) return;
    for (Map.Entry<Integer, Button> e : mStopButtons.entrySet()) {
      int id = e.getKey();

      if (id < states.length && (mShownStates.length != states.length || mShownStates[id] != states[id]))
        paint(e.getValue(), states[id]);
    }
    mShownStates = states;
  }

  private static final int STOP_CRESCENDO = Color.rgb(0xe0, 0xa8, 0x5a);

  /** state: 0 off, 1 drawn, 2 engaged by the crescendo pedal */
  private void paint(Button b, int state) {
    int bg = state == 1 ? Ui.STOP_ON : state == 2 ? STOP_CRESCENDO : Ui.STOP_OFF;
    int border = state == 1 ? Ui.RED : state == 2 ? Ui.WOOD_LIGHT : Color.BLACK;

    b.setTag(state == 1);
    b.setBackground(Ui.rounded(bg, Ui.dp(this, 22), border));
    b.setTextColor(state == 0 ? Ui.IVORY : Color.BLACK);
  }

  /** Lights the combination whose stops are drawn now */
  private void syncCombinations() {
    java.util.Set<Integer> drawn = Combinations.drawnNow();
    Combinations c = Combinations.get(this);

    for (int i = 0; i < mCombinationButtons.length; i++) {
      Button b = mCombinationButtons[i];

      if (b != null) {
        boolean isCurrent = !drawn.isEmpty() && drawn.equals(c.drawstops(i));

        b.setBackground(Ui.rounded(isCurrent ? Ui.STOP_ON : Ui.IVORY, Ui.dp(this, 8), isCurrent ? Ui.RED : Ui.WOOD_LIGHT));
      }
    }
  }

  private void showCombinationMenu(int index) {
    Combinations c = Combinations.get(this);
    String name = Combinations.NAMES[index];
    String state = c.isStored(index) ? "memorizzata da te" : "automatica (dal crescendo)";

    new AlertDialog.Builder(this)
        .setTitle("Combinazione " + name)
        .setMessage("Ora è " + state + ".")
        .setPositiveButton(
            "Memorizza i registri inseriti",
            (dlg, w) -> {
              c.store(index, Combinations.drawnNow());
              mCombinationTick = 0;
              android.widget.Toast.makeText(this, "Combinazione " + name + " memorizzata", android.widget.Toast.LENGTH_SHORT)
                  .show();
            })
        .setNeutralButton(
            "Torna automatica",
            (dlg, w) -> {
              c.reset(index);
              mCombinationTick = 0;
            })
        .setNegativeButton("Annulla", null)
        .show();
  }

  private void syncSong() {
    MidiFilePlayer p = MidiFilePlayer.get();
    MidiFile song = p.song();
    int visibility = song == null ? View.GONE : View.VISIBLE;

    mSongPlay.setVisibility(visibility);
    mSongStop.setVisibility(visibility);
    mSongInfo.setVisibility(visibility);
    if (song != null) {
      mSongPlay.setText(p.isPlaying() ? "❚❚" : "▶");
      mSongInfo.setText(
          song.title + "\n" + MidiFilePlayer.formatTime(p.positionUs()) + " / " + MidiFilePlayer.formatTime(song.durationUs));
    }
  }

  private void syncGauges() {
    int[] encl = NativeEngine.enclosureValues();

    for (Map.Entry<Integer, Gauge> e : mEnclosureGauges.entrySet()) {
      int id = e.getKey();
      Gauge g = e.getValue();

      if (id < encl.length) {
        if (!g.isTouching && g.bar.getProgress() != encl[id]) g.bar.setProgress(encl[id]);
        g.value.setText(Math.round(encl[id] * 100f / 127f) + "%");
      }
    }

    int[] cresc = NativeEngine.crescendoState();

    if (mCrescendoGauge != null && cresc.length == 2) {
      if (!mCrescendoGauge.isTouching && mCrescendoGauge.bar.getProgress() != cresc[0])
        mCrescendoGauge.bar.setProgress(cresc[0]);
      mCrescendoGauge.value.setText(cresc[0] + "/" + cresc[1]);
    }
  }

  /** A labelled slider with its value on the right, following the engine */
  private View gauge(String label, int max, Gauge g, IntConsumer onChange) {
    LinearLayout row = Ui.row(this);
    TextView name = Ui.text(this, label, 14, true);

    g.bar = new SeekBar(this);
    g.value = Ui.text(this, "", 14, true);
    g.bar.setMax(max);
    g.bar.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          @Override
          public void onProgressChanged(SeekBar s, int value, boolean fromUser) {
            if (fromUser) onChange.accept(value);
          }

          @Override
          public void onStartTrackingTouch(SeekBar s) {
            g.isTouching = true;
          }

          @Override
          public void onStopTrackingTouch(SeekBar s) {
            g.isTouching = false;
          }
        });
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.addView(name, new LinearLayout.LayoutParams(Ui.dp(this, 120), LinearLayout.LayoutParams.WRAP_CONTENT));
    row.addView(g.bar, new LinearLayout.LayoutParams(0, Ui.dp(this, 36), 1f));
    row.addView(g.value, new LinearLayout.LayoutParams(Ui.dp(this, 56), LinearLayout.LayoutParams.WRAP_CONTENT));
    return row;
  }

  private int columns() {
    DisplayMetrics dm = getResources().getDisplayMetrics();
    float widthDp = dm.widthPixels / dm.density;

    return Math.max(3, (int) (widthDp / 110));
  }

  private void build() {
    JSONObject d = OrganState.description;
    LinearLayout root = Ui.column(this);
    int pad = Ui.dp(this, 10);

    root.setBackgroundColor(Ui.WOOD);
    root.setPadding(pad, pad, pad, pad);
    Ui.fitSystemBars(root, pad);

    // header
    TextView title = Ui.text(this, d.optString("name"), 22, true);

    root.addView(title);
    mStatus = Ui.text(this, "", 12, false);
    root.addView(mStatus);
    mHint =
        Ui.text(
            this,
            "Nessuna tastiera configurata: le note di qualsiasi tastiera suonano il primo manuale."
                + " Tocca \"Configura MIDI\" per assegnare tastiere, pedali e pedaletti.",
            13,
            true);
    mHint.setTextColor(Ui.STOP_ON);
    root.addView(mHint);

    int warnings = d.optInt("warningCount", 0);

    if (warnings > 0) {
      TextView w = Ui.text(this, warnings + " avvisi durante il caricamento (tocca per vederli)", 12, false);

      w.setOnClickListener(v -> showWarnings());
      root.addView(w);
    }

    LinearLayout actions = Ui.row(this);
    Button config = Ui.button(this, "Configura MIDI");
    Button gc = Ui.button(this, "Annulla registri");
    Button panic = Ui.button(this, "Silenzio");
    Button organs = Ui.button(this, "Organi");

    config.setOnClickListener(v -> startActivityForResult(new Intent(this, WizardActivity.class), REQ_WIZARD));
    gc.setOnClickListener(v -> NativeEngine.generalCancel());
    panic.setOnClickListener(v -> NativeEngine.allNotesOff());
    organs.setOnClickListener(v -> finish());
    actions.addView(config, Ui.wrap(this, 3));
    actions.addView(gc, Ui.wrap(this, 3));
    actions.addView(panic, Ui.wrap(this, 3));
    actions.addView(organs, Ui.wrap(this, 3));
    root.addView(actions);

    // MIDI file player
    LinearLayout song = Ui.row(this);
    Button player = Ui.button(this, "♪ Lettore MIDI");

    mSongPlay = Ui.button(this, "▶");
    mSongStop = Ui.button(this, "■");
    mSongInfo = Ui.text(this, "", 13, false);
    mSongInfo.setMaxLines(2);
    player.setOnClickListener(v -> startActivity(new Intent(this, PlayerActivity.class)));
    mSongPlay.setOnClickListener(
        v -> {
          MidiFilePlayer p = MidiFilePlayer.get();

          if (p.isPlaying()) p.pause();
          else p.play();
          syncSong();
        });
    mSongStop.setOnClickListener(
        v -> {
          MidiFilePlayer.get().stop();
          syncSong();
        });
    song.addView(player, Ui.wrap(this, 3));
    song.addView(mSongPlay, Ui.wrap(this, 3));
    song.addView(mSongStop, Ui.wrap(this, 3));
    song.addView(mSongInfo, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
    root.addView(song);

    // expression and crescendo: always visible, they follow the pedals
    LinearLayout pedals = Ui.column(this);
    JSONArray encl = d.optJSONArray("enclosures");
    MidiMapping map = MidiMapping.get(this);

    for (int i = 0; encl != null && i < encl.length(); i++) {
      JSONObject e = encl.optJSONObject(i);
      final int id = e.optInt("id");
      Gauge g = new Gauge();
      String label = "Cassa " + e.optString("name") + (map.enclosure(id) != null ? " (pedale)" : "");

      pedals.addView(gauge(label, 127, g, v -> NativeEngine.setEnclosure(id, v)));
      mEnclosureGauges.put(id, g);
    }
    mCrescendoSteps = d.optInt("crescendoSteps", 0);
    if (mCrescendoSteps > 0) {
      mCrescendoGauge = new Gauge();
      pedals.addView(
          gauge(
              "Crescendo" + (map.crescendo() != null ? " (pedale)" : ""),
              mCrescendoSteps,
              mCrescendoGauge,
              step -> NativeEngine.setCrescendo(Math.min(127, (step * 128 + mCrescendoSteps) / (mCrescendoSteps + 1)))));
    }
    root.addView(pedals, Ui.fill(this, 4));

    ScrollView scroll = new ScrollView(this);
    LinearLayout body = Ui.column(this);

    scroll.addView(body);
    root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

    // volume
    body.addView(slider("Volume", 30, 100, v -> NativeEngine.setMasterGain(v / 100f)));

    // the adjustable combinations PP .. FF
    body.addView(Ui.text(this, "Combinazioni", 16, true), Ui.fill(this, 4));
    body.addView(
        Ui.text(this, "Tocca per richiamare; tieni premuto per memorizzare i registri inseriti ora.", 12, false));

    LinearLayout combinations = Ui.row(this);

    for (int i = 0; i < Combinations.NAMES.length; i++) {
      final int index = i;
      Button b = Ui.button(this, Combinations.NAMES[i]);
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 56), 1f);

      lp.setMargins(Ui.dp(this, 3), Ui.dp(this, 3), Ui.dp(this, 3), Ui.dp(this, 3));
      b.setTextSize(18);
      b.setOnClickListener(
          v -> {
            Combinations.get(this).recall(index);
            mCombinationTick = 0;
          });
      b.setOnLongClickListener(
          v -> {
            showCombinationMenu(index);
            return true;
          });
      combinations.addView(b, lp);
      mCombinationButtons[i] = b;
    }
    body.addView(combinations);

    // generals
    JSONArray gens = d.optJSONArray("generals");

    if (gens != null && gens.length() > 0) {
      body.addView(Ui.text(this, "Combinazioni generali", 16, true), Ui.fill(this, 4));

      GridLayout grid = new GridLayout(this);

      grid.setColumnCount(Math.max(4, columns() + 2));
      for (int i = 0; i < gens.length(); i++) {
        JSONObject g = gens.optJSONObject(i);
        final int id = g.optInt("id");
        Button b = Ui.button(this, g.optString("name"));

        b.setOnClickListener(v -> NativeEngine.general(id));
        grid.addView(b);
      }
      body.addView(grid);
    }

    // drawstops: the highest manual first, the pedal last, like on a console
    JSONArray all = d.optJSONArray("drawstops");
    JSONArray manuals = d.optJSONArray("manuals");

    for (int m = manuals == null ? -1 : manuals.length() - 1; m >= 0; m--) {
      JSONObject man = manuals.optJSONObject(m);

      addGroup(body, man.optString("name"), man.optJSONArray("drawstops"), all);
    }
    addGroup(body, "Organo", d.optJSONArray("organDrawstops"), all);
    setContentView(root);
  }

  private interface IntConsumer {
    void accept(int v);
  }

  private View slider(String label, int initial, int max, IntConsumer onChange) {
    LinearLayout box = Ui.column(this);
    TextView t = Ui.text(this, label, 14, false);
    SeekBar bar = new SeekBar(this);

    bar.setMax(max);
    bar.setProgress(initial);
    bar.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          @Override
          public void onProgressChanged(SeekBar s, int value, boolean fromUser) {
            if (fromUser) onChange.accept(value);
          }

          @Override
          public void onStartTrackingTouch(SeekBar s) {}

          @Override
          public void onStopTrackingTouch(SeekBar s) {}
        });
    onChange.accept(initial);
    box.addView(t);
    box.addView(bar, Ui.fill(this, 2));
    return box;
  }

  private void addGroup(LinearLayout body, String name, JSONArray ids, JSONArray all) {
    if (ids == null || ids.length() == 0 || all == null) return;

    TextView header = Ui.text(this, name, 18, true);

    header.setGravity(Gravity.CENTER_HORIZONTAL);
    body.addView(header, Ui.fill(this, 6));

    GridLayout grid = new GridLayout(this);
    int cols = columns();
    int size = (getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 30)) / cols;

    grid.setColumnCount(cols);
    for (int i = 0; i < ids.length(); i++) {
      int id = ids.optInt(i);
      JSONObject ds = all.optJSONObject(id);

      if (ds == null) continue;

      Button b = new Button(this);
      GridLayout.LayoutParams lp = new GridLayout.LayoutParams();

      lp.width = size - Ui.dp(this, 6);
      lp.height = Ui.dp(this, 64);
      lp.setMargins(Ui.dp(this, 3), Ui.dp(this, 3), Ui.dp(this, 3), Ui.dp(this, 3));
      b.setLayoutParams(lp);
      b.setAllCaps(false);
      b.setText(ds.optString("name"));
      b.setTextSize(13);
      b.setMaxLines(3);
      paint(b, 0);
      b.setOnClickListener(
          v -> {
            boolean isOn = !Boolean.TRUE.equals(v.getTag());

            paint((Button) v, isOn ? 1 : 0);
            NativeEngine.setDrawstop(id, isOn);
          });
      mStopButtons.put(id, b);
      grid.addView(b);
    }
    body.addView(grid);
  }

  private void showWarnings() {
    JSONArray w = OrganState.description.optJSONArray("warnings");
    StringBuilder sb = new StringBuilder();

    for (int i = 0; w != null && i < w.length(); i++) sb.append("• ").append(w.optString(i)).append('\n');
    new AlertDialog.Builder(this).setTitle("Avvisi").setMessage(sb.toString()).setPositiveButton("OK", null).show();
  }
}
