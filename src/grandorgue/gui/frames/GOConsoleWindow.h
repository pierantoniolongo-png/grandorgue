/*
 * Copyright 2006 Milan Digital Audio LLC
 * Copyright 2009-2026 GrandOrgue contributors (see AUTHORS)
 * License GPL-2.0 or later
 * (https://www.gnu.org/licenses/old-licenses/gpl-2.0.html).
 */

#ifndef GOCONSOLEWINDOW_H
#define GOCONSOLEWINDOW_H

#include <vector>

#include <wx/frame.h>
#include <wx/timer.h>

#include "gui/document-base/GODocumentView.h"

class wxGridSizer;
class wxScrolledWindow;
class wxSlider;
class wxStaticText;

class GOButtonControl;
class GOCombinationElement;
class GOConsoleStopButton;
class GODrawstop;
class GOEnclosure;
class GOOrganController;
class GOSizeKeeper;

/**
 * A simplified console, the same as the organ screen of the Android version:
 * big stop buttons grouped by manual (the highest manual first, the pedal
 * last), the generals, and the expression and crescendo pedals shown as
 * sliders that follow the MIDI pedals. The stops engaged only by the
 * crescendo are painted in a different colour.
 */
class GOConsoleWindow : public wxFrame, public GODocumentView {
private:
  /** A stop, coupler, tremulant, switch or divisional coupler */
  struct StopEntry {
    GOCombinationElement *p_Element;
    GODrawstop *p_Drawstop; // nullptr for the non drawstop elements
    GOConsoleStopButton *p_Button;
  };

  /** A general: a button of the combination setter or of the organ */
  struct GeneralEntry {
    GOButtonControl *p_Control;
    GOConsoleStopButton *p_Button;
  };

  /** An enclosure or the crescendo pedal */
  struct PedalEntry {
    GOEnclosure *p_Enclosure;
    wxSlider *p_Slider;
    wxStaticText *p_Value;
    bool m_IsCrescendo;
  };

  GOSizeKeeper &r_SizeKeeper;
  GOOrganController &r_OrganController;

  wxScrolledWindow *p_Body;
  std::vector<wxGridSizer *> m_Grids;
  std::vector<StopEntry> m_Stops;
  std::vector<GeneralEntry> m_Generals;
  std::vector<PedalEntry> m_Pedals;
  wxTimer m_Timer;

  /** Adds a section title and an empty grid of buttons to the body */
  wxGridSizer *AddSection(wxSizer &bodySizer, const wxString &title);
  void AddPedal(
    wxWindow &parent,
    wxSizer &sizer,
    GOEnclosure *pEnclosure,
    bool isCrescendo);
  void BuildStops(wxSizer &bodySizer);
  void BuildGenerals(wxSizer &bodySizer);

  /** Posts a command of the main window menu */
  void PostMenuCommand(int id);

  /** Sets the number of button columns from the window width */
  void UpdateColumns();

  /** Shows the current states of the stops, generals and pedals */
  void UpdateStates();

  void OnShow(wxShowEvent &event);
  void OnSize(wxSizeEvent &event);
  void OnTimer(wxTimerEvent &event);
  void SyncState() override;

public:
  GOConsoleWindow(
    GODocumentBase *doc,
    wxWindow *parent,
    GOSizeKeeper &sizeKeeper,
    GOOrganController &organController);
  ~GOConsoleWindow();
};

#endif /* GOCONSOLEWINDOW_H */
