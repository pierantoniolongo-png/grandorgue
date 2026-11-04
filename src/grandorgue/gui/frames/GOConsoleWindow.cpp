/*
 * Copyright 2006 Milan Digital Audio LLC
 * Copyright 2009-2026 GrandOrgue contributors (see AUTHORS)
 * License GPL-2.0 or later
 * (https://www.gnu.org/licenses/old-licenses/gpl-2.0.html).
 */

#include "GOConsoleWindow.h"

#include <algorithm>
#include <functional>

#include <wx/app.h>
#include <wx/button.h>
#include <wx/dcclient.h>
#include <wx/intl.h>
#include <wx/msgdlg.h>
#include <wx/panel.h>
#include <wx/scrolwin.h>
#include <wx/sizer.h>
#include <wx/slider.h>
#include <wx/stattext.h>

#include "combinations/GOSetter.h"
#include "combinations/control/GOGeneralButtonControl.h"
#include "control/GOButtonControl.h"
#include "gui/size/GOSizeKeeper.h"
#include "gui/wxcontrols/go_gui_utils.h"
#include "model/GOCoupler.h"
#include "model/GODivisionalCoupler.h"
#include "model/GODrawstop.h"
#include "model/GOEnclosure.h"
#include "model/GOManual.h"
#include "model/GOOrganModel.h"
#include "model/GOStop.h"
#include "model/GOSwitch.h"
#include "model/GOTremulant.h"

#include "GOOrganController.h"
#include "go_ids.h"

// the colours of the Android version
static const wxColour COLOUR_WOOD(0x5a, 0x3a, 0x1e);
static const wxColour COLOUR_WOOD_LIGHT(0x8b, 0x5e, 0x34);
static const wxColour COLOUR_IVORY(0xf3, 0xea, 0xd7);
static const wxColour COLOUR_STOP_ON(0xf6, 0xe7, 0xb4);
static const wxColour COLOUR_STOP_OFF(0x7a, 0x6a, 0x58);
static const wxColour COLOUR_STOP_CRESCENDO(0xe0, 0xa8, 0x5a);
static const wxColour COLOUR_RED(0xb3, 0x2b, 0x1d);

static const int BUTTON_WIDTH = 124;
static const int BUTTON_HEIGHT = 58;
static const int BUTTON_GAP = 6;
static const unsigned N_SETTER_GENERALS = 10;

/**
 * A big round stop button that shows three states: off, drawn and engaged
 * by the crescendo pedal.
 */
class GOConsoleStopButton : public wxWindow {
public:
  enum State { OFF, ON, CRESCENDO };

private:
  wxString m_label;
  State m_state = OFF;
  std::function<void()> m_OnClick;

  void OnPaint(wxPaintEvent &event);
  void OnLeftDown(wxMouseEvent &event);

  /** Splits the label into lines that fit the button (at most three) */
  wxArrayString WrapLabel(wxDC &dc, int width) const;

public:
  GOConsoleStopButton(
    wxWindow *parent, const wxString &label, std::function<void()> onClick);

  /** Repaints the button only if the state changes */
  void SetState(State state);
};

GOConsoleStopButton::GOConsoleStopButton(
  wxWindow *parent, const wxString &label, std::function<void()> onClick)
  : wxWindow(
      parent,
      wxID_ANY,
      wxDefaultPosition,
      wxSize(BUTTON_WIDTH, BUTTON_HEIGHT),
      wxFULL_REPAINT_ON_RESIZE),
    m_label(label),
    m_OnClick(onClick) {
  SetMinSize(wxSize(BUTTON_WIDTH, BUTTON_HEIGHT));
  SetBackgroundStyle(wxBG_STYLE_PAINT);
  SetCursor(wxCursor(wxCURSOR_HAND));
  SetToolTip(label);
  Bind(wxEVT_PAINT, &GOConsoleStopButton::OnPaint, this);
  Bind(wxEVT_LEFT_DOWN, &GOConsoleStopButton::OnLeftDown, this);
  Bind(wxEVT_LEFT_DCLICK, &GOConsoleStopButton::OnLeftDown, this);
}

void GOConsoleStopButton::SetState(State state) {
  if (state != m_state) {
    m_state = state;
    Refresh(false);
  }
}

void GOConsoleStopButton::OnLeftDown(wxMouseEvent &event) {
  if (m_OnClick)
    m_OnClick();
}

wxArrayString GOConsoleStopButton::WrapLabel(wxDC &dc, int width) const {
  wxArrayString lines;
  wxString line;
  wxString rest = m_label;

  rest.Trim(true).Trim(false);
  while (!rest.IsEmpty()) {
    const wxString word = rest.BeforeFirst(wxT(' '));
    const wxString candidate = line.IsEmpty() ? word : line + wxT(" ") + word;

    rest = rest.AfterFirst(wxT(' '));
    rest.Trim(false);
    if (line.IsEmpty() || dc.GetTextExtent(candidate).GetWidth() <= width)
      line = candidate;
    else {
      lines.Add(line);
      line = word;
    }
  }
  if (!line.IsEmpty())
    lines.Add(line);
  if (lines.GetCount() > 3) {
    wxString last = lines[2];

    for (unsigned n = lines.GetCount(), lineI = 3; lineI < n; lineI++)
      last += wxT(" ") + lines[lineI];
    lines.RemoveAt(2, lines.GetCount() - 2);
    lines.Add(last);
  }
  return lines;
}

void GOConsoleStopButton::OnPaint(wxPaintEvent &event) {
  wxPaintDC dc(this);
  const wxSize size = GetClientSize();
  const bool isLit = m_state != OFF;
  const wxColour &fill = m_state == ON ? COLOUR_STOP_ON
    : m_state == CRESCENDO             ? COLOUR_STOP_CRESCENDO
                                       : COLOUR_STOP_OFF;
  const wxColour &border = m_state == ON ? COLOUR_RED
    : m_state == CRESCENDO               ? COLOUR_WOOD_LIGHT
                                         : *wxBLACK;
  wxFont font = GetFont();

  dc.SetBackground(wxBrush(GetParent()->GetBackgroundColour()));
  dc.Clear();
  dc.SetPen(wxPen(border, 2));
  dc.SetBrush(wxBrush(fill));
  dc.DrawRoundedRectangle(
    1, 1, size.GetWidth() - 2, size.GetHeight() - 2, size.GetHeight() * 0.38);

  font.SetWeight(isLit ? wxFONTWEIGHT_BOLD : wxFONTWEIGHT_NORMAL);
  dc.SetFont(font);
  dc.SetTextForeground(isLit ? *wxBLACK : COLOUR_IVORY);

  const wxArrayString lines = WrapLabel(dc, size.GetWidth() - 16);
  const int lineHeight = dc.GetCharHeight();
  int y = (size.GetHeight() - lineHeight * (int)lines.GetCount()) / 2;

  for (const wxString &line : lines) {
    const int lineWidth = dc.GetTextExtent(line).GetWidth();

    dc.DrawText(line, std::max(4, (size.GetWidth() - lineWidth) / 2), y);
    y += lineHeight;
  }
}

/*
 * GOConsoleWindow
 */

static wxStaticText *new_text(
  wxWindow *parent, const wxString &text, int pointSizeDelta, bool isBold) {
  wxStaticText *pText = new wxStaticText(parent, wxID_ANY, text);
  wxFont font = pText->GetFont();

  font.SetPointSize(font.GetPointSize() + pointSizeDelta);
  if (isBold)
    font.SetWeight(wxFONTWEIGHT_BOLD);
  pText->SetFont(font);
  pText->SetForegroundColour(COLOUR_IVORY);
  return pText;
}

GOConsoleWindow::GOConsoleWindow(
  GODocumentBase *doc,
  wxWindow *parent,
  GOSizeKeeper &sizeKeeper,
  GOOrganController &organController)
  : wxFrame(
      parent,
      wxID_ANY,
      wxString::Format(_("Console - %s"), organController.GetOrganName()),
      wxDefaultPosition,
      wxSize(960, 720)),
    GODocumentView(doc, this),
    r_SizeKeeper(sizeKeeper),
    r_OrganController(organController),
    p_Body(nullptr),
    m_Timer(this) {
  SetIcon(get_go_icon());

  wxPanel *pRoot = new wxPanel(this, wxID_ANY);
  wxBoxSizer *const pRootSizer = new wxBoxSizer(wxVERTICAL);

  pRoot->SetBackgroundColour(COLOUR_WOOD);
  pRootSizer->Add(
    new_text(pRoot, organController.GetOrganName(), 6, true),
    0,
    wxLEFT | wxRIGHT | wxTOP,
    10);

  // the actions
  wxBoxSizer *const pActions = new wxBoxSizer(wxHORIZONTAL);
  wxButton *const pWizard = new wxButton(pRoot, wxID_ANY, _("Configure MIDI"));
  wxButton *const pCancel = new wxButton(pRoot, wxID_ANY, _("General cancel"));
  wxButton *const pPanic = new wxButton(pRoot, wxID_ANY, _("Silence"));
  wxButton *const pAutoCrescendo
    = new wxButton(pRoot, wxID_ANY, _("Automatic crescendo"));

  pWizard->Bind(wxEVT_BUTTON, [this](wxCommandEvent &) {
    PostMenuCommand(ID_MIDI_WIZARD);
  });
  pCancel->Bind(wxEVT_BUTTON, [this](wxCommandEvent &) {
    GOButtonControl *pGC = r_OrganController.GetButtonControl(wxT("GC"), false);

    if (pGC)
      pGC->Push();
  });
  pPanic->Bind(wxEVT_BUTTON, [this](wxCommandEvent &) {
    PostMenuCommand(ID_AUDIO_PANIC);
  });
  pActions->Add(pWizard, 0, wxALL, 4);
  pActions->Add(pCancel, 0, wxALL, 4);
  pAutoCrescendo->SetToolTip(
    _("Programs the crescendo pedal: the stops enter from the softest to the "
      "loudest, the octave couplers at the last step"));
  pAutoCrescendo->Bind(wxEVT_BUTTON, [this](wxCommandEvent &) {
    GOSetter *pSetter = r_OrganController.GetSetter();
    const int answer = wxMessageBox(
      _("Replace the steps of the current crescendo with the automatic "
        "crescendo?"),
      _("Automatic crescendo"),
      wxYES_NO | wxICON_QUESTION,
      this);

    if (pSetter && answer == wxYES)
      pSetter->FillAutoCrescendo();
  });
  pActions->Add(pPanic, 0, wxALL, 4);
  pActions->Add(pAutoCrescendo, 0, wxALL, 4);
  pRootSizer->Add(pActions, 0, wxLEFT | wxRIGHT, 6);

  // the expression and crescendo pedals: always visible
  wxFlexGridSizer *const pPedals = new wxFlexGridSizer(3, 4, 8);

  pPedals->AddGrowableCol(1, 1);
  for (unsigned n = organController.GetEnclosureCount(), enclosureI = 0;
       enclosureI < n;
       enclosureI++) {
    GOEnclosure *pEnclosure = organController.GetEnclosureElement(enclosureI);

    // only the enclosures of the sample set, not the internal volumes
    if (pEnclosure && pEnclosure->IsOdfDefined())
      AddPedal(*pRoot, *pPedals, pEnclosure, false);
  }

  GOEnclosure *pCrescendo = organController.GetEnclosure(wxT("Swell"));

  if (pCrescendo)
    AddPedal(*pRoot, *pPedals, pCrescendo, true);
  pRootSizer->Add(pPedals, 0, wxEXPAND | wxALL, 10);

  // the generals and the stops, scrolling
  p_Body = new wxScrolledWindow(pRoot, wxID_ANY);
  p_Body->SetBackgroundColour(COLOUR_WOOD);

  wxBoxSizer *const pBodySizer = new wxBoxSizer(wxVERTICAL);

  BuildGenerals(*pBodySizer);
  BuildStops(*pBodySizer);
  p_Body->SetSizer(pBodySizer);
  p_Body->SetScrollRate(0, 12);
  pRootSizer->Add(p_Body, 1, wxEXPAND | wxLEFT | wxRIGHT | wxBOTTOM, 6);
  pRoot->SetSizer(pRootSizer);

  p_Body->Bind(wxEVT_SIZE, &GOConsoleWindow::OnSize, this);
  Bind(wxEVT_SHOW, &GOConsoleWindow::OnShow, this);
  Bind(wxEVT_TIMER, &GOConsoleWindow::OnTimer, this);
  UpdateStates();
  m_Timer.Start(100);
}

GOConsoleWindow::~GOConsoleWindow() { m_Timer.Stop(); }

void GOConsoleWindow::AddPedal(
  wxWindow &parent, wxSizer &sizer, GOEnclosure *pEnclosure, bool isCrescendo) {
  const wxString name = isCrescendo
    ? _("Crescendo")
    : wxString::Format(_("Enclosure %s"), pEnclosure->GetName());
  wxSlider *const pSlider
    = new wxSlider(&parent, wxID_ANY, pEnclosure->GetEnclosureValue(), 0, 127);
  wxStaticText *const pValue = new_text(&parent, wxT("100%"), 0, true);
  const unsigned entryI = m_Pedals.size();

  pValue->SetMinSize(wxSize(70, -1));
  m_Pedals.push_back({pEnclosure, pSlider, pValue, isCrescendo});
  // the enclosure takes the value at once, so the timer never moves the
  // slider back while it is dragged
  pSlider->Bind(wxEVT_SLIDER, [this, entryI](wxCommandEvent &event) {
    m_Pedals[entryI].p_Enclosure->SetEnclosureValue(
      (uint8_t)std::clamp(event.GetInt(), 0, 127));
  });
  sizer.Add(new_text(&parent, name, 1, true), 0, wxALIGN_CENTER_VERTICAL);
  sizer.Add(pSlider, 1, wxEXPAND);
  sizer.Add(pValue, 0, wxALIGN_CENTER_VERTICAL);
}

wxGridSizer *GOConsoleWindow::AddSection(
  wxSizer &bodySizer, const wxString &title) {
  wxGridSizer *const pGrid = new wxGridSizer(0, 6, BUTTON_GAP, BUTTON_GAP);

  bodySizer.Add(
    new_text(p_Body, title, 3, true),
    0,
    wxALIGN_CENTER_HORIZONTAL | wxTOP | wxBOTTOM,
    8);
  bodySizer.Add(pGrid, 0, wxALIGN_CENTER_HORIZONTAL | wxLEFT | wxRIGHT, 4);
  m_Grids.push_back(pGrid);
  return pGrid;
}

void GOConsoleWindow::BuildGenerals(wxSizer &bodySizer) {
  std::vector<std::pair<wxString, GOButtonControl *>> generals;

  // the generals of the combination setter: they exist in every organ
  for (unsigned generalN = 1; generalN <= N_SETTER_GENERALS; generalN++) {
    GOButtonControl *pButton = r_OrganController.GetButtonControl(
      wxString::Format(wxT("General%02u"), generalN), false);

    if (pButton)
      generals.push_back(
        {wxString::Format(_("General %u"), generalN), pButton});
  }
  // the generals of the sample set; repeated names are replaced by numbers
  const unsigned nOdfGenerals = r_OrganController.GetGeneralCount();
  wxArrayString names;

  for (unsigned generalI = 0; generalI < nOdfGenerals; generalI++) {
    GOGeneralButtonControl *pGeneral = r_OrganController.GetGeneral(generalI);

    names.Add(pGeneral ? pGeneral->GetName() : wxString());
  }
  for (unsigned generalI = 0; generalI < nOdfGenerals; generalI++) {
    GOGeneralButtonControl *pGeneral = r_OrganController.GetGeneral(generalI);
    const wxString &name = names[generalI];
    unsigned nSameNames = 0;

    for (const wxString &other : names)
      nSameNames += other == name ? 1 : 0;
    if (pGeneral)
      generals.push_back(
        {name.IsEmpty() || nSameNames > 1
           ? wxString::Format(_("Combination %u"), generalI + 1)
           : name,
         pGeneral});
  }
  if (!generals.empty()) {
    wxGridSizer *const pGrid = AddSection(bodySizer, _("Generals"));

    for (const auto &general : generals) {
      GOButtonControl *pControl = general.second;
      GOConsoleStopButton *pButton = new GOConsoleStopButton(
        p_Body, general.first, [pControl]() { pControl->Push(); });

      pGrid->Add(pButton, 0, wxEXPAND);
      m_Generals.push_back({pControl, pButton});
    }
  }
}

void GOConsoleWindow::BuildStops(wxSizer &bodySizer) {
  GOOrganModel &model = r_OrganController;
  const unsigned firstManualI = model.GetFirstManualIndex();
  const unsigned nOdfManuals = model.GetODFManualCount();
  const unsigned globalSectionI = nOdfManuals;
  // the elements of each manual and of the whole organ (the last one)
  std::vector<std::vector<std::pair<wxString, GOCombinationElement *>>>
    sections(globalSectionI + 1);
  auto &elements = model.GetGeneralTemplate().GetElements();

  for (unsigned n = elements.size(), elementI = 0; elementI < n; elementI++) {
    auto &e = elements[elementI];

    if (e.store_unconditional && e.control->IsControlledByUser()) {
      int sectionI = e.manual;
      const int objectI = e.index - 1;
      const wxString *pName = nullptr;

      switch (e.type) {
      case GOCombinationDefinition::COMBINATION_STOP:
        pName = &model.GetManual(e.manual)->GetStop(objectI)->GetName();
        break;

      case GOCombinationDefinition::COMBINATION_COUPLER: {
        GOCoupler *pCoupler = model.GetManual(e.manual)->GetCoupler(objectI);

        if (!pCoupler->IsVirtual())
          pName = &pCoupler->GetName();
      } break;

      case GOCombinationDefinition::COMBINATION_TREMULANT:
        sectionI = globalSectionI;
        pName = &model.GetTremulant(objectI)->GetName();
        break;

      case GOCombinationDefinition::COMBINATION_SWITCH:
        if (e.manual >= 0)
          pName = &model.GetManual(e.manual)->GetSwitch(objectI)->GetName();
        else {
          sectionI = globalSectionI;
          pName = &model.GetSwitch(objectI)->GetName();
        }
        break;

      case GOCombinationDefinition::COMBINATION_DIVISIONALCOUPLER:
        sectionI = globalSectionI;
        pName = &model.GetDivisionalCoupler(objectI)->GetName();
        break;
      }
      if (sectionI >= 0 && sectionI <= (int)globalSectionI && pName)
        sections[sectionI].push_back({*pName, e.control});
    }
  }

  // like on a console: the highest manual first, the pedal last
  std::vector<unsigned> order;

  for (unsigned manualI = nOdfManuals; manualI > firstManualI; manualI--)
    order.push_back(manualI - 1);
  order.push_back(globalSectionI);
  for (unsigned sectionI : order) {
    const auto &section = sections[sectionI];

    if (!section.empty()) {
      wxGridSizer *const pGrid = AddSection(
        bodySizer,
        sectionI < globalSectionI ? model.GetManual(sectionI)->GetName()
                                  : wxString(_("Organ")));

      for (const auto &item : section) {
        GOCombinationElement *pElement = item.second;
        GODrawstop *pDrawstop = dynamic_cast<GODrawstop *>(pElement);
        GOConsoleStopButton *pButton = new GOConsoleStopButton(
          p_Body, item.first, [pElement, pDrawstop]() {
            // the player's own state: a stop engaged by the crescendo can
            // also be drawn
            const bool isOn = pDrawstop ? pDrawstop->IsEngagedByUser()
                                        : pElement->GetCombinationState();

            pElement->SetCombinationState(!isOn, wxEmptyString);
          });

        pGrid->Add(pButton, 0, wxEXPAND);
        m_Stops.push_back({pElement, pDrawstop, pButton});
      }
    }
  }
}

void GOConsoleWindow::PostMenuCommand(int id) {
  wxWindow *pTop = wxTheApp->GetTopWindow();

  if (pTop) {
    wxCommandEvent event(wxEVT_MENU, id);

    pTop->GetEventHandler()->AddPendingEvent(event);
  }
}

void GOConsoleWindow::UpdateColumns() {
  const int width = p_Body->GetClientSize().GetWidth();
  const int nColumns
    = std::max(2, (width - 2 * BUTTON_GAP) / (BUTTON_WIDTH + BUTTON_GAP));
  bool isChanged = false;

  for (wxGridSizer *pGrid : m_Grids)
    if (pGrid->GetCols() != nColumns) {
      pGrid->SetCols(nColumns);
      isChanged = true;
    }
  if (isChanged) {
    p_Body->Layout();
    p_Body->FitInside();
  }
}

void GOConsoleWindow::UpdateStates() {
  for (const StopEntry &stop : m_Stops) {
    const bool isEngaged = stop.p_Element->GetCombinationState();
    const bool isDrawn
      = stop.p_Drawstop ? stop.p_Drawstop->IsEngagedByUser() : isEngaged;

    stop.p_Button->SetState(
      isDrawn       ? GOConsoleStopButton::ON
        : isEngaged ? GOConsoleStopButton::CRESCENDO
                    : GOConsoleStopButton::OFF);
  }
  for (const GeneralEntry &general : m_Generals)
    general.p_Button->SetState(
      general.p_Control->IsEngaged() ? GOConsoleStopButton::ON
                                     : GOConsoleStopButton::OFF);
  GOSetter *pSetter = r_OrganController.GetSetter();

  for (const PedalEntry &pedal : m_Pedals) {
    const int value = pedal.p_Enclosure->GetEnclosureValue();
    // the crescendo of the setter has 32 steps; the step really engaged is
    // shown, also before the pedal is moved for the first time
    const int crescendoPos
      = pSetter ? (int)pSetter->GetCrescendoPos() : value * 32 / 128;
    const int shownValue
      = pedal.m_IsCrescendo && value * 32 / 128 != crescendoPos
      ? crescendoPos * 4 + 2
      : value;
    const wxString text = pedal.m_IsCrescendo
      ? wxString::Format(wxT("%d/32"), crescendoPos + 1)
      : wxString::Format(wxT("%d%%"), (value * 100 + 63) / 127);

    if (pedal.p_Slider->GetValue() != shownValue)
      pedal.p_Slider->SetValue(shownValue);
    if (pedal.p_Value->GetLabel() != text)
      pedal.p_Value->SetLabel(text);
  }
}

void GOConsoleWindow::OnShow(wxShowEvent &event) {
  if (event.IsShown())
    r_SizeKeeper.ApplySizeInfo(*this);
  else
    r_SizeKeeper.CaptureSizeInfo(*this);
  event.Skip();
}

void GOConsoleWindow::OnSize(wxSizeEvent &event) {
  event.Skip();
  CallAfter([this]() { UpdateColumns(); });
}

void GOConsoleWindow::OnTimer(wxTimerEvent &event) { UpdateStates(); }

void GOConsoleWindow::SyncState() { r_SizeKeeper.CaptureSizeInfo(*this); }
