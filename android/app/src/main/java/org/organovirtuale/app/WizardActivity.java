// MIDI setup wizard: learns keyboards, expression pedals and toe studs.
// License GPL-2.0 or later.
package org.organovirtuale.app;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class WizardActivity extends Activity implements MidiMapping.LearnListener {
  private static final int KIND_KEYBOARD = 0;
  private static final int KIND_ENCLOSURE = 1;
  private static final int KIND_TOE = 2;
  private static final int KIND_GC = 3;
  private static final int KIND_CRESCENDO = 4;
  private static final int KIND_COMBINATION = 5;

  private static final class Step {
    final int kind;
    final int index; // ODF manual, enclosure or general index
    final String title;
    final String instruction;
    MidiMapping.Source source;

    Step(int kind, int index, String title, String instruction) {
      this.kind = kind;
      this.index = index;
      this.title = title;
      this.instruction = instruction;
    }

    /** Preference key of the assignment */
    String key() {
      return kind == KIND_KEYBOARD
          ? MidiMapping.keyboardKey(index)
          : kind == KIND_ENCLOSURE
              ? MidiMapping.enclosureKey(index)
              : kind == KIND_TOE
                  ? MidiMapping.toeStudKey(index)
                  : kind == KIND_COMBINATION
                      ? MidiMapping.combinationKey(index)
                      : kind == KIND_CRESCENDO ? MidiMapping.CRESCENDO_KEY : MidiMapping.GC_KEY;
    }

    /** Learns a continuous controller (an expression pedal) */
    boolean isPedal() {
      return kind == KIND_ENCLOSURE || kind == KIND_CRESCENDO;
    }
  }

  private final Handler mUi = new Handler(Looper.getMainLooper());
  private final List<Step> mSteps = new ArrayList<>();
  private int mPos = 0;
  private boolean mIsAdvancing = false;

  private TextView mTitle;
  private TextView mInstruction;
  private TextView mStatus;
  private TextView mDevices;
  private TextView mLast;
  private boolean mIsPolling = false;
  private ProgressBar mProgress;
  private Button mBack;
  private Button mSkip;
  private Button mRepeat;
  private Button mSave;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    if (!OrganState.isLoaded()) {
      finish();
      return;
    }
    buildSteps();
    buildUi();
    show();
  }

  @Override
  protected void onResume() {
    super.onResume();
    MidiMapping.get(this).setLearner(this);
    MidiHub.get(this).rescan();
    mIsPolling = true;
    mUi.removeCallbacks(mPoll);
    mUi.post(mPoll);
  }

  private final Runnable mPoll =
      new Runnable() {
        @Override
        public void run() {
          if (!mIsPolling) return;

          MidiHub hub = MidiHub.get(WizardActivity.this);
          List<String> names = hub.deviceNames();

          mDevices.setText(
              !hub.isAvailable()
                  ? "MIDI non disponibile su questo telefono"
                  : names.isEmpty()
                      ? "Nessun dispositivo MIDI collegato: controlla cavi, adattatore OTG e hub alimentato"
                      : "Dispositivi MIDI collegati: " + String.join(", ", names));
          mUi.postDelayed(this, 1000);
        }
      };

  @Override
  protected void onPause() {
    super.onPause();
    MidiMapping.get(this).setLearner(null);
    mIsPolling = false;
  }

  private void buildSteps() {
    JSONObject d = OrganState.description;
    MidiMapping map = MidiMapping.get(this);
    JSONArray manuals = d.optJSONArray("manuals");
    JSONArray encl = d.optJSONArray("enclosures");
    JSONArray gens = d.optJSONArray("generals");

    for (int i = 0; manuals != null && i < manuals.length(); i++) {
      JSONObject m = manuals.optJSONObject(i);
      int odf = m.optInt("odf");
      String title = odf == 0 ? "Pedaliera a tasti" : "Manuale " + odf;
      Step s =
          new Step(
              KIND_KEYBOARD,
              odf,
              title + " (" + m.optString("name") + ")",
              odf == 0
                  ? "Premi un tasto qualsiasi della pedaliera a tasti (quella che suona le note gravi)."
                      + " Se non hai una pedaliera a tasti tocca «Salta»: la pedaliera di comando"
                      + " Behringer FCB1010 (pedali d'espressione e pulsanti) si configura nei passi successivi."
                  : "Premi un tasto qualsiasi del manuale " + odf
                      + " (i manuali si contano dal basso: il manuale 1 è il più basso).");

      s.source = map.keyboard(odf);
      mSteps.add(s);
    }
    for (int i = 0; encl != null && i < encl.length(); i++) {
      JSONObject e = encl.optJSONObject(i);
      Step s =
          new Step(
              KIND_ENCLOSURE,
              e.optInt("id"),
              "Pedale d'espressione: " + e.optString("name"),
              "Muovi lentamente il pedale d'espressione che deve aprire e chiudere questa cassa."
                  + " Sulla Behringer FCB1010 di solito è il pedale A."
                  + "\n\nSe questa cassa non deve avere un pedale, tocca «Azzera» e poi «Salta»: resterà"
                  + " aperta del tutto e potrai regolarla con il cursore nella schermata dell'organo.");

      s.source = map.enclosure(e.optInt("id"));
      mSteps.add(s);
    }
    if (d.optInt("crescendoSteps", 0) > 0) {
      Step s =
          new Step(
              KIND_CRESCENDO,
              0,
              "Staffa del crescendo",
              "Muovi lentamente il pedale che vuoi usare come crescendo, da tutto indietro a tutto avanti."
                  + " Avanzando aggiunge i registri dal più dolce al più forte ("
                  + d.optInt("crescendoSteps") + " passi); tornando indietro li toglie."
                  + " Sulla Behringer FCB1010 di solito è il pedale B."
                  + "\n\nNon usare lo stesso pedale di una cassa espressiva: se serve, torna indietro e"
                  + " tocca «Azzera» su quel passo.");

      s.source = map.crescendo();
      mSteps.add(s);
    }
    // the adjustable combinations first, then the generals of the organ
    for (int i = 0; i < Combinations.NAMES.length; i++) {
      Step s =
          new Step(
              KIND_COMBINATION,
              i,
              "Pedaletto " + (i + 1) + ": combinazione " + Combinations.NAMES[i],
              "Premi il pedaletto (pulsante a pedale) che deve richiamare la combinazione "
                  + Combinations.NAMES[i] + ". Sulla FCB1010 premi il pulsante " + (i + 1)
                  + ". Se non ti serve, tocca «Salta».");

      s.source = map.combination(i);
      mSteps.add(s);
    }
    for (int i = 0;
        gens != null && i < gens.length() && Combinations.NAMES.length + i < MidiMapping.MAX_TOE_STUDS;
        i++) {
      JSONObject g = gens.optJSONObject(i);
      int number = Combinations.NAMES.length + i + 1;
      Step s =
          new Step(
              KIND_TOE,
              g.optInt("id"),
              "Pedaletto " + number + ": combinazione " + g.optString("name"),
              "Premi il pedaletto (pulsante a pedale) che deve richiamare la combinazione \""
                  + g.optString("name") + "\" dell'organo. Sulla FCB1010 premi il pulsante " + number
                  + ". Se non ti serve, tocca «Salta».");

      s.source = map.toeStud(g.optInt("id"));
      mSteps.add(s);
    }

    Step gc =
        new Step(
            KIND_GC,
            0,
            "Pedaletto: annulla registri",
            "Premi il pedaletto che deve spegnere tutti i registri (facoltativo: puoi saltarlo).");

    gc.source = map.generalCancel();
    mSteps.add(gc);
  }

  private void buildUi() {
    LinearLayout root = Ui.column(this);
    int pad = Ui.dp(this, 16);

    root.setBackgroundColor(Ui.WOOD);
    root.setPadding(pad, pad, pad, pad);
    Ui.fitSystemBars(root, pad);
    root.addView(Ui.text(this, "Configura MIDI", 24, true));
    mProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    mProgress.setMax(mSteps.size());
    root.addView(mProgress, Ui.fill(this, 6));

    ScrollView scroll = new ScrollView(this);
    LinearLayout body = Ui.column(this);

    mTitle = Ui.text(this, "", 22, true);
    mInstruction = Ui.text(this, "", 17, false);
    mStatus = Ui.text(this, "", 17, true);
    body.addView(mTitle, Ui.fill(this, 6));
    body.addView(mInstruction, Ui.fill(this, 6));
    body.addView(mStatus, Ui.fill(this, 12));
    mLast = Ui.text(this, "Ultimo segnale ricevuto: nessuno", 14, false);
    mDevices = Ui.text(this, "", 14, false);
    body.addView(mLast, Ui.fill(this, 12));
    body.addView(mDevices, Ui.fill(this, 4));
    scroll.addView(body);
    root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

    LinearLayout row1 = Ui.row(this);

    mBack = Ui.button(this, "« Indietro");
    mRepeat = Ui.button(this, "Azzera");
    mSkip = Ui.button(this, "Salta »");
    mBack.setOnClickListener(v -> go(mPos - 1));
    mRepeat.setOnClickListener(
        v -> {
          if (mPos < mSteps.size()) mSteps.get(mPos).source = null;
          show();
        });
    mSkip.setOnClickListener(v -> go(mPos + 1));
    row1.addView(mBack, Ui.wrap(this, 3));
    row1.addView(mRepeat, Ui.wrap(this, 3));
    row1.addView(mSkip, Ui.wrap(this, 3));
    root.addView(row1);

    LinearLayout row2 = Ui.row(this);
    Button cancel = Ui.button(this, "Annulla");

    mSave = Ui.button(this, "Salva");
    cancel.setOnClickListener(v -> finish());
    mSave.setOnClickListener(v -> save());
    row2.addView(cancel, Ui.wrap(this, 3));
    row2.addView(mSave, Ui.wrap(this, 3));

    Button monitor = Ui.button(this, "Monitor MIDI");

    monitor.setOnClickListener(v -> startActivity(new android.content.Intent(this, MonitorActivity.class)));
    row2.addView(monitor, Ui.wrap(this, 3));
    root.addView(row2);
    setContentView(root);
  }

  private void go(int pos) {
    mPos = Math.max(0, Math.min(mSteps.size(), pos));
    mIsAdvancing = false;
    show();
  }

  private void show() {
    mProgress.setProgress(mPos);
    mBack.setEnabled(mPos > 0);
    if (mPos >= mSteps.size()) {
      StringBuilder sb = new StringBuilder();

      for (Step s : mSteps)
        sb.append(s.title).append(":\n   ").append(s.source == null ? "(non assegnato)" : s.source.describe()).append("\n");
      mTitle.setText("Riepilogo");
      mInstruction.setText(sb.toString());
      mStatus.setText("Tocca \"Salva\" per usare queste assegnazioni con tutti gli organi.");
      mSkip.setVisibility(View.GONE);
      mRepeat.setVisibility(View.GONE);
      return;
    }
    Step s = mSteps.get(mPos);

    mSkip.setVisibility(View.VISIBLE);
    mRepeat.setVisibility(View.VISIBLE);
    mTitle.setText("Passo " + (mPos + 1) + " di " + mSteps.size() + ": " + s.title);
    mInstruction.setText(s.instruction);
    mStatus.setTextColor(s.source == null ? Ui.STOP_ON : 0xFF9BE39B);
    mStatus.setText(s.source == null ? "In attesa di un segnale MIDI…" : "Assegnato: " + s.source.describe());
  }

  /** The step that already uses a source, or -1 */
  private int findOwner(String device, int ch, int type, int number, int except) {
    for (int i = 0; i < mSteps.size(); i++) {
      MidiMapping.Source src = mSteps.get(i).source;

      if (i == except || src == null || !src.device.equals(device) || src.channel != ch) continue;
      if (src.type == MidiMapping.TYPE_NOTE && src.number < 0 && type == MidiMapping.TYPE_NOTE) return i;
      if (src.type == type && src.number == number) return i;
    }
    return -1;
  }

  @Override
  public void onLearnMidi(String device, int status, int d1, int d2) {
    mUi.post(() -> handle(device, status, d1, d2));
  }

  private void handle(String device, int status, int d1, int d2) {
    mLast.setText("Ultimo segnale ricevuto: " + MidiMapping.describeMessage(device, status, d1, d2));
    if (mIsAdvancing || mPos >= mSteps.size()) return;

    Step s = mSteps.get(mPos);
    int type = status & 0xF0;
    int ch = (status & 0x0F) + 1;
    boolean isNoteOn = type == 0x90 && d2 > 0;
    boolean isUsableCc = type == 0xB0 && d1 != 0 && d1 != 32 && d1 < 120;
    MidiMapping.Source found = null;
    int owner = -1;

    if (s.kind == KIND_KEYBOARD && isNoteOn) {
      owner = findOwner(device, ch, MidiMapping.TYPE_NOTE, d1, mPos);
      if (owner < 0) found = new MidiMapping.Source(device, ch, MidiMapping.TYPE_NOTE, -1);
    } else if (s.isPedal() && isUsableCc) {
      owner = findOwner(device, ch, MidiMapping.TYPE_CC, d1, mPos);
      if (owner < 0) found = new MidiMapping.Source(device, ch, MidiMapping.TYPE_CC, d1);
    } else if (s.kind == KIND_TOE || s.kind == KIND_GC || s.kind == KIND_COMBINATION) {
      int t = type == 0xC0 ? MidiMapping.TYPE_PC : isNoteOn ? MidiMapping.TYPE_NOTE : (isUsableCc && d2 > 0) ? MidiMapping.TYPE_CC : -1;

      if (t >= 0) {
        owner = findOwner(device, ch, t, d1, mPos);

        int ownerKind = owner >= 0 ? mSteps.get(owner).kind : -1;

        // a toe stud moves from another toe stud step (an older assignment)
        if (ownerKind == KIND_TOE || ownerKind == KIND_GC || ownerKind == KIND_COMBINATION) {
          mSteps.get(owner).source = null;
          owner = -1;
        }
        if (owner < 0) found = new MidiMapping.Source(device, ch, t, d1);
      }
    }
    if (owner >= 0) {
      mStatus.setTextColor(0xFFFF8A80);
      mStatus.setText("Ignorato: questo segnale è già assegnato a \"" + mSteps.get(owner).title + "\".");
    }
    if (found == null && owner < 0) explainMismatch(s, device, type, d1, d2);
    if (found != null) {
      s.source = found;
      mStatus.setTextColor(0xFF9BE39B);
      mStatus.setText("Rilevato: " + found.describe());
      mIsAdvancing = true;
      mUi.postDelayed(() -> go(mPos + 1), s.isPedal() ? 1500 : 700);
    }
  }

  /** Tells why a received message does not fit the current step */
  private void explainMismatch(Step s, String device, int type, int d1, int d2) {
    boolean isNoteOn = type == 0x90 && d2 > 0;
    String msg = null;

    if (s.kind == KIND_KEYBOARD && (type == 0xB0 || type == 0xC0))
      msg = "Il segnale arriva da «" + device + "», ma è un comando a pedale, non una nota: in questo passo"
          + " serve un tasto di una tastiera. Se è la FCB1010 tocca «Salta»: verrà configurata nei"
          + " passi dei pedali d'espressione e dei pedaletti.";
    else if (s.isPedal() && type == 0xC0)
      msg = "Arriva un program change da «" + device + "»: i pulsanti funzionano, ma serve il movimento del"
          + " pedale d'espressione. Muovi il pedale A fino in fondo in entrambe le direzioni; se non"
          + " arriva nulla, nel preset attuale della FCB1010 il pedale d'espressione è disattivato.";
    else if (s.isPedal() && isNoteOn)
      msg = "È arrivata una nota: in questo passo serve il movimento di un pedale d'espressione.";
    else if (s.isPedal() && type == 0xB0)
      msg = "Il controller CC" + d1 + " non si può usare come pedale d'espressione: muovi un altro pedale.";
    if (msg != null) {
      mStatus.setTextColor(0xFFFF8A80);
      mStatus.setText(msg);
    }
  }

  private void save() {
    Map<String, MidiMapping.Source> all = new HashMap<>();

    for (Step s : mSteps) all.put(s.key(), s.source);
    MidiMapping.get(this).save(all);
    setResult(RESULT_OK);
    finish();
  }
}
