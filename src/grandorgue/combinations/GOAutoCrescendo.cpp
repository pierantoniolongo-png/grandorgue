/*
 * Copyright 2006 Milan Digital Audio LLC
 * Copyright 2009-2026 GrandOrgue contributors (see AUTHORS)
 * License GPL-2.0 or later
 * (https://www.gnu.org/licenses/old-licenses/gpl-2.0.html).
 */

#include "GOAutoCrescendo.h"

#include <algorithm>
#include <cctype>
#include <cstdlib>
#include <initializer_list>
#include <sstream>
#include <string>

#include <wx/string.h>

#include "model/GOCoupler.h"
#include "model/GODrawstop.h"
#include "model/GOManual.h"
#include "model/GOOrganModel.h"
#include "model/GOStop.h"
#include "model/GOSwitch.h"
#include "model/GOTremulant.h"

namespace {

/** What an element of the combination template does in the crescendo */
struct Role {
  enum Kind { NONE, STOP, UNISON_COUPLER, OCTAVE_COUPLER };

  Kind m_kind = NONE;
  double m_rank = -1.0;
};

// the unison intermanual couplers enter just before the principals
const double COUPLER_RANK = 2.9;

bool contains_any(
  const std::string &s, std::initializer_list<const char *> words) {
  bool isFound = false;

  for (const char *w : words)
    isFound = isFound || s.find(w) != std::string::npos;
  return isFound;
}

/** The footage of a lowercase stop name (8 when not found) */
double name_footage(const std::string &name) {
  double footage = 8.0;
  size_t mark = std::string::npos;

  // the first ', ’ or ′ after a number
  for (size_t n = name.size(), i = 0; i < n && mark == std::string::npos; i++) {
    const bool isQuote = name[i] == '\'';
    const bool isUtf8Mark = i + 2 < n && (unsigned char)name[i] == 0xE2
      && (unsigned char)name[i + 1] == 0x80
      && ((unsigned char)name[i + 2] == 0x99
          || (unsigned char)name[i + 2] == 0xB2);

    if (isQuote || isUtf8Mark)
      mark = i;
  }
  if (mark != std::string::npos) {
    // read "a", "a b/c" or "b/c" before the mark
    size_t start = mark;

    while (
      start > 0
      && (std::isdigit((unsigned char)name[start - 1]) || name[start - 1] == '/' || name[start - 1] == ' '))
      start--;

    std::istringstream is(name.substr(start, mark - start));
    std::string token;
    double total = 0.0;

    while (is >> token) {
      const size_t slash = token.find('/');

      if (slash == std::string::npos)
        total += std::atof(token.c_str());
      else {
        const double denominator = std::atof(token.c_str() + slash + 1);

        if (denominator > 0.0)
          total += std::atof(token.substr(0, slash).c_str()) / denominator;
      }
    }
    if (total > 0.0)
      footage = total;
  }
  return footage;
}

Role coupler_role(const GOCoupler &coupler) {
  Role role;

  if (
    !coupler.IsVirtual() && !coupler.IsUnisonOff()
    && coupler.GetTotalKeyshift() != 0)
    role.m_kind = Role::OCTAVE_COUPLER;
  else if (
    !coupler.IsVirtual() && !coupler.IsUnisonOff()
    && coupler.GetDestinationManual() != coupler.GetSourceManual()) {
    role.m_kind = Role::UNISON_COUPLER;
    role.m_rank = COUPLER_RANK;
  }
  return role;
}

/** The strongest role of the drawstops controlled by a switch */
Role switch_role(const GODrawstop &drawstop, unsigned depth) {
  Role role;

  for (const GODrawstop *pControlled : drawstop.GetControlledDrawstops()) {
    Role controlled;

    if (const GOStop *pStop = dynamic_cast<const GOStop *>(pControlled)) {
      controlled.m_rank = GOAutoCrescendo::rankStopName(pStop->GetName());
      controlled.m_kind = controlled.m_rank >= 0.0 ? Role::STOP : Role::NONE;
    } else if (
      const GOCoupler *pCoupler = dynamic_cast<const GOCoupler *>(pControlled))
      controlled = coupler_role(*pCoupler);
    else if (
      depth < 3 && dynamic_cast<const GOSwitch *>(pControlled)
      && !dynamic_cast<const GOTremulant *>(pControlled))
      controlled = switch_role(*pControlled, depth + 1);
    // a stop is stronger than a coupler, the loudest stop decides
    if (
      controlled.m_kind == Role::STOP
      && (role.m_kind != Role::STOP || controlled.m_rank > role.m_rank))
      role = controlled;
    else if (role.m_kind != Role::STOP && controlled.m_kind > role.m_kind)
      role = controlled;
  }
  return role;
}

Role element_role(
  GOOrganModel &model, const GOCombinationDefinition::Element &e) {
  Role role;
  const int objectI = e.index - 1;

  switch (e.type) {
  case GOCombinationDefinition::COMBINATION_STOP:
    role.m_rank = GOAutoCrescendo::rankStopName(
      model.GetManual(e.manual)->GetStop(objectI)->GetName());
    role.m_kind = role.m_rank >= 0.0 ? Role::STOP : Role::NONE;
    break;

  case GOCombinationDefinition::COMBINATION_COUPLER:
    role = coupler_role(*model.GetManual(e.manual)->GetCoupler(objectI));
    break;

  case GOCombinationDefinition::COMBINATION_SWITCH: {
    GOSwitch *pSwitch = e.manual >= 0
      ? model.GetManual(e.manual)->GetSwitch(objectI)
      : model.GetSwitch(objectI);

    role = switch_role(*pSwitch, 0);
  } break;

  default: // tremulants and divisional couplers never enter
    break;
  }
  return role;
}

} // namespace

double GOAutoCrescendo::rankStopName(const wxString &name) {
  const std::string n(name.Lower().utf8_str());
  const double footage = name_footage(n);
  double base = 3.0; // unknown stops: like a principal
  bool isMixture = false;

  if (contains_any(n, {"celest",   "céleste", "unda maris", "humana",
                       "humaine",  "tremul",  "tremol",     "glock",
                       "carillon", "chime",   "stern",      "harp",
                       "celesta",  "campan",  "noise",      "motor",
                       "vent",     "wind",    "rumore",     "ventil"}))
    base = -1.0;
  else if (contains_any(
             n,
             {"plein",
              "mixt",
              "fournit",
              "cymb",
              "zimb",
              "scharf",
              "ripieno",
              "acuta",
              "sharp",
              "furnit",
              "rausch"})) {
    base = 5.0;
    isMixture = true;
  } else if (contains_any(
               n,
               {"hautbois",
                "oboe",
                "cromorne",
                "krumm",
                "clarin",
                "basson",
                "fagot",
                "dulzian",
                "regal",
                "schalm",
                "chalumeau"}))
    base = 5.5;
  else if (contains_any(
             n,
             {"tromp",
              "trump",
              "bombard",
              "posaun",
              "clairon",
              "tromba",
              "tuba",
              "ophic",
              "cornopean",
              "chamade",
              "fanfare",
              "contrafag",
              "reed"}))
    base = 6.0;
  else if (
    !contains_any(n, {"quintat", "quintad"})
    && contains_any(
      n,
      {"cornet",
       "sesqui",
       "nasard",
       "nazard",
       "nasat",
       "tierce",
       "terz",
       "quint",
       "larigot",
       "decima"}))
    base = 4.0;
  else if (contains_any(n, {"bourdon",   "gedack",  "gedeck",  "flut",
                            "flût",      "flöt",    "flot",    "flaut",
                            "fluit",     "subbas",  "sous",    "quintaton",
                            "coperto",   "rohr",    "spitz",   "octavin",
                            "piccolo",   "tibia",   "doppel",  "lieblich",
                            "nachthorn", "sifflet", "bordone", "flauto"}))
    base = 1.0;
  else if (contains_any(
             n,
             {"gamb",
              "viol",
              "cello",
              "salicion",
              "aeolin",
              "éoline",
              "dulcian",
              "fugara",
              "string",
              "geigen"}))
    base = 1.2;

  double rank = base;

  if (base >= 0.0) {
    if (contains_any(n, {"harm"}))
      rank += 0.6; // harmonic flutes are strong
    if (contains_any(n, {"douce", "dolce", "lieblich", "still", "soft"}))
      rank -= 0.2;
    if (!isMixture) {
      // pitch: 8' first, then 16' and 4', then the higher pitches
      rank += footage >= 30.0 ? 0.8
        : footage >= 15.0     ? 0.4
        : footage >= 7.0      ? 0.0
        : footage >= 3.5      ? 0.5
        : footage >= 2.5      ? 0.9
        : footage >= 1.9      ? 1.2
                              : 1.5;
      // bright flutes and strings come after the principals 8' and 4'
      if (footage < 2.5 && rank < 3.6)
        rank = 3.6;
    }
  }
  return rank;
}

GOAutoCrescendo::Plan GOAutoCrescendo::computePlan(
  GOOrganModel &model, unsigned nSteps) {
  Plan plan;
  const auto &elements = model.GetGeneralTemplate().GetElements();
  std::vector<std::pair<double, unsigned>> regular; // rank, element index
  std::vector<unsigned> finale;

  for (unsigned n = elements.size(), elementI = 0; elementI < n; elementI++) {
    const auto &e = elements[elementI];

    if (e.store_unconditional && e.control->IsControlledByUser()) {
      const Role role = element_role(model, e);

      if (role.m_kind == Role::OCTAVE_COUPLER)
        finale.push_back(elementI);
      else if (role.m_kind != Role::NONE)
        regular.push_back({role.m_rank, elementI});
    }
  }
  std::stable_sort(regular.begin(), regular.end(), [](auto &a, auto &b) {
    return a.first < b.first;
  });
  for (const auto &item : regular)
    plan.m_ElementIndexes.push_back(item.second);
  plan.m_ElementIndexes.insert(
    plan.m_ElementIndexes.end(), finale.begin(), finale.end());

  // the first step engages nothing; the finale is kept for the last step
  const unsigned nRegular = regular.size();
  const unsigned nAll = plan.m_ElementIndexes.size();
  const bool hasFinale = !finale.empty();
  const unsigned nSpreadSteps
    = nSteps > 2 ? (hasFinale ? nSteps - 2 : nSteps - 1) : 1;

  plan.m_NEngagedAtStep.resize(nSteps, 0);
  for (unsigned stepI = 1; stepI < nSteps; stepI++)
    plan.m_NEngagedAtStep[stepI] = stepI == nSteps - 1
      ? nAll
      : std::min(
          nRegular, (stepI * nRegular + nSpreadSteps - 1) / nSpreadSteps);
  return plan;
}
