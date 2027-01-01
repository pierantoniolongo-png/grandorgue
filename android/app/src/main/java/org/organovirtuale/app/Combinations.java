// The adjustable combinations of the loaded organ: PP, P, MF, F, FF and the
// free combinations 1 .. 5. Each one stores the drawn stops and recalls them.
// Until PP .. FF are stored by the player they take the stops of the
// automatic crescendo at 20, 40, 60, 80 and 100% (the octave couplers
// excluded); the free combinations start empty.
// License GPL-2.0 or later.
package org.organovirtuale.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class Combinations {
  public static final String[] NAMES = {"PP", "P", "MF", "F", "FF", "1", "2", "3", "4", "5"};
  /** PP .. FF have an automatic content, the free combinations start empty */
  public static final int N_DYNAMICS = 5;
  private static final float[] CRESCENDO_SHARE = {0.2f, 0.4f, 0.6f, 0.8f, 1.0f};

  private static Combinations sInstance;

  private final SharedPreferences mPrefs;

  public static synchronized Combinations get(Context context) {
    if (sInstance == null) sInstance = new Combinations(context.getApplicationContext());
    return sInstance;
  }

  private Combinations(Context context) {
    mPrefs = context.getSharedPreferences("combinations", Context.MODE_PRIVATE);
  }

  private static String key(int index) {
    return OrganState.path + "|" + NAMES[index];
  }

  /** Whether the player stored the combination (otherwise it is automatic) */
  public boolean isStored(int index) {
    return OrganState.path != null && mPrefs.contains(key(index));
  }

  /** The drawstops of a combination */
  public Set<Integer> drawstops(int index) {
    Set<Integer> result = new HashSet<>();

    if (OrganState.path != null && index >= 0 && index < NAMES.length) {
      String stored = mPrefs.getString(key(index), null);

      if (stored != null) {
        for (String id : stored.split(","))
          if (!id.isEmpty()) result.add(Integer.parseInt(id));
      } else if (index < N_DYNAMICS) {
        int[] state = NativeEngine.crescendoState();
        int nLevels = state.length == 2 ? state[1] : 0;
        // FF: everything but the octave couplers of the last level
        int level = index == N_DYNAMICS - 1 ? nLevels - 1 : Math.round(nLevels * CRESCENDO_SHARE[index]);

        for (int id : NativeEngine.crescendoDrawstopsAt(level)) result.add(id);
      }
    }
    return result;
  }

  /** Stores the given drawn stops in a combination */
  public void store(int index, Set<Integer> drawstops) {
    StringBuilder sb = new StringBuilder();

    for (int id : drawstops) sb.append(id).append(',');
    mPrefs.edit().putString(key(index), sb.toString()).apply();
  }

  /** Goes back to the automatic combination (PP .. FF) or empties a free one */
  public void reset(int index) {
    mPrefs.edit().remove(key(index)).apply();
  }

  /** The drawstops that have a button on the console: the ones a combination changes */
  public static List<Integer> controllable() {
    List<Integer> result = new ArrayList<>();
    org.json.JSONObject d = OrganState.description;
    org.json.JSONArray manuals = d == null ? null : d.optJSONArray("manuals");

    for (int m = 0; manuals != null && m < manuals.length(); m++) {
      org.json.JSONArray ids = manuals.optJSONObject(m).optJSONArray("drawstops");

      for (int i = 0; ids != null && i < ids.length(); i++) result.add(ids.optInt(i));
    }

    org.json.JSONArray organ = d == null ? null : d.optJSONArray("organDrawstops");

    for (int i = 0; organ != null && i < organ.length(); i++) result.add(organ.optInt(i));
    return result;
  }

  /** The drawstops drawn by the player now (not the ones only engaged by the crescendo) */
  public static Set<Integer> drawnNow() {
    Set<Integer> result = new HashSet<>();
    byte[] states = NativeEngine.drawstopStates();

    for (int id : controllable())
      if (id < states.length && states[id] == 1) result.add(id);
    return result;
  }

  /** Recalls a combination: its stops are drawn, all the others retired */
  public void recall(int index) {
    Set<Integer> on = drawstops(index);

    for (int id : controllable()) NativeEngine.setDrawstop(id, on.contains(id));
  }
}
