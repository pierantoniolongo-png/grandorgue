// MIDI monitor: shows every MIDI device and every message the app receives,
// to find out why a keyboard or a pedal is not recognised.
// License GPL-2.0 or later.
package org.organovirtuale.app;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MonitorActivity extends Activity implements MidiHub.Listener, MidiHub.RawListener {
  private static final int MAX_LINES = 150;

  private final Handler mUi = new Handler(Looper.getMainLooper());
  private final ArrayDeque<String> mLines = new ArrayDeque<>();
  private final SimpleDateFormat mTime = new SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT);
  private TextView mDevices;
  private LinearLayout mDirectBox;
  private String mDirectSignature = "";
  private TextView mLog;
  private ScrollView mScroll;
  private boolean mIsPolling = false;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

    LinearLayout root = Ui.column(this);
    int pad = Ui.dp(this, 14);

    root.setBackgroundColor(Ui.WOOD);
    root.setPadding(pad, pad, pad, pad);
    Ui.fitSystemBars(root, pad);
    root.addView(Ui.text(this, "Monitor MIDI", 24, true));
    root.addView(
        Ui.text(
            this,
            "Premi tasti, pulsanti e pedali: qui compare tutto quello che arriva al telefono."
                + " Se premendo la pedaliera non compare nulla, il segnale non arriva (cavo, interfaccia, hub).",
            14,
            false),
        Ui.fill(this, 4));

    mDevices = Ui.text(this, "", 13, false);
    root.addView(mDevices, Ui.fill(this, 6));
    mDirectBox = Ui.column(this);
    root.addView(mDirectBox, Ui.fill(this, 2));

    LinearLayout buttons = Ui.row(this);
    Button rescan = Ui.button(this, "Cerca dispositivi");
    Button clear = Ui.button(this, "Pulisci");
    Button back = Ui.button(this, "Indietro");

    rescan.setOnClickListener(
        v -> {
          MidiHub.get(this).rescan();
          android.widget.Toast.makeText(this, "Ricerca dei dispositivi MIDI…", android.widget.Toast.LENGTH_SHORT).show();
        });
    clear.setOnClickListener(
        v -> {
          synchronized (mLines) {
            mLines.clear();
          }
          mLog.setText("");
          android.widget.Toast.makeText(this, "Elenco dei segnali svuotato", android.widget.Toast.LENGTH_SHORT).show();
        });
    back.setOnClickListener(v -> finish());
    buttons.addView(rescan, Ui.wrap(this, 3));
    buttons.addView(clear, Ui.wrap(this, 3));
    buttons.addView(back, Ui.wrap(this, 3));
    root.addView(buttons);

    mScroll = new ScrollView(this);
    mLog = Ui.text(this, "", 13, false);
    mLog.setTypeface(android.graphics.Typeface.MONOSPACE);
    mScroll.addView(mLog);
    root.addView(mScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
    setContentView(root);
  }

  @Override
  protected void onResume() {
    super.onResume();

    MidiHub hub = MidiHub.get(this);

    hub.addListener(this);
    hub.addRawListener(this);
    hub.rescan();
    mIsPolling = true;
    mUi.removeCallbacks(mPoll);
    mUi.post(mPoll);
  }

  @Override
  protected void onPause() {
    super.onPause();

    MidiHub hub = MidiHub.get(this);

    hub.removeListener(this);
    hub.removeRawListener(this);
    mIsPolling = false;
  }

  private final Runnable mPoll =
      new Runnable() {
        @Override
        public void run() {
          if (!mIsPolling) return;

          MidiHub hub = MidiHub.get(MonitorActivity.this);
          List<String> devices = hub.describeDevices();
          StringBuilder sb = new StringBuilder();

          if (!hub.isAvailable()) sb.append("MIDI non disponibile su questo telefono");
          else if (devices.isEmpty()) sb.append("Nessun dispositivo MIDI: controlla hub alimentato e cavi");
          else {
            sb.append("Dispositivi MIDI:");
            for (String d : devices) sb.append("\n• ").append(d);
          }
          mDevices.setText(sb.toString());
          refreshDirect(hub);
          mUi.postDelayed(this, 1000);
        }
      };

  /** A button per USB device to read it directly, bypassing the Android MIDI service */
  private void refreshDirect(MidiHub hub) {
    List<android.media.midi.MidiDeviceInfo> devices = hub.usbDevices();
    StringBuilder signature = new StringBuilder();

    for (android.media.midi.MidiDeviceInfo info : devices)
      signature.append(info.getId()).append(hub.isDirect(info) ? "+" : "-").append(';');
    if (signature.toString().equals(mDirectSignature)) return;
    mDirectSignature = signature.toString();
    mDirectBox.removeAllViews();
    if (devices.isEmpty()) return;
    mDirectBox.addView(
        Ui.text(
            this,
            "Se un dispositivo è «aperto» ma resta a 0 byte quando lo usi, prova la modalità USB diretta:"
                + " l'app lo legge senza passare dal sistema MIDI di Android (il telefono chiede il permesso).",
            13,
            false));
    for (android.media.midi.MidiDeviceInfo info : devices) {
      boolean isDirect = hub.isDirect(info);
      Button b =
          Ui.button(
              this,
              (isDirect ? "Torna alla modalità normale: " : "Modalità USB diretta: ") + MidiHub.nameOf(info));

      b.setOnClickListener(
          v -> {
            hub.setDirect(info, !isDirect);
            if (isDirect)
              android.widget.Toast.makeText(
                      this,
                      "Se il dispositivo non funziona più, staccalo e ricollegalo",
                      android.widget.Toast.LENGTH_LONG)
                  .show();
          });
      mDirectBox.addView(b, Ui.fill(this, 2));
    }
  }

  private boolean mIsRefreshPending = false;

  /** Adds a line; the screen is refreshed at most five times a second, so a flood of data cannot block it */
  private void add(String line) {
    boolean isToSchedule;

    synchronized (mLines) {
      mLines.addLast(mTime.format(new Date()) + "  " + line);
      while (mLines.size() > MAX_LINES) mLines.removeFirst();
      isToSchedule = !mIsRefreshPending;
      mIsRefreshPending = true;
    }
    if (isToSchedule)
      mUi.postDelayed(
          () -> {
            String text;

            synchronized (mLines) {
              text = String.join("\n", mLines);
              mIsRefreshPending = false;
            }
            mLog.setText(text);
            mScroll.post(() -> mScroll.fullScroll(ScrollView.FOCUS_DOWN));
          },
          200);
  }

  @Override
  public void onMidi(String device, int status, int d1, int d2) {
    add("→ " + MidiMapping.describeMessage(device, status, d1, d2));
  }

  @Override
  public void onBytes(String device, byte[] data, int offset, int count) {
    StringBuilder hex = new StringBuilder();
    boolean isOnlyClock = true;

    for (int i = offset; i < offset + count; i++) {
      int b = data[i] & 0xFF;

      isOnlyClock = isOnlyClock && b >= 0xF8;
      hex.append(String.format(Locale.ROOT, "%02X ", b));
    }
    // the MIDI clock and active sensing would fill the screen
    if (!isOnlyClock) add(device + ": " + hex.toString().trim());
  }
}
