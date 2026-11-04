/*
 * Copyright 2006 Milan Digital Audio LLC
 * Copyright 2009-2026 GrandOrgue contributors (see AUTHORS)
 * License GPL-2.0 or later
 * (https://www.gnu.org/licenses/old-licenses/gpl-2.0.html).
 */

#ifndef GOAUTOCRESCENDO_H
#define GOAUTOCRESCENDO_H

#include <vector>

class wxString;

class GOOrganModel;

/**
 * Builds an automatic crescendo from the stop names, like the crescendo of
 * the Android version: soft flutes and strings first, then flutes 4', the
 * unison couplers, the principals, the high pitches, the mutations, the
 * mixtures and the reeds. The octave couplers (16' and 4') all enter together
 * at the last step.
 */
class GOAutoCrescendo {
public:
  /** The elements of the general combination template engaged step by step */
  struct Plan {
    /** Indexes in the general template, in the order they enter */
    std::vector<unsigned> m_ElementIndexes;
    /** For every step, how many of m_ElementIndexes are engaged */
    std::vector<unsigned> m_NEngagedAtStep;
  };

  /**
   * Where a stop enters the crescendo, from its family and pitch
   * @param name the stop name, such as "Quinte 2 2/3'"
   * @return the rank (a lower rank enters earlier) or a negative value for
   *   the stops that never enter (celestes, tremulants, effects ...)
   */
  static double rankStopName(const wxString &name);

  /**
   * Computes the crescendo of the organ
   * @param model the loaded organ
   * @param nSteps the number of crescendo steps. The first step engages
   *   nothing, the last one engages everything
   * @return the elements and how many of them every step engages
   */
  static Plan computePlan(GOOrganModel &model, unsigned nSteps);
};

#endif /* GOAUTOCRESCENDO_H */
